package swarm.service.review

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import swarm.client.gate.GateClient
import swarm.model.review.FinishVerdict
import swarm.model.review.GateResult
import swarm.model.review.GateRun
import swarm.model.review.UnitReport
import swarm.repository.checklist.ChecklistRepository
import swarm.support.Settings
import swarm.support.py
import toolkit.files.TextFile
import java.io.File
import java.nio.charset.CodingErrorAction

/**
 * What a program decides when a whole-function unit finishes: a failing gate writes its output into a hint; callees
 * the unit could not resolve are registered; a leftover `CLOSES? NO` with a passing gate is recorded as proven, so the
 * tick accepts it.
 */
class ReportJudgementService(
    private val ticks: TickService,
) {
    suspend fun run(id: String): FinishVerdict = ticks.locked(id) {
        val report = UnitReport.file(id)
        if (!report.isFile) return@locked FinishVerdict.Unjudged("progress file not found: ${report.name}")
        val text = TextFile.read(report, CodingErrorAction.REPLACE)

        val gate = GateClient.run("0x" + id.substringAfter('.'))
        when (val result = gate.result) {
            is GateResult.Crashed -> FinishVerdict.Unjudged(result.detail)
            is GateResult.Failed -> retry(id, gate, result)
            is GateResult.Passed -> if (hasUnresolved(text)) resolve(id) else close(report, text)
        }
    }

    private fun retry(id: String, gate: GateRun, result: GateResult.Failed): FinishVerdict {
        val hint = File(Settings.PROGRESS_DIRECTORY, "hints/$id.txt")
        TextFile.write(hint, (gate.stdout + gate.stderr).trim() + "\n")
        return FinishVerdict.Retry(result.line.substringAfter(": "))
    }

    /** the resolver registers the callees and rewrites the checklist through its own tools */
    private suspend fun resolve(id: String): FinishVerdict {
        ChecklistRepository.exclusive {
            withContext(Dispatchers.IO) { py("tools/resolve_unresolved.py", id) }
        }
        return FinishVerdict.Resolve
    }

    private fun close(report: File, text: String): FinishVerdict {
        proven(text)?.let { TextFile.write(report, it) }
        return FinishVerdict.Close
    }

    companion object {
        private val CLOSES = Regex("CLOSES\\?\\s*(YES|NO)", RegexOption.IGNORE_CASE)
        private val UNRESOLVED =
            Regex("## UNRESOLVED CALL\\s*\\n([\\s\\S]*?)(?:\\n## |\\nCLOSES\\?|\\z)", RegexOption.IGNORE_CASE)
        private val SPACE = Regex("\\s+")
        private val TRAILING_NO = Regex("(?d)CLOSES\\?\\s*NO[^\\n]*\\s*$")
        const val PROVEN = "CLOSES? YES (auto: gate OK, liftcheck OK, no unresolved call; tools/ctx/finish.py)\n"

        /** does the report name callees it could not resolve */
        fun hasUnresolved(text: String): Boolean {
            val body = UNRESOLVED.find(text)?.groupValues?.get(1)?.trim() ?: return false
            if (body.isEmpty()) return false
            val words = body.split(SPACE).map { it.lowercase() }
            val saysNone = words[0] == "none" || words[0] == "=none" || (words[0] == "=" && words.getOrNull(1) == "none")
            return !saysNone
        }

        /** the report with its trailing `CLOSES? NO` replaced by the proven verdict; null when there is nothing to replace */
        fun proven(text: String): String? {
            if (!CLOSES.containsMatchIn(text) || "LIFTCHECK OK" !in text) return null
            val trimmed = text.trimEnd() + "\n"
            return if (TRAILING_NO.containsMatchIn(trimmed)) TRAILING_NO.replace(trimmed) { PROVEN } else null
        }
    }
}

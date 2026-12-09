package swarm.service.review

import java.io.File
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import swarm.model.review.TickOutcome
import swarm.model.review.TickReport
import swarm.repository.checklist.ChecklistRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.service.worker.WorkerLifecycleService
import swarm.support.Logger
import swarm.support.Settings
import toolkit.files.TextFile
import swarm.support.exec
import toolkit.text.head

/** A pass over every finished report of an open item, and the text report of it. */
class ReviewPassService(
    private val ticks: TickService,
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val commandLine: CommandLineWorkerService,
) {
    private class Results {
        val ticked = ArrayList<String>()
        val failed = ArrayList<String>()
        val needLook = ArrayList<String>()
        var expandPlans = false
    }

    /** jobs generating now */
    fun busyJobs(): List<String> =
        workers.live().filter { it.running }.map { it.name } + commandLine.workers.values.map { it.name }

    fun hasEmptySlots(): Boolean = busyJobs().size < providers.default.capacity

    /** `asked`: a person or tool wants the full status report, not just the ticks */
    suspend fun run(asked: Boolean): TickReport {
        val busy = busyJobs()
        val results = checkFinishedReports()
        if (results.expandPlans) ticks.expandPlans()

        val lines = ArrayList<String>()
        if (asked) lines.add("running ${busy.size}/${providers.default.capacity}: ${busy.joinToString(" ")}")
        lines.addAll(resultLines(results, asked))
        if (asked) {
            needsHint()?.let { lines.add(it) }
            lines.add(ChecklistRepository.update(""))
        }
        if (asked || results.ticked.isNotEmpty()) syncMirror()?.let { lines.add(it) }
        if (asked) buildStatus()?.let { lines.add(it) }
        lines.addAll(removeGhosts())

        return TickReport(System.currentTimeMillis(), results.ticked, results.failed, results.needLook, lines)
    }

    private suspend fun checkFinishedReports(): Results {
        val results = Results()
        val open = ChecklistRepository.text().openIds()
        val reports = Settings.PROGRESS_DIRECTORY
            .listFiles { file -> file.name.startsWith("oc_U-E") && file.name.endsWith(".md") }
            .orEmpty()
            .sortedBy { it.lastModified() }

        for (report in reports) {
            val itemId = report.name.removePrefix("oc_U-E").removeSuffix(".md")
            if (itemId !in open) continue
            try {
                record(ticks.decide(itemId), results)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.log("tick", itemId, "failed", e.toString().take(200))
                results.failed.add("$itemId: daemon error ${e.toString().take(120)}")
            }
        }
        return results
    }

    private fun record(outcome: TickOutcome, results: Results) {
        when (outcome) {
            is TickOutcome.Ticked -> {
                results.ticked.add(outcome.id)
                results.expandPlans = results.expandPlans || outcome.expand
            }
            is TickOutcome.Failed -> results.failed.add("${outcome.id}: ${outcome.why}")
            is TickOutcome.NeedsLook -> results.needLook.add(outcome.id)
            TickOutcome.Skipped -> {}
        }
    }

    private fun resultLines(results: Results, asked: Boolean): List<String> {
        // an asked report also lists what the daemon ticked on its own since the last one
        val earlier = if (asked) generateSequence { ticks.unreported.poll() }.toList() else emptyList()
        if (!asked) ticks.unreported.addAll(results.ticked)
        val allTicked = earlier.filterNot { it in results.ticked } + results.ticked

        return buildList {
            if (allTicked.isNotEmpty()) add("AUTO-TICKED ${allTicked.size}: ${allTicked.joinToString(" ")}")
            if (results.failed.isNotEmpty()) add("LIFTCHECK FAIL (unit said YES; needs a hint): " + results.failed.joinToString(" || "))
            if (results.needLook.isNotEmpty()) add("NEED LOOK (CLOSES YES, not auto-tickable): " + results.needLook.joinToString(" "))
        }
    }

    private fun needsHint(): String? {
        val digest = runCatching { TextFile.read(File(Settings.PROGRESS_DIRECTORY, "DIGEST.md")) }.getOrNull() ?: return null
        val section = Regex("## NEEDS HINT \\((\\d+)\\)[^\\n]*\\n([\\s\\S]*?)\\n\\n").find(digest) ?: return null
        val (count, body) = section.destructured
        return if (count == "0") null else "NEEDS HINT: " + body.replace("\n", " ").head(600)
    }

    /** the shared repository shows the workers' progress: relink any hardlink an atomic save broke */
    private suspend fun syncMirror(): String? = withContext(Dispatchers.IO) {
        val command = listOf("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "tools/mirror_sync.ps1", "-Fix")
        val result = exec(command, 300_000)
        if (result.code == 0) null else "MIRROR SYNC FAILED: " + result.err.ifEmpty { result.out }.trim().head(200)
    }

    private fun buildStatus(): String? {
        val log = File(Settings.PROGRESS_DIRECTORY, "build_native.log")
        if (!log.exists()) return null
        val text = TextFile.read(log, CodingErrorAction.IGNORE)
        val passed = "EXIT 0" in text && "error" !in text.lowercase().substringBefore("exit").takeLast(3000)
        if (passed) return "build: OK"
        return "build: FAILED: " + (Regex("(?d).*error.*").find(text)?.value ?: "?").head(200)
    }

    /** a worker whose item is already ticked, or a second one for the same item, burns tokens and a slot */
    private suspend fun removeGhosts(): List<String> {
        val open = ChecklistRepository.openIds()
        if (open.isEmpty()) return emptyList()   // unreadable checklist: judge nothing

        val removed = ArrayList<String>()
        val seen = HashSet<String>()
        for (worker in workers.live().filter { it.running && it.name.startsWith("U-E") }) {
            val ticked = worker.name.removePrefix("U-E") !in open
            if (ticked || worker.name in seen) {
                val why = if (ticked) "ticked" else "duplicate session"
                lifecycle.retire(worker, "ghost: $why")
                removed.add("GHOST cleaned: ${worker.name} ($why)")
            }
            seen.add(worker.name)
        }
        for (worker in commandLine.workers.values.filter { it.name.removePrefix("U-E") !in open }) {
            commandLine.nudge(worker.name, "!drop")
            removed.add("GHOST cleaned: ${worker.name} (ticked)")
        }
        return removed
    }
}

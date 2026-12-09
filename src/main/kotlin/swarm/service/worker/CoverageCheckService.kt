package swarm.service.worker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import swarm.model.worker.Worker
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.py
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Chunk jobs must quote every listed instruction (tools/chunkcheck.py). A report that does not is reopened, and the
 * exact missing lines are sent back.
 */
object CoverageCheckService {
    private const val TRIES = 4
    private val QUOTED = Regex("(\\d+)/(\\d+) instructions quoted")
    private val DONE_HEADING = Regex("^(## NEXT\\s*\\n)\\s*(DONE|COMPLETE)[^\\n]*", RegexOption.MULTILINE)
    private val failures = ConcurrentHashMap<String, Int>()

    /** true when the report is accepted; otherwise `sendBack` has told the agent what to fix, or the check could not run */
    suspend fun accepts(worker: Worker, sendBack: suspend (String) -> Unit): Boolean {
        if (!isChunkJob(worker)) return true
        val output = withContext(Dispatchers.IO) { py("tools/chunkcheck.py", worker.name).first }
        val missing = output.lines().filter { it.startsWith("MISSING ") }.map { it.removePrefix("MISSING ") }
        if (missing.isEmpty() && "CHECK OK" in output) return true

        val coverage = QUOTED.find(output)?.value
        if (coverage == null) {
            Logger.say(worker.name, "GATE: no coverage line (transient)")
            return false
        }
        if (failures.merge(worker.id, 1, Int::plus)!! > TRIES) {
            Logger.say(worker.name, "GATE: still failing after $TRIES tries, accepting for review ($coverage)")
            return true
        }
        if (missing.isEmpty()) {
            Logger.say(worker.name, "GATE: DONE rejected (coverage ok, structure check failed), sending failures back")
            reopen(worker, "step 3: fix the failures sent by the orchestrator")
            sendBack(structureMessage(worker, output))
        } else {
            Logger.say(worker.name, "GATE: DONE rejected ($coverage), sending back ${missing.size} missing lines")
            reopen(worker, "step 3: the orchestrator found missing instructions, append them (see message)")
            sendBack(missingMessage(worker, coverage, missing))
        }
        return false
    }

    private fun isChunkJob(worker: Worker): Boolean =
        File(Settings.PROGRESS_DIRECTORY, "_part_${worker.name.removePrefix("U-")}.txt").exists()

    private fun structureMessage(worker: Worker, output: String): String {
        val path = worker.progressFile.path
        val problems = output.lines().filter { it.startsWith("- ") }.joinToString("\n")
        return "Your DONE was rejected by `python tools/delegate.py check $path`. Fix exactly these failures in $path " +
            "(do not rewrite the whole file, keep every quoted instruction line), rerun the check until it prints " +
            "CHECK OK, then set the line after ## NEXT to DONE:\n$problems\n${Settings.RULES}"
    }

    private fun missingMessage(worker: Worker, coverage: String, missing: List<String>): String =
        "Your DONE was rejected by the coverage check: $coverage. These listed instructions are not quoted anywhere " +
            "in ${worker.progressFile.path} (quote each as `0xRVA  instr` inside phases, append them, do not rewrite " +
            "the file):\n${missing.joinToString("\n")}\nThen run `python tools/chunkcheck.py ${worker.name}` until it " +
            "prints no MISSING lines and set the line after ## NEXT to DONE. ${Settings.RULES}"

    private fun reopen(worker: Worker, nextStep: String) {
        if (Settings.SHADOW) return
        runCatching {
            val report = worker.progressFile
            report.writeText(report.readText().replace(DONE_HEADING, "$1$nextStep"))
        }
    }
}

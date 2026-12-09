package swarm.client.gate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import swarm.model.review.GateResult
import swarm.model.review.GateRun
import swarm.support.Settings
import swarm.support.exec
import toolkit.process.ProcessResult
import java.util.concurrent.ConcurrentHashMap

/**
 * The compile gate (tools/ctx/gate.py). Every gate run of the daemon goes through here: one run per item at a time
 * (they share a log file) and a bounded number overall.
 */
object GateClient {
    private val perItem = ConcurrentHashMap<String, Mutex>()
    private val slots = Semaphore(Settings.PARALLEL_CHECKS)

    suspend fun run(item: String): GateRun =
        perItem.getOrPut(item) { Mutex() }.withLock {
            slots.withPermit {
                withContext(Dispatchers.IO) {
                    classify(exec(listOf("python", "tools/ctx/gate.py", item), Settings.GATE_TIMEOUT_MS))
                }
            }
        }

    /** the verdict is the last line the gate prints */
    fun classify(process: ProcessResult): GateRun {
        val last = process.out.trim().lines().last()
        val hasVerdict = process.code != null && (last.startsWith("GATE OK") || last.startsWith("GATE FAIL"))
        val result = when {
            !hasVerdict -> GateResult.Crashed(crashDetail(process))
            process.code == 0 -> GateResult.Passed(last)
            else -> GateResult.Failed(last)
        }
        return GateRun(result, process.out, process.err)
    }

    private fun crashDetail(process: ProcessResult): String {
        val errors = process.err.trim().lines().takeLast(3).joinToString(" | ")
        return "gate crashed (exit ${process.code ?: "none"}): $errors"
    }
}

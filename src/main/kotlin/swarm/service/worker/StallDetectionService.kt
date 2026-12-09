package swarm.service.worker

import swarm.model.provider.OpenCodeProvider
import swarm.model.worker.Worker

/** What a silent worker is in the middle of, and how long that may stay silent before it is kicked. */
data class Allowance(val doing: String, val maxSilenceMs: Long)

object StallDetectionService {
    const val SILENT_AFTER_OUTPUT = "silent after output"
    const val WRITING_TOOL_CALL = "writing a tool call"

    /** null = never kick now. One timer for everything would kill long file writes, compactions and builds. */
    fun allowanceFor(worker: Worker, provider: OpenCodeProvider): Allowance? {
        val now = System.currentTimeMillis()
        val seen = worker.activity
        return when {
            seen.retryDueAt > now -> null                                            // opencode is waiting out its own retry delay
            seen.isCompacting -> Allowance("compacting", 600_000L)
            seen.toolInputSince > 0 -> Allowance(WRITING_TOOL_CALL, 600_000L)        // arguments are not streamed
            seen.runningTool.isNotEmpty() -> Allowance("running ${seen.runningTool}", 900_000L)  // a compile reports nothing until it ends
            !seen.hasSeenEvent -> Allowance("adopted after a restart", 420_000L)
            seen.stepStartedAt > 0 && seen.firstTokenAt == 0L && seen.lastChunkAt < seen.stepStartedAt ->
                Allowance("no first token", 180_000L)                                // nothing is lost by sending again
            // some providers hold back a whole tool call until it is complete: silence after output is usually a long
            // file being generated, and a kick throws it away
            else -> Allowance(SILENT_AFTER_OUTPUT, maxOf(provider.stallMs, 420_000L))
        }
    }
}

package swarm.service.worker

import swarm.model.provider.OpenCodeProvider
import swarm.model.worker.Worker
import swarm.model.worker.WorkerActivity
import swarm.model.worker.WorkerPhase

/** what the worker is doing right now, read from the events seen so far */
fun Worker.phase(provider: OpenCodeProvider): WorkerPhase {
    val now = System.currentTimeMillis()
    return when {
        !running -> stoppedPhase(provider, now)
        !activity.hasSeenEvent && activity.stepStartedAt == 0L -> adoptedPhase(activity, now)
        else -> runningPhase(activity, now)
    }
}

private fun seconds(since: Long, now: Long) = (now - since) / 1000

private fun Worker.stoppedPhase(provider: OpenCodeProvider, now: Long): WorkerPhase = when {
    provider.limit.isPaused -> WorkerPhase("paused", "provider waiting out a limit")
    retryNotBefore > now -> WorkerPhase("backoff", "retry in ${(retryNotBefore - now) / 1000}s after a failed turn")
    else -> WorkerPhase("idle", "between turns")
}

/** taken over after a daemon restart, no event seen yet */
private fun adoptedPhase(seen: WorkerActivity, now: Long): WorkerPhase {
    val quiet = seconds(seen.lastActivityAt, now)
    return if (quiet < 45) WorkerPhase("unknown", "adopted after a daemon restart, waiting for an event")
    else WorkerPhase("silent", "adopted after a restart, no event for ${quiet}s")
}

/** the first rule that matches wins */
private fun runningPhase(seen: WorkerActivity, now: Long): WorkerPhase = when {
    seen.retryError.isNotEmpty() -> retryPhase(seen, now)
    seen.lastCompactionChunkAt > 0 && now - seen.lastCompactionChunkAt < 15_000 ->
        WorkerPhase("think", "compacting its context")
    seen.toolInputSince > 0 ->
        WorkerPhase("think", "writing a tool call ${seconds(seen.toolInputSince, now)}s (not streamed, uncounted)")
    seen.runningTool.isNotEmpty() ->
        WorkerPhase("tool", "running ${seen.runningTool} ${seconds(seen.toolStartedAt, now)}s")
    seen.lastChunkAt > 0 && now - seen.lastChunkAt <= 5000 ->
        WorkerPhase("stream", "streaming")
    seen.isReasoning ->
        WorkerPhase("think", "reasoning ${seconds(seen.reasoningSince, now)}s (events are sparse)")
    seen.stepStartedAt > 0 && seen.firstTokenAt == 0L ->
        WorkerPhase("wait", "request sent ${seconds(seen.stepStartedAt, now)}s ago, no first token")
    else -> quietPhase(seen, now)
}

private fun retryPhase(seen: WorkerActivity, now: Long): WorkerPhase {
    val timing =
        if (seen.retryDueAt > now) " in ${(seen.retryDueAt - now) / 1000}s"
        else " (${seconds(seen.retryReportedAt, now)}s ago)"
    val error = seen.retryError.removePrefix("provider.")
    return WorkerPhase("retry", "retry #${seen.retryAttempt} $error$timing")
}

private fun quietPhase(seen: WorkerActivity, now: Long): WorkerPhase {
    val quiet = seconds(maxOf(seen.lastActivityAt, seen.lastChunkAt, seen.usageUpdatedAt), now)
    return if (quiet < 20) WorkerPhase("stream", "between chunks (${quiet}s)")
    else WorkerPhase("silent", "connected, no events for ${quiet}s")
}

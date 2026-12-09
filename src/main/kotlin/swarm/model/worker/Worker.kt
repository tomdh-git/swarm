package swarm.model.worker

import java.io.File
import kotlinx.coroutines.sync.Mutex

/**
 * One agent working on one job. The opencode session stays the source of truth; these are the facts the supervisor
 * needs to decide what to do with it. What the model is doing right now is in [activity].
 */
class Worker(
    /** the opencode session id */
    val id: String,
    /** the job's name */
    val name: String,
    /** the progress file the agent writes; it carries the state from one session to the next */
    val progressFile: File,
    /** when this run of the job began; a replacement session and a daemon restart keep it */
    val startedAt: Long = System.currentTimeMillis(),
) {
    /** time since then in which the job could not work: its provider was waiting out a limit */
    @Volatile var pausedMs = 0L
    /** when the regular check last looked at it */
    @Volatile var lookedAt = System.currentTimeMillis()

    /** how long the job has had to do its work */
    fun workedMs(now: Long): Long = now - startedAt - pausedMs

    val activity = WorkerActivity()

    /** one decision at a time per worker */
    val lock = Mutex()
    /** generating now, synced from the session */
    @Volatile var running = false
    @Volatile var done = false
    /** the supervisor interrupted it, so the "interrupted" event is expected */
    @Volatile var stopping = false
    /** a decision was asked for while one was being made */
    @Volatile var decideAgain = false

    @Volatile var sendsWithoutProgress = 0
    @Volatile var tokensAtSend = 0L
    @Volatile var progressFileAtSend = 0L
    @Volatile var automaticContinues = 0
    @Volatile var stallKicks = 0
    @Volatile var failuresInARow = 0
    @Volatile var toolFailuresInARow = 0
    @Volatile var lastSendAt = 0L
    /** do not send before this */
    @Volatile var retryNotBefore = 0L
    @Volatile var subagentsSpawned = 0
    @Volatile var contextTokens = 0L
    /** added to the next prompt after a stall kick, then cleared */
    @Volatile var stallAdvice = ""
}

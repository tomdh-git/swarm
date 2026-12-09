package swarm.model.task

import java.io.File
import kotlinx.coroutines.sync.Mutex

/**
 * A supervised session that is not a checklist job (an engineering task, research, anything). It belongs to a named
 * group, so the status shows it apart. It takes no job slot, skips the checklist checks and never queues again.
 *
 * It is done when its progress file says so, or when a turn succeeded and no file is tracked.
 */
class DelegatedTask(
    /** the opencode session id */
    val id: String,
    val name: String,
    val group: String,
    val file: File?,
) {
    /** one decision at a time per task */
    val lock = Mutex()
    @Volatile var running = false
    @Volatile var done = false
    @Volatile var stopping = false
    /** the last turn ended cleanly, so nothing needs restarting unless the file says it is not done */
    @Volatile var succeeded = false
    @Volatile var failuresInARow = 0
    @Volatile var stallKicks = 0
    @Volatile var reminders = 0
    @Volatile var retryNotBefore = 0L
    @Volatile var lastSendAt = 0L
    @Volatile var lastActivityAt = System.currentTimeMillis()
    @Volatile var lastError = ""
}

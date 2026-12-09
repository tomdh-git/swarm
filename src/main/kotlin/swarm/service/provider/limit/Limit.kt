package swarm.service.provider.limit

import kotlinx.serialization.json.JsonObject

/**
 * The rule for how much a provider may be used. One class per behaviour; [swarm.service.provider.limit.LimitKind] lists them.
 *
 * The daemon and the workers only ever talk to this interface, so a provider with its own way of counting or
 * switching needs a class here and nothing anywhere else.
 */
interface Limit {
    /** no new request on this provider for now */
    val isPaused: Boolean
    /** the quota is gone: the provider is closed and its workers move to the default provider */
    val isUsedUp: Boolean get() = false
    /** when a used-up provider can work again (epoch ms), if its errors said so */
    val resetAt: Long? get() = null
    /** only [capacity] sessions generate at once, and each keeps its own retry timer */
    val pacesRequests: Boolean get() = false

    /** workers allowed at the moment, out of the provider's configured maximum */
    fun capacity(maximum: Int): Int = if (isUsedUp) 0 else maximum

    /** nothing can be done here right now */
    fun isOut(activeWorkers: Int): Boolean = isUsedUp || (isPaused && activeWorkers == 0)

    /** one line for the dashboard, or nothing */
    fun note(): String? = null

    /** a worker hit a quota or rate error, or the operator asked to move on (`force`) */
    suspend fun onLimitReached(reason: String, force: Boolean = false)

    /** once, when the daemon starts */
    suspend fun initialize() {}

    /** timers and the like; safe to call again and again */
    fun startBackgroundWork() {}

    /** one model request was sent to this provider, by a worker or by any other session */
    fun onModelRequest(fromWorker: Boolean) {}

    /** the daemon's regular round */
    suspend fun maintain(activeWorkers: Int, maximum: Int) {}

    /** what is known about each account, for the status report */
    fun accountSummary(): JsonObject? = null
}

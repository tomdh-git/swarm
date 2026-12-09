package swarm.service.provider.limit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import swarm.support.Logger

/**
 * For a provider with a request limit and no spare keys. A limit takes one session off the cap (never below 3, or
 * the maximum if that is smaller) and pauses the provider 30 s; every 3 minutes without a limit adds one back. A burst
 * of errors within 90 s counts once.
 */
class AdaptiveLimit(
    private val id: String,
    private val max: Int,
    start: Int,
) : Limit {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var current = minOf(max, start)
    @Volatile private var limitAt = 0L
    @Volatile private var growing = false

    @Volatile override var isPaused = false
        private set

    override val pacesRequests = true

    override fun capacity(maximum: Int) = current

    override fun note() = if (isPaused) "hit a request limit: new units wait 30 s" else null

    override suspend fun onLimitReached(reason: String, force: Boolean) = shrink(reason)

    @Synchronized
    private fun shrink(reason: String) {
        val now = System.currentTimeMillis()
        startBackgroundWork()
        if (now - limitAt < 90_000) {
            limitAt = maxOf(limitAt, now - 60_000)
            return
        }
        limitAt = now
        val before = current
        current = maxOf(minOf(3, max), before - 1)
        isPaused = true
        Logger.say("${id.uppercase()} limit (${reason.take(160)}): cap $before -> $current")
        scope.launch {
            delay(30_000)
            isPaused = false
        }
    }

    @Synchronized
    override fun startBackgroundWork() {
        if (growing) return
        growing = true
        scope.launch {
            while (true) {
                delay(GROW_EVERY_MS)
                if (System.currentTimeMillis() - limitAt >= GROW_EVERY_MS && current < max) {
                    current++
                    Logger.say("${id.uppercase()} cap grows to $current")
                }
            }
        }
    }

    private companion object {
        const val GROW_EVERY_MS = 180_000L
    }
}

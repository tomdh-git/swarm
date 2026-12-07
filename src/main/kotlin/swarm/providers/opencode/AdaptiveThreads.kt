package swarm.providers.opencode

import swarm.core.Log
import kotlinx.coroutines.*

/** For a provider with a request limit and no spare keys: a limit takes one session off the cap (never below 3, or the maximum if that is smaller) and
 *  pauses the provider 30 s; every 3 minutes without a limit adds one back. A burst of errors within 90 s counts once. */
class AdaptiveThreads(private val id: String, private val max: Int, start: Int) : LimitPolicy {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var current = minOf(max, start)
    @Volatile private var limitAt = 0L
    @Volatile private var growing = false
    @Volatile override var paused = false; private set

    override fun cap(max: Int) = current
    override fun note() = if (paused) "hit a request limit: new units wait 30 s" else null

    override suspend fun onQuota(why: String, force: Boolean) = shrink(why)

    @Synchronized private fun shrink(why: String) {
        val now = System.currentTimeMillis()
        start()
        if (now - limitAt < 90_000) { limitAt = maxOf(limitAt, now - 60_000); return }
        limitAt = now
        val old = current; current = maxOf(minOf(3, max), old - 1)
        paused = true
        Log.say("${id.uppercase()} limit (${why.take(160)}): cap $old -> $current")
        scope.launch { delay(30_000); paused = false }
    }

    @Synchronized override fun start() {
        if (growing) return
        growing = true
        scope.launch { while (true) { delay(180_000); if (System.currentTimeMillis() - limitAt >= 180_000 && current < max) { current++; Log.say("${id.uppercase()} cap grows to $current") } } }
    }
}

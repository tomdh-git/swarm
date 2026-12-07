package swarm.providers.opencode

import swarm.core.Bus
import swarm.core.BusEvent
import swarm.core.Log
import swarm.opencode.OpenCode
import swarm.workers.Scheduler
import kotlinx.coroutines.*

/** For a provider opencode holds several keys for: a used-up free quota, or a second limit within an hour, activates the next key.
 *  When none is left the provider closes and its units move to the default provider. A first other limit only waits. */
class KeyRotation(private val id: String, private val label: String, private val provider: String) : LimitPolicy {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile override var paused = false; private set
    @Volatile override var usedUp = false; private set
    @Volatile private var limitAt = 0L
    @Volatile private var switchedAt = 0L
    private val used = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun note() = if (usedUp) "every $label key is used up" else if (paused) "waiting out a limit" else null

    override suspend fun onQuota(why: String, force: Boolean) = limit(why)

    @Synchronized private fun limit(why: String) {
        val now = System.currentTimeMillis()
        if (usedUp || paused || now - switchedAt < 45_000) return          // late errors of the previous key are not held against the new one
        val again = now - limitAt < 3_600_000; limitAt = now
        paused = true
        if (!USED_UP.containsMatchIn(why) && !again) {
            Log.say("$label limit (${why.take(160)}): its threads wait ${RETRY_MS / 1000} s")
            scope.launch { delay(RETRY_MS); paused = false; Log.say("$label retry: threads resumed"); Bus.emit(BusEvent.KeysRecovered) }
            return
        }
        scope.launch {
            delay(8000)                                                              // let the interrupts land
            val next = runCatching { nextKey() }.onFailure { Log.log("$id key switch failed", it.toString().take(120)) }.getOrNull()
            if (next != null) { switchedAt = System.currentTimeMillis(); limitAt = 0; paused = false; Log.say("$label key used up: now on key $next"); Bus.emit(BusEvent.KeysRecovered) }
            else { usedUp = true; paused = false; Log.say("$label: no key left, its threads stopped"); Scheduler.providerClosed(id) }
        }
    }

    /** mark the active credential used up and activate the next one in label order that was not used up lately; null when none is left. Keys are only compared, never logged or written. */
    private suspend fun nextKey(): String? {
        val groups = OpenCode.credentials().filter { it.integrationID == provider && it.key != null }.groupBy { it.key!! }.values
            .sortedBy { g -> g.first().label.filter { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE }
        if (groups.isEmpty()) return null
        val now = System.currentTimeMillis(); val cur = groups.indexOfFirst { g -> g.any { it.active } }
        if (cur >= 0) used[groups[cur].first().key!!] = now
        val order = if (cur < 0) groups else groups.drop(cur + 1) + groups.take(cur)
        val hit = order.firstOrNull { now - (used[it.first().key!!] ?: 0L) > FORGET_MS } ?: return null
        OpenCode.act("activate $id key ${hit.first().label}") { OpenCode.activateCredential(hit.first().id) }
        return hit.first().label
    }

    private companion object {
        const val RETRY_MS = 300_000L
        const val FORGET_MS = 12 * 3_600_000L
        val USED_UP = Regex("free-limit|free usage limit", RegexOption.IGNORE_CASE)
    }
}

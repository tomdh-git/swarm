package swarm.service.provider.limit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import swarm.model.event.DaemonEvent
import swarm.support.EventBus
import swarm.support.Logger
import java.time.Instant

/**
 * For a provider opencode holds several keys for. A used-up free quota, or a second limit within an hour, activates
 * the next key ([CredentialRotationService]). When none is left the provider closes and its units move to the default
 * provider. A first other limit only waits.
 */
class AccountRotationLimit(
    private val id: String,
    private val label: String,
    provider: String,
) : Limit {
    private val rotation = CredentialRotationService(id, provider)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile override var isPaused = false; private set
    @Volatile override var isUsedUp = false; private set
    @Volatile override var resetAt: Long? = null; private set
    @Volatile private var limitAt = 0L
    @Volatile private var switchedAt = 0L

    override fun note(): String? = when {
        isUsedUp -> "every $label key is used up"
        isPaused -> "waiting out a limit"
        else -> null
    }

    override suspend fun onLimitReached(reason: String, force: Boolean) = handle(reason)

    @Synchronized private fun handle(reason: String) {
        val now = System.currentTimeMillis()
        // kept even when this error is otherwise ignored: another report of the same limit may lack it
        retryAfterMs(reason)?.let { rotation.rememberReturn(now + it) }
        // late errors of the previous key are not held against the new one
        if (isUsedUp || isPaused || now - switchedAt < LATE_ERROR_MS) return

        val isSecondWithinAnHour = now - limitAt < 3_600_000
        limitAt = now
        isPaused = true
        if (USED_UP.containsMatchIn(reason) || isSecondWithinAnHour) moveToNextKey() else waitOut(reason)
    }

    private fun waitOut(reason: String) {
        Logger.say("$label limit (${reason.take(160)}): its threads wait ${RETRY_MS / 1000} s")
        scope.launch {
            delay(RETRY_MS)
            isPaused = false
            Logger.say("$label retry: threads resumed")
            EventBus.emit(DaemonEvent.KeysRecovered)
        }
    }

    private fun moveToNextKey() {
        scope.launch {
            delay(8000)      // let the interrupts land
            val next = activate(activeIsUsedUp = true)
            if (next == null) {
                close()
                return@launch
            }
            switchedAt = System.currentTimeMillis()
            limitAt = 0
            isPaused = false
            Logger.say("$label key used up: now on key $next")
            EventBus.emit(DaemonEvent.KeysRecovered)
        }
    }

    private fun close() {
        val back = rotation.earliestReturn
        resetAt = back
        isUsedUp = true
        isPaused = false
        val until = back?.let { " until ${Instant.ofEpochMilli(it)}" } ?: ""
        Logger.say("$label: no key left, its threads stopped$until")
        EventBus.emit(DaemonEvent.ProviderClosed(id))
        if (back != null) reopenAt(back)
    }

    /** by the wall clock, in short steps: one long delay would run late after the computer slept */
    private fun reopenAt(time: Long) {
        val due = time + 5_000
        scope.launch {
            while (System.currentTimeMillis() < due) delay(minOf(30_000L, due - System.currentTimeMillis()))
            val key = activate(activeIsUsedUp = false)
            isUsedUp = false
            resetAt = null
            limitAt = 0
            rotation.forgetReturn()
            Logger.say("$label limit reset" + (key?.let { ": on key $it" } ?: "") + ", threads resumed")
            EventBus.emit(DaemonEvent.KeysRecovered)
        }
    }

    private suspend fun activate(activeIsUsedUp: Boolean): String? =
        runCatching { rotation.activateNext(activeIsUsedUp) }
            .onFailure { Logger.log("$id key switch failed", it.toString().take(120)) }
            .getOrNull()

    companion object {
        private const val RETRY_MS = 300_000L
        private const val LATE_ERROR_MS = 45_000L
        private val USED_UP = Regex("free-limit|free usage limit|All fallbacks were exhausted", RegexOption.IGNORE_CASE)
        private val RETRY_AFTER = Regex("\"retryAfterMs\"\\s*:\\s*(\\d+)")

        /** the wait an error asks for: opencode puts it in the error as "retryAfterMs" */
        fun retryAfterMs(error: String): Long? =
            RETRY_AFTER.find(error)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }
    }
}

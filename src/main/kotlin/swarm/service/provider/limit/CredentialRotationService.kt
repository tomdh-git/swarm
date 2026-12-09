package swarm.service.provider.limit

import swarm.client.opencode.OpenCodeCredentialClient
import swarm.model.opencode.Credential
import swarm.support.ShadowMode
import java.util.concurrent.ConcurrentHashMap

/** Which of the keys opencode holds for one provider is next. Keys are only compared, never logged or written. */
class CredentialRotationService(
    private val limitId: String,
    private val openCodeProvider: String,
) {
    /** when the active key may be used again, as the last limit error told it */
    @Volatile private var activeFreeAt: Long? = null
    /** per key: the time from which it may be tried again */
    private val freeAt = ConcurrentHashMap<String, Long>()

    /** the first time any used-up key may be tried again */
    val earliestReturn: Long? get() = freeAt.values.minOrNull()

    fun rememberReturn(time: Long) {
        activeFreeAt = time
    }

    fun forgetReturn() {
        activeFreeAt = null
    }

    /** activate the next key in label order whose limit is over; its label, or null when none is left */
    suspend fun activateNext(activeIsUsedUp: Boolean): String? {
        val keys = keysInLabelOrder()
        if (keys.isEmpty()) return null
        val now = System.currentTimeMillis()
        val active = keys.indexOfFirst { entries -> entries.any { it.active } }
        if (activeIsUsedUp && active >= 0) {
            freeAt[keys[active].secret()] = activeFreeAt?.takeIf { it > now } ?: (now + FORGET_MS)
        }
        activeFreeAt = null

        val order = if (active < 0) keys else keys.drop(active + 1) + keys.take(active + 1)
        val next = order.firstOrNull { now >= (freeAt[it.secret()] ?: 0L) }?.first() ?: return null
        ShadowMode.act("activate $limitId key ${next.label}") { OpenCodeCredentialClient.activateCredential(next.id) }
        return next.label
    }

    /** one group per key, since a key may be stored more than once; ordered by the number in the label */
    private suspend fun keysInLabelOrder(): List<List<Credential>> =
        OpenCodeCredentialClient.credentials()
            .filter { it.integrationID == openCodeProvider && it.key != null }
            .groupBy { it.key!! }
            .values
            .sortedBy { entries -> entries.first().label.filter { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE }

    private fun List<Credential>.secret(): String = first().key!!

    companion object {
        /** how long a used-up key rests when its error did not say */
        const val FORGET_MS = 12 * 3_600_000L
    }
}

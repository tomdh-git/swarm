package swarm.model.account

import kotlinx.serialization.json.JsonObject
import toolkit.json.long
import toolkit.json.sub

/** One stored Kilo account. `raw` is the JSON as stored: only the fields we own are touched, so fields written by other tools survive. */
data class KiloAccount(
    val id: String,
    val label: String,
    val enabled: Boolean,
    val apiKey: String?,
    val raw: JsonObject,
) {
    val credentials: JsonObject? get() = raw.sub("credentials")
    val priority: Long get() = raw.long("priority") ?: 0
    val cooldownUntil: Long? get() = raw.long("cooldownUntil")
}

/** every stored Kilo account, and which one is in use */
data class KiloAccountList(
    val accounts: List<KiloAccount>,
    val activeId: String?,
) {
    val active: KiloAccount? get() = accounts.find { it.id == activeId }
}

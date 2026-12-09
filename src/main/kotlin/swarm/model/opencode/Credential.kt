package swarm.model.opencode

/** a key stored in the opencode service */
data class Credential(
    val id: String,
    val integrationID: String,
    val label: String,
    val active: Boolean,
    val key: String?,
)

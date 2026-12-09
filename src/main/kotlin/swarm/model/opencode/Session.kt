package swarm.model.opencode

import kotlinx.serialization.json.JsonObject
import toolkit.json.long
import toolkit.json.str
import toolkit.json.sub

data class Tokens(val input: Long = 0, val output: Long = 0) {
    val total get() = input + output
}

/** A session as opencode reports it. */
data class Session(
    val id: String,
    val title: String,
    val outcome: String?,
    val tokens: Tokens,
    val created: Long,
    val updated: Long,
    val busy: Long,
    val idle: Long,
    val archivedAt: Long?,
    val parentID: String?,
    val provider: String = "",
) {
    val archived get() = archivedAt != null

    /** the live signal: `outcome` keeps the last result between turns, "busy later than idle" does not */
    val generating get() = outcome == "running" || busy > idle

    companion object {
        fun parse(session: JsonObject): Session {
            val time = session.sub("time")
            val tokens = session.sub("tokens")
            return Session(
                id = session.str("id") ?: "",
                title = session.str("title") ?: "",
                outcome = session.str("outcome"),
                tokens = Tokens(tokens?.long("input") ?: 0, tokens?.long("output") ?: 0),
                created = time?.long("created") ?: 0,
                updated = time?.long("updated") ?: 0,
                busy = time?.long("busy") ?: 0,
                idle = time?.long("idle") ?: 0,
                archivedAt = time?.long("archived"),
                parentID = session.str("parentID"),
                provider = session.sub("model")?.str("providerID") ?: "",
            )
        }
    }
}

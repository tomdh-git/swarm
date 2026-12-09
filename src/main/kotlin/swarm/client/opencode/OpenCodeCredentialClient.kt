package swarm.client.opencode

import kotlinx.serialization.json.JsonArray
import swarm.client.opencode.OpenCodeConnection.data
import swarm.client.opencode.OpenCodeConnection.encode
import swarm.client.opencode.OpenCodeConnection.get
import swarm.client.opencode.OpenCodeConnection.post
import swarm.model.opencode.Credential
import toolkit.json.bool
import toolkit.json.jsonOf
import toolkit.json.obj
import toolkit.json.str
import toolkit.json.sub

/** The keys the opencode service itself uses. */
object OpenCodeCredentialClient {
    suspend fun credentials(): List<Credential> {
        val answer = data(get("/api/credential")) as? JsonArray ?: return emptyList()
        return answer.mapNotNull { it.obj() }.mapNotNull { entry ->
            val id = entry.str("id") ?: return@mapNotNull null
            Credential(
                id = id,
                integrationID = entry.str("integrationID") ?: "",
                label = entry.str("label") ?: "",
                active = entry.bool("active") ?: false,
                key = entry.sub("value")?.str("key"),
            )
        }
    }

    suspend fun activateCredential(id: String) {
        post("/api/credential/${encode(id)}/activate")
    }

    suspend fun createCredential(integrationId: String, label: String, key: String) {
        val body = jsonOf(
            "integrationID" to integrationId,
            "label" to label,
            "value" to jsonOf("type" to "key", "key" to key),
            "activate" to true,
        )
        post("/api/credential", body)
    }
}

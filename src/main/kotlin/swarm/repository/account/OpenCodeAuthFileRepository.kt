package swarm.repository.account

import kotlinx.serialization.json.JsonObject
import swarm.support.Settings
import toolkit.json.JsonFile
import java.io.File

/** auth.json, which the opencode command line reads. The running service has its own credential store. */
object OpenCodeAuthFileRepository {
    private val authFile = JsonFile(
        File(System.getenv("OCMCP_AUTH_JSON_PATH") ?: File(Settings.HOME, ".local/share/opencode/auth.json").path),
    )

    /** replace one provider's entry; the others are kept */
    fun save(providerId: String, credential: JsonObject) {
        val current = authFile.readObject() ?: JsonObject(emptyMap())
        authFile.write(JsonObject(current + (providerId to credential)))
    }
}

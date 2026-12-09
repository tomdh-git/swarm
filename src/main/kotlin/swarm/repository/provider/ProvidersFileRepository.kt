package swarm.repository.provider

import kotlinx.serialization.json.JsonObject
import toolkit.json.JsonFile
import swarm.support.Logger
import swarm.support.Settings
import java.io.File

/**
 * providers.json in the daemon folder: the one file that configures providers ("providers" for opencode ones, one
 * object per command-line tool).
 */
object ProvidersFileRepository {
    val file = File(Settings.STATE_DIRECTORY, "providers.json")
    private val store = JsonFile(file, JsonFile.PRETTY)

    fun read(): JsonObject {
        if (!file.exists()) return JsonObject(emptyMap())
        store.readObject()?.let { return it }
        Logger.log("providers.json unreadable")
        return JsonObject(emptyMap())
    }

    fun write(root: JsonObject) = store.write(root)
}

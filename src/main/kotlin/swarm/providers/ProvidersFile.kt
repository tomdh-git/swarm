package swarm.providers

import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import kotlinx.serialization.json.*
import java.io.File

/** providers.json in the daemon folder: the one file that configures providers ("providers" for opencode ones, one object per command-line tool). */
object ProvidersFile {
    val file = File(Config.DIR, "providers.json")
    private val pretty = Json { prettyPrint = true }

    fun read(): JsonObject {
        if (!file.exists()) return JsonObject(emptyMap())
        return runCatching { JSON.parseToJsonElement(file.readText()).jsonObject }.getOrElse { Log.log("providers.json unreadable", it.toString().take(80)); JsonObject(emptyMap()) }
    }
    fun write(root: JsonObject) = file.writeText(pretty.encodeToString(JsonObject.serializer(), root))
}

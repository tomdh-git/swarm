package swarm.repository.review

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import swarm.model.review.CachedGate
import toolkit.json.JsonFile
import swarm.support.Logger
import swarm.support.Settings
import toolkit.json.toJsonElement
import java.io.File

/**
 * docs/progress/gate/tickcache.json: the last gate verdict per item and the file state it was measured on.
 * Same format as before; the daemon is its only writer.
 */
object TickCacheRepository {
    private val store get() = JsonFile(File(Settings.PROGRESS_DIRECTORY, "gate/tickcache.json"))

    @Synchronized
    fun get(id: String): CachedGate? {
        val entry = load()[id] as? JsonArray ?: return null
        return runCatching {
            CachedGate(
                key = entry[0].jsonPrimitive.content,
                ok = entry[1].jsonPrimitive.boolean,
                line = entry[2].jsonPrimitive.content,
            )
        }.getOrNull()
    }

    @Synchronized
    fun put(id: String, verdict: CachedGate) {
        val entry = listOf(verdict.key, verdict.ok, verdict.line).toJsonElement()
        store.write(JsonObject(load() + (id to entry)))
    }

    /** an unreadable cache is kept aside and started over */
    private fun load(): Map<String, JsonElement> {
        val file = store.file
        if (!file.exists()) return emptyMap()
        store.readObject()?.let { return it }
        Logger.log("tickcache unreadable, kept as tickcache.bad.json")
        runCatching { file.copyTo(File(file.parentFile, "tickcache.bad.json"), true) }
        return emptyMap()
    }
}

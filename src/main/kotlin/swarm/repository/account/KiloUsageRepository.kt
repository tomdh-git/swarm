package swarm.repository.account

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import swarm.support.Settings
import toolkit.json.JsonFile
import toolkit.json.jsonOf
import toolkit.json.toJsonElement
import java.io.File

/** kilo-usage.json: when each key was used in the last hour, so that a restart does not forget it. */
object KiloUsageRepository {
    private val usageFile get() = JsonFile(File(Settings.STATE_DIRECTORY, "kilo-usage.json"))

    fun save(requestTimes: Map<String, List<Long>>) {
        runCatching { usageFile.write(requestTimes.toJsonElement()) }
    }

    /** hand each key's stored times to `restore`; a missing or broken file restores nothing */
    fun load(restore: (label: String, times: List<Long>) -> Unit) {
        runCatching {
            usageFile.readObject()?.forEach { (label, times) -> restore(label, times.jsonArray.map { it.jsonPrimitive.long }) }
        }
    }
}

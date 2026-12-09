package swarm.repository.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import toolkit.json.bool
import toolkit.json.strings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.provider.commandline.CommandLineSettings
import toolkit.json.JsonFile
import swarm.support.Logger
import toolkit.json.long
import toolkit.json.str
import toolkit.json.sub

/** The command-line tools' part of providers.json, read again whenever the file changes. */
class CommandLineSettingsRepository(
    /** tool id to the entry a new file gets */
    private val defaults: Map<String, JsonObject>,
) {
    @Volatile private var settings: Map<String, CommandLineSettings> = emptyMap()
    @Volatile private var readAt = -1L

    /** the machine must have this much room before another worker starts */
    @Volatile var minFreeMb = 1200L
        private set
    @Volatile var maxCpuPercent = 85L
        private set

    fun of(toolId: String): CommandLineSettings? = settings[toolId]

    @Synchronized
    fun reload() {
        val file = ProvidersFileRepository.file
        if (!file.exists()) writeDefaults()
        if (file.lastModified() == readAt) return
        val root = JsonFile(file).readObject() ?: return Logger.log("providers.json unreadable")
        readAt = file.lastModified()
        minFreeMb = root.long("minFreeMb") ?: 1200
        maxCpuPercent = root.long("maxCpuPct") ?: 85
        settings = defaults.keys.associateWith { parse(root.sub(it) ?: JsonObject(emptyMap())) }
    }

    /** change a tool's switches or ceiling in the file */
    @Synchronized
    fun update(toolId: String, enabled: Boolean?, max: Int?, signIn: Boolean?) {
        reload()
        val root = ProvidersFileRepository.read()
        val entry = (root[toolId] as? JsonObject).orEmpty().toMutableMap()
        enabled?.let { entry["enabled"] = JsonPrimitive(it) }
        max?.let { entry["max"] = JsonPrimitive(it.coerceIn(0, 8)) }
        signIn?.let { entry["signIn"] = JsonPrimitive(it) }
        ProvidersFileRepository.write(JsonObject(root + (toolId to JsonObject(entry))))
        readAt = -1
        reload()
    }

    private fun writeDefaults() {
        ProvidersFileRepository.write(buildJsonObject {
            put("minFreeMb", 1200)
            put("maxCpuPct", 85)
            for ((id, entry) in defaults) put(id, entry)
        })
    }

    private fun parse(entry: JsonObject) = CommandLineSettings(
        enabled = entry.bool("enabled") ?: false,
        signIn = entry.bool("signIn") ?: false,
        start = (entry.long("start") ?: 1).toInt(),
        max = (entry.long("max") ?: 1).toInt(),
        effort = entry.str("effort") ?: "medium",
        retryEffort = entry.str("retryEffort") ?: "high",
        model = entry.str("model"),
        timeoutMin = entry.long("timeoutMin") ?: 45,
        extraArgs = entry.strings("extraArgs"),
        prefer = entry.strings("prefer").ifEmpty { listOf("hydrogen", "flash") },
        rotate = entry.strings("rotate"),
    )
}

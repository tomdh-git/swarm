package swarm.service.provider

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.opencode.ModelRef
import swarm.model.provider.OpenCodeProvider
import swarm.model.provider.ProviderSettings
import swarm.repository.provider.ProvidersFileRepository
import swarm.service.provider.limit.LimitKind
import swarm.support.Settings
import toolkit.json.arr
import toolkit.json.str

/**
 * Every opencode provider, in the order free slots are filled, and which job runs on which.
 * The first one is the default. Built-in providers are below; "opencode" in providers.json changes them by id or
 * adds more. Read once, at start.
 */
class ProviderRegistry {
    companion object {
        private fun builtIn(maxrun: Int): List<JsonObject> = listOf(
            entry("kilo", "Kilo", "Kilo", "kilo", "kilo-auto/free", maxrun, LimitKind.KILO_ACCOUNTS),
            entry("requesty", "Req", "Requesty", "requesty", "nvidia/nemotron-3-ultra-550b-a55b", 0, LimitKind.REQUESTY_ACCOUNTS),
            entry("zen", "Zen", "OpenCode Zen", "opencode", "deepseek-v4.1-flash-free", 0, LimitKind.ACCOUNT_ROTATION),
        )

        private fun entry(id: String, label: String, title: String, provider: String, model: String, max: Int, limit: LimitKind) = buildJsonObject {
            put("id", id)
            put("label", label)
            put("title", title)
            put("provider", provider)
            put("model", model)
            put("max", max)
            put("limits", limit.configName)
        }

        /** the built-in entries overlaid with the configured ones (same id: field by field), then the new ones in file order */
        fun definitions(root: JsonObject, maxrun: Int): List<JsonObject> {
            val configured = root.arr("opencode")?.mapNotNull { it as? JsonObject }.orEmpty()
            val byId = LinkedHashMap<String, JsonObject>()
            for (definition in builtIn(maxrun) + configured) {
                val id = requireNotNull(definition.str("id")) { "a provider without an id: $definition" }
                byId[id] = JsonObject(byId[id].orEmpty() + definition)
            }
            return byId.values.toList()
        }

        fun build(definition: JsonObject): OpenCodeProvider {
            val settings = ProviderSettings.from(definition)
            return OpenCodeProvider(settings, settings.limit.create(settings))
        }
    }

    val all: List<OpenCodeProvider> by lazy { definitions(ProvidersFileRepository.read(), Settings.MAX_RUNNING).map(::build) }
    val default: OpenCodeProvider get() = all.first()

    /** job names on each provider but the default one, kept on disk so a restart keeps the assignment */
    private val assigned = ConcurrentHashMap<String, MutableSet<String>>()

    private fun assignmentFile(id: String) = File(Settings.STATE_DIRECTORY, "ocd-$id-units.txt")

    private fun jobsOn(id: String): MutableSet<String> = assigned.getOrPut(id) {
        ConcurrentHashMap.newKeySet<String>().apply {
            runCatching { addAll(assignmentFile(id).readLines().filter { it.isNotBlank() }) }
        }
    }

    fun providerOf(job: String): OpenCodeProvider = all.drop(1).firstOrNull { job in jobsOn(it.id) } ?: default

    fun isOnDefault(job: String): Boolean = providerOf(job) === default

    @Synchronized
    fun assign(job: String, provider: OpenCodeProvider) {
        for (candidate in all.drop(1)) {
            val jobs = jobsOn(candidate.id)
            val changed = if (candidate === provider) jobs.add(job) else jobs.remove(job)
            if (changed) runCatching { assignmentFile(candidate.id).writeText(jobs.joinToString("\n")) }
        }
    }

    fun modelFor(job: String): ModelRef = providerOf(job).modelFor(job)

    fun armOf(job: String): String = providerOf(job).trialArm(job)

    /** the provider that serves an opencode provider id */
    fun byModelProvider(openCodeProvider: String): OpenCodeProvider? =
        all.firstOrNull { it.model.providerID == openCodeProvider }
}

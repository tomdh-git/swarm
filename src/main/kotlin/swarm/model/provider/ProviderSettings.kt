package swarm.model.provider

import kotlinx.serialization.json.JsonObject
import swarm.service.provider.limit.LimitKind
import swarm.support.Settings
import toolkit.json.long
import toolkit.json.str

/** One entry of "opencode" in providers.json, read into types. */
data class ProviderSettings(
    val id: String,
    val label: String,
    val title: String,
    /** the provider's id inside opencode */
    val openCodeProvider: String,
    val model: String,
    val variant: String,
    val maximum: Int,
    val limit: LimitKind,
    /** workers to begin with, for limits that grow */
    val start: Int,
    val stallMs: Long,
    val maxContextTokens: Long,
    val staggerMs: Long,
    val trialModel: String?,
    val trialVariant: String,
    val trialPercent: Int,
) {
    companion object {
        fun from(entry: JsonObject): ProviderSettings {
            val id = requireNotNull(entry.str("id")) { "a provider without an id: $entry" }
            val label = entry.str("label") ?: id
            val maximum = (entry.long("max") ?: 0).toInt()
            return ProviderSettings(
                id = id,
                label = label,
                title = entry.str("title") ?: label,
                openCodeProvider = requireNotNull(entry.str("provider")) { "provider $id needs \"provider\" (the opencode provider id)" },
                model = requireNotNull(entry.str("model")) { "provider $id needs \"model\"" },
                variant = entry.str("variant") ?: "default",
                maximum = maximum,
                limit = LimitKind.named(id, entry.str("limits") ?: LimitKind.ADAPTIVE.configName),
                start = (entry.long("start") ?: maximum.toLong()).toInt(),
                stallMs = entry.long("stallS")?.times(1000) ?: Settings.STALL_MS,
                maxContextTokens = entry.long("ctxK")?.times(1000) ?: Settings.MAX_CONTEXT_TOKENS,
                staggerMs = (entry.long("staggerS") ?: 0) * 1000,
                trialModel = entry.str("abModel"),
                trialVariant = entry.str("abVariant") ?: "default",
                trialPercent = (entry.long("abPct") ?: 0).toInt(),
            )
        }
    }
}

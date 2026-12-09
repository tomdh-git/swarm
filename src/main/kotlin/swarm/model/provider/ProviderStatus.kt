package swarm.model.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import toolkit.json.JSON

enum class ProviderState(val reportedAs: String) {
    OK("ok"),
    OFF("off"),
    OUT("out"),
    MISSING("missing"),
}

/** One provider as the dashboard shows it. The JSON names are part of the HTTP interface. */
data class ProviderStatus(
    val id: String,
    val label: String,
    val title: String,
    val state: ProviderState,
    val running: Int,
    val target: Int,
    val maximum: Int,
    val model: String? = null,
    val note: String? = null,
    val resetAt: Long? = null,
    val retryAt: Long? = null,
    val usedPercent: Double? = null,
    val done: Int? = null,
    val failed: Int? = null,
    val tokens: Long? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("label", label)
        put("title", title)
        put("state", state.reportedAs)
        put("running", running)
        put("target", target)
        put("max", maximum)
        model?.let { put("model", it) }
        note?.let { put("note", it) }
        resetAt?.let { put("resetAt", it) }
        retryAt?.let { put("retryAt", it) }
        usedPercent?.let { put("usedPct", it) }
        done?.let { put("done", it) }
        failed?.let { put("failed", it) }
        tokens?.let { put("tokens", it) }
    }
}

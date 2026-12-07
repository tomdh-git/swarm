package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.str
import swarm.opencode.ModelRef

/** One argument of a tool, as Claude sees it. */
class Param(val name: String, val type: String, val description: String, val required: Boolean, val choices: List<String> = emptyList())

fun text(name: String, description: String) = Param(name, "string", description, required = true)
fun optionalText(name: String, description: String = "") = Param(name, "string", description, required = false)
fun optionalNumber(name: String, description: String = "") = Param(name, "number", description, required = false)
fun optionalFlag(name: String, description: String = "") = Param(name, "boolean", description, required = false)
fun optionalChoice(name: String, vararg choices: String) = Param(name, "string", "", required = false, choices.toList())

/** One tool Claude can call. `run` returns text, or JSON that is sent back pretty-printed; it throws to report a failure. */
class Tool(val name: String, val description: String, val params: List<Param>, val run: suspend (Arguments) -> Any) {
    fun describe() = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for (p in params) put(p.name, buildJsonObject {
                    put("type", p.type)
                    if (p.description.isNotEmpty()) put("description", p.description)
                    if (p.choices.isNotEmpty()) put("enum", JsonArray(p.choices.map { JsonPrimitive(it) }))
                })
            })
            put("required", JsonArray(params.filter { it.required }.map { JsonPrimitive(it.name) }))
        })
    }
}

fun tool(name: String, description: String, vararg params: Param, run: suspend (Arguments) -> Any) = Tool(name, description, params.toList(), run)

/** The arguments of one call. */
class Arguments(private val values: JsonObject) {
    fun optional(name: String): String? = values.str(name)
    fun required(name: String): String = optional(name) ?: throw IllegalArgumentException("missing argument: $name")
    fun flag(name: String): Boolean? = (values[name] as? JsonPrimitive)?.booleanOrNull
    fun number(name: String): Long? = (values[name] as? JsonPrimitive)?.doubleOrNull?.toLong()
}

/** "provider/model", "provider:model" or "provider/model:variant" */
fun parseModel(reference: String): ModelRef {
    val trimmed = reference.trim()
    val split = trimmed.indexOfFirst { it == '/' || it == ':' }
    if (split < 0) return ModelRef(trimmed, trimmed)
    val provider = trimmed.substring(0, split)
    val rest = trimmed.substring(split + 1)
    return ModelRef(rest.substringBefore(':'), provider, rest.substringAfter(':', "default"))
}

fun ModelRef.toJson() = buildJsonObject { put("id", id); put("providerID", providerID); put("variant", variant) }

fun ok(vararg fields: Pair<String, JsonElement>) = JsonObject(mapOf<String, JsonElement>("ok" to JsonPrimitive(true)) + fields)
fun json(value: String?): JsonElement = JsonPrimitive(value)

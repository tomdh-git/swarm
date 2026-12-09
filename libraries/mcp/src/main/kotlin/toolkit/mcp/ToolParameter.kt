package toolkit.mcp

import kotlinx.serialization.json.JsonObject

/** One argument of a tool, typed: inside the handler, `model()` reads its value. */
class ToolParameter<T>(
    val name: String,
    /** the JSON schema type */
    val type: String,
    val description: String,
    val required: Boolean,
    val choices: List<String> = emptyList(),
    val read: (JsonObject) -> T,
)

/** The arguments of one call, as the handler sees them. */
class ToolCall(private val arguments: JsonObject) {
    operator fun <T> ToolParameter<T>.invoke(): T = read(arguments)
}

package toolkit.mcp

import kotlinx.serialization.json.JsonObject
import toolkit.json.jsonOf

/** returns text, or JSON that is sent back pretty-printed; throws to report a failure */
typealias ToolHandler = suspend ToolCall.() -> Any

/** One tool Claude can call. */
class McpTool(
    val name: String,
    val description: String,
    private val parameters: List<ToolParameter<*>>,
    private val handler: ToolHandler,
) {
    suspend fun call(arguments: JsonObject): Any = ToolCall(arguments).handler()

    /** the entry of tools/list */
    fun describe() = jsonOf(
        "name" to name,
        "description" to description,
        "inputSchema" to jsonOf(
            "type" to "object",
            "properties" to parameters.associate { it.name to schemaOf(it) },
            "required" to parameters.filter { it.required }.map { it.name },
        ),
    )

    private fun schemaOf(parameter: ToolParameter<*>) = buildMap<String, Any> {
        put("type", parameter.type)
        if (parameter.description.isNotEmpty()) put("description", parameter.description)
        if (parameter.choices.isNotEmpty()) put("enum", parameter.choices)
    }
}

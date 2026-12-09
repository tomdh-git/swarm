package toolkit.mcp

import toolkit.json.bool
import toolkit.json.double
import toolkit.json.jsonOf
import toolkit.json.str

/**
 * How tools are declared:
 *
 *     fun fooTools() = toolSet {
 *         tool("foo_greet", "Say hello.") {
 *             val name = text("name", "Whom to greet")
 *             handle { "hello ${name()}" }
 *         }
 *     }
 */
fun toolSet(declare: ToolSetBuilder.() -> Unit): List<McpTool> = ToolSetBuilder().apply(declare).tools

/** `{"ok": true, ...}` */
fun success(vararg fields: Pair<String, Any?>) = jsonOf("ok" to true, *fields)

class ToolSetBuilder {
    val tools = mutableListOf<McpTool>()

    /** the block must end with `handle { }` */
    fun tool(name: String, description: String, define: ToolBuilder.() -> ToolHandler) {
        val builder = ToolBuilder()
        val handler = builder.define()
        tools += McpTool(name, description, builder.parameters, handler)
    }
}

class ToolBuilder {
    val parameters = mutableListOf<ToolParameter<*>>()

    fun handle(handler: ToolHandler): ToolHandler = handler

    fun text(name: String, description: String): ToolParameter<String> =
        add(ToolParameter(name, "string", description, required = true) {
            it.str(name) ?: throw IllegalArgumentException("missing argument: $name")
        })

    fun optionalText(name: String, description: String = ""): ToolParameter<String?> =
        add(ToolParameter(name, "string", description, required = false) { it.str(name) })

    fun optionalChoice(name: String, vararg choices: String): ToolParameter<String?> =
        add(ToolParameter(name, "string", "", required = false, choices.toList()) { it.str(name) })

    fun optionalNumber(name: String, description: String = ""): ToolParameter<Long?> =
        add(ToolParameter(name, "number", description, required = false) { it.double(name)?.toLong() })

    fun optionalFlag(name: String, description: String = ""): ToolParameter<Boolean?> =
        add(ToolParameter(name, "boolean", description, required = false) { it.bool(name) })

    private fun <T> add(parameter: ToolParameter<T>): ToolParameter<T> {
        parameters += parameter
        return parameter
    }
}

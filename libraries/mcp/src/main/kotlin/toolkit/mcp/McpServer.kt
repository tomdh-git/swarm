package toolkit.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import toolkit.json.JsonFile
import toolkit.text.SecretRedaction
import toolkit.json.jsonOf
import toolkit.json.str
import toolkit.json.sub

/** The MCP protocol over stdin and stdout: one JSON-RPC message per line. Only what a tool server needs. */
class McpServer(
    private val name: String,
    private val version: String,
    private val tools: List<McpTool>,
) {
    private val byName = tools.associateBy { it.name }

    /** the reply to one message, or null when the message wants none (a notification) */
    suspend fun reply(message: JsonObject): JsonObject? {
        val id = message["id"] ?: return null
        val params = message.sub("params") ?: JsonObject(emptyMap())
        val result = when (message.str("method")) {
            "initialize" -> initialize(params)
            "ping" -> jsonOf()
            "tools/list" -> jsonOf("tools" to tools.map { it.describe() })
            "tools/call" -> call(params)
            else -> return failure(id, -32601, "unknown method ${message.str("method")}")
        }
        return jsonOf("jsonrpc" to "2.0", "id" to id, "result" to result)
    }

    private fun initialize(params: JsonObject) = jsonOf(
        "protocolVersion" to (params.str("protocolVersion") ?: "2025-06-18"),
        "capabilities" to jsonOf("tools" to jsonOf()),
        "serverInfo" to jsonOf("name" to name, "version" to version),
    )

    /** a tool's failure is a normal result marked isError, with secrets removed: Claude reads it and decides what to do */
    private suspend fun call(params: JsonObject): JsonObject {
        val tool = byName[params.str("name")] ?: return content("unknown tool ${params.str("name")}", isError = true)
        return try {
            content(render(tool.call(params.sub("arguments") ?: JsonObject(emptyMap()))))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            content(SecretRedaction.redact(e.message ?: e.toString()), isError = true)
        }
    }

    private fun render(result: Any): String =
        if (result is JsonElement) JsonFile.PRETTY.encodeToString(JsonElement.serializer(), result)
        else result.toString()

    private fun content(text: String, isError: Boolean = false): JsonObject {
        val content = listOf(jsonOf("type" to "text", "text" to text))
        return if (isError) jsonOf("content" to content, "isError" to true) else jsonOf("content" to content)
    }

    private fun failure(id: JsonElement, code: Int, why: String) =
        jsonOf("jsonrpc" to "2.0", "id" to id, "error" to jsonOf("code" to code, "message" to why))
}

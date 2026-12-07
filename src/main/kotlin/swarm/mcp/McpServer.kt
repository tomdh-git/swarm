package swarm.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import swarm.core.JSON
import swarm.core.str
import swarm.core.sub

/** The MCP protocol over stdin and stdout: one JSON-RPC message per line. Only what a tool server needs. */
class McpServer(private val tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }

    /** the reply to one message, or null when the message wants none (a notification) */
    suspend fun reply(message: JsonObject): JsonObject? {
        val id = message["id"] ?: return null
        val params = message.sub("params") ?: JsonObject(emptyMap())
        val result: JsonElement = when (message.str("method")) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", params.str("protocolVersion") ?: "2025-06-18")
                put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
                put("serverInfo", buildJsonObject { put("name", "swarm"); put("version", "1.0.0") })
            }
            "ping" -> buildJsonObject {}
            "tools/list" -> buildJsonObject { put("tools", JsonArray(tools.map { it.describe() })) }
            "tools/call" -> call(params)
            else -> return error(id, -32601, "unknown method ${message.str("method")}")
        }
        return buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", result) }
    }

    /** a tool's failure is a normal result marked isError, with secrets removed: Claude reads it and decides what to do */
    private suspend fun call(params: JsonObject): JsonObject {
        val tool = byName[params.str("name")] ?: return text("unknown tool ${params.str("name")}", isError = true)
        return try {
            when (val out = tool.run(Arguments(params.sub("arguments") ?: JsonObject(emptyMap())))) {
                is String -> text(out)
                is JsonElement -> text(PRETTY.encodeToString(JsonElement.serializer(), out))
                else -> text(out.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            text(Secrets.redact(e.message ?: e.toString()), isError = true)
        }
    }

    private fun text(value: String, isError: Boolean = false) = buildJsonObject {
        put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", value) }) })
        if (isError) put("isError", true)
    }

    private fun error(id: JsonElement, code: Int, why: String) = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put("error", buildJsonObject { put("code", code); put("message", why) })
    }

    private companion object {
        val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }
    }
}

fun allTools(): List<Tool> = sessionTools() + agentTools() + kiloTools() + taskTools() + workerTools()

/** Read requests until stdin closes. Each one runs on its own, so a slow tool does not hold up a ping. */
fun serveMcp() {
    // stdout carries the protocol and nothing else: whatever else prints goes to stderr
    val out = System.out
    System.setOut(System.err)
    val server = McpServer(allTools())
    runBlocking {
        System.`in`.bufferedReader(Charsets.UTF_8).lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val message = runCatching { JSON.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEach
            launch(Dispatchers.IO) {
                val reply = server.reply(message) ?: return@launch
                synchronized(out) {
                    out.write((reply.toString() + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
    }
}

package toolkit.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import toolkit.json.JSON

/** Serves an MCP server over stdin and stdout until stdin closes. */
object McpStdio {
    /** each request runs on its own, so a slow tool does not hold up a ping */
    fun serve(server: McpServer) {
        // stdout carries the protocol and nothing else: whatever else prints goes to stderr
        val out = System.out
        System.setOut(System.err)
        runBlocking {
            System.`in`.bufferedReader(Charsets.UTF_8).lineSequence().forEach { line ->
                val message = parse(line) ?: return@forEach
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

    private fun parse(line: String): JsonObject? =
        if (line.isBlank()) null
        else runCatching { JSON.parseToJsonElement(line) }.getOrNull() as? JsonObject
}

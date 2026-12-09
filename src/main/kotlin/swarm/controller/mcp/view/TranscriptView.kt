package swarm.controller.mcp.view

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import toolkit.json.long
import toolkit.json.objects
import toolkit.json.str
import toolkit.json.sub

/** A session as a person would read it. */
object TranscriptView {
    private const val OUTPUT_LINES = 15
    private const val WIDTH = 160

    fun render(session: JsonObject, messages: JsonArray): String = buildString {
        heading(session)
        val ordered = messages.mapNotNull { it as? JsonObject }.sortedBy { it.sub("time")?.long("created") ?: 0 }
        if (ordered.isEmpty()) appendLine("(no messages)")
        for (message in ordered) if (message.str("type") != "idle") message(message)
    }

    private fun StringBuilder.heading(session: JsonObject) {
        val model = session.sub("model")?.let { "${it.str("providerID")}/${it.str("id")}" } ?: "default"
        val agent = session.str("agent") ?: "default"
        val outcome = session.str("outcome") ?: "no outcome yet"
        appendLine("# ${session.str("title") ?: "Untitled session"}")
        appendLine("${session.str("id")} · agent $agent · model $model · $outcome")
        appendLine(session.sub("location")?.str("directory") ?: "")
    }

    private fun StringBuilder.message(message: JsonObject) {
        appendLine().appendLine("## ${message.str("type") ?: "assistant"}")
        if (message["content"] is JsonArray) {
            for (part in message.objects("content")) part(part)
        } else {
            message.str("text")?.let { appendLine(it) }
        }
        message.sub("error")?.let { error ->
            val status = error.long("status") ?: error.str("type") ?: ""
            appendLine("ERROR $status: ${error.str("message") ?: "unknown"}")
        }
    }

    private fun StringBuilder.part(part: JsonObject) {
        when (part.str("type")) {
            "reasoning" -> thought(part.str("text")?.trim().orEmpty())
            "text" -> part.str("text")?.let { appendLine(it) }
            "tool" -> toolRun(part)
        }
    }

    private fun StringBuilder.thought(text: String) {
        if (text.isEmpty()) return
        text.lines().forEach { appendLine("> ${it.take(WIDTH)}") }
    }

    private fun StringBuilder.toolRun(part: JsonObject) {
        val state = part.sub("state") ?: JsonObject(emptyMap())
        val exit = state.sub("metadata")?.long("exit")?.let { "exit $it" } ?: state.str("status") ?: "completed"
        appendLine("[${part.str("name") ?: "tool"}, $exit]")
        commandOf(state)?.let { appendLine("  $ ${it.take(WIDTH)}") }
        output(state.objects("content").joinToString("\n") { it.str("text") ?: "" }.trim())
    }

    private fun commandOf(state: JsonObject): String? = when (val input = state["input"]) {
        is JsonObject -> input.str("command") ?: input.str("filePath") ?: input.str("path") ?: input.toString()
        is JsonPrimitive -> input.content
        else -> null
    }

    private fun StringBuilder.output(text: String) {
        if (text.isEmpty()) return
        val lines = text.lines()
        lines.take(OUTPUT_LINES).forEach { appendLine("  ${it.take(WIDTH)}") }
        if (lines.size > OUTPUT_LINES) appendLine("  ... ${lines.size - OUTPUT_LINES} more lines")
    }
}

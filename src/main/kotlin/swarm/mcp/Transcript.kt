package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.arr
import swarm.core.long
import swarm.core.str
import swarm.core.sub

/** A session as a person would read it. */
object Transcript {
    private const val OUTPUT_LINES = 15
    private const val WIDTH = 160

    fun render(session: JsonObject, messages: JsonArray): String = buildString {
        val model = session.sub("model")?.let { "${it.str("providerID")}/${it.str("id")}" } ?: "default"
        appendLine("# ${session.str("title") ?: "Untitled session"}")
        appendLine("${session.str("id")} · agent ${session.str("agent") ?: "default"} · model $model · ${session.str("outcome") ?: "no outcome yet"}")
        appendLine(session.sub("location")?.str("directory") ?: "")
        val ordered = messages.mapNotNull { it as? JsonObject }.sortedBy { it.sub("time")?.long("created") ?: 0 }
        if (ordered.isEmpty()) appendLine("(no messages)")
        for (m in ordered) if (m.str("type") != "idle") message(m)
    }

    private fun StringBuilder.message(m: JsonObject) {
        appendLine().appendLine("## ${m.str("type") ?: "assistant"}")
        val parts = m.arr("content")?.mapNotNull { it as? JsonObject }
        if (parts == null) m.str("text")?.let { appendLine(it) }
        for (part in parts.orEmpty()) {
            when (part.str("type")) {
                "reasoning" -> part.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { thought -> thought.lines().forEach { appendLine("> ${it.take(WIDTH)}") } }
                "text" -> part.str("text")?.let { appendLine(it) }
                "tool" -> toolRun(part)
            }
        }
        m.sub("error")?.let { appendLine("ERROR ${it.long("status") ?: it.str("type") ?: ""}: ${it.str("message") ?: "unknown"}") }
    }

    private fun StringBuilder.toolRun(part: JsonObject) {
        val state = part.sub("state") ?: JsonObject(emptyMap())
        val exit = state.sub("metadata")?.long("exit")?.let { "exit $it" } ?: state.str("status") ?: "completed"
        appendLine("[${part.str("name") ?: "tool"}, $exit]")
        val input = state["input"]
        val command = (input as? JsonObject)?.let { it.str("command") ?: it.str("filePath") ?: it.str("path") ?: it.toString() } ?: (input as? JsonPrimitive)?.content
        command?.let { appendLine("  $ ${it.take(WIDTH)}") }
        val output = state.arr("content")?.joinToString("\n") { (it as? JsonObject)?.str("text") ?: "" }?.trim().orEmpty()
        if (output.isEmpty()) return
        val lines = output.lines()
        lines.take(OUTPUT_LINES).forEach { appendLine("  ${it.take(WIDTH)}") }
        if (lines.size > OUTPUT_LINES) appendLine("  ... ${lines.size - OUTPUT_LINES} more lines")
    }
}

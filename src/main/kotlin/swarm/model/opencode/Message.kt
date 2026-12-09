package swarm.model.opencode

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import toolkit.json.long
import toolkit.json.objects
import toolkit.json.str
import toolkit.json.sub

enum class Role { USER, ASSISTANT, OTHER }

/** One message of a session's context. `content` stays raw: its size is the context estimate. */
data class Message(
    val role: Role,
    val created: Long,
    val completed: Long?,
    val content: JsonArray,
) {
    private val parts get() = content.mapNotNull { it as? JsonObject }

    val text: String
        get() = parts.filter { it.str("type") == "text" }.mapNotNull { it.str("text") }.joinToString("\n").trim()

    val usedQuestionTool: Boolean
        get() = parts.any { it.str("type") == "tool" && it.str("name").orEmpty().contains("question", ignoreCase = true) }

    /** about three and a half characters to a token */
    val approxTokens: Long get() = (content.toString().length / 3.5).toLong()

    companion object {
        fun parse(message: JsonObject) = Message(
            role = when (message.str("type")) {
                "user" -> Role.USER
                "assistant" -> Role.ASSISTANT
                else -> Role.OTHER
            },
            created = message.sub("time")?.long("created") ?: 0,
            completed = message.sub("time")?.long("completed"),
            content = message["content"] as? JsonArray ?: JsonArray(emptyList()),
        )
    }
}

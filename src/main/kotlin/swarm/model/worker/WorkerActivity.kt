package swarm.model.worker

import kotlinx.serialization.json.JsonObject
import swarm.model.opencode.OpenCodeEvent
import toolkit.json.str
import toolkit.json.sub

/**
 * What a session is doing right now. Every field is set from an opencode event; nothing is guessed from silence alone.
 */
class WorkerActivity {
    /** a few words for the dashboard, and the file concerned */
    @Volatile var doing = "working"
    @Volatile var file = ""
    @Volatile var lastTool = ""

    /** the last event of any kind, and the last one that showed the model at work */
    @Volatile var lastEventAt = System.currentTimeMillis()
    @Volatile var lastActivityAt = System.currentTimeMillis()
    @Volatile var lastActivityType = ""
    @Volatile var lastActivityTypeAt = 0L
    @Volatile var hasSeenEvent = false

    /** the live stream: characters received (about 4 per token) and when the last chunk came */
    @Volatile var streamedCharacters = 0L
    @Volatile var lastChunkAt = 0L
    @Volatile var reasoningChunks = 0L
    @Volatile var textChunks = 0L
    @Volatile var toolInputChunks = 0L

    /** the current model step */
    @Volatile var stepStartedAt = 0L
    @Volatile var firstTokenAt = 0L
    @Volatile var isReasoning = false
    @Volatile var reasoningSince = 0L
    @Volatile var runningTool = ""
    @Volatile var toolStartedAt = 0L
    @Volatile var toolInputSince = 0L
    @Volatile var isCompacting = false
    @Volatile var lastCompactionChunkAt = 0L
    @Volatile var usageUpdatedAt = 0L
    @Volatile var rawUsage = ""

    /** opencode's own retry, when one is under way */
    @Volatile var retryError = ""
    @Volatile var retryAttempt = 0
    @Volatile var retryReportedAt = 0L
    @Volatile var retryDueAt = 0L

    private var sampledCharacters = 0L
    private var sampledAt = System.currentTimeMillis()
    private var sampledRate = 0.0

    /** characters per second over the last few seconds, sampled at most every 4 s */
    @Synchronized
    fun charactersPerSecond(): Double {
        val now = System.currentTimeMillis()
        if (now - sampledAt >= 4000) {
            sampledRate = (streamedCharacters - sampledCharacters) * 1000.0 / (now - sampledAt)
            sampledCharacters = streamedCharacters
            sampledAt = now
        }
        return sampledRate
    }

    fun stepStarted() {
        val now = System.currentTimeMillis()
        isCompacting = false
        toolInputSince = 0
        stepStartedAt = now
        firstTokenAt = 0
        isReasoning = false
        runningTool = ""
        lastActivityAt = now
        doing = "waiting for the model"
    }

    fun retryScheduled(data: JsonObject) {
        val now = System.currentTimeMillis()
        retryError = data.sub("error")?.str("type") ?: "error"
        retryAttempt = data["attempt"]?.toString()?.toIntOrNull() ?: (retryAttempt + 1)
        retryReportedAt = now
        retryDueAt = data["at"]?.toString()?.toLongOrNull()?.takeIf { it > now } ?: 0L
    }

    /** an event that shows the model or a tool at work */
    fun record(event: OpenCodeEvent) {
        val now = System.currentTimeMillis()
        val type = event.type
        val data = event.data
        lastActivityAt = now
        hasSeenEvent = true
        when (type) {
            "session.reasoning.started" -> { isReasoning = true; reasoningSince = now }
            "session.reasoning.ended" -> isReasoning = false
            // opencode sends no chunks while the model writes a tool call's arguments (a whole file for write or edit)
            "session.tool.input.started" -> toolInputSince = now
            "session.tool.input.ended" -> toolInputSince = 0
            "session.compaction.delta" -> lastCompactionChunkAt = now
            "session.tool.called" -> { toolInputSince = 0; runningTool = data.str("name") ?: "tool"; toolStartedAt = now }
            "session.tool.success", "session.tool.failed" -> runningTool = ""
            "session.step.first-token" -> { firstTokenAt = now; retryError = "" }
            "session.step.ended" -> {
                isReasoning = false
                runningTool = ""
                toolInputSince = 0
                stepStartedAt = 0
                firstTokenAt = 0
                retryError = ""
            }
            "session.usage.updated" -> { usageUpdatedAt = now; rawUsage = data.toString().take(400) }
        }
        // the model moved on: reasoning is over even when no "ended" event came
        if (type.startsWith("session.text.") || type.startsWith("session.tool.input.")) isReasoning = false

        lastActivityType = type.removePrefix("session.")
        lastActivityTypeAt = now
        when (type) {
            "session.reasoning.delta" -> reasoningChunks++
            "session.text.delta" -> textChunks++
            "session.tool.input.delta" -> toolInputChunks++
        }
        if (type.endsWith(".delta")) {
            retryError = ""
            val text = listOf("delta", "text", "content", "input", "chunk").firstNotNullOfOrNull { data.str(it) }
            streamedCharacters += text?.length?.toLong() ?: 8L
            lastChunkAt = now
        }
    }
}

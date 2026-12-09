package swarm.service.task

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import swarm.repository.task.DelegatedTaskFileRepository
import swarm.service.provider.opencode.kilo.KiloAccountService
import swarm.service.session.SessionCommandService
import toolkit.text.SecretRedaction
import toolkit.json.jsonOf
import toolkit.json.str
import toolkit.json.sub

/** How a delegated task is going, read from its session. */
object TaskStatusService {
    suspend fun report(taskId: String): JsonObject {
        val task = DelegatedTaskFileRepository.find(taskId) ?: error("Task not found: $taskId")
        val sessionId = task.str("sessionId")!!
        val outcome = SessionCommandService.get(sessionId).str("outcome")
        val status = when (outcome) {
            "succeeded" -> "completed"
            "failed", "interrupted" -> outcome
            else -> "running"
        }
        val blocked = when (outcome) {
            "interrupted" -> "Session was interrupted"
            "failed" -> explainFailure(taskId, sessionId, task)
            else -> null
        }
        val fields = listOfNotNull(
            "status" to status,
            "taskId" to taskId,
            "sessionId" to sessionId,
            "directory" to task.str("directory"),
            blocked?.let { "blockingReason" to it },
            "lastEvents" to lastEvents(sessionId),
        )
        return jsonOf(*fields.toTypedArray())
    }

    /** only a Kilo quota or rate-limit failure justifies rotating the Kilo key, and only once; anything else is reported as it is */
    private suspend fun explainFailure(taskId: String, sessionId: String, task: JsonObject): String {
        if (task["rotated"] != null) return "Session failed"
        val explanation =
            if (!isKiloQuotaFailure(sessionId)) "Session failed (not a Kilo quota error, no Kilo key rotated). See lastEvents."
            else runCatching { KiloAccountService.rotate() }.fold(
                { "Session failed on a Kilo quota limit; the Kilo account was rotated. Delegate the task again." },
                { "Session failed; rotating the account failed: ${SecretRedaction.redact(it.message ?: "")}" },
            )
        DelegatedTaskFileRepository.update(taskId, mapOf("rotated" to JsonPrimitive(true)))
        return explanation
    }

    private suspend fun isKiloQuotaFailure(sessionId: String): Boolean {
        if (SessionCommandService.get(sessionId).sub("model")?.str("providerID") != "kilo") return false
        return SessionCommandService.messages(sessionId, 20, "desc").any { message ->
            val type = (message as? JsonObject)?.sub("error")?.str("type")
            type == "provider.quota" || type == "provider.rate-limit"
        }
    }

    private suspend fun lastEvents(sessionId: String): List<JsonObject> =
        SessionCommandService.messages(sessionId, 10, "desc").mapNotNull { it as? JsonObject }.map { message ->
            val summary = message.str("text") ?: message["content"]?.toString() ?: ""
            jsonOf("type" to message.str("type"), "summary" to summary.take(120))
        }
}

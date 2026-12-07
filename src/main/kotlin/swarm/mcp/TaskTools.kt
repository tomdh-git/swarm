package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.Config
import swarm.core.JSON
import swarm.core.str
import swarm.core.sub
import java.io.File
import java.util.UUID

/** The tasks Claude delegated, kept in the daemon's state folder so that a later session can ask about them. */
class TaskList(private val file: File) {
    private fun load(): List<JsonObject> = runCatching { JSON.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject } }.getOrDefault(emptyList())
    private fun save(tasks: List<JsonObject>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp-" + ProcessHandle.current().pid())
        temporary.writeText(JsonArray(tasks).toString())
        java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized fun find(id: String): JsonObject? = load().find { it.str("taskId") == id }
    @Synchronized fun add(fields: Map<String, String?>): String {
        val id = UUID.randomUUID().toString()
        val present = fields.filterValues { it != null }.mapValues { JsonPrimitive(it.value) }
        save(load() + JsonObject(present + ("taskId" to JsonPrimitive(id))))
        return id
    }
    @Synchronized fun update(id: String, fields: Map<String, JsonElement>) =
        save(load().map { if (it.str("taskId") == id) JsonObject(it + fields) else it })
}

private val delegated by lazy { TaskList(File(System.getenv("OCMCP_TASKS_REGISTRY") ?: File(Config.DIR, "mcp-tasks.json").path)) }

/** true only when the session ran on the Kilo provider and its error was a quota or rate limit */
private suspend fun isKiloQuotaFailure(sessionId: String): Boolean {
    val providerID = session(sessionId).sub("model")?.str("providerID")
    if (providerID != "kilo") return false
    return messages(sessionId, 20, "desc").mapNotNull { it as? JsonObject }.any { m ->
        val type = (m["error"] as? JsonObject)?.str("type")
        type == "provider.quota" || type == "provider.rate-limit"
    }
}

fun taskTools(): List<Tool> = listOf(
    tool("oc_delegate_task", "Delegate a task: create a session with the given agent and model and send it the instructions.",
        text("directory", "Working directory"), text("instructions", "Task instructions"),
        optionalText("agent", "Agent name to bind"), optionalText("model", "Model reference")) { a ->
        val directory = a.required("directory")
        val instructions = a.required("instructions")
        val session = createSession(directory, "Task: " + instructions.take(60), a.optional("agent"), a.optional("model"))
        prompt(session, instructions)
        val task = delegated.add(mapOf("sessionId" to session, "directory" to directory))
        ok("taskId" to json(task), "sessionId" to json(session), "status" to json("created"))
    },
    tool("oc_task_status", "Check a delegated task through its session. A failed one rotates the Kilo key once, since the usual cause is a rate limit.",
        text("taskId", "Task ID returned by oc_delegate_task")) { a ->
        val id = a.required("taskId")
        val task = delegated.find(id) ?: error("Task not found: $id")
        val sessionId = task.str("sessionId")!!
        val outcome = session(sessionId).str("outcome")
        val status = when (outcome) { "succeeded" -> "completed"; "failed", "interrupted" -> outcome; else -> "running" }
        var blocked: String? = if (outcome == "interrupted") "Session was interrupted" else null
        if (outcome == "failed") {
            blocked = "Session failed"
            if (task["rotated"] == null) {
                // only a Kilo quota/rate-limit failure justifies rotating the Kilo key; anything else is reported as-is
                blocked = if (!isKiloQuotaFailure(sessionId)) {
                    "Session failed (not a Kilo quota error, no Kilo key rotated). See lastEvents."
                } else runCatching { rotateKiloAccount() }.fold(
                    { "Session failed on a Kilo quota limit; the Kilo account was rotated. Delegate the task again." },
                    { "Session failed; rotating the account failed: ${Secrets.redact(it.message ?: "")}" })
                delegated.update(id, mapOf("rotated" to JsonPrimitive(true)))
            }
        }
        buildJsonObject {
            put("status", status); put("taskId", id); put("sessionId", sessionId); put("directory", task.str("directory"))
            blocked?.let { put("blockingReason", it) }
            put("lastEvents", JsonArray(messages(sessionId, 10, "desc").mapNotNull { it as? JsonObject }.map { m ->
                buildJsonObject {
                    put("type", m.str("type"))
                    put("summary", (m.str("text") ?: m["content"]?.toString() ?: "").take(120))
                }
            }))
        }
    },
)

package swarm.repository.task

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import toolkit.json.JsonFile
import swarm.support.Settings
import toolkit.json.jsonOf
import toolkit.json.str
import java.io.File
import java.util.UUID

/** The tasks Claude delegated, kept in the daemon's state folder so that a later session can ask about them. */
object DelegatedTaskFileRepository {
    private val store by lazy {
        val path = System.getenv("OCMCP_TASKS_REGISTRY") ?: File(Settings.STATE_DIRECTORY, "mcp-tasks.json").path
        JsonFile(File(path))
    }

    @Synchronized
    fun find(taskId: String): JsonObject? = load().find { it.str("taskId") == taskId }

    /** returns the new task's id */
    @Synchronized
    fun add(sessionId: String, directory: String): String {
        val taskId = UUID.randomUUID().toString()
        save(load() + jsonOf("sessionId" to sessionId, "directory" to directory, "taskId" to taskId))
        return taskId
    }

    @Synchronized
    fun update(taskId: String, fields: Map<String, JsonElement>) {
        save(load().map { if (it.str("taskId") == taskId) JsonObject(it + fields) else it })
    }

    private fun load(): List<JsonObject> = (store.read() as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    private fun save(tasks: List<JsonObject>) = store.write(JsonArray(tasks))
}

package swarm.client.opencode

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import swarm.client.opencode.OpenCodeConnection.data
import swarm.client.opencode.OpenCodeConnection.encode
import swarm.client.opencode.OpenCodeConnection.get
import swarm.client.opencode.OpenCodeConnection.post
import swarm.model.opencode.Message
import swarm.model.opencode.ModelRef
import swarm.model.opencode.Session
import swarm.model.opencode.SessionForm
import swarm.support.Settings
import toolkit.http.JsonHttpException
import toolkit.json.bool
import toolkit.json.jsonOf
import toolkit.json.obj
import toolkit.json.objects
import toolkit.json.str

/** Sessions of the opencode service, and the questions they ask. */
object OpenCodeSessionClient {
    // ---- reading ----

    /** null when the session no longer exists: a normal answer, not a failure */
    suspend fun session(id: String): Session? = try {
        data(get("/api/session/$id"))?.obj()?.let(Session::parse)
    } catch (e: JsonHttpException) {
        if (e.status == 404) null else throw e
    }

    suspend fun sessions(): List<Session> =
        (data(get("/api/session")) as? JsonArray)?.mapNotNull { it.obj()?.let(Session::parse) }.orEmpty()

    suspend fun context(id: String): List<Message> {
        val items = when (val context = data(get("/api/session/$id/context"))) {
            is JsonArray -> context.toList()
            is JsonObject -> context.values.toList()
            else -> emptyList()
        }
        return items.mapNotNull { it.obj()?.let(Message::parse) }
    }

    // ---- changing ----

    /** a new session in the project folder, on this model; returns its id */
    suspend fun create(title: String, model: ModelRef): String {
        val body = jsonOf(
            "title" to title,
            "agent" to "general",
            "model" to model.toJson(),
            "location" to jsonOf("directory" to Settings.PROJECT_DIRECTORY.path.replace('\\', '/')),
        )
        val id = data(post("/api/session", body))?.obj()?.str("id") ?: error("create returned no session id")
        switchModel(id, model)
        return id
    }

    suspend fun switchModel(id: String, model: ModelRef) {
        post("/api/session/$id/model", jsonOf("model" to model.toJson()))
    }

    suspend fun prompt(id: String, text: String) {
        post("/api/session/$id/prompt", jsonOf("text" to text))
    }

    /** true when something was running */
    suspend fun interrupt(id: String): Boolean =
        post("/api/session/$id/interrupt")?.obj()?.bool("interrupted") ?: false

    suspend fun setArchived(id: String, archived: Boolean) {
        OpenCodeConnection.http.request("PATCH", "/api/session/$id", jsonOf("archived" to archived))
    }

    // ---- forms and permissions ----

    suspend fun forms(sessionId: String): List<SessionForm> {
        val answer = data(get("/api/session/$sessionId/form")) as? JsonArray ?: return emptyList()
        return answer.mapNotNull { it.obj() }
            .mapNotNull { form -> form.str("id")?.let { SessionForm(it, form.str("title") ?: "") } }
    }

    suspend fun cancelForm(sessionId: String, formId: String, message: String) {
        val path = "/api/session/$sessionId/form/${encode(formId)}?message=${encode(message)}"
        OpenCodeConnection.http.request("DELETE", path)
    }

    suspend fun replyPermission(sessionId: String, requestId: String, decision: String, message: String) {
        post(
            "/api/session/$sessionId/permission/${encode(requestId)}/reply",
            jsonOf("decision" to decision, "message" to message),
        )
    }
}

package swarm.mcp

import kotlinx.serialization.json.*
import swarm.opencode.OpenCode
import swarm.opencode.Service
import java.net.URLEncoder

/** a request to the OpenCode service, starting it first when it is not running */
suspend fun openCode(method: String, path: String, body: JsonElement? = null): JsonElement? {
    Service.ensure()
    return OpenCode.request(method, path, body)
}

fun query(vararg parts: Pair<String, Any?>): String {
    val present = parts.filter { it.second != null }
    if (present.isEmpty()) return ""
    return present.joinToString("&", "?") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v.toString(), "UTF-8") }
}

fun JsonElement?.data(): JsonElement = (this as? JsonObject)?.get("data") ?: this ?: JsonNull

suspend fun session(id: String): JsonObject = openCode("GET", "/api/session/$id").data().jsonObject
suspend fun messages(id: String, limit: Int, order: String): JsonArray =
    openCode("GET", "/api/session/$id/message" + query("limit" to limit, "order" to order)).data() as? JsonArray ?: JsonArray(emptyList())

/** create a session in `directory`, which the allow list must permit */
suspend fun createSession(directory: String, title: String?, agent: String?, model: String?, parent: String? = null): String {
    requireAllowedDirectory(directory)
    val body = buildJsonObject {
        title?.let { put("title", it) }
        agent?.let { put("agent", it) }
        model?.let { put("model", parseModel(it).toJson()) }
        parent?.let { put("parentID", it) }
        put("location", buildJsonObject { put("directory", directory) })
    }
    return openCode("POST", "/api/session", body).data().jsonObject.getValue("id").jsonPrimitive.content
}

suspend fun prompt(id: String, text: String) {
    openCode("POST", "/api/session/$id/prompt", buildJsonObject { put("text", text) })
}

private val sessionId = text("sessionID", "Session ID")

fun sessionTools(): List<Tool> = listOf(
    tool("oc_create_session", "Create a new OpenCode session in a directory.",
        text("directory", "Working directory for the session"), optionalText("title", "Session title"),
        optionalText("agent", "Agent name to bind"), optionalText("model", "Model reference, e.g. providerID/modelID")) { a ->
        val id = createSession(a.required("directory"), a.optional("title"), a.optional("agent"), a.optional("model"))
        ok("session" to session(id))
    },
    tool("oc_list_sessions", "List OpenCode sessions.",
        optionalNumber("limit"), optionalChoice("order", "asc", "desc"), optionalText("search"), optionalText("parentID"),
        optionalFlag("archived"), optionalText("directory"), optionalText("project"), optionalText("subpath"), optionalText("cursor")) { a ->
        val filters = listOf("order", "search", "parentID", "directory", "project", "subpath", "cursor").map { it to a.optional(it) }
        openCode("GET", "/api/session" + query(*(filters + ("limit" to a.number("limit")) + ("archived" to a.flag("archived"))).toTypedArray())) ?: JsonNull
    },
    tool("oc_get_session", "Get a session and its recent messages.", sessionId) { a ->
        val id = a.required("sessionID")
        buildJsonObject { put("session", session(id)); put("messages", messages(id, 50, "desc")) }
    },
    tool("oc_get_session_rendered", "Get a session's work rendered as readable text (thoughts, tool runs with their output and exit code, replies, errors) instead of raw JSON.", sessionId) { a ->
        val id = a.required("sessionID")
        Transcript.render(session(id), messages(id, 100, "asc"))
    },
    tool("oc_switch_model", "Switch the model of a session.", sessionId, text("model", "Model reference, e.g. providerID/modelID")) { a ->
        openCode("POST", "/api/session/${a.required("sessionID")}/model", buildJsonObject { put("model", parseModel(a.required("model")).toJson()) })
        ok("sessionID" to json(a.required("sessionID")), "model" to json(a.required("model")))
    },
    tool("oc_switch_agent", "Switch the agent of a session.", sessionId, text("agent", "Agent name")) { a ->
        openCode("POST", "/api/session/${a.required("sessionID")}/agent", buildJsonObject { put("agent", a.required("agent")) })
        ok("sessionID" to json(a.required("sessionID")), "agent" to json(a.required("agent")))
    },
    tool("oc_interrupt_session", "Interrupt a running session.", sessionId) { a ->
        val result = openCode("POST", "/api/session/${a.required("sessionID")}/interrupt")
        ok("sessionID" to json(a.required("sessionID")), "result" to (result ?: JsonNull))
    },
    tool("oc_delete_session", "Delete a session.", sessionId) { a ->
        openCode("DELETE", "/api/session/${a.required("sessionID")}")
        ok("sessionID" to json(a.required("sessionID")))
    },
)

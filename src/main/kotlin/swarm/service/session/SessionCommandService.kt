package swarm.service.session

import swarm.client.opencode.OpenCodeConnection
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import swarm.client.opencode.OpenCodeServiceClient
import swarm.model.opencode.ModelRef
import toolkit.json.jsonOf
import java.net.URLEncoder

/** What an operator asks of opencode sessions. The OpenCode service is started first when it is not running. */
object SessionCommandService {
    private suspend fun request(method: String, path: String, body: JsonElement? = null): JsonElement? {
        OpenCodeServiceClient.ensure()
        return OpenCodeConnection.http.request(method, path, body)
    }

    /** most answers wrap their payload in "data" */
    private fun JsonElement?.data(): JsonElement = (this as? JsonObject)?.get("data") ?: this ?: JsonNull

    private fun query(parameters: Map<String, Any?>): String {
        val present = parameters.filterValues { it != null }
        if (present.isEmpty()) return ""
        return present.entries.joinToString("&", prefix = "?") { (key, value) -> "${encode(key)}=${encode(value.toString())}" }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    // ---- reading ----

    suspend fun get(id: String): JsonObject = request("GET", "/api/session/$id").data().jsonObject

    suspend fun list(filters: Map<String, Any?>): JsonElement =
        request("GET", "/api/session" + query(filters)) ?: JsonNull

    suspend fun messages(id: String, limit: Int, order: String): JsonArray {
        val path = "/api/session/$id/message" + query(mapOf("limit" to limit, "order" to order))
        return request("GET", path).data() as? JsonArray ?: JsonArray(emptyList())
    }

    suspend fun agents(directory: String?): JsonElement =
        request("GET", "/api/agent" + query(mapOf("location[directory]" to directory))).data()

    // ---- changing ----

    /** create a session in `directory`, which the allow list must permit; returns its id */
    suspend fun create(directory: String, title: String?, agent: String?, model: String?, parent: String? = null): String {
        DirectoryAllowListService.require(directory)
        val fields = listOfNotNull(
            title?.let { "title" to it },
            agent?.let { "agent" to it },
            model?.let { "model" to ModelRef.parse(it).toJson() },
            parent?.let { "parentID" to it },
            "location" to jsonOf("directory" to directory),
        )
        val created = request("POST", "/api/session", jsonOf(*fields.toTypedArray()))
        return created.data().jsonObject.getValue("id").jsonPrimitive.content
    }

    suspend fun prompt(id: String, text: String) {
        request("POST", "/api/session/$id/prompt", jsonOf("text" to text))
    }

    suspend fun switchModel(id: String, model: String) {
        request("POST", "/api/session/$id/model", jsonOf("model" to ModelRef.parse(model).toJson()))
    }

    suspend fun switchAgent(id: String, agent: String) {
        request("POST", "/api/session/$id/agent", jsonOf("agent" to agent))
    }

    suspend fun interrupt(id: String): JsonElement? = request("POST", "/api/session/$id/interrupt")

    suspend fun delete(id: String) {
        request("DELETE", "/api/session/$id")
    }
}

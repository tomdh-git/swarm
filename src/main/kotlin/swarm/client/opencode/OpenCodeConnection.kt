package swarm.client.opencode

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import swarm.support.Settings
import toolkit.http.HttpEndpoint
import toolkit.http.JsonHttpClient
import toolkit.json.JSON
import toolkit.json.str
import java.io.File
import java.net.URLEncoder
import java.util.Base64

/**
 * The local opencode service: plain REST under /api with Basic auth. Address and password come from
 * ~/.local/state/opencode/service.json and are read again when the service restarts.
 */
object OpenCodeConnection {
    private val registration = File(Settings.HOME, ".local/state/opencode/service.json")

    val http = JsonHttpClient(::locate)

    private fun locate(): HttpEndpoint {
        val service = JSON.parseToJsonElement(registration.readText()) as JsonObject
        val url = service.str("url") ?: error("service.json has no url")
        val credentials = "opencode:" + (service.str("password") ?: "")
        val authorization = "Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray())
        return HttpEndpoint(url, mapOf("authorization" to authorization))
    }

    suspend fun get(path: String): JsonElement? = http.request("GET", path)

    suspend fun post(path: String, body: JsonElement? = null): JsonElement? = http.request("POST", path, body)

    /** most answers wrap their payload in "data" */
    fun data(answer: JsonElement?): JsonElement? = (answer as? JsonObject)?.get("data")

    /** for a value that goes into a path or query */
    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

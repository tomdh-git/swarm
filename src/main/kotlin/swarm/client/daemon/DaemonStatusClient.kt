package swarm.client.daemon

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import toolkit.json.JSON
import swarm.support.Settings
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Asking the running daemon, from the MCP process. */
object DaemonStatusClient {
    private val TIMEOUT = Duration.ofSeconds(5)
    private val http by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).build() }

    /** the daemon's /status, as it sends it */
    fun status(): JsonObject = try {
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${Settings.PORT}/status")).timeout(TIMEOUT).build()
        JSON.parseToJsonElement(http.send(request, HttpResponse.BodyHandlers.ofString()).body()).jsonObject
    } catch (e: IOException) {
        error("the daemon is not answering on ${Settings.PORT} (the keepalive restarts it within about a minute): $e")
    }
}

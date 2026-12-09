package toolkit.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import toolkit.json.JSON
import toolkit.json.str
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/** where a server is, and the headers every request to it carries */
data class HttpEndpoint(val baseUrl: String, val headers: Map<String, String> = emptyMap())

/** the server answered with an error status */
class JsonHttpException(val status: Int, val body: JsonObject?, message: String) : Exception(message)

/**
 * A client for one JSON server whose address or password can change while we run: `locate` reads the current one, and
 * is asked again after a refused or failed request.
 */
class JsonHttpClient(private val locate: () -> HttpEndpoint) {
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    @Volatile private var endpoint: HttpEndpoint? = null

    /** null for an empty answer; throws JsonHttpException on an error status */
    suspend fun request(method: String, path: String, body: JsonElement? = null, timeoutSeconds: Long = 60): JsonElement? =
        withContext(Dispatchers.IO) { send(method, path, body, timeoutSeconds) }

    /**
     * Read one connection of a server-sent event stream until it ends. A connection can die without ever closing, so
     * it is closed when nothing arrives for `silenceMs`.
     */
    suspend fun readEvents(path: String, silenceMs: Long, onSilence: () -> Unit, onData: (JsonObject) -> Unit) {
        coroutineScope {
            val request = builder(current(), path).header("accept", "text/event-stream").GET().build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofLines())
            if (response.statusCode() == 401) relocate()

            response.body().use { lines ->
                val heardAt = AtomicLong(System.currentTimeMillis())
                val watchdog = launch {
                    while (System.currentTimeMillis() - heardAt.get() < silenceMs) delay(5000)
                    onSilence()
                    lines.close()   // wakes the blocked read below
                }
                try {
                    for (line in lines.iterator()) {
                        heardAt.set(System.currentTimeMillis())
                        if (line.startsWith("data:")) parseObject(line.substring(5).trim())?.let(onData)
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        }
    }

    /** read the address and headers again */
    fun relocate(): HttpEndpoint = locate().also { endpoint = it }

    private fun current(): HttpEndpoint = endpoint ?: relocate()

    private fun builder(at: HttpEndpoint, path: String): HttpRequest.Builder {
        val builder = HttpRequest.newBuilder(URI(at.baseUrl + path))
        for ((name, value) in at.headers) builder.header(name, value)
        return builder
    }

    /** two tries: the second one with a freshly read endpoint */
    private fun send(method: String, path: String, body: JsonElement?, timeoutSeconds: Long): JsonElement? {
        var lastError: IOException? = null
        for (attempt in 0..1) {
            val at = if (attempt == 0) current() else relocate()
            val response = try {
                http.send(compose(at, method, path, body, timeoutSeconds), HttpResponse.BodyHandlers.ofString())
            } catch (e: IOException) {
                lastError = e
                continue
            }
            if (response.statusCode() == 401 && attempt == 0) continue   // the password changed: the server restarted
            if (response.statusCode() >= 400) throw failure(response)
            return if (response.body().isBlank()) null else JSON.parseToJsonElement(response.body())
        }
        throw lastError ?: IllegalStateException("request failed: $method $path")
    }

    private fun compose(at: HttpEndpoint, method: String, path: String, body: JsonElement?, timeoutSeconds: Long): HttpRequest {
        val builder = builder(at, path).timeout(Duration.ofSeconds(timeoutSeconds))
        if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build()
        return builder
            .header("content-type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
    }

    private fun failure(response: HttpResponse<String>): JsonHttpException {
        val body = parseObject(response.body())
        return JsonHttpException(response.statusCode(), body, body?.str("message") ?: response.body().take(200))
    }

    private fun parseObject(text: String): JsonObject? =
        runCatching { JSON.parseToJsonElement(text) }.getOrNull() as? JsonObject
}

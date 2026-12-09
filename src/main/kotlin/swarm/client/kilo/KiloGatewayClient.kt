package swarm.client.kilo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import swarm.model.account.KeyProbe
import toolkit.json.jsonOf
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/** Asks the Kilo gateway whether a key works, with a real and very small chat request. */
object KiloGatewayClient {
    private const val CHAT_URL = "https://api.kilo.ai/api/gateway/chat/completions"
    /** asked when the usual model is rate-limited upstream, which says nothing about the key */
    private const val SECOND_MODEL = "nvidia/nemotron-3.5-super-vl:free"
    private val TIMEOUT = Duration.ofSeconds(10)

    private val http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()

    private class Answer(val status: Int, val body: String = "")

    /** an HTTP status, or [KeyProbe.SLOW] / [KeyProbe.UNREACHABLE] */
    suspend fun probe(apiKey: String, model: String): Int = withContext(Dispatchers.IO) {
        val first = ask(apiKey, model)
        val modelIsBusy = first.status == 429 && "rate-limited upstream" in first.body
        if (modelIsBusy) ask(apiKey, SECOND_MODEL).status else first.status
    }

    private fun ask(apiKey: String, model: String): Answer = try {
        val body = jsonOf(
            "model" to model,
            "messages" to listOf(mapOf("role" to "user", "content" to "hi")),
            "max_tokens" to 3,
        )
        val request = HttpRequest.newBuilder(URI(CHAT_URL))
            .timeout(TIMEOUT)
            .header("authorization", "Bearer $apiKey")
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        Answer(response.statusCode(), response.body())
    } catch (_: HttpConnectTimeoutException) {
        Answer(KeyProbe.UNREACHABLE)
    } catch (_: HttpTimeoutException) {
        Answer(KeyProbe.SLOW)
    } catch (_: Exception) {
        Answer(KeyProbe.UNREACHABLE)
    }
}

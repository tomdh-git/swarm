package toolkit.http

import com.sun.net.httpserver.HttpExchange
import kotlinx.serialization.json.JsonElement
import toolkit.json.jsonOf

/** What a route handler answers with. */
sealed interface HttpAnswer {
    data class Json(val body: JsonElement, val status: Int = 200) : HttpAnswer

    data class Text(val text: String, val status: Int = 200) : HttpAnswer

    /** the handler keeps the connection and writes to it itself */
    class Stream(val write: (HttpExchange) -> Unit) : HttpAnswer
}

/** `{"ok": true, ...}` */
fun ok(vararg fields: Pair<String, Any?>) = HttpAnswer.Json(jsonOf("ok" to true, *fields))

fun json(body: JsonElement) = HttpAnswer.Json(body)

class HttpFailure(message: String, val status: Int) : RuntimeException(message)

/** stop handling and answer `{"error": message}` */
fun fail(message: String, status: Int = 400): Nothing = throw HttpFailure(message, status)

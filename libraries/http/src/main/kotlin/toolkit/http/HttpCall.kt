package toolkit.http

import com.sun.net.httpserver.HttpExchange
import kotlinx.serialization.json.JsonObject
import toolkit.json.JSON
import toolkit.json.bool
import toolkit.json.long
import toolkit.json.str
import toolkit.json.strings

/** One request, as a route handler reads it. */
class HttpCall(private val exchange: HttpExchange) {
    /** the JSON object in the request body, or null */
    val body: JsonObject? by lazy {
        runCatching { JSON.parseToJsonElement(exchange.requestBody.readBytes().toString(Charsets.UTF_8)) }
            .getOrNull() as? JsonObject
    }

    // ---- fields of the body ----

    fun text(name: String): String? = body?.str(name)

    fun number(name: String): Long? = body?.long(name)

    fun flag(name: String): Boolean? = body?.bool(name)

    fun list(name: String): List<String> = body?.strings(name).orEmpty()

    // ---- the query string ----

    fun query(name: String): String? =
        (exchange.requestURI.query ?: "")
            .split("&")
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter("=")
}

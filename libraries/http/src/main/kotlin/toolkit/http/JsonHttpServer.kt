package toolkit.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import toolkit.json.jsonOf
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * A JSON server on 127.0.0.1 only: finds the route, runs it, sends the answer.
 *
 *     class Health : HttpController {
 *         override fun Routes.routes() {
 *             get("/health") { ok() }
 *         }
 *     }
 *     JsonHttpServer(port = 8080, controllers = listOf(Health())).serve()
 */
class JsonHttpServer(
    private val port: Int,
    controllers: List<HttpController>,
) {
    private val routes = Routes(controllers)

    /** throws BindException when the port is taken */
    fun serve() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
        server.executor = Executors.newCachedThreadPool { task -> Thread(task).also { it.isDaemon = true } }
        server.createContext("/") { handle(it) }
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        try {
            send(exchange, answerTo(exchange))
        } catch (e: Exception) {
            runCatching { send(exchange, error(e.toString().take(200), 500)) }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun answerTo(exchange: HttpExchange): HttpAnswer {
        val handler = routes.find(exchange.requestMethod, exchange.requestURI.path)
            ?: return error("not found", 404)
        return try {
            runBlocking { HttpCall(exchange).handler() }
        } catch (e: HttpFailure) {
            error(e.message.orEmpty(), e.status)
        }
    }

    private fun error(message: String, status: Int) = HttpAnswer.Json(jsonOf("error" to message), status)

    private fun send(exchange: HttpExchange, answer: HttpAnswer) {
        when (answer) {
            is HttpAnswer.Stream -> answer.write(exchange)
            is HttpAnswer.Text -> write(exchange, answer.text, answer.status)
            is HttpAnswer.Json -> {
                exchange.responseHeaders.add("content-type", "application/json")
                write(exchange, answer.body.toString(), answer.status)
            }
        }
    }

    private fun write(exchange: HttpExchange, text: String, status: Int) {
        val bytes = text.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}

package toolkit.http

import com.sun.net.httpserver.HttpExchange
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/** A stream of events that any number of clients can listen to: `get("/events") { events.listen() }`. */
class ServerSentEvents {
    private val listeners = CopyOnWriteArrayList<LinkedBlockingQueue<String>>()

    fun send(event: String, data: String) {
        val message = "event: $event\ndata: ${data.replace("\n", " ")}\n\n"
        listeners.forEach { it.offer(message) }
    }

    /** the answer that holds the request open until the client goes away */
    fun listen(): HttpAnswer = HttpAnswer.Stream(::hold)

    private fun hold(exchange: HttpExchange) {
        exchange.responseHeaders.add("content-type", "text/event-stream")
        exchange.sendResponseHeaders(200, 0)
        val messages = LinkedBlockingQueue<String>()
        listeners.add(messages)
        try {
            exchange.responseBody.use { out ->
                while (true) {
                    out.write(messages.take().toByteArray())
                    out.flush()
                }
            }
        } finally {
            listeners.remove(messages)
        }
    }
}

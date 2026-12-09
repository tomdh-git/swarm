package swarm.client.opencode

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import swarm.model.opencode.OpenCodeEvent
import swarm.support.Logger
import java.io.IOException
import kotlin.system.exitProcess

/** The service's event stream, resubscribed forever. */
object OpenCodeEventClient {
    private const val SILENCE_MS = 60_000L   // the server sends a heartbeat every ~10 s, so this much silence means dead

    /**
     * Hand every event to `handler`, one at a time and in order. `onReconnect` is told after the stream ended whether
     * the service said it was shutting down. Never returns.
     */
    suspend fun listen(
        handler: suspend (OpenCodeEvent) -> Unit,
        onReconnect: suspend (shutdown: Boolean) -> Unit,
    ): Nothing = coroutineScope {
        var quickEnds = 0
        while (true) {
            val startedAt = System.currentTimeMillis()
            val shutdown = oneSubscription(handler)

            val lasted = System.currentTimeMillis() - startedAt
            if (lasted < 1000 && ++quickEnds > 5) {
                Logger.say("OCD event stream keeps closing, exiting")
                exitProcess(3)
            }
            if (lasted > 10_000) quickEnds = 0

            Logger.log("event stream ended, resubscribing")
            onReconnect(shutdown)
            delay(3000)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    /** true when the service announced a shutdown */
    private suspend fun CoroutineScope.oneSubscription(handler: suspend (OpenCodeEvent) -> Unit): Boolean {
        val events = Channel<OpenCodeEvent>(Channel.UNLIMITED)
        val reader = launch(Dispatchers.IO) { read(events) }
        var shutdown = false
        for (event in events) {
            deliver(event, handler)
            if (event is OpenCodeEvent.Shutdown) {
                shutdown = true
                Logger.say("opencode server shutting down: resubscribing in 5 s")
                reader.cancel()
                delay(5000)
                break
            }
        }
        reader.cancel()
        return shutdown
    }

    private suspend fun read(events: Channel<OpenCodeEvent>) {
        try {
            OpenCodeConnection.http.readEvents(
                path = "/api/event",
                silenceMs = SILENCE_MS,
                onSilence = { Logger.say("opencode event stream silent for ${SILENCE_MS / 1000} s: reconnecting") },
                onData = { events.trySend(OpenCodeEvent.parse(it)) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.log("event stream error", e.toString().take(140))
            if (e is IOException) runCatching { OpenCodeConnection.http.relocate() }
        } finally {
            events.close()
        }
    }

    private suspend fun deliver(event: OpenCodeEvent, handler: suspend (OpenCodeEvent) -> Unit) {
        try {
            handler(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.log("event handler error", event.type, e.toString().take(200))
        }
    }
}

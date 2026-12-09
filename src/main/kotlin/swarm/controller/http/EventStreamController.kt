package swarm.controller.http

import swarm.model.event.DaemonEvent
import toolkit.http.ServerSentEvents

/** /events: the daemon events a dashboard may want, as server-sent events. */
class EventStreamController {
    private val stream = ServerSentEvents()

    fun listen() = stream.listen()

    fun onDaemonEvent(event: DaemonEvent) {
        val name = when (event) {
            is DaemonEvent.UnitFinished -> "unit.finished"
            is DaemonEvent.UnitStarted -> "unit.started"
            DaemonEvent.QueueChanged -> "queue.changed"
            is DaemonEvent.KeyRotated -> "key.rotated"
            DaemonEvent.KeysExhausted -> "keys.exhausted"
            DaemonEvent.KeysRecovered -> "keys.recovered"
            else -> return
        }
        stream.send(name, event.toString())
    }
}

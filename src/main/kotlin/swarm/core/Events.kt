package swarm.core

import kotlinx.coroutines.flow.MutableSharedFlow

/** The internal bus: layers announce typed events, other layers react. Nothing polls. */
object Bus {
    val flow = MutableSharedFlow<BusEvent>(extraBufferCapacity = 256)
    fun emit(e: BusEvent) { flow.tryEmit(e) }
}

/** Typed internal bus events (what the layers tell each other). */
sealed interface BusEvent {
    data class UnitFinished(val name: String) : BusEvent
    data class UnitStarted(val name: String) : BusEvent
    data object QueueChanged : BusEvent
    data object ReviewRecorded : BusEvent
    data class KeyRotated(val label: String) : BusEvent
    data object KeysExhausted : BusEvent
    data object KeysRecovered : BusEvent
    data object OcReconnected : BusEvent
    data object OcShutdown : BusEvent
}

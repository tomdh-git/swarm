package swarm.model.event

/** Typed internal bus events (what the layers tell each other). */
sealed interface DaemonEvent {
    data class UnitFinished(val name: String) : DaemonEvent
    data class UnitStarted(val name: String) : DaemonEvent
    data object QueueChanged : DaemonEvent
    data object ReviewRecorded : DaemonEvent
    data class KeyRotated(val label: String) : DaemonEvent
    data object KeysExhausted : DaemonEvent
    data object KeysRecovered : DaemonEvent
    /** a provider picked which model it uses */
    data object ModelsChanged : DaemonEvent
    /** a provider has no account left */
    data class ProviderClosed(val providerId: String) : DaemonEvent
    data object OcReconnected : DaemonEvent
    data object OcShutdown : DaemonEvent
}

package toolkit.events

import kotlinx.coroutines.flow.MutableSharedFlow

/** Parts of a program announce events of one type, other parts collect them. Nothing polls. */
open class TypedEventBus<E>(buffer: Int = 256) {
    val flow = MutableSharedFlow<E>(extraBufferCapacity = buffer)

    /** never suspends; an event is dropped only when the buffer is full */
    fun emit(event: E) {
        flow.tryEmit(event)
    }
}

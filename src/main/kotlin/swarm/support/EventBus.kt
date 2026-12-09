package swarm.support

import swarm.model.event.DaemonEvent
import toolkit.events.TypedEventBus

/** The daemon's internal bus: layers announce typed events, other layers react. */
object EventBus : TypedEventBus<DaemonEvent>()

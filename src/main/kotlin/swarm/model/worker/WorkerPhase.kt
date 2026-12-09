package swarm.model.worker

/** What a worker is doing, for the dashboard. `kind` is one of the names the pane colours by. */
data class WorkerPhase(val kind: String, val label: String)

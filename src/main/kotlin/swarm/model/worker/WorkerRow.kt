package swarm.model.worker

data class WorkerRow(val id: String, val name: String, val file: String, val state: String, val startedAt: Long, val updatedAt: Long)

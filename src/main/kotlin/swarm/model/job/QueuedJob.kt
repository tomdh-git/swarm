package swarm.model.job

data class QueuedJob(val seq: Long, val id: String, val name: String, val file: String, val promptFile: String)

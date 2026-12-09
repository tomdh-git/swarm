package swarm.model.journal

data class JournalRow(val seq: Long, val ts: Long, val kind: String, val unit: String, val detail: String)

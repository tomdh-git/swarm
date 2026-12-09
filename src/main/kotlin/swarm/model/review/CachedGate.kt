package swarm.model.review

/** a compile check's verdict, and the file state (`key`) it was measured on */
data class CachedGate(val key: String, val ok: Boolean, val line: String)

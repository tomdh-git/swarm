package swarm.model.account

/** What one try of a key gave: an HTTP status, or one of the two values below when there was none. */
object KeyProbe {
    /** no connection */
    const val UNREACHABLE = 0
    /** connected but no answer in time: the model is busy, which says nothing against the key */
    const val SLOW = -1

    fun answered(status: Int): Boolean = status in 200..299

    /** the key itself was refused; such a key does not come back */
    fun refused(status: Int?): Boolean = status in 401..403
}

/** one line of a key audit */
data class KeyAuditResult(
    val id: String,
    val label: String,
    val status: Int,
) {
    val ok: Boolean get() = KeyProbe.answered(status)
}

package swarm.support

import swarm.repository.journal.JournalRepository

/** Observe-only mode: the daemon reads and decides, but changes nothing. */
object ShadowMode {
    /** every call that changes something goes through here: in shadow mode it only journals what it would do */
    suspend fun <T> act(what: String, change: suspend () -> T): T? {
        if (!Settings.SHADOW) return change()
        JournalRepository.add("would", "", what)
        return null
    }
}

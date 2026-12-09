package swarm.repository.nudge

import swarm.support.Settings
import java.io.File

/** Messages for workers, left as files: the daemon delivers the inbox, a worker's job picks up its hint. */
object NudgeInboxRepository {
    private val NAME = Regex("^(ALL|U-E[A-Za-z0-9.]+)$")

    /** the name becomes a file name */
    fun requireValidName(unit: String) {
        require(NAME.matches(unit) && ".." !in unit) { "unit must be ALL or U-E<ID>" }
    }

    /** for the daemon to send now */
    fun send(unit: String, message: String) {
        val inbox = File(Settings.STATE_DIRECTORY, "nudge-inbox").apply { mkdirs() }
        // written under another name first, so the daemon never reads half a message
        val temporary = File(inbox, "$unit.${System.currentTimeMillis()}.tmp")
        temporary.writeText(message)
        temporary.renameTo(File(inbox, temporary.nameWithoutExtension + ".txt"))
    }

    /** kept with the item; returns the item's id */
    fun addHint(unit: String, message: String): String {
        val id = unit.removePrefix("U-E")
        val hints = File(Settings.PROGRESS_DIRECTORY, "hints").apply { mkdirs() }
        File(hints, "$id.txt").appendText(message + "\n")
        return id
    }
}

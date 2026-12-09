package swarm.support

import swarm.repository.journal.JournalRepository
import java.io.File
import java.time.Instant

/** Three places a line can go: the log file, the journal the dashboard shows, and the console. */
object Logger {
    private val file get() = File(Settings.STATE_DIRECTORY, if (Settings.SHADOW) "ocd-shadow.log" else "ocd.log")

    /** the log file only: for detail */
    fun log(vararg parts: Any?) = write(parts.joinToString(" "))

    /** everywhere: a state change the operator should see */
    fun say(vararg parts: Any?) {
        val line = parts.joinToString(" ")
        publish("say", "", line, line)
    }

    /** everywhere, with its kind and whom it is about */
    fun note(kind: String, who: String, detail: String) = publish(kind, who, detail, "$kind $who $detail")

    private fun publish(kind: String, who: String, detail: String, line: String) {
        JournalRepository.add(kind, who, detail)
        write(line)
        println(line)
    }

    private fun write(line: String) {
        runCatching { file.appendText("${Instant.now()} $line\n") }
    }
}

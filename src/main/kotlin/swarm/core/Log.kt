package swarm.core

import swarm.daemon.Store
import java.io.File
import java.time.Instant

// ---- logging: journal (SQLite) + keeper-style log file + stdout
object Log {
    private val file get() = File(Config.DIR, if (Config.SHADOW) "ocd-shadow.log" else "ocd.log")
    private fun write(line: String) { try { file.appendText(Instant.now().toString() + " " + line + "\n") } catch (_: Exception) {} }
    fun log(vararg a: Any?) = write(a.joinToString(" "))
    /** state change / operator-visible line */
    fun say(vararg a: Any?) { val l = a.joinToString(" "); Store.journal("say", "", l); write(l); println(l) }
    fun note(kind: String, who: String, detail: String) { Store.journal(kind, who, detail); write("$kind $who $detail"); println("$kind $who $detail") }
}

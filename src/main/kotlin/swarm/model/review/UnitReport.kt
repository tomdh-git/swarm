package swarm.model.review

import java.io.File
import kotlinx.coroutines.*
import swarm.support.Settings
import toolkit.text.head

enum class Verdict { YES, NO }

/** what a unit's report claims: its CLOSES? verdict (if it has one) and whether it says it is finished */
data class Closes(val verdict: Verdict?, val done: Boolean)

object UnitReport {
    fun file(id: String) = File(Settings.PROGRESS_DIRECTORY, "oc_U-E$id.md")
    private val VERDICT = Regex("\\b(YES|NO)\\b")
    private val DONE = Regex("(?imd)(?:^|## NEXT[ \\t]*\\n?)DONE\\b")
    private val DONE_HEADING = Regex("(?md)^## DONE[ \\t]*$")
    private val GATE_CLAIM = Regex("(?md)GATE OK\\.?[ \\t]*$")

    fun closes(text: String): Closes {
        val k = text.lastIndexOf("CLOSES")
        val verdict = if (k < 0) null else VERDICT.find(text.substring(k).head(160))?.let { Verdict.valueOf(it.groupValues[1]) }
        val head = text.head(400)
        val done = DONE.containsMatchIn(head) ||
            // some units head their report "## DONE": that counts only beside an explicit CLOSES? YES
            (verdict == Verdict.YES && DONE_HEADING.containsMatchIn(head)) ||
            // some end a finished report with neither DONE nor a CLOSES line: their own "GATE OK" counts (the gate is run again before any tick)
            (verdict == null && text.startsWith("## NEXT") && GATE_CLAIM.containsMatchIn(text))
        return Closes(verdict, done)
    }
}

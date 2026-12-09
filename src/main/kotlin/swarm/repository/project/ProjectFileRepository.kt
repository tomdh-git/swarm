package swarm.repository.project

import swarm.repository.checklist.ChecklistRepository
import swarm.support.Logger
import swarm.support.Settings
import java.io.File

/** Files in the project that the daemon shares with the project's python tools. */
object ProjectFileRepository {
    private val NEXT = Regex("## NEXT\\b([\\s\\S]{0,400})")   // DONE may sit on the heading line or below it
    private val DONE = Regex("^\\s*[-:*]?\\s*(DONE\\b|unit complete|all (steps )?(complete|done))", RegexOption.IGNORE_CASE)

    private val WHOLE_FUNCTION = Regex("U-EX\\d+\\.([0-9a-f]+)")

    // ---- progress files ----

    /** the report says the unit is finished */
    fun isDone(report: File): Boolean = runCatching {
        val next = NEXT.find(report.readText())?.groupValues?.get(1) ?: return false
        DONE.containsMatchIn(next)
    }.getOrDefault(false)

    fun mtime(file: File): Long = file.lastModified()

    /** unit names (U-E<id>) whose checklist item is open */
    fun openItems(): Set<String> = ChecklistRepository.openIds().mapTo(HashSet()) { "U-E$it" }

    fun hintFile(unit: String) = progress("hints/" + unit.removePrefix("U-E") + ".txt")

    // ---- jobs that are given up ----

    /** how often the gate has found this unit's lift behaving unlike the game's function (tools/ctx/gate.py) */
    fun behaviourFailures(unit: String): Int {
        val rva = WHOLE_FUNCTION.matchEntire(unit)?.groupValues?.get(1) ?: return 0
        val failure = "\t$rva\tEQUIV DIFF"
        return runCatching { progress("gate/equiv_gate.tsv").readLines().count { failure in it } }.getOrDefault(0)
    }

    /** keep the item out of the queue until it gets a newer hint (needs_hint.txt, read by tools/nextitems.py) */
    fun park(unit: String, report: File) {
        progress("needs_hint.txt").appendText("${unit.removePrefix("U-E")}\t${System.currentTimeMillis() / 1000}\n")
        if (report.exists()) progress("reviewed.txt").appendText(unit + "\n")
    }

    // ---- starting a unit again ----

    /**
     * Rename the previous report of this item to oc_<unit>_rN.md, and consume the review that covered it
     * (append-only files, see tools/nextitems.py).
     */
    fun archivePrevOutput(unit: String, report: File) {
        try {
            if (report.exists()) renameAside(unit, report)
            consumeReviews(unit)
        } catch (e: Exception) {
            Logger.log("archivePrevOutput failed", unit, e.toString().take(100))
        }
    }

    private fun renameAside(unit: String, report: File) {
        val number = generateSequence(1) { it + 1 }.first { !progress("oc_${unit}_r$it.md").exists() }
        report.renameTo(progress("oc_${unit}_r$number.md"))
        Logger.log("archived previous output of", unit, "-> _r$number")
    }

    private fun consumeReviews(unit: String) {
        val consumed = progress("reviewed.consumed.txt")
        val unconsumed = mentions(progress("reviewed.txt"), unit) - mentions(consumed, unit)
        if (unconsumed <= 0) return
        consumed.appendText((unit + "\n").repeat(unconsumed))
        Logger.log("review consumed for", unit, "x$unconsumed")
    }

    private fun mentions(file: File, unit: String): Int =
        runCatching { file.readLines().count { it.trim() == unit } }.getOrDefault(0)

    private fun progress(name: String) = File(Settings.PROGRESS_DIRECTORY, name)
}

package swarm.core

import swarm.review.Checklist
import java.io.File

// ---- repo files shared with the python tools
object ProjectFiles {
    private val NEXT = Regex("## NEXT\\b([\\s\\S]{0,400})")          // DONE may sit on the heading line or below it
    private val DONE = Regex("^\\s*[-:*]?\\s*(DONE\\b|unit complete|all (steps )?(complete|done))", RegexOption.IGNORE_CASE)
    fun isDone(f: File): Boolean = try { NEXT.find(f.readText())?.groupValues?.get(1)?.let { DONE.containsMatchIn(it) } ?: false } catch (_: Exception) { false }
    fun mtime(f: File): Long = f.lastModified()
    /** unit names (U-E<id>) whose checklist item is open */
    fun openItems(): Set<String> = Checklist.openIds().mapTo(HashSet()) { "U-E$it" }
    fun hintFile(name: String) = File(Config.PROG, "hints/" + name.removePrefix("U-E") + ".txt")
    private fun count(f: File, name: String) = try { f.readLines().count { it.trim() == name } } catch (_: Exception) { 0 }
    /** unit start: archive the previous output of this item to oc_<name>_rN.md and consume the review that covered it (append-only files, see tools/nextitems.py) */
    fun archivePrevOutput(name: String, file: File) {
        try {
            if (file.exists()) { var k = 1; while (File(Config.PROG, "oc_${name}_r$k.md").exists()) k++; file.renameTo(File(Config.PROG, "oc_${name}_r$k.md")); Log.log("archived previous output of", name, "-> _r$k") }
            val net = count(File(Config.PROG, "reviewed.txt"), name) - count(File(Config.PROG, "reviewed.consumed.txt"), name)
            if (net > 0) { File(Config.PROG, "reviewed.consumed.txt").appendText((name + "\n").repeat(net)); Log.log("review consumed for", name, "x$net") }
        } catch (e: Exception) { Log.log("archivePrevOutput failed", name, e.toString().take(100)) }
    }
}

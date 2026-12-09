package swarm.repository.review

import swarm.model.checklist.ByteRange
import swarm.support.Settings
import toolkit.files.TextFile
import toolkit.text.hex
import java.io.File
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** The lifted sources under src/client/features/render/native. */
object NativeSourceRepository {
    private const val LINES_PER_BYTE = 0.05
    private val root get() = File(Settings.PROJECT_DIRECTORY, "src/client/features/render/native")

    /** what a gate verdict was measured on: modification times of the report and of every source named after the function */
    fun stamp(report: File, rva: String): String {
        val named = entries()
            .filter { it.name.contains(rva, ignoreCase = true) }
            .sortedBy { it.relativeTo(root).path }
            .toList()
        return (listOf(report) + named).joinToString("|") { (it.lastModified() / 1000).toString() }
    }

    /**
     * A chunk source that is mostly a list of call quotes passes liftcheck --range, so a minimum number of lines per
     * byte of code is required. Returns the complaint, or empty when it passes.
     */
    fun densityFail(range: ByteRange): String {
        val (source, lines) = chunkSources(range).firstOrNull() ?: return ""
        val bytes = hex(range.end) - hex(range.start)
        if (lines >= LINES_PER_BYTE * bytes) return ""
        return "chunk source ${source.name} has only $lines lines for $bytes bytes of code: it is a call-quote list, " +
            "not a translated body (need >= ${(LINES_PER_BYTE * bytes).toLong()} lines: every instruction translated)"
    }

    /** move a density-failed source to docs/progress/stubs (a unit that sees it just calls it done); the new path, or empty */
    fun stubAway(range: ByteRange): String {
        val (source, _) = chunkSources(range).firstOrNull() ?: return ""
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))
        val path = "docs/progress/stubs/${source.name}.$time"
        val target = File(Settings.PROJECT_DIRECTORY, path)
        target.parentFile.mkdirs()
        Files.move(source.toPath(), target.toPath())
        return path
    }

    /** every file and folder below the root, hidden ones left out */
    private fun entries(): Sequence<File> =
        root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it != root && !it.name.startsWith(".") }

    /** sources whose header carries the chunk marker of this range, with their line count */
    private fun chunkSources(range: ByteRange): Sequence<Pair<File, Int>> {
        val marker = "// CHUNK ${range.start}..${range.end}"
        return entries()
            .filter { it.isFile && it.name.endsWith(".cpp", ignoreCase = true) }
            .mapNotNull { file ->
                val lines = linesOf(file) ?: return@mapNotNull null
                if (lines.take(6).none { it.trim() == marker }) null else file to lines.size
            }
    }

    private fun linesOf(file: File): List<String>? {
        val text = runCatching { TextFile.read(file, CodingErrorAction.IGNORE) }.getOrNull() ?: return null
        return if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split("\n")
    }
}

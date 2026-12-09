package swarm.service.review

import swarm.model.checklist.ChecklistText
import swarm.model.review.ItemId
import swarm.support.Settings
import toolkit.files.TextFile
import toolkit.text.hex
import java.io.File

/** A .plan item is valid when its chunk table covers [start, end) without gaps, every chunk at most 0x1800 bytes. */
object ChunkPlanService {
    private const val LARGEST_CHUNK = 0x1800
    private val SPACE = Regex("\\s+")

    private data class Chunk(val start: Long, val end: Long)

    fun isValid(checklist: ChecklistText, item: ItemId.Plan): Boolean = runCatching {
        val range = checklist.rangeOf(item.raw, "split") ?: return false
        val chunks = chunksOf(item)
        chunks.isNotEmpty() &&
            chunks.first().start == hex(range.start) &&
            chunks.last().end == hex(range.end) &&
            chunks.zipWithNext().all { (first, next) -> first.end == next.start } &&
            chunks.all { it.end - it.start <= LARGEST_CHUNK }
    }.getOrDefault(false)

    private fun chunksOf(item: ItemId.Plan): List<Chunk> =
        TextFile.read(File(Settings.PROJECT_DIRECTORY, "docs/data/native_chunks/${item.rva}.tsv"))
            .split("\n")
            .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("0xSTART") }
            .map { line ->
                val columns = line.trim().split(SPACE)
                Chunk(hex(columns[0]), hex(columns[1]))
            }
}

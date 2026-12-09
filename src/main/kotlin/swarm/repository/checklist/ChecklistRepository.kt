package swarm.repository.checklist

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import swarm.model.checklist.ChecklistCounts
import swarm.model.checklist.ChecklistStatusBlock
import swarm.model.checklist.ChecklistText
import swarm.model.checklist.FunctionSizes
import swarm.model.review.ItemId
import swarm.repository.review.ReviewLedgerRepository
import swarm.support.Settings
import swarm.support.py
import toolkit.files.TextFile
import java.io.File
import java.time.LocalDate

/**
 * docs/RENDER_CHECKLIST.md. The daemon is its only writer: ticks, the STATUS block, and the tools that rewrite it
 * (started through [exclusive]).
 */
object ChecklistRepository {
    private val file get() = File(Settings.PROJECT_DIRECTORY, "docs/RENDER_CHECKLIST.md")
    private val goalCopy get() = File(Settings.PROJECT_DIRECTORY, "docs/RENDER_NATIVE_CHECKLIST.md")
    private val sizeFile get() = File(Settings.PROJECT_DIRECTORY, "docs/data/native_functions.tsv")

    private val writer = Mutex()
    private val fileAccess = Any()   // a reader in this process never sees a half-written file

    private val sizes by lazy { readSizes() }
    @Volatile private var countedAt = 0L
    @Volatile private var counted = ChecklistCounts(0, 0)

    // ---- reading ----

    fun text(): ChecklistText = ChecklistText(readFile())

    /** empty when the file cannot be read */
    fun openIds(): Set<String> = runCatching { text().openIds() }.getOrDefault(emptySet())

    /** ticked and open items, recounted only when the file changes */
    fun counts(): ChecklistCounts {
        val changedAt = file.lastModified()
        if (changedAt != countedAt) {
            runCatching {
                counted = text().counts()
                countedAt = changedAt
            }
        }
        return counted
    }

    /** the function's size in bytes for an item id, or null */
    fun sizeOf(itemId: String): Long? = sizes.of(itemId)

    // ---- writing, always under `writer` ----

    /** record reviews and recompute the STATUS block; returns the summary line */
    suspend fun update(note: String?, reviewed: List<String> = emptyList()): String =
        writer.withLock { publish(readFile(), note, reviewed) }

    /** flip an open item to done and record its unit as reviewed; false when the item was not open */
    suspend fun tick(item: ItemId, note: String): Boolean = writer.withLock {
        val ticked = text().ticked(item.raw, note) ?: return@withLock false
        publish(ticked, "tick ${item.raw}", listOf(item.unit))
        true
    }

    /** flip a done item back to open; false when the item was not done */
    suspend fun reopen(item: ItemId, note: String): Boolean = writer.withLock {
        val reopened = text().reopened(item.raw, note) ?: return@withLock false
        publish(reopened, "reopen ${item.raw}", emptyList())
        true
    }

    /** run a tool that rewrites the checklist itself, with every other write held back */
    suspend fun <T> exclusive(rewrite: suspend () -> T): T = writer.withLock { rewrite() }

    // ---- the file ----

    private fun readFile(): String = synchronized(fileAccess) { TextFile.read(file) }

    private fun save(text: String) = synchronized(fileAccess) { TextFile.write(file, text) }

    private fun readSizes() = FunctionSizes(TextFile.read(sizeFile))

    private fun publish(text: String, note: String?, reviewed: List<String>): String {
        ReviewLedgerRepository.add(reviewed)
        val status = ChecklistStatusBlock.update(text, readSizes(), note, LocalDate.now())
        if (status == null) {
            // not the native checklist: the script still knows that layout
            save(text)
            return py(*listOfNotNull("tools/checklist_status.py", note).toTypedArray()).first.trim()
        }
        save(status.text)
        runCatching { goalCopy.writeBytes(file.readBytes()) }   // the goal-named copy, hard-linked into the mirror repository
        return status.summary
    }
}

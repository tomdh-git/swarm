package swarm.repository.review

import java.io.File
import swarm.support.Settings
import toolkit.files.TextFile
import swarm.support.py

/** The review ledger: a unit named here may be queued again (tools/nextitems.py nets it against reviewed.consumed.txt). Append-only. */
object ReviewLedgerRepository {
    private val file get() = File(Settings.PROGRESS_DIRECTORY, "reviewed.txt")
    @Synchronized fun add(units: List<String>) { if (units.isNotEmpty()) TextFile.append(file, units.joinToString("\n") + "\n") }
}

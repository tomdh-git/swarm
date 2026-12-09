package swarm.repository.journal

import swarm.repository.database.SwarmDatabase
import swarm.model.journal.JournalRow
import toolkit.sqlite.TableRepository
import toolkit.sqlite.text
import java.sql.ResultSet

/** What the daemon did and saw, shown on the dashboard. */
object JournalRepository : TableRepository<JournalRow>(
    database = SwarmDatabase,
    table = "journal",
    columns = "seq,ts,kind,unit,detail",
) {
    override fun read(row: ResultSet) = JournalRow(
        seq = row.getLong(1),
        ts = row.getLong(2),
        kind = row.getString(3),
        unit = row.text(4),
        detail = row.text(5),
    )

    /** never throws: a failed log line must not stop the work it describes */
    fun add(kind: String, who: String, detail: String) {
        runCatching {
            insert(
                "ts" to System.currentTimeMillis(),
                "kind" to kind,
                "unit" to who,
                "detail" to detail.take(600),
            )
        }
    }

    fun findRecent(limit: Int): List<JournalRow> = select("ORDER BY seq DESC LIMIT ?", limit)
}

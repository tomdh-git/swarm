package swarm.repository.worker

import swarm.repository.database.SwarmDatabase
import swarm.model.worker.WorkerRow
import toolkit.sqlite.TableRepository
import java.sql.ResultSet

/** The workers that have run, so a restart can take the live ones over again. */
object WorkerRepository : TableRepository<WorkerRow>(
    database = SwarmDatabase,
    table = "units",
    columns = "id,name,file,state,started_at,updated_at",
) {
    private const val LIVE = "state IN ('running','stuck')"

    override fun read(row: ResultSet) = WorkerRow(
        id = row.getString(1),
        name = row.getString(2),
        file = row.getString(3),
        state = row.getString(4),
        startedAt = row.getLong(5),
        updatedAt = row.getLong(6),
    )

    /** record a running worker; an earlier live one on the same job is retired first */
    fun saveRunning(id: String, jobName: String, progressFile: String, startedAt: Long) {
        val now = System.currentTimeMillis()
        transaction {
            update(
                where("name=? AND id<>? AND $LIVE", jobName, id),
                "state" to "retired",
                "updated_at" to now,
            )
            insertOrReplace(
                "id" to id,
                "name" to jobName,
                "file" to progressFile,
                "state" to "running",
                "started_at" to startedAt,
                "updated_at" to now,
            )
        }
    }

    fun setState(id: String, state: String) {
        update(
            where("id=?", id),
            "state" to state,
            "updated_at" to System.currentTimeMillis(),
        )
    }

    fun findLive(): List<WorkerRow> = select("WHERE $LIVE")

    /** note that the daemon is still watching this worker, and how long it has had to work */
    fun saveWorked(id: String, workedMs: Long) {
        val now = System.currentTimeMillis()
        update(
            where("id=?", id),
            "started_at" to now - workedMs,
            "updated_at" to now,
        )
    }

    /** how long it had worked when the daemon last watched it; the time the daemon was not running does not count */
    fun workedMs(id: String): Long {
        val row = select("WHERE id=?", id).firstOrNull() ?: return 0
        return if (row.startedAt > 0) (row.updatedAt - row.startedAt).coerceAtLeast(0) else 0
    }
}

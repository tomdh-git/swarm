package swarm.repository.job

import swarm.repository.database.SwarmDatabase
import swarm.model.job.QueuedJob
import toolkit.sqlite.TableRepository
import toolkit.sqlite.text
import java.sql.ResultSet

/** Jobs that have a session and a prompt and wait for a free slot, oldest first. */
object QueueRepository : TableRepository<QueuedJob>(
    database = SwarmDatabase,
    table = "queue",
    columns = "seq,id,name,file,prompt_file",
) {
    override fun read(row: ResultSet) = QueuedJob(
        seq = row.getLong(1),
        id = row.getString(2),
        name = row.getString(3),
        file = row.text(4),
        promptFile = row.text(5),
    )

    /** false when this job or session is already queued */
    fun add(sessionId: String, jobName: String, progressFile: String, promptFile: String): Boolean {
        val added = insertIfAbsent(
            "id" to sessionId,
            "name" to jobName,
            "file" to progressFile,
            "prompt_file" to promptFile,
            "ts" to System.currentTimeMillis(),
        )
        return added > 0
    }

    fun findAll(): List<QueuedJob> = select("ORDER BY seq")

    /** remove and return the oldest job */
    fun takeFirst(): QueuedJob? = transaction {
        val first = findAll().firstOrNull()
        if (first != null) delete(where("seq=?", first.seq))
        first
    }

    /** remove a job by name and return what was removed */
    fun remove(jobName: String): List<QueuedJob> {
        val removed = findAll().filter { it.name == jobName }
        delete(where("name=?", jobName))
        return removed
    }
}

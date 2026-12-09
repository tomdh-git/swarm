package swarm.repository.task

import swarm.repository.database.SwarmDatabase
import swarm.model.task.TaskRow
import toolkit.sqlite.TableRepository
import toolkit.sqlite.text
import java.sql.ResultSet

/** Delegated tasks: supervised sessions that are not checklist jobs. */
object TaskRepository : TableRepository<TaskRow>(
    database = SwarmDatabase,
    table = "tasks",
    columns = "id,name,grp,file",
) {
    override fun read(row: ResultSet) = TaskRow(
        id = row.getString(1),
        name = row.getString(2),
        group = row.getString(3),
        file = row.text(4),
    )

    fun save(sessionId: String, name: String, group: String, file: String, state: String) {
        insertOrReplace(
            "id" to sessionId,
            "name" to name,
            "grp" to group,
            "file" to file,
            "state" to state,
            "updated_at" to System.currentTimeMillis(),
        )
    }

    fun setState(sessionId: String, state: String) {
        update(
            where("id=?", sessionId),
            "state" to state,
            "updated_at" to System.currentTimeMillis(),
        )
    }

    fun findRunning(): List<TaskRow> = select("WHERE state='running'")
}

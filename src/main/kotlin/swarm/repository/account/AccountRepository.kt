package swarm.repository.account

import swarm.repository.database.SwarmDatabase
import swarm.model.account.AccountRow
import toolkit.sqlite.TableRepository
import toolkit.sqlite.intOrNull
import toolkit.sqlite.longOrNull
import java.sql.ResultSet

/** The health of each stored account of a provider: cooling until when, how often it failed. No credentials. */
object AccountRepository : TableRepository<AccountRow>(
    database = SwarmDatabase,
    table = "keys",
    columns = "label,cool_until,fails,last_status,last_probe",
) {
    override fun read(row: ResultSet) = AccountRow(
        label = row.getString(1),
        coolUntil = row.getLong(2),
        fails = row.getInt(3),
        lastStatus = row.intOrNull(4),
        lastProbe = row.longOrNull(5),
    )

    fun save(label: String, coolUntil: Long, fails: Int, status: Int?) {
        upsert(
            "label",
            "label" to label,
            "cool_until" to coolUntil,
            "fails" to fails,
            "last_status" to status,
            "last_probe" to System.currentTimeMillis(),
        )
    }

    fun findAll(): List<AccountRow> = select()
}

package toolkit.sqlite

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/** One SQLite file, opened on first use. `schema` runs at that moment, so its statements must be safe to repeat. */
open class SqliteDatabase(
    private val file: () -> File,
    private val schema: List<String>,
) {
    private val connection: Connection by lazy {
        Class.forName("org.sqlite.JDBC")
        val opened = DriverManager.getConnection("jdbc:sqlite:" + file().path)
        opened.createStatement().use { statement -> schema.forEach { statement.execute(it) } }
        opened
    }

    /** run one statement that changes rows; returns how many */
    @Synchronized
    fun update(sql: String, vararg values: Any?): Int =
        prepare(sql, values).use { it.executeUpdate() }

    @Synchronized
    fun <T> query(sql: String, vararg values: Any?, read: (ResultSet) -> T): List<T> =
        prepare(sql, values).use { statement ->
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(read(rows)) }
            }
        }

    /** all of the block's statements take effect, or none */
    @Synchronized
    fun <T> transaction(block: () -> T): T {
        connection.autoCommit = false
        try {
            val result = block()
            connection.commit()
            return result
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    private fun prepare(sql: String, values: Array<out Any?>): PreparedStatement {
        val statement = connection.prepareStatement(sql)
        values.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        return statement
    }
}

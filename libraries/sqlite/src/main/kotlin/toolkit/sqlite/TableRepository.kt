package toolkit.sqlite

import java.sql.ResultSet

/** a WHERE clause and the values for its question marks */
class Condition(val sql: String, val values: List<Any?>)

/**
 * The template for a repository that owns one table. A subclass says which columns make up a row and how to read one;
 * the statements are built here.
 *
 *     object TaskRepository : TableRepository<TaskRow>(database, "tasks", "id,name") {
 *         override fun read(row: ResultSet) = TaskRow(row.getString(1), row.getString(2))
 *         fun add(id: String, name: String) = insert("id" to id, "name" to name)
 *     }
 */
abstract class TableRepository<Row>(
    private val database: SqliteDatabase,
    private val table: String,
    private val columns: String,
) {
    protected abstract fun read(row: ResultSet): Row

    /** all of the block's statements take effect, or none */
    protected fun <T> transaction(block: () -> T): T = database.transaction(block)

    // ---- reading ----

    /** `clause` is whatever follows the table name: WHERE, ORDER BY, LIMIT */
    protected fun select(clause: String = "", vararg values: Any?): List<Row> =
        database.query("SELECT $columns FROM $table $clause", *values) { read(it) }

    protected fun where(sql: String, vararg values: Any?) = Condition(sql, values.toList())

    // ---- writing; every function returns the number of rows changed ----

    protected fun insert(vararg fields: Pair<String, Any?>): Int =
        insertWith("INSERT", fields)

    protected fun insertOrReplace(vararg fields: Pair<String, Any?>): Int =
        insertWith("INSERT OR REPLACE", fields)

    protected fun insertIfAbsent(vararg fields: Pair<String, Any?>): Int =
        insertWith("INSERT OR IGNORE", fields)

    /** insert, or overwrite the other fields of the row that has the same `key` */
    protected fun upsert(key: String, vararg fields: Pair<String, Any?>): Int {
        val overwrite = fields.filter { it.first != key }.joinToString(",") { "${it.first}=excluded.${it.first}" }
        return insertWith("INSERT", fields, " ON CONFLICT($key) DO UPDATE SET $overwrite")
    }

    protected fun update(condition: Condition, vararg changes: Pair<String, Any?>): Int {
        val assignments = changes.joinToString(",") { "${it.first}=?" }
        val values = changes.map { it.second } + condition.values
        return database.update("UPDATE $table SET $assignments WHERE ${condition.sql}", *values.toTypedArray())
    }

    protected fun delete(condition: Condition): Int =
        database.update("DELETE FROM $table WHERE ${condition.sql}", *condition.values.toTypedArray())

    private fun insertWith(verb: String, fields: Array<out Pair<String, Any?>>, suffix: String = ""): Int {
        val names = fields.joinToString(",") { it.first }
        val marks = fields.joinToString(",") { "?" }
        val values = fields.map { it.second }.toTypedArray()
        return database.update("$verb INTO $table($names) VALUES($marks)$suffix", *values)
    }
}

/** the column as a number, or null where the table holds NULL */
fun ResultSet.longOrNull(column: Int): Long? = getLong(column).takeUnless { wasNull() }

fun ResultSet.intOrNull(column: Int): Int? = getInt(column).takeUnless { wasNull() }

/** the column as text, with NULL read as empty */
fun ResultSet.text(column: Int): String = getString(column) ?: ""

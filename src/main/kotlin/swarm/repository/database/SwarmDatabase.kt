package swarm.repository.database

import swarm.support.Settings
import toolkit.sqlite.SqliteDatabase
import java.io.File

private val SCHEMA = listOf(
    "PRAGMA journal_mode=WAL",
    "PRAGMA synchronous=NORMAL",
    "PRAGMA busy_timeout=3000",
    "CREATE TABLE IF NOT EXISTS units(id TEXT PRIMARY KEY, name TEXT NOT NULL, file TEXT NOT NULL, state TEXT NOT NULL, started_at INTEGER, updated_at INTEGER)",
    "CREATE UNIQUE INDEX IF NOT EXISTS one_live_unit ON units(name) WHERE state IN ('running','stuck')",
    "CREATE TABLE IF NOT EXISTS queue(seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, name TEXT UNIQUE, file TEXT, prompt_file TEXT, ts INTEGER)",
    "CREATE TABLE IF NOT EXISTS keys(label TEXT PRIMARY KEY, cool_until INTEGER DEFAULT 0, fails INTEGER DEFAULT 0, last_status INTEGER, last_probe INTEGER)",
    "CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY, name TEXT NOT NULL, grp TEXT NOT NULL, file TEXT, state TEXT NOT NULL, updated_at INTEGER)",
    "CREATE TABLE IF NOT EXISTS journal(seq INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, kind TEXT, unit TEXT, detail TEXT)",
)

/**
 * The daemon's only durable state (SQLite, WAL). Each repository owns one table; nothing else writes SQL. The schema
 * is the one the older daemon used, so an existing database is adopted as it is.
 *
 * The rules are database constraints: one live worker per job, one queue entry per job and per session.
 */
object SwarmDatabase : SqliteDatabase(
    file = { File(Settings.STATE_DIRECTORY, if (Settings.SHADOW) "ocd-shadow.db" else "ocd.db") },
    schema = SCHEMA,
)

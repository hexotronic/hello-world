package android.database.sqlite

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.RowsCursor
import java.io.Closeable
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

open class SQLiteException(message: String?, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Android's SQLiteDatabase on top of SQLite over JDBC (sqlite-jdbc), with the same SQL, the same
 * file format and the same rules: one writer at a time, and a transaction belongs to the thread
 * that began it (others wait until it ends).
 */
class SQLiteDatabase internal constructor(private val conn: Connection, val path: String) : Closeable {
    private val lock = ReentrantLock()
    /** One "successful" mark per open (nested) transaction. */
    private val levels = ArrayDeque<Boolean>()
    private var failed = false

    private inline fun <T> locked(block: () -> T): T = lock.withLock {
        try {
            block()
        } catch (e: java.sql.SQLException) {
            throw SQLiteException(e.message, e)
        }
    }

    private fun bind(st: PreparedStatement, args: Array<out Any?>?) {
        args?.forEachIndexed { i, v ->
            val index = i + 1
            when (v) {
                null -> st.setNull(index, Types.NULL)
                is String -> st.setString(index, v)
                is Int -> st.setLong(index, v.toLong())
                is Long -> st.setLong(index, v)
                is Short -> st.setLong(index, v.toLong())
                is Byte -> st.setLong(index, v.toLong())
                is Boolean -> st.setLong(index, if (v) 1 else 0)
                is Float -> st.setDouble(index, v.toDouble())
                is Double -> st.setDouble(index, v)
                is ByteArray -> st.setBytes(index, v)
                else -> st.setString(index, v.toString())
            }
        }
    }

    private fun rows(rs: ResultSet): Cursor {
        val meta = rs.metaData
        val n = meta.columnCount
        val columns = Array(n) { meta.getColumnLabel(it + 1) ?: meta.getColumnName(it + 1) }
        val rows = ArrayList<Array<Any?>>()
        while (rs.next()) {
            rows.add(
                Array(n) { i ->
                    when (val v = rs.getObject(i + 1)) {
                        is Int -> v.toLong()
                        else -> v
                    }
                },
            )
        }
        return RowsCursor(columns, rows)
    }

    fun execSQL(sql: String) = locked {
        conn.createStatement().use { it.execute(sql) }
        Unit
    }

    fun execSQL(sql: String, bindArgs: Array<out Any?>) = locked {
        conn.prepareStatement(sql).use { st ->
            bind(st, bindArgs)
            st.execute()
        }
        Unit
    }

    fun rawQuery(sql: String, selectionArgs: Array<out String>?): Cursor = locked {
        conn.prepareStatement(sql).use { st ->
            bind(st, selectionArgs)
            st.executeQuery().use(::rows)
        }
    }

    fun query(
        table: String,
        columns: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        groupBy: String?,
        having: String?,
        orderBy: String?,
        limit: String? = null,
    ): Cursor {
        val sql = buildString {
            append("SELECT ")
            append(columns?.joinToString(", ") ?: "*")
            append(" FROM ").append(table)
            if (!selection.isNullOrBlank()) append(" WHERE ").append(selection)
            if (!groupBy.isNullOrBlank()) append(" GROUP BY ").append(groupBy)
            if (!having.isNullOrBlank()) append(" HAVING ").append(having)
            if (!orderBy.isNullOrBlank()) append(" ORDER BY ").append(orderBy)
            if (!limit.isNullOrBlank()) append(" LIMIT ").append(limit)
        }
        return rawQuery(sql, selectionArgs)
    }

    fun query(table: String, columns: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, groupBy: String?, having: String?, orderBy: String?): Cursor =
        query(table, columns, selection, selectionArgs, groupBy, having, orderBy, null)

    private fun doInsert(table: String, values: ContentValues, conflict: Int): Long = locked {
        val entries = values.entries()
        val verb = when (conflict) {
            CONFLICT_REPLACE -> "INSERT OR REPLACE"
            CONFLICT_IGNORE -> "INSERT OR IGNORE"
            CONFLICT_ABORT -> "INSERT OR ABORT"
            CONFLICT_FAIL -> "INSERT OR FAIL"
            CONFLICT_ROLLBACK -> "INSERT OR ROLLBACK"
            else -> "INSERT"
        }
        val sql = if (entries.isEmpty()) {
            "$verb INTO $table DEFAULT VALUES"
        } else {
            "$verb INTO $table (${entries.joinToString(", ") { it.first }}) VALUES (${entries.joinToString(", ") { "?" }})"
        }
        conn.prepareStatement(sql).use { st ->
            bind(st, entries.map { it.second }.toTypedArray())
            val changed = st.executeUpdate()
            if (changed == 0) return@locked -1L
        }
        conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { if (it.next()) it.getLong(1) else -1L } }
    }

    fun insert(table: String, nullColumnHack: String?, values: ContentValues): Long =
        try {
            doInsert(table, values, CONFLICT_NONE)
        } catch (e: SQLiteException) {
            -1L
        }

    fun insertOrThrow(table: String, nullColumnHack: String?, values: ContentValues): Long = doInsert(table, values, CONFLICT_NONE)

    fun insertWithOnConflict(table: String, nullColumnHack: String?, initialValues: ContentValues, conflictAlgorithm: Int): Long =
        try {
            doInsert(table, initialValues, conflictAlgorithm)
        } catch (e: SQLiteException) {
            -1L
        }

    fun replace(table: String, nullColumnHack: String?, values: ContentValues): Long = insertWithOnConflict(table, nullColumnHack, values, CONFLICT_REPLACE)

    fun update(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<out String>?): Int = locked {
        val entries = values.entries()
        val sql = buildString {
            append("UPDATE ").append(table).append(" SET ")
            append(entries.joinToString(", ") { "${it.first} = ?" })
            if (!whereClause.isNullOrBlank()) append(" WHERE ").append(whereClause)
        }
        conn.prepareStatement(sql).use { st ->
            bind(st, (entries.map { it.second } + (whereArgs?.toList() ?: emptyList())).toTypedArray())
            st.executeUpdate()
        }
    }

    fun delete(table: String, whereClause: String?, whereArgs: Array<out String>?): Int = locked {
        val sql = "DELETE FROM $table" + if (!whereClause.isNullOrBlank()) " WHERE $whereClause" else ""
        conn.prepareStatement(sql).use { st ->
            bind(st, whereArgs)
            st.executeUpdate()
        }
    }

    fun beginTransaction() {
        lock.lock()
        try {
            if (levels.isEmpty()) {
                conn.autoCommit = false
                failed = false
            }
            levels.addLast(false)
        } catch (e: Exception) {
            lock.unlock()
            throw SQLiteException(e.message, e)
        }
    }

    fun beginTransactionNonExclusive() = beginTransaction()

    fun setTransactionSuccessful() {
        check(lock.isHeldByCurrentThread && levels.isNotEmpty()) { "no transaction pending" }
        levels[levels.lastIndex] = true
    }

    fun endTransaction() {
        check(lock.isHeldByCurrentThread && levels.isNotEmpty()) { "no transaction pending" }
        try {
            // A nested level that was not marked successful rolls the whole transaction back.
            if (!levels.removeLast()) failed = true
            if (levels.isEmpty()) {
                try {
                    if (failed) conn.rollback() else conn.commit()
                } finally {
                    conn.autoCommit = true
                    failed = false
                }
            }
        } catch (e: java.sql.SQLException) {
            throw SQLiteException(e.message, e)
        } finally {
            lock.unlock()
        }
    }

    fun inTransaction(): Boolean = lock.isHeldByCurrentThread && levels.isNotEmpty()

    fun setForeignKeyConstraintsEnabled(enable: Boolean) = execSQL("PRAGMA foreign_keys = ${if (enable) "ON" else "OFF"}")

    var version: Int
        get() = locked { conn.createStatement().use { s -> s.executeQuery("PRAGMA user_version").use { if (it.next()) it.getInt(1) else 0 } } }
        set(value) = execSQL("PRAGMA user_version = $value")

    val isOpen: Boolean get() = !conn.isClosed

    override fun close() = locked { conn.close() }

    companion object {
        const val CONFLICT_NONE = 0
        const val CONFLICT_ROLLBACK = 1
        const val CONFLICT_ABORT = 2
        const val CONFLICT_FAIL = 3
        const val CONFLICT_IGNORE = 4
        const val CONFLICT_REPLACE = 5

        internal fun open(file: File): SQLiteDatabase {
            file.parentFile?.mkdirs()
            Class.forName("org.sqlite.JDBC")
            val conn = DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath)
            conn.createStatement().use {
                it.execute("PRAGMA journal_mode = WAL")
                it.execute("PRAGMA busy_timeout = 10000")
            }
            return SQLiteDatabase(conn, file.absolutePath)
        }
    }
}

/** Creates and upgrades the database like Android's helper (version in PRAGMA user_version). */
abstract class SQLiteOpenHelper(private val context: Context?, private val name: String?, factory: Any?, private val version: Int) : Closeable {
    private var database: SQLiteDatabase? = null

    open fun onConfigure(db: SQLiteDatabase) = Unit
    abstract fun onCreate(db: SQLiteDatabase)
    abstract fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int)
    open fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int): Unit =
        throw SQLiteException("Can't downgrade database from version $oldVersion to $newVersion")
    open fun onOpen(db: SQLiteDatabase) = Unit

    val databaseName: String? get() = name

    val writableDatabase: SQLiteDatabase get() = open()
    val readableDatabase: SQLiteDatabase get() = open()

    @Synchronized
    private fun open(): SQLiteDatabase {
        database?.takeIf { it.isOpen }?.let { return it }
        val file = (context ?: Context()).getDatabasePath(name ?: "memory.db")
        val db = SQLiteDatabase.open(file)
        onConfigure(db)
        val current = db.version
        if (current != version) {
            db.beginTransaction()
            try {
                when {
                    current == 0 -> onCreate(db)
                    current < version -> onUpgrade(db, current, version)
                    else -> onDowngrade(db, current, version)
                }
                db.version = version
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        onOpen(db)
        database = db
        return db
    }

    @Synchronized
    override fun close() {
        database?.close()
        database = null
    }
}

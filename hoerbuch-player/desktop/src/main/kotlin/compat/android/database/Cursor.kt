package android.database

/** All rows of a query result in memory (see the [Cursor] interface, which is Java). */
class RowsCursor(private val columns: Array<String>, private val rows: List<Array<Any?>>) : Cursor {
    private var pos = -1
    private var closed = false

    override fun getCount(): Int = rows.size
    override fun getPosition(): Int = pos
    override fun getColumnCount(): Int = columns.size
    override fun getColumnNames(): Array<String> = columns
    override fun isAfterLast(): Boolean = rows.isEmpty() || pos >= rows.size
    override fun isClosed(): Boolean = closed

    override fun moveToPosition(position: Int): Boolean {
        pos = position.coerceIn(-1, rows.size)
        return pos in rows.indices
    }

    override fun moveToFirst(): Boolean = moveToPosition(0)
    override fun moveToNext(): Boolean = moveToPosition(pos + 1)
    override fun moveToLast(): Boolean = moveToPosition(rows.size - 1)

    override fun getColumnIndex(columnName: String): Int {
        val i = columns.indexOfFirst { it.equals(columnName, ignoreCase = true) }
        if (i >= 0) return i
        // "t.column" in the select list is reported as "column".
        return columns.indexOfFirst { it.substringAfterLast('.').equals(columnName.substringAfterLast('.'), ignoreCase = true) }
    }

    override fun getColumnIndexOrThrow(columnName: String): Int =
        getColumnIndex(columnName).takeIf { it >= 0 } ?: throw IllegalArgumentException("column '$columnName' does not exist")

    override fun getColumnName(columnIndex: Int): String = columns[columnIndex]

    private fun value(i: Int): Any? {
        check(pos in rows.indices) { "cursor is not on a row" }
        return rows[pos][i]
    }

    override fun getString(columnIndex: Int): String? = when (val v = value(columnIndex)) {
        null -> null
        is ByteArray -> String(v, Charsets.UTF_8)
        is Double -> if (v == Math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) v.toLong().toString() + ".0" else v.toString()
        else -> v.toString()
    }

    override fun getLong(columnIndex: Int): Long = when (val v = value(columnIndex)) {
        null -> 0L
        is Number -> v.toLong()
        is Boolean -> if (v) 1L else 0L
        else -> v.toString().trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() ?: 0L }
    }

    override fun getInt(columnIndex: Int): Int = getLong(columnIndex).toInt()
    override fun getShort(columnIndex: Int): Short = getLong(columnIndex).toInt().toShort()

    override fun getDouble(columnIndex: Int): Double = when (val v = value(columnIndex)) {
        null -> 0.0
        is Number -> v.toDouble()
        else -> v.toString().trim().toDoubleOrNull() ?: 0.0
    }

    override fun getFloat(columnIndex: Int): Float = getDouble(columnIndex).toFloat()

    override fun getBlob(columnIndex: Int): ByteArray? = when (val v = value(columnIndex)) {
        null -> null
        is ByteArray -> v
        else -> v.toString().toByteArray()
    }

    override fun isNull(columnIndex: Int): Boolean = value(columnIndex) == null

    override fun close() {
        closed = true
    }
}

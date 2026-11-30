package android.content

/** Column values for an insert or update, as on Android. */
class ContentValues {
    private val map = LinkedHashMap<String, Any?>()

    fun put(key: String, value: String?) { map[key] = value }
    fun put(key: String, value: Byte?) { map[key] = value }
    fun put(key: String, value: Short?) { map[key] = value }
    fun put(key: String, value: Int?) { map[key] = value }
    fun put(key: String, value: Long?) { map[key] = value }
    fun put(key: String, value: Float?) { map[key] = value }
    fun put(key: String, value: Double?) { map[key] = value }
    fun put(key: String, value: Boolean?) { map[key] = value }
    fun put(key: String, value: ByteArray?) { map[key] = value }
    fun putNull(key: String) { map[key] = null }
    fun putAll(other: ContentValues) { map.putAll(other.map) }
    fun remove(key: String) { map.remove(key) }
    fun clear() = map.clear()
    fun containsKey(key: String): Boolean = key in map
    fun get(key: String): Any? = map[key]
    fun getAsString(key: String): String? = map[key]?.toString()
    fun getAsLong(key: String): Long? = (map[key] as? Number)?.toLong() ?: map[key]?.toString()?.toLongOrNull()
    fun getAsInteger(key: String): Int? = (map[key] as? Number)?.toInt() ?: map[key]?.toString()?.toIntOrNull()
    fun keySet(): Set<String> = map.keys
    fun valueSet(): Set<Map.Entry<String, Any?>> = map.entries
    fun size(): Int = map.size
    fun isEmpty(): Boolean = map.isEmpty()

    /** Columns and values in insertion order (for the SQLite stand-in). */
    internal fun entries(): List<Pair<String, Any?>> = map.entries.map { it.key to it.value }
}

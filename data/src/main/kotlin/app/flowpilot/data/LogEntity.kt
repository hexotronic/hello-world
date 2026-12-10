package app.flowpilot.data

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/**
 * One persisted line of a flow log (format `time level fiber@block: message`, see the engine's
 * LogEntry). Kept independent of the engine module: the level is stored as its letter.
 */
@Entity(tableName = "log", indices = [Index("flow_id", "time")])
data class LogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "flow_id") val flowId: String,
    /** Epoch milliseconds. */
    val time: Long,
    /** D, I, W or F. */
    val level: String,
    @ColumnInfo(name = "fiber_id") val fiberId: Long?,
    @ColumnInfo(name = "block_id") val blockId: Int?,
    val message: String,
    /** The line records a block entry. */
    @ColumnInfo(defaultValue = "0") val entered: Boolean = false,
)

@Dao
interface LogDao {
    @Insert
    suspend fun insert(rows: List<LogEntity>)

    /** The newest [limit] lines of a flow, oldest first. */
    @Query(
        "SELECT * FROM (SELECT * FROM log WHERE flow_id = :flowId ORDER BY id DESC LIMIT :limit) ORDER BY id",
    )
    fun observe(flowId: String, limit: Int): Flow<List<LogEntity>>

    @Query("SELECT * FROM (SELECT * FROM log WHERE flow_id = :flowId ORDER BY id DESC LIMIT :limit) ORDER BY id")
    suspend fun latest(flowId: String, limit: Int): List<LogEntity>

    @Query("DELETE FROM log WHERE flow_id = :flowId")
    suspend fun clear(flowId: String)

    /** Drops all but the newest [keep] lines of a flow. */
    @Query(
        "DELETE FROM log WHERE flow_id = :flowId AND id NOT IN " +
            "(SELECT id FROM log WHERE flow_id = :flowId ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun trim(flowId: String, keep: Int)

    @Query("SELECT COUNT(*) FROM log WHERE flow_id = :flowId")
    suspend fun count(flowId: String): Int
}

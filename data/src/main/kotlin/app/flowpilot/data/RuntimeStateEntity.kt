package app.flowpilot.data

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert

/**
 * Fibers of a running flow, saved so they can be resumed after the process or the device
 * restarts (Automate resumes running flows in the block they were in, RESEARCH.md §12.1).
 */
@Entity(tableName = "runtime_state")
data class RuntimeStateEntity(
    @PrimaryKey @ColumnInfo(name = "flow_id") val flowId: String,
    /** JSON array of fiber snapshots (engine FiberSnapshot.toJson). */
    val fibers: String,
    /** Epoch milliseconds. */
    @ColumnInfo(name = "saved_at") val savedAt: Long,
)

@Dao
interface RuntimeStateDao {
    @Upsert
    suspend fun upsert(state: RuntimeStateEntity)

    @Query("SELECT * FROM runtime_state")
    suspend fun all(): List<RuntimeStateEntity>

    @Query("DELETE FROM runtime_state WHERE flow_id = :flowId")
    suspend fun delete(flowId: String)

    @Query("DELETE FROM runtime_state")
    suspend fun clear()
}

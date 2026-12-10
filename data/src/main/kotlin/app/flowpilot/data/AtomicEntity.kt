package app.flowpilot.data

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Query
import androidx.room3.Upsert

/**
 * Atomic variable of a flow (Concurrency blocks). Automate keeps them until the flow is altered
 * or cleared; [stamp] is the modification time of the flow version that stored the value, so
 * values of an older version count as cleared (schema 3, Phase 5).
 */
@Entity(tableName = "atomic", primaryKeys = ["flow_id", "name"])
data class AtomicEntity(
    @ColumnInfo(name = "flow_id") val flowId: String,
    val name: String,
    /** Epoch milliseconds of the flow's modification time. */
    val stamp: Long,
    /** Value as JSON (engine ValueCodec). */
    val value: String,
)

@Dao
interface AtomicDao {
    @Query("SELECT * FROM atomic WHERE flow_id = :flowId")
    suspend fun forFlow(flowId: String): List<AtomicEntity>

    @Upsert
    suspend fun upsert(entity: AtomicEntity)

    @Query("DELETE FROM atomic WHERE flow_id = :flowId AND name = :name")
    suspend fun delete(flowId: String, name: String)

    @Query("DELETE FROM atomic WHERE flow_id = :flowId")
    suspend fun clear(flowId: String)
}

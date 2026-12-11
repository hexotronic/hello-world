package app.flowpilot.data

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface FlowDao {
    @Query("SELECT id, title, description, created_at, modified_at FROM flows ORDER BY title COLLATE NOCASE")
    fun observeSummaries(): Flow<List<FlowSummaryRow>>

    @Query("SELECT * FROM flows WHERE id = :id")
    suspend fun get(id: String): FlowEntity?

    @Query("SELECT * FROM flows WHERE id = :id")
    fun observe(id: String): Flow<FlowEntity?>

    @Upsert
    suspend fun upsert(entity: FlowEntity)

    @Query("DELETE FROM flows WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM flows ORDER BY title COLLATE NOCASE")
    suspend fun all(): List<FlowEntity>

    @Query("SELECT COUNT(*) FROM flows")
    suspend fun count(): Int
}

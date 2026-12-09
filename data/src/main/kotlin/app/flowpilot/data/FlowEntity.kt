package app.flowpilot.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

/** A stored flow: the JSON document plus the columns needed for the flow list. */
@Entity(tableName = "flows")
data class FlowEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String,
    /** Complete flow document (docs/schema/flow.schema.json). */
    val json: String,
    @ColumnInfo(name = "schema_version") val schemaVersion: Int,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    /** Epoch milliseconds. */
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "modified_at") val modifiedAt: Long,
)

/** List row without the JSON document. */
data class FlowSummaryRow(
    val id: String,
    val title: String,
    val description: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "modified_at") val modifiedAt: Long,
)

package app.flowpilot.data

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver

/**
 * App database (Room 3): flow definitions (v1), flow logs and saved fibers (v2, Phase 4).
 * Atomic variables follow with the Concurrency blocks (ARCHITECTURE.md §3).
 */
@Database(
    entities = [FlowEntity::class, LogEntity::class, RuntimeStateEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class FlowPilotDatabase : RoomDatabase() {
    abstract fun flowDao(): FlowDao
    abstract fun logDao(): LogDao
    abstract fun runtimeStateDao(): RuntimeStateDao

    companion object {
        const val NAME = "flowpilot.db"

        fun create(context: Context): FlowPilotDatabase =
            Room.databaseBuilder<FlowPilotDatabase>(context.applicationContext, NAME)
                .setDriver(AndroidSQLiteDriver())
                .build()
    }
}

package app.flowpilot.data

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver

/**
 * App database (Room 3). Phase 3 holds the flow definitions; fibers, atomics and the log follow
 * with the runtime in Phase 4 (see ARCHITECTURE.md §3).
 */
@Database(entities = [FlowEntity::class], version = 1, exportSchema = true)
abstract class FlowPilotDatabase : RoomDatabase() {
    abstract fun flowDao(): FlowDao

    companion object {
        const val NAME = "flowpilot.db"

        fun create(context: Context): FlowPilotDatabase =
            Room.databaseBuilder<FlowPilotDatabase>(context.applicationContext, NAME)
                .setDriver(AndroidSQLiteDriver())
                .build()
    }
}

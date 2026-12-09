package app.flowpilot.di

import android.content.Context
import app.flowpilot.data.FlowPilotDatabase
import app.flowpilot.data.FlowRepository
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FlowEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** Scope that lives as long as the process (engine, saves that must outlive a screen). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): FlowPilotDatabase = FlowPilotDatabase.create(context)

    @Provides
    @Singleton
    fun flowRepository(db: FlowPilotDatabase): FlowRepository = FlowRepository(db.flowDao())

    @Provides
    @Singleton
    fun blockRegistry(): BlockRegistry = BlockRegistry.core()

    /**
     * In-process engine. Phase 4 moves its lifetime into a foreground service (restart on boot);
     * until then flows run while the app process lives.
     */
    @Provides
    @Singleton
    fun flowEngine(registry: BlockRegistry, @ApplicationScope scope: CoroutineScope): FlowEngine =
        FlowEngine(registry, scope)
}

package app.flowpilot

import android.app.Application
import app.flowpilot.assistant.AssistantModel
import app.flowpilot.runtime.PrivilegedSetup
import app.flowpilot.runtime.RuntimeCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FlowPilotApp : Application() {
    @Inject lateinit var coordinator: RuntimeCoordinator
    @Inject lateinit var privileged: PrivilegedSetup
    @Inject lateinit var models: dagger.Lazy<AssistantModel>

    override fun onCreate() {
        super.onCreate()
        coordinator.start()
        privileged.restore()
    }

    /** The app was left or Android needs memory: AI models are by far the largest part of it. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        models.get().releaseIdle()
    }
}

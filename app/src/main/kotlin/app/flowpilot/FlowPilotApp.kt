package app.flowpilot

import android.app.Application
import app.flowpilot.runtime.RuntimeCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FlowPilotApp : Application() {
    @Inject lateinit var coordinator: RuntimeCoordinator

    override fun onCreate() {
        super.onCreate()
        coordinator.start()
    }
}

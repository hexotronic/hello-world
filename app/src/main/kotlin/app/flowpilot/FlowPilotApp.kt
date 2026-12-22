package app.flowpilot

import android.app.Application
import app.flowpilot.runtime.PrivilegedSetup
import app.flowpilot.runtime.RuntimeCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FlowPilotApp : Application() {
    @Inject lateinit var coordinator: RuntimeCoordinator
    @Inject lateinit var privileged: PrivilegedSetup

    override fun onCreate() {
        super.onCreate()
        coordinator.start()
        privileged.restore()
    }
}

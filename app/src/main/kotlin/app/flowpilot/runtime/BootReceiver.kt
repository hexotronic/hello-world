package app.flowpilot.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Device boot or app update: the process start already restores saved fibers
 * ([RuntimeCoordinator.restore], honouring "Run on system startup"); this receiver makes sure the
 * foreground service runs, which is allowed from BOOT_COMPLETED for the `specialUse` type.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var coordinator: RuntimeCoordinator

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                coordinator.start()
                EngineService.start(context)
            }
        }
    }
}

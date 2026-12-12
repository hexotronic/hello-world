package app.flowpilot.blocks.android

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred

/**
 * Invisible activity that asks Android for permission to capture the screen (Screenshot without
 * the privileged service) and hands the answer to the waiting [AndroidCameraHost].
 */
class ScreenCaptureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        started?.complete(Unit)
        if (savedInstanceState != null) return // recreated while the system dialog is open
        val manager = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // the whole display only: a screenshot of a single app window isn't what the block promises
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) return
        answer?.complete(resultCode to data)
        answer = null
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            answer?.complete(RESULT_CANCELED to null)
            answer = null
        }
    }

    companion object {
        private const val REQUEST = 1

        /** Completed when the activity came up (a start from the background may be refused silently). */
        internal var started: CompletableDeferred<Unit>? = null

        /** Result code and data of the permission request; only touched on the main thread. */
        internal var answer: CompletableDeferred<Pair<Int, Intent?>>? = null
    }
}

package app.flowpilot.blocks.android

import android.content.Context
import android.os.Build
import android.widget.Toast
import app.flowpilot.blocks.ToastHost
import app.flowpilot.blocks.ToastWait
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Toasts on the main thread. Waiting uses Toast.Callback (Android 11+); a toast the system
 * blocks never calls back, so waiting ends after [MAX_WAIT_MILLIS] (RESEARCH §14).
 */
class AndroidToastHost(private val context: Context) : ToastHost {
    override suspend fun show(message: String, long: Boolean, wait: ToastWait) = withContext(Dispatchers.Main) {
        val toast = Toast.makeText(context, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT)
        if (wait == ToastWait.NONE || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            toast.show()
            return@withContext
        }
        val shown = CompletableDeferred<Unit>()
        val hidden = CompletableDeferred<Unit>()
        val callback = object : Toast.Callback() {
            override fun onToastShown() {
                shown.complete(Unit)
            }

            override fun onToastHidden() {
                hidden.complete(Unit)
            }
        }
        toast.addCallback(callback)
        var done = false
        try {
            toast.show()
            withTimeoutOrNull(MAX_WAIT_MILLIS) { if (wait == ToastWait.SHOWN) shown.await() else hidden.await() }
            done = true
        } finally {
            toast.removeCallback(callback)
            // stopping the fiber prevents or hides the toast
            if (!done) toast.cancel()
        }
    }

    private companion object {
        const val MAX_WAIT_MILLIS = 30_000L
    }
}

package app.flowpilot.blocks.android

import android.app.Activity
import android.content.ClipboardManager
import kotlinx.coroutines.CompletableDeferred

/**
 * Invisible activity that takes input focus for a moment, reads the clipboard and finishes
 * (Clipboard get on Android 10+, RESEARCH §14).
 */
class ClipboardReadActivity : Activity() {
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val text = AndroidClipboardHost.textOf(getSystemService(ClipboardManager::class.java).primaryClip)
        pending?.complete(text)
        pending = null
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    companion object {
        /** Read result for the waiting Clipboard get; only touched on the main thread. */
        internal var pending: CompletableDeferred<String?>? = null
    }
}

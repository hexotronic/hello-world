package app.flowpilot.blocks.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import app.flowpilot.blocks.ClipboardHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Clipboard access. Since Android 10 only the app with input focus (or the keyboard) may read the
 * clipboard (RESEARCH §14). If a direct read gives nothing, [ClipboardReadActivity] briefly takes
 * the focus; from the background that needs the "appear on top" privilege.
 */
class AndroidClipboardHost(private val context: Context) : ClipboardHost {
    private val main = Handler(Looper.getMainLooper())
    private val manager: ClipboardManager by lazy { context.getSystemService(ClipboardManager::class.java) }

    override suspend fun read(): String? {
        withContext(Dispatchers.Main) { textOf(manager.primaryClip) }?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val result = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) {
            ClipboardReadActivity.pending?.complete(null)
            ClipboardReadActivity.pending = result
            context.startActivity(
                Intent(context, ClipboardReadActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }
        // the start is silently refused when the app may not start activities from the background
        return withTimeoutOrNull(FOCUS_TIMEOUT_MILLIS) { result.await() }
    }

    override suspend fun awaitChange() = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val listener = object : ClipboardManager.OnPrimaryClipChangedListener {
                override fun onPrimaryClipChanged() {
                    manager.removePrimaryClipChangedListener(this)
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            manager.addPrimaryClipChangedListener(listener)
            cont.invokeOnCancellation { main.post { manager.removePrimaryClipChangedListener(listener) } }
        }
    }

    override fun write(text: String?, html: String?, uri: String?, mimeType: String?, label: String?, sensitive: Boolean) {
        main.post {
            if (text == null && html == null && uri == null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.clearPrimaryClip()
                } else {
                    manager.setPrimaryClip(ClipData.newPlainText("", ""))
                }
                return@post
            }
            val contentUri = uri?.let(Uri::parse)
            val type = mimeType
                ?: contentUri?.let { context.contentResolver.getType(it) }
                ?: when {
                    contentUri != null && text == null -> ClipDescription.MIMETYPE_TEXT_URILIST
                    html != null -> ClipDescription.MIMETYPE_TEXT_HTML
                    else -> ClipDescription.MIMETYPE_TEXT_PLAIN
                }
            val clip = ClipData(label.orEmpty(), arrayOf(type), ClipData.Item(text, html, null, contentUri))
            if (sensitive) {
                clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
            }
            manager.setPrimaryClip(clip)
        }
    }

    companion object {
        /** ClipDescription.EXTRA_IS_SENSITIVE (Android 13); older versions ignore it. */
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private const val FOCUS_TIMEOUT_MILLIS = 3_000L

        /** First item as text; null if the clipboard is empty or holds no text. */
        internal fun textOf(clip: ClipData?): String? {
            val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return null
            return item.text?.toString() ?: item.uri?.toString()
        }
    }
}

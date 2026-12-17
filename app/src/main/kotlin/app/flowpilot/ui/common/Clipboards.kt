package app.flowpilot.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/** Copy & paste of flows and of the AI chat prompt. */
object Clipboards {
    fun copy(context: Context, label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /** The clipboard's text, null if there is none (Android only lets the visible app read it). */
    fun read(context: Context): String? {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
    }
}

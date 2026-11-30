package io.github.hexotronic.lauscher.desktop

import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import java.awt.Window

/**
 * Gives the Windows title bar the colours of the app (Windows 11; Windows 10 at least gets the
 * dark title bar in the dark designs) and remembers where the window was.
 */
object WindowStyle {
    private interface Dwm : Library {
        fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
    }

    private val dwm: Dwm? by lazy {
        if (!DesktopPaths.isWindows) null else runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull()
    }

    private const val USE_IMMERSIVE_DARK_MODE = 20
    private const val BORDER_COLOR = 34
    private const val CAPTION_COLOR = 35
    private const val TEXT_COLOR = 36

    /** COLORREF is 0x00BBGGRR. */
    private fun colorRef(c: Color): Int {
        val argb = c.toArgb()
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        return (b shl 16) or (g shl 8) or r
    }

    fun apply(window: Window, caption: Color, text: Color, border: Color, dark: Boolean) {
        val api = dwm ?: return
        runCatching {
            val hwnd = Pointer(Native.getWindowID(window))
            api.DwmSetWindowAttribute(hwnd, USE_IMMERSIVE_DARK_MODE, IntByReference(if (dark) 1 else 0), 4)
            api.DwmSetWindowAttribute(hwnd, CAPTION_COLOR, IntByReference(colorRef(caption)), 4)
            api.DwmSetWindowAttribute(hwnd, TEXT_COLOR, IntByReference(colorRef(text)), 4)
            api.DwmSetWindowAttribute(hwnd, BORDER_COLOR, IntByReference(colorRef(border)), 4)
        }.onFailure { Log.w("LauscherWindow", "Titelleiste nicht eingefärbt", it) }
    }

    // ------------------------------------------------------------------ size and place

    private val prefs by lazy { io.github.hexotronic.lauscher.LauscherApp.instance.getSharedPreferences("window", 0) }

    data class Bounds(val x: Int, val y: Int, val width: Int, val height: Int, val maximized: Boolean)

    fun saved(): Bounds? = prefs.takeIf { it.contains("width") }?.let {
        Bounds(it.getInt("x", -1), it.getInt("y", -1), it.getInt("width", 1120), it.getInt("height", 800), it.getBoolean("maximized", false))
    }

    fun save(window: java.awt.Frame) {
        val maximized = window.extendedState and java.awt.Frame.MAXIMIZED_BOTH == java.awt.Frame.MAXIMIZED_BOTH
        val e = prefs.edit().putBoolean("maximized", maximized)
        if (!maximized) {
            e.putInt("x", window.x).putInt("y", window.y).putInt("width", window.width).putInt("height", window.height)
        }
        e.apply()
    }
}

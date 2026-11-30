package io.github.hexotronic.lauscher.desktop

import android.util.Log
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser

/**
 * The media keys of the keyboard (play/pause, next, previous) on Windows, also while another
 * window is in front. The hook only watches: every key goes on to Windows and the other programs
 * unchanged, and Lauscher reacts only when [wanted] says so (a book is loaded).
 */
object MediaKeys {
    enum class Key { PLAY_PAUSE, NEXT, PREVIOUS, STOP }

    private const val VK_MEDIA_NEXT_TRACK = 0xB0
    private const val VK_MEDIA_PREV_TRACK = 0xB1
    private const val VK_MEDIA_STOP = 0xB2
    private const val VK_MEDIA_PLAY_PAUSE = 0xB3

    @Volatile
    var installed = false
        private set

    // Kept here so the garbage collector cannot take the callback away from Windows.
    private var proc: WinUser.LowLevelKeyboardProc? = null

    fun install(wanted: () -> Boolean, onKey: (Key) -> Unit) {
        if (!DesktopPaths.isWindows || installed) return
        Thread({
            runCatching {
                val user32 = User32.INSTANCE
                val callback = WinUser.LowLevelKeyboardProc { nCode, wParam, info ->
                    if (nCode >= 0 && wParam.toInt() == WinUser.WM_KEYDOWN) {
                        val key = when (info.vkCode) {
                            VK_MEDIA_PLAY_PAUSE -> Key.PLAY_PAUSE
                            VK_MEDIA_NEXT_TRACK -> Key.NEXT
                            VK_MEDIA_PREV_TRACK -> Key.PREVIOUS
                            VK_MEDIA_STOP -> Key.STOP
                            else -> null
                        }
                        if (key != null && runCatching(wanted).getOrDefault(false)) onKey(key)
                    }
                    user32.CallNextHookEx(null, nCode, wParam, WinDef.LPARAM(Pointer.nativeValue(info.pointer)))
                }
                proc = callback
                val module = Kernel32.INSTANCE.GetModuleHandle(null)
                val hook = user32.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL, callback, module, 0)
                    ?: error("SetWindowsHookEx fehlgeschlagen")
                installed = true
                Log.i("LauscherKeys", "Medientasten aktiv")
                // The hook is called through this thread's message loop.
                val msg = WinUser.MSG()
                while (user32.GetMessage(msg, null, 0, 0) > 0) {
                    user32.TranslateMessage(msg)
                    user32.DispatchMessage(msg)
                }
                user32.UnhookWindowsHookEx(hook)
            }.onFailure { Log.w("LauscherKeys", "Medientasten nicht verfügbar", it) }
            installed = false
        }, "LauscherMediaKeys").apply {
            isDaemon = true
            start()
        }
    }

    /** Presses and releases a media key as if on the keyboard (self-test). */
    fun pressForTest(vk: Int = VK_MEDIA_PLAY_PAUSE) {
        if (!DesktopPaths.isWindows) return
        @Suppress("UNCHECKED_CAST")
        val inputs = WinUser.INPUT().toArray(2) as Array<WinUser.INPUT>
        inputs.forEachIndexed { i, input ->
            input.type = WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD.toLong())
            input.input.setType("ki")
            input.input.ki.wVk = WinDef.WORD(vk.toLong())
            input.input.ki.dwFlags = WinDef.DWORD(if (i == 1) 2L else 0L)
        }
        User32.INSTANCE.SendInput(WinDef.DWORD(2), inputs, inputs[0].size())
    }
}

package android.content

import android.app.ActivityManager
import android.net.ConnectivityManager
import io.github.hexotronic.lauscher.desktop.DesktopPaths
import java.io.File

/**
 * Desktop stand-in for Android's Context: the app's folders, settings files and a few services,
 * so the shared code can keep asking for them the Android way.
 */
open class Context {
    open val applicationContext: Context get() = this
    open val packageName: String get() = "io.github.hexotronic.lauscher"
    open val filesDir: File get() = DesktopPaths.files
    open val cacheDir: File get() = DesktopPaths.cache

    open fun getExternalFilesDir(type: String?): File? =
        (if (type == null) DesktopPaths.files else File(DesktopPaths.files, type)).apply { mkdirs() }

    open fun getDatabasePath(name: String): File = File(DesktopPaths.databases, name)

    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences = DesktopPreferences.get(name)

    open val contentResolver: ContentResolver get() = ContentResolver.instance

    open fun getSystemService(name: String): Any? = when (name) {
        ACTIVITY_SERVICE -> ActivityManager()
        CONNECTIVITY_SERVICE -> ConnectivityManager()
        CLIPBOARD_SERVICE -> ClipboardManager()
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    open fun <T : Any> getSystemService(serviceClass: Class<T>): T = when (serviceClass) {
        ActivityManager::class.java -> ActivityManager()
        ConnectivityManager::class.java -> ConnectivityManager()
        ClipboardManager::class.java -> ClipboardManager()
        else -> error("Dienst ${serviceClass.simpleName} gibt es am PC nicht")
    } as T

    companion object {
        const val MODE_PRIVATE = 0
        const val ACTIVITY_SERVICE = "activity"
        const val CONNECTIVITY_SERVICE = "connectivity"
        const val CLIPBOARD_SERVICE = "clipboard"
        const val AUDIO_SERVICE = "audio"
    }
}

class ComponentName(val context: Context, val cls: Class<*>)

/** Only the constants the shared code uses; there are no intents on the desktop. */
class Intent {
    companion object {
        const val FLAG_GRANT_READ_URI_PERMISSION = 1
        const val FLAG_GRANT_WRITE_URI_PERMISSION = 2
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val ACTION_SEND = "android.intent.action.SEND"
    }
}

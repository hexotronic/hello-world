package androidx.compose.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.hexotronic.lauscher.LauscherApp

/** The app as Android "Context" for composables. */
val LocalContext = staticCompositionLocalOf<android.content.Context> { LauscherApp.instance }

/** Stand-in for Android's View: only "keep the screen on", which a PC does not need for audio. */
class DesktopView {
    var keepScreenOn: Boolean = false
}

val LocalView = staticCompositionLocalOf { DesktopView() }

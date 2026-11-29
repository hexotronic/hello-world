package io.github.hexotronic.lauscher.download

import android.content.Context

/**
 * On Android a foreground service keeps downloads alive in the background. On the desktop they
 * simply run inside the app while it is open (and resume after a restart, as on Android).
 */
class DownloadService private constructor() {
    companion object {
        fun start(context: Context) = Unit
    }
}

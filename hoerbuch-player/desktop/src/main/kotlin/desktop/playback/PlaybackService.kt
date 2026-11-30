package io.github.hexotronic.lauscher.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-process link between the UI and the player core (as on Android). */
object PlaybackHub {
    private val _core = MutableStateFlow<AudiobookPlayerCore?>(null)
    val core: StateFlow<AudiobookPlayerCore?> = _core.asStateFlow()

    internal fun attach(core: AudiobookPlayerCore) {
        _core.value = core
    }

    internal fun detach(core: AudiobookPlayerCore) {
        if (_core.value === core) _core.value = null
    }
}

/**
 * On Android a foreground service owns the player. On the desktop the player simply lives as long
 * as the app: it is created on first use and released when the window closes.
 */
class PlaybackService private constructor() {
    companion object {
        @Synchronized
        fun ensureStarted(context: Context): AudiobookPlayerCore =
            PlaybackHub.core.value ?: AudiobookPlayerCore(context.applicationContext).also { PlaybackHub.attach(it) }

        @Synchronized
        fun stop() {
            val core = PlaybackHub.core.value ?: return
            PlaybackHub.detach(core)
            core.release()
        }
    }
}

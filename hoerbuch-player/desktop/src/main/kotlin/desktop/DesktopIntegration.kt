package io.github.hexotronic.lauscher.desktop

import io.github.hexotronic.lauscher.playback.NowPlaying
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the window title and the tray icon show (the Android version updates its widget instead). */
object DesktopIntegration {
    private val _nowPlaying = MutableStateFlow(NowPlaying())
    val nowPlaying: StateFlow<NowPlaying> = _nowPlaying.asStateFlow()

    fun onState(state: NowPlaying) {
        _nowPlaying.value = state
    }

    fun onPlaying(playing: Boolean) = Unit
}

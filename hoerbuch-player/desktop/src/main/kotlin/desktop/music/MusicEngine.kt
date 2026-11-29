package io.github.hexotronic.lauscher.music

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import io.github.hexotronic.lauscher.audio.AudioEnhancerHub
import io.github.hexotronic.lauscher.music.synth.MusicChoice
import io.github.hexotronic.lauscher.music.synth.MusicMixer
import io.github.hexotronic.lauscher.music.synth.RecordingSource
import io.github.hexotronic.lauscher.music.synth.SoundSpec

/**
 * Plays the background music (synthesizer or downloaded pieces) on its own output line (desktop), next
 * to the audiobook. Starts and stops with the narration (with a short fade) and ducks under speech.
 */
class MusicEngine(recordings: RecordingSource? = null) {
    private val mixer = MusicMixer(SAMPLE_RATE).apply { this.recordings = recordings }
    private var thread: Thread? = null

    @Volatile
    private var wantPlaying = false

    @Volatile
    private var running = false

    @Volatile
    var currentSpec: SoundSpec? = null
        private set

    fun apply(settings: MusicSettings, volumeScale: Float) {
        mixer.volume = settings.volume * volumeScale.coerceIn(0f, 1f)
        mixer.duckDepthDb = settings.duckDepthDb
        mixer.crossfadeSeconds = settings.crossfadeSeconds
        mixer.follow = settings.follow
    }

    /** Told what the mixer chose for each new scene (on the audio thread). */
    var onChoice: ((MusicChoice) -> Unit)?
        get() = mixer.onChoice
        set(value) {
            mixer.onChoice = value
        }

    fun setSpec(spec: SoundSpec?) {
        if (spec == currentSpec) return
        currentSpec = spec
        mixer.setTarget(spec)
    }

    fun chime() = mixer.playChime()

    /** Library id of the downloaded piece that is playing, if any. */
    val currentTrackId: String? get() = mixer.currentTrackId

    /** Chooses the music for the current scene again (after the music source changed). */
    fun refresh() = mixer.refresh()

    @Synchronized
    fun setPlaying(playing: Boolean) {
        wantPlaying = playing
        if (playing && !running) start()
    }

    private fun start() {
        running = true
        thread = Thread({ loop() }, "LauscherMusic").apply {
            isDaemon = true
            start()
        }
    }

    private fun loop() {
        val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 2, true, false)
        val track = try {
            AudioSystem.getSourceDataLine(format).apply { open(format, SAMPLE_RATE * 4 * 3 / 10) }
        } catch (e: Exception) {
            running = false
            return
        }
        val floats = FloatArray(BLOCK * 2)
        val bytes = ByteArray(BLOCK * 4)
        var gain = 0f
        val step = 1f / (FADE_SECONDS * SAMPLE_RATE / BLOCK)
        try {
            track.start()
            while (true) {
                val target = if (wantPlaying) 1f else 0f
                gain = if (gain < target) minOf(target, gain + step) else maxOf(target, gain - step)
                if (!wantPlaying && gain <= 0f) break
                mixer.speechLevelDb = AudioEnhancerHub.speechLevelDb
                mixer.render(floats, BLOCK)
                for (i in 0 until BLOCK * 2) {
                    val v = (floats[i] * gain * 32767f).toInt().coerceIn(-32768, 32767)
                    bytes[2 * i] = (v and 0xFF).toByte()
                    bytes[2 * i + 1] = (v shr 8).toByte()
                }
                track.write(bytes, 0, bytes.size)
            }
        } finally {
            runCatching {
                track.drain()
                track.stop()
            }
            track.close()
            synchronized(this) {
                running = false
                // Playback may have been requested again while we were fading out.
                if (wantPlaying) start()
            }
        }
    }

    fun release() {
        wantPlaying = false
        mixer.closeAll()
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val BLOCK = 1024
        private const val FADE_SECONDS = 0.6f
    }
}

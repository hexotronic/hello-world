package io.github.hexotronic.lauscher.playback

import android.util.Log
import io.github.hexotronic.lauscher.audio.AudioEnhancerHub
import io.github.hexotronic.lauscher.audio.dsp.Crossfeed
import io.github.hexotronic.lauscher.audio.dsp.EnhancerEngine
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import java.io.InputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The desktop's audio player for one book (what ExoPlayer is on Android): plays a list of files
 * one after the other, decoded by FFmpeg (which also changes the speed without changing the
 * pitch), through the sound studio's [EnhancerEngine], on the default sound output.
 *
 * Positions are per file, like ExoPlayer's media items. All methods may be called from any thread.
 */
class BookAudio(private val listener: Listener, private val openOutput: () -> PcmOutput? = ::openSpeakers) {
    interface Listener {
        /** Play/pause, buffering, a new file … – the core reads the state again. */
        fun onChanged()

        /** The last file has been played to its end. */
        fun onEnded()

        fun onError(message: String)
    }

    private val lock = Object()

    // Guarded by lock.
    private var files: List<String> = emptyList()
    private var pendingSeek: Pair<Int, Long>? = null
    private var released = false
    private val marks = ArrayDeque<Mark>()
    private var writtenFrames = 0L

    @Volatile
    var playWhenReady: Boolean = false
        private set

    @Volatile
    var speed: Float = 1f
        private set

    /** Narration volume 0..1 (sleep timer fade, voice ducking). */
    @Volatile
    var volume: Float = 1f

    @Volatile
    var skipSilence: Boolean = false

    @Volatile
    var isBuffering: Boolean = false
        private set

    @Volatile
    var isEnded: Boolean = false
        private set

    @Volatile
    private var lineRunning = false

    val isPlaying: Boolean get() = playWhenReady && lineRunning && !isBuffering && !isEnded

    val mediaItemCount: Int get() = synchronized(lock) { files.size }

    /** Output frame [outFrame] (counted from the last seek) plays file [index] at [startMs]. */
    private class Mark(val outFrame: Long, val index: Int, val startMs: Long, val speed: Float)

    private var line: PcmOutput? = null
    private val thread = Thread({ loop() }, "LauscherBookAudio").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        start()
    }

    fun setPlaylist(paths: List<String>, index: Int, offsetMs: Long) = synchronized(lock) {
        files = paths
        isEnded = false
        pendingSeek = index.coerceIn(0, maxOf(0, paths.size - 1)) to offsetMs.coerceAtLeast(0)
        lock.notifyAll()
    }

    fun seekTo(index: Int, offsetMs: Long) = synchronized(lock) {
        if (files.isEmpty()) return@synchronized
        isEnded = false
        pendingSeek = index.coerceIn(0, files.size - 1) to offsetMs.coerceAtLeast(0)
        lock.notifyAll()
    }

    fun play() = synchronized(lock) {
        if (isEnded) {
            isEnded = false
            pendingSeek = 0 to 0L
        }
        playWhenReady = true
        lock.notifyAll()
        listener.onChanged()
    }

    fun pause() = synchronized(lock) {
        playWhenReady = false
        lock.notifyAll()
        listener.onChanged()
    }

    fun setSpeed(value: Float) = synchronized(lock) {
        if (kotlin.math.abs(value - speed) < 0.001f) return@synchronized
        val (index, pos) = positionLocked()
        speed = value
        if (files.isNotEmpty()) pendingSeek = index to pos
        lock.notifyAll()
    }

    /** The file that is playing (index into the playlist). */
    val currentMediaItemIndex: Int get() = synchronized(lock) { positionLocked().first }

    /** Position in the current file, in milliseconds. */
    val currentPosition: Long get() = synchronized(lock) { positionLocked().second }

    private fun positionLocked(): Pair<Int, Long> {
        pendingSeek?.let { return it }
        val played = playedFrames()
        val mark = marks.lastOrNull { it.outFrame <= played } ?: marks.firstOrNull() ?: return 0 to 0L
        val into = max(0L, played - mark.outFrame)
        return mark.index to mark.startMs + (into * 1000.0 * mark.speed / RATE).toLong()
    }

    /** Frames that have left the speakers (written minus what still waits in the output buffer). */
    private fun playedFrames(): Long {
        val l = line ?: return writtenFrames
        val buffered = (l.bufferSize - l.available()).coerceAtLeast(0) / FRAME_BYTES
        return max(0L, writtenFrames - buffered)
    }

    fun release() {
        synchronized(lock) {
            released = true
            playWhenReady = false
            lock.notifyAll()
        }
        thread.join(2_000)
    }

    // ------------------------------------------------------------------ audio thread

    private var decoder: Process? = null
    private var input: InputStream? = null
    private var decIndex = 0
    private var decStartMs = 0L
    private var decFrames = 0L
    private var decSpeed = 1f
    private var engine: EnhancerEngine? = null
    private var crossfeed: Crossfeed? = null
    private var gain = 1f
    private var silentFrames = 0
    private var level = -90f

    private fun closeDecoder() {
        runCatching { input?.close() }
        decoder?.destroy()
        decoder = null
        input = null
    }

    private fun loop() {
        val bytes = ByteArray(BLOCK * FRAME_BYTES)
        val samples = FloatArray(BLOCK * 2)
        while (true) {
            var seek: Pair<Int, Long>? = null
            var paths: List<String>
            synchronized(lock) {
                while (!released && pendingSeek == null && (!playWhenReady || files.isEmpty() || isEnded)) {
                    if (lineRunning) {
                        line?.stop()
                        lineRunning = false
                        listener.onChanged()
                    }
                    lock.wait()
                }
                if (released) {
                    closeDecoder()
                    line?.close()
                    line = null
                    return
                }
                paths = files
                if (pendingSeek != null) {
                    seek = pendingSeek
                    // The new position is valid once the line is empty and the first block is marked.
                    line?.flush()
                    marks.clear()
                    writtenFrames = 0
                }
            }
            seek?.let { (index, ms) ->
                closeDecoder()
                engine?.flush()
                decIndex = index
                decStartMs = ms
                decFrames = 0
                silentFrames = 0
                synchronized(lock) {
                    marks.addLast(Mark(0, index, ms, speed))
                    if (pendingSeek == seek) pendingSeek = null
                }
                listener.onChanged()
                if (!playWhenReady) return@let
            }
            if (!playWhenReady) continue

            if (line == null) {
                line = openOutput()
                if (line == null) {
                    synchronized(lock) { playWhenReady = false }
                    listener.onError("Keine Tonausgabe gefunden")
                    continue
                }
            }

            if (decIndex >= paths.size) {
                // Everything is decoded: let the line play out, then report the end.
                line?.drain()
                val ended = synchronized(lock) {
                    if (pendingSeek == null && files === paths && !isEnded) {
                        isEnded = true
                        playWhenReady = false
                        true
                    } else {
                        false
                    }
                }
                if (ended) listener.onEnded()
                continue
            }

            if (decoder == null) {
                isBuffering = true
                decSpeed = speed
                val path = paths[decIndex]
                decoder = runCatching {
                    Ffmpeg.decoder(path, decStartMs + (decFrames * 1000.0 * decSpeed / RATE).toLong(), null, RATE, 2, Ffmpeg.tempoFilter(decSpeed))
                }.onFailure { Log.w(TAG, "ffmpeg failed", it) }.getOrNull()
                input = decoder?.inputStream?.buffered(BLOCK * FRAME_BYTES * 4)
                if (decoder == null) {
                    synchronized(lock) { playWhenReady = false }
                    isBuffering = false
                    listener.onError(if (Ffmpeg.available) "Datei nicht lesbar: ${java.io.File(path).name}" else "FFmpeg fehlt – bitte Lauscher neu installieren")
                    continue
                }
            }
            if (decSpeed != speed) {
                // setSpeed() set a seek; it is handled at the top of the loop.
                continue
            }

            val n = Ffmpeg.readFully(input!!, bytes)
            val frames = n / FRAME_BYTES
            if (frames == 0) {
                val p = decoder
                val failed = decFrames == 0L && p != null &&
                    runCatching { p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() != 0 }.getOrDefault(false)
                closeDecoder()
                if (failed && !java.io.File(paths[decIndex]).exists() && !paths[decIndex].startsWith("http")) {
                    synchronized(lock) { playWhenReady = false }
                    isBuffering = false
                    listener.onError("Datei nicht gefunden – bitte Bibliothek neu scannen")
                    continue
                }
                // Next file, without a gap.
                decIndex++
                decStartMs = 0
                decFrames = 0
                if (decIndex < paths.size) synchronized(lock) { marks.addLast(Mark(writtenFrames, decIndex, 0, speed)) }
                continue
            }
            if (isBuffering) {
                isBuffering = false
                listener.onChanged()
            }

            // 16-bit PCM → float
            for (i in 0 until frames * 2) {
                val lo = bytes[2 * i].toInt() and 0xFF
                val hi = bytes[2 * i + 1].toInt()
                samples[i] = ((hi shl 8) or lo).toShort() / 32768f
            }
            val eng = engine ?: EnhancerEngine(RATE, 2).also {
                engine = it
                AudioEnhancerHub.engine = it
            }
            eng.process(samples, frames, AudioEnhancerHub.settings, AudioEnhancerHub.bypass)
            if (AudioEnhancerHub.crossfeed > 0f) {
                (crossfeed ?: Crossfeed(RATE).also { crossfeed = it }).process(samples, frames, AudioEnhancerHub.crossfeed)
            }
            var sum = 0.0
            for (i in 0 until frames * 2) sum += samples[i] * samples[i]
            val db = (10 * log10(sum / (frames * 2) + 1e-12)).toFloat()
            level = if (db > level) db else level * 0.92f + db * 0.08f
            AudioEnhancerHub.speechLevelDb = level

            val blockStartMs = decStartMs + (decFrames * 1000.0 * decSpeed / RATE).toLong()
            decFrames += frames

            // Skip silence: pauses longer than SILENCE_KEEP are shortened to it.
            if (skipSilence && db < SILENCE_DB) {
                silentFrames += frames
                if (silentFrames > RATE * SILENCE_KEEP_MS / 1000) {
                    synchronized(lock) { marks.addLast(Mark(writtenFrames, decIndex, blockStartMs + (frames * 1000.0 * decSpeed / RATE).toLong(), decSpeed)) }
                    continue
                }
            } else {
                silentFrames = 0
            }

            // Volume with a short ramp, then back to 16 bit.
            val target = (volume.coerceIn(0f, 1f) * outputVolume).coerceIn(0f, 2f)
            val step = (target - gain) / frames
            for (f in 0 until frames) {
                gain += step
                for (c in 0..1) {
                    val i = 2 * f + c
                    val v = (samples[i] * gain * 32767f).toInt().coerceIn(-32768, 32767)
                    bytes[2 * i] = (v and 0xFF).toByte()
                    bytes[2 * i + 1] = (v shr 8).toByte()
                }
            }
            gain = target

            val l = line!!
            synchronized(lock) {
                if (pendingSeek != null) return@synchronized
                if (marks.isEmpty() || marks.last().index != decIndex || marks.last().speed != decSpeed) {
                    marks.addLast(Mark(writtenFrames, decIndex, blockStartMs, decSpeed))
                }
                // Forget marks that have been played long ago.
                val played = playedFrames()
                while (marks.size > 2 && marks[1].outFrame <= played) marks.removeFirst()
            }
            if (!lineRunning) {
                l.start()
                lineRunning = true
                listener.onChanged()
            }
            var off = 0
            val len = frames * FRAME_BYTES
            while (off < len) {
                if (synchronized(lock) { pendingSeek != null || released }) break
                val w = l.write(bytes, off, minOf(len - off, CHUNK))
                off += w
                synchronized(lock) { writtenFrames += w / FRAME_BYTES }
                if (w == 0) Thread.sleep(5)
            }
        }
    }

    companion object {
        private const val TAG = "LauscherAudio"
        const val RATE = 44_100
        private const val FRAME_BYTES = 4
        private const val BLOCK = 2048
        private const val CHUNK = 4096
        private const val SILENCE_DB = -48f
        private const val SILENCE_KEEP_MS = 400

        /** Overall narration volume, changed by the voice commands "lauter"/"leiser" (0.1–2). */
        @Volatile
        var outputVolume: Float = 1f
            private set

        fun changeOutputVolume(delta: Float) {
            outputVolume = (outputVolume + delta).coerceIn(0.1f, 2f)
        }

        /** Loudness in dBFS of interleaved samples (for tests). */
        fun rmsDb(samples: FloatArray, count: Int): Float {
            var sum = 0.0
            for (i in 0 until count) sum += samples[i] * samples[i]
            return (20 * log10(sqrt(sum / count.coerceAtLeast(1)) + 1e-9)).toFloat()
        }
    }
}

/** Where the decoded book goes: the speakers, or a stand-in in tests. 16-bit stereo at [BookAudio.RATE]. */
interface PcmOutput {
    /** Bytes the output buffers. */
    val bufferSize: Int

    /** Bytes that can be written now without waiting. */
    fun available(): Int
    fun start()
    fun stop()
    fun flush()
    fun drain()
    fun write(bytes: ByteArray, offset: Int, length: Int): Int
    fun close()
}

/** The system's default sound output (Java Sound). */
fun openSpeakers(): PcmOutput? = runCatching {
    val format = AudioFormat(BookAudio.RATE.toFloat(), 16, 2, true, false)
    val line: SourceDataLine = AudioSystem.getSourceDataLine(format)
    line.open(format, BookAudio.RATE * 4 * 300 / 1000)
    object : PcmOutput {
        override val bufferSize: Int get() = line.bufferSize
        override fun available(): Int = line.available()
        override fun start() = line.start()
        override fun stop() = line.stop()
        override fun flush() = line.flush()
        override fun drain() = line.drain()
        override fun write(bytes: ByteArray, offset: Int, length: Int): Int = line.write(bytes, offset, length)
        override fun close() = line.close()
    }
}.onFailure { Log.w("LauscherAudio", "no audio output", it) }.getOrNull()

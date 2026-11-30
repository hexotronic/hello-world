package io.github.hexotronic.lauscher.music.library

import android.util.Log
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import io.github.hexotronic.lauscher.music.library.core.PlayPlan
import io.github.hexotronic.lauscher.music.library.core.Segment
import io.github.hexotronic.lauscher.music.synth.PcmStream
import java.io.File

/**
 * Decodes a piece (Ogg Vorbis, MP3, …) with FFmpeg on its own thread into a ring buffer of stereo
 * float frames at the mixer's sample rate. The piece can consist of several files and loops
 * ([plan]); joins get tiny fades so they never click. The audio thread only copies from the buffer.
 */
class DecodedFileStream(
    private val files: List<File>,
    private val plan: List<Segment>,
    override val trackId: String,
    private val gain: Float,
    private val outRate: Int,
) : PcmStream {
    private val capacity = outRate * BUFFER_SECONDS
    private val bufL = FloatArray(capacity)
    private val bufR = FloatArray(capacity)

    @Volatile
    private var readPos = 0L

    @Volatile
    private var writePos = 0L

    @Volatile
    private var decoded = false

    @Volatile
    private var closed = false

    override val finished: Boolean get() = decoded && readPos >= writePos

    init {
        Thread({ decodeAll() }, "LauscherMusicDecoder").apply {
            isDaemon = true
            start()
        }
    }

    override fun read(left: FloatArray, right: FloatArray, frames: Int): Int {
        val start = readPos
        val n = minOf(frames.toLong(), writePos - start).toInt()
        for (i in 0 until n) {
            val idx = ((start + i) % capacity).toInt()
            left[i] = bufL[idx] * gain
            right[i] = bufR[idx] * gain
        }
        readPos = start + n
        return n
    }

    override fun close() {
        closed = true
    }

    private fun decodeAll() {
        try {
            val steps = PlayPlan.expand(plan)
            steps.forEachIndexed { i, seg ->
                if (closed) return
                val file = files.getOrNull(seg.file) ?: return
                if (i > 0) Log.i(TAG, "Fortsetzung: $trackId, Teil ${i + 1} von ${steps.size}")
                decodeSegment(file, seg, first = i == 0, last = i == steps.lastIndex)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wiedergabe von $trackId fehlgeschlagen: ${e.message}")
        } finally {
            decoded = true
        }
    }

    /** Decodes [seg] of [file]; fades in at joins, out before jumps and at the very end. */
    private fun decodeSegment(file: File, seg: Segment, first: Boolean, last: Boolean) {
        val fromMs = (seg.fromSec * 1000).toLong().coerceAtLeast(0)
        val lengthMs = if (seg.toSec > 0) ((seg.toSec - seg.fromSec) * 1000).toLong() else null
        val totalFrames = (lengthMs ?: Ffmpeg.probe(file)?.durationMs?.minus(fromMs))?.let { it * outRate / 1000 } ?: -1L
        val fadeIn = if (first) 0L else JOIN_FADE_MS * outRate / 1000
        val fadeOut = (if (last) END_FADE_MS else JOIN_FADE_MS) * outRate / 1000
        val p = Ffmpeg.decoder(file.absolutePath, fromMs, lengthMs, outRate, 2)
        try {
            val input = p.inputStream.buffered(1 shl 16)
            val bytes = ByteArray(4096 * 4)
            var done = 0L
            while (!closed) {
                val n = Ffmpeg.readFully(input, bytes) / 4
                if (n == 0) break
                for (f in 0 until n) {
                    val l = (((bytes[4 * f + 1].toInt()) shl 8) or (bytes[4 * f].toInt() and 0xFF)).toShort() / 32768f
                    val r = (((bytes[4 * f + 3].toInt()) shl 8) or (bytes[4 * f + 2].toInt() and 0xFF)).toShort() / 32768f
                    val pos = done + f
                    var g = 1f
                    if (fadeIn > 0 && pos < fadeIn) g = pos.toFloat() / fadeIn
                    if (totalFrames > 0 && totalFrames - pos < fadeOut) g = minOf(g, (totalFrames - pos).toFloat() / fadeOut)
                    push(l * g.coerceIn(0f, 1f), r * g.coerceIn(0f, 1f))
                }
                done += n
            }
        } finally {
            p.destroy()
        }
    }

    /** Appends one frame to the ring buffer, waiting while it is full. */
    private fun push(l: Float, r: Float) {
        while (writePos - readPos >= capacity - 1) {
            if (closed) return
            Thread.sleep(WAIT_MS)
        }
        val idx = (writePos % capacity).toInt()
        bufL[idx] = l
        bufR[idx] = r
        writePos += 1
    }

    companion object {
        private const val TAG = "LauscherMusik"
        private const val BUFFER_SECONDS = 3
        private const val WAIT_MS = 40L
        private const val JOIN_FADE_MS = 6L
        private const val END_FADE_MS = 2500L
    }
}

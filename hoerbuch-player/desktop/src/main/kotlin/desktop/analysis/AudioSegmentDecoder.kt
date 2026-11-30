package io.github.hexotronic.lauscher.analysis

import android.content.Context
import android.net.Uri
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import io.github.hexotronic.lauscher.desktop.toFile

/**
 * Decodes a time range of an audio file into 16 kHz mono float samples, the input format
 * of whisper.cpp. FFmpeg reads every format (MP3, AAC/M4B, FLAC, Opus, WAV …).
 */
object AudioSegmentDecoder {
    const val TARGET_RATE = 16_000

    fun decode(context: Context, uri: Uri, startMs: Long, durationMs: Long): FloatArray {
        val input = uri.toFile()?.absolutePath ?: uri.toString()
        return Ffmpeg.decodeMono(input, startMs, durationMs, TARGET_RATE)
    }

    /** Linear resampling (kept for callers of the Android version). */
    fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || input.isEmpty()) return input
        val outLen = (input.size.toLong() * to / from).toInt()
        val out = FloatArray(outLen)
        val step = from.toDouble() / to
        for (i in 0 until outLen) {
            val pos = i * step
            val j = pos.toInt()
            val frac = (pos - j).toFloat()
            val a = input[j.coerceAtMost(input.size - 1)]
            val b = input[(j + 1).coerceAtMost(input.size - 1)]
            out[i] = a + (b - a) * frac
        }
        return out
    }
}

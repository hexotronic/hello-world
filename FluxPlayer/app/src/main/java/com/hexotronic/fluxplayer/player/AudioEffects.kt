package com.hexotronic.fluxplayer.player

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log
import com.hexotronic.fluxplayer.data.Prefs
import kotlin.math.log10
import kotlin.math.roundToInt

/** Equalizer, Lautstärke-Boost (bis 200 %) und Nachtmodus (Dynamik begrenzen) auf der Audio-Session des Players. */
class AudioEffects(private val prefs: Prefs) {

    private var equalizer: Equalizer? = null
    private var loudness: LoudnessEnhancer? = null
    private var dynamics: Any? = null // DynamicsProcessing (ab Android 9)
    private var sessionId = 0
    var boostPercent: Int = 100
        private set

    val available: Boolean get() = equalizer != null

    init {
        Loudness.enabled = prefs.loudnessNormalize
        DialogBoost.level = prefs.dialogLevel
    }

    /** Dialog verstärken: off, light, strong (eigener Ton-Prozessor im Player, siehe [DialogProcessor]) */
    var dialog: String
        get() = prefs.dialogLevel
        set(v) {
            val id = DialogBoost.LEVELS.firstOrNull { it.id == v }?.id ?: "off"
            prefs.dialogLevel = id
            DialogBoost.level = id
        }

    /** Lautstärke angleichen (eigener Ton-Prozessor im Player, siehe [Loudness]) */
    var normalize: Boolean
        get() = prefs.loudnessNormalize
        set(v) {
            prefs.loudnessNormalize = v
            Loudness.enabled = v
        }

    fun attach(audioSessionId: Int) {
        if (audioSessionId == sessionId && equalizer != null) return
        release()
        if (audioSessionId <= 0) return
        sessionId = audioSessionId
        equalizer = try {
            Equalizer(0, audioSessionId).also { eq ->
                val bands = prefs.eqBands
                if (prefs.eqPreset in 0 until eq.numberOfPresets) {
                    eq.usePreset(prefs.eqPreset.toShort())
                } else if (bands.size == eq.numberOfBands.toInt()) {
                    bands.forEachIndexed { i, level -> eq.setBandLevel(i.toShort(), level.toShort()) }
                }
                eq.enabled = prefs.eqEnabled
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Equalizer nicht verfügbar", e)
            null
        }
        loudness = try {
            LoudnessEnhancer(audioSessionId)
        } catch (e: Throwable) {
            Log.w(TAG, "LoudnessEnhancer nicht verfügbar", e)
            null
        }
        setBoost(boostPercent)
        applyNightMode()
    }

    // --- Nachtmodus: laute Stellen zusammendrücken, leise anheben (Kompressor + Begrenzer)
    val nightModeSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    var nightMode: Boolean
        get() = prefs.nightMode
        set(v) {
            prefs.nightMode = v
            applyNightMode()
        }

    private fun applyNightMode() {
        if (!nightModeSupported) return
        val on = prefs.nightMode
        var dp = dynamics as DynamicsProcessing?
        if (!on) {
            try { dp?.enabled = false } catch (_: Throwable) { }
            return
        }
        if (dp == null && sessionId > 0) {
            dp = try {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    false, 0, true, 1, false, 0, true
                ).build()
                DynamicsProcessing(0, sessionId, cfg).also { p ->
                    // ein Band über alles: ab −32 dB stark verdichten, danach +12 dB anheben (leise Stimmen lauter)
                    p.setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20000f, 5f, 250f, 5f, -32f, 12f, -90f, 1f, 0f, 12f))
                    p.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -3f, 0f))
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Nachtmodus nicht verfügbar", e)
                null
            }
            dynamics = dp
        }
        try { dp?.enabled = true } catch (_: Throwable) { }
    }

    fun setBoost(percent: Int) {
        boostPercent = percent.coerceIn(100, 300)
        val le = loudness ?: return
        try {
            val gainMb = (2000.0 * log10(boostPercent / 100.0)).roundToInt()
            le.setTargetGain(gainMb)
            le.enabled = gainMb > 0
        } catch (e: Throwable) {
            Log.w(TAG, "Boost fehlgeschlagen", e)
        }
    }

    // --- Equalizer
    var enabled: Boolean
        get() = equalizer?.enabled == true
        set(v) {
            prefs.eqEnabled = v
            try {
                equalizer?.enabled = v
            } catch (_: Throwable) {
            }
        }

    fun presets(): List<String> {
        val eq = equalizer ?: return emptyList()
        return try {
            List(eq.numberOfPresets.toInt()) { eq.getPresetName(it.toShort()) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun currentPreset(): Int = prefs.eqPreset

    fun usePreset(index: Int) {
        val eq = equalizer ?: return
        try {
            eq.usePreset(index.toShort())
            prefs.eqPreset = index
            prefs.eqBands = bandLevels()
        } catch (_: Throwable) {
        }
    }

    fun bandCount(): Int = equalizer?.numberOfBands?.toInt() ?: 0

    fun levelRange(): Pair<Int, Int> {
        val r = equalizer?.bandLevelRange ?: return -1500 to 1500
        return r[0].toInt() to r[1].toInt()
    }

    fun centerFrequencyHz(band: Int): Int = (equalizer?.getCenterFreq(band.toShort()) ?: 0) / 1000

    fun bandLevels(): List<Int> {
        val eq = equalizer ?: return emptyList()
        return List(eq.numberOfBands.toInt()) { eq.getBandLevel(it.toShort()).toInt() }
    }

    fun setBandLevel(band: Int, level: Int) {
        val eq = equalizer ?: return
        try {
            eq.setBandLevel(band.toShort(), level.toShort())
            prefs.eqPreset = -1
            prefs.eqBands = bandLevels()
        } catch (_: Throwable) {
        }
    }

    fun release() {
        try {
            equalizer?.release()
        } catch (_: Throwable) {
        }
        try {
            loudness?.release()
        } catch (_: Throwable) {
        }
        if (nightModeSupported) {
            try {
                (dynamics as DynamicsProcessing?)?.release()
            } catch (_: Throwable) {
            }
        }
        equalizer = null
        loudness = null
        dynamics = null
        sessionId = 0
    }

    private companion object {
        const val TAG = "AudioEffects"
    }
}

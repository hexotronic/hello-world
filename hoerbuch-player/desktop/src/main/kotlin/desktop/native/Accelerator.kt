package io.github.hexotronic.lauscher.analysis

import android.util.Log
import io.github.hexotronic.lauscher.LauscherApp
import io.github.hexotronic.lauscher.desktop.NativeSupport
import io.github.hexotronic.lauscher.llm.LlamaNative
import io.github.hexotronic.lauscher.whisper.WhisperNative
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The graphics card for the local AI (desktop version): speech recognition and language model
 * run on it through Vulkan when the "gpu" libraries could be loaded (see [NativeSupport]).
 * Each model falls back to the CPU on its own when the card lacks memory.
 */
object Accelerator {
    private const val TAG = "LauscherGpu"
    private val prefs by lazy { LauscherApp.instance.getSharedPreferences("gpu", 0) }

    private val _gpu = MutableStateFlow<String?>(null)
    val gpu: StateFlow<String?> = _gpu.asStateFlow()

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /**
     * Loads the libraries and asks which cards there are (once, in the background at start).
     * A crash of a broken graphics driver here is remembered, see [NativeSupport.gpuProbeStarted].
     */
    @Synchronized
    fun probe() {
        if (_gpu.value != null) return
        val on = prefs.getBoolean("enabled", true)
        _enabled.value = on
        if (NativeSupport.gpuBlocked) {
            _gpu.value = BLOCKED
            _enabled.value = false
            return
        }
        NativeSupport.gpuProbeStarted()
        val cards = runCatching { LlamaNative.gpus() }.getOrDefault(emptyList())
        runCatching { WhisperNative.variant }
        NativeSupport.gpuProbeFinished()
        _gpu.value = cards.firstOrNull()
        Log.i(TAG, if (cards.isEmpty()) "Keine nutzbare Grafikkarte – die KI rechnet auf dem Prozessor" else "Grafikkarte: ${cards.joinToString()}")
        apply(on)
    }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        _enabled.value = on
        if (_gpu.value == BLOCKED) {
            // Tried again at the next start (perhaps the driver was updated in between).
            if (on) NativeSupport.resetGpuCrash()
            return
        }
        apply(on)
    }

    private const val BLOCKED = "Nach einem Absturz des Grafiktreibers abgeschaltet – einschalten, um es beim nächsten Start erneut zu versuchen"

    /** Takes effect for the next model that is loaded. */
    private fun apply(on: Boolean) {
        LlamaNative.useGpu(on)
        WhisperNative.useGpu(on)
    }
}

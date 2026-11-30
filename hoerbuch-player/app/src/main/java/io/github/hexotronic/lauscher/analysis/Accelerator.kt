package io.github.hexotronic.lauscher.analysis

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The graphics card for the local AI. Phones compute on the CPU, so on Android there is none;
 * the desktop build (Lauscher for Windows) has its own version of this object.
 */
object Accelerator {
    /** The card the AI runs on ("NVIDIA GeForce RTX 3060 (12 GB)"), null when there is none. */
    val gpu: StateFlow<String?> = MutableStateFlow(null)

    /** Whether the card is used (the listener can switch it off). */
    val enabled: StateFlow<Boolean> = MutableStateFlow(false)

    fun setEnabled(on: Boolean) = Unit
}

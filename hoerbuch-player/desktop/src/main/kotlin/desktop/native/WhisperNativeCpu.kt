package io.github.hexotronic.lauscher.whisper

import io.github.hexotronic.lauscher.desktop.NativeSupport

/** Desktop version: see [NativeSupport]. */
internal object NativeCpu {
    val supportsFast: Boolean get() = NativeSupport.supportsFast

    fun load(name: String): String = NativeSupport.load(name)

    val performanceCores: Int get() = NativeSupport.performanceCores
}

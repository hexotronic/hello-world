package io.github.hexotronic.lauscher.llm

import java.io.Closeable

/**
 * A local large language model (any GGUF file) running via llama.cpp: on the phone's CPU, on a
 * PC also on the graphics card.
 * Not thread-safe: use one instance from one thread at a time.
 */
class LlamaNative private constructor(private var handle: Long) : Closeable {

    val contextSize: Int get() = nativeContextSize(handle)

    /** Formats a system and user message with the model's chat template. */
    fun chatPrompt(system: String, user: String): String =
        String(nativeChatPrompt(handle, system.toByteArray(), user.toByteArray()), Charsets.UTF_8)

    fun countTokens(text: String): Int = nativeCountTokens(handle, text.toByteArray())

    /**
     * Generates text. With a GBNF [grammar] the output always matches it.
     * Returns null on errors (e.g. prompt too long).
     */
    fun generate(prompt: String, grammar: String? = null, maxTokens: Int = 512, temperature: Float = 0.2f, seed: Int = 42): String? {
        val bytes = nativeGenerate(handle, prompt.toByteArray(), grammar, maxTokens, temperature, seed)
        return if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8)
    }

    /** Stops a running [generate] from another thread. */
    fun cancel() = nativeCancel(handle)

    override fun close() {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
        }
    }

    companion object {
        /** "schnell" or "standard", see [NativeCpu]. */
        val variant: String = NativeCpu.load("lauscher_llm")

        /** Loads a GGUF model; returns null if the file is not a usable model. */
        fun load(path: String, contextSize: Int = 4096, threads: Int = defaultThreads()): LlamaNative? {
            val h = nativeLoad(path, contextSize, threads)
            return if (h == 0L) null else LlamaNative(h)
        }

        fun defaultThreads(): Int = NativeCpu.performanceCores

        /**
         * The graphics cards the library can compute on ("NVIDIA GeForce RTX 3060 (12 GB)"), empty
         * on phones and in builds without a graphics-card backend.
         */
        fun gpus(): List<String> = runCatching { String(nativeGpuInfo(), Charsets.UTF_8) }.getOrDefault("")
            .lines().filter { it.isNotBlank() }.map { line ->
                val parts = line.split('|')
                val name = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: parts[0]
                val mb = parts.getOrNull(2)?.toLongOrNull() ?: 0
                if (mb > 0) "$name (${(mb + 512) / 1024} GB)" else name
            }

        /** Puts models loaded from now on onto the graphics card (true) or the CPU only (false). */
        fun useGpu(on: Boolean) {
            runCatching { nativeSetGpuLayers(if (on) 999 else 0) }
        }

        @JvmStatic private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
        @JvmStatic private external fun nativeChatPrompt(handle: Long, system: ByteArray, user: ByteArray): ByteArray
        @JvmStatic private external fun nativeCountTokens(handle: Long, text: ByteArray): Int
        @JvmStatic private external fun nativeContextSize(handle: Long): Int
        @JvmStatic private external fun nativeGenerate(
            handle: Long,
            prompt: ByteArray,
            grammar: String?,
            maxTokens: Int,
            temperature: Float,
            seed: Int,
        ): ByteArray
        @JvmStatic private external fun nativeCancel(handle: Long)
        @JvmStatic private external fun nativeSetGpuLayers(layers: Int)
        @JvmStatic private external fun nativeGpuInfo(): ByteArray
        @JvmStatic private external fun nativeFree(handle: Long)
    }
}

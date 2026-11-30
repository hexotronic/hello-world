package io.github.hexotronic.lauscher

/** What differs between the phone app and Lauscher for Windows (the desktop build has its own copy). */
object Platform {
    val isDesktop: Boolean = false

    /** How long loaded AI models stay in memory after their last use; a phone needs the memory back soon. */
    val modelKeepAliveMs: Long = 2 * 60_000L

    /** Whether tapping a book starts it right away (default of the setting). */
    val playOnOpenDefault: Boolean = true
}

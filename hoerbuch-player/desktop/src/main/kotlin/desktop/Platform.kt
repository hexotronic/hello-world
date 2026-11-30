package io.github.hexotronic.lauscher

/** What differs between the phone app and Lauscher for Windows (desktop version). */
object Platform {
    val isDesktop: Boolean = true

    /** A PC has the memory: models stay loaded for 20 minutes after their last use. */
    val modelKeepAliveMs: Long = 20 * 60_000L

    /** Clicking a book shows it; playing starts with the play button. */
    val playOnOpenDefault: Boolean = false
}

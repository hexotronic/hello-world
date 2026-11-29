package android.os

/** Time since the app started, never jumping with the wall clock (as on Android). */
object SystemClock {
    private val start = System.nanoTime()

    @JvmStatic fun elapsedRealtime(): Long = (System.nanoTime() - start) / 1_000_000 + 1_000_000
    @JvmStatic fun uptimeMillis(): Long = elapsedRealtime()
    @JvmStatic fun elapsedRealtimeNanos(): Long = System.nanoTime() - start + 1_000_000_000_000
    @JvmStatic fun sleep(ms: Long) = Thread.sleep(ms)
}

/** No Android version on the desktop: every "Android 12+" feature check is false. */
object Build {
    @JvmField val MODEL: String = System.getProperty("os.name").orEmpty()
    @JvmField val MANUFACTURER: String = System.getProperty("os.arch").orEmpty()
    @JvmField val BRAND: String = "PC"
    @JvmField val DEVICE: String = "pc"
    @JvmField val SUPPORTED_ABIS: Array<String> = arrayOf(System.getProperty("os.arch").orEmpty())

    object VERSION {
        @JvmField val SDK_INT: Int = 0
        @JvmField val RELEASE: String = System.getProperty("os.version").orEmpty()
    }

    object VERSION_CODES {
        const val O = 26
        const val P = 28
        const val Q = 29
        const val R = 30
        const val S = 31
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
    }
}

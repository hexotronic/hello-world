package android.app

import android.content.Context
import java.lang.management.ManagementFactory

/** The app object; on the desktop it is created once by main(). */
open class Application : Context() {
    open fun onCreate() = Unit
}

/** Only the memory figures (models are offered by the size of the RAM). */
class ActivityManager {
    class MemoryInfo {
        @JvmField var totalMem: Long = 0
        @JvmField var availMem: Long = 0
        @JvmField var threshold: Long = 0
        @JvmField var lowMemory: Boolean = false
    }

    fun getMemoryInfo(outInfo: MemoryInfo) {
        val os = ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean
        outInfo.totalMem = os?.totalMemorySize ?: Runtime.getRuntime().maxMemory()
        outInfo.availMem = os?.freeMemorySize ?: Runtime.getRuntime().freeMemory()
        outInfo.threshold = 512L * 1024 * 1024
        outInfo.lowMemory = outInfo.availMem < outInfo.threshold
    }

    val isLowRamDevice: Boolean get() = false
}

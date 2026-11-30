package io.github.hexotronic.lauscher.desktop

import android.util.Log
import com.sun.management.HotSpotDiagnosticMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit

/**
 * Loads the llama.cpp / whisper.cpp libraries built for Windows (lauscher_llm.dll …): the "fast"
 * build (AVX2, FMA, F16C) when the CPU has those instructions, otherwise the portable one.
 */
object NativeSupport {
    private const val TAG = "LauscherNative"

    /** The JVM has already checked the CPU: UseAVX ≥ 2 means AVX2 (every such CPU also has F16C). */
    val supportsFast: Boolean by lazy {
        runCatching {
            val bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
            val avx = bean.getVMOption("UseAVX").value.toInt()
            val fma = bean.getVMOption("UseFMA").value.toBoolean()
            avx >= 2 && fma
        }.getOrDefault(false)
    }

    private val probeMarker: File get() = File(DesktopPaths.home, "gpu-check.running")
    private val blockedMarker: File get() = File(DesktopPaths.home, "gpu-off-after-crash")

    /**
     * The last start crashed while the graphics driver was asked for its cards (a broken driver):
     * the card stays off until the listener switches it on again ([resetGpuCrash]).
     */
    val gpuBlocked: Boolean by lazy {
        if (probeMarker.isFile) {
            Log.w(TAG, "Der Grafiktreiber ist beim letzten Start abgestürzt – die KI rechnet auf dem Prozessor")
            runCatching { blockedMarker.writeText("${System.currentTimeMillis()}") }
            probeMarker.delete()
        }
        blockedMarker.isFile
    }

    /**
     * Graphics cards are used through Vulkan, whose loader (vulkan-1.dll) every current graphics
     * driver installs. Off when LAUSCHER_GPU=0 is set or after a driver crash.
     */
    val gpuAllowed: Boolean by lazy {
        val vulkan = !DesktopPaths.isWindows || File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\vulkan-1.dll").isFile
        vulkan && !gpuBlocked && System.getenv("LAUSCHER_GPU") != "0"
    }

    fun gpuProbeStarted() {
        if (gpuAllowed) runCatching { probeMarker.writeText("${System.currentTimeMillis()}") }
    }

    fun gpuProbeFinished() {
        probeMarker.delete()
    }

    /** Lets the next start try the graphics card again (after a driver update). */
    fun resetGpuCrash() {
        blockedMarker.delete()
    }

    /** Loads "<name>_gpu" or "<name>_fast" when possible, otherwise "<name>". Returns the variant label. */
    fun load(name: String): String {
        if (supportsFast && gpuAllowed) {
            val gpu = DesktopPaths.library(name + "_gpu")
            if (gpu != null) {
                try {
                    System.load(gpu.absolutePath)
                    Log.i(TAG, "${gpu.name} geladen (AVX2 + Grafikkarte über Vulkan)")
                    return "schnell, Grafikkarte"
                } catch (e: UnsatisfiedLinkError) {
                    Log.w(TAG, "${gpu.name} nicht ladbar (kein Vulkan?)", e)
                }
            }
        }
        if (supportsFast) {
            val fast = DesktopPaths.library(name + "_fast")
            if (fast != null) {
                try {
                    System.load(fast.absolutePath)
                    Log.i(TAG, "${fast.name} geladen (AVX2)")
                    return "schnell"
                } catch (e: UnsatisfiedLinkError) {
                    Log.w(TAG, "${fast.name} nicht ladbar", e)
                }
            }
        }
        val lib = DesktopPaths.library(name)
        if (lib != null) System.load(lib.absolutePath) else System.loadLibrary(name)
        Log.i(TAG, "${lib?.name ?: name} geladen")
        return "standard"
    }

    /**
     * Physical cores (at most 8): ggml gets slower with hyper-threads or many small cores.
     * Windows reports them through CIM, Linux in /proc/cpuinfo.
     */
    val performanceCores: Int by lazy {
        val logical = Runtime.getRuntime().availableProcessors()
        val physical = runCatching {
            if (DesktopPaths.isWindows) {
                val p = ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-CimInstance Win32_Processor | Measure-Object -Property NumberOfCores -Sum).Sum",
                ).redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText().trim()
                p.waitFor(10, TimeUnit.SECONDS)
                out.lines().last().trim().toInt()
            } else {
                File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("cpu cores") }!!.substringAfter(':').trim().toInt()
            }
        }.getOrNull()
        (physical ?: (logical / 2)).coerceIn(2, 8).coerceAtMost(maxOf(2, logical))
    }

    /**
     * A path the C libraries can open: whisper.cpp opens files with the ANSI code page on Windows,
     * so a model under C:\Users\Jürgen\… is handed over by its short 8.3 name.
     */
    fun nativePath(path: String): String {
        if (!DesktopPaths.isWindows || path.all { it.code < 128 }) return path
        return runCatching {
            val p = ProcessBuilder("cmd.exe", "/c", "for %I in (\"$path\") do @echo %~sI").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText().trim().lines().last().trim()
            p.waitFor(10, TimeUnit.SECONDS)
            out.takeIf { it.isNotEmpty() && it.all { c -> c.code < 128 } && File(it).exists() }
        }.getOrNull() ?: path
    }
}

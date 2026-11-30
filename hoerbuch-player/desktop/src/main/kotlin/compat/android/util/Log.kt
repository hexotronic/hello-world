package android.util

import io.github.hexotronic.lauscher.desktop.DesktopPaths
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Android's log: to the console and to lauscher.log in the data folder (handy for bug reports). */
object Log {
    private val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    private val file: File by lazy {
        File(DesktopPaths.home, "lauscher.log").also { f ->
            // Keep it small: start over when it is larger than 2 MB.
            if (f.length() > 2_000_000) f.renameTo(File(DesktopPaths.home, "lauscher.old.log"))
        }
    }

    @Synchronized
    private fun write(level: Char, tag: String?, msg: String?, tr: Throwable? = null): Int {
        val line = buildString {
            append(LocalDateTime.now().format(time)).append(' ').append(level).append('/').append(tag).append(": ").append(msg)
            if (tr != null) append('\n').append(StringWriter().also { tr.printStackTrace(PrintWriter(it)) })
        }
        System.err.println(line)
        runCatching { file.appendText(line + "\n") }
        return line.length
    }

    @JvmStatic fun v(tag: String?, msg: String): Int = write('V', tag, msg)
    @JvmStatic fun d(tag: String?, msg: String): Int = write('D', tag, msg)
    @JvmStatic fun i(tag: String?, msg: String): Int = write('I', tag, msg)
    @JvmStatic fun i(tag: String?, msg: String?, tr: Throwable?): Int = write('I', tag, msg, tr)
    @JvmStatic fun w(tag: String?, msg: String): Int = write('W', tag, msg)
    @JvmStatic fun w(tag: String?, msg: String?, tr: Throwable?): Int = write('W', tag, msg, tr)
    @JvmStatic fun w(tag: String?, tr: Throwable?): Int = write('W', tag, tr?.message, tr)
    @JvmStatic fun e(tag: String?, msg: String): Int = write('E', tag, msg)
    @JvmStatic fun e(tag: String?, msg: String?, tr: Throwable?): Int = write('E', tag, msg, tr)
    @JvmStatic fun getStackTraceString(tr: Throwable?): String = tr?.let { StringWriter().also { w -> it.printStackTrace(PrintWriter(w)) }.toString() }.orEmpty()
}

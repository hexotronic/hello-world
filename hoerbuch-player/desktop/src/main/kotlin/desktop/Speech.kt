package io.github.hexotronic.lauscher.desktop

import android.util.Log
import java.util.concurrent.Executors
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.math.PI
import kotlin.math.sin

/**
 * Spoken answers of the voice control: the Windows voices (System.Speech, a German one when
 * installed), espeak-ng or spd-say elsewhere; and a short confirmation beep.
 */
object Speech {
    private const val TAG = "LauscherSpeech"
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "LauscherSpeech").apply { isDaemon = true } }

    private const val WINDOWS_SCRIPT =
        "[Console]::InputEncoding = [System.Text.Encoding]::UTF8; Add-Type -AssemblyName System.Speech; " +
            "\$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
            "\$v = \$s.GetInstalledVoices() | Where-Object { \$_.VoiceInfo.Culture.Name -like 'de*' } | Select-Object -First 1; " +
            "if (\$v) { \$s.SelectVoice(\$v.VoiceInfo.Name) }; " +
            "\$s.Speak([Console]::In.ReadToEnd())"

    fun say(text: String) {
        worker.execute {
            val ok = runCatching {
                val cmd = if (DesktopPaths.isWindows) {
                    listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", WINDOWS_SCRIPT)
                } else {
                    listOf("espeak-ng", "-v", "de", "--stdin")
                }
                val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
                p.outputStream.use { it.write(text.toByteArray(if (DesktopPaths.isWindows) Charsets.UTF_8 else Charsets.UTF_8)) }
                p.inputStream.readBytes()
                p.waitFor() == 0
            }.getOrDefault(false)
            if (!ok) {
                Log.w(TAG, "Keine Sprachausgabe verfügbar – Ton statt „$text“")
                tone()
            }
        }
    }

    fun beep() = worker.execute { tone() }

    private fun tone() {
        runCatching {
            val rate = 44_100
            val format = AudioFormat(rate.toFloat(), 16, 1, true, false)
            val line = AudioSystem.getSourceDataLine(format)
            line.open(format)
            val n = rate * 150 / 1000
            val bytes = ByteArray(n * 2)
            for (i in 0 until n) {
                val env = minOf(1f, minOf(i, n - i) / (rate * 0.01f))
                val v = (sin(2 * PI * 880 * i / rate) * 0.3 * env * 32767).toInt()
                bytes[2 * i] = (v and 0xFF).toByte()
                bytes[2 * i + 1] = (v shr 8).toByte()
            }
            line.start()
            line.write(bytes, 0, bytes.size)
            line.drain()
            line.close()
        }
    }
}

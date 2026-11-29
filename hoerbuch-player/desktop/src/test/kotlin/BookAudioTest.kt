// Runs on any desktop with ffmpeg on the PATH: ../gradlew -p desktop test --tests BookAudioTest
// (a simulated sound card, so no speakers are needed).
import io.github.hexotronic.lauscher.playback.BookAudio
import io.github.hexotronic.lauscher.playback.PcmOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Plays at real time like a sound card: bytes leave the buffer as the clock runs while started. */
class FakeOutput : PcmOutput {
    private val bytesPerMs = BookAudio.RATE * 4 / 1000.0
    override val bufferSize = BookAudio.RATE * 4 * 300 / 1000
    private var queued = 0.0
    private var running = false
    private var last = System.nanoTime()
    @Volatile var played = 0L

    @Synchronized private fun tick() {
        val now = System.nanoTime()
        if (running) {
            val out = minOf(queued, (now - last) / 1e6 * bytesPerMs)
            queued -= out
            played += out.toLong()
        }
        last = now
    }

    @Synchronized override fun available(): Int { tick(); return (bufferSize - queued).toInt().coerceAtLeast(0) }
    @Synchronized override fun start() { tick(); running = true }
    @Synchronized override fun stop() { tick(); running = false }
    @Synchronized override fun flush() { tick(); queued = 0.0 }
    override fun drain() { while (available() < bufferSize) Thread.sleep(5) }
    override fun write(bytes: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val free = available() / 4 * 4
            if (free > 0) {
                val n = minOf(free, length)
                synchronized(this) { queued += n }
                return n
            }
            Thread.sleep(3)
        }
    }
    override fun close() = Unit
}

class BookAudioTest {
    companion object {
        lateinit var a: File
        lateinit var b: File

        @BeforeClass @JvmStatic fun files() {
            val dir = File("build/tones").apply { mkdirs() }
            a = File(dir, "a.mp3"); b = File(dir, "b.m4a")
            for ((f, hz) in listOf(a to 440, b to 660)) {
                if (!f.exists()) {
                    val p = ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=$hz:duration=5", f.absolutePath).inheritIO().start()
                    check(p.waitFor() == 0)
                }
            }
        }
    }

    private class Events : BookAudio.Listener {
        val ended = CountDownLatch(1)
        var errors = ArrayList<String>()
        override fun onChanged() = Unit
        override fun onEnded() = ended.countDown()
        override fun onError(message: String) { errors.add(message) }
    }

    private fun near(expected: Long, actual: Long, tolerance: Long = 350) =
        assertTrue("expected ~$expected ms, got $actual ms", kotlin.math.abs(expected - actual) <= tolerance)

    @Test fun playsSeeksChangesSpeedAndEnds() {
        val events = Events()
        val out = FakeOutput()
        val audio = BookAudio(events) { out }
        audio.setPlaylist(listOf(a.absolutePath, b.absolutePath), 0, 1_000)
        assertEquals(1_000L, audio.currentPosition)
        audio.play()
        Thread.sleep(1_500)
        assertTrue(audio.isPlaying)
        assertEquals(0, audio.currentMediaItemIndex)
        near(2_500, audio.currentPosition)

        // Pause keeps the position.
        audio.pause()
        Thread.sleep(300)
        val paused = audio.currentPosition
        Thread.sleep(700)
        assertEquals(paused, audio.currentPosition)
        assertTrue(!audio.isPlaying)

        // Seek near the end of the first file: playback goes on into the second without a gap.
        audio.seekTo(0, 4_200)
        audio.play()
        Thread.sleep(1_800)
        assertEquals(1, audio.currentMediaItemIndex)
        near(1_000, audio.currentPosition)

        // Double speed: about two seconds of book per second.
        audio.setSpeed(2f)
        val before = audio.currentPosition
        Thread.sleep(1_000)
        near(before + 2_000, audio.currentPosition, 450)

        // The end of the last file is reported once.
        assertTrue("no end", events.ended.await(6, TimeUnit.SECONDS))
        assertTrue(audio.isEnded)
        assertTrue(!audio.playWhenReady)
        near(5_000, audio.currentPosition, 400)
        assertTrue(events.errors.toString(), events.errors.isEmpty())
        audio.release()
    }

    @Test fun skipsLongSilence() {
        val dir = File("build/tones")
        val gap = File(dir, "gap.wav")
        if (!gap.exists()) {
            // 1 s tone, 3 s silence, 1 s tone
            val p = ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
                "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono:d=3", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
                "-filter_complex", "[0][1][2]concat=n=3:v=0:a=1", gap.absolutePath).inheritIO().start()
            check(p.waitFor() == 0)
        }
        val events = Events()
        val out = FakeOutput()
        val audio = BookAudio(events) { out }
        audio.skipSilence = true
        audio.setPlaylist(listOf(gap.absolutePath), 0, 0)
        audio.play()
        assertTrue("silence was not shortened", events.ended.await(4, TimeUnit.SECONDS))
        near(5_000, audio.currentPosition, 400)
        audio.release()
    }
}

package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Display power mode set, CPU speed get/set, Media store remove (RESEARCH §52). */
@OptIn(ExperimentalCoroutinesApi::class)
class PowerExtraBlocksTest {
    private val fakes = Fakes()

    @Test
    fun `display power mode set calls the privileged service`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "battery.display_power_mode_set", Port.OK to 3, params = mapOf("mode" to fixed("off"))),
            block(3, "battery.display_power_mode_set", params = mapOf("displayId" to fixed(4619827259835644672L.toDouble()))),
        ))
        advanceUntilIdle()
        assertEquals("DISPLAY_POWER  0", fakes.privileged.systemCalls[0])
        assertTrue(fakes.privileged.systemCalls[1].startsWith("DISPLAY_POWER 46198272598356"), fakes.privileged.systemCalls[1])
        assertTrue(fakes.privileged.systemCalls[1].endsWith(" 2"))
    }

    @Test
    fun `cpu speed get reads cpufreq`() = runTest {
        fakes.privileged.result = ShellResult(0, "#0-3,6-7\n#schedutil performance powersave\n#schedutil\n#300000\n#2400000\n#\n", "")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "battery.cpu_speed_get", Port.OK to 3, params = mapOf("cpu" to fixed(2)), outputs = mapOf(
                "count" to "c", "governors" to "gs", "governor" to "g", "min" to "lo", "max" to "hi", "userspace" to "u",
            )),
            log(3, "{c} {gs} {g} {lo} {hi} {u}"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("6 [\"schedutil\",\"performance\",\"powersave\"] schedutil 300000 2400000 "), engine.appended())
        assertTrue(fakes.privileged.commands.single().first.last().contains("/sys/devices/system/cpu/cpu2/cpufreq/scaling_governor"))
    }

    @Test
    fun `cpu speed set writes every present cpu and reports refusals`() = runTest {
        var calls = 0
        fakes.privileged.onExec = { cmd ->
            calls++
            fakes.privileged.result = if (cmd.first() == "cat") ShellResult(0, "0-1\n", "") else ShellResult(1, "", "Permission denied")
        }
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "battery.cpu_speed_set", params = mapOf(
            "governor" to fixed("performance"), "max" to fixed(1800000),
        ))))
        advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(
            "echo performance > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor && echo 1800000 > /sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq && " +
                "echo performance > /sys/devices/system/cpu/cpu1/cpufreq/scaling_governor && echo 1800000 > /sys/devices/system/cpu/cpu1/cpufreq/scaling_max_freq",
            fakes.privileged.commands.last().first.last(),
        )
        assertEquals(listOf("CPU speed set failed: Permission denied"), engine.appended())
    }

    @Test
    fun `media store remove hides a directory and rescans it`() = runTest {
        File(fakes.root, "Private/a.jpg").apply { parentFile.mkdirs(); writeText("x") }
        File(fakes.root, "one.jpg").writeText("x")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "media.media_store_remove", Port.OK to 3, params = mapOf("path" to fixed("Private"))),
            block(3, "media.media_store_remove", params = mapOf("path" to fixed("one.jpg"))),
        ))
        advanceUntilIdle()
        assertTrue(File(fakes.root, "Private/.nomedia").exists())
        assertEquals(listOf(File(fakes.root, "Private/a.jpg")), fakes.media.scanned)
        assertTrue(engine.appended().single().startsWith("Android can't remove a single file"))
    }

    @Test
    fun `cpu lists are counted`() {
        assertEquals(8, CpuFreq.count("0-7"))
        assertEquals(listOf(0, 1, 4), CpuFreq.cpus("0-1,4\n"))
    }
}

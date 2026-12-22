package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Shell command (privileged) and the reliability helpers of 0.11.0 (RESEARCH §19). */
@OptIn(ExperimentalCoroutinesApi::class)
class ShellAndPrivilegedTest {
    private val fakes = Fakes()

    private fun shellFlow(type: String, command: String, directory: String? = null): app.flowpilot.model.Flow {
        val params = buildMap {
            put("command", fixed(command))
            directory?.let { put("directory", fixed(it)) }
        }
        val b: Block = block(
            2, type, Port.OK to 3, params = params,
            outputs = mapOf("output" to "out", "error" to "err", "exitCode" to "code"),
        )
        return testFlow(begin(1, 2), b, log(3, "{code}|{out}|{err}"))
    }

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    @Test
    fun `shell blocks are in the Apps category with Automate names`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        val apps = registry.byCategory()[BlockCategory.APPS]!!.map { it.displayName }
        assertTrue("Shell command" in apps)
        assertTrue("Shell command privileged" in apps)
        val privileged = registry.get("apps.shell_command_privileged")!!
        assertEquals(listOf(PrivilegedPermissions.SHIZUKU), privileged.permissions.map { it.permission })
        assertTrue(privileged.notice!!.contains("privileged service"))
    }

    @Test
    fun `Shell command splits the line and defaults to the storage root`() = runTest {
        fakes.shell.result = ShellResult(0, "hello", "")
        val engine = run(shellFlow("apps.shell_command", "echo 'a b' \"c\\\"d\" e\\ f"))
        assertEquals(listOf(listOf("echo", "a b", "c\"d", "e f") to fakes.root.path), fakes.shell.commands)
        assertEquals(listOf("0|hello|"), engine.appended())
    }

    @Test
    fun `Shell command privileged runs through the service in the given directory`() = runTest {
        fakes.privileged.result = ShellResult(2, "", "denied")
        val engine = run(shellFlow("apps.shell_command_privileged", "settings get global adb_enabled", "/data/local/tmp"))
        assertEquals(listOf(listOf("settings", "get", "global", "adb_enabled") to "/data/local/tmp"), fakes.privileged.commands)
        assertEquals(listOf("2||denied"), engine.appended())
        assertTrue(fakes.shell.commands.isEmpty())
    }

    @Test
    fun `Shell command privileged fails with the next step when the service isn't ready`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val engine = run(shellFlow("apps.shell_command_privileged", "id"))
        assertTrue(failures(engine).single().contains("Privileged service not running: start it"))
        assertTrue(fakes.privileged.commands.isEmpty())
    }

    @Test
    fun `an empty command is an invalid argument`() = runTest {
        val engine = run(shellFlow("apps.shell_command", "   "))
        assertEquals(1, failures(engine).size)
        assertTrue(fakes.shell.commands.isEmpty())
    }

    @Test
    fun `command line splitting`() {
        assertEquals(listOf("ls", "-l", "/sdcard"), CommandLine.split("  ls   -l\t/sdcard "))
        assertEquals(listOf("sh", "-c", "echo \$HOME | wc -c"), CommandLine.split("sh -c 'echo \$HOME | wc -c'"))
        assertEquals(listOf("a\"b", "\\x"), CommandLine.split("\"a\\\"b\" \\\\x"))
        assertEquals(listOf("", "x"), CommandLine.split("'' x"))
        assertEquals(emptyList<String>(), CommandLine.split(""))
        assertThrows<BlockFailure> { CommandLine.split("echo 'open") }
        assertThrows<BlockFailure> { CommandLine.split("echo \"open") }
    }

    @Test
    fun `scan throttle allows five starts in thirty seconds`() {
        val throttle = ScanThrottle()
        repeat(5) { i ->
            assertEquals(0, throttle.waitMillis(i * 1_000L))
            throttle.record(i * 1_000L)
        }
        // the 6th start waits until the first leaves the window
        assertEquals(25_000, throttle.waitMillis(5_000))
        assertEquals(0, throttle.waitMillis(31_000))
    }

    @Test
    fun `retrying repeats only transient failures`() = runTest {
        var calls = 0
        val value = retrying(3, 400, { it is GattTransientFailure }) { attempt ->
            calls++
            if (attempt < 3) throw GattTransientFailure(133)
            "ok"
        }
        assertEquals("ok", value)
        assertEquals(3, calls)
        assertEquals(800, currentTime)

        calls = 0
        assertThrows<GattTransientFailure> {
            retrying(3, 400, { it is GattTransientFailure }) { calls++; throw GattTransientFailure(133) }
        }
        assertEquals(3, calls)

        calls = 0
        assertThrows<BlockFailure> {
            retrying(3, 400, { it is GattTransientFailure }) { calls++; throw BlockFailure("GATT read refused") }
        }
        assertEquals(1, calls)
    }

    @Test
    fun `connected devices merge profiles, hidden state and ACL links`() {
        val merged = BtConnectedDevices.merge(
            profiles = listOf("aa:aa:aa:aa:aa:01"),
            hidden = mapOf("AA:AA:AA:AA:AA:02" to true, "AA:AA:AA:AA:AA:03" to false, "AA:AA:AA:AA:AA:04" to null),
            // 03: a stale ACL entry the paired device itself denies; 04: unknown, so the ACL counts; 05: an unpaired watch
            acl = listOf("AA:AA:AA:AA:AA:03", "AA:AA:AA:AA:AA:04", "aa:aa:aa:aa:aa:05"),
        )
        assertEquals(
            listOf("AA:AA:AA:AA:AA:01", "AA:AA:AA:AA:AA:02", "AA:AA:AA:AA:AA:04", "AA:AA:AA:AA:AA:05"),
            merged.toList(),
        )
    }

    @Test
    fun `privileged Bluetooth operations keep their wire codes`() {
        assertEquals((1..8).toList(), PrivilegedBtOp.entries.map { it.code })
        PrivilegedBtOp.entries.forEach { assertEquals(it, PrivilegedBtOp.of(it.code)) }
        assertEquals(null, PrivilegedBtOp.of(99))
    }

    @Test
    fun `the start command needs no quotes and refuses unsafe paths`() {
        val command = ServiceLauncher.command("/data/app/~~aB-1_x==/app.flowpilot-Zz9==/base.apk", "a.b.Main", "app.flowpilot", 10234)
        assertEquals(
            "CLASSPATH=/data/app/~~aB-1_x==/app.flowpilot-Zz9==/base.apk setsid app_process /system/bin --nice-name=flowpilot_service " +
                "a.b.Main app.flowpilot 10234 /data/app/~~aB-1_x==/app.flowpilot-Zz9==/base.apk </dev/null >/data/local/tmp/flowpilot_service.log 2>&1 &",
            command,
        )
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            ServiceLauncher.command("/data/app/x;reboot/base.apk", "a.b.Main", "app.flowpilot", 10234)
        }
    }

    @Test
    fun `unavailable names the next step for every state`() {
        for (state in listOf(PrivilegedState.NOT_INSTALLED, PrivilegedState.NOT_RUNNING)) {
            assertTrue(PrivilegedPermissions.unavailable(state).message!!.startsWith("Privileged service not running: start it in Settings"))
        }
        assertTrue(PrivilegedPermissions.unavailable(PrivilegedState.NO_PERMISSION).message!!.contains("allow FlowPilot in Shizuku, or start"))
        assertEquals("SecurityException", PrivilegedPermissions.unavailable(PrivilegedState.NOT_RUNNING).type)
    }
}

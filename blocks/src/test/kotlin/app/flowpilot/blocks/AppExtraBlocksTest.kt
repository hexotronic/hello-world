package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** App notifications, Profile quiet mode, Log await, Alternative launch (RESEARCH §49). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppExtraBlocksTest {
    private val fakes = Fakes()

    @Test
    fun `app notification blocks call the privileged service`() = runTest {
        fakes.privileged.systemResults[PrivilegedSysOp.APP_NOTIFICATIONS_GET] = "0"
        fakes.privileged.systemResults[PrivilegedSysOp.NOTIFICATION_PRIORITY_GET] = "2"
        fakes.privileged.systemResults[PrivilegedSysOp.NOTIFICATION_VISIBILITY_GET] = "-1000"
        val pkg = "package" to fixed("com.example")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.app_notifications_enabled", Port.YES to 3, Port.NO to 4, params = mapOf(pkg)),
            log(3, "on"),
            log(4, "off", next = 5),
            block(5, "apps.app_notifications_set_state", Port.OK to 6, params = mapOf(pkg, "enabled" to fixed(false))),
            block(6, "apps.app_notifications_priority_get", Port.OK to 7, params = mapOf(pkg), outputs = mapOf("priority" to "p")),
            block(7, "apps.app_notifications_priority_set", Port.OK to 8, params = mapOf(pkg, "priority" to fixed("low"))),
            block(8, "apps.app_notifications_visibility_get", Port.OK to 9, params = mapOf(pkg), outputs = mapOf("visibility" to "v")),
            block(9, "apps.app_notifications_visibility_set", Port.OK to 10, params = mapOf(pkg, "visibility" to fixed("secret"))),
            log(10, "{p} {v}"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("off", "2 -1000"), engine.appended())
        assertEquals(
            listOf(
                "APP_NOTIFICATIONS_GET com.example 0", "APP_NOTIFICATIONS_SET com.example 0", "NOTIFICATION_PRIORITY_GET com.example 0",
                "NOTIFICATION_PRIORITY_SET com.example -1", "NOTIFICATION_VISIBILITY_GET com.example 0", "NOTIFICATION_VISIBILITY_SET com.example -1",
            ),
            fakes.privileged.systemCalls,
        )
    }

    @Test
    fun `app notifications fail without the privileged service`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.app_notifications_enabled", params = mapOf("package" to fixed("a.b")))))
        advanceUntilIdle()
        assertEquals(listOf(PrivilegedPermissions.unavailable(PrivilegedState.NOT_RUNNING).message), engine.appended())
    }

    @Test
    fun `profile quiet mode check, change and request`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.profile_quiet_mode_enabled", Port.YES to 3, Port.NO to 3),
            log(3, "checked", next = 4),
            block(4, "apps.profile_quiet_mode_enabled", Port.YES to 5, Port.NO to 6, proceed = "when_changed"),
            log(5, "paused", next = 7),
            log(6, "resumed"),
            block(7, "apps.profile_quiet_mode_request", Port.YES to 8, Port.NO to 9, params = mapOf("quiet" to fixed(false), "noCredentials" to fixed(true))),
            log(8, "yes"),
            log(9, "needs credentials"),
        ))
        fakes.profiles.requestResult = false
        advanceUntilIdle()
        assertEquals(listOf("checked"), engine.appended())
        fakes.profiles.profile = WorkProfile(10, quietMode = true)
        fakes.profiles.changes.emit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("checked", "paused", "needs credentials"), engine.appended())
        assertEquals(listOf(false to true), fakes.profiles.requests)
    }

    @Test
    fun `profile blocks fail without a work profile or inside it`() = runTest {
        fakes.profiles.profile = null
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.profile_quiet_mode_enabled")))
        advanceUntilIdle()
        fakes.profiles.inWorkProfile = true
        engine.start(testFlow(begin(1, 2), block(2, "apps.profile_quiet_mode_request")).copy(id = "flow-2"))
        advanceUntilIdle()
        assertEquals(listOf("No work profile"), engine.appended())
        assertEquals(listOf("FlowPilot runs in the work profile and can't pause it"), engine.appended("flow-2"))
    }

    @Test
    fun `log await runs logcat and matches the whole message with groups`() = runTest {
        fakes.profiles.uids["com.example"] = 10123
        val outputs = ArrayDeque(listOf(
            ShellResult(0, "--------- beginning of main\n 1700000000.123  u0_a123  4321  4321 I Sync: started 7 jobs\n", ""),
            ShellResult(0, " 1700000005.500  u0_a123  4321  4321 W Sync: finished 7 jobs in 12 ms\n", ""),
        ))
        fakes.privileged.onExec = { fakes.privileged.result = outputs.removeFirst() }
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.log_await", Port.OK to 3, params = mapOf(
                "tag" to fixed("Sync"), "priority" to fixed("I"), "message" to fixed("finished (\\d+) jobs.*"), "package" to fixed("com.example"),
            ), outputs = mapOf("message" to "m", "time" to "t", "uidName" to "u")),
            log(3, "{m} {t - 1700000000} {u}"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("[\"finished 7 jobs in 12 ms\",\"7\"] 5.5 u0_a123"), engine.appended())
        val (first, second) = fakes.privileged.commands.map { it.first }
        assertEquals(listOf("timeout", "600", "logcat", "-b", "main", "-v", "epoch", "-v", "uid"), first.take(9))
        assertTrue(first.containsAll(listOf("--uid=10123", "Sync:I", "*:S", "-m", "1", "-e", "finished (\\d+) jobs.*")), first.toString())
        // a line that didn't match starts another run, from the same time on
        assertEquals(first[first.indexOf("-T") + 1], second[second.indexOf("-T") + 1])
    }

    @Test
    fun `logcat lines are parsed`() {
        assertEquals(
            LogLine(1700000000123, "system", 'E', "Activity Manager", "ANR in com.x: reason"),
            Logcat.parse("1700000000.123456  system   100   200 E Activity Manager: ANR in com.x: reason"),
        )
        assertEquals("", Logcat.parse(" 1700000000.000  1000  1  2 D Tag:")!!.message)
        assertEquals(null, Logcat.parse("--------- beginning of crash"))
    }

    @Test
    fun `alternative launch continues the waiting fiber`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.alternative_launch", Port.OK to 3, params = mapOf("title" to fixed("Bixby"))), log(3, "launched")))
        advanceUntilIdle()
        assertEquals(1, fakes.launch.waiting.value)
        val target = fakes.launch.targets().single()
        assertEquals("Bixby", target.title)
        assertTrue(fakes.launch.launch(target.id))
        advanceUntilIdle()
        assertEquals(listOf("launched"), engine.appended())
        assertEquals(0, fakes.launch.waiting.value)
    }
}

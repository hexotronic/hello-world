package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Device state, display, Color pick? and notification blocks of the Interface category (RESEARCH §31). */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceUiBlocksTest {
    private val fakes = Fakes()

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap(), message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, yes: String = "yes", no: String = "no") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, yes), log(4, no),
    )

    private fun notification(key: String, pkg: String = "org.example.chat", title: String = "Anna", flags: Int = 0,
        picture: Boolean = false) = PostedNotification(
        key = key, packageName = pkg, channelId = "messages", title = title, message = "Hello", ticker = null,
        persons = listOf("tel:123"), category = "msg", whenMillis = 1_796_846_000_000, extras = Value.Dict(),
        actions = listOf("Reply", "Mark read"), flags = flags, visibility = 0, hasPicture = picture,
    )

    @Test
    fun `registry has the 17 blocks with Automate names`() {
        val blocks = AndroidBlocks.deviceUi(fakes.hosts, fakes.deviceUi, fakes.contentHosts)
        assertEquals(
            listOf(
                "Car mode enabled?", "Car mode set state", "Color pick?", "Device docked?", "Device secure?",
                "Device unlocked?", "Display metrics get?", "Display on?", "Display query", "Hardware keyboard visible?",
                "Notification action", "Notification interact", "Notification posted?", "Notification snooze",
                "Screen orientation?", "Screen orientation set", "Wired headset plugged?",
            ),
            blocks.map { it.displayName },
        )
        assertTrue(blocks.all { it.category == BlockCategory.INTERFACE })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
    }

    @Test
    fun `state decisions answer immediately`() = runTest {
        fakes.device.car = true
        fakes.device.dock = DockKind.CAR.value
        fakes.device.unlockedState = false
        fakes.device.keyboard = true
        fakes.device.portraitState = false
        assertEquals(listOf("yes"), run(decision("interface.car_mode_enabled")).appended())
        assertEquals(listOf("yes"), run(decision("interface.device_docked")).appended())
        assertEquals(listOf("yes"), run(decision("interface.device_docked", mapOf("dockedTo" to fixed("car")))).appended())
        assertEquals(listOf("no"), run(decision("interface.device_docked", mapOf("dockedTo" to fixed("desk")))).appended())
        assertEquals(listOf("no"), run(decision("interface.device_unlocked")).appended())
        assertEquals(listOf("yes"), run(decision("interface.hardware_keyboard_visible")).appended())
        assertEquals(listOf("no"), run(decision("interface.screen_orientation")).appended())
        assertEquals(
            listOf("yes"),
            run(decision("interface.screen_orientation", mapOf("orientation" to fixed("landscape")))).appended(),
        )
        assertEquals(listOf("yes"), run(decision("interface.display_on")).appended())
        assertEquals(listOf("no"), run(decision("interface.display_on", mapOf("displayId" to fixed(3)))).appended())
    }

    @Test
    fun `device secure counts a locked SIM unless ignored`() = runTest {
        fakes.device.simLocked = true
        assertEquals(listOf("yes"), run(decision("interface.device_secure")).appended())
        assertEquals(listOf("no"), run(decision("interface.device_secure", mapOf("ignoreSim" to fixed(true)))).appended())
    }

    @Test
    fun `when changed waits for a different state`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("interface.device_unlocked", proceed = "when_changed"))
        runCurrent()
        fakes.device.change(UiStateKind.LOCK) // no change of the state yet
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.device.unlockedState = false
        fakes.device.change(UiStateKind.LOCK)
        runCurrent()
        assertEquals(listOf("no"), engine.appended())
    }

    @Test
    fun `car mode set state hands over both flags`() = runTest {
        run(action("interface.car_mode_set_state", mapOf("enabled" to fixed(true), "goHome" to fixed(true))))
        assertEquals(listOf(true to true), fakes.device.carCalls)
    }

    @Test
    fun `wired headset honours the microphone option`() = runTest {
        fakes.device.headsetList = listOf(HeadsetInfo("Buds", microphone = false))
        assertEquals(
            listOf("yes Buds"),
            run(decision("interface.wired_headset_plugged", outputs = mapOf("name" to "n"), yes = "yes {n}")).appended(),
        )
        assertEquals(
            listOf("no"),
            run(decision("interface.wired_headset_plugged", mapOf("microphone" to fixed(true)))).appended(),
        )
    }

    @Test
    fun `display metrics and display query`() = runTest {
        fakes.device.displayList = fakes.device.displayList + DisplayInfo(2, "HDMI screen", 8, true, listOf(0, 0, 1920, 1080), 1.0, 0, 50.0)
        val engine = run(
            decision(
                "interface.display_metrics_get",
                mapOf("displayId" to fixed(2)),
                outputs = mapOf("bounds" to "b", "density" to "d", "rotation" to "r", "refreshRate" to "f"),
                yes = "{b[2] - b[0]}x{b[3] - b[1]} {d} {r} {f}",
            ),
        )
        assertEquals(listOf("1920x1080 1 0 50"), engine.appended())
        assertEquals(listOf("no"), run(decision("interface.display_metrics_get", mapOf("displayId" to fixed(5)))).appended())

        val query = run(
            decision(
                "interface.display_query",
                mapOf("flags" to fixed("presentation")),
                outputs = mapOf("ids" to "i", "names" to "n"),
                yes = "{#i} {i[0]} {n[0]}",
            ),
        )
        assertEquals(listOf("1 2 HDMI screen"), query.appended())
        assertEquals(listOf("no"), run(decision("interface.display_query", mapOf("name" to fixed("TV*")))).appended())
    }

    @Test
    fun `display metrics when changed watches only assigned outputs`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            decision("interface.display_metrics_get", outputs = mapOf("rotation" to "r"), proceed = "when_changed", yes = "{r}"),
        )
        runCurrent()
        fakes.device.displayList = listOf(fakes.device.displayList[0].copy(refreshRate = 120.0))
        fakes.device.change(UiStateKind.DISPLAY)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.device.displayList = listOf(fakes.device.displayList[0].copy(rotation = 90))
        fakes.device.change(UiStateKind.DISPLAY)
        runCurrent()
        assertEquals(listOf("90"), engine.appended())
    }

    @Test
    fun `screen orientation set forces until the fiber stops`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "interface.screen_orientation_set", Port.OK to 3, params = mapOf("orientation" to fixed("landscape"))),
                block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(10))),
                log(4, "done"),
            ),
        )
        runCurrent()
        assertEquals(listOf(ScreenOrientation.LANDSCAPE.value), fakes.device.forced.values.toList())
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
        assertTrue(fakes.device.forced.isEmpty())
        val failed = run(action("interface.screen_orientation_set", mapOf("orientation" to fixed("diagonal"))))
        assertTrue(failures(failed).single().contains("Orientation"))
    }

    @Test
    fun `color pick returns the picked color, opaque without opacity`() = runTest {
        fakes.dialogs.answers += DialogResult.Number(0x80FF0000L.toDouble())
        val engine = run(
            decision("interface.color_pick", mapOf("hideOpacity" to fixed(true)), outputs = mapOf("color" to "c"), yes = "{c}"),
        )
        assertEquals(listOf("${0xFFFF0000L}"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.ColorPick
        assertEquals(-1, request.initial)
        assertEquals(false, request.opacity)

        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no"), run(decision("interface.color_pick")).appended())
    }

    @Test
    fun `notification posted filters and indexes the active notifications`() = runTest {
        fakes.listener.activeList += notification("k1", title = "Group", flags = 0x200)
        fakes.listener.activeList += notification("k2", title = "Anna")
        fakes.listener.activeList += notification("k3", pkg = "org.example.mail", title = "Ben")
        val outputs = mapOf("key" to "k", "title" to "t", "actions" to "a", "when" to "w", "persons" to "p")
        val engine = run(
            decision(
                "interface.notification_posted",
                mapOf("package" to fixed("org.example.chat"), "excludeFlags" to fixed("group_summary")),
                outputs = outputs,
                yes = "{k} {t} {a[0]} {w} {p[0]}",
            ),
        )
        assertEquals(listOf("k2 Anna Reply 1796846000 tel:123"), engine.appended())
        assertEquals(
            listOf("k3"),
            run(decision("interface.notification_posted", mapOf("index" to fixed(2)), outputs = outputs, yes = "{k}")).appended(),
        )
        assertEquals(listOf("no"), run(decision("interface.notification_posted", mapOf("title" to fixed("C*")))).appended())
    }

    @Test
    fun `notification posted awaits a transition and saves the picture`() = runTest {
        val dir = Files.createTempDirectory("notif").toFile()
        val engine = engineWith(fakes)
        engine.start(
            decision(
                "interface.notification_posted",
                mapOf("title" to fixed("A*"), "picture" to fixed(dir.resolve("p/pic.jpg").path)),
                outputs = mapOf("reason" to "r", "key" to "k"),
                proceed = "when_transition",
                yes = "posted {k}",
                no = "removed {k} {r}",
            ),
        )
        runCurrent()
        fakes.listener.emit(NotificationEvent(notification("k9", title = "Ben"), true, null))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.listener.emit(NotificationEvent(notification("k8", title = "Anna", picture = true), false, 2))
        runCurrent()
        assertEquals(listOf("removed k8 2"), engine.appended())
        assertTrue(dir.resolve("p/pic.jpg").isFile)
    }

    @Test
    fun `notification blocks need notification access`() = runTest {
        fakes.listener.access = false
        assertTrue(failures(run(decision("interface.notification_posted"))).single().contains("Notification access"))
    }

    @Test
    fun `notification interact and snooze`() = runTest {
        run(
            action(
                "interface.notification_interact",
                mapOf("action" to fixed("action_1"), "key" to fixed("k2"), "arg" to fixed("On my way")),
            ),
        )
        assertEquals(Triple("k2", NotificationInteraction.ACTION_1, "On my way"), fakes.listener.interactions.single())
        assertTrue(failures(run(action("interface.notification_interact"))).single().contains("Notification id"))

        run(action("interface.notification_snooze", mapOf("key" to fixed("k2"), "duration" to fixed(60))))
        assertEquals("k2" to 60_000L, fakes.listener.snoozed.single())
        assertTrue(failures(run(action("interface.notification_snooze"))).single().contains("no notification"))
        fakes.listener.own[fakes.notifications.idFor("flow-1/1")] = "own"
        run(action("interface.notification_snooze"))
        assertEquals("own" to 3_600_000L, fakes.listener.snoozed.last())
    }

    @Test
    fun `notification action waits for a button`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            decision(
                "interface.notification_action",
                mapOf("primary" to fixed("Yes"), "tertiary" to fixed("Later")),
                outputs = mapOf("index" to "i"),
                yes = "clicked {i}",
            ),
        )
        runCurrent()
        val id = fakes.notifications.actionLabels.keys.single()
        assertEquals(listOf("Yes", "Later"), fakes.notifications.actionLabels[id])
        fakes.notifications.clickAction(id, 1)
        runCurrent()
        assertEquals(listOf("clicked 2"), engine.appended())
        assertTrue(failures(run(decision("interface.notification_action"))).single().contains("label"))
    }
}

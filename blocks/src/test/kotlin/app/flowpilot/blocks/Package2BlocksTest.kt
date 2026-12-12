package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** Package 2 "Time & Interface", the blocks with Android hosts (RESEARCH §14). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package2BlocksTest {
    private val fakes = Fakes()

    @Test
    fun `registry holds all blocks with Automate names`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        assertEquals(334, registry.all.size)
        assertEquals(
            listOf("Date pick?", "Delay", "Duration pick?", "Time await", "Time pick?", "Time window?", "Time zone get"),
            registry.byCategory()[BlockCategory.DATE_TIME]!!.map { it.displayName },
        )
        assertEquals(
            listOf(
                "Accessibility button", "Assist request", "Attention light", "Car mode enabled?", "Car mode set state", "Clipboard get",
                "Clipboard set", "Color pick?", "Device docked?", "Device lock", "Device secure?", "Device unlocked?",
                "Dialog choice?", "Dialog confirm?", "Dialog input?", "Dialog message", "Dialog number?", "Dialog web?",
                "Display metrics get?", "Display on?", "Display query", "Feature usage", "Fingerprint gesture",
                "Floating button show", "Fullscreen", "Hardware keyboard visible?", "Icon pick?", "Inspect layout",
                "Inspect text edit", "Interact", "Interact touch", "Interface adapter update?", "Interface clicked?",
                "Interface item request?", "Interface layout update?", "Interface request?", "Key pressed", "Key send", "Key send characters",
                "Login failed?", "Media button", "Night mode enabled?", "Night mode set state", "Notification action",
                "Notification cancel", "Notification channel pick?", "Notification interact", "Notification posted?",
                "Notification show", "Notification snooze", "Process text selection", "Process text set",
                "Quick Settings tile show?", "Screen lock set state",
                "Screen orientation set", "Screen orientation?", "Screensaver created?", "Screensaver setup", "Software keyboard visible?",
                "Split-screen mode enabled?", "Toast posted", "Toast show", "Wallpaper created?", "Wallpaper setup", "Widget configure", "Wired headset plugged?",
            ),
            registry.byCategory()[BlockCategory.INTERFACE]!!.map { it.displayName },
        )
        assertEquals(
            listOf(
                "CyanogenMod profile set", "CyanogenMod profile?", "Input method pick?", "Input method set",
                "Interruptions set", "Interruptions?", "Notification policy get", "Notification policy set",
                "Ringer mode set", "Ringer mode?", "Ringtone get", "Ringtone set", "Screen brightness set",
                "Screen brightness?", "Screen off timeout set", "Screen off timeout?", "System language get",
                "System language set", "System property get", "System setting get", "System setting set",
                "Wallpaper colors get", "Wallpaper image set", "Wallpaper live set",
            ),
            registry.byCategory()[BlockCategory.SETTINGS]!!.map { it.displayName },
        )
        assertTrue(registry.byCategory()[BlockCategory.FLOW]!!.map { it.displayName }.containsAll(listOf("Flow pick?", "Flow beginning pick?")))
    }

    private fun confirmFlow(vararg params: Pair<String, app.flowpilot.model.ParamValue>) = testFlow(
        begin(1, 2),
        block(2, "interface.dialog_confirm", Port.YES to 3, Port.NO to 4, params = mapOf("message" to fixed("Go?")) + params),
        log(3, "yes"),
        log(4, "no"),
    )

    @Test
    fun `dialog confirm proceeds yes when confirmed and no when cancelled`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Confirmed
        fakes.dialogs.answers += DialogResult.Cancelled
        engine.start(confirmFlow("showWindow" to fixed(true)))
        advanceUntilIdle()
        engine.start(confirmFlow())
        advanceUntilIdle()
        assertEquals(listOf("yes", "no"), engine.appended())
        assertEquals(DialogRequest.Confirm(null, "Go?", emptySet(), "OK", "Cancel"), fakes.dialogs.requests[0])
        assertEquals(listOf(true, false), fakes.dialogs.windows)
    }

    @Test
    fun `dialog timeout cancels the dialog and proceeds no`() = runTest {
        val engine = engineWith(fakes)
        engine.start(confirmFlow("timeout" to fixed(10)))
        advanceTimeBy(9_000)
        runCurrent()
        assertEquals(1, fakes.dialogs.open)
        assertTrue(engine.fibers("flow-1").single().waiting)
        advanceUntilIdle()
        assertEquals(0, fakes.dialogs.open)
        assertEquals(listOf("no"), engine.appended())
    }

    @Test
    fun `stopping the fiber closes its dialog`() = runTest {
        val engine = engineWith(fakes)
        engine.start(confirmFlow())
        runCurrent()
        assertEquals(1, fakes.dialogs.open)
        engine.stop("flow-1")
        advanceUntilIdle()
        assertEquals(0, fakes.dialogs.open)
        assertTrue(engine.appended().isEmpty())
    }

    @Test
    fun `dialog message proceeds ok also when cancelled`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Cancelled
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.dialog_message", Port.OK to 3,
                params = mapOf("title" to fixed("Info"), "message" to fixed("See https://example.org"), "linkify" to expr("[\"web\"]"))),
            log(3, "done"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
        assertEquals(DialogRequest.Message("Info", "See https://example.org", setOf("web"), "Close"), fakes.dialogs.requests.single())
    }

    @Test
    fun `dialog input assigns the text and checks the regular expression`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Text("42")
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.dialog_input", Port.YES to 3,
                params = mapOf("inputType" to fixed("number"), "regex" to fixed("\\d+"), "suggestions" to expr("[1, 2]")),
                outputs = mapOf("text" to "t")),
            log(3, "{t} {t + 1}", 4),
            block(4, "interface.dialog_input", params = mapOf("regex" to fixed("(unclosed"))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(DialogRequest.Input(null, "number", "\\d+", null, null, listOf("1", "2")), fakes.dialogs.requests[0])
        // the result is text: "42" + 1 is 43 only because + converts (Automate: always text)
        assertEquals("42 43", engine.appended().first())
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.startsWith("Regular expression") })
    }

    @Test
    fun `dialog choice offers array or dictionary entries and returns keys`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.of(1)))
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("b"), Value.Text("a")))
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.dialog_choice", Port.YES to 3,
                params = mapOf("titles" to expr("[\"Red\", \"Green\"]"), "descriptions" to expr("[\"warm\"]"), "preselect" to expr("[1]")),
                outputs = mapOf("selected" to "s")),
            log(3, "{s} {s[0]}", 4),
            block(4, "interface.dialog_choice", Port.YES to 5,
                params = mapOf("titles" to expr("{\"a\": \"Apple\", \"b\": \"Banana\"}"), "multiSelect" to fixed(true),
                    "preselect" to expr("[\"b\", \"x\"]")),
                outputs = mapOf("selected" to "s")),
            log(5, "{s}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        val first = fakes.dialogs.requests[0] as DialogRequest.Choice
        assertEquals(listOf(ChoiceItem(Value.of(0), "Red", "warm"), ChoiceItem(Value.of(1), "Green", null)), first.items)
        assertEquals(listOf(Value.of(1)), first.preselected)
        assertTrue(first.sort)
        val second = fakes.dialogs.requests[1] as DialogRequest.Choice
        assertEquals(listOf(Value.Text("b")), second.preselected)
        assertTrue(second.multiSelect)
        assertEquals(listOf("[1] 1", "[\"b\",\"a\"]"), engine.appended())
    }

    @Test
    fun `number time date and duration pickers assign numbers`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Number(7.0)
        fakes.dialogs.answers += DialogResult.Number(30600.0)
        fakes.dialogs.answers += DialogResult.Number(1_796_860_800.0)
        fakes.dialogs.answers += DialogResult.Number(-90.0)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.dialog_number", Port.YES to 3, params = mapOf("min" to fixed(5), "max" to fixed(10)),
                outputs = mapOf("value" to "n")),
            block(3, "date_time.time_pick", Port.YES to 4, params = mapOf("style" to fixed("radial"), "initial" to fixed(3600)),
                outputs = mapOf("time" to "t")),
            block(4, "date_time.date_pick", Port.YES to 5, outputs = mapOf("date" to "d")),
            block(5, "date_time.duration_pick", Port.YES to 6, params = mapOf("signed" to fixed(true)), outputs = mapOf("duration" to "u")),
            log(6, "{n} {t} {d} {u}", 7),
            block(7, "interface.dialog_number", params = mapOf("min" to fixed(5), "max" to fixed(1))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(DialogRequest.Number(null, "wheel", 5.0, 10.0, 5.0), fakes.dialogs.requests[0])
        assertEquals(DialogRequest.TimePick(null, "radial", 3600.0), fakes.dialogs.requests[1])
        assertEquals(DialogRequest.DatePick(null, "keypad", null, ZoneId.of("UTC")), fakes.dialogs.requests[2])
        assertEquals(DialogRequest.DurationPick(null, secondsPrecision = false, signed = true, initial = null), fakes.dialogs.requests[3])
        assertEquals("7 30600 1796860800 -90", engine.appended().first())
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.startsWith("Maximum value") })
    }

    @Test
    fun `flow pickers assign flow uris`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Flow("f2", "Other", "Desc", null, null)
        fakes.dialogs.answers += DialogResult.Flow("f2", "Other", "Desc", 4, "Morning")
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.flow_pick", Port.YES to 3, outputs = mapOf("flowUri" to "u", "flowTitle" to "t")),
            block(3, "flow.flow_beginning_pick", Port.YES to 4, outputs = mapOf("flowUri" to "b", "beginningTitle" to "bt")),
            log(4, "{u} {t} {b} {bt}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf(DialogRequest.FlowPick(null, false), DialogRequest.FlowPick(null, true)), fakes.dialogs.requests)
        assertEquals(listOf("flowpilot://flow/f2 Other flowpilot://flow/f2/beginning/4 Morning"), engine.appended())
    }

    @Test
    fun `notification show proceeds at once and is removed when the fiber stops`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.notification_show", Port.YES to 3,
                params = mapOf("title" to fixed("Hello"), "progress" to fixed(-1), "color" to expr("0xFF00E5FF")),
                outputs = mapOf("notificationId" to "id")),
            block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(5))),
            log(4, "{id}"),
        )
        engine.start(flow)
        runCurrent()
        val spec = fakes.notifications.shown.values.single()
        assertEquals("Hello", spec.title)
        assertEquals(-1, spec.progress)
        assertEquals(0xFF00E5FF.toInt(), spec.color)
        assertEquals("private", spec.visibility)
        assertTrue(spec.cancellable)
        assertFalse(spec.keepOnClick)
        advanceUntilIdle()
        assertEquals(listOf("${fakes.notifications.shown.keys.firstOrNull() ?: 1001}"), engine.appended())
        assertTrue(fakes.notifications.shown.isEmpty())
    }

    @Test
    fun `notification show waits for a click or a dismissal`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.notification_show", Port.YES to 3, Port.NO to 4, params = mapOf("title" to fixed("A")),
                proceed = "when_clicked"),
            log(3, "clicked", 5),
            log(4, "dismissed"),
            block(5, "interface.notification_show", Port.YES to 3, Port.NO to 4, params = mapOf("title" to fixed("B")),
                proceed = "when_dismissed"),
        )
        engine.start(flow)
        runCurrent()
        val id = fakes.notifications.shown.keys.single()
        assertTrue(fakes.notifications.shown[id]!!.keepOnClick)
        fakes.notifications.respond(id, clicked = true)
        runCurrent()
        // the same fiber updates its notification
        assertEquals("B", fakes.notifications.shown[id]!!.title)
        fakes.notifications.respond(id, clicked = false)
        advanceUntilIdle()
        assertEquals(listOf("clicked", "dismissed"), engine.appended())
    }

    @Test
    fun `notification cancel removes the fiber's notification`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.notification_show", Port.YES to 3, params = mapOf("title" to fixed("A"))),
            block(3, "interface.notification_cancel", Port.OK to 4),
            block(4, "date_time.delay", params = mapOf("duration" to fixed(5))),
        )
        engine.start(flow)
        runCurrent()
        assertTrue(fakes.notifications.shown.isEmpty())
        advanceUntilIdle()
    }

    @Test
    fun `toast picks short or long by length`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.toast_show", Port.OK to 3, params = mapOf("message" to fixed("Short"))),
            block(3, "interface.toast_show", Port.OK to 4, params = mapOf("message" to fixed("This message has more than thirty characters"))),
            block(4, "interface.toast_show", params = mapOf("message" to fixed("x"), "duration" to fixed("long")), proceed = "when_hidden"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(
            listOf("Short" to false, "This message has more than thirty characters" to true, "x" to true),
            fakes.toasts.shown,
        )
    }

    @Test
    fun `clipboard set and get`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.clipboard_set", Port.OK to 3, params = mapOf("text" to fixed("copied"))),
            block(3, "interface.clipboard_get", Port.OK to 4, outputs = mapOf("text" to "c")),
            log(4, "{c}", 5),
            block(5, "interface.clipboard_get", Port.OK to 6, outputs = mapOf("text" to "c"), proceed = "when_changed"),
            log(6, "changed {c}", 7),
            block(7, "interface.clipboard_set", params = mapOf("html" to fixed("<b>x</b>"))),
        )
        engine.start(flow)
        runCurrent()
        assertEquals(listOf("copied"), engine.appended())
        fakes.clipboard.text = "new"
        fakes.clipboard.changed.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("copied", "changed new"), engine.appended().take(2))
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.startsWith("Content text") })
    }

    @Test
    fun `time zone get assigns id and offset now or when changed`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            block(2, "date_time.time_zone_get", Port.OK to 3, outputs = mapOf("zoneId" to "z", "zoneOffset" to "o")),
            log(3, "{z} {o}", 4),
            block(4, "date_time.time_zone_get", Port.OK to 5, outputs = mapOf("zoneId" to "z", "zoneOffset" to "o"), proceed = "when_changed"),
            log(5, "{z} {o}"),
        )
        engine.start(flow)
        runCurrent()
        assertEquals(listOf("Europe/Berlin 3600"), engine.appended())
        fakes.system.change.complete(ZoneId.of("America/New_York"))
        advanceUntilIdle()
        assertEquals(listOf("Europe/Berlin 3600", "America/New_York -18000"), engine.appended())
    }
}

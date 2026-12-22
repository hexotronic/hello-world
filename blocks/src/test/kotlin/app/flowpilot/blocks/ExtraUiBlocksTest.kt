package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockKind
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Interface blocks of 0.26.0 (RESEARCH §34). */
@OptIn(ExperimentalCoroutinesApi::class)
class ExtraUiBlocksTest {
    private val fakes = Fakes()
    private val extra get() = fakes.extraUi

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        yes: String = "yes", no: String = "no") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs),
        log(3, yes), log(4, no),
    )

    @Test
    fun `registry has the 9 blocks with Automate names`() {
        val blocks = AndroidBlocks.extraUi(fakes.hosts, fakes.extras)
        assertEquals(
            listOf(
                "Attention light", "Dialog web?", "Feature usage", "Floating button show", "Icon pick?", "Login failed?",
                "Media button", "Notification channel pick?", "Quick Settings tile show?",
            ),
            blocks.map { it.displayName },
        )
        assertTrue(blocks.all { it.category == BlockCategory.INTERFACE })
        assertEquals(
            setOf("Dialog web?", "Icon pick?", "Login failed?", "Notification channel pick?", "Quick Settings tile show?"),
            blocks.filter { it.kind == BlockKind.DECISION }.map { it.displayName }.toSet(),
        )
    }

    @Test
    fun `feature usage sums the periods and converts times to seconds`() = runTest {
        val engine = run(
            action(
                "interface.feature_usage",
                mapOf("minTimestamp" to fixed(1_796_000_000), "statistic" to fixed("keyguard_hidden"), "interval" to fixed("daily")),
                mapOf("count" to "c", "duration" to "d", "lastUsed" to "l", "statsStart" to "s", "statsEnd" to "e"),
                "{c} {d} {l} {s} {e}",
            ),
        )
        assertEquals(listOf("5 90 1796840000 1796700000 1796846400"), engine.appended())
        assertEquals("1796000000000 1796846400000 daily keyguard_hidden", extra.featureQueries.single())
        extra.stats = emptyList()
        val empty = run(action("interface.feature_usage", outputs = mapOf("count" to "c", "lastUsed" to "l"), message = "{c} {l = null}"))
        assertEquals(listOf("0 1"), empty.appended())
        assertTrue(extra.featureQueries.last().endsWith("best screen_interactive"))
        val bad = run(action("interface.feature_usage", mapOf("minTimestamp" to fixed(10), "maxTimestamp" to fixed(5))))
        assertTrue(failures(bad).single().contains("before the minimum"))
    }

    @Test
    fun `login failed says YES on a failure and NO on the unlock after it`() = runTest {
        val engine = engineWith(fakes)
        val flow = decision("interface.login_failed", outputs = mapOf("attempts" to "a"), yes = "yes {a}", no = "no {a}")
        engine.start(flow)
        runCurrent()
        extra.logins.emit(LoginEvent(failed = true, attempts = 2))
        advanceUntilIdle()
        engine.start(flow)
        runCurrent()
        extra.logins.emit(LoginEvent(failed = false, attempts = 2))
        advanceUntilIdle()
        assertEquals(listOf("yes 2", "no 2"), engine.appended())
        extra.loginWatch = false
        assertTrue(failures(run(flow)).single().contains("device administrator"))
    }

    @Test
    fun `notification channel pick lists the channels and outputs the id`() = runTest {
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("alerts")))
        val engine = run(decision("interface.notification_channel_pick", outputs = mapOf("channel" to "c"), yes = "{c}"))
        assertEquals(listOf("alerts"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("Flow", "Alerts"), request.items.map { it.title })
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no"), run(decision("interface.notification_channel_pick")).appended())
    }

    @Test
    fun `media button waits for the chosen buttons`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("interface.media_button", mapOf("buttons" to expr("[\"next\", \"previous\"]"), "override" to fixed(true)),
            mapOf("button" to "b"), "{b}"))
        runCurrent()
        assertEquals(setOf(87, 88) to true, extra.mediaWaits.single())
        extra.mediaPresses.send(85)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        extra.mediaPresses.send(88)
        advanceUntilIdle()
        assertEquals(listOf("88"), engine.appended())
    }

    @Test
    fun `attention light goes through the privileged service`() = runTest {
        run(action("interface.attention_light", mapOf("light" to fixed(true), "color" to fixed(0xFFFF0000L))))
        run(action("interface.attention_light"))
        assertEquals(listOf("ATTENTION_LIGHT -65536 1", "ATTENTION_LIGHT -1 0"), fakes.privileged.systemCalls)
        fakes.privileged.state = PrivilegedState.NOT_INSTALLED
        assertTrue(failures(run(action("interface.attention_light"))).single().contains("Privileged service not running: start it"))
    }

    @Test
    fun `floating button waits for the click with an opaque color`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("interface.floating_button_show", mapOf("icon" to fixed("Pictures/i.png"), "color" to fixed(0x10FF0000))))
        runCurrent()
        assertEquals("Pictures/i.png" to 0xFFFF0000L.toInt(), extra.floating.single())
        assertEquals(emptyList<String>(), engine.appended())
        extra.floatingClicks.send(Unit)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
    }

    @Test
    fun `quick settings tile says YES with the click flags and NO without a tile`() = runTest {
        val engine = engineWith(fakes)
        val flow = decision(
            "interface.quick_settings_tile_show",
            mapOf("label" to fixed("Go"), "subtitle" to fixed("now"), "active" to fixed(true), "flags" to expr("[\"unlock\"]")),
            outputs = mapOf("flags" to "f"), yes = "yes {f}",
        )
        engine.start(flow)
        runCurrent()
        assertEquals(TileSpec("Go", null, "now", true, true), extra.tiles.single())
        extra.tileClicks.send(TileFlags.LONG_PRESSED or TileFlags.LOCKED)
        advanceUntilIdle()
        engine.start(decision("interface.quick_settings_tile_show"))
        runCurrent()
        extra.tileClicks.send(null)
        advanceUntilIdle()
        assertEquals(listOf("yes ${0x400080}", "no"), engine.appended())
        assertEquals("FlowPilot", extra.tiles.last().label)
    }

    @Test
    fun `dialog web builds the request and maps the exit page`() = runTest {
        fakes.dialogs.answers += DialogResult.Web(true, "http://localhost/ok?token=abc", "Done")
        val engine = run(
            decision(
                "interface.dialog_web",
                mapOf("html" to fixed("<p>Hi</p>"), "okPattern" to fixed(".*"), "allowed" to expr("[\"javascript\", \"content\"]")),
                outputs = mapOf("url" to "u", "pageTitle" to "t"), yes = "yes {u} {t}",
            ),
        )
        assertEquals(listOf("yes http://localhost/ok?token=abc Done"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Web
        assertEquals(WebPages.HOME, request.url)
        assertEquals("<p>Hi</p>", request.html)
        assertEquals(setOf("javascript", "content"), request.allowed)
        fakes.dialogs.answers += DialogResult.Web(false, "http://localhost/cancel", null)
        assertEquals(listOf("no"), run(decision("interface.dialog_web", mapOf("url" to fixed("https://example.com")))).appended())
        assertEquals(setOf("javascript", "dom_storage"), (fakes.dialogs.requests.last() as DialogRequest.Web).allowed)
        val bad = run(decision("interface.dialog_web", mapOf("url" to fixed("ftp://x"))))
        assertTrue(failures(bad).single().contains("Page URL"))
    }

    @Test
    fun `icon pick passes the initial icon and outputs the chosen URI`() = runTest {
        fakes.dialogs.answers += DialogResult.Text("content://app.flowpilot.icons/star.png")
        val engine = run(
            decision(
                "interface.icon_pick",
                mapOf("initial" to fixed(" content://app.flowpilot.icons/home.png ")),
                outputs = mapOf("uri" to "u"), yes = "yes {u}",
            ),
        )
        assertEquals(listOf("yes content://app.flowpilot.icons/star.png"), engine.appended())
        assertEquals("content://app.flowpilot.icons/home.png", (fakes.dialogs.requests.single() as DialogRequest.IconPick).initial)
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no"), run(decision("interface.icon_pick", emptyMap())).appended())
        assertNull((fakes.dialogs.requests.last() as DialogRequest.IconPick).initial)
    }

    @Test
    fun `web exit pages ignore query and fragment`() {
        assertEquals("ok", WebPages.exit("http://localhost/ok?x=1"))
        assertEquals("cancel", WebPages.exit("http://localhost/cancel/#top"))
        assertNull(WebPages.exit("http://localhost/"))
        assertNull(WebPages.exit("https://example.com/ok"))
    }

    @Test
    fun `interact offers the input method picker as a global action`() = runTest {
        val engine = run(decision("interface.interact", mapOf("action" to fixed("show_input_method_picker"))))
        assertEquals(listOf("yes"), engine.appended())
        assertEquals(listOf(GlobalAction.SHOW_INPUT_METHOD_PICKER), fakes.a11yUi.globals)
    }
}

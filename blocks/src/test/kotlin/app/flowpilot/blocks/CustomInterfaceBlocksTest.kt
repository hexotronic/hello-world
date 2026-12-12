package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Widget configure and the Interface … blocks (RESEARCH §37). */
@OptIn(ExperimentalCoroutinesApi::class)
class CustomInterfaceBlocksTest {
    private val fakes = Fakes()
    private val hub get() = fakes.interfaces
    private val uri = InterfaceUris.of(InterfaceKind.WIDGET, 7)
    private val bounds = InterfaceBounds(110.0, 40.0, 250.0, 110.0, null)

    private class Renderer : InterfaceRenderer {
        val shown = mutableListOf<InterfaceContent>()
        var alive = true
        var fail: String? = null

        override fun render(uri: String, content: InterfaceContent): Boolean {
            fail?.let { throw BlockFailure(it, "IllegalArgumentException") }
            if (alive) shown += content
            return alive
        }
    }

    private val renderer = Renderer().also { fakes.interfaces.renderer = it }

    private fun decision(id: Int, type: String, yes: Int, no: Int, params: Map<String, ParamValue>, outputs: Map<String, String> = emptyMap()) =
        block(id, type, Port.YES to yes, Port.NO to no, params = mapOf("uri" to fixed(uri)) + params, outputs = outputs)

    private fun layout(xml: String) = fixed("""<FrameLayout xmlns:android="${CustomLayout.ANDROID_NS}">$xml</FrameLayout>""")

    @Test
    fun `blocks have Automate names and kinds`() {
        val blocks = AndroidBlocks.customInterfaces(hub)
        assertEquals(
            listOf("Interface adapter update?", "Interface clicked?", "Interface item request?", "Interface layout update?",
                "Interface request?", "Screensaver created?", "Screensaver setup", "Wallpaper created?", "Wallpaper setup",
                "Widget configure"),
            blocks.map { it.displayName },
        )
        val actions = setOf("Screensaver setup", "Wallpaper setup", "Widget configure")
        assertTrue(blocks.all { (it.kind == BlockKind.ACTION) == (it.displayName in actions) })
        assertTrue(blocks.filter { it.displayName !in actions }.all { it.kind == BlockKind.DECISION })
    }

    @Test
    fun `widget configure waits for the widget and interface request completes the setup`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "interface.widget_configure", Port.OK to 3, params = mapOf("hosts" to expr("[\"keyguard\"]")),
                    outputs = mapOf("uri" to "u", "host" to "h")),
                block(3, "interface.interface_request", Port.YES to 4, Port.NO to 5, params = mapOf("uri" to expr("u")),
                    outputs = mapOf("minWidth" to "w", "maxHeight" to "mh", "displayId" to "d")),
                log(4, "{u} {h} {w} {mh} {d}"),
                log(5, "gone"),
            ),
        )
        runCurrent()
        assertTrue(hub.setupOffers(InterfaceKind.WIDGET, WidgetHosts.HOME_SCREEN).isEmpty())
        val offer = hub.setupOffers(InterfaceKind.WIDGET, WidgetHosts.KEYGUARD).single()
        assertEquals("Test", offer.title)
        val configured = async { hub.awaitConfigured(uri) }
        assertTrue(hub.deliverSetup(offer.id, InterfaceCreated(uri, WidgetHosts.KEYGUARD)))
        hub.requestUpdate(uri, bounds)
        advanceUntilIdle()
        assertTrue(configured.await())
        assertEquals(listOf("$uri 2 110 110 "), engine.appended())
        assertFalse(hub.deliverSetup(offer.id, InterfaceCreated(uri, 1)))
    }

    @Test
    fun `layout update renders, rejects bad layouts and takes NO once the interface is gone`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                decision(2, "interface.interface_layout_update", 3, 4, mapOf("layout" to layout("<TextView android:text=\"Hi\"/>"))),
                log(3, "shown"),
                log(4, "gone"),
            ),
        )
        advanceUntilIdle()
        assertEquals("Hi", renderer.shown.single().layout!!.children.single().attributes["text"])
        engine.start(testFlow(begin(1, 2), decision(2, "interface.interface_layout_update", 3, 4, mapOf("layout" to fixed("<Spinner/>"))), log(3, "x"), log(4, "y")))
        advanceUntilIdle()
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.contains("Spinner") })
        engine.start(
            testFlow(begin(1, 2), decision(2, "interface.interface_layout_update", 3, 4,
                mapOf("layout" to layout(""), "adapter" to fixed("list"))), log(3, "x"), log(4, "y")),
        )
        advanceUntilIdle()
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.contains("Item position") })
        hub.dismiss(uri)
        engine.start(testFlow(begin(1, 2), decision(2, "interface.interface_layout_update", 3, 4, mapOf("layout" to layout(""))), log(3, "shown"), log(4, "gone")))
        advanceUntilIdle()
        assertEquals(listOf("shown", "gone"), engine.appended().filter { it == "shown" || it == "gone" })
        assertEquals(1, renderer.shown.size)
    }

    @Test
    fun `a failing render keeps the layout before`() {
        hub.updateLayout(uri, CustomLayout.parse("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:text="old"/>"""))
        renderer.fail = "Invalid android:textColor"
        val bad = CustomLayout.parse("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:textColor="red"/>""")
        val error = runCatching { hub.updateLayout(uri, bad) }.exceptionOrNull()
        assertTrue(error is BlockFailure)
        renderer.fail = null
        hub.updateAdapter(uri, "list", 1, invalidate = false)
        assertEquals("old", renderer.shown.last().layout!!.attributes["text"])
    }

    @Test
    fun `clicks reach waiting blocks and a removed interface takes NO`() = runTest {
        val engine = engineWith(fakes)
        val flow = testFlow(
            begin(1, 2),
            decision(2, "interface.interface_clicked", 3, 4, emptyMap(), mapOf("id" to "i", "position" to "p", "checked" to "c")),
            log(3, "{i} {p} {c}"),
            log(4, "gone"),
        )
        engine.start(flow)
        runCurrent()
        hub.click(uri, InterfaceClick("toggle", 2, true))
        advanceUntilIdle()
        engine.start(flow)
        runCurrent()
        hub.click(uri, InterfaceClick("ok", null, null))
        advanceUntilIdle()
        engine.start(flow)
        runCurrent()
        hub.dismiss(uri)
        advanceUntilIdle()
        // a template shows true as 1 and null as nothing
        assertEquals(listOf("toggle 2 1", "ok  ", "gone"), engine.appended())
    }

    @Test
    fun `adapter update requests the items and item layouts are rendered`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                decision(2, "interface.interface_item_request", 3, 6, mapOf("adapter" to fixed("@+id/list")), mapOf("position" to "p")),
                decision(3, "interface.interface_layout_update", 4, 6,
                    mapOf("adapter" to fixed("list"), "position" to expr("p"), "layout" to expr("\"<TextView xmlns:android='${CustomLayout.ANDROID_NS}' android:text='\" ++ p ++ \"'/>\""))),
                log(4, "item {p}", 2),
                log(6, "gone"),
            ),
        )
        runCurrent()
        engine.start(
            testFlow(
                begin(1, 2),
                decision(2, "interface.interface_adapter_update", 3, 4, mapOf("adapter" to fixed("list"), "count" to fixed(3)), mapOf("count" to "before")),
                log(3, "before {before}"),
                log(4, "gone"),
            ).copy(id = "flow-2"),
        )
        advanceUntilIdle()
        assertEquals(listOf("before 0"), engine.appended("flow-2"))
        assertEquals(listOf("item 0", "item 1", "item 2"), engine.appended())
        val adapter = renderer.shown.last().adapters.getValue("list")
        assertEquals(3, adapter.count)
        assertEquals(listOf("0", "1", "2"), (0..2).map { adapter.items.getValue(it).attributes["text"] })
        assertEquals(3, hub.updateAdapter(uri, "list", null, invalidate = false))
        assertEquals(3, hub.updateAdapter(uri, "list", 2, invalidate = true))
        advanceUntilIdle()
        assertEquals(listOf("item 0", "item 1"), engine.appended().takeLast(2))
        hub.dismiss(uri)
        advanceUntilIdle()
        assertEquals("gone", engine.appended().last())
    }

    private fun setupFlow(kind: String, created: String, params: Map<String, ParamValue> = emptyMap(), id: String = "flow-1") = testFlow(
        begin(1, 2),
        block(2, "interface.${kind}_setup", Port.OK to 3, params = params),
        block(3, "interface.${created}_created", Port.YES to 4, Port.NO to 5, outputs = mapOf("uri" to "u", "features" to "f")),
        log(4, "created {u} {f}", 3),
        log(5, "other"),
    ).copy(id = id)

    @Test
    fun `screensaver setup is chosen, gets every new screensaver and takes NO when another is chosen`() = runTest {
        val engine = engineWith(fakes)
        engine.start(setupFlow("screensaver", "screensaver", mapOf("flags" to expr("[\"no_clock\"]"))))
        engine.start(setupFlow("screensaver", "screensaver", id = "flow-2"))
        runCurrent()
        val offers = hub.setupOffers(InterfaceKind.SCREENSAVER)
        assertEquals(listOf(InterfaceFeatures.NO_CLOCK, 0), offers.map { it.flags })
        assertEquals(null, hub.chosenFlags(InterfaceKind.SCREENSAVER))
        // a screensaver started before the flow's Created? block waits is kept for it
        assertTrue(hub.chooseSetup(offers[0].id))
        hub.created(InterfaceKind.SCREENSAVER, InterfaceCreated("flowpilot://interface/screensaver/1", InterfaceFeatures.NO_CLOCK))
        advanceUntilIdle()
        hub.created(InterfaceKind.SCREENSAVER, InterfaceCreated("flowpilot://interface/screensaver/2", InterfaceFeatures.NO_CLOCK))
        advanceUntilIdle()
        assertEquals(listOf("created flowpilot://interface/screensaver/1 1", "created flowpilot://interface/screensaver/2 1"), engine.appended())
        assertEquals(InterfaceFeatures.NO_CLOCK, hub.chosenFlags(InterfaceKind.SCREENSAVER))
        assertTrue(hub.chooseSetup(hub.setupOffers(InterfaceKind.SCREENSAVER).single().id))
        advanceUntilIdle()
        assertEquals("other", engine.appended().last())
        hub.deselect(InterfaceKind.SCREENSAVER)
        advanceUntilIdle()
        assertEquals(listOf("other"), engine.appended("flow-2"))
    }

    @Test
    fun `wallpaper setup passes interactive and Created? without a chosen setup takes NO`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 3),
            block(3, "interface.wallpaper_created", Port.YES to 4, Port.NO to 5), log(4, "created"), log(5, "not chosen")))
        advanceUntilIdle()
        assertEquals(listOf("not chosen"), engine.appended())
        engine.start(setupFlow("wallpaper", "wallpaper", mapOf("interactive" to fixed(true)), id = "flow-2"))
        runCurrent()
        val offer = hub.setupOffers(InterfaceKind.WALLPAPER).single()
        assertEquals(InterfaceFeatures.INTERACTIVE, offer.flags)
        assertTrue(hub.chooseSetup(offer.id))
        runCurrent()
        hub.created(InterfaceKind.WALLPAPER, InterfaceCreated("flowpilot://interface/wallpaper/4", 3))
        advanceUntilIdle()
        assertEquals(listOf("created flowpilot://interface/wallpaper/4 3"), engine.appended("flow-2"))
        assertEquals(InterfaceFeatures.INTERACTIVE, hub.chosenFlags(InterfaceKind.WALLPAPER))
        engine.stopAll()
    }
}

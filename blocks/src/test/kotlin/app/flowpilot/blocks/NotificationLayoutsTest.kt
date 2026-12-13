package app.flowpilot.blocks

import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Notification show with icons, picture, person and custom layouts (RESEARCH §43). */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationLayoutsTest {
    private val fakes = Fakes()
    private val hub get() = fakes.interfaces

    private class Renderer : InterfaceRenderer {
        val shown = mutableListOf<Pair<String, InterfaceContent>>()

        override fun render(uri: String, content: InterfaceContent): Boolean {
            shown += uri to content
            return true
        }
    }

    private val renderer = Renderer().also { fakes.interfaces.renderer = it }

    private fun layout(xml: String) = fixed("""<LinearLayout xmlns:android="${CustomLayout.ANDROID_NS}">$xml</LinearLayout>""")

    private fun show(id: Int, params: Map<String, ParamValue>, next: Int) = block(id, "interface.notification_show", Port.YES to next,
        params = mapOf("title" to fixed("Player")) + params, outputs = mapOf("notificationId" to "id", "interfaceUri" to "ui"))

    private fun ui(id: Int, type: String, yes: Int, no: Int, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap()) =
        block(id, type, Port.YES to yes, Port.NO to no, params = mapOf("uri" to expr("ui")) + params, outputs = outputs)

    @Test
    fun `custom layouts get an interface URI for clicks and layout updates`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            show(2, mapOf(
                "collapsedLayout" to layout("""<Button android:id="@+id/play" android:text="Play"/>"""),
                "expandedLayout" to layout("""<TextView android:text="big"/>"""),
                "smallIcon" to fixed("/sdcard/icon.png"),
                "largeIcon" to fixed("content://media/1"),
                "picture" to fixed("/sdcard/pic.jpg"),
                "person" to fixed("tel:+4930123"),
                "shortCriticalText" to fixed("3 min"),
            ), next = 3),
            log(3, "{ui}", next = 4),
            ui(4, "interface.interface_clicked", 5, 9, outputs = mapOf("id" to "e")),
            log(5, "click {e}", next = 6),
            ui(6, "interface.interface_layout_update", 7, 9, mapOf("layout" to layout("""<TextView android:text="paused"/>"""))),
            block(7, "interface.notification_cancel", Port.OK to 8),
            ui(8, "interface.interface_clicked", 10, 9),
            log(9, "gone"),
            log(10, "still there"),
        ))
        runCurrent()
        val (id, spec) = fakes.notifications.shown.entries.single()
        val uri = InterfaceUris.of(InterfaceKind.NOTIFICATION, id)
        assertEquals(uri, spec.interfaceUri)
        assertEquals("Button", spec.layouts.collapsed!!.children.single().element.tag)
        assertEquals("big", spec.layouts.expanded!!.children.single().attributes["text"])
        assertNull(spec.layouts.headsUp)
        assertEquals(listOf("/sdcard/icon.png", "content://media/1", "/sdcard/pic.jpg", "tel:+4930123", "3 min"),
            listOf(spec.smallIcon, spec.largeIcon, spec.picture, spec.person, spec.shortCriticalText))
        assertEquals(listOf(uri), engine.appended())

        hub.click(uri, InterfaceClick("play", null, null))
        advanceUntilIdle()
        // Interface layout update? reaches the renderer with the notification's URI; cancel ends the interface
        assertEquals(uri, renderer.shown.single().first)
        assertEquals("paused", renderer.shown.single().second.layout!!.children.single().attributes["text"])
        assertEquals(listOf(uri, "click play", "gone"), engine.appended())
        assertTrue(fakes.notifications.shown.isEmpty())
    }

    @Test
    fun `without layouts there is no interface, collection views are refused`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), show(2, emptyMap(), next = 3), log(3, "[{ui}]")))
        advanceUntilIdle()
        assertEquals(listOf("[]"), engine.appended())

        val other = engineWith(fakes)
        other.start(testFlow(begin(1, 2), show(2, mapOf("headsUpLayout" to layout("<ListView android:id=\"@+id/list\"/>")), next = 3),
            log(3, "shown")).copy(id = "flow-2"))
        advanceUntilIdle()
        assertEquals(listOf("Heads-up layout XML: <ListView> can't be shown in a notification"), other.appended("flow-2"))
        assertTrue(fakes.notifications.shown.values.none { it.layouts.any })
    }

    @Test
    fun `layout updates replace the collapsed layout, else the first given`() {
        val a = CustomLayout.parse("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:text="a"/>""")
        val b = CustomLayout.parse("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:text="b"/>""")
        assertEquals(NotificationLayouts(b, a, null), NotificationLayouts(a, a, null).withPrimary(b))
        assertEquals(NotificationLayouts(null, b, a), NotificationLayouts(null, a, a).withPrimary(b))
        assertEquals(NotificationLayouts(null, null, b), NotificationLayouts(null, null, a).withPrimary(b))
        assertEquals(a, NotificationLayouts(null, a, b).primary)
    }
}

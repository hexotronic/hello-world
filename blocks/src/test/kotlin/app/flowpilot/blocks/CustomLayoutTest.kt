package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Layout XML of custom interfaces (RESEARCH §37). */
class CustomLayoutTest {
    private val example = """
        <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:layout_width="match_parent" android:layout_height="match_parent">
          <TextView android:layout_width="wrap_content" android:layout_height="wrap_content"
            android:text="Hello world" android:textColor="#F00"/>
          <Button android:id="@android:id/button1" android:layout_width="wrap_content"
            android:layout_height="wrap_content" android:text="Click me"/>
        </LinearLayout>
    """.trimIndent()

    private fun failure(xml: String) = assertThrows<BlockFailure> { CustomLayout.parse(xml) }.message.orEmpty()

    @Test
    fun `the documented example parses with ids and click reporting`() {
        val root = CustomLayout.parse(example)
        assertEquals(LayoutElement.LINEAR_LAYOUT, root.element)
        assertEquals("match_parent", root.attributes["layout_width"])
        assertEquals(listOf(LayoutElement.TEXT_VIEW, LayoutElement.BUTTON), root.children.map { it.element })
        val button = root.children[1]
        assertEquals("button1", button.id)
        assertTrue(button.reportsClicks)
        assertFalse(root.children[0].reportsClicks)
        assertEquals(3, root.walk().count())
        assertEquals(26, root.minSdk)
    }

    @Test
    fun `any prefix works for the android namespace and clickable makes any element report clicks`() {
        val root = CustomLayout.parse(
            """<FrameLayout xmlns:a="${CustomLayout.ANDROID_NS}" a:id="@+id/box" a:clickable="true"><CheckBox a:id="@id/c"/></FrameLayout>""",
        )
        assertEquals("box", root.id)
        assertTrue(root.reportsClicks)
        assertEquals(31, root.minSdk)
        val unclickable = CustomLayout.parse("""<Button xmlns:a="${CustomLayout.ANDROID_NS}" a:id="@+id/b" a:clickable="false"/>""")
        assertFalse(unclickable.reportsClicks)
    }

    @Test
    fun `invalid layouts name the problem`() {
        assertTrue(failure("<EditText/>").contains("Unsupported UI element <EditText>"))
        assertTrue(failure("""<TextView text="x"/>""").contains("android namespace"))
        assertTrue(failure("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}"><TextView/></TextView>""").contains("can't contain"))
        assertTrue(failure("""<ListView xmlns:android="${CustomLayout.ANDROID_NS}"><TextView/></ListView>""").contains("Interface item request"))
        assertTrue(failure("<LinearLayout>").contains("well-formed"))
        assertTrue(failure("""<!DOCTYPE x [<!ENTITY e "boom">]><TextView/>""").contains("well-formed"))
        assertTrue(failure("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:id="button"/>""").contains("Invalid android:id"))
    }

    @Test
    fun `colors in all documented forms`() {
        assertEquals(0xFFFF0000.toInt(), LayoutValues.color("#F00"))
        assertEquals(0x88FF0000.toInt(), LayoutValues.color("#8F00"))
        assertEquals(0xFF112233.toInt(), LayoutValues.color("#112233"))
        assertEquals(0x80112233.toInt(), LayoutValues.color("#80112233"))
        assertEquals(0xFFFFFFFF.toInt(), LayoutValues.color("@android:color/white"))
        assertNull(LayoutValues.color("#12"))
        assertNull(LayoutValues.color("#GGG"))
        assertNull(LayoutValues.color("red"))
    }

    @Test
    fun `dimensions, booleans, gravity and ids`() {
        assertEquals(LayoutDimension(12f, LayoutUnit.DP), LayoutValues.dimension("12dp"))
        assertEquals(LayoutDimension(12f, LayoutUnit.DP), LayoutValues.dimension("12dip"))
        assertEquals(LayoutDimension(1.5f, LayoutUnit.MM), LayoutValues.dimension(" 1.5mm "))
        assertEquals(LayoutDimension(14f, LayoutUnit.SP), LayoutValues.dimension("14sp"))
        assertNull(LayoutValues.dimension("12"))
        assertNull(LayoutValues.dimension("match_parent"))
        assertEquals(LayoutDimension.MATCH_PARENT, LayoutValues.dimension("fill_parent", layoutSize = true)!!.value)
        assertEquals(LayoutDimension.WRAP_CONTENT, LayoutValues.dimension("wrap_content", layoutSize = true)!!.value)
        assertEquals(true, LayoutValues.bool("true"))
        assertNull(LayoutValues.bool("yes"))
        assertEquals(0x10 or 0x00800005, LayoutValues.gravity("center_vertical|end"))
        assertEquals(0x11, LayoutValues.gravity("center"))
        assertNull(LayoutValues.gravity("middle"))
        assertEquals("title", LayoutValues.idName("@+id/title"))
        assertEquals("list", LayoutValues.idName("@id/list"))
        assertEquals("text1", LayoutValues.idName("@android:id/text1"))
        assertNull(LayoutValues.idName("title"))
    }

    @Test
    fun `interface URIs`() {
        assertEquals("flowpilot://interface/widget/12", InterfaceUris.of(InterfaceKind.WIDGET, 12))
        assertEquals(InterfaceKind.WIDGET to 12, InterfaceUris.parse("flowpilot://interface/widget/12"))
        assertNull(InterfaceUris.parse("flowpilot://interface/gadget/12"))
        assertNull(InterfaceUris.parse("content://x/1"))
    }
}

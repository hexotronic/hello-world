package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.w3c.dom.NodeList

/** UI XML documents and XPath evaluation of Interact and Inspect layout (RESEARCH §32). */
class UiLayoutTest {
    private val send = UiNode("android.widget.Button", mapOf("text" to "Send", "clickable" to "true", "id" to "org.example:id/send"))
    private val field = UiNode("android.widget.EditText", mapOf("text" to "Hello", "focused" to "true", "editable" to "true"))
    private val icon = UiNode("android.widget.ImageView", mapOf("contentDescription" to "Attach"))
    private val root = UiNode("android.widget.FrameLayout", children = listOf(field, UiNode.omitted(), send, icon))

    private val doc = UiXml.document(UiSnapshot.of(root))

    @Test
    fun `view tree becomes elements with android attributes`() {
        assertEquals("android.widget.FrameLayout", doc.root.tagName)
        val element = UiXml.select(doc, "//*[@android:text='Send']")!!
        assertSame(send, doc.view(element))
        assertEquals("org.example:id/send", element.getAttributeNS(UiXml.ANDROID_NS, "id"))
        // omitted children stay in the document but stand for no view
        val omitted = UiXml.select(doc, "//omitted")!!
        assertNull(doc.view(omitted))
    }

    @Test
    fun `default xpath selects the focused element`() {
        assertSame(field, doc.view(UiXml.select(doc, FOCUSED_XPATH)!!))
        assertNull(UiXml.select(doc, "//*[@android:text='Cancel']"))
    }

    @Test
    fun `an attribute selects the element holding it`() {
        assertSame(send, doc.view(UiXml.select(doc, "//@android:clickable")!!))
    }

    @Test
    fun `result types and their YES or NO`() {
        assertEquals(Value.of(3.0), UiXml.toValue(UiXml.evaluate(doc, "count(/*/*[not(self::omitted)])", XPathResultType.NUMBER)))
        assertEquals(Value.Text("Hello"), UiXml.toValue(UiXml.evaluate(doc, "//*[@android:focused]/@android:text", XPathResultType.STRING)))
        assertEquals(true, UiXml.found(UiXml.evaluate(doc, "boolean(//*[@android:editable])", XPathResultType.BOOLEAN)))
        assertEquals(false, UiXml.found(UiXml.evaluate(doc, "boolean(//*[@android:checked])", XPathResultType.BOOLEAN)))
        val none = UiXml.evaluate(doc, "//android.widget.Switch", XPathResultType.NODE_SET) as NodeList
        assertNull(UiXml.found(none))
        assertNull(UiXml.found(UiXml.evaluate(doc, "//android.widget.Switch", XPathResultType.NODE)))
        val set = UiXml.toValue(UiXml.evaluate(doc, "//*[@android:text]", XPathResultType.NODE_SET)) as Value.Arr
        assertEquals(2, set.items.size)
        assertTrue((set.items[1] as Value.Text).value.startsWith("<android.widget.Button"))
    }

    @Test
    fun `node result is the element as XML`() {
        val xml = (UiXml.toValue(UiXml.evaluate(doc, ".", XPathResultType.NODE)) as Value.Text).value
        assertTrue(xml.startsWith("<android.widget.FrameLayout"), xml)
        assertTrue(xml.contains("android:text=\"Send\""), xml)
        assertTrue(xml.contains("<omitted/>"), xml)
    }

    @Test
    fun `display windows schema nests windows and layouts`() {
        val display = UiDisplay(
            mapOf("id" to "0", "rotation" to "0"),
            listOf(
                UiWindow(mapOf("id" to "7", "packageName" to "org.example", "active" to "true", "windowType" to "application"), root),
                UiWindow(mapOf("id" to "9", "windowType" to "input_method"), UiNode("android.widget.FrameLayout")),
            ),
        )
        val d = UiXml.document(UiSnapshot.of(display))
        assertEquals("display", d.root.tagName)
        assertSame(send, d.view(UiXml.select(d, "/display/window[@android:active='true']/layout//*[@android:text='Send']")!!))
        assertEquals(Value.Text("input_method"), UiXml.toValue(UiXml.evaluate(d, "string(/display/window[2]/@android:windowType)", XPathResultType.STRING)))
    }

    @Test
    fun `class names that XML doesn't allow are sanitized`() {
        assertEquals("com.example.Outer_Inner", UiXml.elementName("com.example.Outer\$Inner"))
        assertEquals("_abc", UiXml.elementName("1abc"))
        assertEquals("View", UiXml.elementName(""))
    }

    @Test
    fun `invalid xpath fails with the XPath type`() {
        val e = assertThrows<BlockFailure> { UiXml.evaluate(doc, "//*[", XPathResultType.NODE) }
        assertEquals("XPathExpressionException", e.type)
    }

    @Test
    fun `inspected content is the text, else the description`() {
        assertEquals("Send", UiXml.content(UiXml.select(doc, "//android.widget.Button")!!))
        assertEquals("Attach", UiXml.content(UiXml.select(doc, "//android.widget.ImageView")!!))
        assertNull(UiXml.content(doc.root))
    }
}

package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import org.w3c.dom.Attr
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.namespace.NamespaceContext
import javax.xml.namespace.QName
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathExpressionException
import javax.xml.xpath.XPathFactory

/**
 * A UI component on screen as the accessibility service reports it (RESEARCH §32). [attributes]
 * are named without the "android:" prefix, e.g. "text" or "clickable". [ref] is the host's handle
 * for targeted actions; an [omitted] node stands for a component the system didn't provide.
 */
class UiNode(
    val className: String,
    val attributes: Map<String, String> = emptyMap(),
    val children: List<UiNode> = emptyList(),
    val ref: Any? = null,
    val omitted: Boolean = false,
) {
    companion object {
        fun omitted() = UiNode("omitted", omitted = true)
    }
}

/** A window with the view it draws ([layout]) and the windows it owns. */
class UiWindow(val attributes: Map<String, String>, val layout: UiNode?, val children: List<UiWindow> = emptyList())

/** A display with all its windows (schema Display windows). */
class UiDisplay(val attributes: Map<String, String>, val windows: List<UiWindow>)

/** What the UI XML document holds; [id] is stored in flows. */
enum class UiSchema(val id: String, val label: String) {
    ACTIVE_WINDOW("active_window", "Active window layout"),
    DISPLAY_WINDOWS("display_windows", "Display windows"),
    ;

    companion object {
        fun of(id: String?) = if (id.isNullOrEmpty()) ACTIVE_WINDOW else entries.firstOrNull { it.id == id }
    }
}

/** The UI shown on screen: a view tree (Active window layout) or a display (Display windows). */
class UiSnapshot private constructor(val view: UiNode?, val display: UiDisplay?) {
    companion object {
        fun of(view: UiNode) = UiSnapshot(view, null)
        fun of(display: UiDisplay) = UiSnapshot(null, display)
    }
}

/** Result types of Inspect layout. */
enum class XPathResultType(val id: String, val label: String) {
    NODE("node", "Node"),
    NODE_SET("node_set", "Node-set"),
    NUMBER("number", "Number"),
    STRING("string", "String"),
    BOOLEAN("boolean", "Boolean"),
}

/** A UI XML document and the view behind each of its elements. */
class UiDocument(val document: Document, private val views: Map<Element, UiNode>) {
    val root: Element get() = document.documentElement

    /** The view an element stands for, or null (windows, displays, omitted parts). */
    fun view(element: Element): UiNode? = views[element]
}

/** Builds the UI XML of Interact and Inspect layout and evaluates XPath on it. */
object UiXml {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    private val namespaces = object : NamespaceContext {
        override fun getNamespaceURI(prefix: String?) = if (prefix == "android") ANDROID_NS else XMLConstants.NULL_NS_URI
        override fun getPrefix(namespaceURI: String?) = if (namespaceURI == ANDROID_NS) "android" else null
        override fun getPrefixes(namespaceURI: String?): Iterator<String> = listOfNotNull(getPrefix(namespaceURI)).iterator()
    }

    fun document(snapshot: UiSnapshot): UiDocument {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().newDocument()
        val views = HashMap<Element, UiNode>()
        val root = snapshot.view?.let { view(doc, it, views) }
            ?: snapshot.display?.let { display(doc, it, views) }
            ?: doc.createElement("omitted")
        root.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:android", ANDROID_NS)
        doc.appendChild(root)
        return UiDocument(doc, views)
    }

    private fun view(doc: Document, node: UiNode, views: MutableMap<Element, UiNode>): Element {
        if (node.omitted) return doc.createElement("omitted")
        val element = doc.createElement(elementName(node.className))
        attributes(element, node.attributes)
        views[element] = node
        for (child in node.children) element.appendChild(view(doc, child, views))
        return element
    }

    private fun window(doc: Document, window: UiWindow, views: MutableMap<Element, UiNode>): Element {
        val element = doc.createElement("window")
        attributes(element, window.attributes)
        val layout = doc.createElement("layout")
        window.layout?.let { layout.appendChild(view(doc, it, views)) }
        element.appendChild(layout)
        for (child in window.children) element.appendChild(window(doc, child, views))
        return element
    }

    private fun display(doc: Document, display: UiDisplay, views: MutableMap<Element, UiNode>): Element {
        val element = doc.createElement("display")
        attributes(element, display.attributes)
        for (w in display.windows) element.appendChild(window(doc, w, views))
        return element
    }

    private fun attributes(element: Element, attributes: Map<String, String>) {
        for ((name, value) in attributes) element.setAttributeNS(ANDROID_NS, "android:$name", value)
    }

    /** A class name as XML element name: characters XML doesn't allow (e.g. '$') become '_'. */
    fun elementName(className: String): String {
        if (className.isEmpty()) return "View"
        val sb = StringBuilder(className.length)
        className.forEachIndexed { i, c ->
            val ok = c.isLetter() || c == '_' || (i > 0 && (c.isDigit() || c == '.' || c == '-'))
            sb.append(if (ok) c else '_')
        }
        return sb.toString()
    }

    /** Evaluates [expression] with [context] (default the root) as context node. */
    fun evaluate(doc: UiDocument, expression: String, type: XPathResultType, context: Node = doc.root): Any? {
        val xpath = XPathFactory.newInstance().newXPath().apply { namespaceContext = namespaces }
        val qname: QName = when (type) {
            XPathResultType.NODE -> XPathConstants.NODE
            XPathResultType.NODE_SET -> XPathConstants.NODESET
            XPathResultType.NUMBER -> XPathConstants.NUMBER
            XPathResultType.STRING -> XPathConstants.STRING
            XPathResultType.BOOLEAN -> XPathConstants.BOOLEAN
        }
        return try {
            xpath.evaluate(expression, context, qname)
        } catch (e: XPathExpressionException) {
            throw BlockFailure("Invalid XPath expression: ${(e.cause ?: e).message ?: expression}", "XPathExpressionException", e)
        }
    }

    /** The first element [expression] selects, or null. */
    fun select(doc: UiDocument, expression: String, context: Node = doc.root): Element? {
        val nodes = evaluate(doc, expression, XPathResultType.NODE_SET, context) as NodeList
        for (i in 0 until nodes.length) {
            when (val n = nodes.item(i)) {
                is Element -> return n
                // an attribute selects the element that holds it
                is Attr -> return n.ownerElement
            }
        }
        return null
    }

    /** YES/NO of Inspect layout for a result (null = nothing selected). */
    fun found(result: Any?): Boolean? = when (result) {
        null -> null
        is Boolean -> result
        // DOM elements are NodeLists too (of their children): test for a single node first
        is Node -> true
        is NodeList -> if (result.length > 0) true else null
        else -> true
    }

    /** A result as block output: number, text, boolean, null, or an array for a Node-set. */
    fun toValue(result: Any?): Value = when (result) {
        null -> Value.Null
        is Double -> Value.of(result)
        is Number -> Value.of(result.toDouble())
        is String -> Value.Text(result)
        is Boolean -> Value.of(result)
        is Node -> Value.Text(serialize(result))
        is NodeList -> Value.Arr((0 until result.length).mapTo(ArrayList()) { Value.Text(serialize(result.item(it))) })
        else -> Value.Text(result.toString())
    }

    /** XML of an element, the value of an attribute, the content of a text node. */
    fun serialize(node: Node): String = when (node) {
        is Attr -> node.value
        is Element, is Document -> {
            val writer = StringWriter()
            TransformerFactory.newInstance().newTransformer().apply {
                setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            }.transform(DOMSource(node), StreamResult(writer))
            writer.toString()
        }
        else -> node.textContent.orEmpty()
    }

    /** "Inspected content" of Interact: the element's text, else its content description. */
    fun content(element: Element): String? =
        element.getAttributeNS(ANDROID_NS, "text").ifEmpty { null }
            ?: element.getAttributeNS(ANDROID_NS, "contentDescription").ifEmpty { null }
}

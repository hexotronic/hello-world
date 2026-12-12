package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * UI elements of a custom interface layout (RESEARCH §37): the views Android can show in another
 * process (home screen widgets). [minSdk] is the first Android version that allows it there.
 */
enum class LayoutElement(
    val tag: String,
    val container: Boolean = false,
    val adapter: Boolean = false,
    /** Clicked without android:clickable="true". */
    val clickable: Boolean = false,
    /** android:checked applies. */
    val checkable: Boolean = false,
    val minSdk: Int = 26,
) {
    ADAPTER_VIEW_FLIPPER("AdapterViewFlipper", adapter = true, minSdk = 31),
    ANALOG_CLOCK("AnalogClock"),
    BUTTON("Button", clickable = true),
    CHECK_BOX("CheckBox", clickable = true, checkable = true, minSdk = 31),
    CHRONOMETER("Chronometer"),
    FRAME_LAYOUT("FrameLayout", container = true),
    GRID_LAYOUT("GridLayout", container = true),
    GRID_VIEW("GridView", adapter = true, minSdk = 31),
    IMAGE_BUTTON("ImageButton", clickable = true),
    IMAGE_VIEW("ImageView"),
    LINEAR_LAYOUT("LinearLayout", container = true),
    LIST_VIEW("ListView", adapter = true, minSdk = 31),
    PROGRESS_BAR("ProgressBar"),
    RADIO_BUTTON("RadioButton", clickable = true, checkable = true, minSdk = 31),
    RADIO_GROUP("RadioGroup", container = true, minSdk = 31),
    STACK_VIEW("StackView", adapter = true, minSdk = 31),
    SWITCH("Switch", clickable = true, checkable = true, minSdk = 31),
    TEXT_CLOCK("TextClock"),
    TEXT_VIEW("TextView"),
    VIEW_FLIPPER("ViewFlipper", container = true),
    ;

    /** Shows text: android:text, textColor, textSize, textStyle, gravity, maxLines, hint. */
    val textual: Boolean get() = this in TEXTUAL

    companion object {
        private val TEXTUAL = setOf(BUTTON, CHECK_BOX, CHRONOMETER, RADIO_BUTTON, SWITCH, TEXT_CLOCK, TEXT_VIEW)

        fun of(tag: String): LayoutElement? = entries.firstOrNull { it.tag == tag }
    }
}

/** One element of a parsed layout; [attributes] by local name, all in the android namespace. */
data class LayoutNode(
    val element: LayoutElement,
    val attributes: Map<String, String>,
    val children: List<LayoutNode> = emptyList(),
) {
    /** Identifier name of android:id ("@+id/name" → "name"), or null. */
    val id: String? get() = attributes["id"]?.let { LayoutValues.idName(it) }

    /** Reports clicks: has an id and is a button or android:clickable="true". */
    val reportsClicks: Boolean
        get() = id != null && (attributes["clickable"]?.let { LayoutValues.bool(it) } ?: element.clickable)

    /** This node and all below it, depth first. */
    fun walk(): Sequence<LayoutNode> = sequence {
        yield(this@LayoutNode)
        children.forEach { yieldAll(it.walk()) }
    }

    /** The highest Android version an element in this layout needs. */
    val minSdk: Int get() = walk().maxOf { it.element.minSdk }
}

/** Reads layout XML documents of custom interfaces (Interface layout update). */
object CustomLayout {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    /** Parses [xml]; throws a [BlockFailure] (IllegalArgumentException) that names the problem. */
    fun parse(xml: String): LayoutNode {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        val document = try {
            factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(InputSource(StringReader(xml)))
        } catch (e: Exception) {
            throw invalid("Layout XML isn't well-formed: ${e.message}")
        }
        return node(document.documentElement)
    }

    private fun node(element: Element): LayoutNode {
        val name = element.localName ?: element.tagName
        val type = LayoutElement.of(name)
            ?: throw invalid("Unsupported UI element <$name>; available: ${LayoutElement.entries.joinToString { it.tag }}")
        val attributes = LinkedHashMap<String, String>()
        val map = element.attributes
        for (i in 0 until map.length) {
            val attr = map.item(i)
            val ns = attr.namespaceURI
            if (ns == XMLConstants.XMLNS_ATTRIBUTE_NS_URI) continue
            // style is the one attribute Android declares without a namespace
            if (ns == null && attr.nodeName == "style") {
                attributes["style"] = attr.nodeValue
                continue
            }
            if (ns != ANDROID_NS) {
                throw invalid("Attribute '${attr.nodeName}' of <$name> isn't in the android namespace $ANDROID_NS")
            }
            attributes[attr.localName] = attr.nodeValue
        }
        val children = ArrayList<LayoutNode>()
        var child = element.firstChild
        while (child != null) {
            if (child is Element) children += node(child)
            child = child.nextSibling
        }
        if (children.isNotEmpty() && !type.container) {
            val why = if (type.adapter) "its items come from Interface item request" else "it can't contain UI elements"
            throw invalid("<$name> has child elements, but $why")
        }
        attributes["id"]?.let { if (LayoutValues.idName(it) == null) throw invalid("Invalid android:id '$it' of <$name>") }
        return LayoutNode(type, attributes, children)
    }

    private fun invalid(message: String) = BlockFailure(message, "IllegalArgumentException")
}

/** A dimension: [value] in [unit]. Special sizes use [MATCH_PARENT] or [WRAP_CONTENT] with unit PX. */
data class LayoutDimension(val value: Float, val unit: LayoutUnit) {
    companion object {
        const val MATCH_PARENT = -1f
        const val WRAP_CONTENT = -2f
    }
}

/** Units of dimensions, with Android's TypedValue unit codes. */
enum class LayoutUnit(val suffix: String, val typedValueUnit: Int) {
    PX("px", 0),
    DP("dp", 1),
    SP("sp", 2),
    PT("pt", 3),
    IN("in", 4),
    MM("mm", 5),
}

/** Attribute values of layout XML (RESEARCH §37): colors, dimensions, booleans, gravity, ids. */
object LayoutValues {
    private val DIMENSION = Regex("""^\s*(-?\d+(?:\.\d+)?|-?\.\d+)\s*(dp|dip|sp|pt|px|mm|in)\s*$""")
    private val NAMED_COLORS = mapOf(
        "@android:color/transparent" to 0x00000000,
        "@android:color/black" to 0xFF000000.toInt(),
        "@android:color/white" to 0xFFFFFFFF.toInt(),
        "@android:color/darker_gray" to 0xFFAAAAAA.toInt(),
    )

    // android.view.Gravity
    private val GRAVITY = mapOf(
        "top" to 0x30, "bottom" to 0x50, "left" to 0x03, "right" to 0x05,
        "center_vertical" to 0x10, "center_horizontal" to 0x01, "center" to 0x11,
        "fill_vertical" to 0x70, "fill_horizontal" to 0x07, "fill" to 0x77,
        "clip_vertical" to 0x80, "clip_horizontal" to 0x08,
        "start" to 0x00800003, "end" to 0x00800005,
    )

    /** #RGB, #ARGB, #RRGGBB or #AARRGGBB, or a few system colors, as ARGB; null if it's none. */
    fun color(text: String): Int? {
        val value = text.trim()
        NAMED_COLORS[value]?.let { return it }
        if (!value.startsWith("#")) return null
        val hex = value.substring(1)
        if (hex.any { Character.digit(it, 16) < 0 }) return null
        val doubled = hex.map { "$it$it" }.joinToString("")
        val full = when (hex.length) {
            3 -> "FF$doubled"
            4 -> doubled
            6 -> "FF$hex"
            8 -> hex
            else -> return null
        }
        return full.toLong(16).toInt()
    }

    /** A dimension such as 12dp or 1.5mm; match_parent/fill_parent/wrap_content where [layoutSize]. */
    fun dimension(text: String, layoutSize: Boolean = false): LayoutDimension? {
        val value = text.trim()
        if (layoutSize) {
            when (value) {
                "match_parent", "fill_parent" -> return LayoutDimension(LayoutDimension.MATCH_PARENT, LayoutUnit.PX)
                "wrap_content" -> return LayoutDimension(LayoutDimension.WRAP_CONTENT, LayoutUnit.PX)
            }
        }
        val match = DIMENSION.matchEntire(value) ?: return null
        val unit = when (val suffix = match.groupValues[2]) {
            "dip" -> LayoutUnit.DP
            else -> LayoutUnit.entries.first { it.suffix == suffix }
        }
        return LayoutDimension(match.groupValues[1].toFloat(), unit)
    }

    fun bool(text: String): Boolean? = when (text.trim()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    fun integer(text: String): Int? = text.trim().toIntOrNull()

    /** Gravity flags joined by |, e.g. "center_vertical|end"; null if a flag is unknown. */
    fun gravity(text: String): Int? {
        var result = 0
        for (flag in text.split('|').map { it.trim() }.filter { it.isNotEmpty() }) {
            result = result or (GRAVITY[flag] ?: return null)
        }
        return result
    }

    /** "@+id/name", "@id/name" or "@android:id/name" → "name"; null if it isn't an id. */
    fun idName(text: String): String? {
        val match = Regex("""^@(?:\+)?(?:android:)?id/([A-Za-z_][A-Za-z0-9_.]*)$""").matchEntire(text.trim()) ?: return null
        return match.groupValues[1]
    }
}

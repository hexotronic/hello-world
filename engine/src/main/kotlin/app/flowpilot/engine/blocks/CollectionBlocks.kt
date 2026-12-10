package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSection
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlin.math.floor

/** Android version?: compares the API level of the device with a range (Automate doc, RESEARCH §13). */
object AndroidVersionBlock : BlockDefinition {
    override val typeId = "general.android_version"
    override val displayName = "Android version?"
    override val description = "Checks the Android version (API level, e.g. 36 = Android 16) of the device. " +
        "With minimum and maximum the version must be in the range; with only one of them at least or at most that. " +
        "Without both it only assigns the current version and proceeds through YES."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("minimum", "Minimum version", ParamType.NUMBER, help = "API level, e.g. 34 = Android 14."),
        ParamSpec("maximum", "Maximum version", ParamType.NUMBER, help = "API level, e.g. 37 = Android 17."),
    )
    override val outputs = listOf(OutputSpec("current", "Current version", "API level of the device."))

    override suspend fun execute(ctx: BlockContext): Port {
        val sdk = ctx.settings.androidSdk
        ctx.setOutput("current", Value.of(sdk))
        val min = ctx.param("minimum").takeIf { it !== Value.Null }?.toNumber()
        val max = ctx.param("maximum").takeIf { it !== Value.Null }?.toNumber()
        val ok = (min == null || sdk >= min) && (max == null || sdk <= max)
        return if (ok) Port.YES else Port.NO
    }
}

/** The array in the block's "Array" variable; a new one if the variable holds no array. */
private fun BlockContext.arrayVariable(): Value.Arr = outputValue("array") as? Value.Arr ?: Value.Arr()

/**
 * Index argument: null = [default]; negative counts from the end (as the subscript operator,
 * assumed for the array blocks). Fails for values that are not a number or still negative.
 */
private fun BlockContext.indexArg(size: Int, default: Int): Int {
    val v = param("index")
    if (v === Value.Null) return default
    val d = v.toNumber()
    if (d.isNaN() || d.isInfinite()) invalidArgument("Index", "not a number")
    var i = floor(d).toLong()
    if (i < 0) i += size
    if (i < 0 || i > Int.MAX_VALUE - 1) throw BlockFailure("Index $d out of range for length $size", "IndexOutOfBounds")
    return i.toInt()
}

private val ARRAY_OUTPUT = OutputSpec("array", "Array", "Variable holding the array to modify; a new array is assigned if it holds none.",
    OutputSection.VARIABLE)

/** Array add: inserts a value; later elements shift right; pads with null beyond the end. */
object ArrayAddBlock : BlockDefinition {
    override val typeId = "general.array_add"
    override val displayName = "Array add"
    override val description = "Inserts a value into an array at the index; the element there and all following " +
        "ones move one position to the right. Without index the value is appended. Beyond the end the array is padded with null."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("index", "Index", ParamType.NUMBER, help = "Position to insert at; default is the end."),
        ParamSpec("value", "Value", ParamType.ANY, help = "Value to insert; default is null."),
    )
    override val outputs = listOf(ARRAY_OUTPUT)

    override fun summary(block: Block): String {
        val name = block.outputVariable("array") ?: return displayName
        return "$name += ${block.paramText("value") ?: "null"}"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val array = ctx.arrayVariable()
        val items = array.items
        val index = ctx.indexArg(items.size, items.size)
        val value = ctx.param("value")
        while (items.size < index) items.add(Value.Null)
        items.add(index, value)
        ctx.setOutput("array", array)
        return Port.OK
    }
}

/** Array remove: removes an element; later elements shift left. */
object ArrayRemoveBlock : BlockDefinition {
    override val typeId = "general.array_remove"
    override val displayName = "Array remove"
    override val description = "Removes the element at the index (default the first) from an array; the following " +
        "elements move one position to the left. An index beyond the end removes nothing (assumed)."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("index", "Index", ParamType.NUMBER, help = "Element to remove; default is the first, index 0."),
    )
    override val outputs = listOf(ARRAY_OUTPUT, OutputSpec("removed", "Value removed", "Value of the removed element."))

    override suspend fun execute(ctx: BlockContext): Port {
        val array = ctx.arrayVariable()
        val items = array.items
        val index = ctx.indexArg(items.size, 0)
        val removed = if (index < items.size) items.removeAt(index) else Value.Null
        ctx.setOutput("array", array)
        ctx.setOutput("removed", removed)
        return Port.OK
    }
}

/** Array set: replaces an element; pads with null beyond the end. */
object ArraySetBlock : BlockDefinition {
    override val typeId = "general.array_set"
    override val displayName = "Array set"
    override val description = "Replaces the element at the index with a new value. Without index the value is appended. " +
        "Beyond the end the array is padded with null."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("index", "Index", ParamType.NUMBER, help = "Position to replace; default is the end."),
        ParamSpec("value", "Value", ParamType.ANY, help = "New value; default is null."),
    )
    override val outputs = listOf(ARRAY_OUTPUT)

    override fun summary(block: Block): String {
        val name = block.outputVariable("array") ?: return displayName
        return "$name[${block.paramText("index") ?: ""}] = ${block.paramText("value") ?: "null"}"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val array = ctx.arrayVariable()
        val items = array.items
        val index = ctx.indexArg(items.size, items.size)
        val value = ctx.param("value")
        while (items.size < index) items.add(Value.Null)
        if (index == items.size) items.add(value) else items[index] = value
        ctx.setOutput("array", array)
        return Port.OK
    }
}

/** Destructuring assign: assigns the elements of an array to several variables. */
object DestructuringAssignBlock : BlockDefinition {
    override val typeId = "general.destructuring_assign"
    override val displayName = "Destructuring assign"
    override val description = "Assigns the elements of an array to the variables in order. Missing elements and a " +
        "null value give null; empty positions skip an element. Any other value than an array or null fails."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("variables", "Variables", ParamType.VARIABLES, section = ParamSection.VARIABLES,
            help = "Leave a position empty to ignore that element."),
        ParamSpec("value", "Value", ParamType.ANY, Value.Arr(), help = "Array whose elements are assigned; default is []."),
    )

    override fun summary(block: Block): String {
        val value = block.paramText("value") ?: return displayName
        return "[…] = $value"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val items = when (val v = ctx.param("value")) {
            Value.Null -> emptyList()
            is Value.Arr -> v.items
            else -> invalidArgument("Value", "must be an array, not ${v.toText()}")
        }
        ctx.variableNames("variables").forEachIndexed { i, name ->
            if (name != null) ctx.writeVariable(name, items.getOrElse(i) { Value.Null })
        }
        return Port.OK
    }
}

/** Conversion types of dictionary entries (value.html, RESEARCH §13). */
val CONVERSION_TYPES = listOf(
    "Boolean", "BooleanArray", "Bundle", "BundleArray", "BundleList", "Byte", "ByteArray", "Char", "CharArray",
    "CharSequence", "CharSequenceArray", "CharSequenceList", "ComponentName", "ComponentNameArray",
    "ComponentNameList", "Double", "DoubleArray", "Float", "FloatArray", "Int", "IntArray", "IntList", "Intent",
    "IntentArray", "IntentList", "Long", "LongArray", "Rect", "Short", "ShortArray", "String", "StringArray",
    "StringList", "Uri", "UriArray", "UriList", "Uuid",
)

private val DICTIONARY_OUTPUT = OutputSpec("dictionary", "Dictionary",
    "Variable holding the dictionary to modify; a new dictionary is assigned if it holds none.", OutputSection.VARIABLE)

private fun BlockContext.dictionaryVariable(): Value.Dict = outputValue("dictionary") as? Value.Dict ?: Value.Dict()

/** Dictionary put: associates a value (and conversion type) with a key. */
object DictionaryPutBlock : BlockDefinition {
    override val typeId = "general.dictionary_put"
    override val displayName = "Dictionary put"
    override val description = "Associates a value with a text key in a dictionary. An entry with the same key is " +
        "replaced, together with its conversion type."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("key", "Key", ParamType.TEXT),
        ParamSpec("value", "Value", ParamType.ANY, help = "Default is null."),
        ParamSpec("conversion", "Conversion type", ParamType.CHOICE, Value.Text("none"),
            choices = listOf(Choice("none", "None")) + CONVERSION_TYPES.map { Choice(it, it) },
            help = "Type the value is converted to when it is handed to another app."),
    )
    override val outputs = listOf(DICTIONARY_OUTPUT, OutputSpec("replaced", "Value replaced", "Previous value of the key."))

    override fun summary(block: Block): String {
        val name = block.outputVariable("dictionary") ?: return displayName
        return "$name[${block.paramText("key") ?: ""}] = ${block.paramText("value") ?: "null"}"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val dict = ctx.dictionaryVariable()
        val key = ctx.param("key").toText()
        val previous = dict.entries.put(key, ctx.param("value")) ?: Value.Null
        val conversion = ctx.param("conversion").toText()
        if (conversion.isEmpty() || conversion == "none") {
            dict.convTypes.remove(key)
        } else {
            if (conversion !in CONVERSION_TYPES) invalidArgument("Conversion type", "unknown type '$conversion'")
            dict.convTypes[key] = conversion
        }
        ctx.setOutput("dictionary", dict)
        ctx.setOutput("replaced", previous)
        return Port.OK
    }
}

/** Dictionary remove: removes the entry of a key. */
object DictionaryRemoveBlock : BlockDefinition {
    override val typeId = "general.dictionary_remove"
    override val displayName = "Dictionary remove"
    override val description = "Removes the entry with the given key from a dictionary."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(ParamSpec("key", "Key", ParamType.TEXT))
    override val outputs = listOf(DICTIONARY_OUTPUT, OutputSpec("removed", "Value removed", "Value of the removed entry."))

    override suspend fun execute(ctx: BlockContext): Port {
        val dict = ctx.dictionaryVariable()
        val key = ctx.param("key").toText()
        val removed = dict.entries.remove(key) ?: Value.Null
        dict.convTypes.remove(key)
        ctx.setOutput("dictionary", dict)
        ctx.setOutput("removed", removed)
        return Port.OK
    }
}

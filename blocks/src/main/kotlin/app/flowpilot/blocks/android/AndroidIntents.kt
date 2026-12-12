package app.flowpilot.blocks.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelUuid
import androidx.core.content.FileProvider
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.Extra
import app.flowpilot.blocks.ExtraType
import app.flowpilot.blocks.ExtrasCodec
import app.flowpilot.blocks.IntentSpec
import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import java.io.File

/**
 * Builds Android intents from [IntentSpec]s and converts bundles to dictionaries and back
 * (conversion types as in Automate, RESEARCH §24). Used by the App blocks and by the dialog
 * activity that runs App decision.
 */
object AndroidIntents {
    private val FLAGS: Map<String, Int> = buildMap {
        put("clear_task", Intent.FLAG_ACTIVITY_CLEAR_TASK)
        put("clear_top", Intent.FLAG_ACTIVITY_CLEAR_TOP)
        put("exclude_from_recents", Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        put("launch_adjacent", Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        put("multiple_task", Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        put("new_document", Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        put("no_animation", Intent.FLAG_ACTIVITY_NO_ANIMATION)
        put("no_history", Intent.FLAG_ACTIVITY_NO_HISTORY)
        put("reorder_to_front", Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        put("reset_task_if_needed", Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        put("single_top", Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            put("require_default", Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT)
            put("require_non_browser", Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
        }
        put("grant_read_uri", Intent.FLAG_GRANT_READ_URI_PERMISSION)
        put("grant_write_uri", Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        put("grant_persistable_uri", Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        put("grant_prefix_uri", Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        put("include_stopped_packages", Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        put("receiver_foreground", Intent.FLAG_RECEIVER_FOREGROUND)
        put("receiver_registered_only", Intent.FLAG_RECEIVER_REGISTERED_ONLY)
    }

    /** The intent of [spec]; a file path as data URI is shared through FlowPilot's file provider. */
    fun build(context: Context, spec: IntentSpec): Intent {
        val intent = if (spec.launcherOnly) {
            val pkg = spec.packageName!!
            context.packageManager.getLaunchIntentForPackage(pkg)
                ?: throw BlockFailure("The app $pkg has no launcher activity or isn't installed", "ActivityNotFoundException")
        } else {
            Intent().apply {
                spec.action?.let { action = it }
                val uri = spec.dataUri?.let { uri(context, it) }
                when {
                    uri != null && spec.mimeType != null -> setDataAndType(uri, spec.mimeType)
                    uri != null -> data = uri
                    spec.mimeType != null -> type = spec.mimeType
                }
                if (spec.dataUri?.startsWith("/") == true) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                spec.categories.forEach { addCategory(it) }
                when {
                    spec.packageName != null && spec.className != null ->
                        component = ComponentName(spec.packageName, relative(spec.packageName, spec.className))
                    spec.packageName != null -> setPackage(spec.packageName)
                }
            }
        }
        for (flag in spec.flags) intent.addFlags(FLAGS[flag] ?: throw BlockFailure("Unknown flag '$flag'", "IllegalArgumentException"))
        spec.extras?.let { intent.putExtras(bundle(context, ExtrasCodec.encode(it))) }
        return intent
    }

    private fun relative(pkg: String, cls: String) = if (cls.startsWith(".")) pkg + cls else cls

    private fun uri(context: Context, text: String): Uri =
        if (text.startsWith("/")) {
            val file = File(text)
            if (!file.exists()) throw BlockFailure("No such file or directory: $text", "FileNotFoundException")
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } else {
            Uri.parse(text)
        }

    /** A Uri extra: a file path becomes a FileProvider URI (the file may not exist yet, e.g. a camera's output). */
    private fun extraUri(context: Context, text: String): Uri =
        if (text.startsWith("/")) FileProvider.getUriForFile(context, "${context.packageName}.files", File(text)) else Uri.parse(text)

    /** A bundle of typed extras. */
    fun bundle(context: Context, extras: Map<String, Extra>): Bundle = Bundle().apply {
        for ((key, extra) in extras) put(context, this, key, extra)
    }

    /** Launch options (ActivityOptions keys) given as dictionary. */
    fun options(context: Context, dict: Value.Dict?): Bundle? = dict?.let { bundle(context, ExtrasCodec.encode(it)) }

    @Suppress("UNCHECKED_CAST")
    private fun put(context: Context, b: Bundle, key: String, extra: Extra) {
        val v = extra.value
        if (v == null) {
            b.putString(key, null)
            return
        }
        when (extra.type) {
            ExtraType.BOOLEAN -> b.putBoolean(key, v as Boolean)
            ExtraType.BYTE -> b.putByte(key, (v as Long).toByte())
            ExtraType.SHORT -> b.putShort(key, (v as Long).toInt().toShort())
            ExtraType.INT -> b.putInt(key, (v as Long).toInt())
            ExtraType.LONG -> b.putLong(key, v as Long)
            ExtraType.CHAR -> b.putChar(key, v as Char)
            ExtraType.FLOAT -> b.putFloat(key, (v as Double).toFloat())
            ExtraType.DOUBLE -> b.putDouble(key, v as Double)
            ExtraType.STRING -> b.putString(key, v as String)
            ExtraType.CHAR_SEQUENCE -> b.putCharSequence(key, v as String)
            ExtraType.URI -> b.putParcelable(key, extraUri(context, v as String))
            ExtraType.UUID -> b.putParcelable(key, ParcelUuid.fromString(v as String))
            ExtraType.COMPONENT_NAME -> (v as Pair<String, String>).let { b.putParcelable(key, ComponentName(it.first, it.second)) }
            ExtraType.RECT -> (v as IntArray).let { b.putParcelable(key, Rect(it[0], it[1], it[2], it[3])) }
            ExtraType.BUNDLE -> b.putBundle(key, bundle(context, v as Map<String, Extra>))
            ExtraType.INTENT -> b.putParcelable(key, build(context, v as IntentSpec))
            else -> putMultiple(context, b, key, extra.type, v as List<Any?>)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun putMultiple(context: Context, b: Bundle, key: String, type: ExtraType, items: List<Any?>) {
        when (type) {
            ExtraType.BOOLEAN_ARRAY -> b.putBooleanArray(key, items.map { it as Boolean? ?: false }.toBooleanArray())
            ExtraType.BYTE_ARRAY -> b.putByteArray(key, items.map { (it as Long? ?: 0L).toByte() }.toByteArray())
            ExtraType.SHORT_ARRAY -> b.putShortArray(key, items.map { (it as Long? ?: 0L).toInt().toShort() }.toShortArray())
            ExtraType.INT_ARRAY -> b.putIntArray(key, items.map { (it as Long? ?: 0L).toInt() }.toIntArray())
            ExtraType.LONG_ARRAY -> b.putLongArray(key, items.map { it as Long? ?: 0L }.toLongArray())
            ExtraType.CHAR_ARRAY -> b.putCharArray(key, items.map { it as Char? ?: '\u0000' }.toCharArray())
            ExtraType.FLOAT_ARRAY -> b.putFloatArray(key, items.map { (it as Double? ?: 0.0).toFloat() }.toFloatArray())
            ExtraType.DOUBLE_ARRAY -> b.putDoubleArray(key, items.map { it as Double? ?: 0.0 }.toDoubleArray())
            ExtraType.STRING_ARRAY -> b.putStringArray(key, items.map { it as String? }.toTypedArray())
            ExtraType.STRING_LIST -> b.putStringArrayList(key, ArrayList(items.map { it as String? }))
            ExtraType.CHAR_SEQUENCE_ARRAY -> b.putCharSequenceArray(key, items.map { it as CharSequence? }.toTypedArray())
            ExtraType.CHAR_SEQUENCE_LIST -> b.putCharSequenceArrayList(key, ArrayList(items.map { it as CharSequence? }))
            ExtraType.INT_LIST -> b.putIntegerArrayList(key, ArrayList(items.map { (it as Long?)?.toInt() }))
            ExtraType.URI_ARRAY -> b.putParcelableArray(key, items.map { (it as String?)?.let(Uri::parse) }.toTypedArray())
            ExtraType.URI_LIST -> b.putParcelableArrayList(key, ArrayList(items.map { (it as String?)?.let(Uri::parse) }))
            ExtraType.COMPONENT_NAME_ARRAY -> b.putParcelableArray(key, items.map { component(it) }.toTypedArray())
            ExtraType.COMPONENT_NAME_LIST -> b.putParcelableArrayList(key, ArrayList(items.map { component(it) }))
            ExtraType.BUNDLE_ARRAY -> b.putParcelableArray(key, items.map { (it as Map<String, Extra>?)?.let { m -> bundle(context, m) } }.toTypedArray())
            ExtraType.BUNDLE_LIST -> b.putParcelableArrayList(key, ArrayList(items.map { (it as Map<String, Extra>?)?.let { m -> bundle(context, m) } }))
            ExtraType.INTENT_ARRAY -> b.putParcelableArray(key, items.map { (it as IntentSpec?)?.let { s -> build(context, s) } }.toTypedArray())
            ExtraType.INTENT_LIST -> b.putParcelableArrayList(key, ArrayList(items.map { (it as IntentSpec?)?.let { s -> build(context, s) } }))
            else -> throw BlockFailure("Can't put ${type.id} extra \"$key\"", "IllegalArgumentException")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun component(item: Any?) = (item as Pair<String, String>?)?.let { ComponentName(it.first, it.second) }

    /** A bundle as dictionary; entries remember their Android type as conversion type. */
    fun value(bundle: Bundle?): Value {
        if (bundle == null) return Value.Null
        val dict = Value.Dict()
        for (key in bundle.keySet()) {
            @Suppress("DEPRECATION")
            val raw = runCatching { bundle.get(key) }.getOrNull()
            val (value, type) = convert(raw)
            dict.entries[key] = value
            if (type != null) dict.convTypes[key] = type.id
        }
        return dict
    }

    private fun convert(raw: Any?): Pair<Value, ExtraType?> = when (raw) {
        null -> Value.Null to null
        is Boolean -> Value.of(raw) to ExtraType.BOOLEAN
        is Byte -> Value.of(raw.toInt()) to ExtraType.BYTE
        is Short -> Value.of(raw.toInt()) to ExtraType.SHORT
        is Int -> Value.of(raw) to ExtraType.INT
        is Long -> Value.of(raw) to ExtraType.LONG
        is Float -> Value.of(raw.toDouble()) to ExtraType.FLOAT
        is Double -> Value.of(raw) to ExtraType.DOUBLE
        is Char -> Value.Text(raw.toString()) to ExtraType.CHAR
        is String -> Value.Text(raw) to null
        is CharSequence -> Value.Text(raw.toString()) to ExtraType.CHAR_SEQUENCE
        is Uri -> Value.Text(raw.toString()) to ExtraType.URI
        is ParcelUuid -> Value.Text(raw.toString()) to ExtraType.UUID
        is ComponentName -> Value.Text(raw.flattenToString()) to ExtraType.COMPONENT_NAME
        is Rect -> Value.arrayOf(Value.of(raw.left), Value.of(raw.top), Value.of(raw.right), Value.of(raw.bottom)) to ExtraType.RECT
        is Bundle -> value(raw) to ExtraType.BUNDLE
        is Intent -> intentValue(raw) to ExtraType.INTENT
        is BooleanArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it) }) to ExtraType.BOOLEAN_ARRAY
        is ByteArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it.toInt()) }) to ExtraType.BYTE_ARRAY
        is ShortArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it.toInt()) }) to ExtraType.SHORT_ARRAY
        is IntArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it) }) to ExtraType.INT_ARRAY
        is LongArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it) }) to ExtraType.LONG_ARRAY
        is FloatArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it.toDouble()) }) to ExtraType.FLOAT_ARRAY
        is DoubleArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.of(it) }) to ExtraType.DOUBLE_ARRAY
        is CharArray -> Value.Arr(raw.mapTo(ArrayList()) { Value.Text(it.toString()) }) to ExtraType.CHAR_ARRAY
        is Array<*> -> Value.Arr(raw.mapTo(ArrayList()) { convert(it).first }) to arrayType(raw.toList(), multiple = true)
        is List<*> -> Value.Arr(raw.mapTo(ArrayList()) { convert(it).first }) to arrayType(raw, multiple = false)
        else -> Value.Text(raw.toString()) to null
    }

    /** Array/list conversion type from the item types (String arrays are the default and get none). */
    private fun arrayType(items: List<Any?>, multiple: Boolean): ExtraType? {
        val first = items.firstOrNull { it != null } ?: return if (multiple) null else ExtraType.STRING_LIST
        return when (first) {
            is String -> if (multiple) null else ExtraType.STRING_LIST
            is CharSequence -> if (multiple) ExtraType.CHAR_SEQUENCE_ARRAY else ExtraType.CHAR_SEQUENCE_LIST
            is Int -> ExtraType.INT_LIST
            is Uri -> if (multiple) ExtraType.URI_ARRAY else ExtraType.URI_LIST
            is ComponentName -> if (multiple) ExtraType.COMPONENT_NAME_ARRAY else ExtraType.COMPONENT_NAME_LIST
            is Bundle -> if (multiple) ExtraType.BUNDLE_ARRAY else ExtraType.BUNDLE_LIST
            is Intent -> if (multiple) ExtraType.INTENT_ARRAY else ExtraType.INTENT_LIST
            else -> null
        }
    }

    /** An intent as dictionary with the keys [ExtrasCodec.intent] reads. */
    fun intentValue(intent: Intent): Value {
        val dict = Value.Dict()
        fun put(key: String, value: String?) {
            if (value != null) dict.entries[key] = Value.Text(value)
        }
        put("package", intent.component?.packageName ?: intent.`package`)
        put("class", intent.component?.className)
        put("action", intent.action)
        put("uri", intent.dataString)
        put("type", intent.type)
        intent.categories?.let { c -> dict.entries["categories"] = Value.Arr(c.mapTo(ArrayList()) { Value.Text(it) }) }
        intent.extras?.let { dict.entries["extras"] = value(it) }
        return dict
    }

    /** Answer of App decision from an activity result. */
    fun result(code: Int, data: Intent?): DialogResult.ActivityResult =
        DialogResult.ActivityResult(code, data?.dataString, data?.extras?.let { runCatching { value(it) }.getOrNull() })
}

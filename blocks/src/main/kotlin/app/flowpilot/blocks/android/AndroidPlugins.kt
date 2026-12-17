package app.flowpilot.blocks.android

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.PluginAnswer
import app.flowpilot.blocks.PluginConfig
import app.flowpilot.blocks.PluginHost
import app.flowpilot.blocks.PluginInfo
import app.flowpilot.blocks.PluginKind
import app.flowpilot.blocks.PluginRequest
import app.flowpilot.blocks.PluginState
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The Locale plug-in protocol with Tasker's extensions (RESEARCH §53): edit activities, FIRE_SETTING,
 * QUERY_CONDITION (ordered broadcast), REQUEST_QUERY, variables and event pass-through data.
 */
class AndroidPluginHost(context: Context) : PluginHost {
    private val context = context.applicationContext

    override fun plugins(kind: PluginKind): List<PluginInfo> {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(editAction(kind)), 0).mapNotNull { info ->
            val activity = info.activityInfo ?: return@mapNotNull null
            if (activity.packageName == context.packageName) return@mapNotNull null
            PluginInfo(activity.packageName, activity.name, info.loadLabel(pm)?.toString() ?: activity.name)
        }
    }

    override fun editIntent(kind: PluginKind, plugin: PluginInfo): Any = Intent(editAction(kind))
        .setComponent(ComponentName(plugin.packageName, plugin.editClass))
        .putExtra(EXTRA_BREADCRUMB, "FlowPilot")
        .putExtra(EXTRA_HOST_CAPABILITIES, HOST_CAPABILITIES)

    override fun editResult(data: Any?): PluginConfig? {
        val intent = data as? Intent ?: return null
        val bundle = intent.getBundleExtra(EXTRA_BUNDLE) ?: return null
        return PluginConfig(PluginBundles.toJson(bundle).toString(), intent.getStringExtra(EXTRA_BLURB))
    }

    private fun receiver(packageName: String, action: String): ComponentName {
        val found = context.packageManager.queryBroadcastReceivers(Intent(action).setPackage(packageName), 0).firstOrNull()
            ?: throw BlockFailure("The plug-in $packageName has no receiver for ${action.substringAfterLast('.')}", "ActivityNotFoundException")
        return ComponentName(found.activityInfo.packageName, found.activityInfo.name)
    }

    override suspend fun fire(packageName: String, bundle: String, replace: (String) -> String) {
        val extras = PluginBundles.fromJson(Json.parseToJsonElement(bundle).jsonObject, replaceIn(bundle, replace))
        val intent = Intent(ACTION_FIRE_SETTING)
            .setComponent(receiver(packageName, ACTION_FIRE_SETTING))
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra(EXTRA_BUNDLE, extras)
        context.sendBroadcast(intent)
    }

    override suspend fun query(packageName: String, bundle: String, replace: (String) -> String, passThrough: Any?): PluginAnswer {
        val extras = PluginBundles.fromJson(Json.parseToJsonElement(bundle).jsonObject, replaceIn(bundle, replace))
        val intent = Intent(ACTION_QUERY_CONDITION)
            .setComponent(receiver(packageName, ACTION_QUERY_CONDITION))
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra(EXTRA_BUNDLE, extras)
        (passThrough as? Bundle)?.let { intent.putExtra(EXTRA_PASS_THROUGH, it) }
        val done = CompletableDeferred<Pair<Int, Bundle?>>()
        val result = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                done.complete(resultCode to getResultExtras(false))
            }
        }
        context.sendOrderedBroadcast(intent, null, result, null, RESULT_UNKNOWN, null, null)
        // the Locale API gives plug-ins 10 s to answer
        val (code, resultExtras) = withTimeoutOrNull(10_000) { done.await() } ?: (RESULT_UNKNOWN to null)
        val state = when (code) {
            RESULT_SATISFIED -> PluginState.SATISFIED
            RESULT_UNSATISFIED -> PluginState.UNSATISFIED
            else -> PluginState.UNKNOWN
        }
        val variables = resultExtras?.getBundle(EXTRA_VARIABLES)?.let { vars ->
            vars.keySet().associate { key -> key.removePrefix("%") to (vars.get(key)?.toString() ?: "") }
        }.orEmpty()
        return PluginAnswer(state, variables)
    }

    override fun requests(): Flow<PluginRequest> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(PluginRequest(intent.getStringExtra(EXTRA_ACTIVITY), intent.getBundleExtra(EXTRA_PASS_THROUGH)))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_REQUEST_QUERY), ContextCompat.RECEIVER_EXPORTED)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }

    /** Only the keys Tasker's VARIABLE_REPLACE_KEYS names get replaced; without that list all texts ⚠. */
    private fun replaceIn(bundle: String, replace: (String) -> String): (String, String) -> String {
        val keys = runCatching {
            Json.parseToJsonElement(bundle).jsonObject[EXTRA_REPLACE_KEYS]?.jsonObject?.get("v")?.jsonPrimitive?.content
        }.getOrNull()?.split(' ')?.filter { it.isNotEmpty() }?.toSet()
        return { key, text -> if (keys == null || key in keys) replace(text) else text }
    }

    private fun editAction(kind: PluginKind) = when (kind) {
        PluginKind.SETTING -> ACTION_EDIT_SETTING
        PluginKind.CONDITION -> ACTION_EDIT_CONDITION
        PluginKind.EVENT -> ACTION_EDIT_EVENT
    }

    companion object {
        const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
        const val ACTION_EDIT_CONDITION = "com.twofortyfouram.locale.intent.action.EDIT_CONDITION"
        const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
        const val ACTION_QUERY_CONDITION = "com.twofortyfouram.locale.intent.action.QUERY_CONDITION"
        const val ACTION_REQUEST_QUERY = "com.twofortyfouram.locale.intent.action.REQUEST_QUERY"
        const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
        const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
        const val EXTRA_BREADCRUMB = "com.twofortyfouram.locale.intent.extra.BREADCRUMB"
        const val EXTRA_ACTIVITY = "com.twofortyfouram.locale.intent.extra.ACTIVITY"
        const val RESULT_SATISFIED = 16
        const val RESULT_UNSATISFIED = 17
        const val RESULT_UNKNOWN = 18

        // Tasker extensions (RESEARCH §53, constants not verified against the plug-in library ⚠)
        const val ACTION_EDIT_EVENT = "net.dinglisch.android.tasker.ACTION_EDIT_EVENT"
        const val EXTRA_VARIABLES = "net.dinglisch.android.tasker.extras.VARIABLES"
        const val EXTRA_PASS_THROUGH = "net.dinglisch.android.tasker.extras.PASS_THROUGH_DATA"
        const val EXTRA_REPLACE_KEYS = "net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS"
        const val EXTRA_HOST_CAPABILITIES = "net.dinglisch.android.tasker.extras.HOST_CAPABILITIES"

        /** Condition return variables, setting variable replacement, request-query pass-through. */
        const val HOST_CAPABILITIES = 2 or 8 or 64
    }
}

/**
 * Plug-in bundles stored in flows as typed JSON: {"key": {"t": "s", "v": "text"}}, so they keep
 * their Android types without platform Parcel data (which changes between Android versions).
 */
object PluginBundles {
    fun toJson(bundle: Bundle): JsonObject = buildJsonObject {
        for (key in bundle.keySet()) {
            @Suppress("DEPRECATION")
            val value = bundle.get(key)
            val typed = typed(value) ?: continue
            put(key, typed)
        }
    }

    private fun typed(value: Any?): JsonObject? = when (value) {
        null -> buildJsonObject { put("t", "null") }
        is String -> buildJsonObject { put("t", "s"); put("v", value) }
        is Int -> buildJsonObject { put("t", "i"); put("v", value) }
        is Long -> buildJsonObject { put("t", "l"); put("v", value) }
        is Boolean -> buildJsonObject { put("t", "b"); put("v", value) }
        is Double -> buildJsonObject { put("t", "d"); put("v", value) }
        is Float -> buildJsonObject { put("t", "f"); put("v", value) }
        is Bundle -> buildJsonObject { put("t", "bundle"); put("v", toJson(value)) }
        is Array<*> -> if (value.all { it is String? }) {
            buildJsonObject { put("t", "s[]"); put("v", buildJsonArray { value.forEach { add(JsonPrimitive(it as String?)) } }) }
        } else {
            null
        }
        is IntArray -> buildJsonObject { put("t", "i[]"); put("v", buildJsonArray { value.forEach { add(JsonPrimitive(it)) } }) }
        is LongArray -> buildJsonObject { put("t", "l[]"); put("v", buildJsonArray { value.forEach { add(JsonPrimitive(it)) } }) }
        is ArrayList<*> -> if (value.all { it is String? }) {
            buildJsonObject { put("t", "s+"); put("v", buildJsonArray { value.forEach { add(JsonPrimitive(it as String?)) } }) }
        } else {
            null
        }
        is CharSequence -> buildJsonObject { put("t", "s"); put("v", value.toString()) }
        else -> null
    }

    /** The bundle again; texts go through [replace] with their key. */
    fun fromJson(json: JsonObject, replace: (String, String) -> String = { _, t -> t }): Bundle = Bundle().apply {
        for ((key, element) in json) {
            val item = element as? JsonObject ?: continue
            val v = item["v"]
            when (item["t"]?.jsonPrimitive?.content) {
                "null" -> putString(key, null)
                "s" -> putString(key, replace(key, v!!.jsonPrimitive.content))
                "i" -> putInt(key, v!!.jsonPrimitive.content.toInt())
                "l" -> putLong(key, v!!.jsonPrimitive.content.toLong())
                "b" -> putBoolean(key, v!!.jsonPrimitive.content.toBoolean())
                "d" -> putDouble(key, v!!.jsonPrimitive.content.toDouble())
                "f" -> putFloat(key, v!!.jsonPrimitive.content.toFloat())
                "bundle" -> putBundle(key, fromJson(v!!.jsonObject, replace))
                "s[]" -> putStringArray(key, (v as JsonArray).map { it.jsonPrimitive.contentOrNull()?.let { s -> replace(key, s) } }.toTypedArray())
                "i[]" -> putIntArray(key, (v as JsonArray).map { it.jsonPrimitive.content.toInt() }.toIntArray())
                "l[]" -> putLongArray(key, (v as JsonArray).map { it.jsonPrimitive.content.toLong() }.toLongArray())
                "s+" -> putStringArrayList(key, ArrayList((v as JsonArray).map { it.jsonPrimitive.contentOrNull()?.let { s -> replace(key, s) } }))
            }
        }
    }

    private fun JsonPrimitive.contentOrNull(): String? = if (this is kotlinx.serialization.json.JsonNull) null else content
}

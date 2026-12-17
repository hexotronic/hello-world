package app.flowpilot.blocks.android

import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import app.flowpilot.blocks.AppCategory
import app.flowpilot.blocks.AppEntry
import app.flowpilot.blocks.AppFlag
import app.flowpilot.blocks.AppHost
import app.flowpilot.blocks.AppInfo
import app.flowpilot.blocks.AppState
import app.flowpilot.blocks.BroadcastFilter
import app.flowpilot.blocks.BroadcastResult
import app.flowpilot.blocks.ComponentEntry
import app.flowpilot.blocks.ComponentKind
import app.flowpilot.blocks.ForegroundApp
import app.flowpilot.blocks.IntentSpec
import app.flowpilot.blocks.ReceivedBroadcast
import app.flowpilot.blocks.UsageInterval
import app.flowpilot.blocks.UsageRecord
import app.flowpilot.blocks.UsageStatistic
import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import java.util.UUID

/** Apps through PackageManager, ActivityManager, broadcasts and UsageStatsManager (RESEARCH §24). */
class AndroidAppHost(context: Context) : AppHost {
    private val context = context.applicationContext
    private val pm get() = context.packageManager
    private val main = Handler(Looper.getMainLooper())

    /** Last foreground activity found in the usage events, and up to when the events were read. */
    private var lastForeground: ForegroundApp? = null
    private var foregroundReadUntil = 0L

    override fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun label(info: ApplicationInfo): String = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName)

    override fun appInfo(packageName: String): AppInfo? {
        val info = try {
            pm.getPackageInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val app = info.applicationInfo ?: return null
        if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) return null
        val stats = runCatching {
            context.getSystemService(StorageStatsManager::class.java)
                .queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle())
        }.getOrNull()
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return AppInfo(
            packageName = packageName,
            label = label(app),
            versionCode = versionCode,
            versionName = info.versionName,
            cacheSize = stats?.cacheBytes,
            dataSize = stats?.let { it.dataBytes - it.cacheBytes },
            codeSize = stats?.appBytes,
            apkPaths = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty().toList(),
        )
    }

    override fun packageChanges(): Flow<String> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                intent.data?.schemeSpecificPart?.let { trySend(it) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override fun apps(): List<AppEntry> {
        val launchable = launcherActivities().mapTo(HashSet()) { it.packageName }
        @Suppress("DEPRECATION")
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        return pm.getInstalledApplications(flags).map { app ->
            val f = app.flags
            AppEntry(
                packageName = app.packageName,
                label = label(app),
                flags = buildSet {
                    if (f and ApplicationInfo.FLAG_SYSTEM != 0) add(AppFlag.SYSTEM)
                    if (f and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0) add(AppFlag.UPDATED_SYSTEM)
                    if (f and ApplicationInfo.FLAG_INSTALLED == 0) add(AppFlag.DATA_ONLY)
                    if (f and ApplicationInfo.FLAG_DEBUGGABLE != 0) add(AppFlag.DEBUGGABLE)
                    if (f and ApplicationInfo.FLAG_STOPPED != 0) add(AppFlag.STOPPED)
                    if (f and ApplicationInfo.FLAG_SUSPENDED != 0) add(AppFlag.SUSPENDED)
                    if (f and ApplicationInfo.FLAG_PERSISTENT != 0) add(AppFlag.PERSISTENT)
                    if (f and ApplicationInfo.FLAG_EXTERNAL_STORAGE != 0) add(AppFlag.EXTERNAL_STORAGE)
                    if (app.packageName in launchable) add(AppFlag.LAUNCHABLE)
                },
                state = state(app.packageName),
                category = category(app.category),
            )
        }
    }

    private fun state(packageName: String): AppState =
        when (runCatching { pm.getApplicationEnabledSetting(packageName) }.getOrNull()) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> AppState.ENABLED
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> AppState.DISABLED
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> AppState.DISABLED_USER
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> AppState.DISABLED_UNTIL_USED
            else -> AppState.DEFAULT
        }

    private fun category(code: Int): AppCategory? = when (code) {
        ApplicationInfo.CATEGORY_AUDIO -> AppCategory.AUDIO
        ApplicationInfo.CATEGORY_GAME -> AppCategory.GAME
        ApplicationInfo.CATEGORY_IMAGE -> AppCategory.IMAGE
        ApplicationInfo.CATEGORY_MAPS -> AppCategory.MAPS
        ApplicationInfo.CATEGORY_NEWS -> AppCategory.NEWS
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppCategory.PRODUCTIVITY
        ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.SOCIAL
        ApplicationInfo.CATEGORY_VIDEO -> AppCategory.VIDEO
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && code == ApplicationInfo.CATEGORY_ACCESSIBILITY) {
            AppCategory.ACCESSIBILITY
        } else {
            null
        }
    }

    override fun launcherActivities(): List<ComponentEntry> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).mapNotNull(::entry)

    private fun entry(info: ResolveInfo): ComponentEntry? {
        val component = info.activityInfo ?: info.serviceInfo ?: return null
        val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(component.name)
        return ComponentEntry(component.packageName, component.name, label)
    }

    override fun startActivity(spec: IntentSpec, options: Value.Dict?, chooser: Boolean) {
        var intent = AndroidIntents.build(context, spec)
        if (chooser && intent.component == null) intent = Intent.createChooser(intent, null)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val bundle: Bundle? = AndroidIntents.options(context, options)
        try {
            context.startActivity(intent, bundle)
        } catch (_: ActivityNotFoundException) {
            throw BlockFailure("No activity found to handle ${describe(spec)}", "ActivityNotFoundException")
        } catch (e: SecurityException) {
            throw BlockFailure("Not allowed to start ${describe(spec)}: ${e.message}", "SecurityException", e)
        }
    }

    override fun startService(spec: IntentSpec, foreground: Boolean) {
        val intent = AndroidIntents.build(context, spec)
        val started = try {
            if (foreground) context.startForegroundService(intent) else context.startService(intent)
        } catch (e: SecurityException) {
            throw BlockFailure("Not allowed to start ${describe(spec)}: ${e.message}", "SecurityException", e)
        } catch (e: IllegalStateException) {
            throw BlockFailure("Android refused to start ${describe(spec)}: ${e.message}", "IllegalStateException", e)
        }
        if (started == null) throw BlockFailure("No service found for ${describe(spec)}", "ServiceNotFoundException")
    }

    override fun sendBroadcast(spec: IntentSpec) {
        try {
            context.sendBroadcast(AndroidIntents.build(context, spec))
        } catch (e: SecurityException) {
            throw BlockFailure("Not allowed to send ${describe(spec)}: ${e.message}", "SecurityException", e)
        }
    }

    override suspend fun sendOrderedBroadcast(spec: IntentSpec): BroadcastResult {
        val done = CompletableDeferred<BroadcastResult>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                done.complete(BroadcastResult(resultCode, resultData, AndroidIntents.value(getResultExtras(false))))
            }
        }
        try {
            // ⚠ initial result "cancelled": YES only if a receiver answered OK
            context.sendOrderedBroadcast(AndroidIntents.build(context, spec), null, receiver, main, Activity.RESULT_CANCELED, null, null)
        } catch (e: SecurityException) {
            throw BlockFailure("Not allowed to send ${describe(spec)}: ${e.message}", "SecurityException", e)
        }
        return done.await()
    }

    override suspend fun awaitBroadcast(filter: BroadcastFilter, sticky: Boolean): ReceivedBroadcast {
        val done = CompletableDeferred<ReceivedBroadcast>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (!isInitialStickyBroadcast || sticky) done.complete(received(intent))
            }
        }
        val intentFilter = IntentFilter().apply {
            filter.action?.let { addAction(it) }
            filter.categories.forEach { addCategory(it) }
            filter.scheme?.let { addDataScheme(it) }
            filter.authority?.let { addDataAuthority(it.substringBefore(':'), it.substringAfter(':', "").ifEmpty { null }) }
            filter.path?.let { addDataPath(it, PatternMatcher.PATTERN_SIMPLE_GLOB) }
            filter.mimeType?.let {
                try {
                    addDataType(it)
                } catch (_: IntentFilter.MalformedMimeTypeException) {
                    throw BlockFailure("Invalid MIME type '$it'", "IllegalArgumentException")
                }
            }
        }
        if (filter.action == null) throw BlockFailure("Action must be set", "IllegalArgumentException")
        ContextCompat.registerReceiver(context, receiver, intentFilter, null, main, ContextCompat.RECEIVER_EXPORTED)
        try {
            return done.await()
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun received(intent: Intent) = ReceivedBroadcast(
        action = intent.action,
        uri = intent.dataString,
        mimeType = intent.type,
        categories = intent.categories?.toList().orEmpty(),
        extras = runCatching { AndroidIntents.value(intent.extras) }.getOrNull(),
    )

    override fun resolve(kind: ComponentKind, spec: IntentSpec): List<ComponentEntry> {
        val intent = AndroidIntents.build(context, spec)
        val found = when (kind) {
            ComponentKind.ACTIVITY -> pm.queryIntentActivities(intent, 0)
            ComponentKind.RECEIVER -> pm.queryBroadcastReceivers(intent, 0)
            ComponentKind.SERVICE -> pm.queryIntentServices(intent, 0)
        }
        return found.mapNotNull { info ->
            if (kind == ComponentKind.RECEIVER) {
                val r = info.activityInfo ?: return@mapNotNull null
                ComponentEntry(r.packageName, r.name, runCatching { info.loadLabel(pm).toString() }.getOrDefault(r.name))
            } else {
                entry(info)
            }
        }
    }

    override fun preferredActivity(spec: IntentSpec): ComponentEntry? {
        val info = pm.resolveActivity(AndroidIntents.build(context, spec), PackageManager.MATCH_DEFAULT_ONLY) ?: return null
        val entry = entry(info) ?: return null
        // without a default Android resolves to its chooser ("resolver") activity
        if (entry.packageName in RESOLVER_PACKAGES || entry.className.endsWith("ResolverActivity")) return null
        return entry
    }

    override fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun requireUsageAccess() {
        if (!hasUsageAccess()) throw BlockFailure("Missing privilege \"usage access\" (Settings → Privileges)", "SecurityException")
    }

    @Synchronized
    override fun foreground(): ForegroundApp? {
        requireUsageAccess()
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        // read only the events since the last call; the first time the last day
        val from = if (foregroundReadUntil == 0L || now - foregroundReadUntil > DAY) now - DAY else foregroundReadUntil - OVERLAP
        val events = usage.queryEvents(from, now)
        val event = UsageEvents.Event()
        var latest: ForegroundApp? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == RESUMED) latest = ForegroundApp(event.packageName, event.className)
        }
        if (latest != null) lastForeground = latest
        foregroundReadUntil = now
        return lastForeground
    }

    /** ⚠ Polls the usage events every second; Android has no broadcast for the foreground app. */
    override fun foregroundChanges(): Flow<Unit> = flow {
        while (true) {
            delay(POLL_MILLIS)
            emit(Unit)
        }
    }

    override fun usage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: UsageStatistic): List<UsageRecord> {
        requireUsageAccess()
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val code = when (interval) {
            UsageInterval.BEST -> UsageStatsManager.INTERVAL_BEST
            UsageInterval.DAILY -> UsageStatsManager.INTERVAL_DAILY
            UsageInterval.WEEKLY -> UsageStatsManager.INTERVAL_WEEKLY
            UsageInterval.MONTHLY -> UsageStatsManager.INTERVAL_MONTHLY
            UsageInterval.YEARLY -> UsageStatsManager.INTERVAL_YEARLY
        }
        if (statistic != UsageStatistic.FOREGROUND && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw BlockFailure("Statistic ${statistic.label} needs Android 10", "UnsupportedOperationException")
        }
        return usage.queryUsageStats(code, beginMillis, endMillis).orEmpty().map { s ->
            val (total, last) = when {
                statistic == UsageStatistic.VISIBLE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    s.totalTimeVisible to s.lastTimeVisible
                statistic == UsageStatistic.FOREGROUND_SERVICE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    s.totalTimeForegroundServiceUsed to s.lastTimeForegroundServiceUsed
                else -> s.totalTimeInForeground to s.lastTimeUsed
            }
            UsageRecord(s.packageName, total, last, s.firstTimeStamp, s.lastTimeStamp)
        }
    }

    override fun killBackground(packageName: String): Boolean = try {
        context.getSystemService(ActivityManager::class.java).killBackgroundProcesses(packageName)
        true
    } catch (_: SecurityException) {
        false
    }

    override fun pinShortcut(label: String?, icon: String?, spec: IntentSpec): String? {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return null
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return null
        val id = UUID.randomUUID().toString()
        val ok = try {
            ShortcutManagerCompat.requestPinShortcut(context, shortcut(id, label, icon, spec), null)
        } catch (e: IllegalArgumentException) {
            throw BlockFailure("Can't install the shortcut: ${e.message}", "IllegalArgumentException", e)
        } catch (e: IllegalStateException) {
            // Android refuses pin requests from the background on some versions
            return null
        }
        return if (ok) id else null
    }

    override fun updateShortcut(id: String, label: String?, icon: String?, spec: IntentSpec): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) throw BlockFailure("App shortcut update needs Android 8", "UnsupportedOperationException")
        val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
        val existing = pinned.firstOrNull { it.id == id } ?: return false
        if (!existing.isEnabled) return false
        return try {
            ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut(id, label, icon, spec)))
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun startShortcut(shortcut: String) {
        val intent = if (shortcut.startsWith("intent:") || shortcut.contains("#Intent;")) {
            try {
                Intent.parseUri(shortcut, Intent.URI_INTENT_SCHEME)
            } catch (e: java.net.URISyntaxException) {
                throw BlockFailure("Invalid shortcut intent URI: ${e.message}", "URISyntaxException", e)
            }
        } else {
            ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_DYNAMIC)
                .firstOrNull { it.id == shortcut }?.intent
                ?: throw BlockFailure("No shortcut $shortcut of FlowPilot", "IllegalArgumentException")
        }
        // a parsed intent may not grant FlowPilot's URI permissions to the target (App decision)
        intent.selector = null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            throw BlockFailure("No activity found for the shortcut", "ActivityNotFoundException")
        } catch (e: SecurityException) {
            throw BlockFailure("Not allowed to start the shortcut: ${e.message}", "SecurityException", e)
        }
    }

    /** The shortcut of an intent; label and icon from the resolved activity unless given. */
    private fun shortcut(id: String, label: String?, icon: String?, spec: IntentSpec): ShortcutInfoCompat {
        val intent = AndroidIntents.build(context, spec)
        // shortcuts need an action (App decision: MAIN when none is given)
        if (intent.action == null) intent.action = Intent.ACTION_MAIN
        val pm = context.packageManager
        val resolved = runCatching { pm.resolveActivity(intent, 0) }.getOrNull()
        val name = label ?: resolved?.loadLabel(pm)?.toString() ?: spec.packageName ?: "Shortcut"
        val image = if (icon != null) {
            IconCompat.createWithBitmap(AndroidExtraUiHost.loadIcon(context, icon, 192))
        } else {
            resolved?.loadIcon(pm)?.let { IconCompat.createWithBitmap(it.toBitmap(192, 192)) }
        }
        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(name)
            .setIntent(intent)
            .apply { image?.let { setIcon(it) } }
            .build()
    }

    private fun describe(spec: IntentSpec): String =
        listOfNotNull(spec.action, spec.dataUri, spec.packageName?.let { p -> spec.className?.let { "$p/$it" } ?: p })
            .joinToString(" ").ifEmpty { "the intent" }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val OVERLAP = 2_000L
        const val POLL_MILLIS = 1_000L

        @Suppress("DEPRECATION")
        val RESUMED = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            UsageEvents.Event.MOVE_TO_FOREGROUND
        }

        val RESOLVER_PACKAGES = setOf("android", "com.android.intentresolver", "com.google.android.intentresolver")
    }
}

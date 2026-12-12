package app.flowpilot.blocks.android

import android.app.NotificationManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.InputMethodEntry
import app.flowpilot.blocks.NotificationPolicy
import app.flowpilot.blocks.ShellHosts
import app.flowpilot.blocks.SystemProfile
import app.flowpilot.blocks.SystemSettingsHost
import app.flowpilot.blocks.SystemSettingsHosts
import app.flowpilot.blocks.WallpaperColorInfo
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/** [SystemSettingsHost] on Android (RESEARCH §33). */
class AndroidSystemSettingsHost(private val context: Context) : SystemSettingsHost {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    private fun broadcasts(vararg actions: String): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun requirePolicyAccess() {
        if (!notifications.isNotificationPolicyAccessGranted) {
            throw BlockFailure("Missing privilege \"access Do Not Disturb\"", "SecurityException")
        }
    }

    // ------------------------------------------------------------ Do Not Disturb

    override fun interruptionFilter(): Int = notifications.currentInterruptionFilter
        .takeIf { it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN } ?: NotificationManager.INTERRUPTION_FILTER_ALL

    override fun setInterruptionFilter(filter: Int) {
        requirePolicyAccess()
        try {
            notifications.setInterruptionFilter(filter)
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Interruptions can't be changed", "SecurityException", e)
        }
    }

    override fun interruptionChanges(): Flow<Unit> = broadcasts(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)

    override fun notificationPolicy(): NotificationPolicy {
        val policy = try {
            notifications.notificationPolicy
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Notification policy can't be read", "SecurityException", e)
        }
        return NotificationPolicy(
            categories = policy.priorityCategories,
            callSenders = policy.priorityCallSenders,
            messageSenders = policy.priorityMessageSenders,
            conversationSenders = if (Build.VERSION.SDK_INT >= 30) policy.priorityConversationSenders else 0,
            suppressedEffects = policy.suppressedVisualEffects.coerceAtLeast(0),
        )
    }

    override fun setNotificationPolicy(policy: NotificationPolicy) {
        requirePolicyAccess()
        val categories = if (Build.VERSION.SDK_INT >= 30) {
            policy.categories
        } else if (Build.VERSION.SDK_INT >= 28) {
            policy.categories and 0xFF
        } else {
            policy.categories and 0x1F
        }
        val native = if (Build.VERSION.SDK_INT >= 30) {
            NotificationManager.Policy(
                categories, policy.callSenders, policy.messageSenders, policy.suppressedEffects,
                policy.conversationSenders.takeIf { it in 1..3 } ?: NotificationManager.Policy.CONVERSATION_SENDERS_NONE,
            )
        } else {
            NotificationManager.Policy(categories, policy.callSenders, policy.messageSenders, policy.suppressedEffects)
        }
        try {
            notifications.notificationPolicy = native
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Notification policy can't be changed", "SecurityException", e)
        }
    }

    override fun policyChanges(): Flow<Unit> = broadcasts(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED)

    // ------------------------------------------------------------ Ringtones

    override fun ringtone(type: Int): String? = RingtoneManager.getActualDefaultRingtoneUri(context, type)?.toString()

    override fun setRingtone(type: Int, uri: String?) {
        if (!Settings.System.canWrite(context)) {
            throw BlockFailure("Missing privilege \"modify system settings\"", "SecurityException")
        }
        try {
            RingtoneManager.setActualDefaultRingtoneUri(context, type, uri?.let(Uri::parse))
        } catch (e: RuntimeException) {
            throw BlockFailure(e.message ?: "Ringtone can't be set", e.javaClass.simpleName, e)
        }
    }

    // ------------------------------------------------------------ Input methods

    override fun inputMethods(enabledOnly: Boolean, subtypes: Boolean): List<InputMethodEntry> {
        val imm = context.getSystemService(InputMethodManager::class.java)
        val pm = context.packageManager
        val methods = if (enabledOnly) imm.enabledInputMethodList else imm.inputMethodList
        return methods.flatMap { imi: InputMethodInfo ->
            val label = imi.loadLabel(pm).toString()
            val list: List<InputMethodSubtype> = when {
                !subtypes -> emptyList()
                enabledOnly -> imm.getEnabledInputMethodSubtypeList(imi, true)
                else -> (0 until imi.subtypeCount).map(imi::getSubtypeAt)
            }.filterNot { it.isAuxiliary }
            if (list.isEmpty()) {
                listOf(InputMethodEntry(imi.id, label, null, null))
            } else {
                list.map { subtype ->
                    @Suppress("DEPRECATION")
                    val name = subtype.getDisplayName(context, imi.packageName, imi.serviceInfo.applicationInfo).toString()
                    InputMethodEntry(imi.id, label, subtype.hashCode(), name.ifBlank { null })
                }
            }
        }
    }

    // ------------------------------------------------------------ Language, properties

    override fun language(): String = Resources.getSystem().configuration.locales.get(0).toLanguageTag()

    override fun languageChanges(): Flow<Unit> = broadcasts(Intent.ACTION_LOCALE_CHANGED)

    override suspend fun systemProperty(name: String): String? = withContext(Dispatchers.IO) {
        val process = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
        try {
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(5, TimeUnit.SECONDS)) throw BlockFailure("getprop timed out", "IllegalStateException")
            output.trimEnd('\n', '\r').ifEmpty { null }
        } finally {
            process.destroy()
        }
    }

    // ------------------------------------------------------------ Wallpaper

    private val wallpapers: WallpaperManager get() = WallpaperManager.getInstance(context)

    private fun which(lock: Boolean) = if (lock) WallpaperManager.FLAG_LOCK else WallpaperManager.FLAG_SYSTEM

    override fun wallpaperColors(lock: Boolean): WallpaperColorInfo? {
        if (Build.VERSION.SDK_INT < 27) throw BlockFailure("Wallpaper colors need Android 8.1", "UnsupportedOperationException")
        val colors: WallpaperColors = try {
            // No own lock screen wallpaper: the lock screen shows the system one.
            wallpapers.getWallpaperColors(which(lock)) ?: (if (lock) wallpapers.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) else null)
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Wallpaper colors can't be read", "SecurityException", e)
        } ?: return null
        val primary = colors.primaryColor
        fun components(color: android.graphics.Color?): List<Double>? =
            color?.components?.take(color.model.componentCount)?.map { it.toDouble() }
        return WallpaperColorInfo(
            model = primary.model.name,
            primary = components(primary).orEmpty(),
            secondary = components(colors.secondaryColor),
            tertiary = components(colors.tertiaryColor),
        )
    }

    override fun wallpaperColorChanges(): Flow<Unit> {
        if (Build.VERSION.SDK_INT < 27) return emptyFlow()
        return callbackFlow {
            val listener = WallpaperManager.OnColorsChangedListener { _, _ -> trySend(Unit) }
            wallpapers.addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
            awaitClose { wallpapers.removeOnColorsChangedListener(listener) }
        }
    }

    override suspend fun setWallpaperImage(uri: String?, file: File?, lock: Boolean) = withContext(Dispatchers.IO) {
        val wm = wallpapers
        if (!wm.isWallpaperSupported || !wm.isSetWallpaperAllowed) {
            throw BlockFailure("Wallpaper can't be changed on this device", "UnsupportedOperationException")
        }
        try {
            if (uri == null && file == null) {
                wm.clear(which(lock))
            } else {
                val stream: InputStream = if (file != null) {
                    if (!file.isFile) throw BlockFailure("File not found: ${file.path}", "FileNotFoundException")
                    FileInputStream(file)
                } else {
                    context.contentResolver.openInputStream(Uri.parse(uri))
                        ?: throw BlockFailure("Can't open $uri", "FileNotFoundException")
                }
                stream.use { if (wm.setStream(it, null, true, which(lock)) == 0) throw BlockFailure("Image not usable as wallpaper", "IOException") }
            }
        } catch (e: BlockFailure) {
            throw e
        } catch (e: Exception) {
            throw BlockFailure(e.message ?: "Wallpaper can't be set", e.javaClass.simpleName, e)
        }
    }

    // ------------------------------------------------------------ CyanogenMod / LineageOS profiles

    private fun profileManager(): Any {
        for (name in PROFILE_MANAGERS) {
            val cls = runCatching { Class.forName(name) }.getOrNull() ?: continue
            val manager = runCatching { cls.getMethod("getInstance", Context::class.java).invoke(null, context) }.getOrNull()
            if (manager != null) return manager
        }
        throw BlockFailure("System profiles aren't supported on this device", "UnsupportedOperationException")
    }

    override fun activeProfile(): SystemProfile? {
        val manager = profileManager()
        val profile = try {
            manager.javaClass.getMethod("getActiveProfile").invoke(manager)
        } catch (e: ReflectiveOperationException) {
            throw BlockFailure(e.cause?.message ?: "Active profile can't be read", "IllegalStateException", e)
        } ?: return null
        val uuid = runCatching { profile.javaClass.getMethod("getUuid").invoke(profile) }.getOrNull()?.toString() ?: return null
        val name = runCatching { profile.javaClass.getMethod("getName").invoke(profile) }.getOrNull()?.toString().orEmpty()
        return SystemProfile(uuid, name)
    }

    override fun setActiveProfile(uuid: String) {
        val manager = profileManager()
        try {
            manager.javaClass.getMethod("setActiveProfile", UUID::class.java).invoke(manager, UUID.fromString(uuid))
        } catch (e: ReflectiveOperationException) {
            val cause = e.cause ?: e
            throw BlockFailure(cause.message ?: "Profile can't be activated", cause.javaClass.simpleName, cause)
        }
    }

    override fun profileChanges(): Flow<Unit> = broadcasts(*PROFILE_ACTIONS)

    private companion object {
        val PROFILE_MANAGERS = listOf("lineageos.app.ProfileManager", "cyanogenmod.app.ProfileManager")
        val PROFILE_ACTIONS = arrayOf(
            "lineageos.platform.intent.action.PROFILE_SELECTED",
            "cyanogenmod.platform.intent.action.PROFILE_SELECTED",
        )
    }
}

/** Builds the [SystemSettingsHosts] of the Settings blocks of 0.25.0. */
object AndroidSystemSettingsHosts {
    fun create(context: Context, shells: ShellHosts) = SystemSettingsHosts(AndroidSystemSettingsHost(context), shells)
}

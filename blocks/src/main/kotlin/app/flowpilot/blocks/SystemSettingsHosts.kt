package app.flowpilot.blocks

import kotlinx.coroutines.flow.Flow
import java.io.File

/** Do Not Disturb states of Interruptions; [value] is NotificationManager.INTERRUPTION_FILTER_* (RESEARCH §33). */
enum class InterruptionFilter(val id: String, val label: String, val value: Int) {
    ALL("all", "Always", 1),
    PRIORITY("priority", "Priority only", 2),
    ALARMS("alarms", "Alarms only", 4),
    NONE("none", "Total silence", 3),
    ;

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }
        fun ofValue(value: Int) = entries.firstOrNull { it.value == value }
    }
}

/** NotificationManager.Policy as plain numbers. */
data class NotificationPolicy(
    /** PRIORITY_CATEGORY_* bits. */
    val categories: Int,
    /** PRIORITY_SENDERS_*: 0 any, 1 contacts, 2 starred. */
    val callSenders: Int,
    val messageSenders: Int,
    /** CONVERSATION_SENDERS_*: 1 anyone, 2 important, 3 none; 0 = unknown (before Android 11). */
    val conversationSenders: Int,
    /** SUPPRESSED_EFFECT_* bits. */
    val suppressedEffects: Int,
)

/**
 * The fields of Notification policy get/set. Each reads and writes one aspect of a
 * [NotificationPolicy] as a choice id: "allow"/"deny" for plain categories, the senders for calls
 * and messages, the conversations for conversations.
 */
enum class PolicyField(val id: String, val label: String, val category: Int, val kind: Kind, val minSdk: Int = 23) {
    REMINDERS("reminders", "Reminders", 1, Kind.FLAG),
    EVENTS("events", "Events", 2, Kind.FLAG),
    MESSAGES("messages", "Messages", 4, Kind.SENDERS),
    CALLS("calls", "Calls", 8, Kind.SENDERS),
    REPEAT_CALLERS("repeatCallers", "Repeat callers", 16, Kind.FLAG),
    ALARMS("alarms", "Alarms", 32, Kind.FLAG, 28),
    MEDIA("media", "Media", 64, Kind.FLAG, 28),
    SYSTEM("system", "System", 128, Kind.FLAG, 28),
    CONVERSATIONS("conversations", "Conversations", 256, Kind.CONVERSATIONS, 30),
    ;

    enum class Kind(val choices: List<Pair<String, String>>) {
        FLAG(listOf("allow" to "Allow", "deny" to "Deny")),
        SENDERS(listOf("any" to "From anyone", "contacts" to "From contacts", "starred" to "From starred contacts", "none" to "None")),
        CONVERSATIONS(listOf("any" to "All conversations", "important" to "Important conversations", "none" to "None")),
    }

    /** The choice id of this field in [policy]. */
    fun read(policy: NotificationPolicy): String {
        val on = policy.categories and category != 0
        return when (kind) {
            Kind.FLAG -> if (on) "allow" else "deny"
            Kind.SENDERS -> if (!on) {
                "none"
            } else {
                when (if (this == CALLS) policy.callSenders else policy.messageSenders) {
                    1 -> "contacts"
                    2 -> "starred"
                    else -> "any"
                }
            }
            Kind.CONVERSATIONS -> if (!on) {
                "none"
            } else {
                when (policy.conversationSenders) {
                    2 -> "important"
                    3 -> "none"
                    else -> "any"
                }
            }
        }
    }

    /** [policy] with this field set to choice [id]; null if [id] isn't a choice of the field. */
    fun write(policy: NotificationPolicy, id: String): NotificationPolicy? {
        if (kind.choices.none { it.first == id }) return null
        val on = id != "none" && id != "deny"
        val categories = if (on) policy.categories or category else policy.categories and category.inv()
        return when (kind) {
            Kind.FLAG -> policy.copy(categories = categories)
            Kind.SENDERS -> {
                val senders = when (id) {
                    "contacts" -> 1
                    "starred" -> 2
                    else -> 0
                }
                if (!on) {
                    policy.copy(categories = categories)
                } else if (this == CALLS) {
                    policy.copy(categories = categories, callSenders = senders)
                } else {
                    policy.copy(categories = categories, messageSenders = senders)
                }
            }
            Kind.CONVERSATIONS -> policy.copy(
                categories = categories,
                conversationSenders = when (id) {
                    "important" -> 2
                    "none" -> 3
                    else -> 1
                },
            )
        }
    }
}

/** Effects Do Not Disturb can block; values are NotificationManager.Policy.SUPPRESSED_EFFECT_*. */
object SuppressedEffects {
    val ALL = listOf(
        Triple("full_screen_intent", "Full screen intent", 4),
        Triple("lights", "Notification light", 8),
        Triple("peek", "Pop on screen", 16),
        Triple("status_bar", "Status bar icons", 32),
        Triple("badge", "App icon badges", 64),
        Triple("ambient", "Ambient display", 128),
        Triple("notification_list", "Notification list", 256),
    )
}

/** Default sounds of Ringtone get/set; [value] is RingtoneManager.TYPE_*. */
enum class RingtoneType(val id: String, val label: String, val value: Int) {
    RINGTONE("ringtone", "Ringtone", 1),
    NOTIFICATION("notification", "Notification", 2),
    ALARM("alarm", "Alarm", 4),
}

/** An input method, or one of its subtypes ([subtype] = InputMethodSubtype.hashCode, as Android stores it). */
data class InputMethodEntry(val id: String, val label: String, val subtype: Int?, val subtypeLabel: String?)

/** Colors of a wallpaper; components normalized 0–1 without alpha, null if the color is absent. */
data class WallpaperColorInfo(
    val model: String,
    val primary: List<Double>,
    val secondary: List<Double>?,
    val tertiary: List<Double>?,
)

/** A CyanogenMod / LineageOS system profile. */
data class SystemProfile(val uuid: String, val name: String)

/** Settings of the Settings blocks of 0.25.0 that Android exposes to apps (RESEARCH §33). */
interface SystemSettingsHost {
    fun interruptionFilter(): Int

    /** Needs the "access Do Not Disturb" privilege. */
    fun setInterruptionFilter(filter: Int)

    fun interruptionChanges(): Flow<Unit>

    fun notificationPolicy(): NotificationPolicy

    /** Needs the "access Do Not Disturb" privilege. */
    fun setNotificationPolicy(policy: NotificationPolicy)

    fun policyChanges(): Flow<Unit>

    /** Content URI of the default sound of [type], null for silent. */
    fun ringtone(type: Int): String?

    /** Needs the "modify system settings" privilege; null = silent. */
    fun setRingtone(type: Int, uri: String?)

    fun inputMethods(enabledOnly: Boolean, subtypes: Boolean): List<InputMethodEntry>

    /** System language as IETF language tag, e.g. "de-DE". */
    fun language(): String

    fun languageChanges(): Flow<Unit>

    /** Value of a system property ("getprop"), null if unset or unreadable. */
    suspend fun systemProperty(name: String): String?

    /** Colors of the system (or [lock] screen) wallpaper, null if unknown; Android 8.1+. */
    fun wallpaperColors(lock: Boolean): WallpaperColorInfo?

    fun wallpaperColorChanges(): Flow<Unit>

    /** Sets an image wallpaper from a content/file URI or a file; both null clears it. */
    suspend fun setWallpaperImage(uri: String?, file: File?, lock: Boolean)

    /** The active profile; fails with a BlockFailure if the system has no profiles. */
    fun activeProfile(): SystemProfile?

    fun setActiveProfile(uuid: String)

    fun profileChanges(): Flow<Unit>
}

object SystemSettingsPermissions {
    const val SET_WALLPAPER = "android.permission.SET_WALLPAPER"
}

/** Hosts of the Settings blocks of 0.25.0; [shells] runs the privileged parts. */
data class SystemSettingsHosts(val settings: SystemSettingsHost, val shells: ShellHosts)


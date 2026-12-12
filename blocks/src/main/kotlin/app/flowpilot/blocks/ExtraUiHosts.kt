package app.flowpilot.blocks

import kotlinx.coroutines.flow.Flow

/** System feature of Feature usage; [value] is the UsageEvents.Event type (RESEARCH §34). */
enum class FeatureStatistic(val id: String, val label: String, val value: Int) {
    SCREEN_INTERACTIVE("screen_interactive", "Screen interactive", 15),
    SCREEN_NON_INTERACTIVE("screen_non_interactive", "Screen non-interactive", 16),
    KEYGUARD_SHOWN("keyguard_shown", "Lock screen shown", 17),
    KEYGUARD_HIDDEN("keyguard_hidden", "Lock screen hidden", 18),
}

/** One aggregated feature statistic (EventStats); times in epoch milliseconds. */
data class FeatureStat(
    val count: Int,
    val totalMillis: Long,
    val lastEventMillis: Long,
    val firstStamp: Long,
    val lastStamp: Long,
)

/** Sum of the [FeatureStat]s of one feature over the interval periods Android returned. */
data class FeatureSummary(val count: Int, val seconds: Double, val lastUsed: Long?, val start: Long?, val end: Long?) {
    companion object {
        fun of(stats: List<FeatureStat>): FeatureSummary {
            if (stats.isEmpty()) return FeatureSummary(0, 0.0, null, null, null)
            return FeatureSummary(
                count = stats.sumOf { it.count },
                seconds = stats.sumOf { it.totalMillis } / 1000.0,
                lastUsed = stats.maxOf { it.lastEventMillis }.takeIf { it > 0 },
                start = stats.minOf { it.firstStamp },
                end = stats.maxOf { it.lastStamp },
            )
        }
    }
}

/** A screen lock attempt reported to FlowPilot's device administrator. */
data class LoginEvent(
    /** True for a wrong PIN/password/pattern, false for a successful unlock after failed attempts. */
    val failed: Boolean,
    /** Failed attempts: the current count after a failure, the count before the unlock after a success. */
    val attempts: Int,
)

/** A notification channel of FlowPilot. */
data class ChannelInfo(val id: String, val name: String, val description: String?)

/** Media buttons of Media button: [keyCode] is the KeyEvent code. */
enum class MediaKey(val id: String, val label: String, val keyCode: Int) {
    PLAY_PAUSE("play_pause", "Play/pause", 85),
    PLAY("play", "Play", 126),
    PAUSE("pause", "Pause", 127),
    STOP("stop", "Stop", 86),
    NEXT("next", "Next", 87),
    PREVIOUS("previous", "Previous", 88),
    FAST_FORWARD("fast_forward", "Fast forward", 90),
    REWIND("rewind", "Rewind", 89),
    RECORD("record", "Record", 130),
    HEADSET_HOOK("headset_hook", "Headset hook", 79),
    ;

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** What Quick Settings tile show draws. */
data class TileSpec(
    val label: String,
    val iconUri: String?,
    val subtitle: String?,
    val active: Boolean,
    /** Ask for the device to be unlocked before the click counts. */
    val unlock: Boolean,
)

/** Modifier flags of a clicked tile (same bits as Automate's documentation). */
object TileFlags {
    const val LONG_PRESSED = 0x000080
    const val LOCKED = 0x400000
    const val SECURE = 0x800000
}

/** Device features of the Interface blocks of 0.26.0 that aren't dialogs (RESEARCH §34). */
interface ExtraUiHost {
    /** Feature statistics between the times, filtered to [statistic]. Needs usage access; Android 9+. */
    fun featureUsage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: FeatureStatistic): List<FeatureStat>

    fun nowMillis(): Long

    /** Fails if FlowPilot's device administrator can't watch logins. */
    fun checkLoginWatch()

    /** Failed and successful screen unlocks, while collected. */
    fun loginEvents(): Flow<LoginEvent>

    /** FlowPilot's notification channels. */
    fun channels(): List<ChannelInfo>

    /** Suspends until one of [keyCodes] (empty = any) is pressed; returns its key code. */
    suspend fun awaitMediaButton(keyCodes: Set<Int>, override: Boolean): Int

    /** Shows a button in the floating toolbar and suspends until it's clicked. */
    suspend fun floatingButton(iconUri: String?, color: Int)

    /** Shows a Quick Settings tile and suspends until it's clicked: the flags, or null if no tile is available or it was removed. */
    suspend fun tile(spec: TileSpec): Int?
}

/** The [ExtraUiHost] and the privileged service (Attention light). */
data class ExtraUiHosts(val host: ExtraUiHost, val shells: ShellHosts)

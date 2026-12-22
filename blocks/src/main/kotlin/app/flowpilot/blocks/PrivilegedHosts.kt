package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.delay

/** Output of a shell command. */
data class ShellResult(val exitCode: Int, val output: String, val error: String)

/** Whether the privileged service (E26, E27) can be used; the first three describe Shizuku, the alternative to the own service. */
enum class PrivilegedState {
    /** The Shizuku app isn't installed. */
    NOT_INSTALLED,

    /** Installed, but its service isn't running (needs a start after every boot without root). */
    NOT_RUNNING,

    /** Running, but FlowPilot wasn't allowed to use it yet. */
    NO_PERMISSION,
    READY,
}

/** Bluetooth calls the privileged service makes as the shell (or root) user (RESEARCH §19). */
enum class PrivilegedBtOp(val code: Int) {
    CONNECT(1),
    DISCONNECT(2),
    SET_ACTIVE(3),
    CLEAR_ACTIVE(4),
    REMOVE_BOND(5),
    TETHERING_ON(6),
    SET_TETHERING(7),
    SET_ENABLED(8),
    ;

    companion object {
        fun of(code: Int): PrivilegedBtOp? = entries.firstOrNull { it.code == code }
    }
}

/** Framework calls the privileged service makes for the Settings blocks (RESEARCH §33). */
enum class PrivilegedSysOp(val code: Int) {
    /** Arg: comma separated language tags; changes the system locales. */
    SET_LOCALES(1),

    /** Arg: flattened service component; flag: WallpaperManager.FLAG_* (1 system, 2 lock). */
    SET_LIVE_WALLPAPER(2),

    /** Arg: ARGB color as decimal text; flag: 1 on, 0 off. Attention light (RESEARCH §34). */
    ATTENTION_LIGHT(3),

    /** Arg: tethering type ([TetherTypes]) as text; flag: 1 start, 0 stop. Android 11+ (RESEARCH §39). */
    TETHERING(4),

    /** Arg: [WifiConnectRequest.encode]; flag: [WifiConnectRequest] bits. Connects to a Wi-Fi network (RESEARCH §39). */
    WIFI_CONNECT(5),

    /** Arg: subscription id or ""; result: RILConstants code of the preferred network (RESEARCH §41). */
    PREFERRED_NETWORK_GET(6),

    /** Arg: subscription id or ""; flag: RILConstants code, -1 for the device default. */
    PREFERRED_NETWORK_SET(7),

    /** Silences the ringer of a ringing call. */
    SILENCE_RINGER(8),

    /** Arg: [SubscriptionUsage] id (voice, sms, data); flag: subscription id. */
    SUBSCRIPTION_DEFAULT(9),

    /** Arg: subscription id; flag: 1 enable, 0 disable. Android 10+. */
    SUBSCRIPTION_ENABLED(10),

    /** Arg: package; result "1"/"0": whether the app may show notifications (RESEARCH §49). */
    APP_NOTIFICATIONS_GET(11),

    /** Arg: package; flag: 1 enable, 0 disable the app's notifications. */
    APP_NOTIFICATIONS_SET(12),

    /** Arg: package; result: the app's maximum notification priority (Android 5–7.1). */
    NOTIFICATION_PRIORITY_GET(13),

    /** Arg: package; flag: Notification.PRIORITY_* (-2 … 2). Android 5–7.1. */
    NOTIFICATION_PRIORITY_SET(14),

    /** Arg: package; result: the app's notification visibility override (-1000 = none). Android 5–7.1. */
    NOTIFICATION_VISIBILITY_GET(15),

    /** Arg: package; flag: Notification.VISIBILITY_* or -1000 for no override. Android 5–7.1. */
    NOTIFICATION_VISIBILITY_SET(16),

    /** Arg: user id of the work profile; flag: 1 = enable quiet mode, 2 = no credentials. Result "1"/"0". */
    QUIET_MODE(17),

    /** Arg: physical display id or "" for the primary display; flag: SurfaceControl.POWER_MODE_* (RESEARCH §52). */
    DISPLAY_POWER(18),
    ;

    companion object {
        fun of(code: Int): PrivilegedSysOp? = entries.firstOrNull { it.code == code }
    }
}

/**
 * A process running with the rights of the shell (ADB) or root user, started by
 * FlowPilot itself or through Shizuku.
 * The shell user holds BLUETOOTH_PRIVILEGED, MODIFY_PHONE_STATE and TETHER_PRIVILEGED.
 */
interface PrivilegedHost {
    fun state(): PrivilegedState

    /** Runs [command] (program and arguments, no shell) in [directory]; fails if not [PrivilegedState.READY]. */
    suspend fun exec(command: List<String>, directory: String? = null): ShellResult

    /**
     * Makes a Bluetooth call in the privileged process: [profile] is a profile code, [address]
     * the device (null for adapter calls), [flag] the on/off of SET_TETHERING and SET_ENABLED.
     * True if Android accepted it (for TETHERING_ON: if tethering is on).
     */
    suspend fun bluetooth(op: PrivilegedBtOp, profile: Int = 0, address: String? = null, flag: Boolean = false): Boolean

    /** Makes a framework call in the privileged process; fails with a BlockFailure if Android refused it. */
    suspend fun system(op: PrivilegedSysOp, arg: String, flag: Int = 0) {
        throw BlockFailure("The privileged service can't do ${op.name.lowercase()}", "UnsupportedOperationException")
    }

    /** Like [system], for calls that answer a text (null if the call has none). */
    suspend fun systemResult(op: PrivilegedSysOp, arg: String, flag: Int = 0): String? {
        system(op, arg, flag)
        return null
    }
}

/** Runs commands as the app's own user. */
interface ShellHost {
    suspend fun exec(command: List<String>, directory: String?): ShellResult
}

/** Hosts of the shell blocks. */
data class ShellHosts(val privileged: PrivilegedHost, val shell: ShellHost)

/** The command that starts FlowPilot's own privileged service in a shell (ADB) or root shell (RESEARCH §59). */
object ServiceLauncher {
    /** Output of the service's start, for the message when it fails. */
    const val LOG = "/data/local/tmp/flowpilot_service.log"

    /**
     * Runs [mainClass] of the [apk] with app_process, detached from the shell (setsid, no open
     * streams), so it goes on after the ADB connection has ended.
     */
    fun command(apk: String, mainClass: String, packageName: String, uid: Int): String {
        require(listOf(apk, mainClass, packageName).all { SAFE.matches(it) }) { "unexpected path $apk" }
        return "CLASSPATH=$apk setsid app_process /system/bin --nice-name=flowpilot_service " +
            "$mainClass $packageName $uid $apk </dev/null >$LOG 2>&1 &"
    }

    /** No quoting needed, so the command also works typed on a computer. */
    private val SAFE = Regex("[A-Za-z0-9_./~=+-]+")
}

object PrivilegedPermissions {
    /** The permission Shizuku grants to apps (declared by its provider library). */
    const val SHIZUKU = "moe.shizuku.manager.permission.API_V23"

    internal val privileged = PermissionSpec(SHIZUKU, "use the privileged service")

    private const val START = "Privileged service not running: start it in Settings → Privileges → use the privileged service"

    /** Failure text when a block needs the service and it isn't usable. */
    fun unavailable(state: PrivilegedState): BlockFailure = BlockFailure(
        when (state) {
            PrivilegedState.NOT_INSTALLED -> START
            PrivilegedState.NOT_RUNNING -> START
            PrivilegedState.NO_PERMISSION -> "Privileged service unavailable: allow FlowPilot in Shizuku, or start FlowPilot's own service in Settings → Privileges"
            PrivilegedState.READY -> "Privileged service unavailable"
        },
        "SecurityException",
    )
}

/**
 * Splits a command line into program and arguments like a shell would, without running a shell
 * (Automate: "the command isn't executed in an actual shell"): blanks separate words, single
 * quotes keep everything, double quotes keep blanks and allow `\"`, `\\`, `\$`, a backslash
 * outside quotes escapes the next character.
 */
object CommandLine {
    fun split(line: String): List<String> {
        val words = ArrayList<String>()
        val word = StringBuilder()
        var inWord = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\'' -> {
                    val end = line.indexOf('\'', i + 1)
                    if (end < 0) throw BlockFailure("Command: unterminated quote", "IllegalArgumentException")
                    word.append(line, i + 1, end)
                    inWord = true
                    i = end
                }
                c == '"' -> {
                    i++
                    while (i < line.length && line[i] != '"') {
                        if (line[i] == '\\' && i + 1 < line.length && line[i + 1] in "\"\\$`") i++
                        word.append(line[i])
                        i++
                    }
                    if (i >= line.length) throw BlockFailure("Command: unterminated quote", "IllegalArgumentException")
                    inWord = true
                }
                c == '\\' && i + 1 < line.length -> {
                    word.append(line[i + 1])
                    inWord = true
                    i++
                }
                c.isWhitespace() -> if (inWord) {
                    words += word.toString()
                    word.clear()
                    inWord = false
                }
                else -> {
                    word.append(c)
                    inWord = true
                }
            }
            i++
        }
        if (inWord) words += word.toString()
        return words
    }
}

/**
 * At most [max] scan starts in [windowMillis]: Android silently returns nothing to an app that
 * starts Bluetooth LE scans more often (5 per 30 s, RESEARCH §19).
 */
class ScanThrottle(private val max: Int = 5, private val windowMillis: Long = 30_000) {
    private val starts = ArrayDeque<Long>()

    /** Milliseconds to wait at [now] before the next start; 0 = start now. */
    @Synchronized
    fun waitMillis(now: Long): Long {
        while (starts.isNotEmpty() && starts.first() <= now - windowMillis) starts.removeFirst()
        return if (starts.size < max) 0 else starts.first() + windowMillis - now
    }

    @Synchronized
    fun record(now: Long) {
        starts.addLast(now)
    }
}

/**
 * Runs [block] up to [attempts] times while it throws a failure [retryIf] accepts, waiting
 * [pauseMillis] in between; GATT status 133 is such a transient failure (RESEARCH §19).
 */
suspend fun <T> retrying(attempts: Int, pauseMillis: Long, retryIf: (Throwable) -> Boolean, block: suspend (attempt: Int) -> T): T {
    var attempt = 1
    while (true) {
        try {
            return block(attempt)
        } catch (e: Throwable) {
            if (attempt >= attempts || !retryIf(e)) throw e
        }
        delay(pauseMillis)
        attempt++
    }
}

/** A GATT failure that is worth a retry (status 133 and other connection errors). */
class GattTransientFailure(val status: Int) : BlockFailure("GATT connection failed (status $status)")

/** Combines what the different sources say about which devices are connected (RESEARCH §19). */
object BtConnectedDevices {
    /**
     * [profiles]: addresses a profile reports connected (reliable). [hidden]: the answer of the
     * hidden `isConnected` per paired device (null = couldn't ask). [acl]: addresses with an ACL
     * connect event and no disconnect since, in this boot. A paired device whose `isConnected`
     * answered false is not connected even if an old ACL event says so.
     */
    fun merge(profiles: Collection<String>, hidden: Map<String, Boolean?>, acl: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>()
        profiles.mapTo(result) { it.uppercase() }
        for ((address, connected) in hidden) if (connected == true) result += address.uppercase()
        val known = hidden.filterValues { it != null }.keys.mapTo(HashSet()) { it.uppercase() }
        for (address in acl) if (address.uppercase() !in known) result += address.uppercase()
        return result
    }
}

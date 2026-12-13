package app.flowpilot.blocks

import app.flowpilot.expression.Value
import java.time.ZoneId

/** Which flow, fiber and block asks for a dialog or shows a notification. */
data class UiOrigin(
    val flowId: String,
    val flowTitle: String,
    val fiberUri: String,
    val blockId: Int,
)

/**
 * Shows the dialogs of the Dialog and "pick" blocks. As in Automate, a dialog first appears as
 * a notification; tapping it opens the dialog window. With [showWindow] the window opens at once
 * (needs the "appear on top" privilege on Android 10+, RESEARCH §14).
 *
 * [show] suspends until the user answers or cancels. Cancelling the coroutine (timeout, fiber
 * stopped) must remove the notification and close the window.
 */
interface DialogHost {
    suspend fun show(origin: UiOrigin, request: DialogRequest, channel: String?, showWindow: Boolean): DialogResult
}

/** Status bar notifications of Notification show / Notification cancel. */
interface NotificationHost {
    /** Notification id of [fiberUri]; the same fiber always gets the same id. */
    fun idFor(fiberUri: String): Int

    /**
     * Shows or updates the notification [id]. A pending [awaitResponse] for it is kept.
     * @throws app.flowpilot.engine.BlockFailure if notifications are blocked.
     */
    fun post(id: Int, origin: UiOrigin, spec: NotificationSpec)

    /** Suspends until notification [id] is clicked (true) or dismissed / cancelled (false). */
    suspend fun awaitResponse(id: Int): Boolean

    fun cancel(id: Int)

    /**
     * Adds action buttons with [labels] to the shown notification [id] and suspends until one is
     * clicked (its index) or the notification is cancelled (null); the buttons are removed after a
     * click. Fails with a BlockFailure if notification [id] isn't shown.
     */
    suspend fun awaitAction(id: Int, labels: List<String>): Int?
}

/** How long a toast stays on screen and what Toast show waits for. */
enum class ToastWait { NONE, SHOWN, HIDDEN }

interface ToastHost {
    /** Shows a toast; with [wait] SHOWN/HIDDEN suspends until then (Android 11+). Cancelling hides it. */
    suspend fun show(message: String, long: Boolean, wait: ToastWait)
}

interface ClipboardHost {
    /** Text of the first clipboard item; null if empty, not text or not readable. */
    suspend fun read(): String?

    /** Suspends until the clipboard content changes. */
    suspend fun awaitChange()

    /** Sets the clipboard; all of [text], [html] and [uri] null clears it. */
    fun write(text: String?, html: String?, uri: String?, mimeType: String?, label: String?, sensitive: Boolean)
}

interface SystemHost {
    /** The device's current time zone. */
    fun timeZone(): ZoneId

    /** Suspends until the device time zone changes, then returns the new one. */
    suspend fun awaitTimeZoneChange(): ZoneId
}

/** Everything the Android blocks of package 2 need from the platform. */
data class UiHosts(
    val dialogs: DialogHost,
    val notifications: NotificationHost,
    val toasts: ToastHost,
    val clipboard: ClipboardHost,
    val system: SystemHost,
)

/** Arguments of Notification show that FlowPilot supports (RESEARCH §14). */
data class NotificationSpec(
    val title: String?,
    val message: String?,
    val channel: String?,
    /** "private" (default), "public" or "secret", as Notification.VISIBILITY_*. */
    val visibility: String,
    val groupKey: String?,
    val category: String?,
    /** Epoch milliseconds shown as time of the event; null = not shown. */
    val whenMillis: Long?,
    /** Percent 0–100; negative = indeterminate; null = no progress bar. */
    val progress: Int?,
    val ongoing: Boolean,
    val cancellable: Boolean,
    /** ARGB accent color; null = system default. */
    val color: Int?,
    /** Keep the notification after a click (proceed "When clicked"). */
    val keepOnClick: Boolean,
    /** Very short text for the status bar chip of a live update (Android 16+). */
    val shortCriticalText: String? = null,
    /** URI or file of the monochrome status bar icon; null = FlowPilot's icon. */
    val smallIcon: String? = null,
    val largeIcon: String? = null,
    /** URI or file of a "big picture" image. */
    val picture: String? = null,
    /** contact, mailto:, tel: or name: URI of a person relevant to the notification. */
    val person: String? = null,
    val layouts: NotificationLayouts = NotificationLayouts.NONE,
    /** Interface URI of the custom layouts (clicks, Interface layout update?); null without layouts. */
    val interfaceUri: String? = null,
)

/** Custom layouts of a notification (RESEARCH §43); all null = the standard look. */
data class NotificationLayouts(val collapsed: LayoutNode?, val expanded: LayoutNode?, val headsUp: LayoutNode?) {
    val any: Boolean get() = collapsed != null || expanded != null || headsUp != null

    /** The layout Interface layout update? replaces: the collapsed one, else the first given. */
    val primary: LayoutNode? get() = collapsed ?: expanded ?: headsUp

    fun withPrimary(layout: LayoutNode) = when {
        collapsed != null || (expanded == null && headsUp == null) -> copy(collapsed = layout)
        expanded != null -> copy(expanded = layout)
        else -> copy(headsUp = layout)
    }

    companion object {
        val NONE = NotificationLayouts(null, null, null)
    }
}

/** A choice of Dialog choice?: [key] is the array index or the dictionary key. */
data class ChoiceItem(val key: Value, val title: String, val description: String?)

/** A dialog to show. Every dialog has an optional [title]. */
sealed interface DialogRequest {
    val title: String?

    data class Message(
        override val title: String?,
        val message: String,
        val linkify: Set<String>,
        val dismissButton: String,
    ) : DialogRequest

    data class Confirm(
        override val title: String?,
        val message: String,
        val linkify: Set<String>,
        val yesButton: String,
        val noButton: String,
    ) : DialogRequest

    data class Input(
        override val title: String?,
        /** One of [InputTypes.ALL]. */
        val inputType: String,
        val pattern: String,
        val hint: String?,
        val prefill: String?,
        val suggestions: List<String>,
    ) : DialogRequest

    data class Choice(
        override val title: String?,
        val items: List<ChoiceItem>,
        val preselected: List<Value>,
        val multiSelect: Boolean,
        val allowNone: Boolean,
        val sort: Boolean,
    ) : DialogRequest

    data class Number(
        override val title: String?,
        /** "wheel" or "slider". */
        val style: String,
        val min: Double,
        val max: Double,
        val initial: Double,
    ) : DialogRequest

    data class TimePick(
        override val title: String?,
        /** "keypad" or "radial". */
        val style: String,
        /** Seconds past midnight, or null. */
        val initial: Double?,
    ) : DialogRequest

    data class DatePick(
        override val title: String?,
        /** "keypad" or "calendar". */
        val style: String,
        /** Epoch seconds of a moment on the initial date, or null. */
        val initial: Double?,
        val zone: ZoneId,
    ) : DialogRequest

    data class DurationPick(
        override val title: String?,
        val secondsPrecision: Boolean,
        val signed: Boolean,
        /** Seconds, or null. */
        val initial: Double?,
    ) : DialogRequest

    /** Flow pick? ([beginnings] false) and Flow beginning pick? ([beginnings] true). */
    data class FlowPick(override val title: String?, val beginnings: Boolean) : DialogRequest

    /**
     * Bluetooth device pick?: a list of paired devices and, unless only paired ones are wanted,
     * devices found nearby. [deviceType] is a [BtDeviceClass] id or null for any; [paired] null =
     * paired and unpaired. Answer: [DialogResult.Picked] with address, name, device class.
     */
    data class BluetoothPick(override val title: String?, val deviceType: String?, val paired: Boolean?) : DialogRequest

    /**
     * Location pick?: a map to tap a location on; [initial] (latitude, longitude) or null for the
     * device location. Answer: [DialogResult.Location].
     */
    data class LocationPick(
        override val title: String?,
        val initial: Pair<Double, Double>?,
        val radiusSelection: Boolean,
        val radius: Double,
    ) : DialogRequest

    /** Color pick?: ARGB [initial] color; [opacity] shows the alpha slider. Answer: [DialogResult.Number] with the ARGB value. */
    data class ColorPick(override val title: String?, val initial: Int, val opacity: Boolean) : DialogRequest

    /**
     * Dialog web?: a web view showing [url], or [html] at http://localhost (RESEARCH §34). Loading
     * http://localhost/ok or /cancel closes it; the OK button is enabled while the page URL matches
     * [okPattern] or a script calls `flowpilot.setOkButtonEnabled(true)`. [allowed] holds [WebAllow] ids.
     * Answer: [DialogResult.Web].
     */
    data class Web(
        override val title: String?,
        val url: String,
        val html: String?,
        val okPattern: String?,
        val userAgent: String?,
        val confineViewport: Boolean,
        val allowed: Set<String>,
    ) : DialogRequest

    /**
     * Icon pick?: a searchable grid of FlowPilot's own icon set (RESEARCH §36); [initial] is the URI of the
     * icon selected at first. Answer: [DialogResult.Text] with the content URI of the chosen icon.
     */
    data class IconPick(override val title: String?, val initial: String?) : DialogRequest

    /**
     * Lets the user hold NFC tags to the device and writes [records] to each; with [appRecord]
     * the app adds its Android Application Record. Answered with [DialogResult.Text] (id of the
     * last written tag, hex) once at least one tag was written.
     */
    data class NfcWrite(override val title: String?, val records: List<NdefRecordData>, val appRecord: Boolean) : DialogRequest

    /**
     * Keychain credentials pick: the system's choice of key and certificate (KeyChain). Answered
     * with [DialogResult.Text], the chosen alias.
     */
    data class KeychainPick(override val title: String?, val keyTypes: List<String>, val issuers: List<String>, val alias: String?) : DialogRequest

    /** Picks shown by a system screen instead of a FlowPilot dialog; answered with [DialogResult.Picked]. */
    sealed interface SystemPick : DialogRequest

    /** Account pick?: the system account chooser; answer: account name, account type. */
    data class AccountPick(override val title: String?, val accountType: String?) : SystemPick

    /** Content pick?: the system content chooser; answer: content URI, MIME type. */
    data class ContentPick(override val title: String?, val mimeType: String?, val persistent: Boolean) : SystemPick

    /** File pick?: the system file chooser; answer: the picked file system path. */
    /** App decision: starts [intent] for a result (RESEARCH §24); answered with [DialogResult.ActivityResult]. */
    data class ActivityStart(
        override val title: String?,
        val intent: IntentSpec,
        val options: Value.Dict?,
    ) : SystemPick

    data class FilePick(
        override val title: String?,
        val directory: Boolean,
        val allowNew: Boolean,
        val extension: String?,
        val initialPath: String?,
    ) : SystemPick
}

/** Answer of a dialog. */
sealed interface DialogResult {
    /** Cancelled by the user (Back, No button, dismissed notification). */
    data object Cancelled : DialogResult

    /** Dialog message dismissed or Dialog confirm? confirmed. */
    data object Confirmed : DialogResult

    data class Text(val text: String) : DialogResult

    /** Keys of the chosen items of Dialog choice?. */
    data class Chosen(val keys: List<Value>) : DialogResult

    /** Number, time of day (seconds), date (epoch seconds) or duration (seconds). */
    data class Number(val value: Double) : DialogResult

    /** Answer of a [DialogRequest.SystemPick], in the order the request documents. */
    data class Picked(val values: List<String?>) : DialogResult

    /** Result of [DialogRequest.ActivityStart]: Android's result code, the data URI and the extras. */
    data class ActivityResult(val code: Int, val uri: String?, val extras: Value?) : DialogResult

    /** Answer of Location pick?: the coordinate and radius in meters. */
    data class Location(val latitude: Double, val longitude: Double, val radius: Double) : DialogResult

    /** Dialog web? closed by OK or the ok page ([ok] true), or by the cancel page; URL and title of that page. */
    data class Web(val ok: Boolean, val url: String?, val pageTitle: String?) : DialogResult

    data class Flow(
        val flowId: String,
        val title: String,
        val description: String,
        /** Number of the chosen Flow beginning, null for Flow pick?. */
        val beginningBlock: Int?,
        val beginningTitle: String?,
    ) : DialogResult
}

/** Input types of Dialog input? (subset of Automate's list, RESEARCH §14). */
object InputTypes {
    const val TEXT = "text"
    const val TEXT_MULTILINE = "text_multiline"
    const val CAP_SENTENCES = "text_cap_sentences"
    const val CAP_WORDS = "text_cap_words"
    const val CAP_CHARACTERS = "text_cap_characters"
    const val EMAIL = "email"
    const val URI = "uri"
    const val PASSWORD = "password"
    const val NUMBER = "number"
    const val NUMBER_DECIMAL = "number_decimal"
    const val NUMBER_SIGNED = "number_signed"
    const val PHONE = "phone"

    val ALL = listOf(
        TEXT to "Text", TEXT_MULTILINE to "Multi-line text", CAP_SENTENCES to "Text, capitalize sentences",
        CAP_WORDS to "Text, capitalize words", CAP_CHARACTERS to "Text, all caps", EMAIL to "E-mail address",
        URI to "URI", PASSWORD to "Password", NUMBER to "Number", NUMBER_DECIMAL to "Decimal number",
        NUMBER_SIGNED to "Signed decimal number", PHONE to "Phone number",
    )
}

/** What a page of Dialog web? may use (⚠ FlowPilot's own list, RESEARCH §34). */
enum class WebAllow(val id: String, val label: String) {
    JAVASCRIPT("javascript", "JavaScript"),
    DOM_STORAGE("dom_storage", "DOM storage"),
    FILE("file", "File access"),
    CONTENT("content", "Content access"),
    MIXED_CONTENT("mixed_content", "Mixed content"),
    ZOOM("zoom", "Zoom"),
}

/** The intercepted URLs of Dialog web?. */
object WebPages {
    const val HOME = "http://localhost"
    const val OK = "http://localhost/ok"
    const val CANCEL = "http://localhost/cancel"

    /** "ok", "cancel" or null for [url]; query and fragment don't matter. */
    fun exit(url: String): String? {
        val bare = url.substringBefore('#').substringBefore('?').trimEnd('/')
        return when (bare) {
            OK -> "ok"
            CANCEL -> "cancel"
            else -> null
        }
    }
}

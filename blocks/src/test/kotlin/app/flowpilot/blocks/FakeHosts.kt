package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.EngineClock
import app.flowpilot.engine.EngineSettings
import app.flowpilot.engine.FlowEngine
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow as CoFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.time.ZoneId
import java.util.Locale

/** Dialog host that records requests; answers come from [answers] (none = wait forever). */
class FakeDialogs : DialogHost {
    val requests = mutableListOf<DialogRequest>()
    val windows = mutableListOf<Boolean>()
    val answers = ArrayDeque<DialogResult>()
    var open = 0

    override suspend fun show(origin: UiOrigin, request: DialogRequest, channel: String?, showWindow: Boolean): DialogResult {
        requests += request
        windows += showWindow
        answers.removeFirstOrNull()?.let { return it }
        open++
        try {
            awaitCancellation()
        } finally {
            open--
        }
    }
}

class FakeNotifications : NotificationHost {
    val shown = linkedMapOf<Int, NotificationSpec>()
    val responses = HashMap<Int, CompletableDeferred<Boolean>>()

    override fun idFor(fiberUri: String) = 1000 + fiberUri.substringAfterLast('/').toInt()

    override fun post(id: Int, origin: UiOrigin, spec: NotificationSpec) {
        shown[id] = spec
    }

    /** Like the Android host: one answer per wait, forgotten afterwards. */
    override suspend fun awaitResponse(id: Int): Boolean {
        val response = responses.getOrPut(id) { CompletableDeferred() }
        try {
            return response.await()
        } finally {
            responses.remove(id, response)
        }
    }

    fun respond(id: Int, clicked: Boolean) = responses.remove(id)?.complete(clicked)

    val actionLabels = HashMap<Int, List<String>>()
    val actions = HashMap<Int, CompletableDeferred<Int?>>()

    override suspend fun awaitAction(id: Int, labels: List<String>): Int? {
        actionLabels[id] = labels
        val wait = actions.getOrPut(id) { CompletableDeferred() }
        try {
            return wait.await()
        } finally {
            actions.remove(id, wait)
        }
    }

    fun clickAction(id: Int, index: Int?) = actions.remove(id)?.complete(index)

    override fun cancel(id: Int) {
        shown.remove(id)
        responses.remove(id)?.complete(false)
        actions.remove(id)?.complete(null)
    }
}

/** Device state set by the test; [change] signals a change of one kind. */
class FakeDeviceUi : DeviceUiHost {
    var car = false
    val carCalls = mutableListOf<Pair<Boolean, Boolean>>()
    var dock = 0
    var secureLock = false
    var simLocked = false
    var unlockedState = true
    var displayList = listOf(DisplayInfo(0, "Built-in screen", 0, true, listOf(0, 0, 1080, 2400), 2.625, 0, 60.0))
    var keyboard = false
    var portraitState = true
    var headsetList = emptyList<HeadsetInfo>()
    val forced = linkedMapOf<String, Int>()
    private val flows = UiStateKind.entries.associateWith { MutableSharedFlow<Unit>(extraBufferCapacity = 8) }

    suspend fun change(kind: UiStateKind) = flows.getValue(kind).emit(Unit)

    override fun carMode() = car
    override fun setCarMode(enabled: Boolean, goHome: Boolean) {
        carCalls += enabled to goHome
        car = enabled
    }
    override fun dockState() = dock
    override fun secure(ignoreSim: Boolean) = secureLock || (!ignoreSim && simLocked)
    override fun unlocked() = unlockedState
    override fun displays() = displayList
    override fun hardKeyboardVisible() = keyboard
    override fun portrait() = portraitState
    override fun headsets() = headsetList
    override fun changes(kind: UiStateKind): CoFlow<Unit> = flows.getValue(kind)
    override fun forceOrientation(key: String, orientation: Int?) {
        if (orientation == null) forced.remove(key) else forced[key] = orientation
    }
}

/** Notifications of other apps set by the test; [emit] reports a posted or removed one. */
class FakeListener : NotificationListenerHost {
    var access = true
    val activeList = mutableListOf<PostedNotification>()
    private val flow = MutableSharedFlow<NotificationEvent>(extraBufferCapacity = 8)
    val interactions = mutableListOf<Triple<String, NotificationInteraction, String?>>()
    val snoozed = mutableListOf<Pair<String, Long>>()
    val own = HashMap<Int, String>()

    suspend fun emit(event: NotificationEvent) = flow.emit(event)

    override fun checkAccess() {
        if (!access) throw BlockFailure("Notification access isn't granted to FlowPilot", "SecurityException")
    }
    override fun active(): List<PostedNotification> = activeList
    override fun events(): CoFlow<NotificationEvent> = flow
    override fun savePicture(key: String, file: File): Boolean {
        file.writeBytes(byteArrayOf(1, 2, 3))
        return true
    }
    override fun interact(key: String, interaction: NotificationInteraction, text: String?) {
        interactions += Triple(key, interaction, text)
    }
    override fun snooze(key: String, millis: Long) {
        snoozed += key to millis
    }
    override fun ownKey(id: Int): String? = own[id]
}

/** UI access set by the test: [snapshotValue] is the screen, flows report events. */
class FakeAccessibility : AccessibilityHost {
    var access = true
    var snapshotValue: UiSnapshot? = null
    val snapshotCalls = mutableListOf<Triple<UiSchema, String?, Int>>()
    val layout = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val globals = mutableListOf<GlobalAction>()
    val performed = mutableListOf<Triple<UiNode, NodeAction, Pair<Value, Value>>>()
    var performResult = true
    val gestures = mutableListOf<TouchGesture>()
    var gestureResult = true
    val keys = MutableSharedFlow<KeyPress>(extraBufferCapacity = 8)
    val keyFilters = mutableListOf<KeyFilter>()
    var inputFocused = true
    val sentKeys = mutableListOf<Triple<KeySendAction, Int, Int>>()
    val sentTexts = mutableListOf<String>()
    val edits = MutableSharedFlow<TextEdit>(extraBufferCapacity = 8)
    val toastFlow = MutableSharedFlow<PostedToast>(extraBufferCapacity = 8)
    var keyboard = false
    var split = false
    val windows = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val fingerprint = MutableSharedFlow<FingerprintGesture>(extraBufferCapacity = 8)
    val button = MutableSharedFlow<Int>(extraBufferCapacity = 8)

    override fun checkAccess() {
        if (!access) throw BlockFailure("FlowPilot's accessibility service isn't enabled", "SecurityException")
    }
    override fun snapshot(schema: UiSchema, packageName: String?, displayId: Int, strict: Boolean): UiSnapshot? {
        snapshotCalls += Triple(schema, packageName, displayId)
        return snapshotValue
    }
    override fun layoutChanges(packageName: String?): CoFlow<Unit> = layout
    override fun performGlobal(action: GlobalAction): Boolean {
        globals += action
        return true
    }
    override suspend fun perform(node: UiNode, action: NodeAction, argX: Value, argY: Value): Boolean {
        performed += Triple(node, action, argX to argY)
        return performResult
    }
    override suspend fun gesture(gesture: TouchGesture): Boolean {
        gestures += gesture
        return gestureResult
    }
    override suspend fun awaitKey(filter: KeyFilter): KeyPress {
        keyFilters += filter
        return keys.first { filter.matches(it) }
    }
    override fun sendKey(action: KeySendAction, keyCode: Int, meta: Int): Boolean {
        if (!inputFocused) return false
        sentKeys += Triple(action, keyCode, meta)
        return true
    }
    override fun sendText(text: String): Boolean {
        if (!inputFocused) return false
        sentTexts += text
        return true
    }
    override fun textEdits(): CoFlow<TextEdit> = edits
    override fun toasts(): CoFlow<PostedToast> = toastFlow
    override fun softKeyboardVisible() = keyboard
    override fun splitScreen() = split
    override fun windowChanges(): CoFlow<Unit> = windows
    override fun fingerprintGestures(): CoFlow<FingerprintGesture> = fingerprint
    override fun accessibilityButtonClicks(displayId: Int): CoFlow<Unit> = button.filter { it == displayId }.map { }
}

class FakeLock : LockHost {
    var admin = true
    var locked = 0
    val disabled = linkedSetOf<String>()
    override fun lockNow() {
        if (!admin) throw BlockFailure("FlowPilot isn't a device administrator", "SecurityException")
        locked++
    }
    override fun setKeyguardDisabled(key: String, disabled: Boolean) {
        if (disabled) this.disabled += key else this.disabled -= key
    }
}

/** Bar state of the test; the flow replays the latest state like the overlay does. */
class FakeBars : SystemBarHost {
    val states = MutableSharedFlow<BarState>(replay = 1, extraBufferCapacity = 8).apply { tryEmit(BarState(true, true)) }
    override fun barStates(): CoFlow<BarState> = states
}

class FakeToasts : ToastHost {
    val shown = mutableListOf<Pair<String, Boolean>>()
    override suspend fun show(message: String, long: Boolean, wait: ToastWait) {
        shown += message to long
    }
}

class FakeClipboard : ClipboardHost {
    var text: String? = null
    val changed = CompletableDeferred<Unit>()
    override suspend fun read() = text
    override suspend fun awaitChange() = changed.await()
    override fun write(text: String?, html: String?, uri: String?, mimeType: String?, label: String?, sensitive: Boolean) {
        this.text = text ?: uri
    }
}

class FakeSystem : SystemHost {
    var zone: ZoneId = ZoneId.of("Europe/Berlin")
    val change = CompletableDeferred<ZoneId>()
    override fun timeZone() = zone
    override suspend fun awaitTimeZoneChange() = change.await()
}

/** Phone with scripted state; [events] reach blocks that are already waiting. */
class FakePhone : PhoneHost {
    var state = CallState.IDLE
    val events = MutableSharedFlow<CallEvent>(extraBufferCapacity = 16)
    val calls = mutableListOf<Pair<String, Int?>>()
    val dialed = mutableListOf<String>()
    var ended = 0
    var answered = 0
    var ussdResponse = "Balance 5.00"
    var operator = OperatorInfo("Phonix", "26201", "de")
    var roaming = false
    val service = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    var sims = listOf(SimInfo(1, 0, "Work", null), SimInfo(2, 1, "Private", null))
    val defaults = mutableMapOf(SubscriptionUsage.GENERIC to 1, SubscriptionUsage.SMS to 2)
    val defaultChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    fun emit(state: CallState, number: String? = "+4930123", subscriptionId: Int? = 1) {
        this.state = state
        events.tryEmit(CallEvent(state, number, subscriptionId))
    }

    override fun callState(subscriptionId: Int?) = state
    override fun callEvents(): CoFlow<CallEvent> = events
    override fun sameNumber(a: String, b: String) = a.filter(Char::isDigit).takeLast(7) == b.filter(Char::isDigit).takeLast(7)
    override fun isEmergencyNumber(number: String) = number == "112"
    override fun placeCall(number: String, subscriptionId: Int?) {
        calls += number to subscriptionId
    }
    override fun dial(number: String, subscriptionId: Int?) {
        dialed += number
    }
    override fun endCall(): Boolean = (state != CallState.IDLE).also { ended++ }
    override fun answerCall() {
        answered++
    }
    override suspend fun ussd(request: String, subscriptionId: Int?) = ussdResponse
    override fun operator(subscriptionId: Int?) = operator
    override fun roaming(subscriptionId: Int?) = roaming
    override fun serviceChanges(subscriptionId: Int?): CoFlow<Unit> = service
    override fun subscriptions() = sims
    override fun defaultSubscription(usage: SubscriptionUsage) = defaults[usage]
    override fun defaultSubscriptionChanges(): CoFlow<Unit> = defaultChanges
}

class FakeCells : CellHost {
    var level: Int? = 3
    var towers = listOf<CellTower>()
    var state: MobileServiceState? = MobileServiceState.IN_SERVICE
    var preferred: Int? = null
    var silenced = false
    var silenceAllowed = false
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

    fun changed() {
        changes.tryEmit(Unit)
    }

    override fun signalLevel(subscriptionId: Int?) = level
    override fun signalChanges(subscriptionId: Int?): CoFlow<Unit> = changes
    override suspend fun cells(subscriptionId: Int?) = towers
    override fun cellChanges(subscriptionId: Int?): CoFlow<Unit> = changes
    override fun serviceState(subscriptionId: Int?) = state
    override fun preferredNetwork(subscriptionId: Int?) = preferred
    override fun silenceRinger(): Boolean {
        if (silenceAllowed) silenced = true
        return silenceAllowed
    }
}

class FakeMessaging : MessagingHost {
    val sent = mutableListOf<Triple<String, List<String>, SmsWait>>()
    val incoming = MutableSharedFlow<SmsMessage>(extraBufferCapacity = 16)
    val outgoing = MutableSharedFlow<SmsMessage>(extraBufferCapacity = 16)
    val composed = mutableListOf<String>()
    var failure: String? = null

    /** 10 characters per part, so tests can split short texts. */
    override fun divide(message: String) = message.chunked(10)
    override suspend fun sendSms(number: String, subscriptionId: Int?, parts: List<String>, wait: SmsWait) {
        failure?.let { throw BlockFailure(it, "SmsException") }
        sent += Triple(number, parts, wait)
    }
    override fun received(): CoFlow<SmsMessage> = incoming
    override fun sent(): CoFlow<SmsMessage> = outgoing
    override fun composeSms(number: String?, message: String?, packageName: String?) {
        composed += "sms:$number:$message"
    }
    override fun composeEmail(to: List<String>, cc: List<String>, bcc: List<String>, subject: String?, body: String?, packageName: String?) {
        composed += "mail:${to.joinToString(";")}|${cc.joinToString(";")}|${bcc.joinToString(";")}:$subject"
    }
    val mms = mutableListOf<Pair<ByteArray, Int?>>()
    override suspend fun sendMms(pdu: ByteArray, subscriptionId: Int?) {
        failure?.let { throw BlockFailure(it, "MmsException") }
        mms += pdu to subscriptionId
    }
    override fun composeMms(number: String?, subject: String?, message: String?, attachment: java.io.File?, mimeType: String?, packageName: String?) {
        composed += "mms:$number:$subject:$message:${attachment?.name}:$mimeType:$packageName"
    }
}

/** Safety limit counting uses; [max] per kind. */
class FakeLimits(var max: Int = 10) : SafetyLimits {
    val used = mutableMapOf<LimitKind, Int>()
    override fun tryAcquire(kind: LimitKind, count: Int): Boolean {
        val now = used[kind] ?: 0
        if (now + count > max) return false
        used[kind] = now + count
        return true
    }
}

/** Shared storage in a temporary directory; [changes] reports file changes by path. */
class FakeStorage(override val root: File) : StorageHost {
    var access = true
    val changes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override fun checkAccess() {
        if (!access) throw BlockFailure("Missing privilege \"access all files\"", "SecurityException")
    }
    override suspend fun awaitChange(file: File) {
        changes.first { it == file.path }
    }

    /** File monitor events as (path, event bit). */
    val alterations = MutableSharedFlow<FileAlteration>(extraBufferCapacity = 16)
    val watched = mutableListOf<Pair<String, Int>>()
    override suspend fun awaitAlteration(path: File, events: Int): FileAlteration {
        watched += path.path to events
        return alterations.first { it.event and events != 0 && (it.path == path.path || File(it.path).parent == path.path) }
    }

    var volumeList = listOf(StorageVolume(root.path, mounted = true, writable = true))
    val volumeChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    override fun volumes() = volumeList
    override suspend fun awaitVolumeChange() {
        volumeChanges.first()
    }
}

/** Content providers as a map of URI → bytes; queries answer [table]. */
class FakeContent : ContentHost {
    val data = mutableMapOf<String, ByteArray>()
    val infos = mutableMapOf<String, ContentInfo>()
    var table = QueryResult(emptyList(), emptyList())
    val queries = mutableListOf<String>()
    val viewed = mutableListOf<String>()
    val changes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override fun open(uri: String): InputStream = data[uri]?.inputStream() ?: throw FileNotFoundException("No content provider: $uri")
    override fun info(uri: String) = infos[uri] ?: ContentInfo(null, null)
    override fun openOutput(uri: String, mode: String): OutputStream = object : ByteArrayOutputStream() {
        override fun close() {
            val old = if ('a' in mode) data[uri] ?: ByteArray(0) else ByteArray(0)
            data[uri] = old + toByteArray()
        }
    }
    override fun query(
        uri: String, columns: List<String>?, where: String?, whereArgs: List<String>, orderBy: String?, offset: Int, limit: Int,
    ): QueryResult {
        queries += "$uri|$columns|$where|$whereArgs|$orderBy|$offset|$limit"
        return table
    }
    override fun view(uri: String, mimeType: String?, packageName: String?, chooser: Boolean) {
        viewed += "$uri|$mimeType|$packageName|$chooser"
    }
    override suspend fun awaitChange(uri: String, descendants: Boolean): String =
        changes.first { it == uri || (descendants && it.startsWith("$uri/")) }
    override fun mimeTypeOf(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
        "txt" -> "text/plain"
        "png" -> "image/png"
        "jpg" -> "image/jpeg"
        else -> null
    }
}

/** System settings as a map; [canWrite] false = "modify system settings" missing. */
class FakeSettings : SettingsHost {
    val values = mutableMapOf<Pair<SettingCategory, String>, String?>()
    var canWrite = true
    var ringer = RingerMode.NORMAL
    private val changed = MutableSharedFlow<Pair<SettingCategory, String>>(extraBufferCapacity = 16)
    private val ringerChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    fun change(category: SettingCategory, name: String, value: String?) {
        values[category to name] = value
        changed.tryEmit(category to name)
    }
    fun changeRinger(mode: RingerMode) {
        ringer = mode
        ringerChanged.tryEmit(Unit)
    }
    override fun get(category: SettingCategory, name: String) = values[category to name]
    override fun put(category: SettingCategory, name: String, value: String?) {
        if (!canWrite) throw BlockFailure("Missing privilege \"modify system settings\"", "SecurityException")
        change(category, name, value)
    }
    override fun changes(category: SettingCategory, name: String): CoFlow<Unit> = changed.filter { it == category to name }.map { }
    override fun ringerMode() = ringer
    override fun setRingerMode(mode: RingerMode) = changeRinger(mode)
    override fun ringerModeChanges(): CoFlow<Unit> = ringerChanged.map { }
}

/** Google Drive in memory: items by id with their parent id. */
class FakeDriveApi : DriveApi {
    private val items = LinkedHashMap<String, Pair<String, DriveItem>>()
    private val contents = mutableMapOf<String, ByteArray>()
    val calls = mutableListOf<String>()
    private var next = 1

    fun add(parentId: String, name: String, folder: Boolean, content: String = "", modified: Long = 1_000_000L): DriveItem {
        val item = DriveItem("${if (folder) "d" else "f"}${next++}", name, folder, content.length.toLong(), modified)
        items[item.id] = parentId to item
        if (!folder) contents[item.id] = content.toByteArray()
        return item
    }

    /** Paths of all items, sorted. */
    fun paths(): List<String> = items.keys.map(::path).sorted()

    fun content(path: String): String? = items.keys.firstOrNull { path(it) == path }?.let { contents[it]?.decodeToString() }

    private fun path(id: String): String {
        val (parent, item) = items.getValue(id)
        return if (parent == "root") item.name else "${path(parent)}/${item.name}"
    }

    override suspend fun children(folderId: String) = items.values.filter { it.first == folderId }.map { it.second }
    override suspend fun createFolder(parentId: String, name: String): DriveItem {
        calls += "mkdir $name"
        return add(parentId, name, true)
    }
    override suspend fun upload(parentId: String, name: String, file: File, existingId: String?): DriveItem {
        calls += "upload $name"
        val id = existingId ?: "f${next++}"
        val item = DriveItem(id, name, false, file.length(), file.lastModified())
        items[id] = parentId to item
        contents[id] = file.readBytes()
        return item
    }
    override suspend fun download(item: DriveItem, target: File) {
        calls += "download ${item.name}"
        target.writeBytes(contents[item.id] ?: ByteArray(0))
    }
    override suspend fun delete(id: String, trash: Boolean) {
        calls += "${if (trash) "trash" else "delete"} ${items[id]?.second?.name}"
        fun remove(i: String) {
            items.filterValues { it.first == i }.keys.toList().forEach(::remove)
            items.remove(i)
            contents.remove(i)
        }
        remove(id)
    }
    val shared = mutableListOf<String>()
    override suspend fun share(id: String): String {
        shared += id
        return "https://drive.example/$id"
    }
}

class FakeDrive : DriveHost {
    val api = FakeDriveApi()
    var accounts = listOf("someone@example.com")
    override suspend fun api(account: String?): DriveApi {
        if (accounts.isEmpty()) throw BlockFailure("No Google account connected, see Settings → Accounts", "IOException")
        if (account != null && account !in accounts) throw BlockFailure("Google account $account isn't connected", "IOException")
        return api
    }
}

class Fakes {
    val dialogs = FakeDialogs()
    val notifications = FakeNotifications()
    val toasts = FakeToasts()
    val clipboard = FakeClipboard()
    val system = FakeSystem()
    val hosts = UiHosts(dialogs, notifications, toasts, clipboard, system)
    val phone = FakePhone()
    val messaging = FakeMessaging()
    val limits = FakeLimits()
    val cells = FakeCells()
    val phoneHosts = PhoneHosts(phone, messaging, limits, cells)
    val root: File = Files.createTempDirectory("flowpilot-storage").toFile()
    val storage = FakeStorage(root)
    val content = FakeContent()
    val settings = FakeSettings()
    val drive = FakeDrive()
    val credentials = FakeCredentials()
    val share = ShareHub()
    val profiles = FakeProfiles()
    val launch = LaunchHub()
    val plugins = FakePlugins()
    val adb = FakeAdb()
    val oneDrive = FakeDrive()
    val contentHosts = ContentHosts(storage, content, settings, drive, credentials, oneDrive = oneDrive)
    val sensors = FakeSensors()
    val bluetooth = FakeBluetooth()
    val privileged = FakePrivileged()
    val shell = FakeShell()
    val shells = ShellHosts(privileged, shell)
    val switches = FakeSwitches(privileged)
    val power = FakePower()
    val apps = FakeApps()
    val location = FakeLocation()
    val audio = FakeAudio()
    val net = FakeNet()
    val media = FakeMedia()
    val camera = FakeCamera()
    val calendar = FakeCalendar()
    val contacts = FakeContacts()
    val provider = FakeProvider()
    val database = FakeDatabase()
    val clock = FakeClock()
    val sync = FakeSync()
    val personal = PersonalHosts(calendar, contacts, provider, database, clock, sync)
    val device = FakeDeviceUi()
    val listener = FakeListener()
    val deviceUi = DeviceUiHosts(device, listener)
    val a11yUi = FakeAccessibility()
    val lock = FakeLock()
    val bars = FakeBars()
    val a11y = AccessibilityHosts(a11yUi, lock, bars)
    val systemSettings = FakeSystemSettings()
    val sys = SystemSettingsHosts(systemSettings, shells)
    val extraUi = FakeExtraUi()
    val extras = ExtraUiHosts(extraUi, shells)
    val entries = EntryHub()
    val interfaces = InterfaceHub()
    val nfc = NfcHub()
    val screening = ScreeningHub()
    val server = HttpServerHub(idleMillis = 300, replyMillis = 2_000)
}

/** Media set by the test: recordings write a few bytes and wait for a stop or their maximum duration. */
class FakeMedia : MediaHost {
    val recorded = mutableListOf<RecordSpec>()
    private val running = mutableMapOf<String, CompletableDeferred<File>>()
    val levels = MutableSharedFlow<Double>(replay = 1)
    var speech: List<SpeechAlternative> = emptyList()
    var speechFailure: BlockFailure? = null

    /** Said one after the other, before [speech]; then nothing, if anything was queued. */
    val speechQueue = ArrayDeque<String>()
    val speechSpecs = mutableListOf<SpeechRecognitionSpec>()
    var active: List<RecordingInfo> = emptyList()
    private val activeChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val images = mutableMapOf<String, Raster>()
    val written = mutableMapOf<String, Triple<Raster, String, Int>>()
    val scanned = mutableListOf<File>()
    val tags = mutableMapOf<String, MediaTags>()

    val recording get() = running.keys.toSet()

    fun recordingsChanged(list: List<RecordingInfo>) {
        active = list
        activeChanges.tryEmit(Unit)
    }

    override suspend fun record(key: String, spec: RecordSpec, wait: Boolean): File {
        stopRecording(key)
        recorded += spec
        spec.file.parentFile?.mkdirs()
        spec.file.writeBytes(byteArrayOf(1, 2, 3))
        val done = CompletableDeferred<File>()
        running[key] = done
        if (!wait) return spec.file
        return try {
            val max = spec.maxMillis
            if (max != null) kotlinx.coroutines.withTimeoutOrNull(max) { done.await() } else done.await()
            spec.file
        } finally {
            running.remove(key, done)
        }
    }

    override fun stopRecording(key: String): Boolean {
        val done = running.remove(key) ?: return false
        done.complete(File(""))
        return true
    }

    override fun soundLevels(source: AudioSource, deviceId: Int?): CoFlow<Double> = levels

    override suspend fun recognizeSpeech(spec: SpeechRecognitionSpec): List<SpeechAlternative> {
        speechSpecs += spec
        speechFailure?.let { throw it }
        speechQueue.removeFirstOrNull()?.let { return listOf(SpeechAlternative(it, 1.0)) }
        return speech
    }

    override fun recordings() = active

    override fun recordingChanges(): CoFlow<Unit> = activeChanges

    override suspend fun loadImage(uri: String): Raster =
        images[uri] ?: throw BlockFailure("No content at $uri", "FileNotFoundException")

    override suspend fun writeImage(raster: Raster, mimeType: String, quality: Int, file: File) {
        file.parentFile?.mkdirs()
        file.writeText("$mimeType ${raster.width}x${raster.height}")
        written[file.path] = Triple(raster, mimeType, quality)
    }

    override suspend fun scanMedia(files: List<File>) {
        scanned += files
    }

    override suspend fun mediaTags(uri: String): MediaTags =
        tags[uri] ?: throw BlockFailure("No media tags can be read from $uri")
}

/** Camera set by the test: pictures and screenshots write a few bytes; videos wait for a stop or their maximum. */
class FakeCamera : CameraHost {
    val pictures = mutableListOf<PictureSpec>()
    val videos = mutableListOf<VideoSpec>()
    val screens = mutableListOf<File>()
    var failure: BlockFailure? = null
    var sizes = listOf(PictureSize(4000, 3000), PictureSize(1920, 1080))
    val physical = mutableMapOf(0 to 4619827259835644672L, 2 to 4619827551948147201L)
    private val running = mutableMapOf<String, CompletableDeferred<Unit>>()

    val recording get() = running.keys.toSet()

    override suspend fun takePicture(spec: PictureSpec): File {
        failure?.let { throw it }
        pictures += spec
        spec.file.parentFile?.mkdirs()
        spec.file.writeBytes(byteArrayOf(-1, -40))
        return spec.file
    }

    override suspend fun recordVideo(key: String, spec: VideoSpec, wait: Boolean): File {
        failure?.let { throw it }
        stopVideo(key)
        videos += spec
        spec.file.parentFile?.mkdirs()
        spec.file.writeBytes(byteArrayOf(0, 0, 0, 24))
        val done = CompletableDeferred<Unit>()
        running[key] = done
        if (!wait) return spec.file
        try {
            val max = spec.maxMillis
            if (max != null) kotlinx.coroutines.withTimeoutOrNull(max) { done.await() } else done.await()
        } finally {
            running.remove(key, done)
        }
        return spec.file
    }

    override fun stopVideo(key: String): Boolean {
        val done = running.remove(key) ?: return false
        done.complete(Unit)
        return true
    }

    override fun pictureSizes(cameraId: String?) = sizes

    override fun physicalDisplayId(displayId: Int): Long? = physical[displayId]

    override suspend fun captureScreen(file: File) {
        failure?.let { throw it }
        screens += file
        file.writeBytes(byteArrayOf(-119, 80, 78, 71))
    }
}

/** Network state set by the test; [changes] emits after every [changed] call. */
class FakeNet : NetHost {
    var network: DefaultNetwork? = DefaultNetwork(
        transports = setOf(NetTransport.WIFI),
        capabilities = setOf(NetCapability.INTERNET, NetCapability.VALIDATED, NetCapability.NOT_METERED),
        addresses = listOf("192.168.1.20"),
        interfaceName = "wlan0",
        downBps = 100_000_000,
        upBps = 50_000_000,
    )
    var mobileType = 13
    var wifi: WifiConnection? = WifiConnection("Home", "aa:bb:cc:dd:ee:ff", 433_000_000, 5_180_000_000, WifiSecurity.WPA2, "192.168.1.20", -60)
    var scan = listOf<WifiNetwork>()
    var scanAllowed = true
    var hotspot: Boolean? = false
    var usb = listOf<UsbDeviceInfo>()
    var usbState = UsbStatus(connected = false, configured = false, functions = 0L)
    var saver = false
    var bytes = ByteCounts(0, 0)
    var usage = ByteCounts(0, 0)
    val usageQueries = mutableListOf<String>()
    var services = listOf<NsdService>()
    var reachable = setOf<String>()
    var pingFailure: String? = null
    val pings = mutableListOf<String>()
    val datagrams = mutableListOf<Triple<String?, Int, ByteArray>>()
    var infrared = true
    val transmissions = mutableListOf<Pair<Int, List<Int>>>()
    val requests = mutableListOf<HttpSpec>()
    var response: (HttpSpec) -> HttpResult = { HttpResult(200, mapOf("Content-Type" to "text/plain"), "ok".toByteArray(), null) }
    var now = 1_796_846_400_000L
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val scanned = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

    fun changed() {
        changes.tryEmit(Unit)
    }

    override fun defaultNetwork() = network
    override fun networkChanges(): CoFlow<Unit> = changes
    override fun mobileNetworkType(subscriptionId: Int?) = mobileType
    override fun mobileNetworkTypeChanges(subscriptionId: Int?): CoFlow<Unit> = changes
    override fun wifiConnection() = wifi
    override fun wifiChanges(): CoFlow<Unit> = changes
    override fun wifiScanResults() = scan

    override fun startWifiScan(): Boolean {
        if (scanAllowed) scanned.tryEmit(Unit)
        return scanAllowed
    }

    override fun wifiScanUpdates(): CoFlow<Unit> = scanned
    override fun hotspotEnabled() = hotspot
    override fun hotspotChanges(): CoFlow<Unit> = changes
    var tethered: List<String>? = emptyList()
    var legacyConnect: Boolean? = null
    val legacyRequests = mutableListOf<WifiConnectRequest>()
    override fun tetheredInterfaces() = tethered
    override fun tetherChanges(): CoFlow<Unit> = changes
    override fun connectWifiLegacy(request: WifiConnectRequest): Boolean? {
        legacyRequests += request
        return legacyConnect
    }
    override fun usbDevices() = usb
    override fun usbDeviceChanges(): CoFlow<Unit> = changes
    override fun usbStatus() = usbState
    override fun usbStatusChanges(): CoFlow<Unit> = changes
    override fun dataSaver() = saver
    override fun totalBytes() = bytes

    override suspend fun dataUsage(iface: DataInterface, startMillis: Long, endMillis: Long, packageName: String?): ByteCounts {
        usageQueries += "${iface.id} $startMillis $endMillis ${packageName ?: "-"}"
        return usage
    }

    override suspend fun discoverServices(type: String, maxResults: Int?, maxMillis: Long) =
        if (maxResults != null) services.take(maxResults) else services

    override suspend fun ping(host: String, ipv6: Boolean, maxHops: Int?, timeoutSeconds: Double): Boolean {
        pings += "$host ipv6=$ipv6 hops=$maxHops timeout=$timeoutSeconds"
        pingFailure?.let { throw BlockFailure(it) }
        return host in reachable
    }

    override suspend fun sendUdp(host: String?, port: Int, payload: ByteArray) {
        datagrams += Triple(host, port, payload)
    }

    override fun hasInfrared() = infrared

    override suspend fun transmitInfrared(frequency: Int, pattern: IntArray) {
        transmissions += frequency to pattern.toList()
    }

    override suspend fun http(spec: HttpSpec): HttpResult {
        requests += spec
        return response(spec)
    }

    override fun nowMillis() = now
}

/** Audio state set by the test; [changes] emits after every set call and on demand. */
class FakeAudio : AudioHost {
    val volumes = AudioStream.entries.associateWith { 50 }.toMutableMap()
    val muted = mutableSetOf<AudioStream>()
    var microphone = false
    var speaker = false
    var devices = listOf<AudioDevice>()
    var mediaAllowed = true
    var sessions = listOf<MediaInfo>()
    var engines = listOf(TtsEngine("org.example.tts", "Example TTS"))
    var cameraList = listOf(CameraEntry("0", "back", true), CameraEntry("1", "front", false))
    val torch = mutableMapOf<String, Boolean>("0" to false)
    val availability = MutableSharedFlow<Map<String, Boolean>>(replay = 1)
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val calls = mutableListOf<String>()
    val playing = mutableMapOf<String, String>()
    var stopPosition = 1.5
    var spoken = mutableListOf<SpeechSpec>()

    private fun changed() {
        changes.tryEmit(Unit)
    }

    override fun volume(stream: AudioStream) = volumes.getValue(stream)

    override fun setVolume(stream: AudioStream, percent: Double, popup: Boolean, testSound: Boolean) {
        calls += "volume ${stream.id} $percent popup=$popup sound=$testSound"
        volumes[stream] = percent.toInt()
        changed()
    }

    override fun volumeChanges(): CoFlow<Unit> = changes

    override fun isMuted(stream: AudioStream) = stream in muted

    override fun setMuted(stream: AudioStream, muted: Boolean, popup: Boolean, testSound: Boolean) {
        calls += "mute ${stream.id} $muted"
        if (muted) this.muted += stream else this.muted -= stream
        changed()
    }

    override fun microphoneMuted() = microphone

    override fun setMicrophoneMuted(muted: Boolean) {
        microphone = muted
        changed()
    }

    override fun microphoneChanges(): CoFlow<Unit> = changes

    override fun speakerphoneOn() = speaker

    override fun setSpeakerphone(on: Boolean) {
        speaker = on
        changed()
    }

    override fun speakerphoneChanges(): CoFlow<Unit> = changes

    override fun devices() = devices

    override fun deviceChanges(): CoFlow<Unit> = changes

    override fun mediaAccess() = mediaAllowed

    override fun media(packageName: String?): MediaInfo? {
        val candidates = sessions.filter { packageName == null || it.packageName == packageName }
        return candidates.firstOrNull { it.playing } ?: candidates.firstOrNull()
    }

    override fun mediaChanges(): CoFlow<Unit> = changes

    override fun control(command: PlayerCommand, method: PlayerMethod, packageName: String?, receiverClass: String?, seekMillis: Long?) {
        calls += "control ${command.id} ${method.id} $packageName $receiverClass $seekMillis"
    }

    override suspend fun playSound(key: String, spec: SoundSpec, wait: Boolean) {
        calls += "play ${spec.uri} ${spec.stream.id} vol=${spec.volume} speed=${spec.speed} pitch=${spec.pitch} " +
            "start=${spec.startMillis} repeat=${spec.repeat} focus=${spec.focus.id} wait=$wait"
        playing[key] = spec.uri
        if (wait) {
            try {
                awaitCancellation()
            } finally {
                playing.remove(key)
            }
        }
    }

    override fun stopSound(key: String): Double? {
        calls += "stop sound"
        return playing.remove(key)?.let { stopPosition }
    }

    override suspend fun playTone(key: String, toneId: String, stream: AudioStream, volume: Double, durationMillis: Int?, wait: Boolean) {
        calls += "tone $toneId ${stream.id} $volume $durationMillis wait=$wait"
        if (wait) {
            if (durationMillis != null) kotlinx.coroutines.delay(durationMillis.toLong()) else awaitCancellation()
        }
    }

    override fun stopTone(key: String) {
        calls += "stop tone"
    }

    override suspend fun speak(key: String, spec: SpeechSpec, wait: Boolean) {
        spoken += spec
        calls += "speak wait=$wait"
    }

    override fun stopSpeech(key: String) {
        calls += "stop speech"
    }

    override suspend fun speakToFile(spec: SpeechSpec, file: File): File {
        spoken += spec
        file.parentFile?.mkdirs()
        file.writeText("RIFF")
        return file
    }

    override fun ttsEngines() = engines

    override fun vibrate(timings: LongArray, repeat: Boolean) {
        calls += "vibrate ${timings.joinToString(",")} repeat=$repeat"
    }

    override fun stopVibration() {
        calls += "stop vibration"
    }

    override fun cameras() = cameraList

    override fun torchOn(cameraId: String) = torch[cameraId]

    override fun torchChanges(): CoFlow<Unit> = changes

    override fun setTorch(cameraId: String, on: Boolean, strength: Double?) {
        calls += "torch $cameraId $on $strength"
        torch[cameraId] = on
        changed()
    }

    override fun cameraAvailability(): CoFlow<Map<String, Boolean>> = availability
}

/** Location fed by the test: [fixes] emits updates, [known] is the last known fix. */
class FakeLocation : LocationHost {
    override var sdk = 34
    var known: LocationFix? = null
    var enabled = true
    var geocoder = true
    val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 100)
    val switches = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val requests = mutableListOf<Triple<LocationProvider, Long, Float>>()
    val mocked = mutableListOf<Triple<LocationProvider, Double, Double>>()
    var addresses = mapOf<Pair<Double, Double>, GeoAddress>()
    var places = mapOf<String, Pair<Double, Double>>()
    var lastLanguage: String? = null
    var response = ""
    val urls = mutableListOf<String>()
    var now = 1_796_846_400_000L
    var weather = WeatherConfig()

    override fun weatherConfig() = weather

    fun fix(lat: Double, lon: Double, ageMillis: Long = 0) =
        LocationFix(lat, lon, altitude = 35.0, accuracy = 12.0, timeMillis = now - ageMillis, provider = "fused")

    override fun lastKnown(provider: LocationProvider) = known

    override fun updates(provider: LocationProvider, intervalMillis: Long, minDistance: Float): CoFlow<LocationFix> {
        requests += Triple(provider, intervalMillis, minDistance)
        return fixes
    }

    override fun isEnabled(provider: LocationProvider?) = enabled

    override fun enabledChanges(): CoFlow<Unit> = switches

    override suspend fun mock(provider: LocationProvider, latitude: Double, longitude: Double) {
        mocked += Triple(provider, latitude, longitude)
    }

    override fun geocoderPresent() = geocoder

    override suspend fun reverseGeocode(latitude: Double, longitude: Double, language: String?): GeoAddress? {
        lastLanguage = language
        return addresses[latitude to longitude]
    }

    override suspend fun geocode(name: String, language: String?): Pair<Double, Double>? {
        lastLanguage = language
        return places[name]
    }

    override suspend fun httpGet(url: String): String {
        urls += url
        return response
    }

    override fun nowMillis() = now
}

/** Apps fed by the test; started intents and broadcasts are recorded. */
class FakeApps : AppHost {
    val installed = LinkedHashMap<String, AppInfo>()
    var all = listOf<AppEntry>()
    var launcher = listOf<ComponentEntry>()
    val started = mutableListOf<String>()
    val resolved = HashMap<ComponentKind, List<ComponentEntry>>()
    var preferred: ComponentEntry? = null
    var orderedResult = BroadcastResult(-1, "done", null)
    var foreground: ForegroundApp? = null
    var usageAccess = true
    var records = listOf<UsageRecord>()
    var usageQuery: String? = null
    var boots = 3
    var killAllowed = true
    var now = 1_796_846_400_000L
    val packages = MutableSharedFlow<String>(extraBufferCapacity = 100)
    val foregroundUpdates = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val broadcasts = MutableSharedFlow<ReceivedBroadcast>(extraBufferCapacity = 100)
    var lastFilter: BroadcastFilter? = null
    var sticky: ReceivedBroadcast? = null

    fun install(pkg: String, label: String = pkg) {
        installed[pkg] = AppInfo(pkg, label, 12, "1.2", 100, 200, 300, listOf("/data/app/$pkg/base.apk"))
        packages.tryEmit(pkg)
    }

    fun uninstall(pkg: String) {
        installed.remove(pkg)
        packages.tryEmit(pkg)
    }

    fun moveToFront(app: ForegroundApp?) {
        foreground = app
        foregroundUpdates.tryEmit(Unit)
    }

    private fun describe(spec: IntentSpec) = listOfNotNull(
        spec.packageName, spec.className, spec.action, spec.dataUri, spec.mimeType,
        spec.categories.takeIf { it.isNotEmpty() }?.joinToString(","),
        spec.extras?.let { ExtrasCodec.encode(it).entries.joinToString(",") { (k, v) -> "$k:${v.type.id}=${v.value}" } },
        spec.flags.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("|"),
    ).joinToString(" ")

    override fun bootCount() = boots
    override fun appInfo(packageName: String) = installed[packageName]
    override fun packageChanges(): CoFlow<String> = packages
    override fun apps() = all
    override fun launcherActivities() = launcher

    override fun startActivity(spec: IntentSpec, options: Value.Dict?, chooser: Boolean) {
        started += "activity ${describe(spec)}" + (if (chooser) " chooser" else "") + (options?.let { " options=${it.entries.keys}" } ?: "")
    }

    override fun startService(spec: IntentSpec, foreground: Boolean) {
        started += "service ${describe(spec)}" + if (foreground) " foreground" else ""
    }

    override fun sendBroadcast(spec: IntentSpec) {
        started += "broadcast ${describe(spec)}"
    }

    override suspend fun sendOrderedBroadcast(spec: IntentSpec): BroadcastResult {
        started += "ordered ${describe(spec)}"
        return orderedResult
    }

    override suspend fun awaitBroadcast(filter: BroadcastFilter, sticky: Boolean): ReceivedBroadcast {
        lastFilter = filter
        if (sticky) this.sticky?.let { return it }
        return broadcasts.first { it.action == filter.action }
    }

    override fun resolve(kind: ComponentKind, spec: IntentSpec) = resolved[kind].orEmpty()
    override fun preferredActivity(spec: IntentSpec) = preferred
    override fun hasUsageAccess() = usageAccess

    override fun foreground(): ForegroundApp? {
        if (!usageAccess) throw BlockFailure("Missing privilege \"usage access\"", "SecurityException")
        return foreground
    }

    override fun foregroundChanges(): CoFlow<Unit> = foregroundUpdates

    override fun usage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: UsageStatistic): List<UsageRecord> {
        usageQuery = "$beginMillis-$endMillis ${interval.id} ${statistic.id}"
        return records
    }

    override fun killBackground(packageName: String): Boolean {
        started += "kill background $packageName"
        return killAllowed
    }

    override fun nowMillis() = now

    val shortcuts = mutableListOf<String>()
    var pinSupported = true
    override fun pinShortcut(label: String?, icon: String?, spec: IntentSpec): String? {
        if (!pinSupported) return null
        shortcuts += "pin $label $icon ${spec.packageName} ${spec.action}"
        return "id-${shortcuts.size}"
    }
    override fun updateShortcut(id: String, label: String?, icon: String?, spec: IntentSpec): Boolean {
        shortcuts += "update $id $label"
        return id.startsWith("id-")
    }
    override fun startShortcut(shortcut: String) {
        shortcuts += "start $shortcut"
    }
}

/** Shell that records the commands and answers with [result]. */
/**
 * System switches fed by the test. A command of the privileged service that the switch accepts
 * flips the state, as on a device.
 */
class FakeSwitches(private val privileged: FakePrivileged) : SwitchHost {
    override var sdk = 36
    val state = HashMap<SystemSwitch, Boolean>()
    val missing = mutableSetOf<SystemSwitch>()
    var nightOn = false
    var nightDirect = false
    var direct = false
    var defaultSub: Int? = 1
    /** Commands (joined by blanks) that switch for real; others "run" but change nothing. */
    val working = mutableSetOf<String>()
    private val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

    init {
        privileged.onExec = { command ->
            val line = command.joinToString(" ")
            if (line in working) {
                for (s in SystemSwitch.entries) {
                    for (on in listOf(true, false)) {
                        if (SwitchCommands.candidates(s, on, sdk).any { it == command }) set(s, on)
                    }
                }
                if (command.take(3) == listOf("cmd", "uimode", "night")) setNight(command[3] == "yes")
            }
        }
    }

    fun set(switch: SystemSwitch, on: Boolean) {
        state[switch] = on
        updates.tryEmit(Unit)
    }

    fun setNight(on: Boolean) {
        nightOn = on
        updates.tryEmit(Unit)
    }

    override fun available(switch: SystemSwitch) = switch !in missing
    override fun isEnabled(switch: SystemSwitch, subscriptionId: Int?) = state[switch] == true
    override fun changes(switch: SystemSwitch): CoFlow<Unit> = updates
    override fun defaultDataSubscription() = defaultSub
    override suspend fun setDirect(switch: SystemSwitch, enabled: Boolean): Boolean {
        if (!direct) return false
        set(switch, enabled)
        return true
    }
    override fun nightActive() = nightOn
    override fun nightChanges(): CoFlow<Unit> = updates
    override suspend fun setNightDirect(mode: NightMode): Boolean {
        if (!nightDirect) return false
        setNight(mode == NightMode.ON)
        return true
    }
}

/** Battery, power and display state fed by the test; records wake locks. */
class FakePower : PowerHost {
    var battery = BatteryState(level = 50)
    var properties = BatteryProperties()
    var interactive = true
    var dozing = false
    var display: Int? = 2
    var boots = 7
    val locks = HashMap<String, String>()
    private val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

    fun update(change: FakePower.() -> Unit) {
        change()
        updates.tryEmit(Unit)
    }

    override fun battery() = battery
    override fun batteryChanges(): CoFlow<Unit> = updates
    override fun properties() = properties
    override fun interactive() = interactive
    override fun interactiveChanges(): CoFlow<Unit> = updates
    override fun dozing() = dozing
    override fun dozeChanges(): CoFlow<Unit> = updates
    override fun displayState(displayId: Int?) = if (displayId == null || displayId == 0) display else null
    override fun displayChanges(): CoFlow<Unit> = updates
    override fun bootCount() = boots
    override fun keepAwake(key: String, cpu: CpuAwake, wifi: WifiAwake, illuminate: Boolean) {
        if (cpu == CpuAwake.ALLOW_SLEEP && wifi == WifiAwake.ALLOW_SLEEP) locks.remove(key) else locks[key] = "${cpu.id} ${wifi.id} $illuminate"
    }
}

class FakeShell : ShellHost {
    val commands = mutableListOf<Pair<List<String>, String?>>()
    var result = ShellResult(0, "", "")

    override suspend fun exec(command: List<String>, directory: String?): ShellResult {
        commands += command to directory
        return result
    }
}

/** Privileged service in [state]; records the commands and Bluetooth calls. */
class FakePrivileged : PrivilegedHost {
    var state = PrivilegedState.READY
    val commands = mutableListOf<Pair<List<String>, String?>>()
    val bluetoothCalls = mutableListOf<String>()
    var result = ShellResult(0, "", "")
    var bluetoothResult = true

    override fun state() = state

    var onExec: (List<String>) -> Unit = {}

    override suspend fun exec(command: List<String>, directory: String?): ShellResult {
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        commands += command to directory
        onExec(command)
        return result
    }

    override suspend fun bluetooth(op: PrivilegedBtOp, profile: Int, address: String?, flag: Boolean): Boolean {
        bluetoothCalls += "$op $profile $address $flag"
        return bluetoothResult
    }

    val systemCalls = mutableListOf<String>()

    override suspend fun system(op: PrivilegedSysOp, arg: String, flag: Int) {
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        systemCalls += "$op $arg $flag"
    }

    val systemResults = mutableMapOf<PrivilegedSysOp, String?>()

    override suspend fun systemResult(op: PrivilegedSysOp, arg: String, flag: Int): String? {
        system(op, arg, flag)
        return systemResults[op]
    }
}

/**
 * Sensors fed by the test. Value sensors replay their current value to a new collector, as
 * on-change sensors report at registration; event sensors (steps, acceleration) don't.
 */
class FakeSensors : SensorHost {
    val available = SensorKind.entries.toMutableSet()
    private val current = HashMap<SensorKind, FloatArray>()
    private val updates = MutableSharedFlow<Pair<SensorKind, SensorReading>>(extraBufferCapacity = 10_000)
    private val active = HashMap<SensorKind, Int>()
    private val motion = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val speedUpdates = MutableSharedFlow<Float>(extraBufferCapacity = 100)
    var time = 1_796_846_400_000L
    var screen = false
    var motionWaiting = false
        private set

    /** Number of collectors of [kind] right now. */
    fun listening(kind: SensorKind) = active[kind] ?: 0

    fun emit(kind: SensorKind, vararg values: Float) {
        if (kind !in EVENT_SENSORS) current[kind] = values
        updates.tryEmit(kind to SensorReading(values, time))
    }

    fun move() { motion.tryEmit(Unit) }
    fun speed(metersPerSecond: Float) { speedUpdates.tryEmit(metersPerSecond) }

    override fun has(kind: SensorKind) = kind in available

    val powers = HashMap<SensorKind, Double>()

    override fun power(kind: SensorKind) = powers[kind]?.takeIf { kind in available }

    override fun readings(kind: SensorKind, periodMicros: Int): CoFlow<SensorReading> = flow {
        if (kind !in available) throw BlockFailure("No ${kind.label} sensor")
        active[kind] = listening(kind) + 1
        try {
            current[kind]?.let { emit(SensorReading(it, time)) }
            emitAll(updates.filter { it.first == kind }.map { it.second })
        } finally {
            active[kind] = listening(kind) - 1
        }
    }

    override suspend fun significantMotion() {
        motionWaiting = true
        try {
            motion.first()
        } finally {
            motionWaiting = false
        }
    }

    override fun speeds(intervalMillis: Long): CoFlow<Float> = speedUpdates
    override fun screenOn() = screen

    private companion object {
        val EVENT_SENSORS = setOf(SensorKind.STEP_DETECTOR, SensorKind.ACCELEROMETER, SensorKind.LINEAR_ACCELERATION, SensorKind.GYROSCOPE)
    }
}

/**
 * Bluetooth driven by the test: [on], [paired] and [connectedNow] are the state; [enabled] and
 * [events] emit changes; the results of the system-only calls are configurable.
 */
class FakeBluetooth : BluetoothHost {
    var present = true
    var on = true
    val paired = mutableListOf<BtDevice>()
    val others = mutableListOf<BtDevice>()
    val connectedNow = mutableListOf<BtDevice>()
    val enabled = MutableSharedFlow<Boolean>()
    val events = MutableSharedFlow<BtConnectionEvent>()
    val calls = mutableListOf<String>()
    var accept = true
    var scanResult = emptyList<BtDevice>()
    var gatt: GattValue? = null
    var tethering = false
    var sco = false
    var userAcceptsEnable = true

    override fun available() = present
    override fun isEnabled() = present && on
    override fun enabledChanges(): CoFlow<Boolean> = enabled

    override suspend fun setEnabled(enabled: Boolean) {
        calls += "setEnabled $enabled"
        if (!userAcceptsEnable) throw BlockFailure("Bluetooth wasn't switched on")
        on = enabled
    }

    override fun paired(): List<BtDevice> = paired.toList()
    override fun device(address: String): BtDevice? =
        (paired + others).firstOrNull { it.address.equals(address, ignoreCase = true) } ?: BtDevice(address.uppercase(), null)

    override suspend fun connected(): List<BtDevice> = connectedNow.toList()
    override fun connectionEvents(): CoFlow<BtConnectionEvent> = events

    override suspend fun connect(device: BtDevice, profile: BtProfile, wait: Boolean): Boolean {
        calls += "connect ${device.address} ${profile.id} wait=$wait"
        return accept
    }

    override suspend fun disconnect(device: BtDevice, profile: BtProfile): Boolean {
        calls += "disconnect ${device.address} ${profile.id}"
        return accept
    }

    override suspend fun pair(device: BtDevice): Boolean {
        calls += "pair ${device.address}"
        if (accept) paired += device.copy(paired = true)
        return accept
    }

    override suspend fun unpair(device: BtDevice): Boolean {
        calls += "unpair ${device.address}"
        if (accept) paired.removeAll { it.address == device.address }
        return accept
    }

    override suspend fun scan(mode: BtScanMode, filters: List<BtScanFilter>, connectableOnly: Boolean): List<BtDevice> {
        calls += "scan ${mode.id}"
        return scanResult
    }

    override fun discover(): CoFlow<BtDevice> = flow { (paired + others).forEach { emit(it) } }

    override suspend fun gattRead(device: BtDevice, target: GattTarget, notify: Boolean): GattValue? {
        calls += "gatt ${device.address} ${target.service} ${target.characteristic} notify=$notify"
        return gatt
    }

    override suspend fun tetheringOn() = tethering

    override suspend fun setTethering(enabled: Boolean) {
        if (!accept) throw BlockFailure("Need BLUETOOTH_PRIVILEGED", "SecurityException")
        tethering = enabled
    }

    override suspend fun setActive(device: BtDevice?, profile: BtProfile): Boolean {
        calls += "active ${device?.address} ${profile.id}"
        return accept
    }

    override suspend fun startSco(keepEnabled: Boolean) {
        calls += "sco on keep=$keepEnabled"
        sco = true
    }

    override fun stopSco() {
        calls += "sco off"
        sco = false
    }
}

/** Engine with all FlowPilot blocks on the test scheduler; clock starts 2026-12-09T20:00:00Z. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.engineWith(fakes: Fakes, ai: AiHost = AiHost.NONE, agent: AgentHost = AgentHost.NONE): FlowEngine {
    val scope = CoroutineScope(SupervisorJob())
    backgroundScope.coroutineContext.job.invokeOnCompletion { scope.cancel() }
    val dispatcher = StandardTestDispatcher(testScheduler)
    return FlowEngine(
        registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts.copy(io = dispatcher), fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras, fakes.server, fakes.entries, fakes.interfaces, fakes.nfc, fakes.screening, fakes.share, fakes.profiles, fakes.launch, fakes.plugins, fakes.adb, ai, agent),
        parentScope = scope,
        dispatcher = dispatcher,
        clock = EngineClock { 1_796_846_400_000L + testScheduler.currentTime },
        settings = EngineSettings(zone = ZoneId.of("UTC"), locale = Locale.US),
    )
}

fun expr(source: String): ParamValue = ParamValue.Expr(source)
fun fixed(text: String): ParamValue = ParamValue.Fixed.text(text)
fun fixed(number: Number): ParamValue = ParamValue.Fixed.number(number)
fun fixed(value: Boolean): ParamValue = ParamValue.Fixed.bool(value)

fun block(
    id: Int,
    type: String,
    vararg exits: Pair<Port, Int>,
    params: Map<String, ParamValue> = emptyMap(),
    outputs: Map<String, String> = emptyMap(),
    proceed: String? = null,
) = Block(id = id, type = type, params = params, outputs = outputs, exits = exits.toMap(), proceed = proceed)

fun begin(id: Int, next: Int) = block(id, "flow.flow_beginning", Port.GO to next)

fun log(id: Int, message: String, next: Int? = null) = block(
    id, "flow.log_append", *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
    params = mapOf("message" to fixed(message)),
)

fun testFlow(vararg blocks: Block) = Flow(id = "flow-1", title = "Test", blocks = blocks.toList())

/** Messages of Log append blocks (block entries and fiber lines left out). */
fun FlowEngine.appended(flowId: String = "flow-1"): List<String> =
    log.entries(flowId).filter { !it.entered && !it.message.startsWith("Fiber ") && !it.message.startsWith("Stopped") }
        .map { it.message }

/** Calendars and event occurrences set by the test; added events are recorded. */
class FakeCalendar : CalendarHost {
    val calendarList = mutableListOf<CalendarInfo>()
    val added = mutableListOf<NewCalendarEvent>()
    val events = mutableMapOf<String, CalendarEvent>()
    var instanceList = listOf<EventInstance>()
    val ranges = mutableListOf<Triple<String?, Long, Long>>()
    val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    override fun calendars() = calendarList.toList()

    override fun addEvent(event: NewCalendarEvent): String {
        added += event
        return "content://com.android.calendar/events/${added.size}"
    }

    override fun event(uri: String) = events[uri]

    override fun instances(calendarUri: String?, fromMillis: Long, toMillis: Long): List<EventInstance> {
        ranges += Triple(calendarUri, fromMillis, toMillis)
        return instanceList.filter { it.beginMillis <= toMillis && it.endMillis >= fromMillis }
    }

    override fun changes(): CoFlow<Unit> = changed
}

/** Contacts as a list; [find] matches like the Android host (globs for names). */
class FakeContacts : ContactHost {
    val list = mutableListOf<ContactDetails>()
    val lookups = mutableListOf<Pair<String, ContactValueType>>()

    override fun find(value: String, type: ContactValueType): ContactDetails? {
        lookups += value to type
        return list.firstOrNull { c ->
            when (type) {
                ContactValueType.PHONE -> c.phone?.filter(Char::isDigit) == value.filter(Char::isDigit)
                ContactValueType.EMAIL -> c.email.equals(value, ignoreCase = true)
                ContactValueType.NAME -> globMatches(value, c.displayName)
                ContactValueType.NICKNAME -> globMatches(value, c.nickname)
                ContactValueType.URI -> c.uri == value
            }
        }
    }
}

/** Provider writes recorded; [callResult] answers calls. */
class FakeProvider : ProviderHost {
    val inserted = mutableListOf<Pair<String, Map<String, Any?>>>()
    val updated = mutableListOf<List<Any?>>()
    val deleted = mutableListOf<List<Any?>>()
    val calls = mutableListOf<List<Any?>>()
    var count = 3
    var callResult: Value = Value.Dict()

    override fun insert(uri: String, values: Map<String, Any?>): String? {
        inserted += uri to values
        return "$uri/${inserted.size}"
    }

    override fun update(uri: String, values: Map<String, Any?>, where: String?, whereArgs: List<String>): Int {
        updated += listOf(uri, values, where, whereArgs)
        return count
    }

    override fun delete(uri: String, where: String?, whereArgs: List<String>): Int {
        deleted += listOf(uri, where, whereArgs)
        if (uri.startsWith("content://sms")) throw BlockFailure("Only the default messaging app may change SMS", "SecurityException")
        return count
    }

    override fun call(authority: String, method: String, arg: String?, extras: Value.Dict?): Value {
        calls += listOf(authority, method, arg, extras)
        return callResult
    }
}

/** Database answers set by the test; statements recorded. */
class FakeDatabase : DatabaseHost {
    var result = QueryResult(emptyList(), emptyList())
    val statements = mutableListOf<Triple<File, String?, List<Any?>>>()
    var modified = 2L

    override fun query(file: File, statement: String?, args: List<Any?>, maxRows: Int): QueryResult {
        statements += Triple(file, statement, args)
        return result.copy(rows = result.rows.take(maxRows))
    }

    override fun modify(file: File, statement: String?, args: List<Any?>, lastInsertId: Boolean): Long {
        statements += Triple(file, statement, args)
        if (!file.exists()) file.writeBytes(ByteArray(0))
        return if (lastInsertId) 42 else modified
    }
}

/** Next alarm clock set by the test with [changeNext]; alarms and timers recorded. */
class FakeClock : ClockHost {
    var next: Long? = null
    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val alarms = mutableListOf<AlarmSpec>()
    val timers = mutableListOf<Pair<Int, String?>>()

    fun changeNext(millis: Long?) {
        next = millis
        changed.tryEmit(Unit)
    }

    override fun nextAlarmMillis() = next
    override fun nextAlarmChanges(): CoFlow<Unit> = changed
    override fun addAlarm(alarm: AlarmSpec) {
        alarms += alarm
    }
    override fun addTimer(seconds: Int, label: String?) {
        timers += seconds to label
    }
}

/** Sync settings by target; the master switch is the all-null target. */
class FakeSync : SyncHost {
    val states = mutableMapOf<SyncTarget, Boolean>()
    val requests = mutableListOf<SyncTarget>()
    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 16)

    fun set(target: SyncTarget, enabled: Boolean) {
        states[target] = enabled
        changed.tryEmit(Unit)
    }

    override fun request(target: SyncTarget) {
        requests += target
    }
    override fun enabled(target: SyncTarget) = states[target] ?: false
    override fun setEnabled(target: SyncTarget, enabled: Boolean) = set(target, enabled)
    override fun changes(): CoFlow<Unit> = changed
}

/** Do Not Disturb, ringtones, input methods, language, wallpaper and profiles changed by the test. */
class FakeSystemSettings : SystemSettingsHost {
    var filter = 1
    val filterChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    var policy = NotificationPolicy(categories = 8 or 16, callSenders = 1, messageSenders = 0, conversationSenders = 2, suppressedEffects = 4 or 8)
    val policyUpdates = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val ringtones = HashMap<Int, String?>()
    var methods = listOf(
        InputMethodEntry("com.example.kbd/.Ime", "Example keyboard", 11, "English (US)"),
        InputMethodEntry("com.example.kbd/.Ime", "Example keyboard", 22, "German"),
        InputMethodEntry("org.voice/.Voice", "Voice input", null, null),
    )
    var lastMethodQuery: Pair<Boolean, Boolean>? = null
    var lang = "en-US"
    val langChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val properties = HashMap<String, String>()
    var colors: WallpaperColorInfo? = WallpaperColorInfo("RGB", listOf(0.5, 0.25, 1.0), listOf(0.0, 0.0, 0.0), null)
    var lockColors: WallpaperColorInfo? = null
    val colorChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    val wallpaperCalls = mutableListOf<String>()
    var profile: SystemProfile? = SystemProfile("0230226d-0d05-494a-a9bd-d222a1117655", "Default")
    var profilesSupported = true
    val profileUpdates = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
    var policyAccess = true

    override fun interruptionFilter() = filter
    override fun setInterruptionFilter(filter: Int) {
        if (!policyAccess) throw BlockFailure("Missing privilege \"access Do Not Disturb\"", "SecurityException")
        this.filter = filter
        filterChanges.tryEmit(Unit)
    }
    override fun interruptionChanges(): kotlinx.coroutines.flow.Flow<Unit> = filterChanges
    override fun notificationPolicy() = policy
    override fun setNotificationPolicy(policy: NotificationPolicy) {
        if (!policyAccess) throw BlockFailure("Missing privilege \"access Do Not Disturb\"", "SecurityException")
        this.policy = policy
        policyUpdates.tryEmit(Unit)
    }
    override fun policyChanges(): kotlinx.coroutines.flow.Flow<Unit> = policyUpdates
    override fun ringtone(type: Int) = ringtones[type]
    override fun setRingtone(type: Int, uri: String?) {
        ringtones[type] = uri
    }
    override fun inputMethods(enabledOnly: Boolean, subtypes: Boolean): List<InputMethodEntry> {
        lastMethodQuery = enabledOnly to subtypes
        return if (subtypes) methods else methods.distinctBy { it.id }.map { it.copy(subtype = null, subtypeLabel = null) }
    }
    override fun language() = lang
    override fun languageChanges(): kotlinx.coroutines.flow.Flow<Unit> = langChanges
    override suspend fun systemProperty(name: String) = properties[name]
    override fun wallpaperColors(lock: Boolean) = if (lock) lockColors ?: colors else colors
    override fun wallpaperColorChanges(): kotlinx.coroutines.flow.Flow<Unit> = colorChanges
    override suspend fun setWallpaperImage(uri: String?, file: File?, lock: Boolean) {
        wallpaperCalls += "${uri ?: file?.path ?: "clear"} ${if (lock) "lock" else "system"}"
    }
    private fun requireProfiles() {
        if (!profilesSupported) throw BlockFailure("System profiles aren't supported on this device", "UnsupportedOperationException")
    }
    override fun activeProfile(): SystemProfile? {
        requireProfiles()
        return profile
    }
    override fun setActiveProfile(uuid: String) {
        requireProfiles()
        profile = SystemProfile(uuid, "Profile $uuid")
        profileUpdates.tryEmit(Unit)
    }
    override fun profileChanges(): kotlinx.coroutines.flow.Flow<Unit> = profileUpdates
}

/** Feature statistics, logins, channels, media buttons, floating buttons and tiles driven by the test. */
class FakeExtraUi : ExtraUiHost {
    var now = 1_796_846_400_000L
    val featureQueries = mutableListOf<String>()
    var stats = listOf(
        FeatureStat(3, 60_000, 1_796_840_000_000L, 1_796_760_000_000L, 1_796_846_400_000L),
        FeatureStat(2, 30_000, 1_796_830_000_000L, 1_796_700_000_000L, 1_796_760_000_000L),
    )
    var loginWatch = true
    val logins = MutableSharedFlow<LoginEvent>(extraBufferCapacity = 10)
    var channelList = listOf(ChannelInfo("flow", "Flow", "Notifications of flows"), ChannelInfo("alerts", "Alerts", null))
    val mediaWaits = mutableListOf<Pair<Set<Int>, Boolean>>()
    val mediaPresses = kotlinx.coroutines.channels.Channel<Int>(10)
    val floating = mutableListOf<Pair<String?, Int>>()
    val floatingClicks = kotlinx.coroutines.channels.Channel<Unit>(10)
    val tiles = mutableListOf<TileSpec>()
    val tileClicks = kotlinx.coroutines.channels.Channel<Int?>(10)

    override fun featureUsage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: FeatureStatistic): List<FeatureStat> {
        featureQueries += "$beginMillis $endMillis ${interval.id} ${statistic.id}"
        return stats
    }
    override fun nowMillis() = now
    override fun checkLoginWatch() {
        if (!loginWatch) throw BlockFailure("FlowPilot isn't a device administrator", "SecurityException")
    }
    override fun loginEvents(): kotlinx.coroutines.flow.Flow<LoginEvent> = logins
    override fun channels() = channelList
    override suspend fun awaitMediaButton(keyCodes: Set<Int>, override: Boolean): Int {
        mediaWaits += keyCodes to override
        while (true) {
            val code = mediaPresses.receive()
            if (keyCodes.isEmpty() || code in keyCodes) return code
        }
    }
    override suspend fun floatingButton(iconUri: String?, color: Int) {
        floating += iconUri to color
        floatingClicks.receive()
    }
    override suspend fun tile(spec: TileSpec): Int? {
        tiles += spec
        return tileClicks.receive()
    }
}

class FakeCredentials : CredentialHost {
    val accounts = linkedMapOf<String, Credentials>()

    override fun put(name: String, username: String, password: String) {
        accounts[name] = Credentials(username, password)
    }

    override fun get(name: String): Credentials? = accounts[name]
}

/** A work profile and package uids set by the test. */
class FakeProfiles : ProfileHost {
    var inWorkProfile = false
    var profile: WorkProfile? = WorkProfile(10, quietMode = false)
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val requests = mutableListOf<Pair<Boolean, Boolean>>()
    var requestResult = true
    val uids = mutableMapOf<String, Int>()
    override fun runsInWorkProfile() = inWorkProfile
    override fun workProfile() = profile
    override suspend fun awaitQuietModeChange() {
        changes.first()
    }
    override suspend fun requestQuietMode(enable: Boolean, noCredentials: Boolean): Boolean {
        requests += enable to noCredentials
        return requestResult
    }
    override fun packageUid(packageName: String) = uids[packageName]
}

/** Plug-ins answering as the test sets them; fired settings are recorded with replaced texts. */
class FakePlugins : PluginHost {
    val fired = mutableListOf<String>()
    val queried = mutableListOf<String>()
    val answers = ArrayDeque<PluginAnswer>()
    val requestFlow = MutableSharedFlow<PluginRequest>(extraBufferCapacity = 16)
    override fun plugins(kind: PluginKind) = listOf(PluginInfo("com.example.plugin", "com.example.plugin.Edit", "Example"))
    override fun editIntent(kind: PluginKind, plugin: PluginInfo): Any = "edit ${plugin.editClass}"
    override fun editResult(data: Any?) = (data as? String)?.let { PluginConfig(it, "blurb") }
    override suspend fun fire(packageName: String, bundle: String, replace: (String) -> String) {
        fired += "$packageName ${replace(bundle)}"
    }
    override suspend fun query(packageName: String, bundle: String, replace: (String) -> String, passThrough: Any?): PluginAnswer {
        queried += "$packageName ${replace(bundle)} $passThrough"
        return answers.removeFirstOrNull() ?: PluginAnswer(PluginState.UNKNOWN, emptyMap())
    }
    override fun requests() = requestFlow
}

/** A JVM RSA key for ADB tests. */
class FakeAdb : AdbHost {
    val pair: java.security.KeyPair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val aliases = mutableListOf<String?>()
    override fun key(alias: String?): AdbKey {
        aliases += alias
        return object : AdbKey {
            override val publicKey = pair.public as java.security.interfaces.RSAPublicKey
            override fun sign(token: ByteArray): ByteArray = java.security.Signature.getInstance("NONEwithRSA").run {
                initSign(pair.private)
                update(AdbKey.SHA1_PREFIX + token)
                sign()
            }
        }
    }
}

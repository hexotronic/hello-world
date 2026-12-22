package app.flowpilot.screenshots

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import app.flowpilot.blocks.AndroidBlocks
import app.flowpilot.blocks.CallEvent
import app.flowpilot.blocks.CallState
import app.flowpilot.blocks.MessagingHost
import app.flowpilot.blocks.OperatorInfo
import app.flowpilot.blocks.PhoneHost
import app.flowpilot.blocks.PhoneHosts
import app.flowpilot.blocks.SimInfo
import app.flowpilot.blocks.SmsMessage
import app.flowpilot.blocks.SmsWait
import app.flowpilot.blocks.SubscriptionUsage
import app.flowpilot.blocks.ChoiceItem
import app.flowpilot.blocks.ClipboardHost
import app.flowpilot.blocks.DialogHost
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.InputTypes
import app.flowpilot.blocks.NotificationHost
import app.flowpilot.blocks.NotificationSpec
import app.flowpilot.blocks.SystemHost
import app.flowpilot.blocks.ToastHost
import app.flowpilot.blocks.ToastWait
import app.flowpilot.blocks.UiHosts
import app.flowpilot.blocks.UiOrigin
import app.flowpilot.data.FlowSummary
import app.flowpilot.ui.dialog.DialogContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import java.time.ZoneId
import app.flowpilot.editor.BlockEditorDialog
import app.flowpilot.editor.BlockPickerDialog
import app.flowpilot.editor.FlowEditorActions
import app.flowpilot.editor.FlowEditorController
import app.flowpilot.editor.FlowEditorScreen
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FiberInfo
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.settings.SettingsState
import app.flowpilot.ui.runtime.FlowRuntimeScreen
import app.flowpilot.ui.runtime.RuntimeState
import app.flowpilot.ui.settings.SettingsScreen
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import app.flowpilot.ui.detail.DetailContent
import app.flowpilot.ui.detail.FlowDetailScreen
import app.flowpilot.ui.detail.FlowDetailState
import app.flowpilot.ui.list.FlowListItem
import app.flowpilot.ui.list.FlowListScreen
import app.flowpilot.ui.list.FlowListState
import app.flowpilot.ui.list.FlowSort
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * Renders the main screens with sample data so the UI can be reviewed without a device. The app
 * is always dark. Images: app/build/outputs/roborazzi/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** The blocks only describe themselves here, so the platform hosts are never called. */
    private object NoHosts : DialogHost, NotificationHost, ToastHost, ClipboardHost, SystemHost {
        override suspend fun show(origin: UiOrigin, request: DialogRequest, channel: String?, showWindow: Boolean) = DialogResult.Cancelled
        override fun idFor(fiberUri: String) = 1
        override fun post(id: Int, origin: UiOrigin, spec: NotificationSpec) = Unit
        override suspend fun awaitResponse(id: Int) = false
        override suspend fun awaitAction(id: Int, labels: List<String>): Int? = null
        override fun cancel(id: Int) = Unit
        override suspend fun show(message: String, long: Boolean, wait: ToastWait) = Unit
        override suspend fun read(): String? = null
        override suspend fun awaitChange() = Unit
        override fun write(text: String?, html: String?, uri: String?, mimeType: String?, label: String?, sensitive: Boolean) = Unit
        override fun timeZone(): ZoneId = ZoneId.of("UTC")
        override suspend fun awaitTimeZoneChange(): ZoneId = timeZone()
    }

    private object NoPhone : PhoneHost, MessagingHost {
        override fun callState(subscriptionId: Int?) = CallState.IDLE
        override fun callEvents(): kotlinx.coroutines.flow.Flow<CallEvent> = emptyFlow()
        override fun sameNumber(a: String, b: String) = a == b
        override fun isEmergencyNumber(number: String) = false
        override fun placeCall(number: String, subscriptionId: Int?) = Unit
        override fun dial(number: String, subscriptionId: Int?) = Unit
        override fun endCall() = false
        override fun answerCall() = Unit
        override suspend fun ussd(request: String, subscriptionId: Int?) = ""
        override fun operator(subscriptionId: Int?) = OperatorInfo(null, null, null)
        override fun roaming(subscriptionId: Int?) = false
        override fun serviceChanges(subscriptionId: Int?): kotlinx.coroutines.flow.Flow<Unit> = emptyFlow()
        override fun subscriptions() = emptyList<SimInfo>()
        override fun defaultSubscription(usage: SubscriptionUsage): Int? = null
        override fun defaultSubscriptionChanges(): kotlinx.coroutines.flow.Flow<Unit> = emptyFlow()
        override fun divide(message: String) = listOf(message)
        override suspend fun sendSms(number: String, subscriptionId: Int?, parts: List<String>, wait: SmsWait) = Unit
        override fun received(): kotlinx.coroutines.flow.Flow<SmsMessage> = emptyFlow()
        override fun sent(): kotlinx.coroutines.flow.Flow<SmsMessage> = emptyFlow()
        override fun composeSms(number: String?, message: String?, packageName: String?) = Unit
        override fun composeEmail(to: List<String>, cc: List<String>, bcc: List<String>, subject: String?, body: String?, packageName: String?) = Unit
        override suspend fun sendMms(pdu: ByteArray, subscriptionId: Int?) = Unit
        override fun composeMms(number: String?, subject: String?, message: String?, attachment: java.io.File?, mimeType: String?, packageName: String?) = Unit
    }

    /** Package 4 platform services that do nothing (only the block definitions are needed). */
    private object NoContent : app.flowpilot.blocks.StorageHost, app.flowpilot.blocks.ContentHost,
        app.flowpilot.blocks.SettingsHost, app.flowpilot.blocks.DriveHost, app.flowpilot.blocks.CredentialHost {
        override val root = java.io.File("/storage/emulated/0")
        override fun put(name: String, username: String, password: String) = Unit
        override fun get(name: String): app.flowpilot.blocks.Credentials? = null
        override fun checkAccess() = Unit
        override suspend fun awaitChange(file: java.io.File) = awaitCancellation()
        override fun open(uri: String): java.io.InputStream = throw java.io.FileNotFoundException(uri)
        override fun info(uri: String) = app.flowpilot.blocks.ContentInfo(null, null)
        override fun openOutput(uri: String, mode: String): java.io.OutputStream = throw java.io.FileNotFoundException(uri)
        override fun query(
            uri: String, columns: List<String>?, where: String?, whereArgs: List<String>, orderBy: String?, offset: Int, limit: Int,
        ) = app.flowpilot.blocks.QueryResult(emptyList(), emptyList())
        override fun view(uri: String, mimeType: String?, packageName: String?, chooser: Boolean) = Unit
        override suspend fun awaitChange(uri: String, descendants: Boolean): String = awaitCancellation()
        override fun mimeTypeOf(fileName: String): String? = null
        override fun get(category: app.flowpilot.blocks.SettingCategory, name: String): String? = null
        override fun put(category: app.flowpilot.blocks.SettingCategory, name: String, value: String?) = Unit
        override fun changes(category: app.flowpilot.blocks.SettingCategory, name: String) = emptyFlow<Unit>()
        override fun ringerMode() = app.flowpilot.blocks.RingerMode.NORMAL
        override fun setRingerMode(mode: app.flowpilot.blocks.RingerMode) = Unit
        override fun ringerModeChanges() = emptyFlow<Unit>()
        override suspend fun api(account: String?): app.flowpilot.blocks.DriveApi = awaitCancellation()
    }

    private val registry: BlockRegistry = AndroidBlocks.registry(
        UiHosts(NoHosts, NoHosts, NoHosts, NoHosts, NoHosts),
        PhoneHosts(NoPhone, NoPhone, { _, _ -> true }, object : app.flowpilot.blocks.CellHost {
            override fun signalLevel(subscriptionId: Int?): Int? = null
            override fun signalChanges(subscriptionId: Int?) = emptyFlow<Unit>()
            override suspend fun cells(subscriptionId: Int?) = emptyList<app.flowpilot.blocks.CellTower>()
            override fun serviceState(subscriptionId: Int?): app.flowpilot.blocks.MobileServiceState? = null
        }),
        app.flowpilot.blocks.ContentHosts(NoContent, NoContent, NoContent, NoContent, NoContent),
        NoSensors,
        NoBluetooth,
        app.flowpilot.blocks.ShellHosts(NoPrivileged, NoPrivileged),
        NoSwitches,
        NoPower,
        NoApps,
        NoLocation,
        NoAudio,
        NoNet,
        NoMedia,
        NoCamera,
        app.flowpilot.blocks.PersonalHosts(NoPersonal, NoPersonal, NoPersonal, NoPersonal, NoPersonal, NoPersonal),
        app.flowpilot.blocks.DeviceUiHosts(NoDeviceUi, NoDeviceUi),
        app.flowpilot.blocks.AccessibilityHosts(NoA11y, NoA11y, NoA11y),
        app.flowpilot.blocks.SystemSettingsHosts(NoSystemSettings, app.flowpilot.blocks.ShellHosts(NoPrivileged, NoPrivileged)),
        app.flowpilot.blocks.ExtraUiHosts(NoExtraUi, app.flowpilot.blocks.ShellHosts(NoPrivileged, NoPrivileged)),
    )

    /** No statistics, logins, media buttons, floating buttons or tiles; one channel. */
    private object NoExtraUi : app.flowpilot.blocks.ExtraUiHost {
        override fun featureUsage(beginMillis: Long, endMillis: Long, interval: app.flowpilot.blocks.UsageInterval, statistic: app.flowpilot.blocks.FeatureStatistic) =
            emptyList<app.flowpilot.blocks.FeatureStat>()
        override fun nowMillis() = 0L
        override fun checkLoginWatch() = Unit
        override fun loginEvents() = emptyFlow<app.flowpilot.blocks.LoginEvent>()
        override fun channels() = listOf(app.flowpilot.blocks.ChannelInfo("flow", "Flow", null))
        override suspend fun awaitMediaButton(keyCodes: Set<Int>, override: Boolean): Int = awaitCancellation()
        override suspend fun floatingButton(iconUri: String?, color: Int): Unit = awaitCancellation()
        override suspend fun tile(spec: app.flowpilot.blocks.TileSpec): Int? = null
    }

    /** Do Not Disturb off, default policy, no keyboards, English, no wallpaper colors, no profiles. */
    private object NoSystemSettings : app.flowpilot.blocks.SystemSettingsHost {
        override fun interruptionFilter() = 1
        override fun setInterruptionFilter(filter: Int) = Unit
        override fun interruptionChanges() = emptyFlow<Unit>()
        override fun notificationPolicy() = app.flowpilot.blocks.NotificationPolicy(0, 0, 0, 0, 0)
        override fun setNotificationPolicy(policy: app.flowpilot.blocks.NotificationPolicy) = Unit
        override fun policyChanges() = emptyFlow<Unit>()
        override fun ringtone(type: Int): String? = null
        override fun setRingtone(type: Int, uri: String?) = Unit
        override fun inputMethods(enabledOnly: Boolean, subtypes: Boolean) = emptyList<app.flowpilot.blocks.InputMethodEntry>()
        override fun language() = "en-US"
        override fun languageChanges() = emptyFlow<Unit>()
        override suspend fun systemProperty(name: String): String? = null
        override fun wallpaperColors(lock: Boolean): app.flowpilot.blocks.WallpaperColorInfo? = null
        override fun wallpaperColorChanges() = emptyFlow<Unit>()
        override suspend fun setWallpaperImage(uri: String?, file: java.io.File?, lock: Boolean) = Unit
        override fun activeProfile(): app.flowpilot.blocks.SystemProfile? = null
        override fun setActiveProfile(uuid: String) = Unit
        override fun profileChanges() = emptyFlow<Unit>()
    }

    /** Accessibility service off: no screen content, no events; the bars are shown. */
    private object NoA11y : app.flowpilot.blocks.AccessibilityHost, app.flowpilot.blocks.LockHost, app.flowpilot.blocks.SystemBarHost {
        override fun checkAccess() = Unit
        override fun snapshot(schema: app.flowpilot.blocks.UiSchema, packageName: String?, displayId: Int, strict: Boolean): app.flowpilot.blocks.UiSnapshot? = null
        override fun layoutChanges(packageName: String?) = emptyFlow<Unit>()
        override fun performGlobal(action: app.flowpilot.blocks.GlobalAction) = false
        override suspend fun perform(node: app.flowpilot.blocks.UiNode, action: app.flowpilot.blocks.NodeAction, argX: app.flowpilot.expression.Value, argY: app.flowpilot.expression.Value) = false
        override suspend fun gesture(gesture: app.flowpilot.blocks.TouchGesture) = false
        override suspend fun awaitKey(filter: app.flowpilot.blocks.KeyFilter): app.flowpilot.blocks.KeyPress = awaitCancellation()
        override fun sendKey(action: app.flowpilot.blocks.KeySendAction, keyCode: Int, meta: Int) = false
        override fun sendText(text: String) = false
        override fun textEdits() = emptyFlow<app.flowpilot.blocks.TextEdit>()
        override fun toasts() = emptyFlow<app.flowpilot.blocks.PostedToast>()
        override fun softKeyboardVisible() = false
        override fun splitScreen() = false
        override fun windowChanges() = emptyFlow<Unit>()
        override fun fingerprintGestures() = emptyFlow<app.flowpilot.blocks.FingerprintGesture>()
        override fun accessibilityButtonClicks(displayId: Int) = emptyFlow<Unit>()
        override fun lockNow() = Unit
        override fun setKeyguardDisabled(key: String, disabled: Boolean) = Unit
        override fun barStates() = kotlinx.coroutines.flow.flowOf(app.flowpilot.blocks.BarState(true, true))
    }

    /** A phone in portrait, unlocked, without dock, headset or notifications. */
    private object NoDeviceUi : app.flowpilot.blocks.DeviceUiHost, app.flowpilot.blocks.NotificationListenerHost {
        override fun carMode() = false
        override fun setCarMode(enabled: Boolean, goHome: Boolean) = Unit
        override fun dockState() = 0
        override fun secure(ignoreSim: Boolean) = true
        override fun unlocked() = true
        override fun displays() =
            listOf(app.flowpilot.blocks.DisplayInfo(0, "Built-in screen", 0, true, listOf(0, 0, 1080, 2400), 2.625, 0, 60.0))
        override fun hardKeyboardVisible() = false
        override fun portrait() = true
        override fun headsets() = emptyList<app.flowpilot.blocks.HeadsetInfo>()
        override fun changes(kind: app.flowpilot.blocks.UiStateKind) = emptyFlow<Unit>()
        override fun forceOrientation(key: String, orientation: Int?) = Unit
        override fun checkAccess() = Unit
        override fun active() = emptyList<app.flowpilot.blocks.PostedNotification>()
        override fun events() = emptyFlow<app.flowpilot.blocks.NotificationEvent>()
        override fun savePicture(key: String, file: java.io.File) = false
        override fun interact(key: String, interaction: app.flowpilot.blocks.NotificationInteraction, text: String?) = Unit
        override fun snooze(key: String, millis: Long) = Unit
        override fun ownKey(id: Int): String? = null
    }

    /** No calendars, contacts, databases, alarms or accounts; providers accept nothing. */
    private object NoPersonal :
        app.flowpilot.blocks.CalendarHost,
        app.flowpilot.blocks.ContactHost,
        app.flowpilot.blocks.ProviderHost,
        app.flowpilot.blocks.DatabaseHost,
        app.flowpilot.blocks.ClockHost,
        app.flowpilot.blocks.SyncHost {
        override fun calendars() = emptyList<app.flowpilot.blocks.CalendarInfo>()
        override fun addEvent(event: app.flowpilot.blocks.NewCalendarEvent) = ""
        override fun event(uri: String): app.flowpilot.blocks.CalendarEvent? = null
        override fun instances(calendarUri: String?, fromMillis: Long, toMillis: Long) = emptyList<app.flowpilot.blocks.EventInstance>()
        override fun changes() = emptyFlow<Unit>()
        override fun find(value: String, type: app.flowpilot.blocks.ContactValueType): app.flowpilot.blocks.ContactDetails? = null
        override fun insert(uri: String, values: Map<String, Any?>): String? = null
        override fun update(uri: String, values: Map<String, Any?>, where: String?, whereArgs: List<String>) = 0
        override fun delete(uri: String, where: String?, whereArgs: List<String>) = 0
        override fun call(authority: String, method: String, arg: String?, extras: app.flowpilot.expression.Value.Dict?) =
            app.flowpilot.expression.Value.Null
        override fun query(file: java.io.File, statement: String?, args: List<Any?>, maxRows: Int) =
            app.flowpilot.blocks.QueryResult(emptyList(), emptyList())
        override fun modify(file: java.io.File, statement: String?, args: List<Any?>, lastInsertId: Boolean) = 0L
        override fun nextAlarmMillis(): Long? = null
        override fun nextAlarmChanges() = emptyFlow<Unit>()
        override fun addAlarm(alarm: app.flowpilot.blocks.AlarmSpec) = Unit
        override fun addTimer(seconds: Int, label: String?) = Unit
        override fun request(target: app.flowpilot.blocks.SyncTarget) = Unit
        override fun enabled(target: app.flowpilot.blocks.SyncTarget) = false
        override fun setEnabled(target: app.flowpilot.blocks.SyncTarget, enabled: Boolean) = Unit
    }

    /** A camera that never finishes; sizes of a typical 12 MP sensor. */
    private object NoCamera : app.flowpilot.blocks.CameraHost {
        override suspend fun takePicture(spec: app.flowpilot.blocks.PictureSpec): java.io.File = awaitCancellation()
        override suspend fun recordVideo(key: String, spec: app.flowpilot.blocks.VideoSpec, wait: Boolean): java.io.File = awaitCancellation()
        override fun stopVideo(key: String) = false
        override fun pictureSizes(cameraId: String?) = listOf(app.flowpilot.blocks.PictureSize(4000, 3000), app.flowpilot.blocks.PictureSize(1920, 1080))
        override fun physicalDisplayId(displayId: Int): Long? = null
        override suspend fun captureScreen(file: java.io.File) = Unit
    }

    /** Media of a silent device: nothing recording, recordings and recognition never complete. */
    private object NoMedia : app.flowpilot.blocks.MediaHost {
        override suspend fun record(key: String, spec: app.flowpilot.blocks.RecordSpec, wait: Boolean): java.io.File = awaitCancellation()
        override fun stopRecording(key: String) = false
        override fun soundLevels(source: app.flowpilot.blocks.AudioSource, deviceId: Int?) = emptyFlow<Double>()
        override suspend fun recognizeSpeech(spec: app.flowpilot.blocks.SpeechRecognitionSpec): List<app.flowpilot.blocks.SpeechAlternative> =
            awaitCancellation()
        override fun recordings() = emptyList<app.flowpilot.blocks.RecordingInfo>()
        override fun recordingChanges() = emptyFlow<Unit>()
        override suspend fun loadImage(uri: String): app.flowpilot.blocks.Raster = awaitCancellation()
        override suspend fun writeImage(raster: app.flowpilot.blocks.Raster, mimeType: String, quality: Int, file: java.io.File) = Unit
        override suspend fun scanMedia(files: List<java.io.File>) = Unit
        override suspend fun mediaTags(uri: String) = app.flowpilot.blocks.MediaTags()
    }

    /** A device on Wi-Fi without USB devices, hotspot or infrared; requests never complete. */
    private object NoNet : app.flowpilot.blocks.NetHost {
        override fun defaultNetwork(): app.flowpilot.blocks.DefaultNetwork? = null
        override fun networkChanges() = emptyFlow<Unit>()
        override fun mobileNetworkType(subscriptionId: Int?) = 13
        override fun mobileNetworkTypeChanges(subscriptionId: Int?) = emptyFlow<Unit>()
        override fun wifiConnection(): app.flowpilot.blocks.WifiConnection? = null
        override fun wifiChanges() = emptyFlow<Unit>()
        override fun wifiScanResults() = emptyList<app.flowpilot.blocks.WifiNetwork>()
        override fun startWifiScan() = false
        override fun wifiScanUpdates() = emptyFlow<Unit>()
        override fun hotspotEnabled(): Boolean? = false
        override fun hotspotChanges() = emptyFlow<Unit>()
        override fun usbDevices() = emptyList<app.flowpilot.blocks.UsbDeviceInfo>()
        override fun usbDeviceChanges() = emptyFlow<Unit>()
        override fun usbStatus() = app.flowpilot.blocks.UsbStatus(connected = false, configured = false, functions = 0L)
        override fun usbStatusChanges() = emptyFlow<Unit>()
        override fun dataSaver() = false
        override fun totalBytes() = app.flowpilot.blocks.ByteCounts(0, 0)
        override suspend fun dataUsage(
            iface: app.flowpilot.blocks.DataInterface,
            startMillis: Long,
            endMillis: Long,
            packageName: String?,
        ) = app.flowpilot.blocks.ByteCounts(0, 0)
        override suspend fun discoverServices(type: String, maxResults: Int?, maxMillis: Long) =
            emptyList<app.flowpilot.blocks.NsdService>()
        override suspend fun ping(host: String, ipv6: Boolean, maxHops: Int?, timeoutSeconds: Double) = false
        override suspend fun sendUdp(host: String?, port: Int, payload: ByteArray) = Unit
        override fun hasInfrared() = false
        override suspend fun transmitInfrared(frequency: Int, pattern: IntArray) = Unit
        override suspend fun http(spec: app.flowpilot.blocks.HttpSpec): app.flowpilot.blocks.HttpResult = awaitCancellation()
        override fun nowMillis() = 0L
    }

    /** Audio of a quiet device: half volume, one back camera with a flash, nothing playing. */
    private object NoAudio : app.flowpilot.blocks.AudioHost {
        override fun volume(stream: app.flowpilot.blocks.AudioStream) = 50
        override fun setVolume(stream: app.flowpilot.blocks.AudioStream, percent: Double, popup: Boolean, testSound: Boolean) = Unit
        override fun volumeChanges() = emptyFlow<Unit>()
        override fun isMuted(stream: app.flowpilot.blocks.AudioStream) = false
        override fun setMuted(stream: app.flowpilot.blocks.AudioStream, muted: Boolean, popup: Boolean, testSound: Boolean) = Unit
        override fun microphoneMuted() = false
        override fun setMicrophoneMuted(muted: Boolean) = Unit
        override fun microphoneChanges() = emptyFlow<Unit>()
        override fun speakerphoneOn() = false
        override fun setSpeakerphone(on: Boolean) = Unit
        override fun speakerphoneChanges() = emptyFlow<Unit>()
        override fun devices() = emptyList<app.flowpilot.blocks.AudioDevice>()
        override fun deviceChanges() = emptyFlow<Unit>()
        override fun mediaAccess() = false
        override fun media(packageName: String?): app.flowpilot.blocks.MediaInfo? = null
        override fun mediaChanges() = emptyFlow<Unit>()
        override fun control(
            command: app.flowpilot.blocks.PlayerCommand,
            method: app.flowpilot.blocks.PlayerMethod,
            packageName: String?,
            receiverClass: String?,
            seekMillis: Long?,
        ) = Unit
        override suspend fun playSound(key: String, spec: app.flowpilot.blocks.SoundSpec, wait: Boolean) = Unit
        override fun stopSound(key: String): Double? = null
        override suspend fun playTone(
            key: String,
            toneId: String,
            stream: app.flowpilot.blocks.AudioStream,
            volume: Double,
            durationMillis: Int?,
            wait: Boolean,
        ) = Unit
        override fun stopTone(key: String) = Unit
        override suspend fun speak(key: String, spec: app.flowpilot.blocks.SpeechSpec, wait: Boolean) = Unit
        override fun stopSpeech(key: String) = Unit
        override suspend fun speakToFile(spec: app.flowpilot.blocks.SpeechSpec, file: java.io.File) = file
        override fun ttsEngines() = emptyList<app.flowpilot.blocks.TtsEngine>()
        override fun vibrate(timings: LongArray, repeat: Boolean) = Unit
        override fun stopVibration() = Unit
        override fun cameras() = listOf(app.flowpilot.blocks.CameraEntry("0", "back", true))
        override fun torchOn(cameraId: String) = false
        override fun torchChanges() = emptyFlow<Unit>()
        override fun setTorch(cameraId: String, on: Boolean, strength: Double?) = Unit
        override fun cameraAvailability() = kotlinx.coroutines.flow.flowOf(mapOf("0" to true))
    }

    /** Location of a device without a fix, geocoder or network. */
    private object NoLocation : app.flowpilot.blocks.LocationHost {
        override val sdk = 34
        override fun lastKnown(provider: app.flowpilot.blocks.LocationProvider): app.flowpilot.blocks.LocationFix? = null
        override fun updates(provider: app.flowpilot.blocks.LocationProvider, intervalMillis: Long, minDistance: Float) =
            emptyFlow<app.flowpilot.blocks.LocationFix>()
        override fun isEnabled(provider: app.flowpilot.blocks.LocationProvider?) = true
        override fun enabledChanges() = emptyFlow<Unit>()
        override suspend fun mock(provider: app.flowpilot.blocks.LocationProvider, latitude: Double, longitude: Double) = Unit
        override fun geocoderPresent() = false
        override suspend fun reverseGeocode(latitude: Double, longitude: Double, language: String?): app.flowpilot.blocks.GeoAddress? = null
        override suspend fun geocode(name: String, language: String?): Pair<Double, Double>? = null
        override suspend fun httpGet(url: String): String = throw app.flowpilot.engine.BlockFailure("Offline")
    }

    /** Apps of a device that has nothing installed and refuses every intent. */
    private object NoApps : app.flowpilot.blocks.AppHost {
        private fun refuse(): Nothing = throw app.flowpilot.engine.BlockFailure("Not on this device")
        override fun bootCount() = 1
        override fun appInfo(packageName: String): app.flowpilot.blocks.AppInfo? = null
        override fun packageChanges() = emptyFlow<String>()
        override fun apps() = emptyList<app.flowpilot.blocks.AppEntry>()
        override fun launcherActivities() = emptyList<app.flowpilot.blocks.ComponentEntry>()
        override fun startActivity(spec: app.flowpilot.blocks.IntentSpec, options: app.flowpilot.expression.Value.Dict?, chooser: Boolean) = refuse()
        override fun startService(spec: app.flowpilot.blocks.IntentSpec, foreground: Boolean) = refuse()
        override fun sendBroadcast(spec: app.flowpilot.blocks.IntentSpec) = refuse()
        override suspend fun sendOrderedBroadcast(spec: app.flowpilot.blocks.IntentSpec) = refuse()
        override suspend fun awaitBroadcast(filter: app.flowpilot.blocks.BroadcastFilter, sticky: Boolean) = refuse()
        override fun resolve(kind: app.flowpilot.blocks.ComponentKind, spec: app.flowpilot.blocks.IntentSpec) =
            emptyList<app.flowpilot.blocks.ComponentEntry>()
        override fun preferredActivity(spec: app.flowpilot.blocks.IntentSpec): app.flowpilot.blocks.ComponentEntry? = null
        override fun hasUsageAccess() = false
        override fun foreground(): app.flowpilot.blocks.ForegroundApp? = null
        override fun foregroundChanges() = emptyFlow<Unit>()
        override fun usage(
            beginMillis: Long,
            endMillis: Long,
            interval: app.flowpilot.blocks.UsageInterval,
            statistic: app.flowpilot.blocks.UsageStatistic,
        ) = emptyList<app.flowpilot.blocks.UsageRecord>()
        override fun killBackground(packageName: String) = false
    }

    /** Battery & power of a device at 80 % on battery. */
    private object NoPower : app.flowpilot.blocks.PowerHost {
        override fun battery() = app.flowpilot.blocks.BatteryState(level = 80, technology = "Li-ion")
        override fun batteryChanges() = emptyFlow<Unit>()
        override fun properties() = app.flowpilot.blocks.BatteryProperties()
        override fun interactive() = true
        override fun interactiveChanges() = emptyFlow<Unit>()
        override fun dozing() = false
        override fun dozeChanges() = emptyFlow<Unit>()
        override fun displayState(displayId: Int?) = 2
        override fun displayChanges() = emptyFlow<Unit>()
        override fun bootCount() = 1
        override fun keepAwake(key: String, cpu: app.flowpilot.blocks.CpuAwake, wifi: app.flowpilot.blocks.WifiAwake, illuminate: Boolean) = Unit
    }

    /** System switches of a device without Wi-Fi, NFC or a mobile radio. */
    private object NoSwitches : app.flowpilot.blocks.SwitchHost {
        override val sdk = 37
        override fun available(switch: app.flowpilot.blocks.SystemSwitch) = false
        override fun isEnabled(switch: app.flowpilot.blocks.SystemSwitch, subscriptionId: Int?) = false
        override fun changes(switch: app.flowpilot.blocks.SystemSwitch) = emptyFlow<Unit>()
        override fun defaultDataSubscription(): Int? = null
        override suspend fun setDirect(switch: app.flowpilot.blocks.SystemSwitch, enabled: Boolean) = false
        override fun nightActive() = true
        override fun nightChanges() = emptyFlow<Unit>()
        override suspend fun setNightDirect(mode: app.flowpilot.blocks.NightMode) = false
    }

    /** Shell blocks without Shizuku. */
    private object NoPrivileged : app.flowpilot.blocks.PrivilegedHost, app.flowpilot.blocks.ShellHost {
        override fun state() = app.flowpilot.blocks.PrivilegedState.NOT_INSTALLED
        override suspend fun exec(command: List<String>, directory: String?): app.flowpilot.blocks.ShellResult = awaitCancellation()
        override suspend fun bluetooth(op: app.flowpilot.blocks.PrivilegedBtOp, profile: Int, address: String?, flag: Boolean) = false
    }

    /** Package 6 Bluetooth without an adapter. */
    private object NoBluetooth : app.flowpilot.blocks.BluetoothHost {
        override fun available() = false
        override fun isEnabled() = false
        override fun enabledChanges() = emptyFlow<Boolean>()
        override suspend fun setEnabled(enabled: Boolean) = Unit
        override fun paired() = emptyList<app.flowpilot.blocks.BtDevice>()
        override fun device(address: String): app.flowpilot.blocks.BtDevice? = null
        override suspend fun connected() = emptyList<app.flowpilot.blocks.BtDevice>()
        override fun connectionEvents() = emptyFlow<app.flowpilot.blocks.BtConnectionEvent>()
        override suspend fun connect(device: app.flowpilot.blocks.BtDevice, profile: app.flowpilot.blocks.BtProfile, wait: Boolean) = false
        override suspend fun disconnect(device: app.flowpilot.blocks.BtDevice, profile: app.flowpilot.blocks.BtProfile) = false
        override suspend fun pair(device: app.flowpilot.blocks.BtDevice) = false
        override suspend fun unpair(device: app.flowpilot.blocks.BtDevice) = false
        override suspend fun scan(
            mode: app.flowpilot.blocks.BtScanMode,
            filters: List<app.flowpilot.blocks.BtScanFilter>,
            connectableOnly: Boolean,
        ) = emptyList<app.flowpilot.blocks.BtDevice>()
        override fun discover() = emptyFlow<app.flowpilot.blocks.BtDevice>()
        override suspend fun gattRead(
            device: app.flowpilot.blocks.BtDevice,
            target: app.flowpilot.blocks.GattTarget,
            notify: Boolean,
        ): app.flowpilot.blocks.GattValue? = null
        override suspend fun tetheringOn() = false
        override suspend fun setTethering(enabled: Boolean) = Unit
        override suspend fun setActive(device: app.flowpilot.blocks.BtDevice?, profile: app.flowpilot.blocks.BtProfile) = false
        override suspend fun startSco(keepEnabled: Boolean) = Unit
        override fun stopSco() = Unit
    }

    /** Package 5 sensors that never report. */
    private object NoSensors : app.flowpilot.blocks.SensorHost {
        override fun has(kind: app.flowpilot.blocks.SensorKind) = false
        override fun readings(kind: app.flowpilot.blocks.SensorKind, periodMicros: Int) = emptyFlow<app.flowpilot.blocks.SensorReading>()
        override suspend fun significantMotion() = awaitCancellation()
        override fun speeds(intervalMillis: Long) = emptyFlow<Float>()
        override fun screenOn() = true
    }
    private val out = "build/outputs/roborazzi"

    private fun shot(name: String, dialog: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { FlowPilotTheme { content() } }
        compose.waitForIdle()
        if (dialog) captureScreenRoboImage("$out/$name.png") else compose.onRoot().captureRoboImage("$out/$name.png")
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRoot() =
        onNode(androidx.compose.ui.test.isRoot())

    private val demo = Flow(
        id = "demo",
        title = "Count to three",
        description = "Logs a counter three times with a short delay.",
        blocks = listOf(
            Block(1, "flow.flow_beginning", x = 48.0, y = 24.0, exits = mapOf(Port.GO to 2)),
            Block(2, "general.variable_set", x = 48.0, y = 144.0, outputs = mapOf("variable" to "items"),
                params = mapOf("value" to ParamValue.Expr("[1, 2, 3]")), exits = mapOf(Port.OK to 3)),
            Block(3, "general.for_each", x = 48.0, y = 264.0, outputs = mapOf("entryValue" to "n"),
                params = mapOf("container" to ParamValue.Expr("items")), exits = mapOf(Port.DO to 4, Port.OK to 6)),
            Block(4, "flow.log_append", x = 240.0, y = 264.0,
                params = mapOf("message" to ParamValue.Fixed.text("Count {n}")), exits = mapOf(Port.OK to 5)),
            Block(5, "date_time.delay", x = 240.0, y = 384.0,
                params = mapOf("duration" to ParamValue.Fixed.number(1)), exits = mapOf(Port.OK to 3)),
            Block(6, "general.expression_decision", x = 48.0, y = 504.0,
                params = mapOf("formula" to ParamValue.Expr("#items = 3")), exits = mapOf(Port.YES to 7)),
            Block(7, "flow.fiber_stop", x = 48.0, y = 624.0),
        ),
    )

    private val summaries = listOf(
        FlowSummary("demo", "Count to three", "Logs a counter three times with a short delay.", Instant.EPOCH, Instant.EPOCH),
        FlowSummary("b", "Battery saver", "Turns off sync when the battery is low", Instant.EPOCH, Instant.EPOCH),
        FlowSummary("c", "Untitled", "", Instant.EPOCH, Instant.EPOCH),
    )

    private val listState = FlowListState(
        loading = false,
        items = summaries.mapIndexed { i, s -> FlowListItem(s, if (i == 0) 1 else 0) },
        totalCount = 3,
        sort = FlowSort.TITLE,
    )

    private val detailState = FlowDetailState(
        content = DetailContent.Ready(demo),
        runningFibers = 1,
        log = listOf(
            "12-09 10:15:00.120 I 1@1: Flow beginning",
            "12-09 10:15:00.131 I 1@4: Count 1",
            "12-09 10:15:01.140 I 1@4: Count 2",
            "12-09 10:15:02.150 W 1@5: Delay took longer than expected",
            "12-09 10:15:02.151 F 1@7: Stopped by failure",
        ),
        logBytes = 212,
    )

    private val runtimeState = RuntimeState(
        flow = demo,
        fibers = listOf(
            FiberInfo(
                flowId = "demo", fiberId = 1, uri = "flowpilot://flow/demo/fiber/1", parentId = null, blockId = 4,
                waiting = false, paused = true,
                variables = mapOf(
                    "items" to Value.Arr(mutableListOf(Value.Num(1.0), Value.Num(2.0), Value.Num(3.0))),
                    "n" to Value.Num(2.0),
                    "label" to Value.Text("Count"),
                ),
            ),
            FiberInfo(
                flowId = "demo", fiberId = 2, uri = "flowpilot://flow/demo/fiber/2", parentId = null, blockId = 5,
                waiting = true, variables = emptyMap(),
            ),
        ),
        selectedFiberId = 1,
        stepMode = true,
        breakpoints = setOf(6),
        log = listOf(
            "12-09 10:15:00.120 I 1@1: Flow beginning",
            "12-09 10:15:00.124 I 1@2: Variable set",
            "12-09 10:15:00.126 I 1@3: For each",
            "12-09 10:15:00.128 D 1@4: Paused",
        ),
    )

    private object NoActions : FlowEditorActions {
        override fun undo() = Unit
        override fun redo() = Unit
        override fun addBlock(type: String, x: Double, y: Double): Int? = null
        override fun moveBlock(id: Int, x: Double, y: Double) = Unit
        override fun connect(from: Int, port: Port, to: Int) = Unit
        override fun disconnect(from: Int, port: Port) = Unit
        override fun retargetIncoming(target: Int, newTarget: Int?) = Unit
        override fun updateBlock(block: Block) = Unit
        override fun deleteBlock(id: Int) = Unit
        override fun duplicateBlock(id: Int) = Unit
        override fun deleteBlocks(ids: Set<Int>) = Unit
        override fun pasteBlocks(blocks: List<Block>, x: Double, y: Double) = emptyList<Int>()
        override fun renameVariable(from: String, to: String) = Unit
        override fun setProperties(title: String, description: String) = Unit
        override fun setLocked(locked: Boolean) = Unit
    }

    @Test
    fun flowList() = shot("flow_list") { FlowListScreen(listState, {}, {}, {}, {}) }

    @Test
    fun flowEditor() = shot("flow_editor") {
        FlowEditorScreen(FlowEditorController(demo, registry).state.value, registry, NoActions, onBack = {})
    }

    @Test
    fun flowDetail() = shot("flow_detail") {
        FlowDetailScreen(detailState, SnackbarHostState(), {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
    }

    @Test
    fun startingPoints() = shot("starting_points", dialog = true) {
        val flow = app.flowpilot.model.Flow(
            id = "sp", title = "Lights",
            blocks = listOf(
                app.flowpilot.model.Block(1, "flow.flow_beginning"),
                app.flowpilot.model.Block(9, "flow.flow_beginning", params = mapOf("title" to app.flowpilot.model.ParamValue.Fixed.text("Evening scene"))),
            ),
        )
        app.flowpilot.ui.detail.StartingPointsDialog(flow, app.flowpilot.engine.StartingPoints.of(flow), onPick = {}, onDismiss = {})
    }

    @Test
    fun wifiSetState() = shot("block_editor_wifi_set_state", dialog = true) {
        val block = app.flowpilot.model.Block(2, "connectivity.wifi_set_state", params = mapOf("enabled" to app.flowpilot.model.ParamValue.Fixed.bool(true)))
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun batteryLevel() = shot("block_editor_battery_level", dialog = true) {
        val block = app.flowpilot.model.Block(2, "battery.level", params = mapOf("min" to app.flowpilot.model.ParamValue.Fixed.number(20)), proceed = "when_changed")
        BlockEditorDialog(block, registry[block.type], listOf("level"), emptyList(), false, {}, {})
    }

    @Test
    fun appStart() = shot("block_editor_app_start", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "apps.app_start",
            params = mapOf(
                "action" to app.flowpilot.model.ParamValue.Fixed.text("android.intent.action.SEND"),
                "mimeType" to app.flowpilot.model.ParamValue.Fixed.text("text/plain"),
                "extras" to ParamValue.Expr("{\"android.intent.extra.TEXT\" as CharSequence: \"Hello\"}"),
                "chooser" to app.flowpilot.model.ParamValue.Fixed.bool(true),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun blockHelp() = shot("block_help", dialog = true) {
        app.flowpilot.editor.BlockHelpDialog(registry["bluetooth.device_connect"]!!, onDismiss = {})
    }

    @Test
    fun blockPicker() = shot("block_picker", dialog = true) {
        BlockPickerDialog(registry, onPick = {}, onDismiss = {})
    }

    @Test
    fun blockEditor() = shot("block_editor", dialog = true) {
        val block = demo.block(3)!!
        BlockEditorDialog(block, registry[block.type], listOf("items", "n"), emptyList(), false, {}, {})
    }

    @Test
    fun flowEditorError() = shot("flow_editor_error") {
        val broken = demo.copy(blocks = demo.blocks.map { if (it.id == 6) it.copy(params = mapOf("formula" to ParamValue.Expr("#items ="))) else it })
        FlowEditorScreen(FlowEditorController(broken, registry).state.value, registry, NoActions, onBack = {})
    }

    @Test
    fun delayEditor() = shot("block_editor_delay", dialog = true) {
        val block = demo.block(5)!!
        BlockEditorDialog(block, registry[block.type], listOf("items", "n"), emptyList(), false, {}, {})
    }

    @Test
    fun variablesGiveEditor() = shot("block_editor_variables_give", dialog = true) {
        val flow = demo.copy(
            blocks = demo.blocks + Block(8, "concurrency.variables_take", x = 240.0, y = 624.0) +
                Block(
                    9, "concurrency.variables_give", x = 48.0, y = 744.0,
                    params = mapOf(
                        "takerBlock" to ParamValue.Fixed.number(8),
                        "takerFiberUri" to ParamValue.Expr("worker"),
                        "given" to ParamValue.Fixed(
                            kotlinx.serialization.json.JsonArray(listOf("n", "items").map { kotlinx.serialization.json.JsonPrimitive(it) }),
                        ),
                    ),
                ),
        )
        val block = flow.block(9)!!
        BlockEditorDialog(
            block, registry[block.type], listOf("items", "n", "worker"), emptyList(), false, {}, {},
            blockOptions = { type -> flow.blocks.filter { it.type == type }.map { it.id to registry[it.type]!!.summary(it) } },
        )
    }

    @Test
    fun flowBeginningEditor() = shot("block_editor_flow_beginning", dialog = true) {
        val block = demo.block(1)!!
        BlockEditorDialog(
            block, registry[block.type], emptyList(), emptyList(), false, {}, {},
            currentValues = registry[block.type]!!.currentValues(demo, block),
        )
    }

    @Test
    fun timeAwaitEditor() = shot("block_editor_time_await", dialog = true) {
        val block = Block(
            10, "date_time.time_await", proceed = "exact",
            params = mapOf(
                "timeOfDay" to ParamValue.Fixed.number(25200),
                "weekdays" to ParamValue.Fixed(JsonArray(listOf("1", "2", "3", "4", "5").map { JsonPrimitive(it) })),
                "timeZone" to ParamValue.Fixed.text("Europe/Ber"),
                "wakeUp" to ParamValue.Fixed.bool(true),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun smsSendEditor() = shot("block_editor_sms_send", dialog = true) {
        val block = Block(
            11, "messaging.sms_send", proceed = "when_sent",
            params = mapOf(
                "phoneNumber" to ParamValue.Expr("caller"),
                "message" to ParamValue.Fixed.text("I'm driving, I'll call you back."),
                "multipartLimit" to ParamValue.Fixed.number(3),
            ),
            outputs = mapOf("multipartCount" to "parts"),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun motionGestureEditor() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.Shadows.shadowOf(context.getSystemService(android.hardware.SensorManager::class.java))
            .addSensor(org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_LINEAR_ACCELERATION))
        val shake = List(42) { i -> floatArrayOf(8f * kotlin.math.sin(i / 3.0).toFloat(), 0f, 0.5f) }
        shot("block_editor_motion_gesture", dialog = true) {
            val block = Block(
                12, "sensor.motion_gesture",
                params = mapOf(
                    "gesture" to ParamValue.Fixed.text(app.flowpilot.engine.MotionGesture(shake).encode()),
                    "name" to ParamValue.Fixed.text("Shake"),
                ),
            )
            BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
        }
    }

    /** A light sensor that reports 634 lx and draws 0.001 mA, for the live "Current values". */
    private object LightSensor : app.flowpilot.blocks.SensorHost {
        override fun has(kind: app.flowpilot.blocks.SensorKind) = kind == app.flowpilot.blocks.SensorKind.LIGHT
        override fun readings(kind: app.flowpilot.blocks.SensorKind, periodMicros: Int) =
            kotlinx.coroutines.flow.flowOf(app.flowpilot.blocks.SensorReading(floatArrayOf(634f), 0L))
        override suspend fun significantMotion() = awaitCancellation()
        override fun speeds(intervalMillis: Long) = emptyFlow<Float>()
        override fun screenOn() = true
        override fun power(kind: app.flowpilot.blocks.SensorKind) = if (has(kind)) 0.001 else null
    }

    @Test
    fun ambientLightEditor() {
        val light = app.flowpilot.blocks.AmbientLightBlock(LightSensor)
        compose.mainClock.autoAdvance = true
        shot("block_editor_ambient_light", dialog = true) {
            val block = Block(14, "sensor.ambient_light", params = mapOf("min" to ParamValue.Fixed.number(100)))
            BlockEditorDialog(block, light, emptyList(), emptyList(), false, {}, {})
        }
    }

    @Test
    fun bluetoothConnectEditor() = shot("block_editor_bluetooth_connect", dialog = true) {
        val connect = app.flowpilot.blocks.BluetoothDeviceConnectBlock(NoBluetooth)
        val block = Block(
            21, "bluetooth.device_connect",
            params = mapOf("address" to ParamValue.Fixed.text("00:1A:7D:DA:71:13"), "name" to ParamValue.Fixed.text("Car audio")),
            proceed = "when_connected",
        )
        BlockEditorDialog(block, connect, emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun dialogBluetoothPick() = shot("dialog_bluetooth_pick") {
        val devices = listOf(
            app.flowpilot.blocks.BtDevice("00:1A:7D:DA:71:13", "Car audio", 0x0420, paired = true),
            app.flowpilot.blocks.BtDevice("F4:4E:FD:10:22:8B", "Studio headphones", 0x0418, paired = true),
            app.flowpilot.blocks.BtDevice("C8:2B:96:4A:0F:31", "Fitness band", 0x0704, rssi = -61.0),
            app.flowpilot.blocks.BtDevice("5C:F3:70:91:AA:04", null, 0x0104, rssi = -78.0),
        )
        DialogContent(
            "Headset switcher",
            DialogRequest.BluetoothPick("Choose Bluetooth device", null, null),
            null, {},
            bluetooth = app.flowpilot.ui.dialog.BluetoothPickState(devices, searching = true),
        )
    }

    @Test
    fun dialogConfirm() = shot("dialog_confirm") {
        DialogContent(
            "Daily backup",
            DialogRequest.Confirm("Upload backup?", "The backup is ready. See https://example.org/help for details.", setOf("web"), "Upload", "Later"),
            null, {},
        )
    }

    @Test
    fun dialogInput() = shot("dialog_input") {
        DialogContent(
            "Notes",
            DialogRequest.Input("Note", InputTypes.CAP_SENTENCES, "(?s).+", "What happened?", "Bought milk", listOf("Bought bread", "Bought coffee")),
            null, {},
        )
    }

    @Test
    fun dialogChoice() = shot("dialog_choice") {
        DialogContent(
            "Settings finder",
            DialogRequest.Choice(
                "Categories",
                listOf(
                    ChoiceItem(Value.Num(0.0), "System", "content://settings/system"),
                    ChoiceItem(Value.Num(1.0), "Secure", "content://settings/secure"),
                    ChoiceItem(Value.Num(2.0), "Global", "content://settings/global"),
                ),
                preselected = listOf(Value.Num(0.0), Value.Num(2.0)), multiSelect = true, allowNone = false, sort = true,
            ),
            null, {},
        )
    }

    @Test
    fun dialogTimePick() = shot("dialog_time_pick") {
        DialogContent("Daily backup", DialogRequest.TimePick("Backup time", "radial", 7.5 * 3600), null, {})
    }

    @Test
    fun dialogLocationPick() = shot("dialog_location_pick") {
        // no map tiles in tests: the tile grid stands in for the map
        DialogContent(
            "Arrive home", DialogRequest.LocationPick(null, 52.5163 to 13.3777, true, 250.0), null, {},
            deviceLocation = 52.52 to 13.405,
        )
    }

    @Test
    fun locationAt() = shot("block_editor_location_at", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "location.location_at",
            params = mapOf(
                "latitude" to app.flowpilot.model.ParamValue.Fixed.number(52.5163),
                "longitude" to app.flowpilot.model.ParamValue.Fixed.number(13.3777),
            ),
            proceed = "when_changed",
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun soundPlay() = shot("block_editor_sound_play", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "sound.sound_play",
            params = mapOf(
                "uri" to app.flowpilot.model.ParamValue.Fixed.text("content://media/internal/audio/media/42"),
                "volume" to app.flowpilot.model.ParamValue.Fixed.number(80),
                "repeat" to app.flowpilot.model.ParamValue.Fixed.bool(true),
            ),
            proceed = "when_complete",
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun httpRequest() = shot("block_editor_http_request", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "connectivity.http_request",
            params = mapOf(
                "url" to app.flowpilot.model.ParamValue.Fixed.text("https://example.com/api/items"),
                "method" to app.flowpilot.model.ParamValue.Fixed.text("POST"),
                "contentType" to app.flowpilot.model.ParamValue.Fixed.text("application/json"),
                "save" to app.flowpilot.model.ParamValue.Fixed.text("variable"),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun qrCodeGenerate() = shot("block_editor_qr_code_generate", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "media.qr_code_generate",
            params = mapOf(
                "content" to app.flowpilot.model.ParamValue.Fixed.text("WIFI:T:WPA;S:Home;P:secret;;"),
                "ecc" to app.flowpilot.model.ParamValue.Fixed.text("quartile"),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun takePicture() = shot("block_editor_take_picture", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "media.take_picture",
            params = mapOf(
                "size" to app.flowpilot.model.ParamValue.Fixed.text("1920x1080"),
                "flash" to app.flowpilot.model.ParamValue.Fixed.text("auto"),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun calendarEventAdd() = shot("block_editor_calendar_event_add", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "content.calendar_event_add",
            params = mapOf(
                "calendar" to app.flowpilot.model.ParamValue.Fixed.text("content://com.android.calendar/calendars/1"),
                "title" to app.flowpilot.model.ParamValue.Fixed.text("Team lunch"),
                "reminderMethod" to app.flowpilot.model.ParamValue.Fixed.text("1"),
                "reminderPeriod" to app.flowpilot.model.ParamValue.Fixed.number(900),
            ),
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun mediaPlaying() = shot("block_editor_media_playing", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "sound.media_playing",
            params = mapOf("package" to app.flowpilot.model.ParamValue.Fixed.text("org.example.player")),
            proceed = "when_changed",
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun notificationPosted() = shot("block_editor_notification_posted", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "interface.notification_posted",
            params = mapOf(
                "package" to app.flowpilot.model.ParamValue.Fixed.text("org.example.chat"),
            ),
            outputs = mapOf("title" to "title", "message" to "message"),
            proceed = "when_transition",
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun interact() = shot("block_editor_interact", dialog = true) {
        val block = app.flowpilot.model.Block(
            2, "interface.interact",
            params = mapOf(
                "action" to app.flowpilot.model.ParamValue.Fixed.text("click"),
                "xpath" to app.flowpilot.model.ParamValue.Fixed.text("//*[@android:text='Send']"),
                "package" to app.flowpilot.model.ParamValue.Fixed.text("org.example.chat"),
            ),
            outputs = mapOf("content" to "label"),
            proceed = "when_appeared",
        )
        BlockEditorDialog(block, registry[block.type], emptyList(), emptyList(), false, {}, {})
    }

    @Test
    fun dialogColorPick() = shot("dialog_color_pick") {
        DialogContent("Theme", DialogRequest.ColorPick(null, 0xCC26A69A.toInt(), true), null, {})
    }

    @Test
    fun dialogIconPick() = shot("dialog_icon_pick") {
        DialogContent("Tiles", DialogRequest.IconPick(null, "content://app.flowpilot.icons/lightbulb.png"), null, {})
    }

    @Test
    fun dialogNfcWrite() = shot("dialog_nfc_write") {
        DialogContent("Tags", DialogRequest.NfcWrite(null, listOf(app.flowpilot.blocks.NdefCodec.text("Hello")), appRecord = false), null, {})
    }

    @Test
    fun dialogNumber() = shot("dialog_number") {
        DialogContent("Volume", DialogRequest.Number("Volume", "wheel", 0.0, 15.0, 7.0), null, {})
    }

    @Test
    fun flowRuntime() = shot("flow_runtime") {
        FlowRuntimeScreen(runtimeState, registry, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test
    fun flowRuntimeLog() = shot("flow_runtime_log") {
        FlowRuntimeScreen(runtimeState, registry, {}, {}, {}, {}, {}, {}, {}, {}, {}, initialTab = 1)
    }

    @Test
    fun dialogFilePick() {
        val dir = java.nio.file.Files.createTempDirectory("storage").toFile()
        listOf("Alarms", "DCIM", "Documents", "Download", "Music").forEach { java.io.File(dir, it).mkdirs() }
        listOf("backup.json", "notes.txt", "todo.txt").forEach { java.io.File(dir, it).writeText("x") }
        try {
            shot("dialog_file_pick") {
                DialogContent(
                    "File tools",
                    DialogRequest.FilePick(null, directory = false, allowNew = true, extension = "txt", initialPath = null),
                    null, {}, fileRoot = dir,
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun settingsAccounts() = shot("settings_accounts") {
        SettingsScreen(
            SettingsState(runOnStartup = true, logLevel = LogLevel.INFO), {}, {}, {}, {},
            showPrivileges = false,
            accounts = app.flowpilot.runtime.AccountsState("1234-example.apps.googleusercontent.com", true, listOf("someone@example.com")),
        )
    }

    @Test
    fun settings() = shot("settings") {
        SettingsScreen(
            SettingsState(runOnStartup = true, logLevel = LogLevel.INFO), {}, {}, {}, {},
            showPrivileges = false,
            keepRunningSteps = listOf("Autostart: allow FlowPilot", "Battery saver: No restrictions"),
        )
    }

    private fun privileged(name: String, user: app.flowpilot.blocks.android.OwnPrivilegedService.User?, paired: Boolean, step: app.flowpilot.runtime.SetupStep) =
        shot(name) {
            app.flowpilot.ui.privileged.PrivilegedSetupScreen(
                app.flowpilot.ui.privileged.PrivilegedSetupState(
                    user, step, paired, autoStart = user != null, wirelessSupported = true,
                    shizuku = app.flowpilot.blocks.PrivilegedState.NOT_INSTALLED, computerCommand = "adb shell \"…\"",
                ),
                {}, {}, {}, {}, {}, {}, {}, {}, {},
            )
        }

    @Test
    fun privilegedSetup() = privileged(
        "privileged_setup", null, false,
        app.flowpilot.runtime.SetupStep.Failed("Pairing failed: the pairing code is wrong or no longer valid"),
    )

    @Test
    fun privilegedRunning() = privileged(
        "privileged_running", app.flowpilot.blocks.android.OwnPrivilegedService.User.SHELL, true, app.flowpilot.runtime.SetupStep.Idle,
    )
}

package app.flowpilot.di

import android.content.Context
import kotlinx.coroutines.CancellationException
import app.flowpilot.engine.BlockFailure
import app.flowpilot.assistant.AssistantModel
import android.os.Build
import app.flowpilot.R
import app.flowpilot.blocks.AndroidBlocks
import app.flowpilot.blocks.SystemSettingsHosts
import app.flowpilot.blocks.ExtraUiHosts
import app.flowpilot.blocks.android.AndroidExtraUiHost
import app.flowpilot.blocks.android.AndroidInterfaceRenderer
import app.flowpilot.blocks.android.AndroidSystemSettingsHosts
import app.flowpilot.blocks.AppHost
import app.flowpilot.blocks.AudioHost
import app.flowpilot.blocks.HttpServerHub
import app.flowpilot.blocks.CameraHost
import app.flowpilot.blocks.PersonalHosts
import app.flowpilot.blocks.DeviceUiHosts
import app.flowpilot.blocks.AccessibilityHosts
import app.flowpilot.blocks.MediaHost
import app.flowpilot.blocks.NetHost
import app.flowpilot.blocks.LocationHost
import app.flowpilot.blocks.ContentHosts
import app.flowpilot.blocks.PhoneHosts
import app.flowpilot.blocks.SensorHost
import app.flowpilot.blocks.BluetoothHost
import app.flowpilot.blocks.ShellHosts
import app.flowpilot.blocks.SwitchHost
import app.flowpilot.blocks.PowerHost
import app.flowpilot.blocks.android.AndroidPowerHost
import app.flowpilot.blocks.android.AndroidAppHost
import app.flowpilot.blocks.android.AndroidAudioHost
import app.flowpilot.blocks.android.AndroidCameraHost
import app.flowpilot.blocks.android.AndroidPersonalHosts
import app.flowpilot.blocks.android.AndroidDeviceUiHosts
import app.flowpilot.blocks.android.AndroidAccessibilityHosts
import app.flowpilot.blocks.android.AndroidMediaHost
import app.flowpilot.blocks.android.AndroidNetHost
import app.flowpilot.blocks.android.AndroidLocationHost
import app.flowpilot.blocks.android.AndroidSwitchHost
import app.flowpilot.blocks.UiHosts
import app.flowpilot.blocks.android.AndroidClipboardHost
import app.flowpilot.blocks.android.AndroidContentHost
import app.flowpilot.blocks.android.AndroidCredentialHost
import app.flowpilot.blocks.android.AndroidMessagingHost
import app.flowpilot.blocks.android.AndroidNotificationHost
import app.flowpilot.blocks.android.AndroidPhoneHost
import app.flowpilot.blocks.android.AndroidSensorHost
import app.flowpilot.blocks.android.AndroidBluetoothHost
import app.flowpilot.blocks.android.AndroidShellHost
import app.flowpilot.blocks.android.FlowPilotPrivilegedHost
import app.flowpilot.blocks.android.AndroidSettingsHost
import app.flowpilot.blocks.android.AndroidStorageHost
import app.flowpilot.blocks.android.AndroidSystemHost
import app.flowpilot.blocks.android.AndroidToastHost
import app.flowpilot.data.FlowPilotDatabase
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.FlowTransfer
import app.flowpilot.data.LoadedFlow
import app.flowpilot.data.LogRepository
import app.flowpilot.data.RuntimeStateDao
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.EngineSettings
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowSource
import app.flowpilot.runtime.AlarmTimer
import app.flowpilot.runtime.DialogController
import app.flowpilot.runtime.GoogleAccounts
import app.flowpilot.runtime.WeatherSettings
import app.flowpilot.runtime.PersistentAtomicStore
import app.flowpilot.runtime.SafetyLimiter
import app.flowpilot.settings.AppSettings
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** Scope that lives as long as the process (engine, saves that must outlive a screen). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): FlowPilotDatabase = FlowPilotDatabase.create(context)

    @Provides
    @Singleton
    fun flowRepository(db: FlowPilotDatabase): FlowRepository = FlowRepository(db.flowDao())

    /** Flow files, import, backup and restore (Phase 6). */
    @Provides
    @Singleton
    fun flowTransfer(repository: FlowRepository): FlowTransfer =
        FlowTransfer(repository, "FlowPilot ${app.flowpilot.BuildConfig.VERSION_NAME}")

    @Provides
    @Singleton
    fun systemHost(@ApplicationContext context: Context): AndroidSystemHost = AndroidSystemHost(context)

    /** Platform services of the Android blocks (package 2 "Time & Interface"). */
    @Provides
    @Singleton
    fun uiHosts(@ApplicationContext context: Context, dialogs: DialogController, system: AndroidSystemHost): UiHosts = UiHosts(
        dialogs = dialogs,
        notifications = AndroidNotificationHost(context, R.drawable.ic_stat_flowpilot),
        toasts = AndroidToastHost(context),
        clipboard = AndroidClipboardHost(context),
        system = system,
    )

    /** Platform services of package 3 "Telephony & Messaging". */
    @Provides
    @Singleton
    fun phoneHosts(@ApplicationContext context: Context, settings: AppSettings): PhoneHosts = PhoneHosts(
        phone = AndroidPhoneHost(context),
        messaging = AndroidMessagingHost(context),
        limits = SafetyLimiter(context, settings),
        cells = app.flowpilot.blocks.android.AndroidCellHost(context),
    )

    /** Platform services of package 4 "Content, Files & Settings"; Google Drive and OneDrive via the accounts. */
    @Provides
    @Singleton
    fun contentHosts(@ApplicationContext context: Context, google: GoogleAccounts, microsoft: app.flowpilot.runtime.MicrosoftAccounts): ContentHosts = ContentHosts(
        storage = AndroidStorageHost(context),
        content = AndroidContentHost(context),
        settings = AndroidSettingsHost(context),
        drive = google,
        credentials = AndroidCredentialHost(context),
        oneDrive = microsoft,
    )

    /** Sensors of package 5 "Sensor". */
    @Provides
    @Singleton
    fun sensorHost(@ApplicationContext context: Context): SensorHost = AndroidSensorHost(context)

    /** Bluetooth of package 6 "Bluetooth"; also feeds the device list of Bluetooth device pick?. */
    @Provides
    @Singleton
    fun bluetoothHost(@ApplicationContext context: Context, shells: ShellHosts): BluetoothHost =
        AndroidBluetoothHost(context, shells.privileged)

    /** The privileged service (FlowPilot's own, or Shizuku) and the plain shell (RESEARCH §19). */
    @Provides
    @Singleton
    fun shellHosts(@ApplicationContext context: Context): ShellHosts =
        ShellHosts(privileged = FlowPilotPrivilegedHost(context), shell = AndroidShellHost())

    /** System switches: Wi-Fi, airplane mode, mobile data, NFC, power save, night mode (RESEARCH §22). */
    @Provides
    @Singleton
    fun switchHost(@ApplicationContext context: Context): SwitchHost = AndroidSwitchHost(context)

    /** Battery, power and display state, wake locks (RESEARCH §23). */
    @Provides
    @Singleton
    fun powerHost(@ApplicationContext context: Context): PowerHost = AndroidPowerHost(context)

    /** Package manager, intents, broadcasts and usage statistics (RESEARCH §24). */
    @Provides
    @Singleton
    fun appHost(@ApplicationContext context: Context): AppHost = AndroidAppHost(context)

    /** Location, geocoder and weather (RESEARCH §25). */
    @Provides
    @Singleton
    fun locationHost(@ApplicationContext context: Context, weather: WeatherSettings): LocationHost =
        AndroidLocationHost(context) { weather.config() }

    /** Audio, speech, vibration, flashlight and cameras (RESEARCH §26). */
    @Provides
    @Singleton
    fun audioHost(@ApplicationContext context: Context, voices: app.flowpilot.assistant.VoiceModel): AudioHost = AndroidAudioHost(context, voices)

    /** Network state, HTTP, ping, USB and infrared (RESEARCH §27). */
    @Provides
    @Singleton
    fun netHost(@ApplicationContext context: Context): NetHost = AndroidNetHost(context)

    /** Audio recording, sound level, speech recognition, images and media tags (RESEARCH §28). */
    @Provides
    @Singleton
    fun mediaHost(@ApplicationContext context: Context): MediaHost = AndroidMediaHost(context)

    /** Take picture, Video record and Screenshot (RESEARCH §29). */
    @Provides
    @Singleton
    fun cameraHost(@ApplicationContext context: Context): CameraHost = AndroidCameraHost(context)

    /** Calendar, contacts, providers, databases, Clock app and account sync (RESEARCH §30). */
    @Provides
    @Singleton
    fun personalHosts(@ApplicationContext context: Context): PersonalHosts = AndroidPersonalHosts.create(context)

    /** Device state, displays and the notification listener of the Interface blocks (RESEARCH §31). */
    @Provides
    @Singleton
    fun deviceUiHosts(@ApplicationContext context: Context): DeviceUiHosts = AndroidDeviceUiHosts.create(context)

    /** Accessibility service, screen lock and system bars of the Interface blocks of 0.24.0 (RESEARCH §32). */
    @Provides
    @Singleton
    fun accessibilityHosts(@ApplicationContext context: Context): AccessibilityHosts = AndroidAccessibilityHosts.create(context)

    /** Do Not Disturb, ringtones, input methods, language, wallpaper and profiles of the Settings blocks of 0.25.0 (RESEARCH §33). */
    @Provides
    @Singleton
    fun systemSettingsHosts(@ApplicationContext context: Context, shells: ShellHosts): SystemSettingsHosts =
        AndroidSystemSettingsHosts.create(context, shells)

    /** Feature statistics, logins, channels, media buttons, floating button and tiles of the Interface blocks of 0.26.0 (RESEARCH §34). */
    @Provides
    @Singleton
    fun extraUiHosts(@ApplicationContext context: Context, shells: ShellHosts): ExtraUiHosts = AndroidExtraUiHost.create(context, shells)

    /** The local HTTP server of HTTP accept / HTTP response, shared by all flows. */
    @Provides
    @Singleton
    fun httpServerHub(): HttpServerHub = HttpServerHub()

    /** Settings → Weather: service and OpenWeatherMap key of Weather?. */
    @Provides
    @Singleton
    fun weatherSettings(@ApplicationContext context: Context): WeatherSettings = WeatherSettings(context)

    @Provides
    @Singleton
    fun blockRegistry(
        @ApplicationContext context: Context,
        hosts: UiHosts,
        phone: PhoneHosts,
        content: ContentHosts,
        sensors: SensorHost,
        bluetooth: BluetoothHost,
        shells: ShellHosts,
        switches: SwitchHost,
        power: PowerHost,
        apps: AppHost,
        location: LocationHost,
        audio: AudioHost,
        net: NetHost,
        media: MediaHost,
        camera: CameraHost,
        personal: PersonalHosts,
        deviceUi: DeviceUiHosts,
        a11y: AccessibilityHosts,
        sys: SystemSettingsHosts,
        extras: ExtraUiHosts,
        server: HttpServerHub,
        assistant: AssistantModel,
        assistantSettings: app.flowpilot.assistant.AssistantSettings,
        flows: FlowRepository,
        // the engine itself needs the registry
        engine: javax.inject.Provider<FlowEngine>,
    ): BlockRegistry {
        // custom interfaces (widgets) are shown through Android's RemoteViews
        AndroidInterfaceRenderer.install(context)
        // NFC tag scanned: FlowPilot tags always, any tag while a fiber waits for one
        app.flowpilot.blocks.android.AndroidNfc.install(context)
        app.flowpilot.blocks.android.AndroidShare.install(context)
        app.flowpilot.blocks.android.AndroidAlternativeLaunch.install(context)
        return AndroidBlocks.registry(
            hosts, phone, content, sensors, bluetooth, shells, switches, power, apps, location, audio, net, media, camera, personal, deviceUi,
            a11y, sys, extras, server,
            profiles = app.flowpilot.blocks.android.AndroidProfileHost(context, shells.privileged),
            plugins = app.flowpilot.blocks.android.AndroidPluginHost(context),
            adb = app.flowpilot.blocks.android.AndroidAdbHost(context),
            ai = { instructions, model, examples ->
                try {
                    assistant.newChat(instructions, examples, model)
                } catch (e: IllegalStateException) {
                    if (e is CancellationException) throw e
                    throw BlockFailure(e.message ?: "The AI model can't be used", cause = e)
                }
            },
            agent = object : app.flowpilot.blocks.AgentHost {
                override val engine: FlowEngine get() = engine.get()
                override fun allowed() = assistantSettings.state.value.allowed
                override suspend fun saveFlow(flow: app.flowpilot.model.Flow) = flows.save(flow.copy(id = flows.freshId(), createdAt = null))
                override val ownPackage = context.packageName
            },
        )
    }

    @Provides
    @Singleton
    fun modelHub(hub: app.flowpilot.assistant.HuggingFaceHub): app.flowpilot.assistant.ModelHub = hub

    @Provides
    @Singleton
    fun logRepository(db: FlowPilotDatabase): LogRepository = LogRepository(db.logDao())

    @Provides
    @Singleton
    fun runtimeStateDao(db: FlowPilotDatabase): RuntimeStateDao = db.runtimeStateDao()

    @Provides
    @Singleton
    fun appSettings(@ApplicationContext context: Context): AppSettings = AppSettings(context)

    /**
     * The engine lives in the process; EngineService keeps the process in the foreground while
     * flows run, RuntimeCoordinator persists logs and fibers (ARCHITECTURE.md §4).
     */
    @Provides
    @Singleton
    fun flowEngine(
        registry: BlockRegistry,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        settings: AppSettings,
        flows: FlowRepository,
        db: FlowPilotDatabase,
    ): FlowEngine {
        val s = settings.state.value
        return FlowEngine(
            registry = registry,
            parentScope = scope,
            timer = AlarmTimer(context),
            settings = EngineSettings(
                logLevel = s.logLevel,
                logBlockEntries = s.logBlockEntries,
                androidSdk = Build.VERSION.SDK_INT,
            ),
            flowSource = FlowSource { id -> (flows.load(id) as? LoadedFlow.Ok)?.flow },
            atomicStore = PersistentAtomicStore(db.atomicDao(), scope),
        )
    }
}

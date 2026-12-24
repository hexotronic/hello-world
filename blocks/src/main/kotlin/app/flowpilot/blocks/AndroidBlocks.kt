package app.flowpilot.blocks

import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.blocks.StandardBlocks

/** Blocks that need Android, created with the platform [UiHosts] they use. */
object AndroidBlocks {
    /** Package 2 "Time & Interface" (the time blocks without Android are in StandardBlocks.package2). */
    fun package2(hosts: UiHosts, interfaces: InterfaceHub = InterfaceHub.shared): List<BlockDefinition> = listOf(
        TimePickBlock(hosts),
        DatePickBlock(hosts),
        DurationPickBlock(hosts),
        TimeZoneGetBlock(hosts),
        FlowPickBlock(hosts),
        FlowBeginningPickBlock(hosts),
        ToastShowBlock(hosts),
        NotificationShowBlock(hosts, interfaces),
        NotificationCancelBlock(hosts, interfaces),
        DialogMessageBlock(hosts),
        DialogConfirmBlock(hosts),
        DialogInputBlock(hosts),
        DialogChoiceBlock(hosts),
        DialogNumberBlock(hosts),
        ClipboardGetBlock(hosts),
        ClipboardSetBlock(hosts),
    )

    /** Package 3 "Telephony & Messaging". */
    fun package3(ui: UiHosts, hosts: PhoneHosts): List<BlockDefinition> = listOf(
        CallIncomingBlock(hosts),
        CallOutgoingBlock(hosts),
        CallStateBlock(hosts),
        CallNumberBlock(hosts),
        DialNumberBlock(hosts),
        CallEndBlock(hosts),
        CallAnswerBlock(hosts),
        UssdRequestBlock(hosts),
        MobileOperatorBlock(hosts),
        RoamingBlock(hosts),
        SubscriptionPickBlock(ui, hosts),
        SubscriptionDefaultGetBlock(hosts),
        SmsSendBlock(hosts),
        SmsReceivedBlock(hosts),
        SmsSentBlock(hosts),
        ComposeSmsBlock(hosts),
        ComposeEmailBlock(hosts),
    )

    /** Package 4 "Content, File & Settings". */
    fun package4(ui: UiHosts, hosts: ContentHosts): List<BlockDefinition> = listOf(
        AccountPickBlock(ui),
        ContentChangedBlock(hosts),
        ContentReadBlock(hosts),
        ContentWriteBlock(hosts),
        ContentQueryBlock(hosts),
        ContentPickBlock(ui),
        ContentViewBlock(hosts),
        FileDeleteBlock(hosts),
        FileCopyBlock(hosts),
        FileMoveBlock(hosts),
        FileExistsBlock(hosts),
        FileListBlock(hosts),
        FileMakeDirectoryBlock(hosts),
        FileReadTextBlock(hosts),
        FileWriteBlock(hosts),
        FilePickBlock(ui, hosts),
        StorageSpaceBlock(hosts),
    ) + cloudDriveBlocks(hosts, CloudDrive.GOOGLE) + DriveShareBlock(hosts) + cloudDriveBlocks(hosts, CloudDrive.ONEDRIVE) + listOf(
        SystemSettingGetBlock(hosts),
        SystemSettingSetBlock(hosts),
        RingerModeBlock(hosts),
        RingerModeSetBlock(hosts),
        ScreenBrightnessBlock(hosts),
        ScreenBrightnessSetBlock(hosts),
        ScreenOffTimeoutBlock(hosts),
        ScreenOffTimeoutSetBlock(hosts),
    )

    /** Package 5 "Sensor". */
    fun package5(sensors: SensorHost): List<BlockDefinition> = listOf(
        AltitudeBlock(sensors),
        AmbientLightBlock(sensors),
        RotationSpeedBlock(sensors),
        SpeedBlock(sensors),
        AmbientTemperatureBlock(sensors),
        AtmosphericPressureBlock(sensors),
        DeviceAccelerationBlock(sensors),
        DeviceHingeAngleBlock(sensors),
        DeviceOrientationBlock(sensors),
        HeartRateBlock(sensors),
        MagneticFieldStrengthBlock(sensors),
        MotionGestureBlock(sensors),
        PedometerBlock(sensors),
        PhysicalActivityBlock(sensors),
        ProximityBlock(sensors),
        RelativeHumidityBlock(sensors),
        SignificantMotionBlock(sensors),
        UserAsleepBlock(sensors),
    )

    /** Package 6: Bluetooth (RESEARCH §18). */
    fun package6(ui: UiHosts, bt: BluetoothHost): List<BlockDefinition> = listOf(
        BluetoothEnabledBlock(bt),
        BluetoothSetStateBlock(bt),
        BluetoothDeviceConnectedBlock(bt),
        BluetoothDeviceConnectBlock(bt),
        BluetoothDeviceDisconnectBlock(bt),
        BluetoothDevicePairBlock(bt),
        BluetoothDeviceUnpairBlock(bt),
        BluetoothDevicePickBlock(ui, bt),
        BluetoothDeviceScanBlock(bt),
        BluetoothGattReadBlock(bt),
        BluetoothTetheringEnabledBlock(bt),
        BluetoothTetheringSetStateBlock(bt),
        BluetoothDeviceActiveSetBlock(bt),
        BluetoothScoSetStateBlock(bt),
    )

    /** Shell blocks of the Apps category, plain and through the privileged service (RESEARCH §19). */
    fun shell(content: ContentHosts, shells: ShellHosts): List<BlockDefinition> = listOf(
        ShellCommandBlock(shells.shell) { content.storage.root.path },
        ShellCommandPrivilegedBlock(shells.privileged) { content.storage.root.path },
    )

    /** Wi-Fi, airplane mode, mobile data, NFC, power save and night mode (RESEARCH §22). */
    fun switches(host: SwitchHost, shells: ShellHosts): List<BlockDefinition> {
        val control = SwitchControl(host, shells.privileged)
        return SwitchInfo.ALL.flatMap { listOf(SwitchEnabledBlock(it, host), SwitchSetStateBlock(it, control)) } +
            listOf(NightModeEnabledBlock(host), NightModeSetStateBlock(control))
    }

    /** Battery & power category (RESEARCH §23). */
    fun power(power: PowerHost, shells: ShellHosts): List<BlockDefinition> = listOf(
        BatteryChargingBlock(power),
        BatteryLevelBlock(power),
        BatteryPropertiesBlock(power),
        PowerSourcePluggedBlock(power),
        DeviceInteractiveBlock(power),
        DeviceDozeActiveBlock(power),
        DeviceDozeSetStateBlock(power, shells.privileged),
        DeviceKeepAwakeBlock(power),
        DevicePowerOffBlock.reboot(power, shells.privileged),
        DevicePowerOffBlock.restart(power, shells.privileged),
        DevicePowerOffBlock.shutdown(power, shells.privileged),
        DisplayPowerModeBlock(power),
    )

    /** Apps category: intents, broadcasts, app state and app operations (RESEARCH §24). */
    fun apps(ui: UiHosts, apps: AppHost, shells: ShellHosts): List<BlockDefinition> = listOf(
        AppStartBlock(apps),
        AppDecisionBlock(ui, apps),
        ServiceStartBlock(apps),
        BroadcastSendBlock(apps),
        BroadcastDecisionBlock(apps),
        BroadcastReceiveBlock(apps),
        ResolveBlock.activity(ui, apps),
        ResolveBlock.receiver(ui, apps),
        ResolveBlock.service(ui, apps),
        PreferredActivityBlock(apps),
        AppInstalledBlock(apps),
        AppForegroundBlock(apps),
        AppKillBlock(apps, shells.privileged),
        AppKillBackgroundBlock(apps, shells.privileged),
        AppListBlock(apps),
        AppPickBlock(ui, apps),
        AppUsageBlock(apps),
        AppClearCacheBlock(apps, shells.privileged),
        AppOpModeBlock(apps, shells.privileged),
        AppOpModeSetBlock(apps, shells.privileged),
        AppStartVoiceBlock(apps),
        AppShortcutInstallBlock(apps),
        AppShortcutUpdateBlock(apps),
        AppShortcutStartBlock(apps),
    )

    /** Location category (RESEARCH §25). */
    fun location(ui: UiHosts, location: LocationHost, apps: AppHost, shells: ShellHosts): List<BlockDefinition> = listOf(
        GeocodingBlock(location),
        GeocodingReverseBlock(location),
        LocationAtBlock(location),
        LocationGetBlock(location),
        LocationMockBlock(location),
        LocationPickBlock(ui),
        LocationProviderEnabledBlock(location),
        LocationProviderSetStateBlock(location, shells.privileged),
        LocationShowBlock(apps),
        WeatherBlock(location),
    )

    /** Camera & sound category (RESEARCH §26): a subset of 24 of Automate's 52 blocks. */
    fun sound(ui: UiHosts, audio: AudioHost, content: ContentHosts): List<BlockDefinition> = listOf(
        AudioDeviceConnectedBlock(audio),
        AudioPlayerControlBlock(audio),
        AudioStreamMutedBlock(audio),
        AudioStreamSetMuteBlock(audio),
        AudioVolumeBlock(audio),
        AudioVolumeSetBlock(audio),
        CameraAvailableBlock(audio),
        FlashlightEnabledBlock(audio),
        FlashlightSetStateBlock(audio),
        MediaPlayingBlock(audio),
        MicrophoneMutedBlock(audio),
        MicrophoneSetMuteBlock(audio),
        RingtonePickBlock(ui),
        SoundPlayBlock(audio),
        SoundStopBlock(audio),
        SpeakBlock(audio),
        SpeakStopBlock(audio),
        SpeakToFileBlock(audio, content.storage),
        SpeakerphoneOnBlock(audio),
        SpeakerphoneSetStateBlock(audio),
        TonePlayBlock(audio),
        ToneStopBlock(audio),
        VibrateBlock(audio),
        VibrateStopBlock(audio),
    )

    /** Second Camera & sound package (RESEARCH §28): recording, speech, images, QR codes, media store; 18 blocks. */
    fun media(ui: UiHosts, media: MediaHost, content: ContentHosts, images: ImageStore = ImageStore()): List<BlockDefinition> = listOf(
        AudioDeviceRecordingBlock(media),
        AudioRecordBlock(media, content.storage),
        AudioRecordStopBlock(media),
        CaptureImageBlock(ui, content.storage),
        CaptureVideoBlock(ui, content.storage),
        ImageCropBlock(images),
        ImageFlipBlock(images),
        ImageLoadBlock(media, images, content.storage),
        ImageRescaleBlock(images),
        ImageRotateBlock(images),
        ImageSampleColorBlock(images),
        ImageUnloadBlock(images),
        ImageWriteBlock(media, images, content.storage),
        MediaStoreAddBlock(media, content.storage),
        MediaTagsReadBlock(media, content.storage),
        QrCodeGenerateBlock(media, content.storage),
        SoundLevelBlock(media),
        SpeechRecognitionBlock(media),
    )

    /** Camera pictures, videos and screenshots (RESEARCH §29); 4 blocks. */
    fun camera(camera: CameraHost, content: ContentHosts, shells: ShellHosts): List<BlockDefinition> = listOf(
        TakePictureBlock(camera, content.storage),
        VideoRecordBlock(camera, content.storage),
        VideoRecordStopBlock(camera),
        ScreenshotBlock(camera, content.storage, shells.privileged),
    )

    /** Connectivity category (RESEARCH §27, §39): network state, Wi-Fi, HTTP, USB, tethering and more; 27 blocks. */
    fun connectivity(ui: UiHosts, net: NetHost, content: ContentHosts, shells: ShellHosts, server: HttpServerHub): List<BlockDefinition> = listOf(
        DataNetworkDefaultBlock(net),
        DataUsageBlock(net),
        HttpAcceptBlock(server, content.storage),
        HttpRequestBlock(net, content.storage),
        HttpResponseBlock(server, content.storage),
        InfraredTransmitBlock(net),
        MobileDataNetworkTypeBlock(net),
        NetworkServiceDiscoverBlock(net),
        NetworkThroughputBlock(net),
        PingBlock(net),
        RestrictBackgroundDataEnabledBlock(net),
        RestrictBackgroundDataSetStateBlock(net, shells.privileged),
        UsbConfiguredBlock(net),
        UsbDeviceAttachedBlock(net),
        WakeOnLanSendBlock(net),
        WifiHotspotEnabledBlock(net),
        WifiNetworkConnectedBlock(net),
        WifiNetworkPickBlock(ui, net),
        WifiNetworkScanBlock(net),
        WifiSignalStrengthBlock(net),
    ) + tetherBlocks(net, shells.privileged)

    /** Calendar, contacts, content providers, databases, Clock app and account sync (RESEARCH §30); 18 blocks. */
    fun personal(ui: UiHosts, personal: PersonalHosts, content: ContentHosts): List<BlockDefinition> = listOf(
        AccountSyncEnabledBlock(personal),
        AccountSyncRequestBlock(personal),
        AccountSyncSetStateBlock(personal),
        AlarmBlock(personal),
        AlarmAddBlock(personal),
        CalendarEventAddBlock(personal, content),
        CalendarEventGetBlock(personal, content),
        CalendarEventQueryBlock(personal, content),
        CalendarPickBlock(ui, personal),
        ContactPickBlock(ui),
        ContactQueryBlock(personal, content),
        ContentDeleteBlock(personal, content),
        ContentInsertBlock(personal, content),
        ContentProviderCallBlock(personal, content),
        ContentUpdateBlock(personal, content),
        DatabaseModifyBlock(personal, content),
        DatabaseQueryBlock(personal, content),
        TimerAddBlock(personal),
    )

    /** Interface 0.23.0: device state, displays, Color pick? and notifications of other apps (RESEARCH §31). */
    fun deviceUi(ui: UiHosts, deviceUi: DeviceUiHosts, content: ContentHosts): List<BlockDefinition> = listOf(
        CarModeEnabledBlock(deviceUi.device),
        CarModeSetStateBlock(deviceUi.device),
        ColorPickBlock(ui),
        DeviceDockedBlock(deviceUi.device),
        DeviceSecureBlock(deviceUi.device),
        DeviceUnlockedBlock(deviceUi.device),
        DisplayMetricsGetBlock(deviceUi.device),
        DisplayOnBlock(deviceUi.device),
        DisplayQueryBlock(deviceUi.device),
        HardwareKeyboardVisibleBlock(deviceUi.device),
        NotificationActionBlock(ui),
        NotificationInteractBlock(deviceUi),
        NotificationPostedBlock(deviceUi, content),
        NotificationSnoozeBlock(ui, deviceUi),
        ScreenOrientationBlock(deviceUi.device),
        ScreenOrientationSetBlock(deviceUi.device),
        WiredHeadsetPluggedBlock(deviceUi.device),
    )

    /** Interface 0.24.0: UI access through accessibility, keys, gestures and the screen lock (RESEARCH §32). */
    fun accessibility(a11y: AccessibilityHosts): List<BlockDefinition> = listOf(
        AccessibilityButtonBlock(a11y),
        DeviceLockBlock(a11y),
        FingerprintGestureBlock(a11y),
        FullscreenBlock(a11y),
        InspectLayoutBlock(a11y),
        InspectTextEditBlock(a11y),
        InteractBlock(a11y),
        InteractTouchBlock(a11y),
        KeyPressedBlock(a11y),
        KeySendBlock(a11y),
        KeySendCharactersBlock(a11y),
        ScreenLockSetStateBlock(a11y),
        SoftwareKeyboardVisibleBlock(a11y),
        SplitScreenModeEnabledBlock(a11y),
        ToastPostedBlock(a11y),
    )

    /** Settings blocks of 0.25.0: Do Not Disturb, ringtones, input methods, language, wallpaper, profiles (RESEARCH §33). */
    fun systemSettings(ui: UiHosts, sys: SystemSettingsHosts, content: ContentHosts): List<BlockDefinition> = listOf(
        CmProfileBlock(sys),
        CmProfileSetBlock(sys),
        InputMethodPickBlock(ui, sys),
        InputMethodSetBlock(sys),
        InterruptionsBlock(sys),
        InterruptionsSetBlock(sys),
        NotificationPolicyGetBlock(sys),
        NotificationPolicySetBlock(sys),
        RingtoneGetBlock(sys),
        RingtoneSetBlock(sys),
        SystemLanguageGetBlock(sys),
        SystemLanguageSetBlock(sys),
        SystemPropertyGetBlock(sys),
        WallpaperColorsGetBlock(sys),
        WallpaperImageSetBlock(sys, content),
        WallpaperLiveSetBlock(sys),
    )

    /** Interface blocks of 0.26.0: statistics, logins, channels, media buttons, LED, floating button, tiles, web dialog (RESEARCH §34), icon pick (§36). */
    fun extraUi(ui: UiHosts, extras: ExtraUiHosts): List<BlockDefinition> = listOf(
        AttentionLightBlock(extras),
        DialogWebBlock(ui),
        FeatureUsageBlock(extras),
        FloatingButtonShowBlock(extras),
        IconPickBlock(ui),
        LoginFailedBlock(extras),
        MediaButtonBlock(extras),
        NotificationChannelPickBlock(ui, extras),
        QuickSettingsTileShowBlock(extras),
    )

    /** Process text selection/set and Assist request: fibers the user picks from another app (RESEARCH §35). */
    fun entries(hub: EntryHub): List<BlockDefinition> = listOf(
        AssistRequestBlock(hub),
        ProcessTextSelectionBlock(hub),
        ProcessTextSetBlock(hub),
    )

    /** Custom interfaces: widgets (0.29.0, RESEARCH §37), screensavers and live wallpapers (0.30.0, §38). */
    fun customInterfaces(hub: InterfaceHub): List<BlockDefinition> = listOf(
        InterfaceAdapterUpdateBlock(hub),
        InterfaceClickedBlock(hub),
        InterfaceItemRequestBlock(hub),
        InterfaceLayoutUpdateBlock(hub),
        InterfaceRequestBlock(hub),
        ScreensaverCreatedBlock(hub),
        ScreensaverSetupBlock(hub),
        WallpaperCreatedBlock(hub),
        WallpaperSetupBlock(hub),
        WidgetConfigureBlock(hub),
    )

    /** All blocks of FlowPilot: the engine's standard blocks plus the Android blocks. */
    fun registry(
        ui: UiHosts,
        phone: PhoneHosts,
        content: ContentHosts,
        sensors: SensorHost,
        bt: BluetoothHost,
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
        server: HttpServerHub = HttpServerHub(),
        entries: EntryHub = EntryHub.shared,
        interfaces: InterfaceHub = InterfaceHub.shared,
        nfc: NfcHub = NfcHub.shared,
        screening: ScreeningHub = ScreeningHub.shared,
        share: ShareHub = ShareHub.shared,
        profiles: ProfileHost = ProfileHost.NONE,
        launch: LaunchHub = LaunchHub.shared,
        plugins: PluginHost = PluginHost.NONE,
        adb: AdbHost = AdbHost.NONE,
        ai: AiHost = AiHost.NONE,
        agent: AgentHost = AgentHost.NONE,
    ): BlockRegistry =
        BlockRegistry(
            StandardBlocks.all + package2(ui, interfaces) + package3(ui, phone) + package4(ui, content) + package5(sensors) +
                package6(ui, bt) + shell(content, shells) + switches(switches, shells) + power(power, shells) +
                apps(ui, apps, shells) + location(ui, location, apps, shells) +
                sound(ui, audio, content) + connectivity(ui, net, content, shells, server) +
                media(ui, media, content) + camera(camera, content, shells) + personal(ui, personal, content) +
                deviceUi(ui, deviceUi, content) + accessibility(a11y) + systemSettings(ui, sys, content) + extraUi(ui, extras) + entries(entries) +
                customInterfaces(interfaces) + nfcBlocks(ui, nfc) + cellBlocks(ui, phone, shells.privileged) +
                screeningBlocks(phone, screening) + mailBlocks(content) + mmsBlocks(phone, content) +
                shareBlocks(ui, content, share) + storageBlocks(content) + ftpBlocks(content) +
                appExtraBlocks(shells, profiles, launch) + powerExtraBlocks(shells, media, content.storage) +
                pluginBlocks(plugins) + adbBlocks(shells, adb, { content.storage.root.path }, content.io) + aiBlocks(ai, agent, ui.dialogs, a11y.ui, DocumentReader(content, media)) +
                listOf(AiTalkBlock(ai, audio, media, DocumentReader(content, media)), SpeakFileBlock(audio, DocumentReader(content, media))),
        )
}

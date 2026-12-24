package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")
private val WHEN_COMPLETE = ProceedMode("when_complete", "When complete", "Pause until the playback has completed.")

private fun streamParam(default: AudioStream, help: String) = ParamSpec(
    "stream", "Audio stream", ParamType.CHOICE, Value.Text(default.id), choices = AudioStream.CHOICES, help = help,
)

internal fun percentParam(id: String, label: String, help: String, default: Int? = 100) = ParamSpec(
    id, label, ParamType.NUMBER, default?.let { Value.of(it) } ?: Value.Null, help = help, unit = "%",
)

private val POPUP = ParamSpec("popup", "Popup", ParamType.BOOLEAN, Value.FALSE, help = "Show the system volume popup.")
private val TEST_SOUND = ParamSpec("testSound", "Test sound", ParamType.BOOLEAN, Value.FALSE,
    help = "Play a test sound; may not work on Android 6+.")
private val CHANNEL = ParamSpec("channel", "Notification channel", ParamType.TEXT,
    help = "ID of a notification channel for a notification during playback; default is no notification.", picker = ParamPicker.CHANNEL)
private val CAMERA = ParamSpec("camera", "Camera", ParamType.TEXT, picker = ParamPicker.CAMERA,
    help = "Camera id, see Current values; default is the first back-facing camera with a flash.")

private fun BlockContext.stream(default: AudioStream): AudioStream {
    val text = text("stream")?.trim()?.ifEmpty { null } ?: return default
    return AudioStream.byId(text) ?: invalidArgument("Audio stream", "unknown stream '$text'")
}

/** A percentage argument as fraction; [max] percent at most, more than 0 if [positive]. */
internal fun BlockContext.fraction(id: String, label: String, default: Double, max: Double = 100.0, positive: Boolean = false): Double {
    val percent = number(id, label) ?: return default
    if (percent < 0 || percent > max || (positive && percent == 0.0)) {
        invalidArgument(label, if (positive) "must be greater than 0 and at most ${max.toInt()} %" else "must be 0 to ${max.toInt()} %")
    }
    return percent / 100
}

private fun BlockContext.focus(stream: AudioStream, default: AudioFocus? = null): AudioFocus {
    val text = text("focus")?.trim()?.ifEmpty { null }
        ?: return default ?: if (stream == AudioStream.MUSIC) AudioFocus.NORMAL else AudioFocus.TRANSIENT_MAY_DUCK
    return AudioFocus.byId(text) ?: invalidArgument("Audio focus", "unknown focus '$text'")
}

private fun live(changes: Flow<Unit>, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> = flow {
    emit(read())
    changes.collect { emit(read()) }
}.catch { }

/** Checks [test]; with When changed it first waits until the result differs from the current one. */
private suspend fun BlockContext.check(changes: Flow<Unit>, test: () -> Boolean): Port {
    if (proceed == WHEN_CHANGED.id) {
        val initial = test()
        waitFor { changes.first { test() != initial } }
    }
    return if (test()) Port.YES else Port.NO
}

private fun yesNo(on: Boolean) = if (on) "Yes" else "No"

private fun streamLabel(block: Block, default: AudioStream) = (AudioStream.byId(block.paramText("stream")) ?: default).label

/** Audio volume?: the volume of a stream, optionally checked against a range. */
class AudioVolumeBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_volume"
    override val displayName = "Audio volume?"
    override val description = "Checks the volume of an audio stream in percent. With minimum and maximum the volume " +
        "must be within the range, with only one of them at least the minimum or at most the maximum; with neither the " +
        "volume is only assigned (YES). With When changed the fiber pauses until the volume entered or left the range " +
        "(without a range: until it changed)."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        percentParam("minimum", "Minimum volume", "Minimum volume in percent.", null),
        percentParam("maximum", "Maximum volume", "Maximum volume in percent.", null),
        streamParam(AudioStream.VOICE_CALL, "Audio stream; default is Voice call."),
    )
    override val outputs = listOf(OutputSpec("volume", "Current volume", "Volume of the stream in percent."))

    override fun summary(block: Block): String {
        val min = block.paramText("minimum")
        val max = block.paramText("maximum")
        val stream = streamLabel(block, AudioStream.VOICE_CALL)
        return when {
            min != null && max != null -> "$stream volume $min–$max %?"
            min != null -> "$stream volume ≥ $min %?"
            max != null -> "$stream volume ≤ $max %?"
            else -> "$stream volume"
        }
    }

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val stream = AudioStream.byId(block.paramText("stream")) ?: AudioStream.VOICE_CALL
        return live(audio.volumeChanges()) { listOf(CurrentValue("Volume", audio.volume(stream).toString(), "%")) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("minimum", "Minimum volume")
        val max = ctx.number("maximum", "Maximum volume")
        val stream = ctx.stream(AudioStream.VOICE_CALL)
        if (ctx.proceed == WHEN_CHANGED.id) {
            if (min == null && max == null) {
                val initial = audio.volume(stream)
                ctx.waitFor { audio.volumeChanges().first { audio.volume(stream) != initial } }
            } else {
                val initial = VolumeRange.matches(audio.volume(stream), min, max)
                ctx.waitFor { audio.volumeChanges().first { VolumeRange.matches(audio.volume(stream), min, max) != initial } }
            }
        }
        val volume = audio.volume(stream)
        ctx.setOutput("volume", Value.of(volume))
        return if (VolumeRange.matches(volume, min, max)) Port.YES else Port.NO
    }
}

/** Audio volume set: changes the volume of a stream. */
class AudioVolumeSetBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_volume_set"
    override val displayName = "Audio volume set"
    override val description = "Changes the volume of an audio stream. Changing the Ring volume may change Do Not " +
        "Disturb and then needs the Do Not Disturb privilege. On some devices (e.g. OnePlus, Realme with Android 12+) " +
        "the Media and music volume is unreliable; try the Accessibility stream instead."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        percentParam("volume", "Volume", "Volume in percent.", null),
        streamParam(AudioStream.VOICE_CALL, "Audio stream; default is Voice call."),
        POPUP,
        TEST_SOUND,
    )

    override fun summary(block: Block) =
        "${streamLabel(block, AudioStream.VOICE_CALL)} volume" + (block.paramText("volume")?.let { " $it %" } ?: "")

    override suspend fun execute(ctx: BlockContext): Port {
        val volume = ctx.number("volume", "Volume") ?: invalidArgument("Volume", "must be set")
        if (volume < 0 || volume > 100) invalidArgument("Volume", "must be 0 to 100 %")
        audio.setVolume(ctx.stream(AudioStream.VOICE_CALL), volume, ctx.param("popup").truthy, ctx.param("testSound").truthy)
        return Port.OK
    }
}

/** Audio stream muted?: whether a stream is muted. */
class AudioStreamMutedBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_stream_muted"
    override val displayName = "Audio stream muted?"
    override val description = "Checks whether an audio stream is muted."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val params = listOf(streamParam(AudioStream.RING, "Audio stream to check; default is Ring."))

    override fun summary(block: Block) = "${streamLabel(block, AudioStream.RING)} muted?"

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val stream = AudioStream.byId(block.paramText("stream")) ?: AudioStream.RING
        return live(audio.volumeChanges()) { listOf(CurrentValue("Muted", yesNo(audio.isMuted(stream)))) }
    }

    override suspend fun execute(ctx: BlockContext): Port =
        if (audio.isMuted(ctx.stream(AudioStream.RING))) Port.YES else Port.NO
}

/** Audio stream set mute: mutes or unmutes a stream. */
class AudioStreamSetMuteBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_stream_set_mute"
    override val displayName = "Audio stream set mute"
    override val description = "Mutes or unmutes an audio stream. Changing the Ring stream may change Do Not Disturb " +
        "and then needs the Do Not Disturb privilege."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("state", "State", ParamType.BOOLEAN, Value.TRUE, help = "Mute (checked) or unmute the stream."),
        streamParam(AudioStream.RING, "Audio stream to mute or unmute; default is Ring."),
        POPUP,
        TEST_SOUND,
    )

    override fun summary(block: Block): String {
        val stream = streamLabel(block, AudioStream.RING)
        return when (block.paramText("state")) {
            "true" -> "Mute $stream"
            "false" -> "Unmute $stream"
            else -> displayName
        }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        audio.setMuted(ctx.stream(AudioStream.RING), ctx.param("state").truthy, ctx.param("popup").truthy, ctx.param("testSound").truthy)
        return Port.OK
    }
}

/** Microphone muted?: whether the microphone is muted. */
class MicrophoneMutedBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.microphone_muted"
    override val displayName = "Microphone muted?"
    override val description = "Checks whether the microphone is muted. With When changed (Android 9+) the fiber " +
        "pauses until it has been muted or unmuted."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block) =
        live(audio.microphoneChanges()) { listOf(CurrentValue("Microphone muted", yesNo(audio.microphoneMuted()))) }

    override suspend fun execute(ctx: BlockContext) = ctx.check(audio.microphoneChanges()) { audio.microphoneMuted() }
}

/** Microphone set mute: mutes or unmutes the microphone. */
class MicrophoneSetMuteBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.microphone_set_mute"
    override val displayName = "Microphone set mute"
    override val description = "Mutes or unmutes the microphone. Android documents this for communication apps; some " +
        "devices ignore it outside of calls."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("state", "Microphone", ParamType.BOOLEAN, Value.TRUE, help = "Mute (checked) or unmute the microphone."),
    )

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Mute microphone"
        "false" -> "Unmute microphone"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        audio.setMicrophoneMuted(ctx.param("state").truthy)
        return Port.OK
    }
}

/** Speakerphone on?: whether the speakerphone is on. */
class SpeakerphoneOnBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.speakerphone_on"
    override val displayName = "Speakerphone on?"
    override val description = "Checks whether the speakerphone is on. With When changed (Android 10+) the fiber " +
        "pauses until it has been turned on or off."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block) =
        live(audio.speakerphoneChanges()) { listOf(CurrentValue("Speakerphone", if (audio.speakerphoneOn()) "On" else "Off")) }

    override suspend fun execute(ctx: BlockContext) = ctx.check(audio.speakerphoneChanges()) { audio.speakerphoneOn() }
}

/** Speakerphone set state: turns the speakerphone on or off. */
class SpeakerphoneSetStateBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.speakerphone_set_state"
    override val displayName = "Speakerphone set state"
    override val description = "Turns the speakerphone on or off. Directly after Call incoming? or Call outgoing? the " +
        "phone app may undo it; insert a short delay. An official Android feature that still doesn't work on all devices."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("state", "Speakerphone", ParamType.BOOLEAN, Value.TRUE, help = "Turn the speakerphone on (checked) or off."),
    )

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Speakerphone on"
        "false" -> "Speakerphone off"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        audio.setSpeakerphone(ctx.param("state").truthy)
        return Port.OK
    }
}

/** Audio device connected?: whether a matching audio device is connected. */
class AudioDeviceConnectedBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_device_connected"
    override val displayName = "Audio device connected?"
    override val description = "Checks whether an audio device is connected. With When changed the fiber pauses until " +
        "a matching device has been connected (YES) or disconnected (NO). Unset filters match any device."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("deviceType", "Device type", ParamType.CHOICE, choices = AudioDeviceType.CHOICES,
            help = "Type of audio device; default is any."),
        ParamSpec("deviceMode", "Device mode", ParamType.CHOICE, choices = MODES,
            help = "Input and/or output mode of the device; default is any."),
        ParamSpec("brand", "Device brand", ParamType.TEXT,
            help = "Brand/product name of the device, may contain * and ?; default is any."),
        ParamSpec("address", "Device address", ParamType.TEXT,
            help = "Hardware \"address\" of the device, depends on the type; default is any (Android 9+)."),
    )
    override val outputs = listOf(
        OutputSpec("id", "Connected device id", "Id of the device; changes on reboot and reconnect."),
        OutputSpec("type", "Connected device type", "Type of the device."),
        OutputSpec("mode", "Connected device mode", "Mode of the device: input, output or input_output."),
        OutputSpec("brand", "Connected device brand", "Brand/product name of the device."),
        OutputSpec("address", "Connected device address", "Hardware \"address\" of the device (Android 9+)."),
    )

    override fun summary(block: Block) =
        AudioDeviceType.byId(block.paramText("deviceType"))?.let { "${it.label} connected?" } ?: displayName

    override fun liveValues(block: Block) = live(audio.deviceChanges()) {
        val devices = audio.devices()
        listOf(
            CurrentValue("Connected devices", devices.size.toString()),
            CurrentValue("Types", devices.map { it.type.label }.distinct().joinToString().ifEmpty { "–" }),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val filter = filter(ctx)
        val initial = audio.devices().filter(filter)
        if (ctx.proceed != WHEN_CHANGED.id) {
            assign(ctx, initial.firstOrNull())
            return if (initial.isEmpty()) Port.NO else Port.YES
        }
        val before = initial.mapTo(HashSet()) { it.id }
        val now = ctx.waitFor {
            audio.deviceChanges().first { audio.devices().filter(filter).mapTo(HashSet()) { it.id } != before }
            audio.devices().filter(filter)
        }
        val added = now.firstOrNull { it.id !in before }
        if (added != null) {
            assign(ctx, added)
            return Port.YES
        }
        val ids = now.mapTo(HashSet()) { it.id }
        assign(ctx, initial.firstOrNull { it.id !in ids })
        return Port.NO
    }

    private fun filter(ctx: BlockContext): (AudioDevice) -> Boolean {
        val typeText = ctx.text("deviceType")?.trim()?.ifEmpty { null }
        val type = typeText?.let { AudioDeviceType.byId(it) ?: invalidArgument("Device type", "unknown type '$it'") }
        val mode = ctx.text("deviceMode")?.trim()?.ifEmpty { null }
        if (mode != null && MODES.none { it.id == mode }) invalidArgument("Device mode", "unknown mode '$mode'")
        val brand = ctx.text("brand")?.trim()?.ifEmpty { null }
        val address = ctx.text("address")?.trim()?.ifEmpty { null }
        return { d ->
            (type == null || d.type == type) &&
                when (mode) {
                    "input" -> d.input
                    "output" -> d.output
                    "input_output" -> d.input && d.output
                    else -> true
                } &&
                (brand == null || globMatches(brand, d.productName)) &&
                (address == null || address.equals(d.address, ignoreCase = true))
        }
    }

    private fun assign(ctx: BlockContext, device: AudioDevice?) {
        ctx.setOutput("id", device?.let { Value.of(it.id) } ?: Value.Null)
        ctx.setOutput("type", Value.of(device?.type?.id))
        ctx.setOutput("mode", Value.of(device?.mode))
        ctx.setOutput("brand", Value.of(device?.productName))
        ctx.setOutput("address", Value.of(device?.address))
    }

    private companion object {
        val MODES = listOf(Choice("input", "Input"), Choice("output", "Output"), Choice("input_output", "Input and output"))
    }
}

/** Audio player control: sends a command to a media player. */
class AudioPlayerControlBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.audio_player_control"
    override val displayName = "Audio player control"
    override val description = "Sends a command to an audio player. With package and/or receiver class a specific " +
        "player is targeted. Transport controls talk to the player's media session and ignore the receiver class. " +
        "If a player doesn't react, leave the receiver class empty or try another method. Broadcast supports neither " +
        "Rewind, Fast forward nor Seek to; Seek to needs Transport controls."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("command", "Command", ParamType.CHOICE, Value.Text(PlayerCommand.PLAY_PAUSE.id),
            choices = PlayerCommand.entries.map { Choice(it.id, it.label) }, help = "Command to send; default is Play/Pause."),
        ParamSpec("seekPosition", "Seek position", ParamType.DURATION,
            help = "Position to seek to, only for Seek to; default is the beginning."),
        ParamSpec("method", "Method", ParamType.CHOICE, Value.Text(PlayerMethod.BROADCAST.id),
            choices = PlayerMethod.entries.map { Choice(it.id, it.label) }, help = "How the command is sent; default is Broadcast."),
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of the player to control; default is any."),
        ParamSpec("receiverClass", "Receiver class", ParamType.TEXT,
            help = "Class name of the player's media button receiver; ignored by Transport controls."),
    )
    override val notice = "Transport controls need notification access (Settings → Privileges)."

    override fun summary(block: Block) =
        PlayerCommand.entries.firstOrNull { it.id == block.paramText("command") }?.let { "Player ${it.label}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val commandText = ctx.text("command")?.trim()?.ifEmpty { null } ?: PlayerCommand.PLAY_PAUSE.id
        val command = PlayerCommand.entries.firstOrNull { it.id.equals(commandText, ignoreCase = true) }
            ?: invalidArgument("Command", "unknown command '$commandText'")
        val methodText = ctx.text("method")?.trim()?.ifEmpty { null } ?: PlayerMethod.BROADCAST.id
        val method = PlayerMethod.entries.firstOrNull { it.id.equals(methodText, ignoreCase = true) }
            ?: invalidArgument("Method", "unknown method '$methodText'")
        if (method == PlayerMethod.BROADCAST &&
            command in listOf(PlayerCommand.REWIND, PlayerCommand.FAST_FORWARD, PlayerCommand.SEEK_TO)
        ) {
            invalidArgument("Command", "${command.label} isn't supported by the Broadcast method")
        }
        if (command == PlayerCommand.SEEK_TO && method != PlayerMethod.TRANSPORT_CONTROLS) {
            invalidArgument("Command", "Seek to needs the Transport controls method")
        }
        val seek = ctx.number("seekPosition", "Seek position")
        if (seek != null && seek < 0) invalidArgument("Seek position", "must not be negative")
        val pkg = ctx.text("package")?.trim()?.ifEmpty { null }
        val receiver = ctx.text("receiverClass")?.trim()?.ifEmpty { null }
        audio.control(command, method, pkg, receiver, if (command == PlayerCommand.SEEK_TO) ((seek ?: 0.0) * 1000).toLong() else null)
        return Port.OK
    }
}

/** Media playing?: whether a media session plays. */
class MediaPlayingBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.media_playing"
    override val displayName = "Media playing?"
    override val description = "Checks audio or video playback. With When changed the fiber pauses until playback " +
        "started or, if the player reports it, a track was skipped (YES), or playback stopped or paused (NO). Only " +
        "works with players that publish a media session, usually shown as media controls in the notification shade " +
        "and on the lock screen."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(SoundPermissions.notificationAccess)
    override val params = listOf(
        ParamSpec("package", "Media player package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of the player to check; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("title", "Media title", "Title, if available."),
        OutputSpec("album", "Media album", "Album, if available."),
        OutputSpec("artist", "Media artist", "Artist, if available."),
        OutputSpec("artworkUri", "Media artwork URI", "URI of the album art, if available."),
        OutputSpec("duration", "Media duration", "Duration in seconds, if available."),
        OutputSpec("position", "Current position", "Playback position in seconds, if available."),
        OutputSpec("package", "Media player package", "Package name of the player, if available."),
    )
    override val notice = "Needs notification access (Settings → Privileges); FlowPilot reads only the media sessions, " +
        "not the notifications."

    override fun summary(block: Block) = block.paramText("package")?.let { "$displayName \"$it\"" } ?: displayName

    override fun liveValues(block: Block) = live(audio.mediaChanges()) {
        if (!audio.mediaAccess()) return@live listOf(CurrentValue("Playing", null), CurrentValue("Title", "no notification access"))
        val media = audio.media(block.paramText("package"))
        listOf(CurrentValue("Playing", yesNo(media?.playing == true)), CurrentValue("Title", media?.title ?: "–"))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        if (!audio.mediaAccess()) throw BlockFailure("Notification access missing, see Settings → Privileges", "SecurityException")
        val pkg = ctx.text("package")?.trim()?.ifEmpty { null }
        var media = audio.media(pkg)
        if (ctx.proceed == WHEN_CHANGED.id) {
            val playing = media?.playing == true
            val track = media?.trackKey()
            media = ctx.waitFor {
                audio.mediaChanges().first {
                    val now = audio.media(pkg)
                    val nowPlaying = now?.playing == true
                    nowPlaying != playing || (nowPlaying && now?.trackKey() != track)
                }
                audio.media(pkg)
            }
        }
        ctx.setOutput("title", Value.of(media?.title))
        ctx.setOutput("album", Value.of(media?.album))
        ctx.setOutput("artist", Value.of(media?.artist))
        ctx.setOutput("artworkUri", Value.of(media?.artworkUri))
        ctx.setOutput("duration", media?.durationSeconds?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("position", media?.positionSeconds?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("package", Value.of(media?.packageName))
        return if (media?.playing == true) Port.YES else Port.NO
    }

    private fun MediaInfo.trackKey() = listOf(packageName, title, album, artist)
}

/** Sound play: plays a sound file or content URI. */
class SoundPlayBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.sound_play"
    override val displayName = "Sound play"
    override val description = "Plays a sound. With When complete the fiber pauses until the playback has completed. " +
        "With Repeat the sound loops until a Sound stop block of the same fiber stops it, or the fiber stops. A sound " +
        "URI is usually unique to a device: let the user pick one with Ringtone pick? or Content pick?, or use Tone " +
        "play. Speed and pitch may not work with all devices and formats. \"setDataSource failed\" mostly means the " +
        "URI is inaccessible or not a supported audio format."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val params = listOf(
        ParamSpec("uri", "Sound URI", ParamType.TEXT, help = "Content URI or path of the sound file to play.", picker = ParamPicker.FILE),
        streamParam(AudioStream.NOTIFICATION, "Playback audio stream; default is Notification."),
        percentParam("volume", "Volume", "Playback volume; default is 100 %."),
        percentParam("speed", "Speed", "Playback speed; default is 100 %."),
        percentParam("pitch", "Pitch", "Playback pitch; default is 100 %."),
        ParamSpec("start", "Start position", ParamType.DURATION, help = "Position to start at; default is the beginning."),
        ParamSpec("repeat", "Repeat", ParamType.BOOLEAN, Value.FALSE, help = "Loop the playback."),
        ParamSpec("focus", "Audio focus", ParamType.CHOICE, choices = AudioFocus.CHOICES,
            help = "Audio focus to request; default is Normal for Media and music, otherwise Transient may duck."),
        CHANNEL,
    )
    override val notice = "Few devices play into phone calls through the Voice call stream. Playing a file needs the " +
        "\"access all files\" privilege. Notifications during playback aren't supported yet."

    override fun summary(block: Block) = block.paramText("uri")?.let { "Play ${it.substringAfterLast('/')}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.text("uri")?.trim()?.ifEmpty { null } ?: invalidArgument("Sound URI", "is required")
        val stream = ctx.stream(AudioStream.NOTIFICATION)
        val start = ctx.number("start", "Start position") ?: 0.0
        if (start < 0) invalidArgument("Start position", "must not be negative")
        val spec = SoundSpec(
            uri = uri,
            stream = stream,
            volume = ctx.fraction("volume", "Volume", 1.0),
            speed = ctx.fraction("speed", "Speed", 1.0, max = 600.0, positive = true),
            pitch = ctx.fraction("pitch", "Pitch", 1.0, max = 600.0, positive = true),
            startMillis = (start * 1000).toLong(),
            repeat = ctx.param("repeat").truthy,
            focus = ctx.focus(stream),
        )
        val key = ctx.fiberUri
        if (spec.repeat) ctx.onFiberStop(STOP_KEY) { audio.stopSound(key) }
        if (ctx.proceed == WHEN_COMPLETE.id) ctx.waitFor { audio.playSound(key, spec, true) } else audio.playSound(key, spec, false)
        return Port.OK
    }

    internal companion object {
        const val STOP_KEY = "sound.sound_play"
    }
}

/** Sound stop: stops the fiber's sound playback. */
class SoundStopBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.sound_stop"
    override val displayName = "Sound stop"
    override val description = "Stops the sound playback started by Sound play. Only playbacks of the current fiber are stopped."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val outputs = listOf(OutputSpec("position", "Stop position", "Position in seconds where the playback stopped."))

    override suspend fun execute(ctx: BlockContext): Port {
        val position = audio.stopSound(ctx.fiberUri)
        ctx.removeOnFiberStop(SoundPlayBlock.STOP_KEY)
        ctx.setOutput("position", position?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** Tone play: plays a telephony tone. */
class TonePlayBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.tone_play"
    override val displayName = "Tone play"
    override val description = "Plays a tone. With When complete the fiber pauses for the duration if it is set, " +
        "otherwise until the fiber is stopped. A Tone stop block of the same fiber stops the tone early."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val params = listOf(
        ParamSpec("tone", "Tone", ParamType.CHOICE, Value.Text(Tones.DEFAULT), choices = Tones.CHOICES,
            help = "Tone to play; default is Proprietary beep."),
        streamParam(AudioStream.DTMF, "Playback audio stream; default is DTMF."),
        percentParam("volume", "Volume", "Playback volume; default is 100 %."),
        ParamSpec("duration", "Duration", ParamType.DURATION, help = "Duration of the tone; default is the tone's length."),
    )
    override val notice = "Few devices play into phone calls through the Voice call stream."

    override fun summary(block: Block) =
        Tones.ALL.firstOrNull { it.id == block.paramText("tone") }?.let { "Tone ${it.label}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val toneText = ctx.text("tone")?.trim()?.ifEmpty { null } ?: Tones.DEFAULT
        val tone = Tones.ALL.firstOrNull { it.id.equals(toneText, ignoreCase = true) } ?: invalidArgument("Tone", "unknown tone '$toneText'")
        val stream = ctx.stream(AudioStream.DTMF)
        val volume = ctx.fraction("volume", "Volume", 1.0)
        val duration = ctx.number("duration", "Duration")
        if (duration != null && duration <= 0) invalidArgument("Duration", "must be greater than 0")
        val millis = duration?.let { (it * 1000).toInt() }
        val key = ctx.fiberUri
        ctx.onFiberStop(STOP_KEY) { audio.stopTone(key) }
        if (ctx.proceed == WHEN_COMPLETE.id) {
            ctx.waitFor { audio.playTone(key, tone.id, stream, volume, millis, true) }
        } else {
            audio.playTone(key, tone.id, stream, volume, millis, false)
        }
        return Port.OK
    }

    internal companion object {
        const val STOP_KEY = "sound.tone_play"
    }
}

/** Tone stop: stops the fiber's tone. */
class ToneStopBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.tone_stop"
    override val displayName = "Tone stop"
    override val description = "Stops the tone started by Tone play. Only tones of the current fiber are stopped."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        audio.stopTone(ctx.fiberUri)
        ctx.removeOnFiberStop(TonePlayBlock.STOP_KEY)
        return Port.OK
    }
}

/** Ringtone pick?: the system ringtone picker. */
class RingtonePickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "sound.ringtone_pick"
    override val displayName = "Ringtone pick?"
    override val description = "Lets the user choose a ringtone sound in the system picker. The fiber pauses until " +
        "the user has chosen one (YES), cancelled the dialog or the timeout expired (NO). With Silence chosen the " +
        "sound URI is null."
    override val category = BlockCategory.CAMERA_SOUND
    override val params = listOf(
        ParamSpec("types", "Ringtone types", ParamType.CHOICES, choices = TYPES.map { Choice(it.first, it.second) },
            help = "Types of ringtones to show; default is all."),
        ParamSpec("silence", "Silence", ParamType.BOOLEAN, Value.FALSE, help = "Offer \"Silence\" as a choice."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("uri", "Sound URI", "URI of the chosen ringtone sound."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val chosen = ctx.choiceIds("types")
        val type = if (chosen.isEmpty()) ALL_TYPES else TYPES.withIndex().filter { it.value.first in chosen }.sumOf { 1 shl it.index }
        val extras = Value.Dict()
        extras.entries[EXTRA_TYPE] = Value.of(type)
        extras.convTypes[EXTRA_TYPE] = ExtraType.INT.id
        extras.entries[EXTRA_SHOW_SILENT] = if (ctx.param("silence").truthy) Value.TRUE else Value.FALSE
        extras.convTypes[EXTRA_SHOW_SILENT] = ExtraType.BOOLEAN.id
        return DialogRequest.ActivityStart("Choose a ringtone", IntentSpec(action = ACTION, extras = extras), null)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val r = result as? DialogResult.ActivityResult ?: return Port.NO
        if (r.code != RESULT_OK) return Port.NO
        val picked = (r.extras as? Value.Dict)?.entries?.get(EXTRA_PICKED_URI)
        ctx.setOutput("uri", if (picked is Value.Text) picked else Value.Null)
        return Port.YES
    }

    internal companion object {
        const val ACTION = "android.intent.action.RINGTONE_PICKER"
        const val EXTRA_TYPE = "android.intent.extra.ringtone.TYPE"
        const val EXTRA_SHOW_SILENT = "android.intent.extra.ringtone.SHOW_SILENT"
        const val EXTRA_PICKED_URI = "android.intent.extra.ringtone.PICKED_URI"

        /** RingtoneManager.TYPE_RINGTONE (1), TYPE_NOTIFICATION (2) and TYPE_ALARM (4), in bit order. */
        val TYPES = listOf("ringtone" to "Ringtone", "notification" to "Notification", "alarm" to "Alarm")
        const val ALL_TYPES = 7
        const val RESULT_OK = -1
    }
}

private val SPEECH_PARAMS = listOf(
    ParamSpec("message", "Message", ParamType.TEXT, multiline = true,
        help = "Message to speak; may be an SSML document if the engine supports it."),
    percentParam("rate", "Rate", "Speed of speech; default is 100 %."),
    ParamSpec("language", "Language", ParamType.TEXT, help = "IETF language tag, e.g. en-US; default is the device language.", picker = ParamPicker.LANGUAGE),
    ParamSpec("engine", "Engine", ParamType.TEXT, help = "Speech engine of the phone, or a voice model from Assistant → Models → Voices; default is the system default.", picker = ParamPicker.TTS_ENGINE),
    ParamSpec("offline", "Offline", ParamType.BOOLEAN, Value.FALSE,
        help = "Use only on-device synthesis, if the engine supports it."),
)

private fun BlockContext.speech(stream: AudioStream = AudioStream.NOTIFICATION, volume: Double = 1.0, focus: AudioFocus = AudioFocus.TRANSIENT_MAY_DUCK, message: String? = null) =
    SpeechSpec(
        text = message ?: text("message")?.takeIf { it.isNotBlank() } ?: invalidArgument("Message", "is required"),
        rate = fraction("rate", "Rate", 1.0, max = 600.0, positive = true),
        language = text("language")?.trim()?.ifEmpty { null },
        engine = text("engine")?.trim()?.ifEmpty { null },
        offline = param("offline").truthy,
        stream = stream,
        volume = volume,
        focus = focus,
    )

private fun engines(audio: AudioHost): Flow<List<CurrentValue>> = flow {
    emit(listOf(CurrentValue("Engines", audio.ttsEngines().joinToString { "${it.label} (${it.packageName})" }.ifEmpty { "none" })))
}.catch { emit(listOf(CurrentValue("Engines", null))) }

/** Speak: speaks a message with text-to-speech. */
class SpeakBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.speak"
    override val displayName = "Speak"
    override val description = "Speaks a message with text-to-speech (TTS). With When complete the fiber pauses until " +
        "the speech has completed. A Speak stop block of the same fiber stops it early."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val params = SPEECH_PARAMS + listOf(
        streamParam(AudioStream.NOTIFICATION, "Playback audio stream; default is Notification."),
        percentParam("volume", "Volume", "Playback volume; default is 100 %."),
        ParamSpec("focus", "Audio focus", ParamType.CHOICE, Value.Text(AudioFocus.TRANSIENT_MAY_DUCK.id),
            choices = AudioFocus.CHOICES, help = "Audio focus to request; default is Transient may duck."),
        CHANNEL,
    )
    override val notice = "Few devices play into phone calls through the Voice call stream. Notifications during " +
        "playback aren't supported yet."

    override fun summary(block: Block) = block.paramText("message")?.let { "Speak \"${it.take(30)}\"" } ?: displayName

    override fun liveValues(block: Block) = engines(audio)

    override suspend fun execute(ctx: BlockContext): Port {
        val stream = ctx.stream(AudioStream.NOTIFICATION)
        val spec = ctx.speech(stream, ctx.fraction("volume", "Volume", 1.0), ctx.focus(stream, AudioFocus.TRANSIENT_MAY_DUCK))
        val key = ctx.fiberUri
        if (ctx.proceed == WHEN_COMPLETE.id) ctx.waitFor { audio.speak(key, spec, true) } else audio.speak(key, spec, false)
        return Port.OK
    }
}

/** Speak file: reads a document aloud. FlowPilot's own (⚠ not in Automate, RESEARCH §64). */
class SpeakFileBlock(private val audio: AudioHost, private val documents: DocumentReader) : BlockDefinition {
    override val typeId = "sound.speak_file"
    override val displayName = "Speak file"
    override val description = "Reads a document aloud: text, Markdown, HTML, PDF, Word (docx), OpenDocument (odt) or EPUB. " +
        "With When complete the fiber pauses until the end. A Speak stop block of the same fiber stops it early."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("file", "File", ParamType.TEXT, help = "Document to read aloud.", picker = ParamPicker.FILE),
        ParamSpec("start", "Start", ParamType.NUMBER, help = "Position in the text to start from, in percent; default is 0, the beginning.", unit = "%"),
    ) + SPEECH_PARAMS.filter { it.id != "message" } + listOf(
        streamParam(AudioStream.MUSIC, "Playback audio stream; default is Music."),
        percentParam("volume", "Volume", "Playback volume; default is 100 %."),
        ParamSpec("focus", "Audio focus", ParamType.CHOICE, Value.Text(AudioFocus.TRANSIENT.id),
            choices = AudioFocus.CHOICES, help = "Audio focus to request; default is Transient."),
    )
    override val outputs = listOf(OutputSpec("text", "Text", "The text of the document."))
    override val notice = "PDF needs Android 15, or an updated Android 12 to 14. Scanned pages have no text."

    override fun summary(block: Block) = block.paramText("file")?.let { "Speak ${it.substringAfterLast('/')}" } ?: displayName

    override fun liveValues(block: Block) = engines(audio)

    override suspend fun execute(ctx: BlockContext): Port {
        val start = ctx.number("start", "Start") ?: 0.0
        if (start < 0 || start >= 100) invalidArgument("Start", "must be from 0 to less than 100")
        val stream = ctx.stream(AudioStream.MUSIC)
        val spec = ctx.speech(stream, ctx.fraction("volume", "Volume", 1.0), ctx.focus(stream, AudioFocus.TRANSIENT), message = "")
        val wait = ctx.proceed == WHEN_COMPLETE.id
        val key = ctx.fiberUri
        val text = ctx.waitFor { documents.read(ctx) }
        ctx.setOutput("text", Value.Text(text))
        // from the beginning of a word
        val from = (text.length * start / 100).toInt().let { at -> if (at == 0) 0 else text.indexOfAny(charArrayOf(' ', '\n'), at).coerceAtLeast(0) }
        val parts = DocumentText.chunks(text.substring(from)).map { spec.copy(text = it) }
        if (wait) ctx.waitFor { parts.forEach { audio.speak(key, it, true) } } else parts.forEach { audio.speak(key, it, false) }
        return Port.OK
    }
}

/** Speak stop: stops the fiber's speech. */
class SpeakStopBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.speak_stop"
    override val displayName = "Speak stop"
    override val description = "Stops the speech started by Speak. Only speech of the current fiber is stopped."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        audio.stopSpeech(ctx.fiberUri)
        return Port.OK
    }
}

/** Speak to file: writes text-to-speech to a WAV file. */
class SpeakToFileBlock(private val audio: AudioHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "sound.speak_to_file"
    override val displayName = "Speak to file"
    override val description = "Speaks a message with text-to-speech (TTS) into a WAV file. The fiber pauses until the " +
        "file has been saved. The path may name a new or existing file, or a directory for a file with an automatic " +
        "name. Use Speak to play speech directly."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = SPEECH_PARAMS + ParamSpec("path", "Path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
        help = "File or directory for the audio file; default is a WAV file in the Notifications directory.")
    override val outputs = listOf(OutputSpec("file", "Audio file", "Path of the WAV audio file."))

    override fun summary(block: Block) = block.paramText("path")?.let { "Speak to $it" } ?: displayName

    override fun liveValues(block: Block) = engines(audio)

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.speech()
        storage.checkAccess()
        val path = ctx.text("path")?.trim()?.ifEmpty { null }
        val target = target(path, ctx.currentTimeMillis())
        val file = ctx.waitFor { audio.speakToFile(spec, target) }
        ctx.setOutput("file", Value.Text(file.path))
        return Port.OK
    }

    /** The WAV file for [path]: a directory (existing or ending with /) gets a file with an automatic name. */
    internal fun target(path: String?, now: Long): File {
        val auto = "speech_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now)) + ".wav"
        if (path == null) return File(File(storage.root, DEFAULT_DIRECTORY), auto)
        val file = storage.resolve(path)
        return if (path.endsWith("/") || file.isDirectory) File(file, auto) else file
    }

    private companion object {
        const val DEFAULT_DIRECTORY = "Notifications"
    }
}

/** Vibrate: vibrates with a pattern. */
class VibrateBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.vibrate"
    override val displayName = "Vibrate"
    override val description = "Vibrates the device. The pattern's type decides: a number picks a predefined pattern " +
        "(0 Strong, 1 Short, 2 Double, 3 Triple, 4 Long, 5 Heartbeat, 6 Tick), a text is vibrated as Morse code, an " +
        "array is a custom pattern of millisecond durations [pause, vibrate, pause, vibrate, …]; otherwise Strong. " +
        "With Repeat the vibration loops until Vibrate stop."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("pattern", "Vibration pattern", ParamType.ANY, help = "A number, text or array, see the description."),
        ParamSpec("repeat", "Repeat", ParamType.BOOLEAN, Value.FALSE, help = "Loop the vibration pattern."),
    )
    override val notice = "Some devices only vibrate with haptic feedback enabled in the system settings."

    override suspend fun execute(ctx: BlockContext): Port {
        audio.vibrate(VibrationPatterns.of(ctx.param("pattern")), ctx.param("repeat").truthy)
        return Port.OK
    }
}

/** Vibrate stop: stops every vibration. */
class VibrateStopBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.vibrate_stop"
    override val displayName = "Vibrate stop"
    override val description = "Stops the vibration started by Vibrate, of any fiber."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        audio.stopVibration()
        return Port.OK
    }
}

/** The camera of [id], or the first back-facing camera with a flash. */
internal fun AudioHost.flashCamera(id: String?): CameraEntry {
    val cameras = cameras()
    if (id != null) return cameras.firstOrNull { it.id == id } ?: invalidArgument("Camera", "no camera '$id'")
    return cameras.firstOrNull { it.hasFlash && it.facing == "back" } ?: cameras.firstOrNull { it.hasFlash }
        ?: throw BlockFailure("No camera with a flash")
}

private fun cameraList(audio: AudioHost) = audio.cameras().joinToString { "${it.id} ${it.facing}" + if (it.hasFlash) " (flash)" else "" }

/** Flashlight enabled?: whether the torch is on. */
class FlashlightEnabledBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.flashlight_enabled"
    override val displayName = "Flashlight enabled?"
    override val description = "Checks whether the camera flash LED light is on. With When changed the fiber pauses " +
        "until it has been turned on or off."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(CAMERA.copy(help = "Camera of the flashlight, see Current values; default is the first back-facing camera."))

    override fun liveValues(block: Block) = live(audio.torchChanges()) {
        val camera = runCatching { audio.flashCamera(block.paramText("camera")) }.getOrNull()
        listOf(
            CurrentValue("Flashlight", camera?.let { audio.torchOn(it.id) }?.let { if (it) "On" else "Off" }),
            CurrentValue("Cameras", cameraList(audio).ifEmpty { "none" }),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val camera = audio.flashCamera(ctx.text("camera")?.trim()?.ifEmpty { null })
        return ctx.check(audio.torchChanges()) { audio.torchOn(camera.id) == true }
    }
}

/** Flashlight set state: turns the torch on or off. */
class FlashlightSetStateBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.flashlight_set_state"
    override val displayName = "Flashlight set state"
    override val description = "Turns the camera flash LED light on or off. The flashlight turns off automatically " +
        "when the fiber stops. Caution: the LED may get hot and damaged if left on for too long."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("state", "Flashlight", ParamType.BOOLEAN, Value.TRUE, help = "Turn the flashlight on (checked) or off."),
        CAMERA.copy(help = "Camera of the flashlight, only when turning on, see Current values; default is the first back-facing camera."),
        percentParam("strength", "Strength", "Brightness in percent, only when turning on; default is the camera's default (Android 13+).", null),
    )

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Flashlight on"
        "false" -> "Flashlight off"
        else -> displayName
    }

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        emit(listOf(CurrentValue("Cameras", cameraList(audio).ifEmpty { "none" })))
    }.catch { }

    override suspend fun execute(ctx: BlockContext): Port {
        if (!ctx.param("state").truthy) {
            for (camera in audio.cameras().filter { it.hasFlash && audio.torchOn(it.id) != false }) audio.setTorch(camera.id, false, null)
            ctx.removeOnFiberStop(STOP_KEY)
            return Port.OK
        }
        val camera = audio.flashCamera(ctx.text("camera")?.trim()?.ifEmpty { null })
        if (!camera.hasFlash) throw BlockFailure("Camera ${camera.id} has no flash")
        val strength = ctx.number("strength", "Strength")
        if (strength != null && (strength <= 0 || strength > 100)) invalidArgument("Strength", "must be greater than 0 and at most 100 %")
        audio.setTorch(camera.id, true, strength)
        ctx.onFiberStop(STOP_KEY) { runCatching { audio.setTorch(camera.id, false, null) } }
        return Port.OK
    }

    private companion object {
        const val STOP_KEY = "sound.flashlight_set_state"
    }
}

/** Camera available?: whether a camera can be opened. */
class CameraAvailableBlock(private val audio: AudioHost) : BlockDefinition {
    override val typeId = "sound.camera_available"
    override val displayName = "Camera available?"
    override val description = "Checks whether a camera is available, i.e. not used by an app. With When changed the " +
        "fiber pauses until the camera, or any camera, became available (YES) or unavailable (NO)."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(CAMERA.copy(help = "Camera id to check, see Current values; default is any camera."))
    override val outputs = listOf(OutputSpec("cameraId", "Camera id", "Id of the camera that is or became (un)available; may be null."))

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        audio.cameraAvailability().collect { map ->
            emit(
                listOf(
                    CurrentValue("Available", map.filterValues { it }.keys.joinToString().ifEmpty { "none" }),
                    CurrentValue("Cameras", cameraList(audio).ifEmpty { "none" }),
                ),
            )
        }
    }.catch { }

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("camera")?.trim()?.ifEmpty { null }
        if (id != null && audio.cameras().none { it.id == id }) invalidArgument("Camera", "no camera '$id'")
        val (available, camera) = ctx.waitFor {
            if (ctx.proceed != WHEN_CHANGED.id) {
                val map = audio.cameraAvailability().first()
                if (id != null) (map[id] == true) to id
                else map.entries.firstOrNull { it.value }?.let { true to it.key } ?: (false to null)
            } else {
                var previous: Map<String, Boolean>? = null
                var result: Pair<Boolean, String?>? = null
                audio.cameraAvailability().first { map ->
                    val before = previous
                    previous = map
                    if (before == null) return@first false
                    val changed = map.entries.firstOrNull { (key, value) -> (id == null || key == id) && before[key] != value }
                        ?: return@first false
                    result = changed.value to changed.key
                    true
                }
                result!!
            }
        }
        ctx.setOutput("cameraId", Value.of(camera))
        return if (available) Port.YES else Port.NO
    }
}

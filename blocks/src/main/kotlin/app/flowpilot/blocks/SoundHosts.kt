package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import kotlinx.coroutines.flow.Flow
import java.io.File

/** Audio streams of the Camera & sound blocks (Android's AudioManager.STREAM_*). */
enum class AudioStream(val id: String, val label: String) {
    VOICE_CALL("voice_call", "Voice call"),
    SYSTEM("system", "System"),
    RING("ring", "Ring"),
    MUSIC("music", "Media and music"),
    ALARM("alarm", "Alarm"),
    NOTIFICATION("notification", "Notification"),
    DTMF("dtmf", "DTMF"),
    ACCESSIBILITY("accessibility", "Accessibility"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?): AudioStream? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Audio focus requested while playing (Android's AUDIOFOCUS_GAIN*). */
enum class AudioFocus(val id: String, val label: String) {
    NONE("none", "None"),
    NORMAL("normal", "Normal"),
    TRANSIENT("transient", "Transient"),
    TRANSIENT_MAY_DUCK("transient_may_duck", "Transient may duck"),
    TRANSIENT_EXCLUSIVE("transient_exclusive", "Transient exclusive"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?): AudioFocus? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Audio device types of Audio device connected? (Android's AudioDeviceInfo.TYPE_*). */
enum class AudioDeviceType(val id: String, val label: String) {
    BUILTIN_EARPIECE("builtin_earpiece", "Built-in earpiece"),
    BUILTIN_SPEAKER("builtin_speaker", "Built-in speaker"),
    BUILTIN_MIC("builtin_mic", "Built-in microphone"),
    WIRED_HEADSET("wired_headset", "Wired headset"),
    WIRED_HEADPHONES("wired_headphones", "Wired headphones"),
    LINE_ANALOG("line_analog", "Line analog"),
    LINE_DIGITAL("line_digital", "Line digital"),
    BLUETOOTH_SCO("bluetooth_sco", "Bluetooth SCO"),
    BLUETOOTH_A2DP("bluetooth_a2dp", "Bluetooth A2DP"),
    BLE_HEADSET("ble_headset", "Bluetooth LE headset"),
    BLE_SPEAKER("ble_speaker", "Bluetooth LE speaker"),
    HEARING_AID("hearing_aid", "Hearing aid"),
    HDMI("hdmi", "HDMI"),
    HDMI_ARC("hdmi_arc", "HDMI ARC"),
    USB_DEVICE("usb_device", "USB device"),
    USB_ACCESSORY("usb_accessory", "USB accessory"),
    USB_HEADSET("usb_headset", "USB headset"),
    DOCK("dock", "Dock"),
    TELEPHONY("telephony", "Telephony"),
    FM_TUNER("fm_tuner", "FM tuner"),
    TV_TUNER("tv_tuner", "TV tuner"),
    UNKNOWN("unknown", "Other"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?): AudioDeviceType? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** A connected audio device; [address] is only known on Android 9+. */
data class AudioDevice(
    val id: Int,
    val type: AudioDeviceType,
    val input: Boolean,
    val output: Boolean,
    val productName: String?,
    val address: String?,
) {
    /** "input", "output" or "input_output" (Device mode). */
    val mode: String get() = when {
        input && output -> "input_output"
        input -> "input"
        else -> "output"
    }
}

/** What Media playing? reports of the active media session. */
data class MediaInfo(
    val playing: Boolean,
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val artworkUri: String? = null,
    val durationSeconds: Double? = null,
    val positionSeconds: Double? = null,
    val packageName: String? = null,
)

/** Commands of Audio player control; [keyCode] is Android's KeyEvent media key. */
enum class PlayerCommand(val id: String, val label: String, val keyCode: Int) {
    PLAY_PAUSE("play_pause", "Play/Pause", 85),
    PLAY("play", "Play", 126),
    PAUSE("pause", "Pause", 127),
    STOP("stop", "Stop", 86),
    NEXT("next", "Next", 87),
    PREVIOUS("previous", "Previous", 88),
    REWIND("rewind", "Rewind", 89),
    FAST_FORWARD("fast_forward", "Fast forward", 90),
    SEEK_TO("seek_to", "Seek to", 0),
}

/** How Audio player control reaches the player. */
enum class PlayerMethod(val id: String, val label: String) {
    BROADCAST("broadcast", "Broadcast"),
    MEDIA_KEY("media_key", "Media key event"),
    TRANSPORT_CONTROLS("transport_controls", "Transport controls"),
}

/** Arguments of Sound play. [volume], [speed] and [pitch] are fractions (1.0 = 100 %). */
data class SoundSpec(
    val uri: String,
    val stream: AudioStream,
    val volume: Double,
    val speed: Double,
    val pitch: Double,
    val startMillis: Long,
    val repeat: Boolean,
    val focus: AudioFocus,
)

/** Arguments of Speak and Speak to file. [rate] and [volume] are fractions. */
data class SpeechSpec(
    val text: String,
    val rate: Double,
    val language: String?,
    val engine: String?,
    val offline: Boolean,
    val stream: AudioStream = AudioStream.NOTIFICATION,
    val volume: Double = 1.0,
    val focus: AudioFocus = AudioFocus.TRANSIENT_MAY_DUCK,
)

/** A camera of the flashlight and camera blocks. */
data class CameraEntry(val id: String, val facing: String, val hasFlash: Boolean)

/** Voices that FlowPilot itself computes on the phone from a downloaded model (RESEARCH §64). */
interface VoiceModels {
    /** Fails with a readable message if [engine] can't speak [language]. */
    suspend fun check(engine: String, language: String?)

    /** Computes the speech and hands it over piece by piece: samples from -1 to 1, and their rate in Hz. */
    suspend fun speak(engine: String, text: String, language: String?, rate: Double, output: suspend (FloatArray, Int) -> Unit)

    companion object {
        /** Start of engine names: voice: alone is the chosen voice, voice:file or voice:file#name a certain one. */
        const val PREFIX = "voice:"
    }
}

/** Text-to-speech engine: package and display name. */
data class TtsEngine(val packageName: String, val label: String)

/**
 * Audio, speech, vibration, flashlight and camera state for the Camera & sound blocks. Playbacks
 * are keyed by the fiber that started them ([key] = fiber URI), so a stop block stops only its own.
 */
interface AudioHost {
    /** Volume of [stream] in percent of its range. */
    fun volume(stream: AudioStream): Int

    fun setVolume(stream: AudioStream, percent: Double, popup: Boolean, testSound: Boolean)

    /** Emits when a volume or mute state changed. */
    fun volumeChanges(): Flow<Unit>

    fun isMuted(stream: AudioStream): Boolean

    fun setMuted(stream: AudioStream, muted: Boolean, popup: Boolean, testSound: Boolean)

    fun microphoneMuted(): Boolean

    fun setMicrophoneMuted(muted: Boolean)

    fun microphoneChanges(): Flow<Unit>

    fun speakerphoneOn(): Boolean

    fun setSpeakerphone(on: Boolean)

    fun speakerphoneChanges(): Flow<Unit>

    fun devices(): List<AudioDevice>

    fun deviceChanges(): Flow<Unit>

    /** True if FlowPilot may read media sessions (notification access). */
    fun mediaAccess(): Boolean

    /** The active media session, of [packageName] if given; null if none. */
    fun media(packageName: String?): MediaInfo?

    /** Emits when a session started, stopped, changed state or track. */
    fun mediaChanges(): Flow<Unit>

    fun control(command: PlayerCommand, method: PlayerMethod, packageName: String?, receiverClass: String?, seekMillis: Long?)

    /** Starts [spec] for [key]; with [wait] suspends until it completed (cancelling stops it). */
    suspend fun playSound(key: String, spec: SoundSpec, wait: Boolean)

    /** Stops the sound of [key]; returns the position in seconds, null if none played. */
    fun stopSound(key: String): Double?

    /**
     * Plays the tone [toneId] (see [Tones]); [durationMillis] null = the tone's own length. With
     * [wait] suspends for [durationMillis], or until cancelled when it is null.
     */
    suspend fun playTone(key: String, toneId: String, stream: AudioStream, volume: Double, durationMillis: Int?, wait: Boolean)

    fun stopTone(key: String)

    /** [SpeechSpec.engine] may also name a voice model of FlowPilot, see [VoiceModels]. */
    suspend fun speak(key: String, spec: SpeechSpec, wait: Boolean)

    fun stopSpeech(key: String)

    /** Writes [spec] as WAV to [file] and returns it. */
    suspend fun speakToFile(spec: SpeechSpec, file: File): File

    fun ttsEngines(): List<TtsEngine>

    fun vibrate(timings: LongArray, repeat: Boolean)

    fun stopVibration()

    fun cameras(): List<CameraEntry>

    /** Torch state of [cameraId]; null if unknown (no callback yet). */
    fun torchOn(cameraId: String): Boolean?

    fun torchChanges(): Flow<Unit>

    /** [strength] in percent of the camera's maximum (Android 13+), null = default. */
    fun setTorch(cameraId: String, on: Boolean, strength: Double?)

    /** Availability of each camera id; the first map arrives at once, then one per change. */
    fun cameraAvailability(): Flow<Map<String, Boolean>>
}

/** Permissions of the Camera & sound blocks; the app maps them to privileges. */
object SoundPermissions {
    /** Notification access: media sessions of other apps (Media playing?, Transport controls). */
    const val NOTIFICATION_LISTENER = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
    const val CAMERA = "android.permission.CAMERA"

    internal val notificationAccess = PermissionSpec(NOTIFICATION_LISTENER, "notification access (media sessions)")
}

/** Tones of Tone play: id and label; the Android host maps the ids to ToneGenerator constants. */
object Tones {
    data class Tone(val id: String, val label: String)

    val ALL: List<Tone> = buildList {
        for (d in "0123456789") add(Tone("dtmf_$d", "DTMF $d"))
        add(Tone("dtmf_star", "DTMF *"))
        add(Tone("dtmf_pound", "DTMF #"))
        for (d in "ABCD") add(Tone("dtmf_${d.lowercase()}", "DTMF $d"))
        add(Tone("sup_dial", "Dial tone"))
        add(Tone("sup_busy", "Busy"))
        add(Tone("sup_congestion", "Congestion"))
        add(Tone("sup_radio_ack", "Radio acknowledge"))
        add(Tone("sup_radio_notavail", "Radio not available"))
        add(Tone("sup_error", "Error"))
        add(Tone("sup_call_waiting", "Call waiting"))
        add(Tone("sup_ringtone", "Ringing"))
        add(Tone("sup_intercept", "Intercept"))
        add(Tone("sup_pip", "Pip"))
        add(Tone("prop_beep", "Proprietary beep"))
        add(Tone("prop_beep2", "Proprietary double beep"))
        add(Tone("prop_ack", "Proprietary acknowledge"))
        add(Tone("prop_nack", "Proprietary negative acknowledge"))
        add(Tone("prop_prompt", "Proprietary prompt"))
        add(Tone("cdma_alert_call_guard", "CDMA call guard"))
        add(Tone("cdma_emergency_ringback", "CDMA emergency ringback"))
        add(Tone("cdma_confirm", "CDMA confirm"))
        add(Tone("cdma_pip", "CDMA pip"))
        add(Tone("cdma_one_min_beep", "CDMA one minute beep"))
    }

    val CHOICES = ALL.map { Choice(it.id, it.label) }

    const val DEFAULT = "prop_beep"
}

/**
 * Vibration patterns of Vibrate (RESEARCH §26.3): a number picks a predefined pattern, a text
 * is sent as Morse code, an array is [pause, vibrate, pause, …] in milliseconds.
 */
object VibrationPatterns {
    /** Predefined patterns by number; Automate's own list is not documented (⚠ FlowPilot's choice). */
    val PREDEFINED: List<Pair<String, LongArray>> = listOf(
        "Strong" to longArrayOf(0, 500),
        "Short" to longArrayOf(0, 100),
        "Double" to longArrayOf(0, 200, 150, 200),
        "Triple" to longArrayOf(0, 150, 100, 150, 100, 150),
        "Long" to longArrayOf(0, 1500),
        "Heartbeat" to longArrayOf(0, 120, 100, 250, 600),
        "Tick" to longArrayOf(0, 30),
    )

    private const val DOT = 100L
    private const val DASH = 3 * DOT
    private const val SYMBOL_GAP = DOT
    private const val LETTER_GAP = 3 * DOT
    private const val WORD_GAP = 7 * DOT

    private val MORSE = mapOf(
        'a' to ".-", 'b' to "-...", 'c' to "-.-.", 'd' to "-..", 'e' to ".", 'f' to "..-.", 'g' to "--.", 'h' to "....",
        'i' to "..", 'j' to ".---", 'k' to "-.-", 'l' to ".-..", 'm' to "--", 'n' to "-.", 'o' to "---", 'p' to ".--.",
        'q' to "--.-", 'r' to ".-.", 's' to "...", 't' to "-", 'u' to "..-", 'v' to "...-", 'w' to ".--", 'x' to "-..-",
        'y' to "-.--", 'z' to "--..", '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
        '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----.", '.' to ".-.-.-", ',' to "--..--",
        '?' to "..--..", '!' to "-.-.--", '/' to "-..-.", '-' to "-....-", '@' to ".--.-.", '=' to "-...-",
    )

    /** Timings [pause, vibrate, pause, vibrate, …] of [text] in Morse code; unknown characters are skipped. */
    fun morse(text: String): LongArray {
        val timings = mutableListOf<Long>()
        var pause = 0L
        for (word in text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            var letterStarted = false
            for (c in word) {
                val code = MORSE[c] ?: continue
                if (letterStarted) pause = maxOf(pause, LETTER_GAP)
                for ((i, symbol) in code.withIndex()) {
                    timings += pause
                    timings += if (symbol == '.') DOT else DASH
                    pause = if (i < code.length - 1) SYMBOL_GAP else 0L
                }
                letterStarted = true
            }
            pause = WORD_GAP
        }
        return timings.toLongArray()
    }

    /** The timings for a Vibration pattern value (see the object docs); null/other = Strong. */
    fun of(value: Value): LongArray = when (value) {
        is Value.Num -> {
            val i = value.value.toInt()
            PREDEFINED.getOrNull(i)?.second ?: throw BlockFailure("Invalid argument Vibration pattern: no pattern $i")
        }
        is Value.Text -> morse(value.value).also {
            if (it.isEmpty()) throw BlockFailure("Invalid argument Vibration pattern: no Morse characters in '${value.value}'")
        }
        is Value.Arr -> {
            val timings = value.items.map { item ->
                val n = (item as? Value.Num)?.value ?: throw BlockFailure("Invalid argument Vibration pattern: array of numbers expected")
                if (n < 0) throw BlockFailure("Invalid argument Vibration pattern: durations must not be negative")
                n.toLong()
            }
            if (timings.size < 2 || timings.drop(1).all { it == 0L }) {
                throw BlockFailure("Invalid argument Vibration pattern: needs a pause and a vibration duration")
            }
            timings.toLongArray()
        }
        else -> PREDEFINED.first().second
    }
}

/** Volume check of Audio volume?: as Battery level?, with percents. */
object VolumeRange {
    fun matches(volume: Int, min: Double?, max: Double?) = BatteryRange.matches(volume, min, max)
}

/** Glob match (`*`, `?`) of Device brand, case-insensitive. */
internal fun globMatches(pattern: String, text: String?): Boolean {
    if (text == null) return false
    val regex = buildString {
        for (c in pattern) when (c) {
            '*' -> append(".*")
            '?' -> append('.')
            else -> append(Regex.escape(c.toString()))
        }
    }
    return Regex(regex, RegexOption.IGNORE_CASE).matches(text)
}

package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

/** Camera & sound category (RESEARCH §26). */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundBlocksTest {
    private val fakes = Fakes()
    private val audio get() = fakes.audio

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs, proceed = proceed), log(3, message))

    private fun decision(
        type: String,
        params: Map<String, ParamValue> = emptyMap(),
        outputs: Map<String, String> = emptyMap(),
        proceed: String? = null,
        message: String = "{v}",
    ) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes $message"),
        log(4, "no $message"),
    )

    @Test
    fun `registry has the Camera and sound blocks with Automate names`() {
        val blocks = AndroidBlocks.sound(fakes.hosts, audio, fakes.contentHosts)
        assertEquals(24, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.CAMERA_SOUND })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        assertTrue(
            blocks.map { it.displayName }.containsAll(
                listOf(
                    "Audio volume?", "Audio volume set", "Audio stream muted?", "Audio stream set mute", "Microphone muted?",
                    "Microphone set mute", "Speakerphone on?", "Speakerphone set state", "Audio device connected?",
                    "Audio player control", "Media playing?", "Sound play", "Sound stop", "Tone play", "Tone stop",
                    "Ringtone pick?", "Speak", "Speak stop", "Speak to file", "Vibrate", "Vibrate stop",
                    "Flashlight enabled?", "Flashlight set state", "Camera available?",
                ),
            ),
        )
    }

    @Test
    fun `audio volume checks the range and assigns the volume`() = runTest {
        audio.volumes[AudioStream.RING] = 40
        val inRange = run(
            decision("sound.audio_volume", mapOf("minimum" to fixed(30), "maximum" to fixed(60), "stream" to fixed("ring")),
                outputs = mapOf("volume" to "v")),
        )
        assertEquals(listOf("yes 40"), inRange.appended())
        val below = run(decision("sound.audio_volume", mapOf("minimum" to fixed(50), "stream" to fixed("ring")), mapOf("volume" to "v")))
        assertEquals(listOf("no 40"), below.appended())
        // no range: only assigned, default stream is Voice call
        audio.volumes[AudioStream.VOICE_CALL] = 70
        val plain = run(decision("sound.audio_volume", outputs = mapOf("volume" to "v")))
        assertEquals(listOf("yes 70"), plain.appended())
    }

    @Test
    fun `audio volume when changed waits for the range`() = runTest {
        audio.volumes[AudioStream.MUSIC] = 20
        val engine = engineWith(fakes)
        engine.start(
            decision("sound.audio_volume", mapOf("minimum" to fixed(50), "stream" to fixed("music")), mapOf("volume" to "v"),
                proceed = "when_changed"),
        )
        runCurrent()
        audio.setVolume(AudioStream.MUSIC, 30.0, false, false)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        audio.setVolume(AudioStream.MUSIC, 80.0, false, false)
        advanceUntilIdle()
        assertEquals(listOf("yes 80"), engine.appended())
    }

    @Test
    fun `audio volume set validates and changes the stream`() = runTest {
        run(action("sound.audio_volume_set", mapOf("volume" to fixed(25), "stream" to fixed("alarm"), "popup" to fixed(true))))
        assertEquals("volume alarm 25.0 popup=true sound=false", audio.calls.single())
        val bad = run(action("sound.audio_volume_set", mapOf("volume" to fixed(150))))
        assertTrue(failures(bad).single().contains("Volume"), failures(bad).toString())
    }

    @Test
    fun `stream mute is set and checked`() = runTest {
        run(action("sound.audio_stream_set_mute", mapOf("state" to fixed(true))))
        assertEquals("mute ring true", audio.calls.single())
        assertEquals(listOf("yes x"), run(decision("sound.audio_stream_muted", message = "x")).appended())
        assertEquals(listOf("no x"), run(decision("sound.audio_stream_muted", mapOf("stream" to fixed("music")), message = "x")).appended())
    }

    @Test
    fun `microphone and speakerphone wait for changes`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("sound.microphone_muted", proceed = "when_changed", message = "mic"))
        runCurrent()
        audio.setMicrophoneMuted(true)
        advanceUntilIdle()
        assertEquals(listOf("yes mic"), engine.appended())

        run(action("sound.speakerphone_set_state", mapOf("state" to fixed(true))))
        assertTrue(audio.speaker)
        assertEquals(listOf("yes s"), run(decision("sound.speakerphone_on", message = "s")).appended())
        run(action("sound.microphone_set_mute", mapOf("state" to fixed(false))))
        assertEquals(false, audio.microphone)
    }

    @Test
    fun `audio device connected filters and reports the device`() = runTest {
        val headset = AudioDevice(7, AudioDeviceType.BLUETOOTH_A2DP, input = false, output = true, productName = "Pixel Buds", address = "AA:BB")
        audio.devices = listOf(AudioDevice(1, AudioDeviceType.BUILTIN_SPEAKER, false, true, "Phone", null), headset)
        val found = run(
            decision("sound.audio_device_connected", mapOf("deviceType" to fixed("bluetooth_a2dp"), "brand" to fixed("pixel*")),
                outputs = mapOf("id" to "i", "mode" to "m", "brand" to "b"), message = "{i} {m} {b}"),
        )
        assertEquals(listOf("yes 7 output Pixel Buds"), found.appended())
        val none = run(decision("sound.audio_device_connected", mapOf("deviceType" to fixed("wired_headset")), message = "x"))
        assertEquals(listOf("no x"), none.appended())
        val inputs = run(decision("sound.audio_device_connected", mapOf("deviceMode" to fixed("input")), message = "x"))
        assertEquals(listOf("no x"), inputs.appended())
    }

    @Test
    fun `audio device connected when changed reports connect and disconnect`() = runTest {
        val wired = AudioDevice(3, AudioDeviceType.WIRED_HEADSET, true, true, "Headset", null)
        val engine = engineWith(fakes)
        val flow = decision("sound.audio_device_connected", mapOf("deviceType" to fixed("wired_headset")),
            outputs = mapOf("id" to "i"), proceed = "when_changed", message = "{i}")
        engine.start(flow)
        runCurrent()
        audio.devices = listOf(wired)
        audio.changes.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("yes 3"), engine.appended())

        val second = engineWith(fakes)
        second.start(flow)
        runCurrent()
        audio.devices = emptyList()
        audio.changes.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("no 3"), second.appended())
    }

    @Test
    fun `audio player control checks command and method`() = runTest {
        run(action("sound.audio_player_control", mapOf("command" to fixed("next"), "package" to fixed("org.example.player"))))
        assertEquals("control next broadcast org.example.player null null", audio.calls.single())
        val bad = run(action("sound.audio_player_control", mapOf("command" to fixed("fast_forward"))))
        assertTrue(failures(bad).single().contains("Broadcast"), failures(bad).toString())
        val seekKey = run(action("sound.audio_player_control", mapOf("command" to fixed("seek_to"), "method" to fixed("media_key"))))
        assertTrue(failures(seekKey).single().contains("Transport controls"), failures(seekKey).toString())
        run(action("sound.audio_player_control",
            mapOf("command" to fixed("seek_to"), "method" to fixed("transport_controls"), "seekPosition" to fixed(90))))
        assertEquals("control seek_to transport_controls null null 90000", audio.calls.last())
    }

    @Test
    fun `media playing reports the session and needs notification access`() = runTest {
        audio.sessions = listOf(
            MediaInfo(false, title = "Paused", packageName = "org.example.radio"),
            MediaInfo(true, title = "Song", artist = "Band", durationSeconds = 200.0, positionSeconds = 12.5, packageName = "org.example.player"),
        )
        val engine = run(
            decision("sound.media_playing", outputs = mapOf("title" to "t", "artist" to "a", "package" to "p", "duration" to "d"),
                message = "{t} {a} {p} {d}"),
        )
        assertEquals(listOf("yes Song Band org.example.player 200"), engine.appended())
        val radio = run(decision("sound.media_playing", mapOf("package" to fixed("org.example.radio")), mapOf("title" to "t"), message = "{t}"))
        assertEquals(listOf("no Paused"), radio.appended())
        audio.mediaAllowed = false
        val denied = run(decision("sound.media_playing", message = "x"))
        assertTrue(failures(denied).single().contains("Notification access"), failures(denied).toString())
    }

    @Test
    fun `media playing when changed follows a skipped track`() = runTest {
        audio.sessions = listOf(MediaInfo(true, title = "One", packageName = "p"))
        val engine = engineWith(fakes)
        engine.start(decision("sound.media_playing", outputs = mapOf("title" to "t"), proceed = "when_changed", message = "{t}"))
        runCurrent()
        audio.changes.tryEmit(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        audio.sessions = listOf(MediaInfo(true, title = "Two", packageName = "p"))
        audio.changes.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("yes Two"), engine.appended())
    }

    @Test
    fun `sound play passes the arguments and stop reports the position`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            block(2, "sound.sound_play", Port.OK to 3, params = mapOf(
                "uri" to fixed("content://media/1"), "stream" to fixed("music"), "volume" to fixed(50),
                "speed" to fixed(150), "start" to fixed(2.5),
            )),
            block(3, "sound.sound_stop", Port.OK to 4, outputs = mapOf("position" to "p")),
            log(4, "{p}"),
        )
        val engine = run(flow)
        assertEquals(
            "play content://media/1 music vol=0.5 speed=1.5 pitch=1.0 start=2500 repeat=false focus=normal wait=false",
            audio.calls.first(),
        )
        assertEquals(listOf("1.5"), engine.appended())
        val bad = run(action("sound.sound_play", mapOf("uri" to fixed("x"), "pitch" to fixed(0))))
        assertTrue(failures(bad).single().contains("Pitch"), failures(bad).toString())
        val missing = run(action("sound.sound_play"))
        assertTrue(failures(missing).single().contains("Sound URI"), failures(missing).toString())
    }

    @Test
    fun `repeating sound stops with its fiber`() = runTest {
        run(action("sound.sound_play", mapOf("uri" to fixed("/sdcard/a.ogg"), "repeat" to fixed(true))))
        assertTrue(audio.calls.first().contains("repeat=true focus=transient_may_duck"), audio.calls.first())
        assertEquals("stop sound", audio.calls.last())
    }

    @Test
    fun `sound play when complete waits for the playback`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("sound.sound_play", mapOf("uri" to fixed("content://s")), proceed = "when_complete"))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), engine.appended())
        assertTrue(audio.calls.single().endsWith("wait=true"))
        engine.stop("flow-1")
        advanceUntilIdle()
        assertTrue(audio.playing.isEmpty())
    }

    @Test
    fun `tone play waits for an explicit duration`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("sound.tone_play", mapOf("tone" to fixed("dtmf_5"), "duration" to fixed(2)), proceed = "when_complete"))
        runCurrent()
        advanceTimeBy(1_500)
        assertEquals(emptyList<String>(), engine.appended())
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
        assertEquals("tone dtmf_5 dtmf 1.0 2000 wait=true", audio.calls.first())
        val unknown = run(action("sound.tone_play", mapOf("tone" to fixed("siren"))))
        assertTrue(failures(unknown).single().contains("Tone"), failures(unknown).toString())
    }

    @Test
    fun `ringtone pick starts the system picker`() = runTest {
        fakes.dialogs.answers += DialogResult.ActivityResult(
            -1, null, Value.dictOf("android.intent.extra.ringtone.PICKED_URI" to Value.Text("content://media/internal/audio/media/9")),
        )
        val engine = run(
            decision("sound.ringtone_pick", mapOf("types" to expr("[\"notification\", \"alarm\"]"), "silence" to fixed(true)),
                mapOf("uri" to "u"), message = "{u}"),
        )
        assertEquals(listOf("yes content://media/internal/audio/media/9"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.ActivityStart
        assertEquals("android.intent.action.RINGTONE_PICKER", request.intent.action)
        assertEquals(Value.of(6), request.intent.extras!!.entries["android.intent.extra.ringtone.TYPE"])
        assertEquals("Int", request.intent.extras!!.convTypes["android.intent.extra.ringtone.TYPE"])
        assertEquals(Value.TRUE, request.intent.extras!!.entries["android.intent.extra.ringtone.SHOW_SILENT"])
        fakes.dialogs.answers += DialogResult.ActivityResult(0, null, null)
        assertEquals(listOf("no x"), run(decision("sound.ringtone_pick", message = "x")).appended())
    }

    @Test
    fun `speak and speak to file build the speech`() = runTest {
        run(action("sound.speak", mapOf("message" to fixed("Hello"), "rate" to fixed(80), "language" to fixed("en-GB"))))
        val spec = audio.spoken.single()
        assertEquals(0.8, spec.rate)
        assertEquals("en-GB", spec.language)
        assertEquals(AudioStream.NOTIFICATION, spec.stream)
        assertEquals(AudioFocus.TRANSIENT_MAY_DUCK, spec.focus)

        File(fakes.root, "Speech").mkdirs()
        val engine = run(action("sound.speak_to_file", mapOf("message" to fixed("Hi"), "path" to fixed("Speech")),
            mapOf("file" to "f"), message = "{f}"))
        val file = File(engine.appended().single())
        assertEquals(File(fakes.root, "Speech"), file.parentFile)
        assertTrue(file.name.startsWith("speech_") && file.name.endsWith(".wav"), file.name)
        val default = run(action("sound.speak_to_file", mapOf("message" to fixed("Hi")), mapOf("file" to "f"), message = "{f}"))
        assertEquals("Notifications", File(default.appended().single()).parentFile.name)
        val named = run(action("sound.speak_to_file", mapOf("message" to fixed("Hi"), "path" to fixed("a/b.wav")), mapOf("file" to "f"), message = "{f}"))
        assertEquals(File(fakes.root, "a/b.wav").path, named.appended().single())
        fakes.storage.access = false
        val denied = run(action("sound.speak_to_file", mapOf("message" to fixed("Hi"))))
        assertTrue(failures(denied).single().contains("access all files"), failures(denied).toString())
    }

    @Test
    fun `vibration patterns follow the value type`() {
        assertArrayEquals(longArrayOf(0, 100), VibrationPatterns.of(Value.of(1)))
        assertArrayEquals(longArrayOf(0, 500), VibrationPatterns.of(Value.Null))
        // "et": dot, letter gap, dash
        assertArrayEquals(longArrayOf(0, 100, 300, 300), VibrationPatterns.of(Value.Text("et")))
        // "e e": word gap of 7 dots
        assertArrayEquals(longArrayOf(0, 100, 700, 100), VibrationPatterns.morse("e e"))
        assertArrayEquals(longArrayOf(10, 200, 50, 300), VibrationPatterns.of(Value.arrayOf(Value.of(10), Value.of(200), Value.of(50), Value.of(300))))
        assertThrows<BlockFailure> { VibrationPatterns.of(Value.of(99)) }
        assertThrows<BlockFailure> { VibrationPatterns.of(Value.Text("###")) }
        assertThrows<BlockFailure> { VibrationPatterns.of(Value.arrayOf(Value.of(100))) }
    }

    @Test
    fun `vibrate and stop`() = runTest {
        run(action("sound.vibrate", mapOf("pattern" to expr("\"s\""), "repeat" to fixed(true))))
        run(action("sound.vibrate_stop"))
        assertEquals(listOf("vibrate 0,100,100,100,100,100 repeat=true", "stop vibration"), audio.calls)
    }

    @Test
    fun `flashlight turns off when the fiber stops`() = runTest {
        run(action("sound.flashlight_set_state", mapOf("state" to fixed(true), "strength" to fixed(40))))
        assertEquals(listOf("torch 0 true 40.0", "torch 0 false null"), audio.calls)
        val front = run(action("sound.flashlight_set_state", mapOf("state" to fixed(true), "camera" to fixed("1"))))
        assertTrue(failures(front).single().contains("no flash"), failures(front).toString())
        val strength = run(action("sound.flashlight_set_state", mapOf("state" to fixed(true), "strength" to fixed(0))))
        assertTrue(failures(strength).single().contains("Strength"), failures(strength).toString())
    }

    @Test
    fun `flashlight enabled waits for the torch`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("sound.flashlight_enabled", proceed = "when_changed", message = "t"))
        runCurrent()
        audio.setTorch("0", true, null)
        advanceUntilIdle()
        assertEquals(listOf("yes t"), engine.appended())
    }

    @Test
    fun `camera available checks one or any camera`() = runTest {
        audio.availability.tryEmit(mapOf("0" to false, "1" to true))
        assertEquals(listOf("yes 1"), run(decision("sound.camera_available", outputs = mapOf("cameraId" to "c"), message = "{c}")).appended())
        assertEquals(
            listOf("no 0"),
            run(decision("sound.camera_available", mapOf("camera" to fixed("0")), mapOf("cameraId" to "c"), message = "{c}")).appended(),
        )
        val engine = engineWith(fakes)
        engine.start(decision("sound.camera_available", outputs = mapOf("cameraId" to "c"), proceed = "when_changed", message = "{c}"))
        runCurrent()
        audio.availability.tryEmit(mapOf("0" to false, "1" to false))
        advanceUntilIdle()
        assertEquals(listOf("no 1"), engine.appended())
        val unknown = run(decision("sound.camera_available", mapOf("camera" to fixed("9")), message = "x"))
        assertTrue(failures(unknown).single().contains("Camera"), failures(unknown).toString())
    }
}

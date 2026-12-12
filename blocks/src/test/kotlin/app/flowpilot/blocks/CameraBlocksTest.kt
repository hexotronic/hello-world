package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

/** Take picture, Video record, Video record stop and Screenshot (RESEARCH §29). */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraBlocksTest {
    private val fakes = Fakes()
    private val camera get() = fakes.camera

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

    @Test
    fun `registry has the camera blocks with Automate names`() {
        val blocks = AndroidBlocks.camera(camera, fakes.contentHosts, fakes.shells)
        assertEquals(listOf("Take picture", "Video record", "Video record stop", "Screenshot"), blocks.map { it.displayName })
        assertTrue(blocks.all { it.category == BlockCategory.CAMERA_SOUND })
    }

    @Test
    fun `picture size parsing and choice`() {
        assertEquals(PictureSize(1920, 1080), PictureSize.parse(Value.Text("1920x1080")))
        assertEquals(PictureSize(640, 480), PictureSize.parse(Value.Text(" 640 × 480 ")))
        assertEquals(PictureSize(800, 600), PictureSize.parse(Value.Arr(mutableListOf(Value.of(800), Value.of(600)))))
        assertNull(PictureSize.parse(Value.Null))
        assertNull(PictureSize.parse(Value.Text("")))
        assertThrows<IllegalArgumentException> { PictureSize.parse(Value.Text("big")) }
        assertThrows<IllegalArgumentException> { PictureSize.parse(Value.Arr(mutableListOf(Value.of(0), Value.of(5)))) }
        val sizes = listOf(PictureSize(4000, 3000), PictureSize(4000, 2250), PictureSize(1920, 1080), PictureSize(640, 480))
        assertEquals(PictureSize(1920, 1080), PictureSize.closest(PictureSize(1280, 720), sizes)) // same aspect first
        assertEquals(PictureSize(640, 480), PictureSize.closest(PictureSize(1024, 768), sizes))
        assertEquals(PictureSize(4000, 2250), PictureSize.closest(PictureSize(3840, 2160), sizes))
    }

    @Test
    fun `rotation math`() {
        assertEquals(90, CameraRotation.nearest90(80.0))
        assertEquals(0, CameraRotation.nearest90(44.0))
        assertEquals(270, CameraRotation.nearest90(-90.0))
        assertEquals(180, CameraRotation.nearest90(540.0))
        // a back camera mounted at 90° gives an upright portrait at 90° and a landscape (turned left) at 0°
        assertEquals(90, CameraRotation.imageRotation(90, 0, frontFacing = false))
        assertEquals(0, CameraRotation.imageRotation(90, 90, frontFacing = false))
        assertEquals(180, CameraRotation.imageRotation(90, 270, frontFacing = false))
        assertEquals(270, CameraRotation.imageRotation(270, 0, frontFacing = true))
        assertEquals(0, CameraRotation.imageRotation(270, 90, frontFacing = true))
    }

    @Test
    fun `take picture passes the options and writes into DCIM`() = runTest {
        val engine = run(
            action(
                "media.take_picture",
                mapOf(
                    "camera" to fixed("1"), "size" to fixed("1920x1080"), "quality" to fixed(85), "rotation" to fixed(100),
                    "zoom" to fixed(50), "flash" to fixed("auto"), "focus" to fixed("macro"), "scene" to fixed("night"),
                    "whiteBalance" to fixed("daylight"), "effect" to fixed("sepia"), "delay" to fixed(1.5),
                    "latitude" to fixed(52.5), "longitude" to fixed(13.4), "quiet" to fixed(true),
                ),
                mapOf("file" to "f"), message = "{f}",
            ),
        )
        val spec = camera.pictures.single()
        assertEquals(listOf(spec.file.path), engine.appended())
        assertEquals(File(fakes.root, "DCIM"), spec.file.parentFile)
        assertTrue(spec.file.name.matches(Regex("IMG_\\d{8}_\\d{6}\\.jpg")), spec.file.name)
        assertEquals(
            PictureSpec("1", PictureSize(1920, 1080), 85, 90, 0.5, FlashMode.AUTO, FocusMode.MACRO, SceneMode.NIGHT, WhiteBalance.DAYLIGHT,
                ColorEffect.SEPIA, 1_500, 52.5, 13.4, spec.file, quiet = true),
            spec,
        )
    }

    @Test
    fun `take picture defaults and argument checks`() = runTest {
        val engine = run(action("media.take_picture", mapOf("path" to fixed("pics/a.jpg"))))
        assertEquals(listOf("done"), engine.appended())
        val spec = camera.pictures.single()
        assertEquals(File(fakes.root, "pics/a.jpg"), spec.file)
        assertNull(spec.cameraId)
        assertNull(spec.size)
        assertNull(spec.rotation)
        assertNull(spec.flash)
        assertEquals(0.0, spec.zoom)
        assertEquals(false, spec.quiet)
        val checks = mapOf(
            "size" to fixed("huge") to "Picture size",
            "quality" to fixed(120) to "JPEG quality",
            "zoom" to fixed(-1) to "Zoom",
            "flash" to fixed("strobe") to "Flash mode",
            "latitude" to fixed(52) to "Exif latitude",
            "delay" to fixed(-1) to "Shutter delay",
        )
        for ((param, label) in checks) {
            val failed = run(action("media.take_picture", mapOf(param)))
            assertTrue(failures(failed).single().contains(label), "$label: ${failures(failed)}")
        }
        camera.failure = BlockFailure("The camera is used by another app", "CameraAccessException")
        val busy = run(action("media.take_picture"))
        assertTrue(failures(busy).single().contains("used by another app"), failures(busy).toString())
    }

    @Test
    fun `take picture shows the picture sizes`() = runTest {
        val registry = AndroidBlocks.camera(camera, fakes.contentHosts, fakes.shells).first { it.typeId == "media.take_picture" }
        val values = registry.liveValues(block(2, "media.take_picture"))!!.first()
        assertEquals("4000x3000, 1920x1080", values.single().value)
    }

    @Test
    fun `video record stops with the stop block`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "media.video_record", Port.OK to 3, params = mapOf("profile" to fixed("720p"), "stabilization" to fixed(true)),
                    outputs = mapOf("file" to "f")),
                log(3, "{f}", next = 4),
                block(4, "date_time.delay", Port.OK to 5, params = mapOf("duration" to fixed(5))),
                block(5, "media.video_record_stop", Port.OK to 6),
                log(6, "stopped"),
            ),
        )
        runCurrent()
        assertEquals(1, camera.recording.size)
        val spec = camera.videos.single()
        assertEquals(CamcorderQuality.P720, spec.quality)
        assertEquals(AudioSource.CAMCORDER, spec.audioSource)
        assertEquals(AudioFocus.TRANSIENT_EXCLUSIVE, spec.audioFocus)
        assertTrue(spec.stabilization)
        assertTrue(spec.file.name.matches(Regex("VID_\\d{8}_\\d{6}\\.mp4")), spec.file.name)
        advanceUntilIdle()
        assertEquals(listOf(spec.file.path, "stopped"), engine.appended())
        assertTrue(camera.recording.isEmpty())
    }

    @Test
    fun `video record when complete waits for the maximum duration`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            action("media.video_record", mapOf("duration" to fixed(10), "size" to fixed(5_000_000), "source" to fixed("none")),
                proceed = "when_complete"),
        )
        runCurrent()
        advanceTimeBy(9_000)
        assertEquals(emptyList<String>(), engine.appended())
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
        val spec = camera.videos.single()
        assertNull(spec.audioSource)
        assertEquals(10_000L, spec.maxMillis)
        assertEquals(5_000_000L, spec.maxBytes)
        val bad = run(action("media.video_record", mapOf("profile" to fixed("8k"))))
        assertTrue(failures(bad).single().contains("Camcorder profile"), failures(bad).toString())
        val mix = run(action("media.video_record", mapOf("source" to fixed("output_mix"))))
        assertTrue(failures(mix).single().contains("Audio source"), failures(mix).toString())
    }

    @Test
    fun `a running video stops with its fiber`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "media.video_record", Port.OK to 3),
            block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(60))), log(4, "x")))
        runCurrent()
        assertEquals(1, camera.recording.size)
        engine.stopAll()
        advanceUntilIdle()
        assertTrue(camera.recording.isEmpty())
    }

    @Test
    fun `screenshot uses screencap with the privileged service`() = runTest {
        fakes.privileged.onExec = { command -> File(command.last()).writeBytes(byteArrayOf(1)) }
        val engine = run(action("media.screenshot", mapOf("path" to fixed("shots/")), mapOf("file" to "f"), message = "{f}"))
        val (command, _) = fakes.privileged.commands.single()
        assertEquals(listOf("screencap", "-p"), command.take(2))
        assertEquals(listOf(command.last()), engine.appended())
        assertTrue(File(command.last()).name.matches(Regex("Screenshot_\\d{8}_\\d{6}\\.png")), command.last())
        assertTrue(camera.screens.isEmpty())
        run(action("media.screenshot", mapOf("display" to fixed(2), "path" to fixed("b.png"))))
        assertEquals(listOf("screencap", "-p", "-d", "4619827551948147201", File(fakes.root, "b.png").path), fakes.privileged.commands.last().first)
        val unknown = run(action("media.screenshot", mapOf("display" to fixed(7))))
        assertTrue(failures(unknown).single().contains("No display"), failures(unknown).toString())
        fakes.privileged.onExec = {}
        fakes.privileged.result = ShellResult(1, "", "Error: permission denied\n")
        val failed = run(action("media.screenshot", mapOf("path" to fixed("c.png"))))
        assertTrue(failures(failed).single().contains("permission denied"), failures(failed).toString())
    }

    @Test
    fun `screenshot without the privileged service asks for a media projection`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_INSTALLED
        val engine = run(action("media.screenshot", mapOf("path" to fixed("a.png"))))
        assertEquals(listOf("done"), engine.appended())
        assertEquals(listOf(File(fakes.root, "a.png")), camera.screens)
        val other = run(action("media.screenshot", mapOf("display" to fixed(2))))
        assertTrue(failures(other).single().contains("privileged service"), failures(other).toString())
        camera.failure = BlockFailure("Screen capture was denied", "SecurityException")
        val denied = run(action("media.screenshot"))
        assertTrue(failures(denied).single().contains("denied"), failures(denied).toString())
        val bad = run(action("media.screenshot", mapOf("display" to fixed(1.5))))
        assertTrue(failures(bad).single().contains("Display id"), failures(bad).toString())
    }
}

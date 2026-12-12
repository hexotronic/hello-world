package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import java.util.TimeZone

/** Second Camera & sound package (RESEARCH §28). */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaBlocksTest {
    private val fakes = Fakes()
    private val media get() = fakes.media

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
        message: String = "",
    ) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes$message"),
        log(4, "no$message"),
    )

    /** Image load → [steps] → log, each step an action block. */
    private fun imageChain(uri: String, vararg steps: Triple<String, Map<String, ParamValue>, Map<String, String>>, message: String) =
        testFlow(
            begin(1, 2),
            block(2, "media.image_load", Port.OK to 3, params = mapOf("uri" to fixed(uri)), outputs = mapOf("width" to "w0", "height" to "h0")),
            *steps.mapIndexed { i, (type, params, outputs) -> block(3 + i, type, Port.OK to 4 + i, params = params, outputs = outputs) }.toTypedArray(),
            log(3 + steps.size, message),
        )

    private fun step(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap()) =
        Triple(type, params, outputs)

    private fun rgb(r: Int, g: Int, b: Int) = Raster.argb(255, r, g, b)

    private fun rows(qr: QrCode) = (0 until qr.size).map { y -> (0 until qr.size).joinToString("") { x -> if (qr.dark(x, y)) "1" else "0" } }

    @Test
    fun `registry has the media blocks with Automate names`() {
        val blocks = AndroidBlocks.media(fakes.hosts, media, fakes.contentHosts)
        assertEquals(18, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.CAMERA_SOUND })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        assertEquals(
            listOf(
                "Audio record", "Audio record stop", "Sound level?", "Speech recognition", "Audio device recording?",
                "Image load", "Image unload", "Image write", "Image crop", "Image flip", "Image rescale", "Image rotate",
                "Image sample color", "Media store add", "Media tags read", "QR code generate", "Capture image?", "Capture video?",
            ).sorted(),
            blocks.map { it.displayName }.sorted(),
        )
    }

    // ---------------------------------------------------------------- QR code

    @Test
    fun `qr code matches the reference matrix`() {
        val qr = QrCode.encode("HELLO WORLD", QrCode.Ecc.QUARTILE, forceMask = 2)
        assertEquals(1, qr.version)
        assertEquals(2, qr.mask)
        assertEquals(
            listOf(
                "111111101010001111111", "100000100000101000001", "101110100111101011101", "101110100001101011101",
                "101110101100001011101", "100000101011101000001", "111111101010101111111", "000000000001100000000",
                "011111110110100110001", "100001011110110011111", "000011111000000101001", "101010000010100100000",
                "101100100101100000100", "000000001100111001011", "111111101100001011101", "100000101100011100110",
                "101110101100000001110", "101110101100100101100", "101110101111010011000", "100000101010000000101",
                "111111100111010010000",
            ),
            rows(qr),
        )
    }

    @Test
    fun `qr code in byte mode matches the reference library`() {
        val qr = QrCode.encode("Grüße", QrCode.Ecc.LOW, forceMask = 5, minVersion = 7)
        assertEquals(7, qr.version)
        assertEquals(45, qr.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(rows(qr).joinToString("").toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("9247e400dcb04956192bdcbf68ae62b5661a7aa439d373fc188a10f920886dae", sha)
    }

    @Test
    fun `qr code grows with the content and renders to raster and svg`() {
        val small = QrCode.encode("https://example.com")
        val large = QrCode.encode("x".repeat(500), QrCode.Ecc.HIGH)
        assertTrue(large.version > small.version)
        assertEquals(17 + 4 * large.version, large.size)
        val raster = small.toRaster(2, ImageTypes.PNG)
        assertEquals(small.size + 4, raster.width)
        assertEquals(rgb(255, 255, 255), raster.pixel(0, 0))
        assertEquals(rgb(0, 0, 0), raster.pixel(2, 2)) // finder pattern corner
        assertTrue(small.toSvg(1).contains("<svg"))
        val tooLong = runCatching { QrCode.encode("x".repeat(3000), QrCode.Ecc.HIGH) }
        assertTrue(tooLong.isFailure)
    }

    @Test
    fun `qr code generate writes png through the host and svg directly`() = runTest {
        val png = run(action("media.qr_code_generate", mapOf("content" to fixed("hello"), "path" to fixed("codes/a.png")), mapOf("file" to "f"), message = "{f}"))
        val pngFile = File(fakes.root, "codes/a.png")
        assertEquals(listOf(pngFile.path), png.appended())
        val (raster, mime, quality) = media.written.getValue(pngFile.path)
        assertEquals(ImageTypes.PNG, mime)
        assertEquals(100, quality)
        assertEquals(21 + 2, raster.width)
        val svg = run(action("media.qr_code_generate", mapOf("content" to fixed("hello"), "mimeType" to fixed("image/svg+xml"), "ecc" to fixed("high"))))
        assertEquals(listOf("done"), svg.appended())
        val svgFile = File(fakes.root, "DCIM").listFiles()!!.single()
        assertTrue(svgFile.name.matches(Regex("qrcode_\\d{8}_\\d{6}\\.svg")), svgFile.name)
        assertTrue(svgFile.readText().contains("<path"))
        val empty = run(action("media.qr_code_generate"))
        assertTrue(failures(empty).single().contains("Content"), failures(empty).toString())
    }

    // ---------------------------------------------------------------- raster

    @Test
    fun `raster crop flip rotate`() {
        val a = rgb(255, 0, 0)
        val b = rgb(0, 255, 0)
        val c = rgb(0, 0, 255)
        val d = rgb(255, 255, 255)
        val r = Raster(2, 2, intArrayOf(a, b, c, d), ImageTypes.PNG)
        assertEquals(listOf(d), r.crop(1, 1, 1, 1).pixels.toList())
        assertEquals(listOf(c, d, a, b), r.flip(vertical = true, horizontal = false).pixels.toList())
        assertEquals(listOf(b, a, d, c), r.flip(vertical = false, horizontal = true).pixels.toList())
        assertEquals(listOf(d, c, b, a), r.flip(vertical = true, horizontal = true).pixels.toList())
        val row = Raster(2, 1, intArrayOf(a, b), ImageTypes.PNG)
        val cw = row.rotate(90.0)
        assertEquals(1, cw.width)
        assertEquals(2, cw.height)
        assertEquals(listOf(a, b), cw.pixels.toList())
        assertEquals(listOf(b, a), row.rotate(-90.0).pixels.toList())
        assertEquals(listOf(b, a), row.rotate(180.0).pixels.toList())
        assertEquals(listOf(a, b), row.rotate(44.0).pixels.toList())
        assertEquals(listOf(a, b), row.rotate(360.0).pixels.toList())
    }

    @Test
    fun `raster rescale and sample`() {
        val black = rgb(0, 0, 0)
        val white = rgb(255, 255, 255)
        val row = Raster(2, 1, intArrayOf(black, white), ImageTypes.PNG)
        assertEquals(listOf(black, black, white, white, black, black, white, white), row.rescale(4, 2).pixels.toList())
        val gray = row.rescale(1, 1).pixel(0, 0)
        assertTrue((gray shr 16 and 0xFF) in 127..128, Integer.toHexString(gray))
        val red = Raster(3, 3, IntArray(9) { rgb(255, 0, 0) }, ImageTypes.PNG)
        val sample = red.sample(1, 1, 3)
        assertEquals("RGB", sample.model)
        assertEquals(listOf(1.0, 0.0, 0.0), sample.components)
        assertEquals(1.0, sample.alpha)
        // an area over the edge averages only the pixels inside
        val half = Raster(2, 1, intArrayOf(white, Raster.argb(0, 0, 0, 0)), ImageTypes.PNG).sample(0, 0, 3)
        assertEquals(0.5, half.alpha, 0.01)
    }

    @Test
    fun `image types normalize names and extensions`() {
        assertEquals(ImageTypes.JPEG, ImageTypes.normalize("jpg"))
        assertEquals(ImageTypes.JPEG, ImageTypes.normalize("image/JPEG"))
        assertEquals(ImageTypes.WEBP, ImageTypes.normalize(".webp"))
        assertEquals(ImageTypes.SVG, ImageTypes.normalize("svg"))
        assertNull(ImageTypes.normalize("bmp"))
        assertEquals("jpg", ImageTypes.extension(ImageTypes.JPEG))
    }

    // ---------------------------------------------------------------- image blocks

    @Test
    fun `image blocks transform the fiber's image and write it`() = runTest {
        media.images["content://pics/1"] = Raster(4, 2, IntArray(8) { rgb(10 * it, 0, 0) }, ImageTypes.JPEG)
        val engine = run(
            imageChain(
                "content://pics/1",
                step("media.image_crop", mapOf("left" to fixed(1), "width" to fixed(2)), mapOf("width" to "cw", "height" to "ch")),
                step("media.image_rescale", mapOf("width" to fixed(4), "height" to fixed(4)), mapOf("width" to "rw", "height" to "rh")),
                step("media.image_rotate", mapOf("rotation" to fixed(90)), mapOf("width" to "tw")),
                step("media.image_flip", mapOf("flip" to fixed("horizontal"))),
                step("media.image_sample_color", mapOf("x" to fixed(0), "y" to fixed(0)), mapOf("model" to "m", "components" to "c", "alpha" to "a")),
                step("media.image_write", mapOf("path" to fixed("out/"), "quality" to fixed(80)), mapOf("file" to "f")),
                step("media.image_unload"),
                message = "{w0}x{h0} {cw}x{ch} {rw}x{rh} {tw} {m} {a} {f}",
            ),
        )
        assertEquals(emptyList<String>(), failures(engine))
        val line = engine.appended().single()
        assertTrue(line.startsWith("4x2 2x2 4x4 4 RGB 1 ${File(fakes.root, "out").path}/IMG_"), line)
        assertTrue(line.endsWith(".jpg"), line)
        val (raster, mime, quality) = media.written.values.single()
        assertEquals(ImageTypes.JPEG, mime)
        assertEquals(80, quality)
        assertEquals(4, raster.width)
    }

    @Test
    fun `image write picks the type and needs a loaded image`() = runTest {
        media.images["content://gif"] = Raster(1, 1, intArrayOf(rgb(1, 2, 3)), "image/gif")
        val gif = run(imageChain("content://gif", step("media.image_write", mapOf("path" to fixed("a.out")), mapOf("file" to "f")), message = "{f}"))
        assertEquals(listOf(File(fakes.root, "a.out").path), gif.appended(), failures(gif).toString())
        assertEquals(ImageTypes.PNG, media.written.values.single().second) // GIF can't be written: PNG
        val webp = run(imageChain("content://gif", step("media.image_write", mapOf("path" to fixed("b"), "mimeType" to fixed("webp"))), message = "ok"))
        assertEquals(listOf("ok"), webp.appended())
        assertTrue(media.written.values.any { it.second == ImageTypes.WEBP })
        val bad = run(imageChain("content://gif", step("media.image_write", mapOf("mimeType" to fixed("image/bmp"))), message = "ok"))
        assertTrue(failures(bad).single().contains("MIME type"), failures(bad).toString())
        val none = run(action("media.image_crop"))
        assertTrue(failures(none).single().contains("Image load"), failures(none).toString())
        val missing = run(action("media.image_load", mapOf("uri" to fixed("content://none"))))
        assertTrue(failures(missing).single().contains("No content"), failures(missing).toString())
    }

    @Test
    fun `image arguments are checked`() = runTest {
        media.images["content://p"] = Raster(2, 2, IntArray(4) { rgb(0, 0, 0) }, ImageTypes.PNG)
        val crop = run(imageChain("content://p", step("media.image_crop", mapOf("left" to fixed(2))), message = "ok"))
        assertTrue(failures(crop).single().contains("Crop left"), failures(crop).toString())
        val size = run(imageChain("content://p", step("media.image_sample_color", mapOf("x" to fixed(0), "y" to fixed(0), "size" to fixed(2))), message = "ok"))
        assertTrue(failures(size).single().contains("odd"), failures(size).toString())
        val scale = run(imageChain("content://p", step("media.image_rescale", mapOf("width" to fixed(40_000))), message = "ok"))
        assertTrue(failures(scale).single().contains("Scaled width"), failures(scale).toString())
        val flip = run(imageChain("content://p", step("media.image_flip", mapOf("flip" to fixed("diagonal"))), message = "ok"))
        assertTrue(failures(flip).single().contains("Flip"), failures(flip).toString())
        val flipNumber = run(imageChain("content://p", step("media.image_flip", mapOf("flip" to fixed(3))), message = "ok"))
        assertEquals(listOf("ok"), flipNumber.appended())
    }

    @Test
    fun `image load reads paths on the shared storage`() = runTest {
        val path = File(fakes.root, "Pictures/a.png").path
        media.images[path] = Raster(1, 1, intArrayOf(0), ImageTypes.PNG)
        val engine = run(action("media.image_load", mapOf("uri" to fixed("Pictures/a.png")), mapOf("mimeType" to "m"), message = "{m}"))
        assertEquals(listOf("image/png"), engine.appended())
        fakes.storage.access = false
        val denied = run(action("media.image_load", mapOf("uri" to fixed("Pictures/a.png"))))
        assertTrue(failures(denied).single().contains("access all files"), failures(denied).toString())
    }

    // ---------------------------------------------------------------- audio

    @Test
    fun `audio record writes into Notifications and stops with the stop block`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "sound.audio_record", Port.OK to 3, params = mapOf("encoding" to fixed("amr_wb"), "quality" to fixed(50)),
                    outputs = mapOf("file" to "f")),
                log(3, "{f}", next = 4),
                block(4, "date_time.delay", Port.OK to 5, params = mapOf("duration" to fixed(5))),
                block(5, "sound.audio_record_stop", Port.OK to 6),
                log(6, "stopped"),
            ),
        )
        runCurrent()
        assertEquals(1, media.recording.size)
        val spec = media.recorded.single()
        assertEquals(AudioEncoding.AMR_WB, spec.encoding)
        assertEquals(0.5, spec.quality)
        assertEquals(AudioFocus.TRANSIENT_EXCLUSIVE, spec.focus)
        assertEquals(AudioSource.DEFAULT, spec.source)
        assertTrue(spec.file.name.matches(Regex("recording_\\d{8}_\\d{6}\\.3gp")), spec.file.name)
        assertEquals(File(fakes.root, "Notifications"), spec.file.parentFile)
        advanceUntilIdle()
        assertEquals(listOf(spec.file.path, "stopped"), engine.appended())
        assertTrue(media.recording.isEmpty())
    }

    @Test
    fun `audio record when complete waits for the maximum duration`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            action("sound.audio_record", mapOf("duration" to fixed(10), "path" to fixed("rec/x.m4a"), "source" to fixed("mic")),
                mapOf("file" to "f"), proceed = "when_complete", message = "{f}"),
        )
        runCurrent()
        advanceTimeBy(9_000)
        assertEquals(emptyList<String>(), engine.appended())
        advanceUntilIdle()
        assertEquals(listOf(File(fakes.root, "rec/x.m4a").path), engine.appended(), engine.log.entries("flow-1").map { it.message }.toString())
        assertEquals(10_000L, media.recorded.single().maxMillis)
        assertEquals(AudioSource.MIC, media.recorded.single().source)
        val bad = run(action("sound.audio_record", mapOf("source" to fixed("output_mix"))))
        assertTrue(failures(bad).single().contains("Audio source"), failures(bad).toString())
        val zero = run(action("sound.audio_record", mapOf("duration" to fixed(0))))
        assertTrue(failures(zero).single().contains("Maximum duration"), failures(zero).toString())
    }

    @Test
    fun `a running recording stops with its fiber`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "sound.audio_record", Port.OK to 3), block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(60))), log(4, "x")))
        runCurrent()
        assertEquals(1, media.recording.size)
        engine.stopAll()
        advanceUntilIdle()
        assertTrue(media.recording.isEmpty())
    }

    @Test
    fun `sound level compares the level and waits for a change`() = runTest {
        media.levels.tryEmit(42.04)
        val loud = run(decision("sound.sound_level", mapOf("minimum" to fixed(40)), mapOf("level" to "l"), message = " {l}"))
        assertEquals(listOf("yes 42"), loud.appended())
        val quiet = run(decision("sound.sound_level", mapOf("minimum" to fixed(50))))
        assertEquals(listOf("no"), quiet.appended())
        val engine = engineWith(fakes)
        engine.start(decision("sound.sound_level", mapOf("minimum" to fixed(60)), mapOf("level" to "l"), proceed = "when_changed", message = " {l}"))
        runCurrent()
        media.levels.emit(55.0)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        media.levels.emit(61.26)
        advanceUntilIdle()
        assertEquals(listOf("yes 61.3"), engine.appended())
    }

    @Test
    fun `sound level decibels`() {
        assertEquals(0.0, SoundLevel.decibel(ShortArray(100)))
        val full = ShortArray(100) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE.inc() }
        assertEquals(90.3, Math.round(SoundLevel.decibel(full) * 10) / 10.0)
        assertEquals(60.0, Math.round(SoundLevel.decibel(ShortArray(10) { 1000 }) * 10) / 10.0)
        assertEquals(90.3, Math.round(SoundLevel.fromMillibel(0) * 10) / 10.0)
        assertEquals(0.0, SoundLevel.fromMillibel(-9600))
    }

    @Test
    fun `speech recognition returns texts and scores`() = runTest {
        media.speech = listOf(SpeechAlternative("hello world", 0.9), SpeechAlternative("yellow world", -1.0))
        val engine = run(
            action("sound.speech_recognition", mapOf("language" to fixed("en-US"), "model" to fixed("web_search"), "silence" to fixed(2), "offline" to fixed(true)),
                mapOf("texts" to "t", "scores" to "s"), message = "{t} {s}"),
        )
        assertEquals(listOf("[\"hello world\",\"yellow world\"] [0.9,-1]"), engine.appended())
        val spec = media.speechSpecs.single()
        assertEquals(SpeechRecognitionSpec("en-US", webSearch = true, formatting = false, silenceMillis = 2_000, offline = true), spec)
        media.speech = emptyList()
        assertEquals(listOf("[] []"), run(action("sound.speech_recognition", outputs = mapOf("texts" to "t", "scores" to "s"), message = "{t} {s}")).appended())
        media.speechFailure = app.flowpilot.engine.BlockFailure("Speech recognition failed: network error")
        val failed = run(action("sound.speech_recognition"))
        assertTrue(failures(failed).single().contains("network error"), failures(failed).toString())
    }

    @Test
    fun `audio device recording filters and waits for a change`() = runTest {
        val mic = RecordingInfo(AudioDeviceType.BUILTIN_MIC, "Pixel", AudioSource.VOICE_RECOGNITION)
        media.active = listOf(mic)
        val any = run(decision("sound.audio_device_recording", outputs = mapOf("type" to "t", "brand" to "b", "source" to "s"), message = " {t} {b} {s}"))
        assertEquals(listOf("yes builtin_mic Pixel 6"), any.appended())
        val usb = run(decision("sound.audio_device_recording", mapOf("type" to fixed("usb_headset"))))
        assertEquals(listOf("no"), usb.appended())
        val brand = run(decision("sound.audio_device_recording", mapOf("brand" to fixed("Pix*"), "source" to fixed("voice_recognition"))))
        assertEquals(listOf("yes"), brand.appended())
        val engine = engineWith(fakes)
        engine.start(decision("sound.audio_device_recording", proceed = "when_changed"))
        runCurrent()
        media.recordingsChanged(listOf(mic, mic))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        media.recordingsChanged(emptyList())
        advanceUntilIdle()
        assertEquals(listOf("no"), engine.appended())
    }

    // ---------------------------------------------------------------- media store and tags

    @Test
    fun `media store add scans files recursively`() = runTest {
        File(fakes.root, "Music/a/1.mp3").apply { parentFile.mkdirs() }.writeText("x")
        File(fakes.root, "Music/2.mp3").writeText("x")
        val engine = run(action("media.media_store_add", mapOf("path" to fixed("Music"))))
        assertEquals(listOf("done"), engine.appended())
        assertEquals(setOf("1.mp3", "2.mp3"), media.scanned.map { it.name }.toSet())
        val missing = run(action("media.media_store_add", mapOf("path" to fixed("Nope"))))
        assertTrue(failures(missing).single().contains("No such file"), failures(missing).toString())
    }

    @Test
    fun `media tags read sets all outputs`() = runTest {
        media.tags["content://media/1"] = MediaTags(
            title = "Song", album = "Album", artist = "Band", genre = "Rock", durationSeconds = 201.5, track = 3,
            date = 1_700_000_000, latitude = 52.5, longitude = 13.4, orientation = 6,
        )
        val engine = run(
            action("media.media_tags_read", mapOf("uri" to fixed("content://media/1")),
                mapOf("title" to "t", "album" to "a", "artist" to "r", "genre" to "g", "duration" to "d", "track" to "n",
                    "date" to "dt", "latitude" to "la", "longitude" to "lo", "orientation" to "o"),
                message = "{t}|{a}|{r}|{g}|{d}|{n}|{dt}|{la}|{lo}|{o}"),
        )
        assertEquals(listOf("Song|Album|Band|Rock|201.5|3|1700000000|52.5|13.4|6"), engine.appended())
        media.tags["content://media/2"] = MediaTags(title = "Only")
        val sparse = run(action("media.media_tags_read", mapOf("uri" to fixed("content://media/2")), mapOf("title" to "t", "track" to "n"), message = "{t}[{n}]"))
        assertEquals(listOf("Only[]"), sparse.appended())
    }

    @Test
    fun `media tag parsers`() {
        assertEquals(52.5163 to 13.3777, MediaTagParsers.iso6709("+52.5163+013.3777/"))
        assertEquals(-33.86 to -151.2, MediaTagParsers.iso6709("-33.86-151.2"))
        assertNull(MediaTagParsers.iso6709("nowhere"))
        assertEquals(1_700_000_000L, MediaTagParsers.retrieverDate("20231114T221320.000Z"))
        assertNull(MediaTagParsers.retrieverDate("19040101T000000.000Z"))
        assertEquals(1_700_000_000L, MediaTagParsers.exifDate("2023:11:14 22:13:20", TimeZone.getTimeZone("UTC")))
        assertEquals(1_700_000_000L - 3600, MediaTagParsers.exifDate("2023:11:14 22:13:20", TimeZone.getTimeZone("GMT+1")))
        assertEquals(3, MediaTagParsers.track("3/12"))
        assertNull(MediaTagParsers.track("A"))
        assertEquals(listOf(1, 6, 3, 8, null), listOf(0, 90, 180, -90, 45).map { MediaTagParsers.orientationOfRotation(it) })
    }

    // ---------------------------------------------------------------- camera app

    @Test
    fun `capture image starts the camera app with an output file`() = runTest {
        val target = File(fakes.root, "DCIM/shot.jpg").apply { parentFile.mkdirs() }
        target.writeBytes(byteArrayOf(1, 2))
        fakes.dialogs.answers += DialogResult.ActivityResult(-1, null, null)
        val engine = run(decision("media.capture_image", mapOf("path" to fixed("DCIM/shot.jpg")), mapOf("file" to "f"), message = " {f}"))
        assertEquals(listOf("yes ${target.path}"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.ActivityStart
        assertEquals("android.media.action.IMAGE_CAPTURE", request.intent.action)
        assertEquals(Value.Text(target.path), request.intent.extras!!.entries["output"])
        assertEquals("Uri", request.intent.extras!!.convTypes["output"])
        assertEquals(setOf("grant_write_uri", "grant_read_uri"), request.intent.flags)
    }

    @Test
    fun `capture video passes limits and removes an empty file when cancelled`() = runTest {
        fakes.dialogs.answers += DialogResult.ActivityResult(0, null, null)
        val engine = run(
            decision("media.capture_video", mapOf("quality" to fixed(80), "duration" to fixed(1.5), "size" to fixed(1_000_000)), message = "x"),
        )
        assertEquals(listOf("nox"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.ActivityStart
        val extras = request.intent.extras!!
        assertEquals(Value.of(1), extras.entries["android.intent.extra.videoQuality"])
        assertEquals(Value.of(2), extras.entries["android.intent.extra.durationLimit"])
        assertEquals("Long", extras.convTypes["android.intent.extra.sizeLimit"])
        val path = (extras.entries["output"] as Value.Text).value
        assertTrue(File(path).name.matches(Regex("VID_\\d{8}_\\d{6}\\.mp4")), path)
        assertFalse(File(path).exists())
    }
}

package app.flowpilot.blocks

import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Zip, File monitor, Storage media, File APK extract, File multipart extract? (RESEARCH §47). */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageBlocksTest {
    private val fakes = Fakes()

    private fun choices(vararg ids: String) = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive(it) }))

    private fun file(path: String, text: String) = File(fakes.root, path).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    @Test
    fun `zip compress, list and extract round trip`() = runTest {
        file("docs/a.txt", "A")
        file("docs/b.md", "B")
        file("docs/sub/c.txt", "C")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.zip_compress", Port.OK to 3, params = mapOf(
                "zipFile" to fixed("out/all.zip"), "sourcePath" to fixed("docs"), "recursive" to fixed(true),
            )),
            block(3, "file.zip_compress", Port.OK to 4, params = mapOf(
                "zipFile" to fixed("out/all.zip"), "sourcePath" to fixed("docs/*.txt"), "targetPath" to fixed("extra"),
                "update" to fixed(true), "compressionMethod" to fixed("stored"),
            )),
            block(4, "file.zip_list", Port.OK to 5, params = mapOf("zipFile" to fixed("out/all.zip"), "recursive" to fixed(true)),
                outputs = mapOf("filenames" to "all")),
            block(5, "file.zip_list", Port.OK to 6, params = mapOf(
                "zipFile" to fixed("out/all.zip"), "sourcePath" to fixed("docs/*.txt"), "contentType" to choices("files"),
            ), outputs = mapOf("filenames" to "txt")),
            log(6, "{all}|{txt}", next = 7),
            block(7, "file.zip_extract", Port.OK to 8, params = mapOf(
                "zipFile" to fixed("out/all.zip"), "sourcePath" to fixed("docs"), "targetPath" to fixed("restored"),
            )),
            block(8, "file.zip_extract", params = mapOf(
                "zipFile" to fixed("out/all.zip"), "sourcePath" to fixed("docs/sub/*.txt"), "targetPath" to fixed("flat"),
            )),
        ))
        advanceUntilIdle()
        assertEquals(
            listOf("[\"docs\",\"docs/a.txt\",\"docs/b.md\",\"docs/sub\",\"docs/sub/c.txt\",\"extra\",\"extra/a.txt\"]|[\"docs/a.txt\"]"),
            engine.appended(),
        )
        assertEquals(ZipEntry.STORED, ZipFile(File(fakes.root, "out/all.zip")).use { it.getEntry("extra/a.txt").method })
        assertEquals("C", File(fakes.root, "restored/docs/sub/c.txt").readText())
        assertEquals("B", File(fakes.root, "restored/docs/b.md").readText())
        assertEquals("C", File(fakes.root, "flat/c.txt").readText())
    }

    @Test
    fun `zip extract refuses entries outside the destination`() = runTest {
        val zip = File(fakes.root, "evil.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("../escape.txt"))
            it.write(1)
            it.closeEntry()
        }
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "file.zip_extract", params = mapOf(
            "zipFile" to fixed("evil.zip"), "sourcePath" to fixed("*.txt"), "targetPath" to fixed("x"),
        ))))
        advanceUntilIdle()
        assertTrue(engine.appended().single().startsWith("Zip entry outside of the destination"))
        assertTrue(!File(fakes.root, "escape.txt").exists())
    }

    @Test
    fun `file monitor reports the altered path and event`() = runTest {
        File(fakes.root, "inbox").mkdirs()
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.file_monitor", Port.OK to 3, params = mapOf("path" to fixed("inbox"), "events" to choices("close_write", "moved_to")),
                outputs = mapOf("path" to "p", "event" to "e")),
            log(3, "{p} {e}"),
        ))
        advanceUntilIdle()
        val inbox = File(fakes.root, "inbox").path
        assertEquals(listOf(inbox to (FileEvents.CLOSE_WRITE or FileEvents.MOVED_TO)), fakes.storage.watched)
        fakes.storage.alterations.emit(FileAlteration("$inbox/x.tmp", FileEvents.CREATE))
        fakes.storage.alterations.emit(FileAlteration("$inbox/x.jpg", FileEvents.MOVED_TO))
        advanceUntilIdle()
        assertEquals(listOf("$inbox/x.jpg 128"), engine.appended())
    }

    @Test
    fun `storage media list and mounted check the volumes`() = runTest {
        val primary = fakes.root.path
        fakes.storage.volumeList = listOf(
            StorageVolume(primary, mounted = true, writable = true),
            StorageVolume("/storage/1A2B-3C4D", mounted = true, writable = false),
            StorageVolume("/storage/USB1", mounted = false, writable = false),
        )
        val engine = engineWith(fakes)
        val mounted = { id: Int, path: String?, writable: Boolean, proceed: String? ->
            block(id, "file.storage_media_mounted", Port.YES to id + 1, Port.NO to 20,
                params = listOfNotNull(path?.let { "path" to fixed(it) }, "writable" to fixed(writable)).toMap(),
                outputs = mapOf("path" to "m"), proceed = proceed)
        }
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.storage_media_list", Port.OK to 3, outputs = mapOf("paths" to "all")),
            block(3, "file.storage_media_list", Port.OK to 4, params = mapOf("writable" to fixed(true)), outputs = mapOf("paths" to "w")),
            log(4, "{count(all)} {count(w)}", next = 5),
            mounted(5, null, false, null),
            log(6, "{m}", next = 7),
            mounted(7, "/storage/1A2B-*", false, null),
            log(8, "{m}", next = 9),
            mounted(9, "/storage/1A2B-*", true, null),
            log(10, "unexpected"),
            log(20, "no", next = 21),
            mounted(21, "/storage/USB1", false, "when_changed"),
            log(22, "{m}"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("2 1", primary, "/storage/1A2B-3C4D", "no"), engine.appended())
        fakes.storage.volumeList = fakes.storage.volumeList.map { if (it.path == "/storage/USB1") it.copy(mounted = true, writable = true) else it }
        fakes.storage.volumeChanges.emit(Unit)
        advanceUntilIdle()
        assertEquals("/storage/USB1", engine.appended().last())
    }

    @Test
    fun `binary xml decodes elements, namespaces and typed values`() {
        val xml = BinaryXml.decode(AxmlWriter.manifest())
        assertEquals(
            """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.app" android:versionCode="42">
  <uses-sdk android:minSdkVersion="26" android:debuggable="true" android:icon="@0x7f010000" />
</manifest>
""",
            xml,
        )
    }

    @Test
    fun `file apk extract gives the manifest text`() = runTest {
        ZipOutputStream(File(fakes.root, "app.apk").outputStream()).use {
            it.putNextEntry(ZipEntry("AndroidManifest.xml"))
            it.write(AxmlWriter.manifest())
            it.closeEntry()
        }
        file("plain.apk", "not a zip")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.file_apk_extract", Port.OK to 3, params = mapOf("path" to fixed("app.apk")), outputs = mapOf("manifest" to "m")),
            log(3, "{m}", next = 4),
            block(4, "file.file_apk_extract", params = mapOf("path" to fixed("plain.apk"))),
        ))
        advanceUntilIdle()
        val lines = engine.appended()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("<manifest xmlns:android=") && lines[0].contains("package=\"com.example.app\""), lines[0])
        assertTrue(lines[1].startsWith("Not an APK file"), lines[1])
    }

    @Test
    fun `multipart extract finds parts by name and index and saves them`() = runTest {
        val body = Multipart.build("XyZ", listOf(
            mapOf("Content-Disposition" to "form-data; name=\"title\"") to "Hello".toByteArray(),
            mapOf("Content-Disposition" to "form-data; name=\"file\"; filename=\"a.txt\"", "Content-Type" to "text/plain") to "one".toByteArray(),
            mapOf("Content-Disposition" to "form-data; name=\"file\"; filename=\"b.txt\"") to "two\r\nlines".toByteArray(),
        ))
        File(fakes.root, "req.bin").writeBytes(body)
        val engine = engineWith(fakes)
        val extract = { id: Int, yes: Int, no: Int, params: Map<String, ParamValue> ->
            block(id, "file.file_multipart_extract", Port.YES to yes, Port.NO to no,
                params = mapOf("path" to fixed("req.bin"), "boundary" to fixed("XyZ")) + params,
                outputs = mapOf("content" to "c", "headers" to "h"))
        }
        engine.start(testFlow(
            begin(1, 2),
            extract(2, 3, 9, mapOf("save" to fixed("variable"))),
            log(3, "{c}", next = 4),
            extract(4, 5, 9, mapOf("name" to fixed("file"), "index" to fixed(1), "save" to fixed("variable"))),
            log(5, "{c}|{h[\"Content-Disposition\"]}", next = 6),
            extract(6, 7, 9, mapOf("name" to fixed("file"), "save" to fixed("file"), "partPath" to fixed("parts/"))),
            log(7, "{c}", next = 8),
            extract(8, 9, 10, mapOf("name" to fixed("file"), "index" to fixed(2))),
            log(9, "yes"),
            log(10, "no"),
        ))
        advanceUntilIdle()
        val saved = File(fakes.root, "parts/a.txt")
        assertEquals(
            listOf("Hello", "two\r\nlines|form-data; name=\"file\"; filename=\"b.txt\"", saved.path, "no"),
            engine.appended(),
        )
        assertEquals("one", saved.readText())
    }
}

/** Writes a small binary XML manifest the way aapt2 lays it out (UTF-16 string pool). */
private object AxmlWriter {
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private val strings = listOf("android", ANDROID, "manifest", "package", "versionCode", "uses-sdk", "minSdkVersion",
        "debuggable", "icon", "com.example.app")

    private fun s(text: String) = strings.indexOf(text)

    private class Out {
        val bytes = ByteArrayOutputStream()
        fun u16(v: Int) = apply { bytes.write(v and 0xFF); bytes.write((v shr 8) and 0xFF) }
        fun u32(v: Int) = apply { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }
        fun raw(b: ByteArray) = apply { bytes.write(b) }
        fun toByteArray(): ByteArray = bytes.toByteArray()
    }

    private fun stringPool(): ByteArray {
        val data = Out()
        val offsets = ArrayList<Int>()
        for (text in strings) {
            offsets += data.bytes.size()
            data.u16(text.length)
            text.forEach { data.u16(it.code) }
            data.u16(0)
        }
        while (data.bytes.size() % 4 != 0) data.u16(0)
        val header = 28
        val start = header + strings.size * 4
        val out = Out().u16(0x0001).u16(header).u32(start + data.bytes.size()).u32(strings.size).u32(0).u32(0).u32(start).u32(0)
        offsets.forEach { out.u32(it) }
        return out.raw(data.toByteArray()).toByteArray()
    }

    private fun node(type: Int, body: Out): ByteArray {
        val content = body.toByteArray()
        return Out().u16(type).u16(16).u32(16 + content.size).u32(1).u32(-1).raw(content).toByteArray()
    }

    private fun attr(ns: Int, name: Int, raw: Int, type: Int, data: Int) = Out().u32(ns).u32(name).u32(raw).u16(8).u16(type shl 8).u32(data)

    private fun element(ns: Int, name: Int, attrs: List<Out>): ByteArray {
        val body = Out().u32(ns).u32(name).u16(20).u16(20).u16(attrs.size).u16(0).u16(0).u16(0)
        attrs.forEach { body.raw(it.toByteArray()) }
        return node(0x0102, body)
    }

    fun manifest(): ByteArray {
        val chunks = Out()
        chunks.raw(stringPool())
        chunks.raw(node(0x0100, Out().u32(s("android")).u32(s(ANDROID))))
        chunks.raw(element(-1, s("manifest"), listOf(
            attr(-1, s("package"), s("com.example.app"), 0x03, s("com.example.app")),
            attr(s(ANDROID), s("versionCode"), -1, 0x10, 42),
        )))
        chunks.raw(element(-1, s("uses-sdk"), listOf(
            attr(s(ANDROID), s("minSdkVersion"), -1, 0x10, 26),
            attr(s(ANDROID), s("debuggable"), -1, 0x12, -1),
            attr(s(ANDROID), s("icon"), -1, 0x01, 0x7f010000),
        )))
        chunks.raw(node(0x0103, Out().u32(-1).u32(s("uses-sdk"))))
        chunks.raw(node(0x0103, Out().u32(-1).u32(s("manifest"))))
        chunks.raw(node(0x0101, Out().u32(s("android")).u32(s(ANDROID))))
        val content = chunks.toByteArray()
        return Out().u16(0x0003).u16(8).u32(8 + content.size).raw(content).toByteArray()
    }
}

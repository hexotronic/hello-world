package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.Block
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Package 4 "Content, Files & Settings" (RESEARCH §16). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package4BlocksTest {
    private val fakes = Fakes()
    private val root = fakes.root

    @AfterEach
    fun cleanUp() {
        root.deleteRecursively()
    }

    /** A flow running [blocks] in order (OK or YES to the next, NO to "no"), then logging [message]. */
    private fun chain(vararg blocks: Block, message: String = "done"): app.flowpilot.model.Flow {
        val last = blocks.size + 2
        val chained = blocks.mapIndexed { i, b ->
            val next = b.id + 1
            val exits = b.exits.keys.associateWith { port -> if (port == Port.NO) 99 else next }
            b.copy(exits = exits.ifEmpty { mapOf(Port.OK to next) })
        }
        return testFlow(begin(1, 2), *chained.toTypedArray(), log(last, message), log(99, "no"))
    }

    private fun action(id: Int, type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap(), proceed: String? = null) =
        block(id, type, Port.OK to 0, params = params.toMap(), outputs = outputs, proceed = proceed)

    private fun decision(id: Int, type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap(), proceed: String? = null) =
        block(id, type, Port.YES to 0, Port.NO to 0, params = params.toMap(), outputs = outputs, proceed = proceed)

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    /** Log lines with the storage root replaced by "ROOT". */
    private fun FlowEngine.lines() = appended().map { it.replace(root.path, "ROOT") }

    private fun file(path: String) = File(root, path)

    @Test
    fun `registry has the content, file and settings blocks with Automate names`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        val groups = registry.byCategory()
        assertEquals(
            listOf(
                "Account generic add", "Account pick?", "Account sync enabled?", "Account sync request", "Account sync set state", "Alarm add", "Alarm?",
                "Calendar event add", "Calendar event get", "Calendar event query?", "Calendar pick?", "Contact pick?",
                "Contact query?", "Content changed", "Content delete", "Content insert", "Content offer", "Content offer result",
                "Content pick?", "Content provider call", "Content query", "Content read", "Content shared", "Content update",
                "Content view", "Content write", "Database modify", "Database query", "Keychain credentials pick?", "Timer add",
            ),
            groups[BlockCategory.CONTENT]!!.map { it.displayName },
        )
        assertEquals(
            listOf(
                "FTP delete", "FTP download", "FTP list", "FTP make directory", "FTP upload", "File APK extract", "File copy", "File delete", "File exists?", "File list", "File make directory",
                "File monitor", "File move", "File multipart extract?", "File pick?", "File read text", "File write",
                "Google Drive delete", "Google Drive download", "Google Drive file exists?", "Google Drive list",
                "Google Drive make directory", "Google Drive share", "Google Drive upload", "OneDrive delete",
                "OneDrive download", "OneDrive file exists?", "OneDrive list", "OneDrive make directory", "OneDrive upload",
                "Storage media list", "Storage media mounted?",
                "Storage space?", "Zip compress", "Zip extract", "Zip list",
            ),
            groups[BlockCategory.FILE_STORAGE]!!.map { it.displayName },
        )
        // The other 16 Settings blocks came in 0.25.0 (Package2BlocksTest lists all 24).
        assertTrue(
            groups[BlockCategory.SETTINGS]!!.map { it.displayName }.containsAll(
                listOf(
                    "Ringer mode set", "Ringer mode?", "Screen brightness set", "Screen brightness?", "Screen off timeout set",
                    "Screen off timeout?", "System setting get", "System setting set",
                ),
            ),
        )
    }

    @Test
    fun `file write, append and read text with relative paths`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.write", "path" to fixed("Notes/a.txt"), "content" to fixed("Grüße ")),
                action(3, "file.write", "path" to fixed("Notes/a.txt"), "content" to fixed("aus Köln"), "append" to fixed(true)),
                action(4, "file.read_text", "path" to fixed("Notes/a.txt"), outputs = mapOf("text" to "t")),
                message = "{t}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("Grüße aus Köln"), engine.lines())
        assertEquals("Grüße aus Köln", file("Notes/a.txt").readText())
    }

    @Test
    fun `file write decodes hex and base64`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.write", "path" to fixed("hex.bin"), "content" to fixed("48 65 6c 6C 6f"), "decode" to fixed("hex")),
                action(3, "file.write", "path" to fixed("b64.bin"), "content" to fixed("SGk_"), "decode" to fixed("base64")),
            ),
        )
        advanceUntilIdle()
        assertEquals("Hello", file("hex.bin").readText())
        assertEquals(listOf(0x48, 0x69, 0x3F), file("b64.bin").readBytes().map { it.toInt() and 0xFF })
    }

    @Test
    fun `file read text detects the charset`() = runTest {
        file("latin.txt").writeBytes(byteArrayOf(0x4B, 0xF6.toByte(), 0x6C, 0x6E))
        file("bom.txt").writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00, 0x42, 0x00))
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.read_text", "path" to fixed("latin.txt"), outputs = mapOf("text" to "a")),
                action(3, "file.read_text", "path" to fixed("bom.txt"), outputs = mapOf("text" to "b")),
                action(4, "file.read_text", "path" to fixed("latin.txt"), "charset" to fixed("UTF-16BE"), outputs = mapOf("text" to "c")),
                message = "{a} {b} {#c}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("Köln AB 2"), engine.lines())
    }

    @Test
    fun `file copy, move and list with glob patterns`() = runTest {
        file("src").mkdirs()
        file("src/a.txt").writeText("a")
        file("src/b.txt").writeText("b")
        file("src/c.jpg").writeText("c")
        file("src/sub").mkdirs()
        file("src/sub/d.txt").writeText("d")
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.copy", "path" to fixed("src/*.txt"), "destination" to fixed("dst")),
                action(3, "file.copy", "path" to fixed("src/sub"), "destination" to fixed("dst/sub2"), "recursive" to fixed(true)),
                action(4, "file.move", "path" to fixed("src/c.jpg"), "destination" to fixed("dst/c2.jpg")),
                action(5, "file.list", "path" to fixed("dst"), "recursive" to fixed(true), outputs = mapOf("filenames" to "all")),
                action(6, "file.list", "path" to fixed("dst/*.txt"), outputs = mapOf("filenames" to "txt")),
                action(7, "file.list", "path" to fixed("dst"), "contentType" to expr("[\"directories\"]"), outputs = mapOf("filenames" to "dirs")),
                message = "{jsonEncode(all)} {jsonEncode(txt)} {jsonEncode(dirs)}",
            ),
        )
        advanceUntilIdle()
        assertEquals(emptyList<String>(), failures(engine))
        assertEquals(
            listOf(
                "[\"ROOT/dst/a.txt\",\"ROOT/dst/b.txt\",\"ROOT/dst/c2.jpg\",\"ROOT/dst/sub2\",\"ROOT/dst/sub2/d.txt\"] " +
                    "[\"ROOT/dst/a.txt\",\"ROOT/dst/b.txt\"] [\"ROOT/dst/sub2\"]",
            ),
            engine.lines(),
        )
        assertFalse(file("src/c.jpg").exists())
        assertTrue(file("src/a.txt").exists())
    }

    @Test
    fun `file delete needs Recursive for a directory with content`() = runTest {
        file("dir/inner").mkdirs()
        file("dir/inner/x.txt").writeText("x")
        val engine = engineWith(fakes)
        engine.start(chain(action(2, "file.delete", "path" to fixed("dir"))))
        advanceUntilIdle()
        assertTrue(failures(engine).single().contains("enable Recursive"))
        assertTrue(file("dir/inner/x.txt").exists())
        engine.start(chain(action(2, "file.delete", "path" to fixed("dir"), "recursive" to fixed(true))))
        advanceUntilIdle()
        assertFalse(file("dir").exists())
    }

    @Test
    fun `file make directory and file exists outputs`() = runTest {
        file("f.txt").writeText("12345")
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.make_directory", "path" to fixed("a/b/c")),
                decision(3, "file.exists", "path" to fixed("a/b/c"), outputs = mapOf("type" to "t1")),
                decision(4, "file.exists", "path" to fixed("f.txt"), outputs = mapOf("type" to "t2", "size" to "s")),
                decision(5, "file.exists", "path" to fixed("missing.txt")),
                message = "{t1} {t2} {s}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("no"), engine.lines())
        engine.start(
            chain(
                decision(2, "file.exists", "path" to fixed("a/b/c"), outputs = mapOf("type" to "t1")),
                decision(3, "file.exists", "path" to fixed("f.txt"), outputs = mapOf("type" to "t2", "size" to "s")),
                message = "{t1} {t2} {s}",
            ),
        )
        advanceUntilIdle()
        assertEquals("2 1 5", engine.lines().last())
    }

    @Test
    fun `file exists when changed waits for the file`() = runTest {
        val engine = engineWith(fakes)
        engine.start(chain(decision(2, "file.exists", "path" to fixed("new.txt"), proceed = "when_changed")))
        runCurrent()
        fakes.storage.changes.emit(file("other.txt").path)
        runCurrent()
        assertTrue(engine.lines().isEmpty())
        file("new.txt").writeText("x")
        fakes.storage.changes.emit(file("new.txt").path)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.lines())
    }

    @Test
    fun `file blocks fail without the all files privilege`() = runTest {
        fakes.storage.access = false
        val engine = engineWith(fakes)
        engine.start(chain(action(2, "file.write", "path" to fixed("x.txt"), "content" to fixed("x"))))
        advanceUntilIdle()
        assertTrue(failures(engine).single().contains("access all files"))
        assertFalse(file("x.txt").exists())
    }

    @Test
    fun `file pick asks the dialog host and outputs the path`() = runTest {
        fakes.dialogs.answers += DialogResult.Picked(listOf("/storage/emulated/0/DCIM"))
        val engine = engineWith(fakes)
        engine.start(
            chain(
                decision(2, "file.pick", "contentType" to fixed("directories"), outputs = mapOf("path" to "p")),
                message = "{p}",
            ),
        )
        advanceUntilIdle()
        val request = fakes.dialogs.requests.single() as DialogRequest.FilePick
        assertTrue(request.directory)
        assertEquals(listOf("/storage/emulated/0/DCIM"), engine.lines())
    }

    @Test
    fun `content read saves data URIs and content into Download`() = runTest {
        fakes.content.data["content://test/7"] = "photo".toByteArray()
        fakes.content.infos["content://test/7"] = ContentInfo("cat.png", "image/png")
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "content.read", "uri" to fixed("data:,Hello%20World"), outputs = mapOf("file" to "a", "mimeType" to "m")),
                action(3, "content.read", "uri" to fixed("data:text/plain;base64,SGk="), outputs = mapOf("file" to "b")),
                action(4, "content.read", "uri" to fixed("content://test/7"), "destination" to fixed("Pictures/"),
                    outputs = mapOf("file" to "c", "displayName" to "n")),
                message = "{a} {m} {b} {c} {n}",
            ),
        )
        advanceUntilIdle()
        assertEquals(emptyList<String>(), failures(engine))
        assertEquals(
            listOf("ROOT/Download/content.txt text/plain ROOT/Download/content (1).txt ROOT/Pictures/cat.png cat.png"),
            engine.lines(),
        )
        assertEquals("Hello World", file("Download/content.txt").readText())
        assertEquals("Hi", file("Download/content (1).txt").readText())
        assertEquals("photo", file("Pictures/cat.png").readText())
    }

    @Test
    fun `content write copies a file to a content URI`() = runTest {
        file("in.txt").writeText("abc")
        fakes.content.data["content://doc/1"] = "old".toByteArray()
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "content.write", "uri" to fixed("content://doc/1"), "path" to fixed("in.txt"), "mode" to fixed("wa")),
            ),
        )
        advanceUntilIdle()
        assertEquals("oldabc", fakes.content.data["content://doc/1"]!!.decodeToString())
    }

    @Test
    fun `content query returns arrays, dictionaries or concatenated values`() = runTest {
        fakes.content.table = QueryResult(listOf("_id", "name", "score"), listOf(listOf(1L, "Ann", 2.5), listOf(2L, null, 3.0)))
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "content.query", "uri" to fixed("content://contacts"), "columns" to fixed("_id, name"),
                    "where" to fixed("name = ?"), "whereArgs" to expr("[\"Ann\"]"), "limit" to fixed(9999), outputs = mapOf("result" to "a")),
                action(3, "content.query", "uri" to fixed("content://contacts"), "resultType" to fixed("dictionaries"), outputs = mapOf("result" to "d")),
                action(4, "content.query", "uri" to fixed("content://contacts"), "resultType" to fixed("concatenated"), outputs = mapOf("result" to "c")),
                message = "{jsonEncode(a)} {jsonEncode(d)} {jsonEncode(c)}",
            ),
        )
        advanceUntilIdle()
        assertEquals(
            listOf(
                "[[1,\"Ann\",2.5],[2,null,3]] [{\"_id\":1,\"name\":\"Ann\",\"score\":2.5},{\"_id\":2,\"name\":null,\"score\":3}] " +
                    "[1,\"Ann\",2.5,2,null,3]",
            ),
            engine.lines(),
        )
        assertEquals("content://contacts|[_id, name]|name = ?|[Ann]|null|0|500", fakes.content.queries.first())
    }

    @Test
    fun `content changed waits for a change below the URI`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "content.changed", "uri" to fixed("content://media/external"), "descendants" to fixed(true), outputs = mapOf("uri" to "u")),
                message = "{u}",
            ),
        )
        runCurrent()
        fakes.content.changes.emit("content://sms/inbox")
        runCurrent()
        assertTrue(engine.lines().isEmpty())
        fakes.content.changes.emit("content://media/external/images/5")
        advanceUntilIdle()
        assertEquals(listOf("content://media/external/images/5"), engine.lines())
    }

    @Test
    fun `system setting get, set and when changed`() = runTest {
        fakes.settings.values[SettingCategory.GLOBAL to "airplane_mode_on"] = "0"
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "settings.system_setting_set", "name" to fixed("haptic_feedback_enabled"), "value" to fixed("1")),
                action(3, "settings.system_setting_get", "name" to fixed("haptic_feedback_enabled"), outputs = mapOf("value" to "h")),
                action(4, "settings.system_setting_get", "category" to fixed("global"), "name" to fixed("airplane_mode_on"),
                    outputs = mapOf("value" to "a"), proceed = "when_changed"),
                message = "{h} {a}",
            ),
        )
        runCurrent()
        fakes.settings.change(SettingCategory.GLOBAL, "airplane_mode_on", "0")
        runCurrent()
        assertTrue(engine.lines().isEmpty())
        fakes.settings.change(SettingCategory.GLOBAL, "airplane_mode_on", "1")
        advanceUntilIdle()
        assertEquals(listOf("1 1"), engine.lines())
    }

    @Test
    fun `system setting set fails without the privilege`() = runTest {
        fakes.settings.canWrite = false
        val engine = engineWith(fakes)
        engine.start(chain(action(2, "settings.system_setting_set", "name" to fixed("x"), "value" to fixed("1"))))
        advanceUntilIdle()
        assertTrue(failures(engine).single().contains("modify system settings"))
    }

    @Test
    fun `ringer mode check, set and when changed`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            chain(
                decision(2, "settings.ringer_mode", "ringerMode" to fixed("normal"), outputs = mapOf("mode" to "m")),
                action(3, "settings.ringer_mode_set", "ringerMode" to fixed("vibrate")),
                decision(4, "settings.ringer_mode", "ringerMode" to fixed("silent"), proceed = "when_changed", outputs = mapOf("mode" to "n")),
                message = "{m} {n}",
            ),
        )
        runCurrent()
        assertEquals(RingerMode.VIBRATE, fakes.settings.ringer)
        fakes.settings.changeRinger(RingerMode.NORMAL)
        runCurrent()
        assertTrue(engine.lines().isEmpty())
        fakes.settings.changeRinger(RingerMode.SILENT)
        advanceUntilIdle()
        assertEquals(listOf("2 0"), engine.lines())
    }

    @Test
    fun `brightness percent follows the slider curve`() {
        assertEquals(128, Brightness.toLevel(50.0, logarithmic = false))
        assertEquals(21, Brightness.toLevel(50.0, logarithmic = true))
        assertEquals(255, Brightness.toLevel(100.0, logarithmic = true))
        assertEquals(100.0, Brightness.toPercent(255, logarithmic = true), 0.5)
        for (level in listOf(1, 10, 21, 64, 128, 200, 255)) {
            assertEquals(level, Brightness.toLevel(Brightness.toPercent(level, true), true))
        }
    }

    @Test
    fun `screen brightness and screen off timeout`() = runTest {
        fakes.settings.values[SettingCategory.SYSTEM to "screen_brightness"] = "255"
        fakes.settings.values[SettingCategory.SYSTEM to "screen_brightness_mode"] = "0"
        fakes.settings.values[SettingCategory.SYSTEM to "screen_off_timeout"] = "30000"
        val engine = engineWith(fakes)
        engine.start(
            chain(
                decision(2, "settings.screen_brightness", "automatic" to fixed(false), "min" to fixed(90),
                    outputs = mapOf("currentBrightness" to "b", "currentAutomatic" to "a")),
                action(3, "settings.screen_brightness_set", "brightness" to fixed(50), "automatic" to fixed(true)),
                decision(4, "settings.screen_off_timeout", "max" to fixed(60), outputs = mapOf("timeout" to "t")),
                action(5, "settings.screen_off_timeout_set", "timeout" to fixed(120)),
                message = "{b} {a} {t}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("100 0 30"), engine.lines())
        assertEquals("128", fakes.settings.values[SettingCategory.SYSTEM to "screen_brightness"])
        assertEquals("1", fakes.settings.values[SettingCategory.SYSTEM to "screen_brightness_mode"])
        assertEquals("120000", fakes.settings.values[SettingCategory.SYSTEM to "screen_off_timeout"])
    }

    @Test
    fun `google drive upload, list, exists, download and delete`() = runTest {
        file("photos/sub").mkdirs()
        file("photos/a.jpg").writeText("A")
        file("photos/sub/b.jpg").writeText("B")
        file("note.txt").writeText("N")
        val engine = engineWith(fakes)
        engine.start(
            chain(
                action(2, "file.gdrive_upload", "localPath" to fixed("photos"), "remotePath" to fixed("Backup/photos"), "recursive" to fixed(true)),
                action(3, "file.gdrive_upload", "localPath" to fixed("*.txt"), "remotePath" to fixed("Backup")),
                action(4, "file.gdrive_list", "remotePath" to fixed("Backup"), "recursive" to fixed(true), outputs = mapOf("filenames" to "l")),
                decision(5, "file.gdrive_file_exists", "remotePath" to fixed("Backup/photos/sub/b.jpg"), outputs = mapOf("type" to "t", "size" to "s")),
                action(6, "file.gdrive_download", "remotePath" to fixed("Backup/photos"), "localPath" to fixed("restore"), "recursive" to fixed(true)),
                action(7, "file.gdrive_delete", "remotePath" to fixed("Backup/photos/*.jpg"), "trash" to fixed(true)),
                action(8, "file.gdrive_make_directory", "remotePath" to fixed("Backup/empty/deep")),
                message = "{jsonEncode(l)} {t} {s}",
            ),
        )
        advanceUntilIdle()
        assertEquals(emptyList<String>(), failures(engine))
        assertEquals(
            listOf(
                "[\"Backup/note.txt\",\"Backup/photos\",\"Backup/photos/a.jpg\",\"Backup/photos/sub\",\"Backup/photos/sub/b.jpg\"] 1 1",
            ),
            engine.lines(),
        )
        assertEquals("B", file("restore/sub/b.jpg").readText())
        assertEquals("A", file("restore/a.jpg").readText())
        assertEquals(
            listOf("Backup", "Backup/empty", "Backup/empty/deep", "Backup/note.txt", "Backup/photos", "Backup/photos/sub", "Backup/photos/sub/b.jpg"),
            fakes.drive.api.paths(),
        )
        assertTrue("trash a.jpg" in fakes.drive.api.calls)
    }

    @Test
    fun `google drive upload with update skips unchanged files`() = runTest {
        file("a.txt").writeText("new")
        file("a.txt").setLastModified(2_000_000L)
        val folder = fakes.drive.api.add("root", "Sync", folder = true)
        fakes.drive.api.add(folder.id, "a.txt", folder = false, content = "old", modified = 3_000_000L)
        val engine = engineWith(fakes)
        engine.start(chain(action(2, "file.gdrive_upload", "localPath" to fixed("a.txt"), "remotePath" to fixed("Sync"), "update" to fixed(true))))
        advanceUntilIdle()
        assertEquals("old", fakes.drive.api.content("Sync/a.txt"))
        engine.start(chain(action(2, "file.gdrive_upload", "localPath" to fixed("a.txt"), "remotePath" to fixed("Sync"))))
        advanceUntilIdle()
        assertEquals("new", fakes.drive.api.content("Sync/a.txt"))
    }

    @Test
    fun `google drive fails for an account that isn't connected`() = runTest {
        val engine = engineWith(fakes)
        engine.start(chain(decision(2, "file.gdrive_file_exists", "remotePath" to fixed("x"), "account" to fixed("other@example.com"))))
        advanceUntilIdle()
        assertTrue(failures(engine).single().contains("isn't connected"))
    }
}

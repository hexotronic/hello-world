package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** OneDrive blocks (the cloud drive blocks on Microsoft Graph) and Google Drive share (RESEARCH §51). */
@OptIn(ExperimentalCoroutinesApi::class)
class OneDriveBlocksTest {
    private val fakes = Fakes()

    @Test
    fun `onedrive blocks use the Microsoft accounts and trash by default`() = runTest {
        File(fakes.root, "a.txt").writeText("A")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.onedrive_make_directory", Port.OK to 3, params = mapOf("remotePath" to fixed("Backup/2026"))),
            block(3, "file.onedrive_upload", Port.OK to 4, params = mapOf("localPath" to fixed("a.txt"), "remotePath" to fixed("Backup/2026"))),
            block(4, "file.onedrive_file_exists", Port.YES to 5, Port.NO to 9, params = mapOf("remotePath" to fixed("Backup/2026/a.txt")),
                outputs = mapOf("type" to "t", "size" to "s")),
            block(5, "file.onedrive_list", Port.OK to 6, params = mapOf("remotePath" to fixed("Backup"), "recursive" to fixed(true)),
                outputs = mapOf("filenames" to "f")),
            block(6, "file.onedrive_delete", Port.OK to 7, params = mapOf("remotePath" to fixed("Backup"), "recursive" to fixed(true))),
            log(7, "{t} {s} {f}"),
            log(9, "missing"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("1 1 [\"Backup/2026\",\"Backup/2026/a.txt\"]"), engine.appended())
        assertEquals(listOf("mkdir Backup", "mkdir 2026", "upload a.txt", "trash Backup"), fakes.oneDrive.api.calls)
        assertTrue(fakes.drive.api.calls.isEmpty())
    }

    @Test
    fun `missing account names the provider`() = runTest {
        fakes.oneDrive.accounts = emptyList()
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "file.onedrive_list")))
        advanceUntilIdle()
        assertEquals(1, engine.appended().size)
    }

    @Test
    fun `google drive share gives the download url of a file`() = runTest {
        val folder = fakes.drive.api.add("root", "Docs", true)
        val file = fakes.drive.api.add(folder.id, "plan.pdf", false, "x")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.gdrive_share", Port.OK to 3, params = mapOf("remotePath" to fixed("Docs/plan.pdf")), outputs = mapOf("url" to "u")),
            log(3, "{u}", next = 4),
            block(4, "file.gdrive_share", params = mapOf("remotePath" to fixed("Docs"))),
        ))
        advanceUntilIdle()
        assertEquals(listOf("https://drive.example/${file.id}", "Google Drive: Docs is a folder, only files can be shared"), engine.appended())
        assertEquals(listOf(file.id), fakes.drive.api.shared)
    }

    @Test
    fun `graph error messages are read`() {
        assertEquals("Item not found", GraphDriveApi.errorMessage(GoogleHttp.Response(404, """{"error":{"code":"itemNotFound","message":"Item not found"}}""", emptyMap())))
        assertEquals("HTTP 500", GraphDriveApi.errorMessage(GoogleHttp.Response(500, "oops", emptyMap())))
        assertTrue(MicrosoftProvider.authorizationUrl("cid", "http://localhost:1234", "v".repeat(43), "s").contains("code_challenge_method=S256"))
    }
}

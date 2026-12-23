package app.flowpilot.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The folder button of path fields. */
class FolderPathsTest {
    private val music = File("/storage/emulated/0/Music")

    @Test
    fun `a typed file name stays, a folder is replaced`() {
        fun pick(text: String) = FolderPaths.pick(text, music, keepName = true)
        assertEquals("/storage/emulated/0/Music/", pick(""))
        assertEquals("/storage/emulated/0/Music/", pick("/storage/emulated/0/DCIM"))
        assertEquals("/storage/emulated/0/Music/song.wav", pick("song.wav"))
        assertEquals("/storage/emulated/0/Music/song.wav", pick("/storage/emulated/0/DCIM/song.wav"))
        // the slash belongs to the expression, not to the path
        assertEquals("/storage/emulated/0/Music/{a/b}.txt", pick("DCIM/{a/b}.txt"))
        assertEquals("/storage/emulated/0/Music", FolderPaths.pick("a/b.txt", music, keepName = false))
    }

    @Test
    fun `braces in folder names don't become expressions`() {
        assertEquals("/x/\\{a\\}", FolderPaths.pick("", File("/x/{a}"), keepName = false))
    }

    @Test
    fun `opens the folder of the present path`(@TempDir root: File) {
        val dcim = File(root, "DCIM").apply { mkdirs() }
        assertEquals(root, FolderPaths.initial("", root))
        assertEquals(dcim, FolderPaths.initial("DCIM/{now}.jpg", root))
        assertEquals(dcim, FolderPaths.initial(dcim.path + "/missing/a.jpg", root))
        assertEquals(root, FolderPaths.initial("/nowhere/a.jpg", root))
    }
}

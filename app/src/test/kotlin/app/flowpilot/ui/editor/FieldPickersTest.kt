package app.flowpilot.ui.editor

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.editor.BlockEditorDialog
import app.flowpilot.editor.FieldOption
import app.flowpilot.editor.LocalFieldOptions
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.DelayBlock
import app.flowpilot.model.Block
import app.flowpilot.model.ParamValue
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowCameraCharacteristics
import java.io.File

/** Buttons inside text fields of the block editor: camera list and folder chooser. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class FieldPickersTest {
    @get:Rule
    val compose = createComposeRule()

    private var saved: Block? = null

    private object Fields : BlockDefinition by DelayBlock {
        override val params = listOf(
            ParamSpec("camera", "Camera", ParamType.TEXT, picker = ParamPicker.CAMERA),
            ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER),
            ParamSpec("source", "Source file", ParamType.TEXT, picker = ParamPicker.FILE),
            ParamSpec("language", "Language", ParamType.TEXT, picker = ParamPicker.LANGUAGE),
            ParamSpec("flow", "Flow URI", ParamType.TEXT, picker = ParamPicker.FLOW),
            ParamSpec("mode", "Mode", ParamType.TEXT, suggestions = listOf("recovery", "bootloader")),
            ParamSpec("wifi", "Network name", ParamType.TEXT, picker = ParamPicker.WIFI),
            ParamSpec("mail", "To", ParamType.TEXT, picker = ParamPicker.EMAIL),
        )
    }

    private fun open(vararg params: Pair<String, ParamValue>) = compose.setContent {
        FlowPilotTheme {
            CompositionLocalProvider(LocalFieldOptions provides { if (it == ParamPicker.FLOW) listOf(FieldOption("My flow", "flowpilot://flow/a")) else emptyList() }) {
                BlockEditorDialog(Block(1, "x", params = params.toMap()), Fields, emptyList(), emptyList(), false, { saved = it }, {})
            }
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `camera is picked from a list`() {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(CameraManager::class.java)
        for ((id, facing) in listOf("0" to CameraCharacteristics.LENS_FACING_BACK, "1" to CameraCharacteristics.LENS_FACING_FRONT)) {
            val c = ShadowCameraCharacteristics.newCameraCharacteristics()
            shadowOf(c).set(CameraCharacteristics.LENS_FACING, facing)
            shadowOf(c).set(CameraCharacteristics.FLASH_INFO_AVAILABLE, id == "0")
            shadowOf(manager).addCamera(id, c)
        }
        open()
        compose.onNodeWithContentDescription("Choose Camera").performScrollTo().performClick()
        waitFor("Front camera")
        compose.onNodeWithText("Id 0 · flash").assertExists()
        captureScreenRoboImage("build/outputs/roborazzi/camera_picker.png")
        compose.onNodeWithText("Front camera").performClick()
        waitFor("Front camera") // now as the name below the field
        compose.onNodeWithText("Save").performClick()
        assertEquals(ParamValue.Fixed.text("1"), saved?.params?.get("camera"))
    }

    @Test
    fun `folder is picked and the file name stays`() {
        val root = File(ApplicationProvider.getApplicationContext<Context>().filesDir, "storage").apply { mkdirs() }
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(root.toPath())
        File(root, "Music/Rec").mkdirs()
        File(root, "DCIM").mkdirs()
        open("path" to ParamValue.Fixed.text("DCIM/a.jpg"))
        compose.onNodeWithContentDescription("Choose Destination path").performScrollTo().performClick()
        waitFor("No folders in here")
        compose.onNodeWithText("Parent folder").performClick()
        waitFor("Music")
        captureScreenRoboImage("build/outputs/roborazzi/folder_picker.png")
        compose.onNodeWithText("Music").performClick()
        waitFor("Rec")
        compose.onNodeWithText("Rec").performClick()
        compose.onNodeWithText("Select folder").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(ParamValue.Fixed.text(File(root, "Music/Rec/a.jpg").path), saved?.params?.get("path"))
    }

    private fun choose(field: String, entry: String) {
        compose.onNodeWithContentDescription("Choose $field").performScrollTo().performClick()
        waitFor(entry)
        compose.onAllNodesWithText(entry)[0].performClick()
        compose.waitForIdle()
    }

    @Test
    fun `lists fill their fields`() {
        open()
        choose("Flow URI", "My flow")
        compose.onNodeWithContentDescription("Choose Language").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size == 2 }
        // typing into a dialog's text field never gets idle under Robolectric, so scroll instead of searching
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("de-AT"))
        compose.onAllNodesWithText("German (Austria)")[0].performClick()
        captureScreenRoboImage("build/outputs/roborazzi/field_pickers.png")
        compose.onNodeWithContentDescription("Choose Mode").performScrollTo().performClick()
        waitFor("Mode…")
        val entries = compose.onAllNodesWithText("bootloader")
        entries[entries.fetchSemanticsNodes().size - 1].performClick()
        compose.onNodeWithContentDescription("Choose Network name").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No networks", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(ParamValue.Fixed.text("flowpilot://flow/a"), saved?.params?.get("flow"))
        assertEquals(ParamValue.Fixed.text("de-AT"), saved?.params?.get("language"))
        assertEquals(ParamValue.Fixed.text("bootloader"), saved?.params?.get("mode"))
    }

    @Test
    fun `a file is picked by tapping it`() {
        val root = File(ApplicationProvider.getApplicationContext<Context>().filesDir, "storage2").apply { mkdirs() }
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(root.toPath())
        File(root, "{a}.txt").writeText("x")
        open()
        choose("Source file", "{a}.txt")
        compose.onNodeWithText("Save").performClick()
        assertEquals(ParamValue.Fixed.text(root.path + "/\\{a\\}.txt"), saved?.params?.get("source"))
    }
}

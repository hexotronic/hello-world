package app.flowpilot.ui.editor

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.editor.BlockEditorDialog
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
        )
    }

    private fun open(vararg params: Pair<String, ParamValue>) = compose.setContent {
        FlowPilotTheme { BlockEditorDialog(Block(1, "x", params = params.toMap()), Fields, emptyList(), emptyList(), false, { saved = it }, {}) }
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
}

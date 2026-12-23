package app.flowpilot.ui.editor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.blocks.MotionGestureBlock
import app.flowpilot.blocks.SensorHost
import app.flowpilot.blocks.SensorKind
import app.flowpilot.blocks.SensorReading
import app.flowpilot.editor.BlockEditorDialog
import app.flowpilot.engine.MotionGesture
import app.flowpilot.model.Block
import app.flowpilot.model.ParamValue
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import kotlin.math.PI
import kotlin.math.sin

/** "Test" of a recorded gesture in the block editor of Motion gesture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class GestureTestSwitchTest {
    @get:Rule
    val compose = createComposeRule()

    private val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(SensorManager::class.java)
    private val sensor: Sensor = ShadowSensor.newInstance(Sensor.TYPE_LINEAR_ACCELERATION)
    private var saved: Block? = null

    @Before
    fun setUp() {
        shadowOf(manager).addSensor(sensor)
    }

    /** The editor listens to the sensor itself; the block's host isn't used. */
    private object NoReadings : SensorHost {
        override fun has(kind: SensorKind) = true
        override fun readings(kind: SensorKind, periodMicros: Int) = emptyFlow<SensorReading>()
        override suspend fun significantMotion() = awaitCancellation()
        override fun speeds(intervalMillis: Long) = emptyFlow<Float>()
        override fun screenOn() = true
        override fun power(kind: SensorKind): Double? = null
    }

    private fun shake(axis: Int, samples: Int = 40) = List(samples) { i ->
        FloatArray(3).also { it[axis] = 8f * sin(4 * PI * i / samples).toFloat() + if (i == 0) 8f else 0f }
    }

    private fun perform(gesture: List<FloatArray>) {
        val calm = List(30) { floatArrayOf(0.02f, 0.01f, 0f) }
        for (values in gesture + calm) {
            shadowOf(manager).sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(sensor).setValues(values).build())
        }
        compose.waitForIdle()
    }

    private fun open() {
        val block = Block(12, "sensor.motion_gesture", params = mapOf("gesture" to ParamValue.Fixed.text(MotionGesture(shake(0)).encode())))
        val definition = MotionGestureBlock(NoReadings)
        compose.setContent {
            FlowPilotTheme { BlockEditorDialog(block, definition, emptyList(), emptyList(), false, { saved = it }, {}) }
        }
    }

    @Test
    fun `test stays on, shows every attempt and the needed accuracy is saved`() {
        open()
        val switch = compose.onNodeWithContentDescription("Test")
        switch.performScrollTo().assertIsOff()
        assertTrue(shadowOf(manager).listeners.isEmpty())
        switch.performClick()
        compose.waitForIdle()
        assertEquals(1, shadowOf(manager).listeners.size)

        perform(shake(0))
        compose.onNodeWithText(" % – recognised", substring = true).assertExists()
        perform(shake(2))
        compose.onNodeWithText("not recognised", substring = true).assertExists()
        compose.onNodeWithText("1 of 2 recognised", substring = true).assertExists()
        switch.assertIsOn()

        compose.onNodeWithText("Needed: 55 %").assertExists()
        compose.onNodeWithContentDescription("More accurate").performScrollTo().performClick()
        compose.onNodeWithText("Needed: 60 %").assertExists()
        repeat(3) { compose.onNodeWithContentDescription("Less accurate").performClick() }
        compose.onNodeWithText("Needed: 45 %").assertExists()
        switch.assertIsOn()
        captureScreenRoboImage("build/outputs/roborazzi/block_editor_motion_gesture_test.png")

        compose.onNodeWithText("Save").performClick()
        assertEquals(ParamValue.Fixed.number(45), saved?.params?.get("accuracy"))
    }
}

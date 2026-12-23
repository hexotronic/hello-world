package app.flowpilot.ui.detail

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.settings.AppSettings
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The log on the flow page: 15 lines visible, the rest by scrolling, a switch and a clear button above. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class LogWindowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun line(i: Int) = "12-09 10:15:%02d.120 I 1@4: Line $i.".format(i % 60)
    private var state by mutableStateOf(
        FlowDetailState(
            DetailContent.Ready(Flow(id = "f", title = "Log", blocks = listOf(Block(1, "flow.flow_beginning")))),
            log = (1..40).map(::line), logBytes = 1500,
        ),
    )
    private var cleared = 0

    private fun shown() = (1..60).filter { i ->
        compose.onAllNodesWithText("Line $i.", substring = true).fetchSemanticsNodes().any { it.boundsInRoot.height > 5f }
    }

    @Test
    fun `shows the last 15 lines, scrolls, follows, switches off and clears`() {
        compose.setContent {
            FlowPilotTheme {
                FlowDetailScreen(
                    state, SnackbarHostState(), {}, {}, {}, onClearLog = { cleared++; state = state.copy(log = emptyList()) },
                    onEditFlowchart = {}, onSaveProperties = { _, _ -> }, onDuplicate = {}, onDelete = {}, showPrivileges = false,
                    onLogOn = { state = state.copy(logOn = it) },
                )
            }
        }
        compose.waitForIdle()
        assertEquals((26..40).toList(), shown())
        state = state.copy(log = state.log + line(41))
        compose.waitForIdle()
        assertEquals((27..41).toList(), shown())
        compose.onNode(isRoot()).captureRoboImage("build/outputs/roborazzi/flow_log_window.png")

        // scrolled up to read: new lines don't pull the view down
        compose.onNodeWithText("Line 34.", substring = true).performTouchInput { swipeDown(startY = 0f, endY = 400f, durationMillis = 800) }
        compose.waitForIdle()
        val reading = shown()
        assertTrue("$reading", reading.last() < 41)
        state = state.copy(log = state.log + line(42))
        compose.waitForIdle()
        assertEquals(reading, shown())

        compose.onNodeWithContentDescription("Write log").performClick()
        compose.onNodeWithText("Log is off", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear log").performClick()
        assertEquals(1, cleared)
        assertEquals(emptyList<Int>(), shown())
    }

    @Test
    fun `the switch is remembered per flow`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppSettings(context).setFlowLog("a", on = false)
        assertEquals(setOf("a"), AppSettings(context).state.value.logOffFlows)
        AppSettings(context).setFlowLog("a", on = true)
        assertEquals(emptySet<String>(), AppSettings(context).state.value.logOffFlows)
    }
}

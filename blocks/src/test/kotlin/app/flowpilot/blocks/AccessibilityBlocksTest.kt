package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Accessibility, key, gesture and screen lock blocks of the Interface category (RESEARCH §32). */
@OptIn(ExperimentalCoroutinesApi::class)
class AccessibilityBlocksTest {
    private val fakes = Fakes()
    private val ui get() = fakes.a11yUi

    private val send = UiNode("android.widget.Button", mapOf("text" to "Send", "clickable" to "true"))
    private val field = UiNode("android.widget.EditText", mapOf("text" to "Hi", "focused" to "true"))
    private val screen = UiSnapshot.of(UiNode("android.widget.FrameLayout", children = listOf(field, send)))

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
        message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, yes: String = "yes", no: String = "no") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, yes), log(4, no),
    )

    @Test
    fun `registry has the 15 blocks with Automate names and ports`() {
        val blocks = AndroidBlocks.accessibility(fakes.a11y)
        assertEquals(
            listOf(
                "Accessibility button", "Device lock", "Fingerprint gesture", "Fullscreen", "Inspect layout",
                "Inspect text edit", "Interact", "Interact touch", "Key pressed", "Key send", "Key send characters",
                "Screen lock set state", "Software keyboard visible?", "Split-screen mode enabled?", "Toast posted",
            ),
            blocks.map { it.displayName },
        )
        assertTrue(blocks.all { it.category == BlockCategory.INTERFACE })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        val byName = blocks.associateBy { it.displayName }
        assertEquals(listOf(Port.YES, Port.UP), byName.getValue("Key pressed").ports)
        assertEquals(BlockKind.SPECIAL, byName.getValue("Key send").kind)
        assertEquals(listOf(Port.OK, Port.NO), byName.getValue("Key send characters").ports)
    }

    @Test
    fun `interact clicks the element the xpath selects`() = runTest {
        ui.snapshotValue = screen
        val engine = run(
            decision(
                "interface.interact",
                mapOf("action" to fixed("click"), "xpath" to fixed("//*[@android:text='Send']"), "package" to fixed("org.example")),
                outputs = mapOf("content" to "c"), yes = "yes {c}",
            ),
        )
        assertEquals(listOf("yes Send"), engine.appended())
        assertEquals(send, ui.performed.single().first)
        assertEquals(NodeAction.CLICK, ui.performed.single().second)
        assertEquals("org.example", ui.snapshotCalls.single().second)
    }

    @Test
    fun `interact inspects the focused element by default and says NO without a match`() = runTest {
        ui.snapshotValue = screen
        assertEquals(listOf("yes Hi"), run(decision("interface.interact", outputs = mapOf("content" to "c"), yes = "yes {c}")).appended())
        assertTrue(ui.performed.isEmpty())
        assertEquals(listOf("no"), run(decision("interface.interact", mapOf("xpath" to fixed("//android.widget.Switch")))).appended())
        ui.snapshotValue = null
        assertEquals(listOf("no"), run(decision("interface.interact")).appended())
    }

    @Test
    fun `interact hands ArgX to set text and reports a failed action as NO`() = runTest {
        ui.snapshotValue = screen
        ui.performResult = false
        val engine = run(decision("interface.interact", mapOf("action" to fixed("set_text"), "argX" to fixed("Bye"))))
        assertEquals(listOf("no"), engine.appended())
        assertEquals(Value.Text("Bye"), ui.performed.single().third.first)
    }

    @Test
    fun `global actions ignore the xpath`() = runTest {
        assertEquals(listOf("yes"), run(decision("interface.interact", mapOf("action" to fixed("back")))).appended())
        assertEquals(listOf(GlobalAction.BACK), ui.globals)
        assertTrue(ui.snapshotCalls.isEmpty())
    }

    @Test
    fun `interact waits until the element appeared`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("interface.interact", mapOf("xpath" to fixed("//*[@android:text='Send']")), proceed = "when_appeared"))
        runCurrent()
        ui.layout.emit(Unit) // nothing on screen yet
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        ui.snapshotValue = screen
        ui.layout.emit(Unit)
        runCurrent()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `missing accessibility service fails the block`() = runTest {
        ui.access = false
        val engine = run(decision("interface.interact"))
        assertTrue(failures(engine).single().contains("accessibility service"))
    }

    @Test
    fun `inspect layout returns the result type`() = runTest {
        ui.snapshotValue = screen
        val count = run(
            decision("interface.inspect_layout", mapOf("xpath" to fixed("count(//*)"), "resultType" to fixed("number")),
                outputs = mapOf("result" to "r"), yes = "{r}"),
        )
        assertEquals(listOf("3"), count.appended())
        val none = run(decision("interface.inspect_layout", mapOf("xpath" to fixed("//android.widget.Switch"))))
        assertEquals(listOf("no"), none.appended())
        val whole = run(decision("interface.inspect_layout", outputs = mapOf("result" to "r"), yes = "{r}"))
        assertTrue(whole.appended().single().startsWith("<android.widget.FrameLayout"))
    }

    @Test
    fun `inspect text edit filters by input type`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            action("interface.inspect_text_edit", mapOf("inputTypes" to expr("[\"email\"]")),
                outputs = mapOf("after" to "a", "inputType" to "t", "package" to "p"), message = "{a} {t} {p}"),
        )
        runCurrent()
        ui.edits.emit(TextEdit("org.example", null, "1234", 4, 4, null, 0x2))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        ui.edits.emit(TextEdit("org.example", "a@", "a@b", 3, 3, 100, 0x21))
        runCurrent()
        assertEquals(listOf("a@b email org.example"), engine.appended())
    }

    @Test
    fun `text field kinds include their sub kinds`() {
        assertTrue(TextFieldKind.TEXT.matches(0x21))
        assertTrue(TextFieldKind.EMAIL.matches(0x21))
        assertFalse(TextFieldKind.NUMBER.matches(0x21))
        assertTrue(TextFieldKind.PASSWORD.matches(0x12))
        assertEquals(TextFieldKind.DECIMAL_NUMBER, TextFieldKind.of(0x2002))
        assertEquals(TextFieldKind.MULTILINE, TextFieldKind.of(0x20001))
        assertEquals(null, TextFieldKind.of(0))
    }

    @Test
    fun `interact touch builds the gesture and checks coordinates`() = runTest {
        val engine = run(
            decision("interface.interact_touch",
                mapOf("gesture" to fixed("swipe"), "x0" to fixed(10), "y0" to fixed(80), "x1" to fixed(10), "y1" to fixed(20))),
        )
        assertEquals(listOf("yes"), engine.appended())
        assertEquals(TouchKind.SWIPE, ui.gestures.single().kind)
        val bad = run(decision("interface.interact_touch", mapOf("x0" to fixed(120))))
        assertTrue(failures(bad).single().contains("X0"))
        ui.gestureResult = false
        assertEquals(listOf("no"), run(decision("interface.interact_touch")).appended())
    }

    @Test
    fun `gesture strokes follow speed and kind`() {
        // 1000 px wide, density 2: a 60 % swipe is 600 px = 300 dp, at 1000 dp/s 300 ms
        val swipe = TouchGesture(TouchKind.SWIPE, 20.0, 50.0, 80.0, 50.0, null, 0).strokes(1000, 2000, 2.0)
        assertEquals(1, swipe.size)
        assertEquals(300L, swipe[0].durationMillis)
        assertEquals(200f to 1000f, swipe[0].points.first())
        val double = TouchGesture(TouchKind.DOUBLE_CLICK, 50.0, 50.0, 50.0, 50.0, null, 0).strokes(1000, 2000, 2.0)
        assertEquals(listOf(0L, 150L), double.map { it.startMillis })
        val zoom = TouchGesture(TouchKind.ZOOM_IN, 40.0, 50.0, 60.0, 50.0, null, 0).strokes(1000, 2000, 2.0)
        assertEquals(2, zoom.size)
        assertEquals(500f to 1000f, zoom[0].points.first())
        // 100 px = 50 dp at 250 dp/s
        assertEquals(200L, zoom[0].durationMillis)
    }

    @Test
    fun `key pressed proceeds through YES on down and UP on release`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.key_pressed", Port.YES to 3, Port.UP to 4,
                params = mapOf("keyCodes" to expr("[24, 25]"), "consume" to fixed(true)), outputs = mapOf("keyCode" to "k")),
            log(3, "down {k}"), log(4, "up {k}"),
        )
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        ui.keys.emit(KeyPress(true, 26, 0, 0, null, null)) // power: not awaited
        ui.keys.emit(KeyPress(false, 25, 0, 0, null, null))
        runCurrent()
        assertEquals(listOf("up 25"), engine.appended())
        assertEquals(setOf(24, 25), ui.keyFilters.single().keyCodes)
        assertTrue(ui.keyFilters.single().consume)
    }

    @Test
    fun `key filter needs all modifiers`() {
        val filter = KeyFilter(emptySet(), 0x1000, 0, false)
        assertTrue(filter.matches(KeyPress(true, 29, 0x3000, 0, null, null)))
        assertFalse(filter.matches(KeyPress(true, 29, 0x1, 0, null, null)))
        assertEquals(setOf(66), keyCodes(Value.of(66), "Key codes"))
    }

    @Test
    fun `key send and characters go through OK or NO`() = runTest {
        val keyFlow = testFlow(
            begin(1, 2),
            block(2, "interface.key_send", Port.OK to 3, Port.NO to 4,
                params = mapOf("keyCode" to fixed(66), "modifiers" to expr("[\"shift\"]"))),
            log(3, "ok"), log(4, "no"),
        )
        assertEquals(listOf("ok"), run(keyFlow).appended())
        assertEquals(Triple(KeySendAction.DOWN_UP, 66, 1), ui.sentKeys.single())
        val chars = testFlow(
            begin(1, 2),
            block(2, "interface.key_send_characters", Port.OK to 3, Port.NO to 4, params = mapOf("characters" to fixed("Hello"))),
            log(3, "ok"), log(4, "no"),
        )
        assertEquals(listOf("ok"), run(chars).appended())
        assertEquals(listOf("Hello"), ui.sentTexts)
        ui.inputFocused = false
        assertEquals(listOf("no"), run(chars).appended())
    }

    @Test
    fun `toast posted matches package and message`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            action("interface.toast_posted", mapOf("message" to fixed("Saved*")), outputs = mapOf("package" to "p", "message" to "m"),
                message = "{p}: {m}"),
        )
        runCurrent()
        ui.toastFlow.emit(PostedToast("org.example", "Deleted"))
        ui.toastFlow.emit(PostedToast("org.example", "Saved to gallery"))
        runCurrent()
        assertEquals(listOf("org.example: Saved to gallery"), engine.appended())
    }

    @Test
    fun `window states answer immediately or when changed`() = runTest {
        ui.keyboard = true
        assertEquals(listOf("yes"), run(decision("interface.software_keyboard_visible")).appended())
        assertEquals(listOf("no"), run(decision("interface.split_screen_mode_enabled")).appended())
        val engine = engineWith(fakes)
        engine.start(decision("interface.split_screen_mode_enabled", proceed = "when_changed"))
        runCurrent()
        ui.windows.emit(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        ui.split = true
        ui.windows.emit(Unit)
        runCurrent()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `fingerprint gesture and accessibility button await their event`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            action("interface.fingerprint_gesture", mapOf("gestures" to expr("[\"swipe_down\"]")), outputs = mapOf("gesture" to "g"),
                message = "{g}"),
        )
        runCurrent()
        ui.fingerprint.emit(FingerprintGesture.SWIPE_UP)
        ui.fingerprint.emit(FingerprintGesture.SWIPE_DOWN)
        runCurrent()
        assertEquals(listOf("8"), engine.appended())

        val button = engineWith(fakes)
        button.start(action("interface.accessibility_button"))
        runCurrent()
        ui.button.emit(1)
        runCurrent()
        assertEquals(emptyList<String>(), button.appended())
        ui.button.emit(0)
        runCurrent()
        assertEquals(listOf("done"), button.appended())
    }

    @Test
    fun `fullscreen reports activation and deactivation`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("interface.fullscreen", mapOf("visibility" to fixed("status_bar"))))
        runCurrent()
        fakes.bars.states.emit(BarState(true, false)) // only the navigation bar hid
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.bars.states.emit(BarState(false, false))
        runCurrent()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `device lock needs the device admin`() = runTest {
        assertEquals(listOf("done"), run(action("interface.device_lock")).appended())
        assertEquals(1, fakes.lock.locked)
        fakes.lock.admin = false
        assertTrue(failures(run(action("interface.device_lock"))).single().contains("administrator"))
    }

    @Test
    fun `screen lock stays disabled until the fiber stops`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "interface.screen_lock_set_state", Port.OK to 3, params = mapOf("enabled" to fixed(false))),
                block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(10))),
                log(4, "done"),
            ),
        )
        runCurrent()
        assertEquals(1, fakes.lock.disabled.size)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
        assertTrue(fakes.lock.disabled.isEmpty())
    }
}

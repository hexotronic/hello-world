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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Settings blocks of 0.25.0: Do Not Disturb, ringtones, input methods, language, wallpaper, profiles (RESEARCH §33). */
@OptIn(ExperimentalCoroutinesApi::class)
class SystemSettingsBlocksTest {
    private val fakes = Fakes()
    private val sys get() = fakes.systemSettings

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
        message: String = "done", proceed: String? = null) =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs, proceed = proceed), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, yes: String = "yes", no: String = "no") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, yes), log(4, no),
    )

    @Test
    fun `registry has the 16 blocks with Automate names`() {
        val blocks = AndroidBlocks.systemSettings(fakes.hosts, fakes.sys, fakes.contentHosts)
        assertEquals(
            listOf(
                "CyanogenMod profile?", "CyanogenMod profile set", "Input method pick?", "Input method set", "Interruptions?",
                "Interruptions set", "Notification policy get", "Notification policy set", "Ringtone get", "Ringtone set",
                "System language get", "System language set", "System property get", "Wallpaper colors get",
                "Wallpaper image set", "Wallpaper live set",
            ),
            blocks.map { it.displayName },
        )
        assertTrue(blocks.all { it.category == BlockCategory.SETTINGS })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        assertEquals(
            setOf("CyanogenMod profile?", "Input method pick?", "Interruptions?"),
            blocks.filter { it.kind == BlockKind.DECISION }.map { it.displayName }.toSet(),
        )
    }

    // ------------------------------------------------------------ policy model

    @Test
    fun `policy fields read and write choice ids`() {
        val policy = NotificationPolicy(categories = 8 or 4 or 256, callSenders = 2, messageSenders = 1, conversationSenders = 2, suppressedEffects = 0)
        assertEquals("starred", PolicyField.CALLS.read(policy))
        assertEquals("contacts", PolicyField.MESSAGES.read(policy))
        assertEquals("important", PolicyField.CONVERSATIONS.read(policy))
        assertEquals("deny", PolicyField.ALARMS.read(policy))
        val changed = PolicyField.CALLS.write(policy, "none")!!
        assertEquals("none", PolicyField.CALLS.read(changed))
        assertEquals(0, changed.categories and 8)
        assertEquals("any", PolicyField.CALLS.read(PolicyField.CALLS.write(changed, "any")!!))
        assertEquals("allow", PolicyField.MEDIA.read(PolicyField.MEDIA.write(policy, "allow")!!))
        assertNull(PolicyField.MEDIA.write(policy, "starred"))
        for (field in PolicyField.entries) {
            for ((id, _) in field.kind.choices) assertEquals(id, field.read(field.write(policy, id)!!), "${field.id} $id")
        }
    }

    // ------------------------------------------------------------ Do Not Disturb

    @Test
    fun `interruptions checks the chosen settings and outputs the filter number`() = runTest {
        sys.filter = 2
        val yes = run(decision("settings.interruptions", mapOf("interruptions" to expr("[\"priority\", \"none\"]")),
            outputs = mapOf("current" to "c"), yes = "yes {c}"))
        assertEquals(listOf("yes 2"), yes.appended())
        assertEquals(listOf("no"), run(decision("settings.interruptions", mapOf("interruptions" to expr("[\"alarms\"]")))).appended())
        assertEquals(listOf("yes 2"), run(decision("settings.interruptions", outputs = mapOf("current" to "c"), yes = "yes {c}")).appended())
    }

    @Test
    fun `interruptions when changed waits for the change into the chosen setting`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("settings.interruptions", mapOf("interruptions" to expr("[\"none\"]")), proceed = "when_changed"))
        runCurrent()
        sys.filter = 2
        sys.filterChanges.emit(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        sys.filter = 3
        sys.filterChanges.emit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `interruptions set requests the filter and fails without access`() = runTest {
        run(action("settings.interruptions_set", mapOf("interruptions" to fixed("alarms"))))
        assertEquals(4, sys.filter)
        run(action("settings.interruptions_set"))
        assertEquals(1, sys.filter)
        sys.policyAccess = false
        val engine = run(action("settings.interruptions_set", mapOf("interruptions" to fixed("none"))))
        assertTrue(failures(engine).single().contains("Do Not Disturb"))
    }

    @Test
    fun `notification policy get outputs every field and the blocked effects`() = runTest {
        val engine = run(
            action(
                "settings.notification_policy_get",
                outputs = mapOf("calls" to "c", "messages" to "m", "repeatCallers" to "r", "conversations" to "v", "alarms" to "a", "blocked" to "b"),
                message = "{c} {m} {r} {v} {a} {b}",
            ),
        )
        assertEquals(listOf("contacts none allow none deny 12"), engine.appended())
    }

    @Test
    fun `notification policy set changes only the given fields`() = runTest {
        run(
            action(
                "settings.notification_policy_set",
                mapOf("calls" to fixed("starred"), "alarms" to fixed("allow"), "repeatCallers" to fixed("deny"),
                    "blocked" to expr("[\"peek\", \"badge\"]")),
            ),
        )
        val policy = sys.policy
        assertEquals("starred", PolicyField.CALLS.read(policy))
        assertEquals("allow", PolicyField.ALARMS.read(policy))
        assertEquals("deny", PolicyField.REPEAT_CALLERS.read(policy))
        assertEquals("none", PolicyField.MESSAGES.read(policy))
        assertEquals(16 or 64, policy.suppressedEffects)
        val before = sys.policy
        run(action("settings.notification_policy_set"))
        assertEquals(before, sys.policy)
        val bad = run(action("settings.notification_policy_set", mapOf("media" to fixed("starred"))))
        assertTrue(failures(bad).single().contains("Media"))
    }

    @Test
    fun `notification policy get when changed waits for a modification`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("settings.notification_policy_get", proceed = "when_changed", outputs = mapOf("calls" to "c"), message = "{c}"))
        runCurrent()
        sys.policyUpdates.emit(Unit) // nothing changed
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        sys.policy = PolicyField.CALLS.write(sys.policy, "any")!!
        sys.policyUpdates.emit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("any"), engine.appended())
    }

    // ------------------------------------------------------------ Ringtones

    @Test
    fun `ringtone set and get use the chosen type`() = runTest {
        run(action("settings.ringtone_set", mapOf("type" to fixed("alarm"), "uri" to fixed("content://media/internal/audio/media/7"))))
        assertEquals("content://media/internal/audio/media/7", sys.ringtones[4])
        val engine = run(action("settings.ringtone_get", mapOf("type" to fixed("alarm")), outputs = mapOf("uri" to "u"), message = "{u}"))
        assertEquals(listOf("content://media/internal/audio/media/7"), engine.appended())
        run(action("settings.ringtone_set"))
        assertTrue(sys.ringtones.containsKey(1) && sys.ringtones[1] == null)
        val silent = run(action("settings.ringtone_get", mapOf("type" to fixed("notification")), outputs = mapOf("uri" to "u"), message = "{u = null}"))
        assertEquals(listOf("1"), silent.appended())
    }

    // ------------------------------------------------------------ Input methods

    @Test
    fun `input method pick offers the subtypes and outputs id and subtype`() = runTest {
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Arr(arrayListOf(Value.Text("com.example.kbd/.Ime"), Value.of(22)))))
        val engine = run(decision("settings.input_method_pick", outputs = mapOf("inputMethod" to "i", "subtype" to "s"), yes = "{i} {s}"))
        assertEquals(listOf("com.example.kbd/.Ime 22"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("Example keyboard – English (US)", "Example keyboard – German", "Voice input"), request.items.map { it.title })
        assertEquals(true to true, sys.lastMethodQuery)
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no"), run(decision("settings.input_method_pick", mapOf("subtypes" to fixed(false)))).appended())
        assertEquals(true to false, sys.lastMethodQuery)
    }

    @Test
    fun `input method set runs ime through the privileged service`() = runTest {
        run(action("settings.input_method_set", mapOf("inputMethod" to fixed("com.example.kbd/.Ime"), "subtype" to fixed(22), "enable" to fixed(true))))
        assertEquals(
            listOf(
                listOf("ime", "enable", "com.example.kbd/.Ime"),
                listOf("ime", "set", "com.example.kbd/.Ime"),
                listOf("settings", "put", "secure", "selected_input_method_subtype", "22"),
            ),
            fakes.privileged.commands.map { it.first },
        )
        val bad = run(action("settings.input_method_set", mapOf("inputMethod" to fixed("x; rm -rf /"))))
        assertTrue(failures(bad).single().contains("no input method id"))
        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val off = run(action("settings.input_method_set", mapOf("inputMethod" to fixed("com.example.kbd/.Ime"))))
        assertTrue(failures(off).single().contains("Privileged service not running: start it"))
    }

    // ------------------------------------------------------------ Language, properties

    @Test
    fun `system language get and set`() = runTest {
        assertEquals(listOf("en-US"), run(action("settings.system_language_get", outputs = mapOf("language" to "l"), message = "{l}")).appended())
        run(action("settings.system_language_set", mapOf("language" to fixed("de-DE, en-US"))))
        assertEquals(listOf("SET_LOCALES de-DE,en-US 0"), fakes.privileged.systemCalls)
        run(action("settings.system_language_set"))
        assertEquals(1, fakes.privileged.systemCalls.size)
    }

    @Test
    fun `system language get when changed waits for another language`() = runTest {
        val engine = engineWith(fakes)
        engine.start(action("settings.system_language_get", proceed = "when_changed", outputs = mapOf("language" to "l"), message = "{l}"))
        runCurrent()
        sys.langChanges.emit(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        sys.lang = "fr-FR"
        sys.langChanges.emit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("fr-FR"), engine.appended())
    }

    @Test
    fun `system property get reads the value and checks the name`() = runTest {
        sys.properties["ro.product.model"] = "Pixel"
        assertEquals(listOf("Pixel"), run(action("settings.system_property_get", mapOf("name" to fixed("ro.product.model")), mapOf("value" to "v"), "{v}")).appended())
        assertEquals(listOf("1"), run(action("settings.system_property_get", mapOf("name" to fixed("ro.unset")), mapOf("value" to "v"), "{v = null}")).appended())
        val bad = run(action("settings.system_property_get", mapOf("name" to fixed("a b"))))
        assertTrue(failures(bad).single().contains("no property name"))
    }

    // ------------------------------------------------------------ Wallpaper

    @Test
    fun `wallpaper colors get outputs model and components`() = runTest {
        val engine = run(
            action(
                "settings.wallpaper_colors_get",
                outputs = mapOf("model" to "m", "primary" to "p", "secondary" to "s", "tertiary" to "t"),
                message = "{m} {p[0]} {p[1]} {#p} {#s} {t = null}",
            ),
        )
        assertEquals(listOf("RGB 0.5 0.25 3 3 1"), engine.appended())
    }

    @Test
    fun `wallpaper image set clears, passes uris and resolves paths`() = runTest {
        run(action("settings.wallpaper_image_set"))
        run(action("settings.wallpaper_image_set", mapOf("image" to fixed("content://media/external/images/media/3"), "which" to fixed("lock"))))
        run(action("settings.wallpaper_image_set", mapOf("image" to fixed("Pictures/a.png"))))
        assertEquals(
            listOf("clear system", "content://media/external/images/media/3 lock", File(fakes.root, "Pictures/a.png").path + " system"),
            sys.wallpaperCalls,
        )
    }

    @Test
    fun `wallpaper live set sends the component through the privileged service`() = runTest {
        run(action("settings.wallpaper_live_set", mapOf("package" to fixed("org.example.live"), "serviceClass" to fixed(".Waves"), "which" to fixed("lock"))))
        assertEquals(listOf("SET_LIVE_WALLPAPER org.example.live/org.example.live.Waves 2"), fakes.privileged.systemCalls)
        val missing = run(action("settings.wallpaper_live_set", mapOf("package" to fixed("org.example.live"))))
        assertTrue(failures(missing).single().contains("Service class"))
    }

    // ------------------------------------------------------------ Profiles

    @Test
    fun `cyanogenmod profile checks the active profile`() = runTest {
        val uuid = sys.profile!!.uuid
        val yes = run(decision("settings.cm_profile", mapOf("uuid" to fixed(uuid.uppercase())), outputs = mapOf("name" to "n"), yes = "yes {n}"))
        assertEquals(listOf("yes Default"), yes.appended())
        assertEquals(listOf("no"), run(decision("settings.cm_profile", mapOf("uuid" to fixed("00000000-0000-0000-0000-000000000001")))).appended())
    }

    @Test
    fun `cyanogenmod profile set activates and fails where unsupported`() = runTest {
        val other = "11111111-2222-3333-4444-555555555555"
        val engine = engineWith(fakes)
        engine.start(decision("settings.cm_profile", mapOf("uuid" to fixed(other)), proceed = "when_changed"))
        runCurrent()
        run(action("settings.cm_profile_set", mapOf("uuid" to fixed(other))))
        advanceUntilIdle()
        assertEquals(other, sys.profile!!.uuid)
        assertEquals(listOf("yes"), engine.appended())
        val bad = run(action("settings.cm_profile_set", mapOf("uuid" to fixed("nope"))))
        assertTrue(failures(bad).single().contains("no UUID"))
        sys.profilesSupported = false
        val unsupported = run(decision("settings.cm_profile"))
        assertTrue(failures(unsupported).single().contains("aren't supported"))
    }
}

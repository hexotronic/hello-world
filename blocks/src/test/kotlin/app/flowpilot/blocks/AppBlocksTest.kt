package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Apps category: intents, broadcasts, app state and app operations (RESEARCH §24). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppBlocksTest {
    private val fakes = Fakes()
    private val apps get() = fakes.apps

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun choices(vararg ids: String) = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive(it) }))

    private fun action(type: String, params: Map<String, ParamValue>) =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params), log(3, "done"))

    /** Decision [type]: YES → "yes {v}", NO → "no {v}"; [outputs] maps output ids to variables. */
    private fun decision(
        type: String,
        params: Map<String, ParamValue> = emptyMap(),
        outputs: Map<String, String> = emptyMap(),
        proceed: String? = null,
        message: String = "{v}",
    ) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes $message"),
        log(4, "no $message"),
    )

    @Test
    fun `registry has the Apps blocks with Automate names`() {
        val blocks = AndroidBlocks.apps(fakes.hosts, apps, fakes.shells)
        assertEquals(24, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.APPS })
        assertEquals(
            setOf(
                "App start", "App decision?", "Service start", "Broadcast send", "Broadcast decision?", "Broadcast receive",
                "Resolve activity?", "Resolve receiver?", "Resolve service?", "Preferred activity?", "App installed?",
                "App foreground?", "App kill", "App kill background", "App list", "App pick?", "App usage",
                "App clear cache", "AppOp mode?", "AppOp mode set", "App start voice", "App shortcut install?",
                "App shortcut update?", "App shortcut start",
            ),
            blocks.map { it.displayName }.toSet(),
        )
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        assertEquals(42, registry.byCategory()[BlockCategory.APPS]!!.size)
    }

    @Test
    fun `extras keep their conversion types and guess the rest`() {
        val dict = Value.Dict()
        dict.entries["n"] = Value.of(3)
        dict.entries["big"] = Value.of(5_000_000_000.0)
        dict.entries["f"] = Value.of(1.5)
        dict.entries["t"] = Value.Text("hi")
        dict.entries["list"] = Value.arrayOf(Value.Text("a"), Value.Text("b"))
        dict.entries["ints"] = Value.arrayOf(Value.of(1), Value.of(2))
        dict.entries["link"] = Value.Text("https://example.org")
        dict.convTypes["link"] = "Uri"
        dict.entries["flag"] = Value.of(1)
        dict.convTypes["flag"] = "Boolean"
        dict.entries["c"] = Value.Text("com.example/.Main")
        dict.convTypes["c"] = "ComponentName"
        dict.entries["r"] = Value.arrayOf(Value.of(0), Value.of(0), Value.of(800), Value.of(600))
        dict.convTypes["r"] = "Rect"
        dict.entries["ids"] = Value.arrayOf(Value.of(7), Value.Null)
        dict.convTypes["ids"] = "LongArray"
        val sub = Value.Dict()
        sub.entries["x"] = Value.of(1)
        dict.entries["b"] = sub

        val extras = ExtrasCodec.encode(dict)
        assertEquals(Extra(ExtraType.INT, 3L), extras["n"])
        assertEquals(ExtraType.LONG, extras["big"]!!.type)
        assertEquals(Extra(ExtraType.DOUBLE, 1.5), extras["f"])
        assertEquals(Extra(ExtraType.STRING, "hi"), extras["t"])
        assertEquals(Extra(ExtraType.STRING_ARRAY, listOf("a", "b")), extras["list"])
        assertEquals(Extra(ExtraType.INT_ARRAY, listOf(1L, 2L)), extras["ints"])
        assertEquals(Extra(ExtraType.URI, "https://example.org"), extras["link"])
        assertEquals(Extra(ExtraType.BOOLEAN, true), extras["flag"])
        assertEquals(Extra(ExtraType.COMPONENT_NAME, "com.example" to "com.example.Main"), extras["c"])
        assertArrayEquals(intArrayOf(0, 0, 800, 600), extras["r"]!!.value as IntArray)
        assertEquals(Extra(ExtraType.LONG_ARRAY, listOf(7L, null)), extras["ids"])
        assertEquals(Extra(ExtraType.BUNDLE, mapOf("x" to Extra(ExtraType.INT, 1L))), extras["b"])
    }

    @Test
    fun `extras fail clearly for unknown types and bad values`() {
        val unknown = Value.Dict().apply {
            entries["a"] = Value.of(1)
            convTypes["a"] = "Integer"
        }
        assertTrue(assertThrows<BlockFailure> { ExtrasCodec.encode(unknown) }.message!!.contains("Unknown conversion type 'Integer'"))
        val rect = Value.Dict().apply {
            entries["r"] = Value.arrayOf(Value.of(1))
            convTypes["r"] = "Rect"
        }
        assertTrue(assertThrows<BlockFailure> { ExtrasCodec.encode(rect) }.message!!.contains("can't convert"))
        val intent = ExtrasCodec.intent(Value.Dict().apply {
            entries["package"] = Value.Text("com.example")
            entries["action"] = Value.Text("go")
            entries["categories"] = Value.arrayOf(Value.Text("c1"))
        })
        assertEquals(IntentSpec(packageName = "com.example", action = "go", categories = listOf("c1")), intent)
    }

    @Test
    fun `App start starts the described activity`() = runTest {
        val engine = run(action("apps.app_start", mapOf(
            "action" to fixed("android.intent.action.SEND"),
            "mimeType" to fixed("text/plain"),
            "category" to expr("[\"c1\", \"c2\"]"),
            "extras" to expr("{\"android.intent.extra.TEXT\" as CharSequence: \"Hi\", \"count\" as Int: 3}"),
            "flags" to choices("clear_top", "grant_read_uri"),
            "chooser" to fixed(true),
        )))
        assertEquals(listOf("done"), engine.appended())
        assertEquals(
            listOf("activity android.intent.action.SEND text/plain c1,c2 android.intent.extra.TEXT:CharSequence=Hi,count:Int=3 clear_top|grant_read_uri chooser"),
            apps.started,
        )
    }

    @Test
    fun `App start with only a package starts the app like the launcher`() = runTest {
        val engine = run(action("apps.app_start", mapOf(
            "package" to fixed("com.example"),
            "launchOptions" to expr("{\"android.activity.launchDisplayId\" as Int: 1}"),
        )))
        assertEquals(listOf("done"), engine.appended())
        assertEquals(listOf("activity com.example options=[android.activity.launchDisplayId]"), apps.started)
        assertTrue(IntentSpec(packageName = "com.example").launcherOnly)

        val empty = run(action("apps.app_start", emptyMap()))
        assertTrue(failures(empty).single().contains("Give at least a package"))
        val noPackage = run(action("apps.app_start", mapOf("class" to fixed(".Main"))))
        assertTrue(failures(noPackage).single().contains("must be set with a class"))
    }

    @Test
    fun `Pick activity fills package and class`() {
        apps.launcher = listOf(ComponentEntry("b.app", "b.app.Main", "Beta"), ComponentEntry("a.app", "a.app.Start", "Alpha"))
        val picker = AppStartBlock(apps).argumentPicker
        val options = picker.options()
        assertEquals(listOf("Alpha", "Beta"), options.map { it.label })
        assertEquals(mapOf("package" to Value.Text("a.app"), "class" to Value.Text("a.app.Start")), options[0].values)
        apps.launcher = emptyList()
        assertThrows<BlockFailure> { picker.options() }
    }

    @Test
    fun `App decision starts the activity for a result`() = runTest {
        fakes.dialogs.answers += DialogResult.ActivityResult(-1, "content://contacts/1", Value.dictOf("k" to Value.Text("v")))
        val flow = decision(
            "apps.app_decision",
            mapOf("action" to fixed("android.intent.action.PICK"), "dataUri" to fixed("content://contacts")),
            mapOf("resultUri" to "v", "resultExtras" to "x"),
            message = "{v} {x[\"k\"]}",
        )
        assertEquals(listOf("yes content://contacts/1 v"), run(flow).appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.ActivityStart
        assertEquals(IntentSpec(action = "android.intent.action.PICK", dataUri = "content://contacts"), request.intent)

        fakes.dialogs.answers += DialogResult.ActivityResult(0, null, null)
        assertEquals(listOf("no  "), run(flow).appended())
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no  "), run(flow).appended())
    }

    @Test
    fun `Service start and Broadcast send hand the intent to Android`() = runTest {
        run(action("apps.service_start", mapOf("package" to fixed("com.example"), "class" to fixed(".Sync"), "foreground" to fixed(true))))
        run(action("apps.broadcast_send", mapOf("action" to fixed("com.example.PING"), "flags" to choices("include_stopped_packages"))))
        assertEquals(
            listOf("service com.example .Sync foreground", "broadcast com.example.PING include_stopped_packages"),
            apps.started,
        )
        val missing = run(action("apps.broadcast_send", emptyMap()))
        assertTrue(failures(missing).single().contains("Action"))
    }

    @Test
    fun `Broadcast decision proceeds by the result code`() = runTest {
        val flow = decision("apps.broadcast_decision", mapOf("action" to fixed("com.example.ASK")),
            mapOf("resultCode" to "v", "resultData" to "d"), message = "{v} {d}")
        assertEquals(listOf("yes -1 done"), run(flow).appended())
        apps.orderedResult = BroadcastResult(0, null, null)
        assertEquals(listOf("no 0 "), run(flow).appended())
        assertEquals(listOf("ordered com.example.ASK", "ordered com.example.ASK"), apps.started)
    }

    @Test
    fun `Broadcast receive waits for a matching broadcast`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            block(2, "apps.broadcast_receive", Port.OK to 3,
                params = mapOf("action" to fixed("com.example.DONE"), "scheme" to fixed("package"), "path" to fixed("/a*")),
                outputs = mapOf("broadcastAction" to "a", "broadcastExtras" to "x", "broadcastCategories" to "c")),
            log(3, "got {a} {x[\"n\"]} {c}"),
        )
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        assertEquals(BroadcastFilter("com.example.DONE", "package", null, "/a*", null, emptyList()), apps.lastFilter)
        apps.broadcasts.emit(ReceivedBroadcast("com.example.DONE", null, null, listOf("c1"), Value.dictOf("n" to Value.of(4))))
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("got com.example.DONE 4 [\"c1\"]"), engine.appended())
        engine.stopAll()

        apps.sticky = ReceivedBroadcast("com.example.DONE", null, null, emptyList(), null)
        val sticky = run(action("apps.broadcast_receive", mapOf("action" to fixed("com.example.DONE"), "sticky" to fixed(true))))
        assertEquals(listOf("done"), sticky.appended())
    }

    @Test
    fun `Broadcast receive Boot completed proceeds after the next start`() = runTest {
        val flow = action("apps.broadcast_receive", mapOf("action" to fixed("android.intent.action.BOOT_COMPLETED")))
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceTimeBy(1_000)
        assertEquals(emptyList<String>(), engine.appended())
        val saved = engine.snapshot("flow-1")
        engine.stopAll()

        apps.boots += 1
        val after = engineWith(fakes)
        after.resume(flow, saved)
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("Resumed after app restart", "done"), after.appended())
    }

    @Test
    fun `Resolve activity takes the best match or lets the user choose`() = runTest {
        val maps = ComponentEntry("maps.one", "maps.one.Map", "Maps One")
        val other = ComponentEntry("maps.two", "maps.two.Map", "Maps Two")
        apps.resolved[ComponentKind.ACTIVITY] = listOf(maps, other)
        val params = mapOf("action" to fixed("android.intent.action.VIEW"), "dataUri" to fixed("geo:0,0"))
        val outputs = mapOf("resolvedPackage" to "v", "displayName" to "n")
        assertEquals(listOf("yes maps.one Maps One"), run(decision("apps.resolve_activity", params, outputs, message = "{v} {n}")).appended())
        assertTrue(fakes.dialogs.requests.isEmpty())

        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.of(1)))
        val picked = run(decision("apps.resolve_activity", params, outputs, proceed = "maybe_immediately", message = "{v} {n}"))
        assertEquals(listOf("yes maps.two Maps Two"), picked.appended())
        assertEquals(listOf("Maps One", "Maps Two"), (fakes.dialogs.requests.single() as DialogRequest.Choice).items.map { it.title })

        apps.resolved[ComponentKind.ACTIVITY] = listOf(maps)
        assertEquals(listOf("yes maps.one"), run(decision("apps.resolve_activity", params, outputs, proceed = "maybe_immediately")).appended())
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no "), run(decision("apps.resolve_activity", params, outputs, proceed = "when_picked")).appended())
        apps.resolved[ComponentKind.SERVICE] = emptyList()
        assertEquals(listOf("no "), run(decision("apps.resolve_service", params, outputs)).appended())
    }

    @Test
    fun `Preferred activity is YES only with a default app`() = runTest {
        val flow = decision("apps.preferred_activity", mapOf("action" to fixed("android.intent.action.VIEW")), mapOf("resolvedClass" to "v"))
        assertEquals(listOf("no "), run(flow).appended())
        apps.preferred = ComponentEntry("web.app", "web.app.Browser", "Web")
        assertEquals(listOf("yes web.app.Browser"), run(flow).appended())
    }

    @Test
    fun `App installed checks the app and waits for installs`() = runTest {
        apps.install("com.example", "Example")
        val outputs = mapOf("displayName" to "v", "versionCode" to "c", "apkPaths" to "p")
        val flow = decision("apps.app_installed", mapOf("package" to fixed("com.example")), outputs, message = "{v} {c} {p[0]}")
        assertEquals(listOf("yes Example 12 /data/app/com.example/base.apk"), run(flow).appended())

        val engine = engineWith(fakes)
        engine.start(decision("apps.app_installed", mapOf("package" to fixed("com.example")), proceed = "when_changed", message = "x"))
        runCurrent()
        apps.install("com.other")
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        apps.uninstall("com.example")
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("no x"), engine.appended())
        engine.stopAll()

        val any = engineWith(fakes)
        any.start(decision("apps.app_installed", outputs = mapOf("packageName" to "v"), proceed = "when_changed"))
        runCurrent()
        apps.install("com.new")
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("yes com.new"), any.appended())
    }

    @Test
    fun `App in foreground checks and waits for the foreground app`() = runTest {
        apps.foreground = ForegroundApp("com.mail", "com.mail.Inbox")
        val outputs = mapOf("foregroundPackage" to "v")
        assertEquals(listOf("yes com.mail"), run(decision("apps.app_foreground", outputs = outputs)).appended())
        assertEquals(listOf("no com.mail"), run(decision("apps.app_foreground", mapOf("package" to fixed("com.maps")), outputs)).appended())
        assertEquals(listOf("yes com.mail"),
            run(decision("apps.app_foreground", mapOf("package" to fixed("com.mail"), "class" to fixed(".Inbox")), outputs)).appended())

        val engine = engineWith(fakes)
        engine.start(decision("apps.app_foreground", mapOf("package" to fixed("com.maps")), outputs, proceed = "when_changed"))
        runCurrent()
        apps.moveToFront(ForegroundApp("com.chat", "com.chat.Main"))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        apps.moveToFront(ForegroundApp("com.maps", "com.maps.Map"))
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("yes com.maps"), engine.appended())
        engine.stopAll()

        apps.usageAccess = false
        val denied = run(decision("apps.app_foreground"))
        assertTrue(failures(denied).single().contains("usage access"))
    }

    @Test
    fun `App kill, kill background and clear cache use the privileged service`() = runTest {
        run(action("apps.app_kill", mapOf("package" to fixed("com.example"))))
        run(action("apps.app_kill_background", mapOf("package" to fixed("com.example"))))
        run(action("apps.app_clear_cache", mapOf("package" to fixed("com.example"))))
        assertEquals(
            listOf(
                listOf("am", "force-stop", "com.example"),
                listOf("am", "kill", "com.example"),
                listOf("pm", "clear", "--cache-only", "com.example"),
            ),
            fakes.privileged.commands.map { it.first },
        )

        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val engine = run(action("apps.app_kill_background", mapOf("package" to fixed("com.example"))))
        assertEquals(listOf("done"), engine.appended())
        assertEquals(listOf("kill background com.example"), apps.started)
        val kill = run(action("apps.app_kill", mapOf("package" to fixed("com.example"))))
        assertTrue(failures(kill).single().contains("Privileged service not running: start it"))
    }

    @Test
    fun `App list and App pick filter the apps`() = runTest {
        apps.all = listOf(
            AppEntry("com.sys", "System UI", setOf(AppFlag.SYSTEM), AppState.DEFAULT, null),
            AppEntry("com.game", "Game", setOf(AppFlag.LAUNCHABLE), AppState.ENABLED, AppCategory.GAME),
            AppEntry("com.gone", "Gone", setOf(AppFlag.DATA_ONLY), AppState.DEFAULT, null),
        )
        val list = testFlow(
            begin(1, 2),
            block(2, "apps.app_list", Port.OK to 3, params = mapOf("flagsExclude" to choices("system", "data_only")),
                outputs = mapOf("packages" to "p", "displayNames" to "n")),
            log(3, "{p} {n}"),
        )
        assertEquals(listOf("[\"com.game\"] [\"Game\"]"), run(list).appended())
        assertTrue(AppFilter(categories = setOf(AppCategory.GAME)).matches(apps.all[1]))
        assertTrue(!AppFilter(states = setOf(AppState.DISABLED)).matches(apps.all[1]))

        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("com.sys")))
        val pick = run(decision("apps.app_pick", mapOf("flagsExclude" to choices("data_only")), mapOf("packageName" to "v")))
        assertEquals(listOf("yes com.sys"), pick.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("System UI", "Game"), request.items.map { it.title })
    }

    @Test
    fun `App usage sums the records of the window`() = runTest {
        apps.records = listOf(
            UsageRecord("com.a", 60_000, 1_000_000, 500_000, 2_000_000),
            UsageRecord("com.b", 30_000, 3_000_000, 400_000, 3_500_000),
        )
        val flow = testFlow(
            begin(1, 2),
            block(2, "apps.app_usage", Port.OK to 3, params = mapOf("minTimestamp" to fixed(100), "interval" to fixed("daily")),
                outputs = mapOf("duration" to "d", "lastUsed" to "l", "statsStart" to "s", "statsEnd" to "e")),
            log(3, "{d} {l} {s} {e}"),
        )
        assertEquals(listOf("90 3000 400 3500"), run(flow).appended())
        assertEquals("100000-1796846400000 daily foreground", apps.usageQuery)
        assertEquals(UsageSummary(60.0, 1_000_000, 500_000, 2_000_000), UsageSummary.of(apps.records, "com.a"))
        assertEquals(UsageSummary(0.0, null, null, null), UsageSummary.of(apps.records, "com.none"))
    }

    @Test
    fun `AppOp mode reads and sets the mode with appops`() = runTest {
        assertEquals("CAMERA", AppOps.normalize("android:camera"))
        assertEquals(AppOpMode.IGNORED, AppOps.parse("CAMERA: ignore; time=+1h", "CAMERA"))
        assertEquals(AppOpMode.ERRORED, AppOps.parse("Uid mode: x\nCAMERA: deny", "CAMERA"))
        assertEquals(AppOpMode.DEFAULT, AppOps.parse("No operations.", "CAMERA"))
        assertNull(AppOps.parse("CAMERA: weird", "CAMERA"))

        fakes.privileged.result = ShellResult(0, "CAMERA: allow; time=+5m", "")
        val params = mapOf("package" to fixed("com.example"), "operation" to fixed("camera"))
        assertEquals(listOf("yes "), run(decision("apps.app_op_mode", params)).appended())
        assertEquals(listOf("no "), run(decision("apps.app_op_mode", params + ("modes" to choices("ignored", "errored")))).appended())

        var mode = "allow"
        val set = engineWith(fakes)
        fakes.privileged.onExec = { cmd ->
            if (cmd[1] == "set") mode = cmd[4]
            fakes.privileged.result = ShellResult(0, if (cmd[1] == "get") "CAMERA: $mode" else "", "")
        }
        set.start(action("apps.app_op_mode_set", params + ("mode" to fixed("ignored"))))
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("done"), set.appended())
        assertTrue(fakes.privileged.commands.map { it.first }.contains(listOf("appops", "set", "com.example", "CAMERA", "ignore")))
    }
}

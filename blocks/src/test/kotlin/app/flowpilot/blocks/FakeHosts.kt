package app.flowpilot.blocks

import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.EngineClock
import app.flowpilot.engine.EngineSettings
import app.flowpilot.engine.FlowEngine
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.time.ZoneId
import java.util.Locale

/** Dialog host that records requests; answers come from [answers] (none = wait forever). */
class FakeDialogs : DialogHost {
    val requests = mutableListOf<DialogRequest>()
    val windows = mutableListOf<Boolean>()
    val answers = ArrayDeque<DialogResult>()
    var open = 0

    override suspend fun show(origin: UiOrigin, request: DialogRequest, channel: String?, showWindow: Boolean): DialogResult {
        requests += request
        windows += showWindow
        answers.removeFirstOrNull()?.let { return it }
        open++
        try {
            awaitCancellation()
        } finally {
            open--
        }
    }
}

class FakeNotifications : NotificationHost {
    val shown = linkedMapOf<Int, NotificationSpec>()
    val responses = HashMap<Int, CompletableDeferred<Boolean>>()

    override fun idFor(fiberUri: String) = 1000 + fiberUri.substringAfterLast('/').toInt()

    override fun post(id: Int, origin: UiOrigin, spec: NotificationSpec) {
        shown[id] = spec
    }

    /** Like the Android host: one answer per wait, forgotten afterwards. */
    override suspend fun awaitResponse(id: Int): Boolean {
        val response = responses.getOrPut(id) { CompletableDeferred() }
        try {
            return response.await()
        } finally {
            responses.remove(id, response)
        }
    }

    fun respond(id: Int, clicked: Boolean) = responses.remove(id)?.complete(clicked)

    override fun cancel(id: Int) {
        shown.remove(id)
        responses.remove(id)?.complete(false)
    }
}

class FakeToasts : ToastHost {
    val shown = mutableListOf<Pair<String, Boolean>>()
    override suspend fun show(message: String, long: Boolean, wait: ToastWait) {
        shown += message to long
    }
}

class FakeClipboard : ClipboardHost {
    var text: String? = null
    val changed = CompletableDeferred<Unit>()
    override suspend fun read() = text
    override suspend fun awaitChange() = changed.await()
    override fun write(text: String?, html: String?, uri: String?, mimeType: String?, label: String?, sensitive: Boolean) {
        this.text = text ?: uri
    }
}

class FakeSystem : SystemHost {
    var zone: ZoneId = ZoneId.of("Europe/Berlin")
    val change = CompletableDeferred<ZoneId>()
    override fun timeZone() = zone
    override suspend fun awaitTimeZoneChange() = change.await()
}

class Fakes {
    val dialogs = FakeDialogs()
    val notifications = FakeNotifications()
    val toasts = FakeToasts()
    val clipboard = FakeClipboard()
    val system = FakeSystem()
    val hosts = UiHosts(dialogs, notifications, toasts, clipboard, system)
}

/** Engine with all FlowPilot blocks on the test scheduler; clock starts 2026-12-09T20:00:00Z. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.engineWith(fakes: Fakes): FlowEngine {
    val scope = CoroutineScope(SupervisorJob())
    backgroundScope.coroutineContext.job.invokeOnCompletion { scope.cancel() }
    return FlowEngine(
        registry = AndroidBlocks.registry(fakes.hosts),
        parentScope = scope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = EngineClock { 1_796_846_400_000L + testScheduler.currentTime },
        settings = EngineSettings(zone = ZoneId.of("UTC"), locale = Locale.US),
    )
}

fun expr(source: String): ParamValue = ParamValue.Expr(source)
fun fixed(text: String): ParamValue = ParamValue.Fixed.text(text)
fun fixed(number: Number): ParamValue = ParamValue.Fixed.number(number)
fun fixed(value: Boolean): ParamValue = ParamValue.Fixed.bool(value)

fun block(
    id: Int,
    type: String,
    vararg exits: Pair<Port, Int>,
    params: Map<String, ParamValue> = emptyMap(),
    outputs: Map<String, String> = emptyMap(),
    proceed: String? = null,
) = Block(id = id, type = type, params = params, outputs = outputs, exits = exits.toMap(), proceed = proceed)

fun begin(id: Int, next: Int) = block(id, "flow.flow_beginning", Port.GO to next)

fun log(id: Int, message: String, next: Int? = null) = block(
    id, "flow.log_append", *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
    params = mapOf("message" to fixed(message)),
)

fun testFlow(vararg blocks: Block) = Flow(id = "flow-1", title = "Test", blocks = blocks.toList())

/** Messages of Log append blocks (block entries and fiber lines left out). */
fun FlowEngine.appended(flowId: String = "flow-1"): List<String> =
    log.entries(flowId).filter { !it.entered && !it.message.startsWith("Fiber ") && !it.message.startsWith("Stopped") }
        .map { it.message }

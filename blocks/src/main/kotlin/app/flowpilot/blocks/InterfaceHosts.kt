package app.flowpilot.blocks

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** Kinds of custom interfaces (RESEARCH §37); [id] is part of the interface URI. */
enum class InterfaceKind(val id: String) {
    WIDGET("widget"),
    SCREENSAVER("screensaver"),
    WALLPAPER("wallpaper"),

    /** Custom layouts of Notification show; the number is the notification id. */
    NOTIFICATION("notification"),
}

/** Interface URIs: flowpilot://interface/<kind>/<number>. */
object InterfaceUris {
    private val PATTERN = Regex("""^flowpilot://interface/([a-z]+)/(-?\d+)$""")

    fun of(kind: InterfaceKind, id: Int) = "flowpilot://interface/${kind.id}/$id"

    fun parse(uri: String): Pair<InterfaceKind, Int>? {
        val match = PATTERN.matchEntire(uri.trim()) ?: return null
        val kind = InterfaceKind.entries.firstOrNull { it.id == match.groupValues[1] } ?: return null
        return kind to (match.groupValues[2].toIntOrNull() ?: return null)
    }
}

/** Home screen widget host categories (AppWidgetProviderInfo.WIDGET_CATEGORY_*). */
object WidgetHosts {
    const val HOME_SCREEN = 1
    const val KEYGUARD = 2
    const val SEARCH_BOX = 4
}

/** Expected size bounds of an interface in dip, as Interface request outputs them. */
data class InterfaceBounds(
    val minWidth: Double,
    val minHeight: Double,
    val maxWidth: Double,
    val maxHeight: Double,
    val displayId: Int?,
)

/** A click on [elementId]; [position] for adapter items, [checked] for compound buttons. */
data class InterfaceClick(val elementId: String, val position: Int?, val checked: Boolean?)

/** A fiber waiting in Widget configure, Screensaver setup or Wallpaper setup, as the chooser lists it. */
data class InterfaceSetupOffer(
    val id: Long,
    val kind: InterfaceKind,
    val title: String,
    val flowTitle: String,
    /** Widgets: accepted [WidgetHosts] (0 = any); screensavers: [InterfaceFeatures]; wallpapers: [InterfaceFeatures.INTERACTIVE]. */
    val flags: Int,
)

/** Feature flags of screensavers and wallpapers, as Screensaver created? and Wallpaper created? output them. */
object InterfaceFeatures {
    /** Screensaver without clock and complications. */
    const val NO_CLOCK = 0x01

    /** Wallpaper shown on the home screen. */
    const val HOME_SCREEN = 0x01

    /** Wallpaper shown on the lock screen. */
    const val LOCK_SCREEN = 0x02

    /** Wallpaper setup flag: the wallpaper handles touches. */
    const val INTERACTIVE = 0x100
}

/** A new interface handed to a setup block: its [uri] and host category or feature flags. */
data class InterfaceCreated(val uri: String, val flags: Int)

/** Items of an adapter element: [count] and the layouts submitted per position. */
data class AdapterContent(val count: Int, val items: Map<Int, LayoutNode>)

/** What an interface shows: the [layout] and its adapters by element id. */
data class InterfaceContent(val layout: LayoutNode?, val adapters: Map<String, AdapterContent>)

/** Shows interface content on Android. */
interface InterfaceRenderer {
    /** Shows [content] in [uri]; false if the interface doesn't exist any more. */
    fun render(uri: String, content: InterfaceContent): Boolean
}

/**
 * Custom interfaces (RESEARCH §37): fibers waiting for setup, update requests, clicks and adapter
 * item requests, and the content shown. The Android side reports what happens and renders.
 * One instance ([shared]) is used by the blocks and the Android components.
 */
class InterfaceHub {
    @Volatile
    var renderer: InterfaceRenderer? = null

    private class Waiters<T> {
        private val list = ArrayList<CancellableContinuation<T>>()

        fun add(cont: CancellableContinuation<T>) {
            list += cont
        }

        fun remove(cont: CancellableContinuation<T>) {
            list.remove(cont)
        }

        fun isEmpty() = list.isEmpty()

        /** Removes and returns the oldest. */
        fun take(): CancellableContinuation<T>? = if (list.isEmpty()) null else list.removeAt(0)

        fun takeAll(): List<CancellableContinuation<T>> = list.toList().also { list.clear() }
    }

    private class Adapter(var count: Int = 0) {
        val items = HashMap<Int, LayoutNode>()
        val requested = LinkedHashSet<Int>()
        val waiters = Waiters<Int?>()
    }

    private class State {
        var request: InterfaceBounds? = null
        val requestWaiters = Waiters<InterfaceBounds?>()
        val clickWaiters = Waiters<InterfaceClick?>()
        var layout: LayoutNode? = null
        val adapters = LinkedHashMap<String, Adapter>()
        var configured = false
        val configuredWaiters = Waiters<Boolean>()
        fun content() = InterfaceContent(layout, adapters.mapValues { AdapterContent(it.value.count, HashMap(it.value.items)) })
    }

    private val lock = Any()
    private val states = HashMap<String, State>()
    private val dismissed = HashSet<String>()

    private fun state(uri: String) = states.getOrPut(uri) { State() }

    private fun <T> CancellableContinuation<T>.give(value: T) {
        if (isActive) resume(value)
    }

    // ---- setup (Widget configure) ----

    private class Setup(val offer: InterfaceSetupOffer, val owner: String, val resume: (InterfaceCreated) -> Unit)

    /** The setup chosen for a screensaver or wallpaper: its fiber and flags. */
    private class Chosen(val owner: String, val flags: Int)

    private val chosen = HashMap<InterfaceKind, Chosen>()
    private val createdWaiters = HashMap<InterfaceKind, Pair<String, CancellableContinuation<InterfaceCreated?>>>()
    private val pendingCreated = HashMap<InterfaceKind, ArrayDeque<InterfaceCreated>>()

    private val nextId = AtomicLong(1)
    private val setups = LinkedHashMap<Long, Setup>()

    /** Fibers waiting for a new interface of [kind]; [hostCategory] filters by accepted host. */
    fun setupOffers(kind: InterfaceKind, hostCategory: Int? = null): List<InterfaceSetupOffer> = synchronized(lock) {
        setups.values.map { it.offer }.filter {
            it.kind == kind && (hostCategory == null || it.flags == 0 || it.flags and hostCategory != 0)
        }
    }

    /** Hands the new interface to the fiber of [offerId]; false if it isn't waiting any more. */
    fun deliverSetup(offerId: Long, created: InterfaceCreated): Boolean {
        val setup = synchronized(lock) {
            setups.remove(offerId)?.also {
                dismissed.remove(created.uri)
                states.remove(created.uri)
            }
        } ?: return false
        setup.resume(created)
        return true
    }

    /** Waits until the user chose this setup; [owner] (the fiber) links it to Screensaver/Wallpaper created?. */
    suspend fun awaitSetup(kind: InterfaceKind, title: String, flowTitle: String, flags: Int, owner: String = ""): InterfaceCreated =
        suspendCancellableCoroutine { cont ->
            val id = nextId.getAndIncrement()
            synchronized(lock) {
                setups[id] = Setup(InterfaceSetupOffer(id, kind, title, flowTitle, flags), owner) { cont.give(it) }
            }
            cont.invokeOnCancellation { synchronized(lock) { setups.remove(id) } }
        }

    /**
     * Screensaver/wallpaper: the user chose the setup [offerId]; its fiber proceeds and new interfaces
     * of the kind go to it. A Created? block of a setup chosen before takes NO.
     */
    fun chooseSetup(offerId: Long): Boolean {
        var previous: CancellableContinuation<InterfaceCreated?>? = null
        val setup = synchronized(lock) {
            val setup = setups.remove(offerId) ?: return false
            val kind = setup.offer.kind
            chosen[kind] = Chosen(setup.owner, setup.offer.flags)
            previous = createdWaiters[kind]?.takeIf { it.first != setup.owner }?.second
            if (previous != null) createdWaiters.remove(kind)
            pendingCreated.remove(kind)
            setup
        }
        previous?.give(null)
        setup.resume(InterfaceCreated("", setup.offer.flags))
        return true
    }

    /** Flags of the chosen setup of [kind], or null if none was chosen. */
    fun chosenFlags(kind: InterfaceKind): Int? = synchronized(lock) { chosen[kind]?.flags }

    /** Another screensaver/wallpaper app was chosen: a waiting Created? block takes NO. */
    fun deselect(kind: InterfaceKind) {
        val waiter = synchronized(lock) {
            chosen.remove(kind)
            pendingCreated.remove(kind)
            createdWaiters.remove(kind)?.second
        }
        waiter?.give(null)
    }

    /** A screensaver or wallpaper interface was created; it goes to the chosen setup's fiber. */
    fun created(kind: InterfaceKind, created: InterfaceCreated) {
        val waiter = synchronized(lock) {
            dismissed.remove(created.uri)
            val owner = chosen[kind]?.owner
            val waiting = createdWaiters[kind]
            if (waiting != null && waiting.first == owner) {
                createdWaiters.remove(kind)
                waiting.second
            } else {
                pendingCreated.getOrPut(kind) { ArrayDeque() }.addLast(created)
                null
            }
        }
        waiter?.give(created)
    }

    /** Screensaver/Wallpaper created?: the next new interface for the setup [owner] chose; null = another was chosen. */
    suspend fun awaitCreated(kind: InterfaceKind, owner: String): InterfaceCreated? = suspendCancellableCoroutine { cont ->
        val ready: Result<InterfaceCreated?>? = synchronized(lock) {
            if (chosen[kind]?.owner != owner) return@synchronized Result.success(null)
            pendingCreated[kind]?.removeFirstOrNull()?.let { return@synchronized Result.success(it) }
            createdWaiters.put(kind, owner to cont)?.second?.let { old -> if (old !== cont) old.cancel() }
            null
        }
        if (ready != null) cont.give(ready.getOrNull())
        cont.invokeOnCancellation {
            synchronized(lock) { if (createdWaiters[kind]?.second === cont) createdWaiters.remove(kind) }
        }
    }

    /** Waits until a fiber signalled [uri] configured (Interface request); false if dismissed. */
    suspend fun awaitConfigured(uri: String): Boolean = suspendCancellableCoroutine { cont ->
        val ready = synchronized(lock) {
            when {
                uri in dismissed -> false
                state(uri).configured -> true
                else -> {
                    state(uri).configuredWaiters.add(cont)
                    null
                }
            }
        }
        if (ready != null) cont.give(ready)
        cont.invokeOnCancellation { synchronized(lock) { states[uri]?.configuredWaiters?.remove(cont) } }
    }

    // ---- lifecycle ----

    /** The interface was created or changed size: an update is requested with [bounds]. */
    fun requestUpdate(uri: String, bounds: InterfaceBounds) {
        val waiter = synchronized(lock) {
            dismissed.remove(uri)
            val state = state(uri)
            state.requestWaiters.take() ?: run {
                state.request = bounds
                null
            }
        }
        waiter?.give(bounds)
    }

    /**
     * A notification with custom layouts was shown or updated: [uri] is live (again) and shows
     * [layout]; fibers waiting in Interface clicked? keep waiting.
     */
    fun attach(uri: String, layout: LayoutNode?) {
        synchronized(lock) {
            dismissed.remove(uri)
            state(uri).layout = layout
        }
    }

    /** [dismiss], but only for an interface that was shown: unknown URIs aren't remembered. */
    fun dismissIfShown(uri: String) {
        if (synchronized(lock) { uri in states }) dismiss(uri)
    }

    /** The interface is gone: waiting blocks take NO, later ones too. */
    fun dismiss(uri: String) {
        val wake = synchronized(lock) {
            dismissed += uri
            val state = states.remove(uri) ?: return
            listOf(
                { state.requestWaiters.takeAll().forEach { it.give(null) } },
                { state.clickWaiters.takeAll().forEach { it.give(null) } },
                { state.configuredWaiters.takeAll().forEach { it.give(false) } },
                { state.adapters.values.forEach { adapter -> adapter.waiters.takeAll().forEach { it.give(null) } } },
            )
        }
        wake.forEach { it() }
    }

    fun isDismissed(uri: String) = synchronized(lock) { uri in dismissed }

    // ---- blocks ----

    /** Interface request: signals configuration complete and waits for an update request; null = dismissed. */
    suspend fun awaitRequest(uri: String): InterfaceBounds? = suspendCancellableCoroutine { cont ->
        var configured: List<CancellableContinuation<Boolean>> = emptyList()
        val ready: Result<InterfaceBounds?>? = synchronized(lock) {
            if (uri in dismissed) return@synchronized Result.success(null)
            val state = state(uri)
            if (!state.configured) {
                state.configured = true
                configured = state.configuredWaiters.takeAll()
            }
            state.request?.let {
                state.request = null
                Result.success(it)
            } ?: run {
                state.requestWaiters.add(cont)
                null
            }
        }
        configured.forEach { it.give(true) }
        if (ready != null) cont.give(ready.getOrNull())
        cont.invokeOnCancellation { synchronized(lock) { states[uri]?.requestWaiters?.remove(cont) } }
    }

    /** A click; only fibers already waiting in Interface clicked? get it. */
    fun click(uri: String, click: InterfaceClick) {
        val waiters = synchronized(lock) { states[uri]?.clickWaiters?.takeAll().orEmpty() }
        waiters.forEach { it.give(click) }
    }

    suspend fun awaitClick(uri: String): InterfaceClick? = suspendCancellableCoroutine { cont ->
        val gone = synchronized(lock) {
            if (uri in dismissed) {
                true
            } else {
                state(uri).clickWaiters.add(cont)
                false
            }
        }
        if (gone) cont.give(null)
        cont.invokeOnCancellation { synchronized(lock) { states[uri]?.clickWaiters?.remove(cont) } }
    }

    /** Interface item request?: the next item position the adapter [adapterId] needs; null = dismissed. */
    suspend fun awaitItemRequest(uri: String, adapterId: String): Int? = suspendCancellableCoroutine { cont ->
        val ready: Result<Int?>? = synchronized(lock) {
            if (uri in dismissed) return@synchronized Result.success(null)
            val adapter = state(uri).adapters.getOrPut(adapterId) { Adapter() }
            val position = adapter.requested.firstOrNull()
            if (position != null) {
                adapter.requested.remove(position)
                Result.success(position)
            } else {
                adapter.waiters.add(cont)
                null
            }
        }
        if (ready != null) cont.give(ready.getOrNull())
        cont.invokeOnCancellation { synchronized(lock) { states[uri]?.adapters?.get(adapterId)?.waiters?.remove(cont) } }
    }

    /** Interface layout update? for the interface itself; false if it's gone. */
    fun updateLayout(uri: String, layout: LayoutNode): Boolean {
        var before: LayoutNode? = null
        val content = synchronized(lock) {
            if (uri in dismissed) return false
            val state = state(uri)
            before = state.layout
            state.layout = layout
            state.content()
        }
        return renderOrRevert(uri, content) { states[uri]?.let { if (it.layout === layout) it.layout = before } }
    }

    /** Interface layout update? for item [position] of [adapterId]; false if the interface is gone. */
    fun updateItem(uri: String, adapterId: String, position: Int, layout: LayoutNode): Boolean {
        var before: LayoutNode? = null
        val content = synchronized(lock) {
            if (uri in dismissed) return false
            val adapter = state(uri).adapters.getOrPut(adapterId) { Adapter() }
            before = adapter.items.put(position, layout)
            adapter.requested.remove(position)
            states.getValue(uri).content()
        }
        return renderOrRevert(uri, content) {
            val items = states[uri]?.adapters?.get(adapterId)?.items ?: return@renderOrRevert
            if (items[position] === layout) before?.let { items[position] = it } ?: items.remove(position)
        }
    }

    /**
     * Interface adapter update?: sets the item [count] (null = keep) and requests the items without
     * a layout, or all items if [invalidate]. Returns the count before, or null if the interface is gone.
     */
    fun updateAdapter(uri: String, adapterId: String, count: Int?, invalidate: Boolean): Int? {
        val handed = ArrayList<Pair<CancellableContinuation<Int?>, Int>>()
        val result = synchronized(lock) {
            if (uri in dismissed) return null
            val state = state(uri)
            val adapter = state.adapters.getOrPut(adapterId) { Adapter() }
            val before = adapter.count
            if (count == null && !invalidate) return before
            if (count != null) {
                adapter.count = count
                adapter.items.keys.removeAll { it >= count }
                adapter.requested.removeAll { it >= count }
            }
            for (position in 0 until adapter.count) {
                if (invalidate || position !in adapter.items) adapter.requested += position
            }
            while (!adapter.waiters.isEmpty() && adapter.requested.isNotEmpty()) {
                val position = adapter.requested.first()
                adapter.requested.remove(position)
                handed += adapter.waiters.take()!! to position
            }
            before to state.content()
        }
        handed.forEach { (cont, position) -> cont.give(position) }
        return if (render(uri, result.second)) result.first else null
    }

    /** Renders; if that fails (e.g. an invalid attribute), [revert] restores the content before and the error is rethrown. */
    private fun renderOrRevert(uri: String, content: InterfaceContent, revert: () -> Unit): Boolean = try {
        render(uri, content)
    } catch (e: Exception) {
        synchronized(lock) { revert() }
        throw e
    }

    private fun render(uri: String, content: InterfaceContent): Boolean {
        val shown = renderer?.render(uri, content) ?: true
        if (!shown) dismiss(uri)
        return shown
    }

    companion object {
        val shared = InterfaceHub()
    }
}

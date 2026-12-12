package app.flowpilot.blocks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** Where the user can pick a waiting fiber: the text selection menu or the assistant (RESEARCH §35). */
enum class EntryKind { PROCESS_TEXT, ASSIST }

/** A fiber waiting in Process text selection or Assist request, as the chooser lists it. */
data class EntryOffer(
    val id: Long,
    val kind: EntryKind,
    /** Title argument, or the flow title. */
    val title: String,
    val flowTitle: String,
    /** May be offered while the lock screen shows (Assist request "Visibility": Public). */
    val onLockScreen: Boolean,
)

/** Text chosen in another app's selection menu; [reply] gets the replacement (null = keep the text). */
class ProcessTextRequest(val text: String, val readOnly: Boolean) {
    val reply = CompletableDeferred<String?>()
}

/** What the assistant got from the app in the foreground (all optional, RESEARCH §35). */
data class AssistContext(
    val packageName: String?,
    val activityClass: String?,
    val action: String?,
    val dataUri: String?,
    val mimeType: String?,
    val categories: List<String>,
    /** Dictionary of the intent extras, or Null. */
    val extras: app.flowpilot.expression.Value,
    val webUri: String?,
)

/**
 * Fibers waiting to be picked from the text selection menu or the assistant. The Android side
 * lists [offers] and calls [deliver] with the payload ([ProcessTextRequest] or [AssistContext]).
 * One instance ([shared]) is used by the blocks and the Android entry points.
 */
class EntryHub {
    private class Waiting(val offer: EntryOffer, val resume: (Any) -> Unit)

    private val nextId = AtomicLong(1)
    private val waiting = LinkedHashMap<Long, Waiting>()

    /** Waiting fibers of [kind], oldest first; [locked] hides those not allowed on the lock screen. */
    fun offers(kind: EntryKind, locked: Boolean = false): List<EntryOffer> = synchronized(waiting) {
        waiting.values.map { it.offer }.filter { it.kind == kind && (!locked || it.onLockScreen) }
    }

    /** Hands [payload] to the fiber of [offerId]; false if it isn't waiting any more. */
    fun deliver(offerId: Long, payload: Any): Boolean {
        val target = synchronized(waiting) { waiting.remove(offerId) } ?: return false
        target.resume(payload)
        return true
    }

    /** Suspends until the user picked this fiber; returns the payload. */
    suspend fun await(kind: EntryKind, title: String, flowTitle: String, onLockScreen: Boolean): Any =
        suspendCancellableCoroutine { cont ->
            val id = nextId.getAndIncrement()
            synchronized(waiting) {
                waiting[id] = Waiting(EntryOffer(id, kind, title, flowTitle, onLockScreen)) { payload ->
                    if (cont.isActive) cont.resume(payload)
                }
            }
            cont.invokeOnCancellation { synchronized(waiting) { waiting.remove(id) } }
        }

    // Replies of Process text selection, by fiber, until Process text set completes them.
    private val replies = HashMap<String, ProcessTextRequest>()

    fun holdReply(fiberUri: String, request: ProcessTextRequest) = synchronized(replies) { replies[fiberUri] = request }

    fun takeReply(fiberUri: String): ProcessTextRequest? = synchronized(replies) { replies.remove(fiberUri) }

    companion object {
        val shared = EntryHub()
    }
}

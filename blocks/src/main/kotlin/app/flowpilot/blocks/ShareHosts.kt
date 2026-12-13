package app.flowpilot.blocks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/** MIME type matching where "*" stands for any type or subtype, on either side. */
object MimeTypes {
    fun matches(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return true
        val (t1, s1) = split(a)
        val (t2, s2) = split(b)
        return (t1 == "*" || t2 == "*" || t1 == t2) && (s1 == "*" || s2 == "*" || s1 == s2)
    }

    private fun split(type: String): Pair<String, String> {
        val clean = type.substringBefore(';').trim().lowercase()
        return clean.substringBefore('/') to (clean.substringAfter('/', "*").ifEmpty { "*" })
    }
}

/** One item shared with Content shared: a content URI and/or text. */
data class SharedItem(val uri: String?, val mimeType: String?, val text: String?, val subject: String?)

/** A fiber waiting in Content shared or Content offer, as offered in the target choice. */
data class ShareTarget(val id: Long, val title: String, val mimeType: String?, val multiple: Boolean)

/** Another app's request for content (ACTION_GET_CONTENT), answered by Content offer result. */
class ContentRequest(val mimeType: String) {
    private val result = CompletableDeferred<OfferedContent?>()

    /** The answer; null = cancelled. */
    suspend fun await(): OfferedContent? = result.await()

    fun complete(content: OfferedContent?): Boolean = result.complete(content)

    val isAnswered: Boolean get() = result.isCompleted
}

/** What Content offer result gives: [uri] (content URI), its type and Intent grant flags. */
data class OfferedContent(val uri: String, val mimeType: String?, val flags: Int)

/**
 * Content shared and Content offer (RESEARCH §46): waiting fibers, the content shared with them,
 * and requests from other apps held until the fiber's Content offer result.
 */
class ShareHub {
    private class Waiter<T>(val target: ShareTarget, val result: CompletableDeferred<T>)

    private val ids = AtomicLong(1)
    private val lock = Any()
    private val shares = ArrayList<Waiter<List<SharedItem>>>()
    private val offers = ArrayList<Pair<Waiter<ContentRequest>, String>>()
    private val held = HashMap<String, ContentRequest>()

    private val _sharing = MutableStateFlow(0)
    private val _offering = MutableStateFlow(0)

    /** Number of fibers waiting in Content shared (the share target is enabled while > 0). */
    val sharing: StateFlow<Int> = _sharing

    /** Number of fibers waiting in Content offer. */
    val offering: StateFlow<Int> = _offering

    private fun update() {
        _sharing.value = shares.size
        _offering.value = offers.size
    }

    /** Content shared: waits for content of [mimeType]; one item unless [multiple]. */
    suspend fun awaitShare(title: String, mimeType: String?, multiple: Boolean): List<SharedItem> {
        val waiter = Waiter(ShareTarget(ids.getAndIncrement(), title, mimeType, multiple), CompletableDeferred<List<SharedItem>>())
        synchronized(lock) {
            shares += waiter
            update()
        }
        try {
            return waiter.result.await()
        } finally {
            synchronized(lock) {
                shares -= waiter
                update()
            }
        }
    }

    /** Fibers that can take [items]: every type matches, and several items need Multiple. */
    fun shareTargets(items: List<SharedItem>): List<ShareTarget> = synchronized(lock) {
        shares.map { it.target }.filter { t ->
            items.isNotEmpty() && (t.multiple || items.size == 1) && items.all { MimeTypes.matches(t.mimeType, it.mimeType) }
        }
    }

    fun deliverShare(targetId: Long, items: List<SharedItem>): Boolean {
        val waiter = synchronized(lock) { shares.firstOrNull { it.target.id == targetId } } ?: return false
        return waiter.result.complete(items)
    }

    /** Content offer: waits until an app requests content of [mimeType]; the request is held for [owner]. */
    suspend fun awaitRequest(title: String, mimeType: String?, owner: String): ContentRequest {
        val waiter = Waiter(ShareTarget(ids.getAndIncrement(), title, mimeType, false), CompletableDeferred<ContentRequest>())
        synchronized(lock) {
            offers += waiter to owner
            update()
        }
        try {
            return waiter.result.await()
        } finally {
            synchronized(lock) {
                offers.removeAll { it.first === waiter }
                update()
            }
        }
    }

    /** Fibers offering content that fits the [requested] type. */
    fun offerTargets(requested: String): List<ShareTarget> = synchronized(lock) {
        offers.map { it.first.target }.filter { MimeTypes.matches(it.mimeType, requested) }
    }

    /** Hands [request] to the fiber of [targetId]; it stays held for that fiber's Content offer result. */
    fun deliverRequest(targetId: Long, request: ContentRequest): Boolean {
        val (waiter, owner) = synchronized(lock) {
            val entry = offers.firstOrNull { it.first.target.id == targetId } ?: return false
            held.put(entry.second, request)?.complete(null)
            entry
        }
        if (waiter.result.complete(request)) return true
        synchronized(lock) { held.remove(owner, request) }
        return false
    }

    /** Content offer result: answers the request held for [owner]; false if there is none (any more). */
    fun respond(owner: String, content: OfferedContent?): Boolean {
        val request = synchronized(lock) { held.remove(owner) } ?: return false
        return request.complete(content)
    }

    /** The fiber [owner] stopped: its held request is cancelled. */
    fun release(owner: String) {
        synchronized(lock) { held.remove(owner) }?.complete(null)
    }

    companion object {
        val shared = ShareHub()

        /** Intent.FLAG_GRANT_* values of Content offer result. */
        const val GRANT_READ = 0x1
        const val GRANT_WRITE = 0x2
        const val GRANT_PERSISTABLE = 0x40
        const val GRANT_PREFIX = 0x80
    }
}

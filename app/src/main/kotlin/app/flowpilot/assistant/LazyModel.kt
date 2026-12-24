package app.flowpilot.assistant

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A model that is in memory only while it's needed (RESEARCH §64): loaded by the first [use],
 * freed [keepMillis] after the last one or by [releaseIdle]. One [use] at a time.
 */
class LazyModel<T : Any>(private val scope: CoroutineScope, private val keepMillis: () -> Long, private val close: (T) -> Unit) {
    private val mutex = Mutex()
    private var value: T? = null
    private var key: String? = null
    private var timer: Job? = null
    private val _loaded = MutableStateFlow<String?>(null)
    private val _loading = MutableStateFlow(false)

    /** The key of the model in memory. */
    val loaded: StateFlow<String?> = _loaded.asStateFlow()
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Runs [work] with the model called [key]; [create] loads it if another or none is in memory. */
    suspend fun <R> use(key: String, create: suspend () -> T, work: suspend (T) -> R): R = mutex.withLock {
        timer?.cancel()
        try {
            if (this.key != key) free()
            val model = value ?: run {
                _loading.value = true
                try {
                    // loading can't be interrupted; a model that is ready must not get lost
                    withContext(NonCancellable) {
                        create().also {
                            value = it
                            this@LazyModel.key = key
                            _loaded.value = key
                        }
                    }
                } finally {
                    _loading.value = false
                }
            }
            work(model)
        } finally {
            val keep = keepMillis()
            if (keep <= 0) free() else if (value != null) {
                timer = scope.launch {
                    delay(keep)
                    releaseIdle()
                }
            }
        }
    }

    /** Runs [work] while the model isn't in use. */
    suspend fun <R> exclusive(work: () -> R): R = mutex.withLock { work() }

    /** Frees the model, after waiting for a running [use]. */
    suspend fun release() = mutex.withLock { free() }

    /** Frees the model unless it's being used. */
    fun releaseIdle(): Boolean {
        if (!mutex.tryLock()) return false
        try {
            free()
        } finally {
            mutex.unlock()
        }
        return true
    }

    private fun free() {
        val model = value ?: return
        value = null
        key = null
        _loaded.value = null
        close(model)
    }
}

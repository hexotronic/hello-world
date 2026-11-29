package androidx.activity.compose

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect

class ManagedActivityResultLauncher<I, O> internal constructor(
    private val contract: ActivityResultContract<I, O>,
    private val onResult: () -> (O) -> Unit,
) : ActivityResultLauncher<I>() {
    override fun launch(input: I) {
        val result = contract.run(input)
        onResult()(result)
    }
}

/** Shows the desktop dialog for [contract] when launched and hands the answer to [onResult]. */
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): ManagedActivityResultLauncher<I, O> {
    val current = rememberUpdatedState(onResult)
    return remember(contract::class) { ManagedActivityResultLauncher(contract) { current.value } }
}

/** "Back": the Escape key or the mouse's back button on the desktop (see BackDispatcher). */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val current = rememberUpdatedState(onBack)
    val entry = remember { BackDispatcher.Entry { current.value() } }
    entry.enabled = enabled
    DisposableEffect(entry) {
        BackDispatcher.add(entry)
        onDispose { BackDispatcher.remove(entry) }
    }
}

object BackDispatcher {
    class Entry(val onBack: () -> Unit) {
        @Volatile
        var enabled: Boolean = true
    }

    private val entries = java.util.concurrent.CopyOnWriteArrayList<Entry>()

    fun add(entry: Entry) {
        entries.add(entry)
    }

    fun remove(entry: Entry) {
        entries.remove(entry)
    }

    /** Calls the newest enabled handler; false when none took it. */
    fun dispatch(): Boolean {
        val e = entries.lastOrNull { it.enabled } ?: return false
        e.onBack()
        return true
    }
}

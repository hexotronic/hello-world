// Only for the local compile check (-PlocalCheck): stand-ins for the lifecycle library that comes
// from Google Maven in the real build.
package androidx.lifecycle

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

abstract class ViewModel {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected open fun onCleared() = Unit
}

val ViewModel.viewModelScope: CoroutineScope get() = scope

interface LifecycleOwner {
    val lifecycle: Lifecycle
}

abstract class Lifecycle {
    enum class State { DESTROYED, INITIALIZED, CREATED, STARTED, RESUMED }

    abstract val currentState: State
}

class LifecycleRegistry private constructor() : Lifecycle() {
    override var currentState: State = State.INITIALIZED

    companion object {
        fun createUnsafe(owner: LifecycleOwner): LifecycleRegistry = LifecycleRegistry()
    }
}

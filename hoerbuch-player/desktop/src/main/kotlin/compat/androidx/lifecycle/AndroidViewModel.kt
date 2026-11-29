package androidx.lifecycle

import android.app.Application

/** A ViewModel that knows the app, as on Android (ViewModel itself comes from the KMP lifecycle library). */
open class AndroidViewModel(private val application: Application) : ViewModel() {
    @Suppress("UNCHECKED_CAST")
    fun <T : Application> getApplication(): T = application as T
}

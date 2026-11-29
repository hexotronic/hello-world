package androidx.media3.session

import android.content.ComponentName
import android.content.Context
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.hexotronic.lauscher.playback.PlaybackHub
import io.github.hexotronic.lauscher.playback.PlaybackService
import java.util.concurrent.Future

class SessionToken(val context: Context, val component: ComponentName)

/**
 * On Android binding a MediaController starts the playback service. On the desktop the player
 * lives in the app itself: connecting just makes sure it exists.
 */
class MediaController private constructor() {
    val isConnected: Boolean get() = PlaybackHub.core.value != null

    class Builder(private val context: Context, private val token: SessionToken) {
        fun buildAsync(): ListenableFuture<MediaController> {
            PlaybackService.ensureStarted(context)
            return Futures.immediateFuture(MediaController())
        }
    }

    companion object {
        @JvmStatic
        fun releaseFuture(controllerFuture: Future<out MediaController>) = Unit
    }
}

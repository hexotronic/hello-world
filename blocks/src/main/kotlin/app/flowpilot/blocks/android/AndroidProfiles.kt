package app.flowpilot.blocks.android

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.LaunchHub
import app.flowpilot.blocks.PrivilegedHost
import app.flowpilot.blocks.PrivilegedState
import app.flowpilot.blocks.PrivilegedSysOp
import app.flowpilot.blocks.ProfileHost
import app.flowpilot.blocks.ShareTarget
import app.flowpilot.blocks.WorkProfile
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Work profile quiet mode through UserManager (RESEARCH §49); the privileged service if Android refuses. */
class AndroidProfileHost(context: Context, private val privileged: PrivilegedHost) : ProfileHost {
    private val context = context.applicationContext
    private val users: UserManager get() = context.getSystemService(UserManager::class.java)

    override fun runsInWorkProfile(): Boolean =
        Build.VERSION.SDK_INT >= 30 && users.isManagedProfile

    override fun workProfile(): WorkProfile? {
        val me = Process.myUserHandle()
        val other = users.userProfiles.firstOrNull { it != me } ?: return null
        val id = runCatching { other.javaClass.getMethod("getIdentifier").invoke(other) as Int }.getOrDefault(other.hashCode())
        return WorkProfile(id, users.isQuietModeEnabled(other))
    }

    override suspend fun awaitQuietModeChange() {
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                done.complete(Unit)
            }
        }
        val filter = IntentFilter().apply {
            listOf(
                Intent.ACTION_MANAGED_PROFILE_AVAILABLE, Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
                Intent.ACTION_MANAGED_PROFILE_ADDED, Intent.ACTION_MANAGED_PROFILE_REMOVED,
            ).forEach(::addAction)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            done.await()
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    override suspend fun requestQuietMode(enable: Boolean, noCredentials: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 28) throw BlockFailure("Profile quiet mode request needs Android 9", "UnsupportedOperationException")
        val me = Process.myUserHandle()
        val other = users.userProfiles.firstOrNull { it != me } ?: throw BlockFailure("No work profile", "IllegalStateException")
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                users.requestQuietModeEnabled(enable, other, if (noCredentials) UserManager.QUIET_MODE_DISABLE_ONLY_IF_CREDENTIAL_NOT_REQUIRED else 0)
            } else {
                users.requestQuietModeEnabled(enable, other)
            }
        } catch (e: SecurityException) {
            // only the default launcher may ask without MODIFY_QUIET_MODE; the shell user holds MANAGE_USERS ⚠
            val state = privileged.state()
            if (state != PrivilegedState.READY) throw BlockFailure("Android refused: ${e.message}. Use the privileged service (Shizuku)", "SecurityException", e)
            val id = workProfile()?.userId ?: throw BlockFailure("No work profile", "IllegalStateException")
            privileged.systemResult(PrivilegedSysOp.QUIET_MODE, id.toString(), (if (enable) 1 else 0) or (if (noCredentials) 2 else 0)) == "1"
        }
    }

    override fun packageUid(packageName: String): Int? =
        runCatching { context.packageManager.getPackageUid(packageName, 0) }.getOrNull()
}

/** Enables the alternative launch activity while a fiber waits in Alternative launch (RESEARCH §49). */
object AndroidAlternativeLaunch {
    private const val ACTIVITY = "app.flowpilot.blocks.android.AlternativeLaunchActivity"
    private var installed = false

    fun install(context: Context, hub: LaunchHub = LaunchHub.shared) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            hub.waiting.map { it > 0 }.distinctUntilChanged().collect { on ->
                val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                runCatching {
                    app.packageManager.setComponentEnabledSetting(ComponentName(app.packageName, ACTIVITY), state, PackageManager.DONT_KILL_APP)
                }
            }
        }
    }
}

/** The alternative "FlowPilot flow" activity: continues a fiber waiting in Alternative launch. */
class AlternativeLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val hub = LaunchHub.shared
        val targets = hub.targets().map { ShareTarget(it.id, it.title, null, false) }
        AndroidShare.choose(this, targets) { target ->
            target?.let { hub.launch(it.id) }
            finish()
        }
    }
}

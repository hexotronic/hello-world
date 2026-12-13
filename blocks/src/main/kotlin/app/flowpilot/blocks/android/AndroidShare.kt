package app.flowpilot.blocks.android

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import app.flowpilot.blocks.ContentRequest
import app.flowpilot.blocks.R
import app.flowpilot.blocks.ShareHub
import app.flowpilot.blocks.ShareTarget
import app.flowpilot.blocks.SharedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Connects [ShareHub] to Android (RESEARCH §46): FlowPilot appears as a share target
 * ([ShareTargetActivity]) while a fiber waits in Content shared, and as a content source
 * ([ContentOfferActivity], ACTION_GET_CONTENT) while a fiber waits in Content offer.
 */
object AndroidShare {
    private const val SHARE_ACTIVITY = "app.flowpilot.blocks.android.ShareTargetActivity"
    private const val OFFER_ACTIVITY = "app.flowpilot.blocks.android.ContentOfferActivity"
    private var installed = false

    fun install(context: Context, hub: ShareHub = ShareHub.shared) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch { hub.sharing.map { it > 0 }.distinctUntilChanged().collect { setEnabled(app, SHARE_ACTIVITY, it) } }
        scope.launch { hub.offering.map { it > 0 }.distinctUntilChanged().collect { setEnabled(app, OFFER_ACTIVITY, it) } }
    }

    private fun setEnabled(context: Context, name: String, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        runCatching {
            context.packageManager.setComponentEnabledSetting(ComponentName(context.packageName, name), state, PackageManager.DONT_KILL_APP)
        }
    }

    /** Lets the user choose among [targets]; a single target is taken at once, none shows a toast. */
    fun choose(activity: Activity, targets: List<ShareTarget>, onChosen: (ShareTarget?) -> Unit) {
        when (targets.size) {
            0 -> {
                Toast.makeText(activity, R.string.flowpilot_share_no_flow, Toast.LENGTH_SHORT).show()
                onChosen(null)
            }
            1 -> onChosen(targets[0])
            else -> {
                var chosen = false
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.flowpilot_share_choose)
                    .setItems(targets.map { it.title }.toTypedArray()) { _, which ->
                        chosen = true
                        onChosen(targets[which])
                    }
                    .setOnDismissListener { if (!chosen) onChosen(null) }
                    .show()
            }
        }
    }

    /** The items of an ACTION_SEND / ACTION_SEND_MULTIPLE intent, streams still as given. */
    fun items(intent: Intent): List<SharedItem> {
        val type = intent.type
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        return if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val streams = streams(intent)
            val texts = intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT).orEmpty()
            val count = maxOf(streams.size, texts.size)
            (0 until count).map { SharedItem(streams.getOrNull(it)?.toString(), type, texts.getOrNull(it)?.toString(), subject) }
        } else {
            val stream = streams(intent).firstOrNull()
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (stream == null && text == null) emptyList() else listOf(SharedItem(stream?.toString(), type, text, subject))
        }
    }

    private fun streams(intent: Intent): List<Uri> {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            }
            return list.orEmpty()
        }
        val single = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        }
        return listOfNotNull(single)
    }

    /**
     * Copies a shared stream into FlowPilot's cache and gives a FileProvider URI of the copy:
     * the sender's grant ends with the share activity (App decision ⚠).
     */
    fun keep(context: Context, item: SharedItem): SharedItem {
        val source = item.uri?.let(Uri::parse) ?: return item
        return runCatching {
            val resolver = context.contentResolver
            val name = displayName(context, source) ?: "shared"
            val dir = File(context.cacheDir, "shared/${System.currentTimeMillis()}").apply { mkdirs() }
            val file = File(dir, name.replace('/', '_'))
            resolver.openInputStream(source)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            item.copy(uri = uri.toString(), mimeType = resolver.getType(source) ?: item.mimeType)
        }.getOrDefault(item)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    /** Removes copies of shared content older than a day. */
    fun prune(context: Context) {
        val limit = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        File(context.cacheDir, "shared").listFiles()?.filter { it.lastModified() < limit }?.forEach { it.deleteRecursively() }
    }
}

/** Share target of Content shared: hands what another app shares to a waiting fiber. */
class ShareTargetActivity : Activity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val raw = AndroidShare.items(intent)
        val hub = ShareHub.shared
        AndroidShare.choose(this, hub.shareTargets(raw)) { target ->
            if (target == null) {
                finish()
                return@choose
            }
            val context = applicationContext
            scope.launch {
                val items = withContext(Dispatchers.IO) {
                    AndroidShare.prune(context)
                    raw.map { AndroidShare.keep(context, it) }
                }
                hub.deliverShare(target.id, items)
                finish()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * Content source of Content offer: another app's ACTION_GET_CONTENT goes to a waiting fiber and is
 * answered with what that fiber's Content offer result gives.
 */
class ContentOfferActivity : Activity() {
    private val scope = MainScope()
    private var request: ContentRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val requested = intent.type ?: "*/*"
        val hub = ShareHub.shared
        AndroidShare.choose(this, hub.offerTargets(requested)) { target ->
            if (target == null) {
                setResult(RESULT_CANCELED)
                finish()
                return@choose
            }
            val pending = ContentRequest(requested)
            request = pending
            if (!hub.deliverRequest(target.id, pending)) {
                setResult(RESULT_CANCELED)
                finish()
                return@choose
            }
            scope.launch {
                val offered = pending.await()
                if (offered == null) {
                    setResult(RESULT_CANCELED)
                } else {
                    var flags = offered.flags
                    var uri = Uri.parse(offered.uri)
                    if (uri.scheme == null || uri.scheme == "file") {
                        // files are handed through FileProvider, readable by the requesting app (App decision ⚠)
                        val file = File(uri.path ?: offered.uri)
                        uri = FileProvider.getUriForFile(this@ContentOfferActivity, "$packageName.files", file)
                        flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
                    }
                    val type = offered.mimeType ?: contentResolver.getType(uri)
                    val data = Intent().setDataAndType(uri, type).addFlags(flags)
                    data.clipData = ClipData.newRawUri(null, uri)
                    setResult(RESULT_OK, data)
                }
                finish()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        // the requesting app is gone or the user left: the fiber's Content offer result finds no request
        if (isFinishing) request?.complete(null)
        super.onDestroy()
    }
}

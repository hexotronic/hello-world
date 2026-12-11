package app.flowpilot.ui.dialog

import android.accounts.AccountManager
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityOptionsCompat
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.android.AndroidIntents
import app.flowpilot.engine.BlockFailure
import java.io.File

/**
 * Shows the system screen of a [DialogRequest.SystemPick] (account chooser, document picker) and
 * answers with [DialogResult.Picked]; nothing of FlowPilot's own is drawn.
 */
@Composable
internal fun SystemPicker(request: DialogRequest.SystemPick, storageRoot: File, onAnswer: (DialogResult) -> Unit) {
    val context = LocalContext.current
    var launched by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (request is DialogRequest.ActivityStart) {
            // App decision?: every result counts, the block decides by the result code
            onAnswer(AndroidIntents.result(result.resultCode, result.data))
            return@rememberLauncherForActivityResult
        }
        val data = result.data
        val picked = if (result.resultCode == Activity.RESULT_OK && data != null) {
            runCatching { SystemPicks.answer(context, request, data, storageRoot) }.getOrNull()
        } else {
            null
        }
        onAnswer(picked ?: DialogResult.Cancelled)
    }
    LaunchedEffect(Unit) {
        if (launched) return@LaunchedEffect
        launched = true
        try {
            if (request is DialogRequest.ActivityStart) {
                val options = AndroidIntents.options(context, request.options)
                launcher.launch(AndroidIntents.build(context, request.intent), options?.let(::BundleOptions))
            } else {
                launcher.launch(SystemPicks.intent(request))
            }
        } catch (_: ActivityNotFoundException) {
            onAnswer(DialogResult.Cancelled)
        } catch (_: SecurityException) {
            onAnswer(DialogResult.Cancelled)
        } catch (_: BlockFailure) {
            onAnswer(DialogResult.Cancelled)
        }
    }
}

/** Launch options given as a bundle of ActivityOptions keys (App decision?). */
private class BundleOptions(private val bundle: Bundle) : ActivityOptionsCompat() {
    override fun toBundle(): Bundle = bundle
}

internal object SystemPicks {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    fun intent(request: DialogRequest.SystemPick): Intent = when (request) {
        is DialogRequest.ActivityStart -> error("started with AndroidIntents")
        is DialogRequest.AccountPick -> AccountManager.newChooseAccountIntent(
            null, null, request.accountType?.let { arrayOf(it) }, null, null, null, null,
        )
        is DialogRequest.ContentPick -> Intent(
            if (request.persistent) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_GET_CONTENT,
        ).addCategory(Intent.CATEGORY_OPENABLE).setType(request.mimeType ?: "*/*")
        is DialogRequest.FilePick -> when {
            request.directory -> Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            request.allowNew -> Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mimeOf(request.extension))
                .putExtra(Intent.EXTRA_TITLE, request.extension?.let { "new.$it" } ?: "new")
            else -> Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mimeOf(request.extension))
        }
    }

    fun answer(context: Context, request: DialogRequest.SystemPick, data: Intent, storageRoot: File): DialogResult? =
        when (request) {
            is DialogRequest.ActivityStart -> AndroidIntents.result(Activity.RESULT_OK, data)
            is DialogRequest.AccountPick -> {
                val name = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return null
                DialogResult.Picked(listOf(name, data.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)))
            }
            is DialogRequest.ContentPick -> {
                val uri = data.data ?: return null
                if (request.persistent) {
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
                DialogResult.Picked(listOf(uri.toString(), context.contentResolver.getType(uri) ?: request.mimeType))
            }
            is DialogRequest.FilePick -> {
                val uri = data.data ?: return null
                val path = path(uri, request.directory, storageRoot)
                if (path == null) {
                    // not a local file: keep access to the document itself
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
                }
                DialogResult.Picked(listOf(path ?: uri.toString()))
            }
        }

    /**
     * File system path of a document picked with the system picker, if it is on local storage
     * ("primary:Download/a.txt" → /storage/emulated/0/Download/a.txt, "1A2B-3C4D:x" →
     * /storage/1A2B-3C4D/x, "raw:/path" → /path); null otherwise.
     */
    fun path(uri: Uri, tree: Boolean, storageRoot: File): String? {
        val id = runCatching {
            if (tree) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
        }.getOrNull() ?: return null
        return documentPath(uri.authority, id, storageRoot)
    }

    fun documentPath(authority: String?, id: String, storageRoot: File): String? {
        if (id.startsWith("raw:")) return id.removePrefix("raw:")
        if (authority != EXTERNAL_STORAGE) return null
        val volume = id.substringBefore(':', "")
        val relative = id.substringAfter(':', "")
        val base = if (volume.equals("primary", ignoreCase = true)) storageRoot else File("/storage", volume.ifEmpty { return null })
        return if (relative.isEmpty()) base.path else File(base, relative).path
    }

    private fun mimeOf(extension: String?): String =
        extension?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase()) } ?: "*/*"
}

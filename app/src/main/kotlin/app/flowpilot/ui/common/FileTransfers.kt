package app.flowpilot.ui.common

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.flowpilot.data.FlowTransfer
import app.flowpilot.model.FlowFormatException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Reading and writing flow files picked by the user, and sharing them with other apps. */
object FileTransfers {
    /** Larger files aren't flows; refuse them instead of running out of memory. */
    private const val MAX_BYTES = 16 shl 20

    suspend fun readText(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't open $uri")
        input.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw FlowFormatException("File too large for a flow (over 16 MB)")
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    suspend fun writeText(context: Context, uri: Uri, text: String) = withContext(Dispatchers.IO) {
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Can't write $uri")
        output.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Opens the share sheet with [text] as the file [fileName] (in the cache, handed out by the FileProvider). */
    suspend fun share(context: Context, fileName: String, text: String, title: String) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // only the latest share is kept
            File(dir, fileName).apply { writeText(text) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(FlowTransfer.MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(fileName, uri)
        context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** The snackbar text after an import or restore. */
fun transferMessage(context: Context, result: app.flowpilot.data.TransferResult, restored: Boolean): String {
    val done = when {
        result.flows.size == 1 && !restored -> context.getString(app.flowpilot.R.string.transfer_imported_one, result.flows.single().title)
        restored -> context.resources.getQuantityString(app.flowpilot.R.plurals.transfer_restored, result.flows.size, result.flows.size)
        else -> context.resources.getQuantityString(app.flowpilot.R.plurals.transfer_imported, result.flows.size, result.flows.size)
    }
    if (result.failures.isEmpty()) return done
    return done + " " + context.resources.getQuantityString(
        app.flowpilot.R.plurals.transfer_skipped, result.failures.size, result.failures.size, result.failures.first(),
    )
}

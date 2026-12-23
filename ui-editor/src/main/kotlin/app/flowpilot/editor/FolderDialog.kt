package app.flowpilot.editor

import android.os.Build
import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What a [FolderDialog] lets the user pick. */
internal enum class FolderMode { FOLDER, FILE, BOTH }

/** Paths of the folder button in path fields. The fields hold templates: `{` starts an expression. */
internal object FolderPaths {
    /** The folder to open first for the [text] of a field: the folder it names, else the one around it, else [root]. */
    fun initial(text: String, root: File): File {
        if (text.isBlank()) return root
        val plain = text.trim().replace("\\{", "{").replace("\\}", "}")
        val file = if (plain.startsWith("/")) File(plain) else File(root, plain)
        return generateSequence(file) { it.parentFile }.firstOrNull { it.isDirectory && it.path != "/" } ?: root
    }

    /**
     * The new text of the field. With [keepName] the last level of [text] stays if it looks like a
     * file name (`photo.jpg`, `{now}.txt`); without one the path ends with `/`, so a name can follow.
     */
    fun pick(text: String, folder: File, keepName: Boolean): String {
        val path = escape(folder.path)
        if (!keepName) return path
        val name = lastLevel(text.trim())
        val isFile = (name.contains('.') || name.contains('{')) && name != "." && name != ".."
        return path + "/" + if (isFile) name else ""
    }

    /** [path] as template text: braces in names stay braces. */
    fun escape(path: String) = path.replace("{", "\\{").replace("}", "\\}")

    /** What follows the last `/` that isn't inside an expression. */
    private fun lastLevel(text: String): String {
        var depth = 0
        var start = 0
        text.forEachIndexed { i, c ->
            val escaped = i > 0 && text[i - 1] == '\\'
            when {
                c == '{' && !escaped -> depth++
                c == '}' && !escaped && depth > 0 -> depth--
                c == '/' && depth == 0 -> start = i + 1
            }
        }
        return text.substring(start)
    }
}

/** Chooser of a path field: opens folders and picks files by tapping, "Select folder" takes the open folder. */
@Composable
internal fun FolderDialog(label: String, text: String, mode: FolderMode, onPick: (File) -> Unit, onDismiss: () -> Unit) {
    val root = remember { Environment.getExternalStorageDirectory() }
    var folder by remember { mutableStateOf(FolderPaths.initial(text, root)) }
    // null while loading
    val entries by produceState<List<File>?>(null, folder) {
        value = null
        value = withContext(Dispatchers.IO) {
            folder.listFiles()?.filter { !it.isHidden && (mode != FolderMode.FOLDER || it.isDirectory) }
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).orEmpty()
        }
    }
    // throws while no storage volume is mounted
    val access = remember {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.picker_field_title, label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    folder.path,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
                if (!access) {
                    Text(
                        stringResource(R.string.folder_no_access),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    // apps can't read above the storage root
                    val parent = folder.parentFile?.takeIf { folder != root && it.canRead() }
                    if (parent != null) item { FolderRow(Icons.Default.ArrowUpward, stringResource(R.string.folder_parent)) { folder = parent } }
                    items(entries.orEmpty()) {
                        if (it.isDirectory) {
                            FolderRow(Icons.Default.Folder, it.name) { folder = it }
                        } else {
                            FolderRow(Icons.AutoMirrored.Filled.InsertDriveFile, it.name) { onPick(it) }
                        }
                    }
                    if (entries?.isEmpty() == true) {
                        item {
                            Text(
                                stringResource(if (mode == FolderMode.FOLDER) R.string.folder_empty else R.string.folder_empty_files),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { if (mode != FolderMode.FILE) TextButton(onClick = { onPick(folder) }) { Text(stringResource(R.string.folder_select)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.picker_cancel)) } },
    )
}

@Composable
private fun FolderRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

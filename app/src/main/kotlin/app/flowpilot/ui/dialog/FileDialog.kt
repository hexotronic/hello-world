package app.flowpilot.ui.dialog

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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.flowpilot.R
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import java.io.File

/**
 * In-app file chooser of File pick? (Automate has its own as well): folders first, then the files
 * with the wanted extension; optionally a new file name or the current folder can be picked.
 * Answers [DialogResult.Picked] with the absolute path.
 */
@Composable
internal fun FileDialog(request: DialogRequest.FilePick, root: File, onAnswer: (DialogResult) -> Unit) {
    var path by rememberSaveable {
        val initial = request.initialPath?.let(::File)
        val start = when {
            initial == null -> root
            initial.isDirectory -> initial
            else -> initial.parentFile?.takeIf { it.isDirectory } ?: root
        }
        mutableStateOf(start.path)
    }
    var newName by rememberSaveable { mutableStateOf(request.initialPath?.let(::File)?.takeIf { it.isFile }?.name.orEmpty()) }
    val folder = File(path)
    val entries = remember(path) { entries(folder, request) }
    val extension = request.extension?.lowercase()

    Text(
        folder.path,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.StartEllipsis,
    )
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
        val parent = folder.parentFile
        if (parent != null) {
            item(key = "..") {
                EntryRow(Icons.Default.ArrowUpward, stringResource(R.string.dialog_parent_folder)) { path = parent.path }
            }
        }
        if (entries.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.dialog_empty_folder),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        items(entries, key = { it.name }) { file ->
            if (file.isDirectory) {
                EntryRow(Icons.Default.Folder, file.name) { path = file.path }
            } else {
                EntryRow(Icons.AutoMirrored.Filled.InsertDriveFile, file.name) { onAnswer(DialogResult.Picked(listOf(file.path))) }
            }
        }
    }
    HorizontalDivider()
    when {
        request.directory -> Buttons(
            onCancel = { onAnswer(DialogResult.Cancelled) },
            ok = { onAnswer(DialogResult.Picked(listOf(folder.path))) },
            okText = stringResource(R.string.dialog_select_folder),
        )
        request.allowNew -> {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it.replace('/', '_') },
                label = { Text(stringResource(R.string.dialog_new_file)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Buttons(
                onCancel = { onAnswer(DialogResult.Cancelled) },
                ok = {
                    val name = newName.trim().let { n ->
                        if (extension != null && !n.lowercase().endsWith(".$extension")) "$n.$extension" else n
                    }
                    onAnswer(DialogResult.Picked(listOf(File(folder, name).path)))
                },
                okEnabled = newName.isNotBlank(),
            )
        }
        else -> Buttons(onCancel = { onAnswer(DialogResult.Cancelled) }, ok = null)
    }
}

/** Visible folders, then (for file picks) files with the wanted extension, each sorted by name. */
internal fun entries(folder: File, request: DialogRequest.FilePick): List<File> {
    val extension = request.extension?.lowercase()
    val all = folder.listFiles()?.filter { !it.isHidden }.orEmpty()
    val folders = all.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
    if (request.directory) return folders
    val files = all.filter { it.isFile && (extension == null || it.extension.lowercase() == extension) }
        .sortedBy { it.name.lowercase() }
    return folders + files
}

@Composable
private fun EntryRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

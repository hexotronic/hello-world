package app.flowpilot.editor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.flowpilot.engine.ParamPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.atan
import kotlin.math.roundToInt

/** An entry of a field's pick list: [value] goes into the field, [detail] is shown below the label. */
internal data class FieldOption(val label: String, val value: String, val detail: String = value)

/** The entries of [picker], loaded off the main thread. */
internal fun fieldOptions(context: Context, picker: ParamPicker): List<FieldOption> = when (picker) {
    ParamPicker.PACKAGE -> {
        val pm = context.packageManager
        installedApps(pm)
            .map { FieldOption(it.loadLabel(pm).toString().ifBlank { it.packageName }, it.packageName) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }
    ParamPicker.CAMERA -> cameras(context)
    // browsed step by step in FolderDialog
    ParamPicker.FOLDER, ParamPicker.FILE_FOLDER -> emptyList()
}

/** The cameras apps can open. Reading these properties needs no permission. */
private fun cameras(context: Context): List<FieldOption> {
    val manager = context.getSystemService(CameraManager::class.java) ?: return emptyList()
    val facings = manager.cameraIdList.map { it to manager.getCameraCharacteristics(it) }
    return facings.map { (id, c) ->
        val facing = c.get(CameraCharacteristics.LENS_FACING)
        val same = facings.filter { it.second.get(CameraCharacteristics.LENS_FACING) == facing }
        val name = context.getString(
            when (facing) {
                CameraCharacteristics.LENS_FACING_BACK -> R.string.camera_back
                CameraCharacteristics.LENS_FACING_FRONT -> R.string.camera_front
                else -> R.string.camera_external
            },
        )
        val pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { it.width.toLong() * it.height / 1e6 }
        val details = listOfNotNull(
            context.getString(R.string.camera_id, id),
            pixels?.let { String.format(Locale.ROOT, "%.0f MP", it) },
            fieldOfView(c)?.let { context.getString(R.string.camera_view, it) },
            if (c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) context.getString(R.string.camera_flash) else null,
        )
        FieldOption(if (same.size > 1) "$name ${same.indexOfFirst { it.first == id } + 1}" else name, id, details.joinToString(" · "))
    }
}

/** Horizontal angle of view in degrees at the shortest focal length: tells wide and tele cameras apart. */
private fun fieldOfView(c: CameraCharacteristics): Int? {
    val width = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return null
    val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?.takeIf { it > 0 } ?: return null
    return Math.toDegrees(2 * atan(width / (2.0 * focal))).roundToInt()
}

private fun installedApps(pm: PackageManager): List<ApplicationInfo> =
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(0)
    }

/**
 * List dialog of a text field with a [ParamPicker], opened by the arrow inside the field (video
 * V12): title "<label>…", a search button, entries with icon, name and value, and Cancel.
 */
@Composable
internal fun ParamPickerDialog(label: String, picker: ParamPicker, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val options by produceState<List<FieldOption>?>(null, picker) {
        value = withContext(Dispatchers.Default) { runCatching { fieldOptions(context, picker) }.getOrDefault(emptyList()) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            if (searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.picker_field_search)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.picker_field_title, label),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { searching = true }) {
                        Icon(Icons.Default.Search, contentDescription = stringResource(R.string.picker_field_search))
                    }
                }
            }
        },
        text = {
            val all = options
            when {
                all == null -> Text(stringResource(R.string.picker_loading))
                else -> {
                    val shown = if (query.isBlank()) {
                        all
                    } else {
                        all.filter { it.label.contains(query.trim(), ignoreCase = true) || it.value.contains(query.trim(), ignoreCase = true) }
                    }
                    if (shown.isEmpty()) {
                        Text(stringResource(R.string.picker_field_none))
                    } else {
                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(shown, key = { it.value }) { option ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { onPick(option.value) }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OptionIcon(picker, option)
                                    Column(Modifier.padding(start = 14.dp)) {
                                        Text(option.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            option.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.picker_cancel)) } },
    )
}

/** "Back camera" for the camera id in the field; null for anything else. */
@Composable
internal fun cameraName(id: String): String? {
    val context = LocalContext.current
    val names by produceState<List<FieldOption>>(emptyList(), context) {
        value = withContext(Dispatchers.Default) { runCatching { fieldOptions(context, ParamPicker.CAMERA) }.getOrDefault(emptyList()) }
    }
    return names.firstOrNull { it.value == id }?.label
}

/** The app icon of a package entry, loaded lazily; a generic icon until then or without one. */
@Composable
private fun OptionIcon(picker: ParamPicker, option: FieldOption) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, option.value) {
        value = withContext(Dispatchers.Default) {
            when (picker) {
                ParamPicker.PACKAGE -> runCatching {
                    context.packageManager.getApplicationIcon(option.value).toBitmap(96, 96).asImageBitmap()
                }.getOrNull()
                else -> null
            }
        }
    }
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.size(36.dp))
        } else {
            Icon(
                if (picker == ParamPicker.CAMERA) Icons.Default.PhotoCamera else Icons.Default.Android,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline)
        }
    }
}

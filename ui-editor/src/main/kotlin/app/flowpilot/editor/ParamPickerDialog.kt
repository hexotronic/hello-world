package app.flowpilot.editor

import android.content.Context
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.speech.tts.TextToSpeech
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.IntentCompat
import java.nio.charset.Charset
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
data class FieldOption(val label: String, val value: String, val detail: String = value)

/** Entries only the app knows (flows, accounts); the app provides them around the editor. */
val LocalFieldOptions = staticCompositionLocalOf<suspend (ParamPicker) -> List<FieldOption>> { { emptyList() } }

/** The entries of [picker] that come from Android, loaded off the main thread. */
internal fun fieldOptions(context: Context, picker: ParamPicker): List<FieldOption> = when (picker) {
    ParamPicker.PACKAGE -> {
        val pm = context.packageManager
        installedApps(pm)
            .map { FieldOption(it.loadLabel(pm).toString().ifBlank { it.packageName }, it.packageName) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }
    ParamPicker.CAMERA -> cameras(context)
    // browsed step by step in FolderDialog
    ParamPicker.FOLDER, ParamPicker.FILE_FOLDER, ParamPicker.FILE, ParamPicker.PATH -> emptyList()
    // chosen in another app, see rememberContactPicker
    ParamPicker.PHONE, ParamPicker.EMAIL, ParamPicker.SOUND -> emptyList()
    // LocalFieldOptions
    ParamPicker.FLOW, ParamPicker.FLOW_BEGINNING, ParamPicker.ACCOUNT, ParamPicker.AI_MODEL -> emptyList()
    ParamPicker.CHANNEL -> context.getSystemService(NotificationManager::class.java).notificationChannels
        .map { FieldOption(it.name.toString().ifBlank { it.id }, it.id) }
    ParamPicker.LANGUAGE -> Locale.getAvailableLocales().asSequence()
        .filter { it.language.isNotEmpty() && it.variant.isEmpty() && it.script.isEmpty() }
        .map { FieldOption(it.displayName, it.toLanguageTag()) }
        .distinctBy { it.value }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        .toList()
    ParamPicker.CHARSET -> (COMMON_CHARSETS + Charset.availableCharsets().keys).distinct().map(::plainOption)
    ParamPicker.MIME_TYPE -> MIME_TYPES.map(::plainOption)
    ParamPicker.TTS_ENGINE -> context.packageManager.let { pm ->
        pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .map { FieldOption(it.loadLabel(pm).toString(), it.serviceInfo.packageName) }
    }
    ParamPicker.INPUT_METHOD -> context.getSystemService(InputMethodManager::class.java).inputMethodList
        .map { FieldOption(it.loadLabel(context.packageManager).toString(), it.id) }
    ParamPicker.WIFI -> wifiNetworks(context)
    ParamPicker.CALENDAR -> calendars(context)
}

private fun plainOption(value: String) = FieldOption(value, value, "")

private val COMMON_CHARSETS = listOf("UTF-8", "UTF-16", "ISO-8859-1", "ISO-8859-15", "windows-1252", "US-ASCII")

private val MIME_TYPES = listOf(
    "*/*", "text/*", "image/*", "audio/*", "video/*", "text/plain", "text/html", "text/csv", "text/x-vcard", "text/calendar",
    "image/jpeg", "image/png", "image/webp", "image/gif", "audio/mpeg", "audio/mp4", "audio/ogg", "audio/x-wav", "video/mp4",
    "application/json", "application/xml", "application/pdf", "application/zip", "application/octet-stream",
    "application/x-www-form-urlencoded", "multipart/form-data", "application/vnd.android.package-archive",
)

/** Networks of the last scan, strongest first; empty without the location privilege or with location off. */
@SuppressLint("MissingPermission")
private fun wifiNetworks(context: Context): List<FieldOption> {
    val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return emptyList()
    return wifi.scanResults.orEmpty().sortedByDescending { it.level }.mapNotNull { result ->
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.wifiSsid?.toString()?.removeSurrounding("\"")
        } else {
            @Suppress("DEPRECATION")
            result.SSID
        }
        name?.takeIf { it.isNotBlank() }?.let { FieldOption(it, it, "${result.level} dBm") }
    }.distinctBy { it.value }
}

private fun calendars(context: Context): List<FieldOption> {
    val columns = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME)
    return context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, columns, null, null, null)?.use { c ->
        buildList {
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, c.getLong(0)).toString()
                add(FieldOption(c.getString(1) ?: uri, uri, c.getString(2).orEmpty()))
            }
        }
    }.orEmpty()
}

/**
 * Opens the system's own chooser of a [picker] for contacts or sounds; null for the other pickers.
 * The contacts app grants access to the chosen entry only, so no contacts privilege is needed.
 */
@Composable
internal fun rememberSystemPicker(picker: ParamPicker?, onPick: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val currentOnPick by rememberUpdatedState(onPick)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) return@rememberLauncherForActivityResult
        if (picker == ParamPicker.SOUND) {
            // no URI = "None" was chosen
            currentOnPick(
                IntentCompat.getParcelableExtra(data, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)?.toString().orEmpty(),
            )
        } else {
            val uri = data.data ?: return@rememberLauncherForActivityResult
            // the number and the address are both in the DATA1 column
            runCatching {
                context.contentResolver.query(uri, arrayOf(ContactsContract.Data.DATA1), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()?.let { currentOnPick(it) }
        }
    }
    val intent = when (picker) {
        ParamPicker.PHONE -> Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        ParamPicker.EMAIL -> Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Email.CONTENT_URI)
        ParamPicker.SOUND -> Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
        else -> return null
    }
    return {
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.picker_no_app, Toast.LENGTH_LONG).show()
        }
    }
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
internal fun ParamPickerDialog(
    label: String,
    /** null: the entries are [values], the suggestions of the field. */
    picker: ParamPicker?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    values: List<String> = emptyList(),
) {
    val fromApp = LocalFieldOptions.current
    val context = LocalContext.current
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val options by produceState<List<FieldOption>?>(null, picker) {
        val loaded = withContext(Dispatchers.Default) {
            runCatching {
                if (picker == null) values.map(::plainOption) else {
                    val own = fromApp(picker)
                    // the voice models are in one list with the phone's speech engines
                    if (own.isEmpty() || picker == ParamPicker.TTS_ENGINE) own + fieldOptions(context, picker) else own
                }
            }.getOrDefault(emptyList())
        }
        // never while the dialog is being composed: Compose would miss the change and go on showing "Loading"
        withContext(Dispatchers.Main) { value = loaded }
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
                        Text(
                            stringResource(
                                when (picker) {
                                    ParamPicker.WIFI -> R.string.picker_none_wifi
                                    ParamPicker.CALENDAR -> R.string.picker_none_calendar
                                    ParamPicker.ACCOUNT -> R.string.picker_none_account
                                    ParamPicker.AI_MODEL -> R.string.picker_none_ai_model
                                    else -> R.string.picker_field_none
                                },
                            ),
                        )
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
                                    val icon = picker == ParamPicker.PACKAGE || picker == ParamPicker.CAMERA || picker == ParamPicker.TTS_ENGINE
                                    if (icon) OptionIcon(picker, option)
                                    Column(Modifier.padding(start = if (icon) 14.dp else 0.dp)) {
                                        Text(option.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (option.detail.isNotEmpty()) Text(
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
private fun OptionIcon(picker: ParamPicker?, option: FieldOption) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, option.value) {
        value = withContext(Dispatchers.Default) {
            when (picker) {
                ParamPicker.PACKAGE, ParamPicker.TTS_ENGINE -> runCatching {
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

package app.flowpilot.ui.dialog

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.flowpilot.R
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.NdefCodec
import app.flowpilot.blocks.NfcContent
import java.io.IOException

/** Why writing a tag failed, shown in the NFC write dialog. */
internal enum class NfcWriteError { NOT_NDEF, READ_ONLY, TOO_SMALL, LOST }

/** The NDEF message bytes NFC tag write? puts on each tag: the records plus FlowPilot's AAR at the end. */
internal fun nfcMessage(request: DialogRequest.NfcWrite, packageName: String): ByteArray =
    NdefCodec.encode(if (request.appRecord) request.records + NdefCodec.applicationRecord(packageName) else request.records)

/** Writes [bytes] to [tag]; null on success. Runs on the NFC reader thread. */
internal fun writeTag(tag: Tag, bytes: ByteArray): NfcWriteError? {
    val message = try {
        NdefMessage(bytes)
    } catch (_: FormatException) {
        return NfcWriteError.NOT_NDEF
    }
    return try {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            ndef.use {
                it.connect()
                when {
                    !it.isWritable -> NfcWriteError.READ_ONLY
                    it.maxSize < bytes.size -> NfcWriteError.TOO_SMALL
                    else -> {
                        it.writeNdefMessage(message)
                        null
                    }
                }
            }
        } else {
            val formatable = NdefFormatable.get(tag) ?: return NfcWriteError.NOT_NDEF
            formatable.use {
                it.connect()
                it.format(message)
            }
            null
        }
    } catch (_: IOException) {
        NfcWriteError.LOST
    } catch (_: FormatException) {
        NfcWriteError.NOT_NDEF
    } catch (_: SecurityException) {
        NfcWriteError.LOST
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * NFC tag write? (RESEARCH §40): reader mode while the dialog is shown; every tag held to the
 * device gets the content. Done answers the id of the last written tag.
 */
@Composable
internal fun NfcWriteDialog(request: DialogRequest.NfcWrite, onAnswer: (DialogResult) -> Unit) {
    val context = LocalContext.current
    val adapter = remember { runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull() }
    val bytes = remember(request) { nfcMessage(request, context.packageName) }
    var written by remember { mutableIntStateOf(0) }
    var lastId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<NfcWriteError?>(null) }
    var enabled by remember { mutableStateOf(adapter?.isEnabled == true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(adapter, lifecycle) {
        val activity = context.activity()
        val callback = NfcAdapter.ReaderCallback { tag ->
            val result = writeTag(tag, bytes)
            // state is read by Compose on the main thread; snapshot writes are thread-safe
            if (result == null) {
                written += 1
                lastId = NfcContent.hex(tag.id ?: ByteArray(0))
                error = null
            } else {
                error = result
            }
        }
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NFC_BARCODE
        fun start() {
            enabled = adapter?.isEnabled == true
            if (activity != null && adapter != null && enabled) runCatching { adapter.enableReaderMode(activity, callback, flags, null) }
        }
        fun stop() {
            if (activity != null && adapter != null) runCatching { adapter.disableReaderMode(activity) }
        }
        // reader mode only works while the activity is resumed
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> start()
                Lifecycle.Event.ON_PAUSE -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }

    val status = when {
        adapter == null -> stringResource(R.string.dialog_nfc_missing)
        !enabled -> stringResource(R.string.dialog_nfc_off)
        else -> stringResource(R.string.dialog_nfc_hold)
    }
    Text(status, style = MaterialTheme.typography.bodyLarge)
    if (written > 0) Text(stringResource(R.string.dialog_nfc_written, written), style = MaterialTheme.typography.bodyMedium)
    error?.let {
        val text = when (it) {
            NfcWriteError.NOT_NDEF -> R.string.dialog_nfc_error_not_ndef
            NfcWriteError.READ_ONLY -> R.string.dialog_nfc_error_read_only
            NfcWriteError.TOO_SMALL -> R.string.dialog_nfc_error_too_small
            NfcWriteError.LOST -> R.string.dialog_nfc_error_lost
        }
        Text(stringResource(text), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
    if (adapter != null && !enabled) {
        TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } }) {
            Text(stringResource(R.string.dialog_nfc_settings))
        }
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { onAnswer(DialogResult.Text(lastId.orEmpty())) },
        okEnabled = written > 0,
        okText = stringResource(R.string.dialog_nfc_done),
    )
}

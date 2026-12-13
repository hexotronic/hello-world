package app.flowpilot.ui.dialog

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.security.KeyChain
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import javax.security.auth.x500.X500Principal

/**
 * Keychain credentials pick: shows the system's key and certificate chooser (KeyChain) and
 * answers with the chosen alias, or [DialogResult.Cancelled] when none was chosen.
 */
@Composable
internal fun KeychainPicker(request: DialogRequest.KeychainPick, onAnswer: (DialogResult) -> Unit) {
    val activity = LocalContext.current as? Activity
    var launched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (launched) return@LaunchedEffect
        launched = true
        if (activity == null) {
            onAnswer(DialogResult.Cancelled)
            return@LaunchedEffect
        }
        val main = Handler(Looper.getMainLooper())
        val issuers = request.issuers.mapNotNull { runCatching { X500Principal(it) }.getOrNull() }
        try {
            KeyChain.choosePrivateKeyAlias(
                activity,
                { alias -> main.post { onAnswer(alias?.let { DialogResult.Text(it) } ?: DialogResult.Cancelled) } },
                request.keyTypes.map { it.uppercase() }.toTypedArray().takeIf { it.isNotEmpty() },
                issuers.toTypedArray<java.security.Principal>().takeIf { it.isNotEmpty() },
                null,
                request.alias,
            )
        } catch (_: RuntimeException) {
            onAnswer(DialogResult.Cancelled)
        }
    }
}

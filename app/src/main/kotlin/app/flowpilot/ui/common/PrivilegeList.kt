package app.flowpilot.ui.common

import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.flowpilot.editor.style.neonCheckboxColors
import app.flowpilot.runtime.Privilege
import app.flowpilot.runtime.Privileges
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope

/**
 * Privileges with a check box each, like Automate's "Privileges" list: checked = granted. Tapping
 * opens the system screen (or permission dialog); the state is re-read when the app resumes.
 */
@Composable
fun PrivilegeList(privileges: List<Privilege>, showHelp: Boolean = false, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = remember { mutableStateMapOf<Privilege, Boolean?>() }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh, privileges) {
        for (p in privileges) status[p] = runCatching { Privileges.status(context, p) }.getOrNull()
    }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    fun openSettings(p: Privilege) {
        try {
            val intent = Privileges.requestIntent(context, p)
            if (intent == null) scope.launch { refresh++ } else settingsLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            scope.launch { refresh++ }
        } catch (_: IllegalStateException) {
            // Shizuku stopped between the status check and the request
            scope.launch { refresh++ }
        }
    }

    var asked by remember { mutableStateOf<Privilege?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refresh++
        // denied for good (or restricted on a sideloaded install): continue in the app's settings
        val p = asked
        if (p != null && result.values.any { !it }) openSettings(p)
        asked = null
    }

    fun request(p: Privilege) {
        val missing = Privileges.runtimePermissions(p).filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            asked = p
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        openSettings(p)
    }

    Column(modifier) {
        for (p in privileges) {
            val granted = status[p]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = granted != null) { request(p) }
                    .padding(vertical = 2.dp),
            ) {
                Checkbox(checked = granted != false, enabled = granted != null, onCheckedChange = { request(p) }, colors = neonCheckboxColors())
                Column(Modifier.padding(start = 4.dp)) {
                    Text(stringResource(p.label), style = MaterialTheme.typography.bodyLarge)
                    if (showHelp) {
                        Text(
                            stringResource(p.help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

package com.hexotronic.fluxplayer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.player.ClipExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hexotronic.fluxplayer.data.MediaRepository
import com.hexotronic.fluxplayer.net.StreamResolver
import com.hexotronic.fluxplayer.ui.home.HomeScreen
import com.hexotronic.fluxplayer.ui.theme.FluxTheme

class MainActivity : ComponentActivity() {

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.hexotronic.fluxplayer.lan.LanManager.ensureStarted(this)
        com.hexotronic.fluxplayer.lan.FluxLinkService.sync(this)
        setContent {
            FluxTheme {
                HomeScreen(onOpenFile = { launchPicker() })
                clipRetry?.let { p ->
                    AlertDialog(
                        onDismissRequest = { clipRetry = null },
                        title = { Text("Ausschnitt nicht fertig gespeichert") },
                        text = { Text("„${p.name}“ wurde nicht fertig gespeichert – die App wurde dabei beendet oder ist abgestürzt. Die halbe Datei ist gelöscht.") },
                        confirmButton = { TextButton(onClick = { clipRetry = null; redoClip(p) }) { Text("Neu speichern") } },
                        dismissButton = { TextButton(onClick = { clipRetry = null }) { Text("Nicht nötig") } }
                    )
                }
            }
        }
        // nach einem Absturz beim „Ausschnitt speichern“: halbe Datei weg, erneut anbieten
        lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) { ClipExport.recover(this@MainActivity) }
            if (p != null) clipRetry = p
        }
    }

    private var clipRetry by mutableStateOf<ClipExport.Pending?>(null)

    // VPN-Status beobachten, solange die App sichtbar ist (Anzeige oben, Hinweis bei Änderung)
    override fun onStart() {
        super.onStart()
        com.hexotronic.fluxplayer.net.VpnMonitor.start(this)
    }

    override fun onStop() {
        com.hexotronic.fluxplayer.net.VpnMonitor.stop()
        super.onStop()
    }

    private fun redoClip(p: ClipExport.Pending) {
        Toast.makeText(this, "Ausschnitt wird gespeichert …", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ClipExport.redo(applicationContext, p, { false }) {} } }
            r.onSuccess { Toast.makeText(this@MainActivity, "Ausschnitt gespeichert unter ${it.location}: ${it.name}", Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(this@MainActivity, it.message ?: "Speichern fehlgeschlagen", Toast.LENGTH_LONG).show() }
        }
    }

    private fun launchPicker() {
        try {
            openFile.launch(
                arrayOf(
                    "video/*", "audio/*", "application/x-mpegurl", "audio/x-mpegurl",
                    "application/vnd.apple.mpegurl", "audio/x-scpls", "application/octet-stream"
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun openUri(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        val name = MediaRepository.displayName(this, uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in StreamResolver.PLAYLIST_EXT) {
            PlayerActivity.playUrl(this, uri.toString())
        } else {
            PlayerActivity.playEntries(this, listOf(MediaEntry(uri.toString(), name)), 0)
        }
    }
}

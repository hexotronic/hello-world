package com.hexotronic.fluxplayer

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.lan.FluxAccessibilityService
import com.hexotronic.fluxplayer.lan.ScreenShare
import com.hexotronic.fluxplayer.ui.theme.FluxTheme

/**
 * Zustimmung für „Bildschirm teilen“ bzw. „wird ferngesteuert“: erst die eigene Frage (bei Anfragen von außen),
 * dann die Android-Freigabe für die Bildschirmaufnahme.
 */
class RemoteConsentActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_FROM = "from"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_CONTROL = "control"

        /** Ein anderes Gerät fragt nach Fernsteuerung. */
        fun request(context: Context, from: String): Intent = Intent(context, RemoteConsentActivity::class.java)
            .putExtra(EXTRA_MODE, "request").putExtra(EXTRA_FROM, from)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Selbst den Bildschirm mit einem Gerät teilen (optional mit Steuerung). */
        fun share(context: Context, deviceId: String, deviceName: String, control: Boolean): Intent = Intent(context, RemoteConsentActivity::class.java)
            .putExtra(EXTRA_MODE, "share").putExtra(EXTRA_DEVICE, deviceId).putExtra(EXTRA_FROM, deviceName).putExtra(EXTRA_CONTROL, control)
    }

    private var decided = false
    private lateinit var mode: String
    private lateinit var from: String
    private var control = false

    private val capture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        decided = true
        if (r.resultCode == RESULT_OK && data != null) {
            ScreenShare.consented(applicationContext, r.resultCode, data, from, control, if (mode == "share") intent.getStringExtra(EXTRA_DEVICE) else null)
        } else {
            ScreenShare.deny("Die Bildschirmaufnahme wurde am Handy nicht erlaubt.")
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra(EXTRA_MODE) ?: "request"
        from = intent.getStringExtra(EXTRA_FROM) ?: "Gerät"
        control = if (mode == "share") intent.getBooleanExtra(EXTRA_CONTROL, false) else true
        if (mode == "share" && savedInstanceState == null) {
            startCapture()
            return
        }
        setContent {
            FluxTheme {
                var accessibility by remember { mutableStateOf(FluxAccessibilityService.isEnabled(this)) }
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text("Fernsteuerung") },
                    text = {
                        Column {
                            Text("„$from“ möchte den Bildschirm dieses Handys sehen und es steuern.")
                            Text(
                                "Nur erlauben, wenn du das selbst angefordert hast. Geteilt wird der ganze Bildschirm, auch andere Apps. " +
                                    "Beenden jederzeit über die Benachrichtigung.",
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)
                            )
                            if (!accessibility) {
                                Text(
                                    "Damit „$from“ auch tippen und wischen kann, einmalig unter Bedienungshilfen „FluxPlayer Fernsteuerung“ einschalten " +
                                        "(bei Android 13+ ggf. vorher in den App-Infos ⋮ → „Eingeschränkte Einstellungen zulassen“). Ohne: nur ansehen.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)
                                )
                                TextButton(onClick = { FluxAccessibilityService.openSettings(this@RemoteConsentActivity) }) { Text("Bedienungshilfe öffnen") }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { accessibility = FluxAccessibilityService.isEnabled(this); startCapture() }) { Text("Erlauben") } },
                    dismissButton = {
                        TextButton(onClick = {
                            decided = true
                            ScreenShare.deny()
                            finish()
                        }) { Text("Ablehnen") }
                    }
                )
            }
        }
    }

    private fun startCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            // Android 14+: sonst kann im System-Dialog „Eine App“ gewählt werden – dann sieht das andere Gerät nur
            // diese App (schwarz, sobald sie im Hintergrund ist) und Klicks landen an der falschen Stelle
            val i = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            } else mpm.createScreenCaptureIntent()
            capture.launch(i)
        } catch (e: Exception) {
            decided = true
            ScreenShare.deny("Bildschirmaufnahme wird auf diesem Gerät nicht unterstützt.")
            finish()
        }
    }

    override fun onDestroy() {
        if (!decided && mode == "request" && isFinishing) ScreenShare.deny()
        super.onDestroy()
    }
}

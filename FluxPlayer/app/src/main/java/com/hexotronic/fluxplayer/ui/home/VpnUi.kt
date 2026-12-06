package com.hexotronic.fluxplayer.ui.home

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.net.VpnMonitor
import com.hexotronic.fluxplayer.net.VpnState
import com.hexotronic.fluxplayer.ui.theme.Accent
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date

/** Grün für „VPN verbunden“ */
val VpnGreen = Color(0xFF3DDC84)

/** Einstellungen der VPN-Anzeige, die mehrere Bildschirme gleichzeitig zeigen (Startseite, Einstellungen) */
object VpnUiState {
    var badge by mutableStateOf<String?>(null)
    var onlyWeb by mutableStateOf<Boolean?>(null)
    fun badge(p: Prefs): String = badge ?: p.vpnBadge.also { badge = it }
    fun onlyWeb(p: Prefs): Boolean = onlyWeb ?: p.vpnOnlyWeb.also { onlyWeb = it }
}

fun vpnBadgeText(st: VpnState): String = if (!st.on) "Kein VPN" else if (st.label == "VPN") "VPN" else "VPN · ${st.label}"

/** Anzeige oben auf der Startseite („VPN · Tailscale“ grün / „Kein VPN“) – Tippen öffnet Details und Einstellung */
@Composable
fun VpnChip(onClick: () -> Unit) {
    val context = LocalContext.current
    val p = remember { Prefs(context) }
    val st by VpnMonitor.state.collectAsState()
    val mode = VpnUiState.badge(p)
    if (mode == "off" || (mode == "on" && !st.on)) return
    AssistChip(
        onClick = onClick,
        label = { Text(vpnBadgeText(st), maxLines = 1) },
        leadingIcon = { Icon(if (st.on) Icons.Rounded.GppGood else Icons.Rounded.GppMaybe, null, Modifier.size(18.dp)) },
        colors = AssistChipDefaults.assistChipColors(
            labelColor = if (st.on) VpnGreen else MaterialTheme.colorScheme.onSurfaceVariant,
            leadingIconContentColor = if (st.on) VpnGreen else MaterialTheme.colorScheme.onSurfaceVariant
        ),
        modifier = Modifier.padding(end = 4.dp)
    )
}

/** Status-Karte: verbunden/nicht verbunden, Tunnel und Adressen */
@Composable
fun VpnStatusCard(st: VpnState) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (st.on) Icons.Rounded.GppGood else Icons.Rounded.GppMaybe, null,
                    tint = if (st.on) VpnGreen else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(34.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(if (st.on) "VPN verbunden" else "Kein VPN verbunden", style = MaterialTheme.typography.titleMedium)
                    val since = if (st.since > 0) SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(st.since)) else null
                    Text(
                        if (st.on) st.label + (since?.let { " · seit $it Uhr" } ?: "") else "Der Internetverkehr läuft direkt über WLAN/Mobilfunk",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            st.links.forEach { l ->
                Spacer(Modifier.size(8.dp))
                Text("${l.label} · ${l.iface}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    l.addresses.joinToString(", ") + if (l.mesh) " · Mesh-Netz: NAS und PC direkt erreichbar" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Inhalt für Dialog (Startseite) und Einstellungsseite „VPN“ */
@Composable
fun VpnSettingsContent(p: Prefs) {
    val context = LocalContext.current
    val st by VpnMonitor.state.collectAsState()
    VpnStatusCard(st)
    if (!st.on) {
        Text(
            "Für NAS und PC von unterwegs: VPN zum Heimnetz einschalten (z. B. FRITZ!Box-WireGuard, Tailscale oder NordVPN Meshnet).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
        )
    }
    Row(
        Modifier.fillMaxWidth().clickable { setOnlyWeb(p, !VpnUiState.onlyWeb(p)) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Web-Videos nur mit VPN")
            Text(
                "Videos von Webseiten und Stream-Links starten nur, wenn ein VPN verbunden ist. Fällt das VPN weg, wird angehalten – kommt es zurück, geht es weiter. " +
                    "Dateien, NAS, Heimnetz-Server und PC sind ausgenommen.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = VpnUiState.onlyWeb(p), onCheckedChange = { setOnlyWeb(p, it) })
    }
    Text("Anzeige oben", style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("always" to "Immer", "on" to "Nur wenn verbunden", "off" to "Aus").forEach { (v, l) ->
            FilterChip(selected = VpnUiState.badge(p) == v, onClick = { p.vpnBadge = v; VpnUiState.badge = v }, label = { Text(l) })
        }
    }
    TextButton(onClick = { openVpnSettings(context) }, modifier = Modifier.padding(top = 4.dp)) { Text("VPN-Einstellungen von Android öffnen") }
    Text(
        "Android meldet jedes verbundene VPN (WireGuard, Tailscale, NordVPN, Proton, Mullvad, Firmen-VPN …). Welche App es betreibt, verrät Android nicht. " +
            "Ob der gesamte Verkehr durchs VPN läuft, stellt die VPN-App ein (z. B. „Immer aktives VPN“ in den Android-Einstellungen).",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun setOnlyWeb(p: Prefs, v: Boolean) {
    p.vpnOnlyWeb = v
    VpnUiState.onlyWeb = v
}

fun openVpnSettings(context: Context) {
    val ok = runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess ||
        runCatching { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    if (!ok) Toast.makeText(context, "VPN-Einstellungen nicht gefunden – bitte die VPN-App öffnen", Toast.LENGTH_LONG).show()
}

/** Dialog von der Anzeige oben */
@Composable
fun VpnDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val p = remember { Prefs(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("VPN-Status") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { VpnSettingsContent(p) } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } }
    )
}

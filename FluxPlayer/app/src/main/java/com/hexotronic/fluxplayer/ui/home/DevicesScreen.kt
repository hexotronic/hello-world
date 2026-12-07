package com.hexotronic.fluxplayer.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.Discovery
import com.hexotronic.fluxplayer.lan.LanDevice
import com.hexotronic.fluxplayer.lan.LanItem
import com.hexotronic.fluxplayer.lan.LanManager
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** FluxLink: Geräte im lokalen Netz (FluxPlayer für Windows, andere Handys) finden, koppeln und streamen. */
@Composable
fun DevicesScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    LaunchedEffect(Unit) {
        LanManager.ensureStarted(context)
        LanManager.refresh()
    }
    var browsing by remember { mutableStateOf<LanDevice?>(null) }
    val b = browsing
    if (b != null) {
        RemoteLibrary(b) { browsing = null }
        return
    }
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(prefs.lanEnabled) }
    var share by remember { mutableStateOf(prefs.lanShare) }
    var syncCont by remember { mutableStateOf(prefs.syncContinue) }
    var background by remember { mutableStateOf(prefs.lanBackground) }
    var name by remember { mutableStateOf(prefs.deviceName) }
    var renaming by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<LanDevice?>(null) }
    var manual by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var allowControl by remember { mutableStateOf(prefs.shareAllowControl) }
    var clients by remember { mutableStateOf(if (LanManager.isReady) LanManager.store.clients() else emptyList()) }
    val devices = LanManager.devices

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("FluxLink", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Mit FluxPlayer für Windows und anderen Geräten im selben WLAN verbinden",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = enabled, onCheckedChange = {
                            enabled = it
                            prefs.lanEnabled = it
                            if (it) LanManager.ensureStarted(context) else LanManager.stop()
                            com.hexotronic.fluxplayer.lan.FluxLinkService.sync(context)
                        })
                    }
                    if (enabled) {
                        Spacer(Modifier.height(12.dp))
                        Text("Kopplungscode dieses Geräts", style = MaterialTheme.typography.labelLarge, color = Accent)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                LanManager.code.chunked(3).joinToString(" "),
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { LanManager.regenerateCode() }) { Text("Neuer Code") }
                        }
                        Text(
                            "Diesen Code am PC eingeben, um ihn mit „$name“ zu koppeln. Gekoppelte Geräte können " +
                                "freigegebene Videos abspielen und Videos an dieses Handy senden.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val lanIps = remember(enabled) { LanManager.lanAddresses() }
                        if (lanIps.isNotEmpty()) {
                            Text(
                                "Adresse für „Per IP hinzufügen“: " + lanIps.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        Row(Modifier.fillMaxWidth().clickable { renaming = true }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Gerätename")
                                Text(name, style = MaterialTheme.typography.bodySmall, color = Accent)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Videos dieses Handys freigeben")
                                Text(
                                    "Nur für gekoppelte Geräte sichtbar",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = share, onCheckedChange = { share = it; prefs.lanShare = it })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Weiterschauen abgleichen")
                                Text(
                                    "Am Handy weiterschauen, wo du am PC aufgehört hast – und umgekehrt",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = syncCont, onCheckedChange = { syncCont = it; prefs.syncContinue = it })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Im Hintergrund erreichbar")
                                Text(
                                    "Der PC findet dieses Handy auch, wenn FluxPlayer geschlossen ist (Fernsteuern, Senden, " +
                                        "Videos abrufen). Zeigt eine dauerhafte Benachrichtigung, braucht etwas mehr Akku.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = background, onCheckedChange = {
                                background = it
                                prefs.lanBackground = it
                                com.hexotronic.fluxplayer.lan.FluxLinkService.sync(context)
                            })
                        }
                        LanManager.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            val mesh = remember(enabled, devices) { LanManager.meshAddresses() }
            if (enabled && mesh.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                MeshCard(mesh)
            } else if (enabled && LanManager.isReady && remember { LanManager.vpnActive() }) {
                Spacer(Modifier.height(12.dp))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(LanManager.VPN_HINT, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            if (enabled) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Geräte im Netzwerk", style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.weight(1f))
                    IconButton(onClick = { LanManager.refresh() }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
                }
                if (devices.isEmpty()) {
                    Text(
                        "Noch keine Geräte gefunden. Öffne FluxPlayer für Windows im selben WLAN – der PC erscheint hier " +
                            "nach wenigen Sekunden. Klappt das nicht (z. B. Gast-WLAN) oder seid ihr nur über NordVPN Meshnet " +
                            "verbunden, unten die IP- bzw. Meshnet-Adresse eingeben, die der PC unter „Netzwerk“ anzeigt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            message?.let {
                Text(it, color = if (it.startsWith("✓")) Accent else MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
        if (enabled) {
            item { ScreenShareCard(allowControl) { allowControl = it; prefs.shareAllowControl = it } }
            items(devices, key = { it.id }) { d ->
                DeviceRow(
                    d,
                    onOpen = {
                        message = null
                        if (d.paired) browsing = d else if (d.online) pairing = d else message = "${d.name} ist gerade nicht erreichbar."
                    },
                    onForget = { LanManager.forget(d.id) },
                    onShare = {
                        message = null
                        // Steuerung braucht die Bedienungshilfe – ohne sie startet das Teilen trotzdem; Eingaben wirken,
                        // sobald sie eingeschaltet ist (ohne neue Sitzung)
                        if (allowControl && !com.hexotronic.fluxplayer.lan.FluxAccessibilityService.enabled) {
                            message = "Steuerung wartet: damit ${d.name} dieses Handy bedienen kann, oben die Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten – es geht dann ohne Neustart los."
                        }
                        context.startActivity(com.hexotronic.fluxplayer.RemoteConsentActivity.share(context, d.id, d.name, allowControl))
                    },
                    onRemote = {
                        message = "Warte auf Bestätigung auf ${d.name} … (bis 60 s)"
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { LanManager.requestRemote(d.id) } }
                            r.onSuccess { j ->
                                val control = j.optBoolean("control", false) && !j.isNull("input")
                                message = if (control) "✓ ${d.name} wird ferngesteuert" else "✓ Bildschirm von ${d.name} (nur ansehen) ${j.optString("note")}"
                                context.startActivity(
                                    com.hexotronic.fluxplayer.MirrorActivity.intent(
                                        context, j.getString("url"), j.optString("title"), d.name,
                                        if (control) j.getString("input") else null, "screen", j.optString("platform")
                                    )
                                )
                            }.onFailure { message = it.message ?: "Fernsteuerung nicht möglich" }
                        }
                    }
                )
                HorizontalDivider()
            }
            item {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = manual,
                        onValueChange = { manual = it },
                        singleLine = true,
                        label = { Text("Per IP-Adresse hinzufügen") },
                        placeholder = { Text("192.168.1.20 oder 100.x.y.z") },
                        leadingIcon = { Icon(Icons.Rounded.Link, null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = manual.isNotBlank() && !busy, onClick = {
                        busy = true
                        message = null
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { LanManager.addManual(manual) } }
                            busy = false
                            r.onSuccess { d ->
                                manual = ""
                                if (!d.paired) pairing = d
                            }.onFailure { message = it.message ?: "Nicht erreichbar" }
                        }
                    }) { Text("OK") }
                }
                if (clients.isNotEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    Text("Dürfen auf dieses Handy zugreifen", style = MaterialTheme.typography.titleSmall, color = Accent)
                }
            }
            items(clients, key = { "c" + it.id }) { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (c.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.Computer, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text(c.name, modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        LanManager.removeClient(c.id)
                        clients = LanManager.store.clients()
                    }) { Icon(Icons.Rounded.Delete, "Zugriff entfernen") }
                }
            }
        }
    }

    pairing?.let { d ->
        PairDialog(d, onDismiss = { pairing = null }) { pin ->
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { LanManager.pair(d, pin) } }
                r.onSuccess {
                    pairing = null
                    message = "✓ Mit ${d.name} gekoppelt"
                    browsing = d.copy(paired = true)
                }.onFailure { message = it.message ?: "Koppeln fehlgeschlagen" }
                if (r.isFailure) pairing = null
            }
        }
    }
    if (renaming) {
        var text by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Gerätename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it.take(40) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    prefs.deviceName = text
                    name = prefs.deviceName
                    renaming = false
                }) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Abbrechen") } }
        )
    }
}

/** Ganzen Handy-Bildschirm teilen: Status, „Steuerung erlauben“, Bedienungshilfe. */
@Composable
private fun ScreenShareCard(allowControl: Boolean, onAllowControl: (Boolean) -> Unit) {
    val context = LocalContext.current
    val share = com.hexotronic.fluxplayer.lan.ScreenShare.state
    val acc = com.hexotronic.fluxplayer.lan.FluxAccessibilityService
    fun accState() = if (acc.enabled) 2 else if (acc.isEnabled(context)) 1 else 0 // verbunden / an, aber nicht verbunden / aus
    var accessibility by remember { mutableStateOf(accState()) }
    // nach Rückkehr aus den Einstellungen neu prüfen
    LaunchedEffect(Unit) {
        while (true) {
            accessibility = accState()
            kotlinx.coroutines.delay(1500)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("Bildschirm teilen & Fernsteuern", style = MaterialTheme.typography.titleSmall, color = Accent)
            if (share != null) {
                Text(
                    "● Bildschirm wird geteilt" + (if (share.from.isNotBlank()) " mit ${share.from}" else "") +
                        " · ${share.viewers} Zuschauer · " + if (!share.control) "nur ansehen" else if (share.ready) "Steuerung aktiv" else "Steuerung wartet auf die Bedienungshilfe",
                    modifier = Modifier.padding(top = 6.dp)
                )
                Button(onClick = { com.hexotronic.fluxplayer.lan.ScreenShare.stop(context) }, modifier = Modifier.padding(top = 6.dp)) { Text("Teilen beenden") }
            } else {
                Text(
                    "„Teilen“ zeigt den ganzen Handy-Bildschirm (auch andere Apps) live auf dem Gerät. „Fernsteuern“ zeigt dessen " +
                        "Bildschirm hier – Touch wird zur Maus, dazu Bildschirm- oder externe Tastatur.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Row(Modifier.fillMaxWidth().clickable { onAllowControl(!allowControl) }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Beim Teilen Steuerung erlauben")
                        Text("Das Gerät darf tippen, wischen und schreiben", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = allowControl, onCheckedChange = onAllowControl)
                }
            }
            AccessibilityStatus(accessibility)
        }
    }
}

/** Zustand der Bedienungshilfe (2 = verbunden, 1 = eingeschaltet, aber nicht verbunden, 0 = aus) mit passender Hilfe. */
@Composable
internal fun AccessibilityStatus(state: Int) {
    val context = LocalContext.current
    val acc = com.hexotronic.fluxplayer.lan.FluxAccessibilityService
    Column(Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Bedienungshilfe „FluxPlayer Fernsteuerung“: " + when (state) {
                    2 -> "aktiv ✓"
                    1 -> "eingeschaltet, aber nicht verbunden"
                    else -> "aus (nötig, damit PC oder Handy dieses Handy steuern können)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state == 2) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { acc.openSettings(context) }) { Text(if (state == 2) "Einstellungen" else "Einschalten") }
        }
        if (state != 2) {
            Text(
                if (state == 1) {
                    "Android hat den Dienst getrennt (z. B. nach einem Absturz oder durch Akku-Optimierung): in den " +
                        "Bedienungshilfen „FluxPlayer Fernsteuerung“ einmal aus- und wieder einschalten."
                } else {
                    "Lässt sich der Schalter nicht antippen („Eingeschränkte Einstellung“)? Das ist bei selbst installierten " +
                        "Apps ab Android 13 normal: App-Infos öffnen → ⋮ oben rechts → „Eingeschränkte Einstellungen zulassen“, " +
                        "dann die Bedienungshilfe einschalten."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state == 0) TextButton(onClick = { acc.openAppInfo(context) }) { Text("App-Infos öffnen") }
        }
    }
}

/** NordVPN Meshnet (oder Tailscale) erkannt: eigene Meshnet-Adresse und Anleitung statt VPN-Warnung. */
@Composable
internal fun MeshCard(addresses: List<String>) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(14.dp)) {
            Text("Meshnet aktiv", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(
                "Meshnet-Adresse dieses Handys: " + addresses.joinToString(", "),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(vertical = 4.dp)
            )
            Text(
                "Darüber verbinden sich Geräte auch unterwegs, ohne gemeinsames WLAN: NordVPN mit eingeschaltetem Meshnet " +
                    "auf beiden Geräten (gleiches Konto oder verknüpft), dann unten die Meshnet-Adresse des PCs (zeigt " +
                    "FluxPlayer am PC unter „Netzwerk“) oder seinen Meshnet-Namen (….nord) eingeben und einmal koppeln. " +
                    "Danach finden sich die Geräte von selbst. Klappt Spiegeln oder Senden nicht: in NordVPN → Meshnet " +
                    "beim jeweiligen Gerät „Fernzugriff“ (eingehende Verbindungen) erlauben.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

@Composable
private fun DeviceRow(d: LanDevice, onOpen: () -> Unit, onForget: () -> Unit, onShare: () -> Unit = {}, onRemote: () -> Unit = {}) {
    Column {
        DeviceRowMain(d, onOpen, onForget)
        if (d.paired && d.online) {
            Row(Modifier.padding(start = 42.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onShare) { Text("Bildschirm teilen") }
                OutlinedButton(onClick = onRemote) { Text("Fernsteuern") }
            }
        }
    }
}

@Composable
private fun DeviceRowMain(d: LanDevice, onOpen: () -> Unit, onForget: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (d.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.Computer,
            null,
            tint = if (d.online) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append(if (d.platform == "windows") "Windows" else if (d.platform == "android") "Android" else d.platform)
                    append(" · ")
                    append(if (d.online) "online" else "offline")
                    if (d.online && Discovery.isMeshHost(d.host)) append(" über Meshnet")
                    append(" · ")
                    append(if (d.paired) "gekoppelt – Tippen für Videos" else "Tippen zum Koppeln")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (d.paired) IconButton(onClick = onForget) { Icon(Icons.Rounded.Delete, "Kopplung entfernen") }
    }
}

@Composable
private fun PairDialog(d: LanDevice, onDismiss: () -> Unit, onPair: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mit ${d.name} koppeln") },
        text = {
            Column {
                Text("Gib den 6-stelligen Code ein, den FluxPlayer auf „${d.name}“ unter „Netzwerk“ anzeigt.")
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v -> pin = v.filter { it.isDigit() }.take(6) },
                    singleLine = true,
                    label = { Text("Code") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (pin.length == 6 && !sent) { sent = true; onPair(pin) } })
                )
                if (sent) CircularProgressIndicator(Modifier.padding(top = 8.dp).size(24.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = pin.length == 6 && !sent, onClick = { sent = true; onPair(pin) }) { Text("Koppeln") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

/** Videos eines gekoppelten Geräts: auf dem Handy abspielen oder dort abspielen lassen. */
@Composable
private fun RemoteLibrary(d: LanDevice, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<LanItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(d.id, reload) {
        error = null
        val r = withContext(Dispatchers.IO) { runCatching { LanManager.library(d.id) } }
        r.onSuccess { items = it }.onFailure { error = it.message ?: "Fehler" }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    items?.let { "${it.size} Videos freigegeben" } ?: "Lade…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
        info?.let { Text(it, color = Accent, modifier = Modifier.padding(horizontal = 16.dp)) }
        val list = items
        if (list == null && error == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (list != null && list.isEmpty()) {
            Text(
                "Auf ${d.name} sind keine Videos freigegeben. In FluxPlayer für Windows unter „Netzwerk → Freigegebene Ordner“ Ordner hinzufügen.",
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!list.isNullOrEmpty()) {
            val groups = list.groupBy { it.folder }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                for ((folder, vids) in groups) {
                    item(key = "f$folder") {
                        Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Folder, null, tint = Accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(folder.ifBlank { "Videos" }, style = MaterialTheme.typography.labelLarge, color = Accent)
                        }
                    }
                    items(vids, key = { it.id }) { v ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                // ganzer Ordner als Playlist, ab diesem Video
                                val entries = vids.map { MediaEntry(LanManager.mediaUrl(d.id, it.id), it.title, it.mime.takeIf { m -> m.startsWith("video") || m.startsWith("audio") }) }
                                PlayerActivity.playEntries(context, entries, vids.indexOf(v))
                            }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Movie, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(Format.size(v.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching { LanManager.castTo(d.id, LanManager.mediaUrl(d.id, v.id), v.title, 0) }
                                    }
                                    info = r.fold({ "✓ Läuft jetzt auf ${d.name}" }, { it.message ?: "Fehler" })
                                }
                            }) { Icon(Icons.Rounded.Cast, "Auf ${d.name} abspielen") }
                        }
                    }
                }
            }
        }
    }
}

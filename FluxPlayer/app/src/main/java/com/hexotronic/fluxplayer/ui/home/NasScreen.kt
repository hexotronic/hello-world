package com.hexotronic.fluxplayer.ui.home

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.MediaSubtitle
import com.hexotronic.fluxplayer.nas.NasCert
import com.hexotronic.fluxplayer.nas.NasCertException
import com.hexotronic.fluxplayer.nas.NasDiscovery
import com.hexotronic.fluxplayer.nas.NasEntry
import com.hexotronic.fluxplayer.nas.NasException
import com.hexotronic.fluxplayer.nas.NasFile
import com.hexotronic.fluxplayer.nas.NasFound
import com.hexotronic.fluxplayer.nas.NasListing
import com.hexotronic.fluxplayer.nas.NasManager
import com.hexotronic.fluxplayer.nas.NasMediaDataSource
import com.hexotronic.fluxplayer.nas.NasTrust
import com.hexotronic.fluxplayer.nas.SmbStatus
import com.hexotronic.fluxplayer.net.StreamResolver
import com.hexotronic.fluxplayer.ui.theme.Accent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date

// ------------------------------------------------------------------ Einrichten (Formular wie am PC)

/** Eingaben im Einrichten-Dialog */
data class NasForm(
    val id: String = "",
    val proto: String = "smb",
    val host: String = "",
    val port: String = "",
    val https: Boolean = true,
    val user: String = "",
    val password: String = "",
    val guest: Boolean = false,
    val name: String = "",
    val ugreen: Boolean = false,
    val model: String = "",
    val web: String = "",
    val hasPassword: Boolean = false,
    /** Fingerabdruck des bisher vertrauten Zertifikats (beim Bearbeiten) */
    val oldFp: String = "",
    val trust: NasTrust? = null,
    /** Zertifikat zum Bestätigen; changed = anderer Fingerabdruck als bisher */
    val cert: NasCert? = null,
    val certChanged: Boolean = false,
    val error: String? = null,
    /** Anmeldung abgelehnt → Passwortfeld hervorheben */
    val authError: Boolean = false,
    val busy: Boolean = false
) {
    val dav get() = proto == "webdav"

    /** Eingaben → Eintrag für NasManager (gleich wie nasFormEntry am PC) */
    fun toEntry(): NasEntry {
        val h = host.trim()
        val p = port.trim().toIntOrNull()?.takeIf { it in 1..65535 }
        val base = NasEntry(
            id = id, proto = proto, user = if (guest && !dav) "" else user.trim(), name = name.trim(),
            ugreen = ugreen, model = model, web = web, trust = trust
        )
        return if (dav) {
            val url = if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(h)) h
            else "${if (https) "https" else "http"}://${h.trimEnd('/')}:${p ?: if (https) 5006 else 5005}/"
            base.copy(url = url, host = "", port = 0)
        } else base.copy(host = h, port = p ?: 445)
    }

    companion object {
        /** Neues Gerät (gefunden oder leer) */
        fun from(d: NasFound?, smbPort: Int = 445): NasForm {
            if (d == null) return NasForm()
            val dav = !d.smb && (d.webdavHttps != 0 || d.webdavHttp != 0)
            return NasForm(
                proto = if (dav) "webdav" else "smb", host = d.address,
                port = if (dav) (if (d.webdavHttps != 0) d.webdavHttps else d.webdavHttp).toString() else if (smbPort != 445) smbPort.toString() else "",
                https = !dav || d.webdavHttps != 0, name = d.name.ifEmpty { d.dnsName },
                ugreen = d.ugreen, model = d.model, web = d.web
            )
        }

        /** Gespeichertes Gerät bearbeiten */
        fun edit(e: NasEntry, hasPassword: Boolean): NasForm {
            var host = e.host
            var port = if (e.port != 445 && e.port > 0) e.port.toString() else ""
            var https = true
            if (e.isDav) runCatching {
                val u = Uri.parse(e.url)
                https = u.scheme.equals("https", true)
                if (u.path.orEmpty().trim('/').isNotEmpty()) {
                    // Adresse mit Unterpfad (z. B. …/dav/) vollständig lassen, sonst ginge der Pfad verloren
                    host = e.url; port = ""
                } else {
                    host = u.host ?: e.host
                    port = (if (u.port > 0) u.port else if (https) 443 else 80).toString()
                }
            }
            return NasForm(
                id = e.id, proto = e.proto, host = host, port = port, https = https, user = e.user, guest = e.guest && !e.isDav,
                name = e.name, ugreen = e.ugreen, model = e.model, web = e.web, hasPassword = hasPassword,
                oldFp = e.trust?.fingerprint.orEmpty(), trust = e.trust
            )
        }

        fun isAuth(e: Throwable): Boolean {
            val ne = e as? NasException ?: return false
            return ne.code == "EAUTH" || ne.status in SmbStatus.AUTH
        }
    }
}

/**
 * Speichern wie am PC: erst prüfen, bei eigenem Zertifikat nachfragen (bzw. still weiter, wenn es das schon
 * vertraute ist), bei falschem Passwort zurück ins Passwortfeld. Gibt den gespeicherten Eintrag oder das
 * aktualisierte Formular zurück.
 */
fun nasSave(mgr: NasManager, form: NasForm): Pair<NasEntry?, NasForm> {
    var f = form
    if (f.host.isBlank()) return null to f.copy(error = "Bitte die Adresse des NAS eingeben.", busy = false)
    if (!f.dav && !f.guest && f.user.isBlank()) return null to f.copy(error = "Bitte Benutzername eingeben – oder „Als Gast“ wählen.", busy = false)
    repeat(2) {
        val pw = when {
            f.guest && !f.dav -> ""
            f.id.isNotEmpty() && f.hasPassword && f.password.isEmpty() -> null
            else -> f.password
        }
        try {
            val (e, _) = mgr.add(f.toEntry(), pw)
            return e to f.copy(busy = false, error = null)
        } catch (e: NasCertException) {
            val c = e.cert
            // gleiches Zertifikat wie beim letzten Mal (z. B. nur Passwort geändert): ohne Rückfrage weiter
            if (c != null && f.oldFp.isNotEmpty() && f.oldFp == c.fingerprint && f.trust?.fingerprint != c.fingerprint) {
                f = f.copy(trust = NasTrust(c.fingerprint, c.pem))
                return@repeat
            }
            if (c == null) return null to f.copy(error = e.message ?: "Zertifikat ungültig", busy = false)
            return null to f.copy(
                cert = c, certChanged = e.code == "CERT_CHANGED" || (f.oldFp.isNotEmpty() && f.oldFp != c.fingerprint),
                error = null, authError = false, busy = false
            )
        } catch (e: Exception) {
            return null to f.copy(error = e.message ?: "Verbindung fehlgeschlagen", cert = null, authError = NasForm.isAuth(e), busy = false)
        }
    }
    return null to f.copy(error = "Verbindung fehlgeschlagen", busy = false)
}

fun openWeb(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Seite „NAS einrichten“ / „Anmeldung ändern“ (ganzer Bildschirm – mit Tastatur auf dem Handy übersichtlicher als ein Dialog) */
@Composable
fun NasSetupPage(initial: NasForm, onBack: () -> Unit, onSaved: (NasEntry) -> Unit) {
    val context = LocalContext.current
    val mgr = remember { NasManager.get(context) }
    val scope = rememberCoroutineScope()
    var f by remember { mutableStateOf(initial) }
    val pwFocus = remember { FocusRequester() }
    val hostFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()

    fun save() {
        if (f.busy) return
        f = f.copy(busy = true, error = null)
        val snap = f
        scope.launch {
            val (entry, next) = withContext(Dispatchers.IO) { nasSave(mgr, snap) }
            f = next
            if (entry != null) onSaved(entry)
            else if (next.authError) runCatching { pwFocus.requestFocus() }
            else if (next.cert != null) scroll.animateScrollTo(scroll.maxValue)
        }
    }

    BackHandler { if (!f.busy) onBack() }
    LaunchedEffect(Unit) {
        if (Build.FINGERPRINT == "robolectric") return@LaunchedEffect
        runCatching { if (f.host.isEmpty()) hostFocus.requestFocus() else if (!f.guest && f.user.isNotEmpty()) pwFocus.requestFocus() }
    }

    val title = when {
        f.id.isNotEmpty() -> "Anmeldung für „${f.name}“ ändern"
        f.ugreen -> "UGREEN-NAS einrichten" + (if (f.model.isNotEmpty()) " (${f.model})" else "")
        else -> "NAS einrichten"
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = { if (!f.busy) onBack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !f.dav, onClick = { f = f.copy(proto = "smb", port = if (f.dav) "" else f.port, cert = null, error = null) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2), label = { Text("SMB – Heimnetz", maxLines = 1) }
                )
                SegmentedButton(
                    selected = f.dav, onClick = { f = f.copy(proto = "webdav", port = if (!f.dav) "" else f.port, error = null) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2), label = { Text("WebDAV – unterwegs", maxLines = 1) }
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = f.host, onValueChange = { f = f.copy(host = it, error = null) }, singleLine = true,
                    label = { Text("Adresse") },
                    placeholder = { Text(if (f.dav) "nas.meine-domain.de" else "192.168.1.20", maxLines = 1) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.weight(1f).focusRequester(hostFocus)
                )
                OutlinedTextField(
                    value = f.port, onValueChange = { v -> f = f.copy(port = v.filter { it.isDigit() }.take(5)) }, singleLine = true,
                    label = { Text("Port") }, placeholder = { Text(if (f.dav) (if (f.https) "5006" else "5005") else "445") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    modifier = Modifier.width(96.dp)
                )
            }
            OutlinedTextField(
                value = f.user, onValueChange = { f = f.copy(user = it, error = null) }, singleLine = true,
                enabled = !(f.guest && !f.dav), label = { Text("Benutzer") }, placeholder = { Text("UGOS-Benutzername") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = f.password, onValueChange = { f = f.copy(password = it, authError = false, error = if (f.authError) null else f.error) },
                singleLine = true, enabled = !(f.guest && !f.dav), label = { Text("Passwort") },
                placeholder = { if (f.id.isNotEmpty() && f.hasPassword) Text("unverändert lassen") },
                supportingText = if (f.id.isNotEmpty() && f.hasPassword && f.password.isEmpty() && !f.authError) {
                    { Text("Leer lassen, um das gespeicherte Passwort zu behalten") }
                } else null,
                visualTransformation = PasswordVisualTransformation(), isError = f.authError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(pwFocus)
            )
            OutlinedTextField(
                value = f.name, onValueChange = { f = f.copy(name = it) }, singleLine = true,
                label = { Text("Anzeigename (optional)") }, placeholder = { Text("z. B. Wohnzimmer-NAS") },
                modifier = Modifier.fillMaxWidth()
            )
            if (!f.dav) CheckRow("Als Gast (ohne Anmeldung)", f.guest) { f = f.copy(guest = it, error = null) }
            else CheckRow("Verschlüsselt (HTTPS)", f.https) { f = f.copy(https = it, cert = null) }
            Text(
                if (f.dav) "WebDAV muss in UGOS bei den Dateidiensten eingeschaltet sein (Standard: HTTPS 5006, HTTP 5005). Für unterwegs " +
                    "eine Portweiterleitung, den Fernzugriff des NAS oder ein VPN nutzen; ohne HTTPS gehen Passwort und Videos unverschlüsselt durchs Internet."
                else "SMB ist im Heimnetz am schnellsten. Das Passwort wird nur auf diesem Gerät gespeichert, verschlüsselt im Android-Schlüsselspeicher.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            f.error?.let {
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
            f.cert?.let { c -> CertBox(c, f.certChanged) { f = f.copy(trust = NasTrust(c.fingerprint, c.pem), cert = null); save() } }
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { save() }, enabled = !f.busy && f.cert == null) {
                    if (f.busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Verbinde …")
                    } else Text(if (f.id.isNotEmpty()) "Speichern" else "Verbinden")
                }
                TextButton(onClick = onBack, enabled = !f.busy) { Text("Abbrechen") }
                Spacer(Modifier.weight(1f))
                if (f.web.isNotEmpty()) TextButton(onClick = { openWeb(context, f.web) }) { Text("UGOS öffnen") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Eigenes Zertifikat bestätigen (bzw. Warnung, wenn es sich geändert hat) */
@Composable
private fun CertBox(c: NasCert, changed: Boolean, onTrust: () -> Unit) {
    val tone = if (changed) MaterialTheme.colorScheme.error else Accent
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(tone.copy(alpha = 0.10f)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (changed) Icons.Rounded.Warning else Icons.Rounded.Lock, null, tint = tone, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (changed) "Das Zertifikat des NAS hat sich geändert!" else "Das NAS verwendet ein eigenes Zertifikat",
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium
            )
        }
        Text(
            if (changed) "Wenn du das Zertifikat auf dem NAS nicht selbst erneuert hast, könnte jemand die Verbindung umleiten – dann nicht verbinden."
            else "Bei UGREEN und anderen NAS ist ein selbst ausgestelltes Zertifikat üblich. FluxPlayer merkt sich diesen Fingerabdruck und warnt, falls er sich ändert.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
        )
        Text("Ausgestellt für: ${c.subject.ifEmpty { "–" }}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        Text("Gültig bis: ${if (c.validTo > 0) DateFormat.getDateInstance(DateFormat.LONG).format(Date(c.validTo)) else "–"}", style = MaterialTheme.typography.bodySmall)
        Text("SHA-256:", style = MaterialTheme.typography.bodySmall)
        Text(c.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp)
        if (changed) OutlinedButton(onClick = onTrust, modifier = Modifier.padding(top = 6.dp)) { Text("Neuem Zertifikat trotzdem vertrauen") }
        else Button(onClick = onTrust, modifier = Modifier.padding(top = 6.dp)) { Text("Vertrauen und verbinden") }
    }
}

// ------------------------------------------------------------------ Karte im Netzwerk-Tab

private fun protoLabel(e: NasEntry) = if (e.isDav) (if (e.url.startsWith("https", true)) "WebDAV (HTTPS)" else "WebDAV") else "SMB"

/** Letztes Suchergebnis (Zurück aus Ordner/Einrichten soll nicht neu suchen) */
private object NasFoundCache {
    @Volatile var list: List<NasFound> = emptyList()
    @Volatile var at = 0L
    val fresh get() = at > 0 && System.currentTimeMillis() - at < 3 * 60_000
}

/** NAS-Karte: gespeicherte Geräte, gefundene (noch nicht eingerichtete) Geräte, Suche, Hinzufügen */
@Composable
fun NasSection(onOpen: (NasEntry) -> Unit, onSetup: (NasForm) -> Unit) {
    val context = LocalContext.current
    val mgr = remember { NasManager.get(context) }
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf(mgr.entries()) }
    val found = remember { mutableStateListOf<NasFound>().apply { addAll(NasFoundCache.list) } }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(NasFoundCache.at > 0) }

    DisposableEffect(mgr) {
        val l: () -> Unit = { devices = mgr.entries() }
        mgr.addListener(l)
        onDispose { mgr.removeListener(l) }
    }

    fun search() {
        if (searching) return
        searching = true
        scope.launch {
            val all = withContext(Dispatchers.IO) {
                runCatching {
                    NasDiscovery.discover(mgr.discoverOptions) { d ->
                        // laufend anzeigen (wie am PC)
                        scope.launch {
                            val i = found.indexOfFirst { it.address == d.address }
                            if (i >= 0) found[i] = d else found.add(d)
                        }
                    }
                }.getOrDefault(emptyList())
            }
            found.clear()
            found.addAll(all.filter { it.smb || it.ugreen || it.webdavHttp != 0 || it.webdavHttps != 0 })
            NasFoundCache.list = found.toList()
            NasFoundCache.at = System.currentTimeMillis()
            // Gerät mit neuer IP (DHCP) über die Server-GUID nachführen
            withContext(Dispatchers.IO) {
                for (e in mgr.entries()) {
                    if (e.isDav || e.serverGuid.isEmpty()) continue
                    val hit = all.firstOrNull { it.serverGuid == e.serverGuid } ?: continue
                    if (hit.address != e.host) runCatching { mgr.update(e.id) { it.copy(host = hit.address) } }
                }
            }
            devices = mgr.entries()
            searching = false
            searched = true
        }
    }

    LaunchedEffect(Unit) { if (Build.FINGERPRINT != "robolectric" && !NasFoundCache.fresh) search() }

    val fresh = found.filter { d ->
        d.smb || d.ugreen || d.webdavHttps != 0 || d.webdavHttp != 0
    }.filter { d ->
        devices.none { e -> (!e.isDav && e.host == d.address) || (e.serverGuid.isNotEmpty() && e.serverGuid == d.serverGuid) }
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("NAS (UGREEN & Co.)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Freigaben per SMB im Heimnetz, per WebDAV auch unterwegs",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (searching) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { search() }) { Icon(Icons.Rounded.Refresh, "NAS suchen") }
            }
            Spacer(Modifier.height(6.dp))
            for (e in devices) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpen(e) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NasIcon(e.ugreen)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            listOf(e.model, e.host, protoLabel(e), if (e.guest && !e.isDav) "Gast" else e.user).filter { it.isNotBlank() }.joinToString(" · "),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (fresh.isNotEmpty()) {
                Text(
                    if (devices.isEmpty()) "Gefunden – zum Einrichten antippen" else "Weitere gefunden",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                )
                for (d in fresh) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onSetup(NasForm.from(d, mgr.discoverOptions.smbPort)) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NasIcon(d.ugreen)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name.ifEmpty { d.dnsName.ifEmpty { d.address } }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                listOf(
                                    d.model.ifEmpty { if (d.ugreen) "UGREEN NASync" else "" }, d.address,
                                    listOfNotNull(if (d.smb) "SMB" else null, if (d.webdavHttps != 0 || d.webdavHttp != 0) "WebDAV" else null).joinToString(" + ")
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text("Einrichten", color = Accent, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (devices.isEmpty() && fresh.isEmpty()) {
                Text(
                    when {
                        searching -> "Suche NAS im Heimnetz …"
                        searched -> "Kein NAS gefunden. In UGOS bei den Dateidiensten SMB einschalten, Handy und NAS im selben WLAN – " +
                            "oder die Adresse von Hand eingeben. Für unterwegs WebDAV (HTTPS, Port 5006) einschalten. Synology, QNAP, " +
                            "Fritz!Box-Speicher und Windows-Freigaben funktionieren genauso."
                        else -> "Noch nicht gesucht."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
            TextButton(onClick = { onSetup(NasForm()) }) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(4.dp))
                Text("NAS hinzufügen")
            }
        }
    }

}

@Composable
private fun NasIcon(ugreen: Boolean) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Accent.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Rounded.Storage, null, tint = Accent)
        if (ugreen) Text(
            "UGREEN", fontSize = 7.sp, lineHeight = 8.sp, fontWeight = FontWeight.Bold, color = Accent,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp)
        )
    }
}

// ------------------------------------------------------------------ Vorschaubilder

/** Vorschaubilder für NAS-Videos: nur im Heimnetz (SMB), eins nach dem anderen, im Speicher + auf der Karte zwischengespeichert */
object NasThumbs {
    private val mem = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val NATIVE = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "ts", "m2ts", "mts")

    @OptIn(ExperimentalCoroutinesApi::class)
    val dispatcher = Dispatchers.IO.limitedParallelism(1)

    fun wanted(f: NasFile) = f.kind == "video" && NasManager.extOf(f.name) in NATIVE

    private fun key(f: NasFile) = MessageDigest.getInstance("SHA-1").digest("${f.src}|${f.size}|${f.mtime}".toByteArray()).joinToString("") { "%02x".format(it) }

    fun cached(f: NasFile): Bitmap? = mem.get(key(f))

    fun load(context: Context, f: NasFile): Bitmap? {
        val k = key(f)
        mem.get(k)?.let { return it }
        if (k in failed) return null
        val dir = File(context.cacheDir, "nas-thumbs").apply { mkdirs() }
        val file = File(dir, "$k.jpg")
        if (file.isFile) android.graphics.BitmapFactory.decodeFile(file.path)?.let { mem.put(k, it); return it }
        if (Build.FINGERPRINT == "robolectric") return null
        val bmp = runCatching {
            val r = MediaMetadataRetriever()
            val ds = NasMediaDataSource(NasManager.get(context).open(f.src))
            try {
                r.setDataSource(ds)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val at = (if (dur > 0) minOf(dur / 10, 60_000L) else 5_000L) * 1000
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                else r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                frame?.let { b ->
                    if (b.width <= 320) b else Bitmap.createScaledBitmap(b, 320, (320f * b.height / b.width).toInt().coerceAtLeast(1), true)
                }
            } finally { runCatching { r.release() }; runCatching { ds.close() } }
        }.getOrNull()
        if (bmp == null) { failed += k; return null }
        runCatching { file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
        mem.put(k, bmp)
        return bmp
    }
}

@Composable
private fun NasThumb(f: NasFile, smb: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val bmp by produceState(NasThumbs.cached(f), f.src) {
        if (value == null && smb && NasThumbs.wanted(f)) value = withContext(NasThumbs.dispatcher) { NasThumbs.load(context, f) }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(if (f.kind == "audio") Icons.Rounded.MusicNote else Icons.Rounded.Movie, null, tint = Accent.copy(alpha = 0.8f))
    }
}

// ------------------------------------------------------------------ Durchsuchen & Abspielen

/** Videos/Musik eines Ordners als Wiedergabeliste – mit passenden Untertiteln (Ordner nur einmal gelesen) */
fun nasEntries(mgr: NasManager, files: List<NasFile>): List<MediaEntry> {
    val media = files.filter { it.kind != "sub" }
    val subs = runCatching { mgr.subtitlesForAll(media.filter { it.kind == "video" }.map { it.src }) }.getOrDefault(emptyMap())
    return media.map { f ->
        MediaEntry(
            uri = f.src, title = NasManager.titleOf(f.src),
            forceFfmpeg = NasManager.extOf(f.name) in StreamResolver.FFMPEG_EXT,
            subtitles = subs[f.src].orEmpty().map { MediaSubtitle(it.src, it.label, it.lang) }
        )
    }
}

private fun sizeLabel(context: Context, n: Long) = if (n > 0) Formatter.formatShortFileSize(context, n) else ""
private fun dateLabel(ms: Long) = if (ms > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms)) else ""

/** Freigaben und Ordner eines NAS durchsuchen, abspielen (Ordner = Wiedergabeliste), Anmeldung ändern, entfernen */
@Composable
fun NasBrowser(device: NasEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val mgr = remember { NasManager.get(context) }
    val history = remember { HistoryStore(context) }
    val scope = rememberCoroutineScope()
    var entry by remember { mutableStateOf(device) }
    val path = remember { mutableStateListOf<String>() }
    var listing by remember { mutableStateOf<NasListing?>(null) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Map<String, HistoryEntry>>(emptyMap()) }
    var menu by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<NasForm?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val cache = remember { HashMap<List<String>, NasListing>() }
    val key = path.toList()

    fun back() { if (path.isNotEmpty()) { path.removeAt(path.size - 1); query = "" } else onBack() }
    BackHandler(enabled = form == null) { back() }

    LaunchedEffect(key, reload) {
        error = null
        val hit = cache[key]
        if (hit != null) { listing = hit; return@LaunchedEffect }
        listing = null
        val r = withContext(Dispatchers.IO) { runCatching { mgr.list(entry.id, key) } }
        // NAS kann über die GUID eine neue Adresse bekommen haben
        withContext(Dispatchers.IO) { runCatching { mgr.entry(entry.id) } }.getOrNull()?.let { entry = it }
        r.onSuccess { cache[key] = it; listing = it }.onFailure { error = it }
    }
    LaunchedEffect(listing) { progress = withContext(Dispatchers.IO) { history.all().associateBy { it.uri } } }

    fun play(files: List<NasFile>, index: Int) {
        if (starting) return
        starting = true
        scope.launch {
            val entries = withContext(Dispatchers.IO) { nasEntries(mgr, files) }
            starting = false
            if (entries.isNotEmpty()) PlayerActivity.playEntries(context, entries, index.coerceIn(0, entries.size - 1))
        }
    }

    form?.let { f ->
        NasSetupPage(f, onBack = { form = null }) { e ->
            form = null
            entry = e
            cache.clear()
            reload++
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Column(Modifier.weight(1f)) {
                Text(path.lastOrNull() ?: entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    val crumbs = listOf(entry.name) + path
                    crumbs.forEachIndexed { i, t ->
                        if (i > 0) Text(" › ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            t, style = MaterialTheme.typography.bodySmall,
                            color = if (i == crumbs.size - 1) MaterialTheme.colorScheme.onSurfaceVariant else Accent, maxLines = 1,
                            modifier = if (i < crumbs.size - 1) Modifier.clickable { while (path.size > i) path.removeAt(path.size - 1); query = "" } else Modifier
                        )
                    }
                }
            }
            IconButton(onClick = { cache.remove(key); reload++ }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Mehr") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Anmeldung ändern") }, onClick = { menu = false; form = NasForm.edit(entry, mgr.hasPassword(entry.id)) })
                    if (entry.web.isNotEmpty()) DropdownMenuItem(text = { Text("UGOS im Browser öffnen") }, onClick = { menu = false; openWeb(context, entry.web) })
                    DropdownMenuItem(text = { Text("NAS entfernen", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirmRemove = true })
                }
            }
        }
        val l = listing
        val q = dlnaFold(query.trim())
        val folders = l?.folders?.filter { q.isEmpty() || dlnaFold(it.name).contains(q) } ?: emptyList()
        val files = l?.files?.filter { it.kind != "sub" && (q.isEmpty() || dlnaFold(it.name).contains(q)) } ?: emptyList()
        if (l != null && l.folders.size + l.files.size > 12) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Leeren") } },
                placeholder = { Text("In diesem Ordner suchen") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        error?.let { e ->
            Column(Modifier.padding(16.dp)) {
                Text(e.message ?: "Fehler beim Laden", color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { reload++ }) { Text("Erneut versuchen") }
                    if (NasForm.isAuth(e) || e is NasCertException) TextButton(onClick = { form = NasForm.edit(entry, mgr.hasPassword(entry.id)) }) { Text("Anmeldung ändern") }
                }
            }
        }
        if (l == null && error == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        if (l != null) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "head") {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        val n = folders.size + files.size
                        Text(
                            when {
                                l.share -> if (n == 1) "1 Freigabe" else "$n Freigaben"
                                n == 1 -> "1 Eintrag"
                                else -> "$n Einträge"
                            },
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (starting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else if (files.size > 1) OutlinedButton(onClick = { play(files, 0) }) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(4.dp))
                            Text("Alle abspielen")
                        }
                    }
                    if (folders.isEmpty() && files.isEmpty()) Text(
                        when {
                            q.isNotEmpty() -> "Nichts gefunden."
                            l.share -> "Keine Freigaben sichtbar. In UGOS unter „Dateidienste → SMB“ die Freigaben für diesen Benutzer erlauben."
                            else -> "Hier liegen keine Videos oder Musik."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)
                    )
                }
                items(folders, key = { "f" + it.src }) { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { path += f.name; query = "" }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Accent.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) { Icon(if (l.share) Icons.Rounded.FolderShared else Icons.Rounded.Folder, null, tint = Accent) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val meta = if (l.share) f.comment else dateLabel(f.mtime)
                            if (meta.isNotBlank()) Text(meta, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                itemsIndexed(files, key = { _, it -> "i" + it.src }) { i, f ->
                    val h = progress[f.src]
                    Row(
                        Modifier.fillMaxWidth().clickable { play(files, i) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) {
                            NasThumb(f, !entry.isDav, Modifier.fillMaxSize())
                            if (h != null && h.inProgress) LinearProgressIndicator(
                                progress = { h.progress }, color = Accent,
                                modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(NasManager.titleOf(f.src), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val meta = listOf(
                                if (h != null && h.duration > 0) dlnaDuration(h.duration / 1000.0) else "",
                                if (f.kind == "audio") "Musik" else NasManager.extOf(f.name).uppercase(),
                                sizeLabel(context, f.size)
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (h?.watched == true) Icon(Icons.Rounded.CheckCircle, "Gesehen", tint = Accent, modifier = Modifier.size(20.dp))
                    }
                    HorizontalDivider(Modifier.padding(start = 140.dp))
                }
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("„${entry.name}“ entfernen?") },
            text = { Text("Die Anmeldung und das gespeicherte Passwort werden von diesem Gerät gelöscht. Auf dem NAS selbst ändert sich nichts.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        val id = entry.id
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { mgr.remove(id) } }
                            onBack()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text("Entfernen") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Abbrechen") } }
        )
    }
}

package com.hexotronic.fluxplayer.ui.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.Dlna
import com.hexotronic.fluxplayer.net.StreamResolver
import com.hexotronic.fluxplayer.ui.theme.Accent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

/** Vorschaubilder vom Server (klein, zwischengespeichert, höchstens 4 gleichzeitig) */
object NetImages {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())

    @OptIn(ExperimentalCoroutinesApi::class)
    val dispatcher = Dispatchers.IO.limitedParallelism(4)

    fun cached(url: String): Bitmap? = cache.get(url)

    fun load(url: String, maxPx: Int = 320): Bitmap? {
        if (url.isBlank() || url in failed) return null
        cache.get(url)?.let { return it }
        val bmp = runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 8000
            try {
                val bytes = c.inputStream.use { s -> s.readBytes().also { if (it.size > 8 * 1024 * 1024) error("zu groß") } }
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var sample = 1
                while (o.outWidth / (sample * 2) >= maxPx && o.outHeight / (sample * 2) >= maxPx / 2) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            } finally {
                c.disconnect()
            }
        }.getOrNull()
        if (bmp == null) failed += url else cache.put(url, bmp)
        return bmp
    }
}

@Composable
private fun NetImage(url: String, fallback: ImageVector, modifier: Modifier, maxPx: Int = 320) {
    val bmp by produceState(NetImages.cached(url), url) {
        if (value == null && url.isNotBlank()) value = withContext(NetImages.dispatcher) { NetImages.load(url, maxPx) }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(fallback, null, tint = Accent.copy(alpha = 0.8f))
    }
}

/** Suche ohne Rücksicht auf Groß-/Kleinschreibung, Akzente und ä/ae */
fun dlnaFold(s: String): String {
    val t = s.lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
    return Normalizer.normalize(t, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}

fun dlnaDuration(sec: Double): String {
    if (sec <= 0) return ""
    val s = sec.toLong()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun dlnaQuality(height: Int): String = when {
    height >= 2000 -> "4K"
    height >= 1000 -> "1080p"
    height >= 700 -> "720p"
    height >= 400 -> "SD"
    else -> ""
}

/** Wiedergabeliste aus den Einträgen eines Ordners (Untertitel und FFmpeg-Weg je nach Dateityp) */
fun dlnaEntries(items: List<Dlna.Item>): List<MediaEntry> = items.map {
    MediaEntry(
        uri = it.url, title = it.title,
        mimeType = it.mime.takeIf { m -> m.startsWith("video/") || m.startsWith("audio/") },
        forceFfmpeg = Dlna.extensionFor(it.mime, it.url) in StreamResolver.FFMPEG_EXT,
        subtitleUri = it.subtitle.ifBlank { null }
    )
}

/** Karte im Netzwerk-Tab: Server suchen/hinzufügen, einen öffnen */
@Composable
fun DlnaSection(onOpen: (Dlna.Server) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val servers = remember { mutableStateListOf<Pair<Dlna.Server, Boolean>>().apply { addAll(prefs.dlnaServers) } }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var addr by remember { mutableStateOf("") }
    var addBusy by remember { mutableStateOf(false) }
    var addError by remember { mutableStateOf<String?>(null) }

    fun save() { prefs.dlnaServers = servers.toList() }

    fun search() {
        if (searching) return
        searching = true
        scope.launch {
            val manual = servers.filter { it.second }.map { it.first }
            val fresh = ArrayList<Dlna.Server>()
            withContext(Dispatchers.IO) {
                runCatching {
                    Dlna.discover(timeoutMs = 3500) { s -> synchronized(fresh) { fresh += s } }
                }
            }
            // von Hand hinzugefügte neu beschreiben (Name/Adresse kann sich ändern), bei Fehler alten Stand behalten
            val manualNow = withContext(Dispatchers.IO) {
                manual.map { m -> runCatching { Dlna.describe(m.location, 2500) }.getOrDefault(m) }
            }
            servers.clear()
            servers += manualNow.map { it to true }
            servers += fresh.filter { f -> manualNow.none { it.id == f.id } }.sortedBy { it.name.lowercase() }.map { it to false }
            save()
            searching = false
            searched = true
        }
    }

    fun add() {
        val a = addr.trim()
        if (a.isEmpty() || addBusy) return
        addBusy = true
        addError = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Dlna.describeManual(a) } }
            addBusy = false
            r.onSuccess { s ->
                servers.removeAll { it.first.id == s.id }
                servers.add(0, s to true)
                save()
                adding = false
                addr = ""
            }.onFailure { addError = it.message ?: "Fehler" }
        }
    }

    LaunchedEffect(Unit) { if (Build.FINGERPRINT != "robolectric") search() }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Medienserver im Heimnetz", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Fritz!Box, NAS, Jellyfin, Plex, Kodi, Windows-Medienfreigabe … (DLNA/UPnP)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (searching) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { search() }) { Icon(Icons.Rounded.Refresh, "Erneut suchen") }
            }
            Spacer(Modifier.height(6.dp))
            for ((s, manual) in servers) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpen(s) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NetImage(s.icon, Icons.Rounded.Dns, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), maxPx = 96)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            listOf(s.model.ifBlank { s.manufacturer }, s.host).filter { it.isNotBlank() }.joinToString(" · "),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (manual) IconButton(onClick = { servers.removeAll { it.first.id == s.id }; save() }) {
                        Icon(Icons.Rounded.Close, "Server entfernen")
                    }
                }
            }
            if (servers.isEmpty()) {
                Text(
                    if (searching) "Suche im Heimnetz …"
                    else if (searched) "Kein Medienserver gefunden. Bei der Fritz!Box unter „Heimnetz → Mediaserver“ einschalten, " +
                        "am NAS/Jellyfin/Plex die DLNA-Funktion aktivieren. Handy und Server müssen im selben Netz sein " +
                        "(über VPN: Adresse eingeben)."
                    else "Noch nicht gesucht.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
            if (adding) {
                OutlinedTextField(
                    value = addr, onValueChange = { addr = it; addError = null }, singleLine = true,
                    label = { Text("Adresse des Servers") },
                    placeholder = { Text("192.168.178.1 oder nas:8200") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { add() }),
                    isError = addError != null,
                    supportingText = addError?.let { e -> { Text(e) } },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { add() }, enabled = addr.isNotBlank() && !addBusy) { Text(if (addBusy) "Prüfe …" else "Hinzufügen") }
                    TextButton(onClick = { adding = false; addError = null }) { Text("Abbrechen") }
                }
            } else {
                TextButton(onClick = { adding = true }) { Text("Adresse eingeben") }
            }
        }
    }
}

/** Ordner eines Medienservers durchsuchen und abspielen */
@Composable
fun DlnaBrowser(server: Dlna.Server, onBack: () -> Unit) {
    val context = LocalContext.current
    val history = remember { HistoryStore(context) }
    val path = remember { mutableStateListOf("0" to server.name) }
    var listing by remember { mutableStateOf<Dlna.Listing?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Map<String, com.hexotronic.fluxplayer.data.HistoryEntry>>(emptyMap()) }
    val cache = remember { HashMap<String, Dlna.Listing>() }
    val current = path.last()

    fun back() { if (path.size > 1) { path.removeAt(path.size - 1); query = "" } else onBack() }
    BackHandler { back() }

    LaunchedEffect(current.first, reload) {
        error = null
        val key = current.first
        val hit = cache[key]
        if (hit != null && reload == 0) { listing = hit; return@LaunchedEffect }
        listing = null
        val r = withContext(Dispatchers.IO) { runCatching { Dlna.browseAll(server, key, max = 5000) } }
        r.onSuccess { cache[key] = it; listing = it }.onFailure { error = it.message ?: "Fehler beim Laden" }
    }
    // Fortschritt beim Zurückkehren aus dem Player auffrischen
    LaunchedEffect(listing) { progress = withContext(Dispatchers.IO) { history.all().associateBy { it.uri } } }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Column(Modifier.weight(1f)) {
                Text(current.second, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    path.forEachIndexed { i, (_, t) ->
                        if (i > 0) Text(" › ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            t, style = MaterialTheme.typography.bodySmall,
                            color = if (i == path.size - 1) MaterialTheme.colorScheme.onSurfaceVariant else Accent,
                            maxLines = 1,
                            modifier = if (i < path.size - 1) Modifier.clickable { while (path.size > i + 1) path.removeAt(path.size - 1); query = "" } else Modifier
                        )
                    }
                }
            }
            IconButton(onClick = { cache.remove(current.first); reload++ }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
        }
        val l = listing
        val q = dlnaFold(query.trim())
        val folders = l?.folders?.filter { q.isEmpty() || dlnaFold(it.title).contains(q) } ?: emptyList()
        val items = l?.items?.filter { q.isEmpty() || dlnaFold(it.title).contains(q) } ?: emptyList()
        if (l != null && l.folders.size + l.items.size > 12) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Leeren") } },
                placeholder = { Text("In diesem Ordner suchen") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        error?.let {
            Column(Modifier.padding(16.dp)) {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { reload++ }) { Text("Erneut versuchen") }
            }
        }
        if (l == null && error == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        if (l != null) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "head") {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        val n = folders.size + items.size
                        Text(
                            if (n == 1) "1 Eintrag" else "$n Einträge",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (items.size > 1) OutlinedButton(onClick = { PlayerActivity.playEntries(context, dlnaEntries(items), 0) }) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(4.dp))
                            Text("Alle abspielen")
                        }
                    }
                    if (l.truncated) Text(
                        "Sehr großer Ordner – es werden die ersten ${l.folders.size + l.items.size} von ${l.total} Einträgen gezeigt.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    if (folders.isEmpty() && items.isEmpty()) Text(
                        if (q.isNotEmpty()) "Nichts gefunden." else "Dieser Ordner ist leer.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)
                    )
                }
                items(folders, key = { "f" + it.id }) { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { path += f.id to f.title; query = "" }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Accent.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Rounded.Folder, null, tint = Accent) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (f.count >= 0) Text(
                                if (f.count == 1) "1 Eintrag" else "${f.count} Einträge",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                itemsIndexed(items, key = { _, it -> "i" + it.id }) { i, it ->
                    val h = progress[it.url]
                    Row(
                        Modifier.fillMaxWidth().clickable { PlayerActivity.playEntries(context, dlnaEntries(items), i) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) {
                            NetImage(it.thumb, if (it.kind == "audio") Icons.Rounded.MusicNote else Icons.Rounded.Movie, Modifier.fillMaxSize())
                            if (h != null && h.inProgress) LinearProgressIndicator(
                                progress = { h.progress }, color = Accent,
                                modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(it.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val meta = listOf(
                                dlnaDuration(it.durationSec),
                                if (it.kind == "audio") "Musik" else dlnaQuality(it.height),
                                if (it.subtitle.isNotBlank()) "Untertitel" else ""
                            ).filter { s -> s.isNotBlank() }.joinToString(" · ")
                            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (h?.watched == true) Icon(Icons.Rounded.CheckCircle, "Gesehen", tint = Accent, modifier = Modifier.size(20.dp))
                    }
                    HorizontalDivider(Modifier.padding(start = 140.dp))
                }
            }
        }
    }
}

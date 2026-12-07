package com.hexotronic.fluxplayer.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.MediaRepository
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.ContinueSync
import com.hexotronic.fluxplayer.lan.LanManager
import com.hexotronic.fluxplayer.data.SortOrder
import com.hexotronic.fluxplayer.data.ThumbCache
import com.hexotronic.fluxplayer.data.VideoFolder
import com.hexotronic.fluxplayer.data.VideoItem
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_AUDIO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasMediaPermission(context: Context): Boolean {
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT >= 34 ->
            granted(Manifest.permission.READ_MEDIA_VIDEO) || granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> granted(Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

@Composable
fun VideosScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val historyStore = remember { HistoryStore(context) }
    var permission by remember { mutableStateOf(hasMediaPermission(context)) }
    var refresh by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permission = hasMediaPermission(context)
        refresh++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permission = hasMediaPermission(context)
        refresh++
    }

    if (!permission) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Rounded.VideoLibrary, null, tint = Accent, modifier = Modifier.size(72.dp))
            Spacer(Modifier.height(16.dp))
            Text("Zugriff auf deine Videos", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "FluxPlayer braucht die Berechtigung, um Videos auf deinem Gerät zu finden. " +
                    "Netzwerk-Streams und „Datei öffnen“ funktionieren auch ohne.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = { launcher.launch(mediaPermissions()) }) { Text("Zugriff erlauben") }
        }
        return
    }

    var loading by remember { mutableStateOf(true) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var history by remember { mutableStateOf<Map<String, HistoryEntry>>(emptyMap()) }
    LaunchedEffect(refresh) {
        val (v, h) = withContext(Dispatchers.IO) {
            MediaRepository.loadVideos(context) to historyStore.all().associateBy { it.uri }
        }
        videos = v
        history = h
        loading = false
    }
    // „Weiterschauen“ mit gekoppelten Geräten abgleichen (höchstens jede Minute, sofort wenn ein Gerät dazukommt)
    val onlinePeers = LanManager.devices.count { it.paired && it.online }
    LaunchedEffect(refresh, onlinePeers) {
        if (!LanManager.isReady) return@LaunchedEffect
        val changed = withContext(Dispatchers.IO) { runCatching { LanManager.syncContinue() }.getOrDefault(false) }
        if (changed) history = withContext(Dispatchers.IO) { historyStore.all().associateBy { it.uri } }
    }

    var showFolders by rememberSaveable { mutableStateOf(true) }
    var openFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf(prefs.sortOrder) }
    var desc by remember { mutableStateOf(prefs.sortDescending) }
    var query by rememberSaveable { mutableStateOf("") }
    var grid by remember { mutableStateOf(prefs.videoGrid) }
    var searching by rememberSaveable { mutableStateOf(false) }

    val folders = remember(videos) { MediaRepository.folders(videos) }
    // „Weiterschauen“: angefangene Videos, die es noch gibt (neueste zuerst)
    val byUri = remember(videos) { videos.associateBy { it.uri.toString() } }
    val continueList = remember(videos, history) {
        history.values.filter { it.inProgress && it.uri in byUri }.sortedByDescending { it.lastPlayed }.take(12).mapNotNull { h -> byUri[h.uri]?.let { it to h } }
    }
    // Videos von gekoppelten Geräten: hier schon angefangen (Verlauf) oder nur dort (Angebot)
    val offers = LanManager.remoteContinue
    val remoteCards = remember(videos, history, offers) {
        history.values.filter { it.inProgress && it.uri !in byUri && it.peer.isNotEmpty() }.map { h ->
            val d = LanManager.devices.firstOrNull { it.id == h.peer }
            RemoteCard(ContinueSync.displayTitle(h.title), d?.name ?: LanManager.deviceNameOrNull(h.peer) ?: "Gerät", d?.platform ?: "windows",
                h.position, h.duration, h.lastPlayed, entry = h)
        } + offers.map { RemoteCard(ContinueSync.displayTitle(it.item.title), it.peerName, it.platform, it.item.position, it.item.duration, it.item.updated, offer = it) }
    }
    val header: (@Composable () -> Unit)? = if (continueList.isEmpty() && remoteCards.isEmpty()) null else {
        {
            ContinueRow(continueList, onRemove = { uri ->
                historyStore.remove(uri)
                history = history - uri
            }, remote = remoteCards, onRemoteRemove = { c ->
                c.entry?.let {
                    historyStore.remove(it.uri)
                    history = history - it.uri
                }
                c.offer?.let { LanManager.dismissRemote(it) }
            })
        }
    }
    val openFolder = folders.firstOrNull { it.id == openFolderId }
    BackHandler(enabled = openFolder != null || searching) {
        if (searching) {
            searching = false
            query = ""
        } else openFolderId = null
    }

    Column(Modifier.fillMaxSize()) {
        // Kopfzeile
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (openFolder != null && !searching) {
                IconButton(onClick = { openFolderId = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
                Text(openFolder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            } else if (searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Videos durchsuchen") },
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                )
            } else {
                FilterChip(selected = showFolders, onClick = { showFolders = true }, label = { Text("Ordner") })
                Spacer(Modifier.width(8.dp))
                FilterChip(selected = !showFolders, onClick = { showFolders = false }, label = { Text("Alle Videos") })
                Spacer(Modifier.weight(1f))
            }
            if (!searching) {
                IconButton(onClick = { searching = true }) { Icon(Icons.Rounded.Search, "Suchen") }
            }
            if (openFolder != null || searching || !showFolders) {
                IconButton(onClick = { grid = !grid; prefs.videoGrid = grid }) {
                    if (grid) Icon(Icons.AutoMirrored.Rounded.ViewList, "Als Liste") else Icon(Icons.Rounded.GridView, "Als Raster")
                }
            }
            SortMenu(sort, desc) { s, d ->
                sort = s; desc = d
                prefs.sortOrder = s; prefs.sortDescending = d
            }
            IconButton(onClick = { refresh++ }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            videos.isEmpty() -> EmptyHint()
            searching -> {
                val list = remember(videos, query, sort, desc) {
                    MediaRepository.sort(videos.filter { it.name.contains(query.trim(), ignoreCase = true) }, sort, desc)
                }
                VideoList(list, history, grid = grid)
            }
            openFolder != null -> VideoList(MediaRepository.sort(openFolder.videos, sort, desc), history, grid = grid)
            showFolders -> FolderList(folders, header) { openFolderId = it.id }
            else -> VideoList(MediaRepository.sort(videos, sort, desc), history, header, grid)
        }
    }
}

@Composable
private fun SortMenu(sort: SortOrder, desc: Boolean, onChange: (SortOrder, Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Sortieren") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOrder.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label + if (s == sort) (if (desc) "  ↓" else "  ↑") else "") },
                    onClick = {
                        onChange(s, if (s == sort) !desc else desc)
                        open = false
                    }
                )
            }
        }
    }
}

@Composable
private fun EmptyHint() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Rounded.Movie, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(12.dp))
        Text("Keine Videos gefunden", style = MaterialTheme.typography.titleMedium)
        Text(
            "Öffne eine Datei über das Ordnersymbol oben oder spiele einen Stream im Tab „Netzwerk“ ab.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun FolderList(folders: List<VideoFolder>, header: (@Composable () -> Unit)? = null, onOpen: (VideoFolder) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        if (header != null) {
            item(key = "header") { header() }
            item(key = "folders-title") { ListTitle("Ordner") }
        }
        items(folders, key = { it.id }) { f ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(f) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Folder, null, tint = Accent, modifier = Modifier.size(32.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${f.videos.size} Video${if (f.videos.size == 1) "" else "s"} · ${Format.size(f.totalSize)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun VideoList(list: List<VideoItem>, history: Map<String, HistoryEntry>, header: (@Composable () -> Unit)? = null, grid: Boolean = false) {
    val context = LocalContext.current
    val play: (Int) -> Unit = { index -> PlayerActivity.playEntries(context, list.map { MediaEntry(it.uri.toString(), it.name) }, index) }
    if (grid) {
        // Raster: große Vorschaubilder, Spaltenzahl passt sich der Breite an
        LazyVerticalGrid(
            columns = GridCells.Adaptive(164.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
                item(key = "videos-title", span = { GridItemSpan(maxLineSpan) }) { ListTitle("Alle Videos") }
            }
            items(list.size, key = { list[it].id }) { index ->
                val v = list[index]
                VideoCard(v, history[v.uri.toString()]) { play(index) }
            }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        if (header != null) {
            item(key = "header") { header() }
            item(key = "videos-title") { ListTitle("Alle Videos") }
        }
        items(list.size, key = { list[it].id }) { index ->
            val v = list[index]
            VideoRow(v, history[v.uri.toString()]) { play(index) }
        }
    }
}

/** Vorschaubild mit Dauer, Gesehen-Haken bzw. Fortschritt */
@Composable
private fun VideoThumb(v: VideoItem, h: HistoryEntry?, modifier: Modifier) {
    val context = LocalContext.current
    val thumb by produceState(initialValue = ThumbCache.peek(v.uri.toString()), v.uri) {
        if (value == null) value = withContext(Dispatchers.IO) { ThumbCache.load(context, v) }
    }
    Box(modifier.aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val bmp = thumb
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Rounded.PlayArrow, null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.align(Alignment.Center))
        }
        if (v.durationMs > 0) {
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
            ) {
                Text(Format.time(v.durationMs), color = Color.White, fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
            }
        }
        if (h != null && h.watched) {
            Surface(
                color = Accent,
                shape = RoundedCornerShape(50),
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
            ) {
                Icon(Icons.Rounded.Check, "Gesehen", tint = Color.White, modifier = Modifier.padding(2.dp).size(14.dp))
            }
        } else if (h != null && h.progress > 0.01f) {
            LinearProgressIndicator(
                progress = { h.progress },
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp),
                color = Accent,
                trackColor = Color.Black.copy(alpha = 0.4f)
            )
        }
    }
}

@Composable
private fun VideoRow(v: VideoItem, h: HistoryEntry?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VideoThumb(v, h, Modifier.width(128.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(v.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            val meta = listOf(Format.resolution(v.width, v.height), Format.size(v.size)).filter { it.isNotEmpty() }
            Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                h?.watched == true -> Text("Gesehen", style = MaterialTheme.typography.bodySmall, color = Accent)
                h != null && h.inProgress -> Text(leftLabel(h, v.durationMs), style = MaterialTheme.typography.bodySmall, color = Accent)
            }
        }
    }
}

@Composable
private fun VideoCard(v: VideoItem, h: HistoryEntry?, onClick: () -> Unit) {
    Column(Modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick)) {
        VideoThumb(v, h, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(v.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 2.dp))
        val meta = when {
            h?.watched == true -> "Gesehen"
            h != null && h.inProgress -> leftLabel(h, v.durationMs)
            else -> listOf(Format.resolution(v.width, v.height), Format.size(v.size)).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Text(meta, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (h != null && (h.watched || h.inProgress)) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp))
    }
}

@Composable
private fun ListTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
    )
}

private fun leftLabel(h: HistoryEntry, fallbackDuration: Long): String = leftLabel(h.position, if (h.duration > 0) h.duration else fallbackDuration)

private fun leftLabel(position: Long, dur: Long): String {
    if (dur <= 0) return "Bei " + Format.time(position)
    val min = ((dur - position).coerceAtLeast(0) / 60_000.0).let { kotlin.math.round(it).toLong() }
    return when {
        min < 1 -> "Noch unter 1 Min."
        min < 60 -> "Noch $min Min."
        else -> "Noch ${min / 60} Std. ${min % 60} Min."
    }
}

/** Karte „Weiterschauen“ von einem gekoppelten Gerät: hier schon angefangen ([entry]) oder nur dort ([offer]) */
internal data class RemoteCard(
    val title: String, val from: String, val platform: String, val position: Long, val duration: Long, val updated: Long,
    val entry: HistoryEntry? = null, val offer: LanManager.RemoteContinue? = null
)

/**
 * Waagerechte Reihe „Weiterschauen“ mit Vorschaubild, Fortschritt und Restzeit (neueste zuerst), dazu Videos von
 * gekoppelten Geräten („vom PC · Name“). Lange drücken = entfernen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ContinueRow(
    entries: List<Pair<VideoItem, HistoryEntry>>,
    onRemove: (String) -> Unit,
    remote: List<RemoteCard> = emptyList(),
    onRemoteRemove: (RemoteCard) -> Unit = {}
) {
    val context = LocalContext.current
    var menuFor by remember { mutableStateOf<String?>(null) }
    // gemeinsam nach Zeitpunkt sortiert
    val cards: List<Any> = remember(entries, remote) {
        (entries.map { it to it.second.lastPlayed } + remote.map { it to it.updated }).sortedByDescending { it.second }.map { it.first }
    }
    Column(Modifier.fillMaxWidth()) {
        ListTitle("Weiterschauen")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards, key = { c ->
                @Suppress("UNCHECKED_CAST")
                when (c) {
                    is RemoteCard -> "r:" + (c.entry?.uri ?: (c.offer!!.peer + "/" + c.offer.item.key))
                    else -> (c as Pair<VideoItem, HistoryEntry>).second.uri
                }
            }) { c ->
                if (c is RemoteCard) {
                    val id = "r:" + (c.entry?.uri ?: (c.offer!!.peer + "/" + c.offer.item.key))
                    val fromLabel = (if (c.platform == "android") "Vom Handy · " else "Vom PC · ") + c.from
                    ContinueCard(
                        title = c.title, detail = fromLabel + " · " + leftLabel(c.position, c.duration),
                        progress = if (c.duration > 0) (c.position.toFloat() / c.duration).coerceIn(0f, 1f) else 0f,
                        thumb = null, placeholder = { Icon(if (c.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.Computer, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.TopStart).padding(10.dp).size(22.dp)) },
                        menuOpen = menuFor == id, onMenu = { menuFor = if (it) id else null },
                        removeLabel = if (c.offer != null) "Hier nicht mehr anbieten" else "Aus „Weiterschauen“ entfernen",
                        onRemove = { onRemoteRemove(c) },
                        onClick = {
                            try {
                                if (c.offer != null) LanManager.playRemote(context, c.offer)
                                else c.entry?.let { h ->
                                    val url = if (h.remote) LanManager.refreshRemoteUrl(h.uri, h.peer, h.media) else h.uri
                                    context.startActivity(PlayerActivity.urlIntent(context, url, c.title, h.position))
                                }
                            } catch (e: Exception) {
                                android.widget.Toast.makeText(context, e.message ?: "Gerät nicht erreichbar", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val (v, h) = c as Pair<VideoItem, HistoryEntry>
                    val thumb by produceState(initialValue = ThumbCache.peek(v.uri.toString()), v.uri) {
                        if (value == null) value = withContext(Dispatchers.IO) { ThumbCache.load(context, v) }
                    }
                    ContinueCard(
                        title = v.name, detail = leftLabel(h, v.durationMs), progress = h.progress, thumb = thumb, placeholder = {},
                        menuOpen = menuFor == h.uri, onMenu = { menuFor = if (it) h.uri else null },
                        removeLabel = "Aus „Weiterschauen“ entfernen", onRemove = { onRemove(h.uri) },
                        onClick = { PlayerActivity.playEntries(context, listOf(MediaEntry(v.uri.toString(), v.name)), 0) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(
    title: String, detail: String, progress: Float, thumb: android.graphics.Bitmap?,
    placeholder: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
    menuOpen: Boolean, onMenu: (Boolean) -> Unit, removeLabel: String, onRemove: () -> Unit, onClick: () -> Unit
) {
    Box {
        Column(
            Modifier
                .width(176.dp)
                .clip(MaterialTheme.shapes.medium)
                .combinedClickable(onClick = onClick, onLongClick = { onMenu(true) })
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)) {
                if (thumb != null) Image(thumb.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) else placeholder()
                Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(50), modifier = Modifier.align(Alignment.Center)) {
                    Icon(Icons.Rounded.PlayArrow, "Weiterschauen", tint = Color.White, modifier = Modifier.padding(6.dp).size(26.dp))
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp),
                    color = Accent,
                    trackColor = Color.Black.copy(alpha = 0.4f)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenu(false) }) {
            DropdownMenuItem(text = { Text(removeLabel) }, onClick = { onMenu(false); onRemove() })
        }
    }
}


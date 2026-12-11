package app.flowpilot.ui.dialog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowpilot.R
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import java.util.Locale
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private const val MIN_ZOOM = 1.0
private const val MAX_ZOOM = 19.0
private const val MIN_RADIUS = 10.0
private const val MAX_RADIUS = 50_000.0

/**
 * Location pick?: a map (OpenStreetMap tiles from [tiles], null = no tiles, e.g. in tests) to tap
 * the location on, with an optional radius. [deviceLocation] starts the map there when the
 * request has no initial location and backs the "My location" button.
 */
@Composable
internal fun LocationDialog(
    request: DialogRequest.LocationPick,
    tiles: TileSource?,
    deviceLocation: Pair<Double, Double>?,
    onAnswer: (DialogResult) -> Unit,
) {
    val start = request.initial ?: deviceLocation
    var centerX by rememberSaveable { mutableDoubleStateOf(Mercator.x(start?.second ?: 10.0)) }
    var centerY by rememberSaveable { mutableDoubleStateOf(Mercator.y(start?.first ?: 30.0)) }
    var zoom by rememberSaveable {
        mutableDoubleStateOf(
            when {
                request.initial != null -> 15.0
                deviceLocation != null -> 13.0
                else -> 2.0
            },
        )
    }
    var marker by remember { mutableStateOf(request.initial) }
    var radius by rememberSaveable { mutableDoubleStateOf(request.radius.coerceIn(MIN_RADIUS, MAX_RADIUS)) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density.toDouble()
    val tileSize = 256.0 * density
    DisposableEffect(tiles) { onDispose { tiles?.close() } }

    val worldSize = tileSize * 2.0.pow(zoom)
    fun screen(lat: Double, lon: Double) = Offset(
        ((Mercator.x(lon) - centerX) * worldSize + size.width / 2.0).toFloat(),
        ((Mercator.y(lat) - centerY) * worldSize + size.height / 2.0).toFloat(),
    )

    // the tiles on screen, loaded at the zoom level below the shown one and scaled up
    val tileZoom = floor(zoom).toInt().coerceIn(0, MAX_ZOOM.toInt())
    val tileScale = 2.0.pow(zoom - tileZoom)
    val count = 1 shl tileZoom
    val shownTile = tileSize * tileScale
    val left = centerX * count * shownTile - size.width / 2.0
    val top = centerY * count * shownTile - size.height / 2.0
    val visible = if (size == IntSize.Zero) emptyList() else buildList {
        for (ty in floor(top / shownTile).toInt()..floor((top + size.height) / shownTile).toInt()) {
            if (ty !in 0 until count) continue
            for (tx in floor(left / shownTile).toInt()..floor((left + size.width) / shownTile).toInt()) {
                add(Triple(TileKey(tileZoom, Math.floorMod(tx, count), ty), tx, ty))
            }
        }
    }
    LaunchedEffect(visible.map { it.first }) { visible.forEach { tiles?.request(it.first) } }

    val primary = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxWidth()
            .height(320.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF20242A))
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    val oldWorld = tileSize * 2.0.pow(zoom)
                    // keep the map point under the fingers in place while zooming
                    val px = centerX + (centroid.x - size.width / 2.0) / oldWorld
                    val py = centerY + (centroid.y - size.height / 2.0) / oldWorld
                    zoom = (zoom + ln(zoomChange.toDouble()) / ln(2.0)).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    val newWorld = tileSize * 2.0.pow(zoom)
                    centerX = px - (centroid.x - size.width / 2.0) / newWorld - pan.x / newWorld
                    centerY = (py - (centroid.y - size.height / 2.0) / newWorld - pan.y / newWorld).coerceIn(0.0, 1.0)
                    centerX -= floor(centerX)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val world = tileSize * 2.0.pow(zoom)
                    val x = centerX + (offset.x - size.width / 2.0) / world
                    val y = (centerY + (offset.y - size.height / 2.0) / world).coerceIn(0.0, 1.0)
                    marker = Mercator.latitude(y) to Mercator.longitude(x - floor(x))
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val gridColor = Color(0xFF353A42)
            for ((key, tx, ty) in visible) {
                val x = (tx * shownTile - left).toFloat()
                val y = (ty * shownTile - top).toFloat()
                val image = tiles?.tiles?.get(key)
                val side = shownTile.roundToInt()
                if (image != null) {
                    drawImage(image, dstOffset = IntOffset(x.roundToInt(), y.roundToInt()), dstSize = IntSize(side, side))
                } else {
                    drawRect(gridColor, Offset(x, y), androidx.compose.ui.geometry.Size(side.toFloat(), side.toFloat()), style = Stroke(1f))
                }
            }
            marker?.let { (lat, lon) ->
                val p = screen(lat, lon)
                if (request.radiusSelection) {
                    // tile pixels are drawn density times larger
                    val r = (radius / Mercator.metersPerPixel(lat, zoom) * density).toFloat()
                    drawCircle(primary.copy(alpha = 0.18f), r, p)
                    drawCircle(primary, r, p, style = Stroke(2.dp.toPx()))
                }
                drawCircle(Color.White, 9.dp.toPx(), p)
                drawCircle(primary, 7.dp.toPx(), p)
            }
        }
        Column(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            MapButton(Icons.Filled.Add, stringResource(R.string.map_zoom_in)) { zoom = (floor(zoom) + 1).coerceAtMost(MAX_ZOOM) }
            MapButton(Icons.Filled.Remove, stringResource(R.string.map_zoom_out)) { zoom = (floor(zoom) - 1).coerceAtLeast(MIN_ZOOM) }
            if (deviceLocation != null) {
                MapButton(Icons.Filled.MyLocation, stringResource(R.string.map_my_location)) {
                    centerX = Mercator.x(deviceLocation.second)
                    centerY = Mercator.y(deviceLocation.first)
                    zoom = zoom.coerceAtLeast(15.0)
                    marker = deviceLocation
                }
            }
        }
        val uri = LocalUriHandler.current
        Text(
            stringResource(R.string.map_attribution),
            fontSize = 10.sp,
            color = Color(0xFF1B1E22),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .background(Color.White.copy(alpha = 0.75f))
                .clickable { runCatching { uri.openUri(OsmTiles.COPYRIGHT_URL) } }
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
    Text(
        marker?.let { (lat, lon) -> String.format(Locale.ROOT, "%.6f, %.6f", lat, lon) }
            ?: stringResource(R.string.map_tap_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (request.radiusSelection) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.map_radius, radius.roundToInt()), Modifier.padding(end = 8.dp))
        }
        // logarithmic, so 10 m and 50 km are both reachable
        Slider(
            value = ((ln(radius) - ln(MIN_RADIUS)) / (ln(MAX_RADIUS) - ln(MIN_RADIUS))).toFloat(),
            onValueChange = { radius = exp(ln(MIN_RADIUS) + it * (ln(MAX_RADIUS) - ln(MIN_RADIUS))).roundToNice() },
        )
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { marker?.let { (lat, lon) -> onAnswer(DialogResult.Location(lat, lon, radius)) } },
        okEnabled = marker != null,
    )
}

/** Rounds to 2 significant digits (e.g. 254 → 250), as nobody picks 1 237 m on a slider. */
private fun Double.roundToNice(): Double {
    val step = 10.0.pow(floor(kotlin.math.log10(this)) - 1)
    return (this / step).roundToInt() * step
}

@Composable
private fun MapButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .padding(2.dp)
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC131518)),
    ) {
        Icon(icon, contentDescription = label, tint = Color(0xFFE0E3E8))
    }
}

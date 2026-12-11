package app.flowpilot.ui.dialog

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** A map tile: zoom level and tile column/row (slippy map numbering). */
data class TileKey(val z: Int, val x: Int, val y: Int)

/** Web Mercator: coordinates as fractions (0..1) of the world map, as the map tiles use them. */
object Mercator {
    fun x(longitude: Double) = (longitude + 180.0) / 360.0

    fun y(latitude: Double): Double {
        val lat = Math.toRadians(latitude.coerceIn(-85.0511, 85.0511))
        return (1.0 - ln(tan(lat) + 1.0 / cos(lat)) / PI) / 2.0
    }

    fun longitude(x: Double) = x * 360.0 - 180.0

    fun latitude(y: Double) = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y))))

    /** Meters per tile pixel (256 pixels per tile) at [latitude] and [zoom]. */
    fun metersPerPixel(latitude: Double, zoom: Double) =
        40_075_016.686 * cos(Math.toRadians(latitude)) / (256.0 * Math.pow(2.0, zoom))
}

/** Source of map images; [tiles] holds what has been loaded, [request] loads more. */
interface TileSource {
    val tiles: Map<TileKey, ImageBitmap>

    fun request(key: TileKey)

    fun close()
}

/**
 * OpenStreetMap tiles as the OSMF tile usage policy asks (RESEARCH §25): the HTTPS URL, an
 * identifying User-Agent, a disk cache kept for 7 days, only the tiles on screen (no prefetch),
 * few parallel downloads. The attribution is shown on the map.
 */
class OsmTiles(context: Context) : TileSource {
    private val dir = File(context.cacheDir, "osm-tiles")
    private val userAgent: String = run {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        "FlowPilot/${version ?: "1"} (private Android automation app)"
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = Semaphore(2)
    private val pending = HashSet<TileKey>()
    private val order = ArrayDeque<TileKey>()
    override val tiles = mutableStateMapOf<TileKey, ImageBitmap>()

    override fun request(key: TileKey) {
        if (key in tiles || !pending.add(key)) return
        scope.launch {
            val image = load(key)
            launch(Dispatchers.Main) {
                pending.remove(key)
                if (image != null) {
                    tiles[key] = image
                    order.addLast(key)
                    while (order.size > MEMORY_TILES) tiles.remove(order.removeFirst())
                }
            }
        }
    }

    private suspend fun load(key: TileKey): ImageBitmap? {
        val file = File(dir, "${key.z}/${key.x}/${key.y}.png")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MILLIS
        if (!fresh) {
            downloads.withPermit {
                try {
                    val connection = URL("https://tile.openstreetmap.org/${key.z}/${key.x}/${key.y}.png")
                        .openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = 15_000
                        connection.readTimeout = 20_000
                        connection.setRequestProperty("User-Agent", userAgent)
                        if (file.exists()) connection.ifModifiedSince = file.lastModified()
                        when (connection.responseCode) {
                            HttpURLConnection.HTTP_OK -> {
                                val bytes = connection.inputStream.use { it.readBytes() }
                                file.parentFile?.mkdirs()
                                val temp = File(file.path + ".part")
                                temp.writeBytes(bytes)
                                temp.renameTo(file)
                            }
                            HttpURLConnection.HTTP_NOT_MODIFIED -> file.setLastModified(System.currentTimeMillis())
                        }
                    } finally {
                        connection.disconnect()
                    }
                } catch (_: IOException) {
                    // offline: a stale tile is better than none
                }
            }
        }
        if (!file.exists()) return null
        return BitmapFactory.decodeFile(file.path)?.asImageBitmap()
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        private const val MAX_AGE_MILLIS = 7L * 24 * 3600 * 1000
        private const val MEMORY_TILES = 120
        const val COPYRIGHT_URL = "https://www.openstreetmap.org/copyright"
    }
}

package coil.compose

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import io.github.hexotronic.lauscher.desktop.toFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import java.io.File
import java.net.URI

/** Coil's AsyncImage for covers (files) and thumbnails (URLs), loaded off the UI thread and cached. */
@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
) {
    val key = ImageCache.keyOf(model)
    val bitmap by produceState<ImageBitmap?>(ImageCache.cached(key), key) {
        if (value == null && key != null) value = withContext(Dispatchers.IO) { ImageCache.load(key, model) }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = contentDescription,
            modifier = modifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
        )
    }
}

internal object ImageCache {
    private const val MAX_SIDE = 720
    private val cache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 80
    }

    fun keyOf(model: Any?): String? = when (model) {
        null -> null
        is File -> model.absolutePath + "@" + model.lastModified()
        is Uri -> model.toFile()?.let { it.absolutePath + "@" + it.lastModified() } ?: model.toString()
        else -> model.toString().takeIf { it.isNotBlank() }
    }

    @Synchronized
    fun cached(key: String?): ImageBitmap? = key?.let { cache[it] }

    fun load(key: String, model: Any?): ImageBitmap? = runCatching {
        val bytes = when (model) {
            is File -> model.readBytes()
            is Uri -> model.toFile()?.readBytes() ?: URI(model.toString()).toURL().readBytes()
            is String -> if (model.startsWith("http://") || model.startsWith("https://")) {
                val conn = URI(model).toURL().openConnection()
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                conn.getInputStream().use { it.readBytes() }
            } else {
                File(model).readBytes()
            }
            else -> return null
        }
        val image = SkiaImage.makeFromEncoded(bytes)
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(image.width, image.height))
        val result = if (scale < 1f) {
            val w = (image.width * scale).toInt().coerceAtLeast(1)
            val h = (image.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap()
            bmp.allocN32Pixels(w, h)
            Canvas(bmp).drawImageRect(image, Rect.makeWH(w.toFloat(), h.toFloat()))
            SkiaImage.makeFromBitmap(bmp).toComposeImageBitmap()
        } else {
            image.toComposeImageBitmap()
        }
        synchronized(this) { cache[key] = result }
        result
    }.getOrNull()
}

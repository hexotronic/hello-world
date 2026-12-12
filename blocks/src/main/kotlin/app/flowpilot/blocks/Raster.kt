package app.flowpilot.blocks

import kotlin.math.roundToInt

/**
 * An image held in memory by a fiber (Image load … Image write): ARGB pixels row by row and the
 * MIME type it was loaded from.
 */
class Raster(val width: Int, val height: Int, val pixels: IntArray, val mimeType: String) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height)
    }

    fun pixel(x: Int, y: Int) = pixels[y * width + x]

    /** Keeps [cropWidth] × [cropHeight] pixels from [left], [top]. */
    fun crop(left: Int, top: Int, cropWidth: Int, cropHeight: Int): Raster {
        require(left >= 0 && top >= 0 && cropWidth > 0 && cropHeight > 0 && left + cropWidth <= width && top + cropHeight <= height)
        val out = IntArray(cropWidth * cropHeight)
        for (y in 0 until cropHeight) System.arraycopy(pixels, (top + y) * width + left, out, y * cropWidth, cropWidth)
        return Raster(cropWidth, cropHeight, out, mimeType)
    }

    /** Mirrors top/bottom ([vertical]) and/or left/right ([horizontal]). */
    fun flip(vertical: Boolean, horizontal: Boolean): Raster {
        if (!vertical && !horizontal) return this
        val out = IntArray(pixels.size)
        for (y in 0 until height) for (x in 0 until width) {
            val sx = if (horizontal) width - 1 - x else x
            val sy = if (vertical) height - 1 - y else y
            out[y * width + x] = pixels[sy * width + sx]
        }
        return Raster(width, height, out, mimeType)
    }

    /** Rotates clockwise by [degrees], rounded to the nearest multiple of 90. */
    fun rotate(degrees: Double): Raster {
        val quarter = Math.floorMod((degrees / 90.0).roundToInt(), 4)
        if (quarter == 0) return this
        val w = if (quarter == 2) width else height
        val h = if (quarter == 2) height else width
        val out = IntArray(pixels.size)
        for (y in 0 until height) for (x in 0 until width) {
            val (nx, ny) = when (quarter) {
                1 -> (height - 1 - y) to x
                2 -> (width - 1 - x) to (height - 1 - y)
                else -> y to (width - 1 - x)
            }
            out[ny * w + nx] = pixels[y * width + x]
        }
        return Raster(w, h, out, mimeType)
    }

    /**
     * Scales to [newWidth] × [newHeight]: whole-number enlargements keep sharp edges (nearest
     * pixel), reductions average the covered pixels, everything else is bilinear.
     */
    fun rescale(newWidth: Int, newHeight: Int): Raster {
        require(newWidth > 0 && newHeight > 0)
        if (newWidth == width && newHeight == height) return this
        val out = IntArray(newWidth * newHeight)
        val integral = newWidth % width == 0 && newHeight % height == 0
        val shrink = newWidth <= width && newHeight <= height
        for (y in 0 until newHeight) for (x in 0 until newWidth) {
            out[y * newWidth + x] = when {
                integral -> pixel(x * width / newWidth, y * height / newHeight)
                shrink -> average(x * width / newWidth, y * height / newHeight,
                    maxOf((x + 1) * width / newWidth, x * width / newWidth + 1), maxOf((y + 1) * height / newHeight, y * height / newHeight + 1))
                else -> bilinear((x + 0.5) * width / newWidth - 0.5, (y + 0.5) * height / newHeight - 0.5)
            }
        }
        return Raster(newWidth, newHeight, out, mimeType)
    }

    private fun average(x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var a = 0L
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0
        for (y in y0 until minOf(y1, height)) for (x in x0 until minOf(x1, width)) {
            val p = pixel(x, y)
            a += p ushr 24
            r += (p ushr 16) and 0xFF
            g += (p ushr 8) and 0xFF
            b += p and 0xFF
            n++
        }
        return argb((a / n).toInt(), (r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun bilinear(fx: Double, fy: Double): Int {
        val x0 = fx.toInt().coerceIn(0, width - 1)
        val y0 = fy.toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)
        val tx = (fx - x0).coerceIn(0.0, 1.0)
        val ty = (fy - y0).coerceIn(0.0, 1.0)
        fun channel(shift: Int): Int {
            fun c(x: Int, y: Int) = (pixel(x, y) ushr shift) and 0xFF
            val top = c(x0, y0) * (1 - tx) + c(x1, y0) * tx
            val bottom = c(x0, y1) * (1 - tx) + c(x1, y1) * tx
            return (top * (1 - ty) + bottom * ty).roundToInt().coerceIn(0, 255)
        }
        return argb(channel(24), channel(16), channel(8), channel(0))
    }

    /** Average color of the [size] × [size] square around [cx], [cy] (clipped to the image). */
    fun sample(cx: Int, cy: Int, size: Int): ColorSample {
        require(size >= 1 && size % 2 == 1)
        require(cx in 0 until width && cy in 0 until height)
        val half = size / 2
        val x0 = maxOf(0, cx - half)
        val y0 = maxOf(0, cy - half)
        val p = average(x0, y0, minOf(width, cx + half + 1), minOf(height, cy + half + 1))
        return ColorSample(
            "RGB",
            listOf(((p ushr 16) and 0xFF) / 255.0, ((p ushr 8) and 0xFF) / 255.0, (p and 0xFF) / 255.0),
            (p ushr 24) / 255.0,
        )
    }

    companion object {
        fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Result of Image sample color: the color model, its normalized components and the alpha. */
data class ColorSample(val model: String, val components: List<Double>, val alpha: Double)

/** Image MIME types FlowPilot can write. */
object ImageTypes {
    const val JPEG = "image/jpeg"
    const val PNG = "image/png"
    const val WEBP = "image/webp"
    const val SVG = "image/svg+xml"

    val WRITABLE = listOf(JPEG, PNG, WEBP)

    fun extension(mimeType: String) = when (mimeType) {
        JPEG -> "jpg"
        PNG -> "png"
        WEBP -> "webp"
        SVG -> "svg"
        else -> "img"
    }

    /** Accepts a MIME type or a file extension ("jpg", ".png"). */
    fun normalize(text: String?): String? {
        val t = text?.trim()?.lowercase()?.removePrefix(".") ?: return null
        return when (t) {
            "jpg", "jpeg", JPEG -> JPEG
            "png", PNG -> PNG
            "webp", WEBP -> WEBP
            "svg", SVG -> SVG
            else -> null
        }
    }
}

package app.flowpilot.icons

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves the icons of [IconCatalog] as white PNGs: content://<package>.icons/<name>.png
 * (optional query `size` in pixels, 24–512, default 96). Read-only and harmless, hence exported,
 * so other apps and the system UI can open the URIs too (RESEARCH §36).
 */
class IconProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/png"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Icons are read-only")
        val name = nameOf(uri) ?: throw FileNotFoundException("No icon ${uri.lastPathSegment}")
        val vector = IconCatalog.icons[name] ?: throw FileNotFoundException("No icon $name")
        val size = uri.getQueryParameter("size")?.toIntOrNull()?.coerceIn(24, 512) ?: DEFAULT_SIZE
        val context = context ?: throw FileNotFoundException("No context")
        val dir = File(context.cacheDir, "icons").apply { mkdirs() }
        val file = File(dir, "${name}_$size.png")
        if (!file.exists()) {
            val tmp = File(dir, "${name}_$size.tmp")
            tmp.outputStream().use { render(vector, size).compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val DEFAULT_SIZE = 96

        fun authority(packageName: String) = "$packageName.icons"

        fun uriOf(packageName: String, name: String) = "content://${authority(packageName)}/$name.png"

        /** The catalog name of an icon URI of this provider, or null. */
        fun nameOf(uri: Uri): String? = uri.lastPathSegment?.removeSuffix(".png")?.takeIf { it in IconCatalog.icons }

        fun nameOf(uri: String?): String? = uri?.let { runCatching { nameOf(Uri.parse(it)) }.getOrNull() }

        /** [vector] drawn white on transparent, [size] × [size] pixels. */
        fun render(vector: ImageVector, size: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(size / vector.viewportWidth, size / vector.viewportHeight)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = -1
                style = Paint.Style.FILL
            }
            drawGroup(canvas, vector.root, paint)
            return bitmap
        }

        private fun drawGroup(canvas: Canvas, group: VectorGroup, paint: Paint) {
            canvas.save()
            canvas.translate(group.translationX + group.pivotX, group.translationY + group.pivotY)
            canvas.rotate(group.rotation)
            canvas.scale(group.scaleX, group.scaleY)
            canvas.translate(-group.pivotX, -group.pivotY)
            for (node in group) {
                when (node) {
                    is VectorGroup -> drawGroup(canvas, node, paint)
                    is VectorPath -> {
                        val path = node.pathData.toPath().asAndroidPath()
                        path.fillType = if (node.pathFillType == PathFillType.EvenOdd) {
                            android.graphics.Path.FillType.EVEN_ODD
                        } else {
                            android.graphics.Path.FillType.WINDING
                        }
                        paint.alpha = (node.fillAlpha * 255).toInt().coerceIn(0, 255)
                        canvas.drawPath(path, paint)
                    }
                }
            }
            canvas.restore()
        }
    }
}

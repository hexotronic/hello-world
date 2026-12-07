package com.hexotronic.fluxplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.View
import android.widget.RemoteViews
import com.hexotronic.fluxplayer.MainActivity
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.R
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.ContinueSync
import com.hexotronic.fluxplayer.ui.theme.ThemeSpec
import java.io.File
import java.util.concurrent.Executors

/**
 * Startbildschirm-Widget „Weiterschauen“: das zuletzt angefangene Video mit Vorschaubild, Restzeit und Fortschritt,
 * darunter zwei weitere. Antippen setzt an der gespeicherten Stelle fort. Aktualisiert sich, sobald sich der Verlauf
 * ändert (Wiedergabe, Abgleich mit dem PC, Entfernen) – gebündelt, höchstens alle 1,5 s.
 */
class ContinueWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done: PendingResult? = goAsync() // null, wenn nicht aus einer Übertragung aufgerufen
        io.execute {
            try {
                update(context.applicationContext, manager, ids)
            } catch (_: Exception) {
            } finally {
                done?.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        requestUpdate(context, 0)
    }

    companion object {
        const val MAX = 3
        private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "FluxWidget").apply { isDaemon = true } }
        private val main = Handler(Looper.getMainLooper())
        private var pending: Runnable? = null
        private val thumbs = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

        private fun ids(context: Context): IntArray = try {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ContinueWidget::class.java))
        } catch (_: Exception) {
            IntArray(0)
        }

        /** Verlauf hat sich geändert: Widgets (falls vorhanden) gebündelt neu zeichnen */
        fun requestUpdate(context: Context, delayMs: Long = 1500) {
            val app = context.applicationContext
            synchronized(this) {
                pending?.let { main.removeCallbacks(it) }
                val r = Runnable {
                    val ids = ids(app)
                    if (ids.isNotEmpty()) io.execute { runCatching { update(app, AppWidgetManager.getInstance(app), ids) } }
                }
                pending = r
                main.postDelayed(r, delayMs)
            }
        }

        /** Angefangene Videos, neueste zuerst; lokale Dateien nur, wenn es sie noch gibt */
        fun entries(context: Context, history: List<HistoryEntry> = HistoryStore(context).all()): List<HistoryEntry> =
            history.filter { it.inProgress }.sortedByDescending { it.lastPlayed }.asSequence().filter { exists(context, it.uri) }.take(MAX).toList()

        private fun exists(context: Context, uri: String): Boolean = try {
            val u = Uri.parse(uri)
            when (u.scheme?.lowercase()) {
                "file" -> File(u.path ?: "").exists()
                null, "" -> File(uri).exists()
                "content" -> context.contentResolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } ?: false
                else -> true // Netz, NAS, Gerät im Heimnetz: beim Antippen prüfen
            }
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            true
        }

        /** „Noch 12 Min.“ bzw. „Bei 03:20“ */
        fun detail(e: HistoryEntry): String {
            if (e.duration <= 0) return "Bei " + com.hexotronic.fluxplayer.util.Format.time(e.position)
            val min = Math.round((e.duration - e.position).coerceAtLeast(0) / 60_000.0)
            return when {
                min < 1 -> "Noch unter 1 Min."
                min < 60 -> "Noch $min Min."
                else -> "Noch ${min / 60} Std. ${min % 60} Min."
            }
        }

        private fun thumb(context: Context, uri: String): Bitmap? {
            thumbs.get(uri)?.let { return it }
            val u = Uri.parse(uri)
            val bmp = try {
                when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> null
                    u.scheme == "content" -> context.contentResolver.loadThumbnail(u, Size(320, 180), null)
                    u.scheme == "file" -> ThumbnailUtils.createVideoThumbnail(File(u.path ?: ""), Size(320, 180), null)
                    else -> null
                }
            } catch (_: Exception) {
                null
            } ?: return null
            thumbs.put(uri, bmp)
            return bmp
        }

        private fun open(context: Context, e: HistoryEntry, request: Int): PendingIntent =
            PendingIntent.getActivity(
                context, request,
                PlayerActivity.historyIntent(context, e.uri, ContinueSync.displayTitle(e.title), e.position)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** Weitere Zeilen unter dem großen Eintrag, je nach Höhe des Widgets (dp; 0 = unbekannt) */
        fun rowsFor(heightDp: Int): Int = when {
            heightDp <= 0 -> 1
            heightDp >= 172 -> 2
            heightDp >= 136 -> 1
            else -> 0
        }

        /** Inhalt des Widgets */
        fun views(context: Context, list: List<HistoryEntry>, withThumbs: Boolean = true, rows: Int = 2): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_continue)
            val accent = runCatching { android.graphics.Color.parseColor(Prefs(context).accentColor) }.getOrDefault(android.graphics.Color.parseColor(ThemeSpec.DEFAULT_ACCENT))
            v.setTextColor(R.id.w_header, accent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) v.setColorStateList(R.id.w_progress, "setProgressTintList", ColorStateList.valueOf(accent))
            val app = PendingIntent.getActivity(
                context, 90, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            v.setOnClickPendingIntent(R.id.w_header, app)
            val empty = list.isEmpty()
            v.setViewVisibility(R.id.w_empty, if (empty) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.w_main, if (empty) View.GONE else View.VISIBLE)
            if (empty) v.setOnClickPendingIntent(R.id.w_empty, app)
            list.getOrNull(0)?.let { e ->
                v.setTextViewText(R.id.w_title, ContinueSync.displayTitle(e.title))
                v.setTextViewText(R.id.w_detail, detail(e))
                v.setProgressBar(R.id.w_progress, 1000, (e.progress * 1000).toInt(), false)
                val bmp = if (withThumbs) thumb(context, e.uri) else null
                if (bmp != null) v.setImageViewBitmap(R.id.w_thumb, bmp) else v.setImageViewResource(R.id.w_thumb, android.R.color.transparent)
                v.setOnClickPendingIntent(R.id.w_main, open(context, e, 100))
            }
            val rowIds = listOf(Triple(R.id.w_row1, R.id.w_row1_title, R.id.w_row1_detail), Triple(R.id.w_row2, R.id.w_row2_title, R.id.w_row2_detail))
            rowIds.forEachIndexed { i, (row, title, det) ->
                val e = if (i < rows) list.getOrNull(i + 1) else null
                v.setViewVisibility(row, if (e == null) View.GONE else View.VISIBLE)
                if (e != null) {
                    v.setTextViewText(title, ContinueSync.displayTitle(e.title))
                    v.setTextViewText(det, detail(e).removePrefix("Noch ").replace(" Min.", " min").replace(" Std.", " h"))
                    v.setOnClickPendingIntent(row, open(context, e, 101 + i))
                }
            }
            return v
        }

        internal fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val list = entries(context)
            for (id in ids) {
                // Hochformat: größte Höhe (Querformat: kleinste) – zusätzliche Zeilen nur, wenn sie ganz hineinpassen
                val h = runCatching { manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) }.getOrDefault(0)
                manager.updateAppWidget(id, views(context, list, rows = rowsFor(h)))
            }
        }
    }
}

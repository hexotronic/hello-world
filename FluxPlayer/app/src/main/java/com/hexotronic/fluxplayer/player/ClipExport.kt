package com.hexotronic.fluxplayer.player

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** Ausschnitt speichern: echte Quelle (MediaExtractor) und Ziele (MediaMuxer bzw. rohe MP3-Daten) in Filme/Musik. */
object ClipExport {
    class ExtractorSource(private val ex: MediaExtractor) : ClipCutter.Source {
        override fun select(index: Int) = ex.selectTrack(index)
        override fun seekTo(us: Long) = ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        override fun sampleTrack() = ex.sampleTrackIndex
        override fun sampleTime() = ex.sampleTime
        override fun isSync() = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
        override fun read(buf: ByteBuffer) = ex.readSampleData(buf, 0)
        override fun advance() = ex.advance()
    }

    class MuxerSink(private val muxer: MediaMuxer, private val rotation: Int, private val mp4: Boolean) : ClipCutter.Sink {
        private val info = MediaCodec.BufferInfo()
        private var running = false
        override fun addTrack(track: ClipCutter.Track): Int = muxer.addTrack(track.format as MediaFormat)
        override fun start() {
            if (mp4 && rotation in setOf(90, 180, 270)) muxer.setOrientationHint(rotation)
            muxer.start()
            running = true
        }
        override fun write(track: Int, buf: ByteBuffer, size: Int, ptsUs: Long, sync: Boolean) {
            info.set(0, size, ptsUs, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            buf.position(0).limit(size)
            muxer.writeSampleData(track, buf, info)
        }
        override fun finish() {
            try { muxer.stop() } finally { running = false; muxer.release() }
        }
        override fun abort() {
            if (running) runCatching { muxer.stop() }
            running = false
            runCatching { muxer.release() }
        }
    }

    /** MP3-Rahmen sind eigenständig: einfach hintereinander schreiben */
    class RawSink(private val out: OutputStream) : ClipCutter.Sink {
        private var tmp = ByteArray(0)
        override fun addTrack(track: ClipCutter.Track) = 0
        override fun start() {}
        override fun write(track: Int, buf: ByteBuffer, size: Int, ptsUs: Long, sync: Boolean) {
            if (tmp.size < size) tmp = ByteArray(size)
            buf.position(0)
            buf.get(tmp, 0, size)
            out.write(tmp, 0, size)
        }
        override fun finish() = out.close()
        override fun abort() { runCatching { out.close() } }
    }

    /** Spuren der Datei (blockiert, Hintergrund-Thread) */
    fun open(context: Context, uri: Uri, headers: Map<String, String>): Pair<MediaExtractor, List<ClipCutter.Track>> {
        val ex = MediaExtractor()
        try {
            when (uri.scheme?.lowercase()) {
                "http", "https" -> ex.setDataSource(uri.toString(), headers)
                "file" -> ex.setDataSource(uri.path ?: error("Pfad fehlt"))
                "nas" -> ex.setDataSource(com.hexotronic.fluxplayer.nas.NasMediaDataSource(com.hexotronic.fluxplayer.nas.NasManager.get(context).open(uri.toString())))
                "gdrive" -> ex.setDataSource(com.hexotronic.fluxplayer.nas.NasMediaDataSource(com.hexotronic.fluxplayer.gdrive.GDrive.get(context).open(uri.toString())))
                else -> ex.setDataSource(context, uri, headers)
            }
            val tracks = (0 until ex.trackCount).map { i ->
                val f = ex.getTrackFormat(i)
                fun int(k: String) = if (f.containsKey(k)) runCatching { f.getInteger(k) }.getOrDefault(0) else 0
                ClipCutter.Track(
                    index = i,
                    mime = f.getString(MediaFormat.KEY_MIME) ?: "",
                    language = if (f.containsKey(MediaFormat.KEY_LANGUAGE)) f.getString(MediaFormat.KEY_LANGUAGE) else null,
                    durationUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0,
                    maxInputSize = int(MediaFormat.KEY_MAX_INPUT_SIZE),
                    rotation = int("rotation-degrees"),
                    format = f
                )
            }
            return ex to tracks
        } catch (e: Exception) {
            ex.release()
            throw e
        }
    }

    /** Für Streams, die MediaExtractor nicht lesen kann, gleich eine verständliche Meldung */
    fun unsupportedReason(uri: Uri): String? {
        val s = uri.toString().lowercase()
        val scheme = uri.scheme?.lowercase() ?: ""
        val path = s.substringBefore('?').substringBefore('#')
        return when {
            scheme in setOf("rtsp", "rtmp", "udp", "rtp", "srt") || path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".ism") ||
                path.contains(".ism/") -> "Bei Live-Streams und HLS/DASH-Adressen ist „Ausschnitt speichern“ nicht möglich."
            path.endsWith(".avi") || path.endsWith(".wmv") || path.endsWith(".asf") || path.endsWith(".flv") || path.endsWith(".rm") ||
                path.endsWith(".rmvb") || path.endsWith(".divx") -> "Dieses Dateiformat (${path.substringAfterLast('.').uppercase()}) kann das Handy nicht " +
                "ohne Umwandeln schneiden. Am PC geht es mit „Clip exportieren“."
            else -> null
        }
    }

    private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimEnd('.').take(80).ifBlank { "Ausschnitt" }

    private fun stamp(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d.%02d.%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d.%02d".format(s / 60, s % 60)
    }

    fun fileName(title: String, startMs: Long, endMs: Long, ext: String): String =
        "${safeName(title.substringBeforeLast('.').ifBlank { title })} (${stamp(startMs)}–${stamp(endMs)}).$ext"

    class Target(val uri: Uri?, val file: File?, val location: String, val name: String)

    /**
     * Ein laufendes Speichern (für den Fall, dass die App dabei abstürzt oder beendet wird): beim nächsten Start
     * wird die halbe Datei gelöscht und das erneute Speichern angeboten.
     */
    data class Pending(
        val source: String, val title: String, val startMs: Long, val endMs: Long, val audioOnly: Boolean, val lang: String?,
        val target: String, val name: String
    ) {
        fun toJson(): String = JSONObject().put("source", source).put("title", title).put("start", startMs).put("end", endMs)
            .put("audio", audioOnly).put("lang", lang ?: "").put("target", target).put("name", name).toString()

        companion object {
            fun fromJson(s: String): Pending? = runCatching {
                val o = JSONObject(s)
                Pending(
                    o.getString("source"), o.optString("title"), o.getLong("start"), o.getLong("end"), o.optBoolean("audio"),
                    o.optString("lang").ifBlank { null }, o.getString("target"), o.optString("name")
                )
            }.getOrNull()
        }
    }

    private const val PREFS = "clip_export"
    private const val KEY = "pending"

    /** sofort (commit) speichern – ein Absturz direkt danach darf den Eintrag nicht verlieren */
    fun remember(context: Context, p: Pending?) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (p == null) e.remove(KEY) else e.putString(KEY, p.toJson())
        e.commit()
    }

    /**
     * Nach einem Absturz: unterbrochenes Speichern liefern (einmal) und seine halbe Datei löschen – auch den
     * unfertigen („ausstehenden“) Eintrag in Filme/Musik, den sonst erst Android nach einer Woche wegräumt.
     */
    fun recover(context: Context): Pending? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val s = prefs.getString(KEY, null) ?: return null
        prefs.edit().remove(KEY).commit()
        val p = Pending.fromJson(s) ?: return null
        runCatching {
            if (p.target.startsWith("content:")) context.contentResolver.delete(Uri.parse(p.target), null, null)
            else File(p.target).delete()
        }
        return p
    }

    /** unterbrochenes Speichern noch einmal ausführen (blockiert, Hintergrund-Thread) */
    fun redo(context: Context, p: Pending, cancelled: () -> Boolean, progress: (Float) -> Unit): Saved =
        save(context, Uri.parse(p.source), emptyMap(), p.title, p.startMs, p.endMs, p.audioOnly, p.lang, cancelled, progress)

    data class Saved(val uri: Uri, val location: String, val name: String, val result: ClipCutter.Result)

    private fun createTarget(context: Context, plan: ClipCutter.Plan, name: String): Target {
        val audio = plan.audioOnly
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val dir = (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/FluxPlayer"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, plan.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = context.contentResolver.insert(collection, values) ?: error("Speicherort nicht verfügbar")
            return Target(uri, null, (if (audio) "Musik" else "Filme") + "/FluxPlayer", name)
        }
        val dir = context.getExternalFilesDir(if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) ?: context.filesDir
        dir.mkdirs()
        val f = File(dir, name)
        return Target(null, f, dir.absolutePath, name)
    }

    /**
     * Schneidet [startMs]–[endMs] aus [uri] und speichert in Filme/FluxPlayer bzw. Musik/FluxPlayer.
     * Blockiert; Abbruch über [cancelled] (die Teil-Datei wird gelöscht).
     */
    fun save(
        context: Context, uri: Uri, headers: Map<String, String>, title: String, startMs: Long, endMs: Long,
        audioOnly: Boolean, preferredLang: String?, cancelled: () -> Boolean, progress: (Float) -> Unit
    ): Saved {
        unsupportedReason(uri)?.let { throw IllegalStateException(it) }
        val (ex, tracks) = try {
            open(context, uri, headers)
        } catch (e: Exception) {
            throw IllegalStateException("Die Datei lässt sich zum Schneiden nicht öffnen (${e.message ?: e.javaClass.simpleName}).")
        }
        try {
            val plan = ClipCutter.plan(tracks, audioOnly, preferredLang, Build.VERSION.SDK_INT)
            plan.error?.let { throw IllegalStateException(it) }
            val target = createTarget(context, plan, fileName(title, startMs, endMs, plan.extension))
            remember(context, Pending(uri.toString(), title, startMs, endMs, audioOnly, preferredLang, (target.uri ?: Uri.fromFile(target.file)).let {
                if (it.scheme == "file") it.path ?: "" else it.toString()
            }, target.name))
            val cr = context.contentResolver
            var pfd: ParcelFileDescriptor? = null
            var ok = false
            try {
                val sink: ClipCutter.Sink = when (plan.container) {
                    ClipCutter.Container.MP3 -> RawSink(if (target.uri != null) cr.openOutputStream(target.uri, "w")!! else FileOutputStream(target.file!!))
                    else -> {
                        val fmt = if (plan.container == ClipCutter.Container.WEBM) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                        val muxer = if (target.uri != null) {
                            pfd = cr.openFileDescriptor(target.uri, "rw") ?: error("Datei lässt sich nicht anlegen")
                            MediaMuxer(pfd.fileDescriptor, fmt)
                        } else MediaMuxer(target.file!!.absolutePath, fmt)
                        MuxerSink(muxer, plan.video?.rotation ?: 0, plan.container == ClipCutter.Container.MP4)
                    }
                }
                val r = ClipCutter.cut(ExtractorSource(ex), sink, plan, startMs * 1000, endMs * 1000, cancelled, progress)
                pfd?.close()
                pfd = null
                if (target.uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cr.update(target.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }
                ok = true
                return Saved(target.uri ?: Uri.fromFile(target.file), target.location, target.name, r)
            } finally {
                runCatching { pfd?.close() }
                if (!ok) {
                    target.uri?.let { runCatching { cr.delete(it, null, null) } }
                    target.file?.delete()
                }
                remember(context, null)
            }
        } finally {
            ex.release()
        }
    }

    /** Vorab: was gespeichert würde (für den Dialog) */
    fun preview(context: Context, uri: Uri, headers: Map<String, String>, audioOnly: Boolean, preferredLang: String?): ClipCutter.Plan {
        unsupportedReason(uri)?.let { return ClipCutter.Plan(null, null, null, error = it) }
        val (ex, tracks) = try {
            open(context, uri, headers)
        } catch (e: Exception) {
            return ClipCutter.Plan(null, null, null, error = "Die Datei lässt sich zum Schneiden nicht öffnen.")
        }
        ex.release()
        return ClipCutter.plan(tracks, audioOnly, preferredLang, Build.VERSION.SDK_INT)
    }
}

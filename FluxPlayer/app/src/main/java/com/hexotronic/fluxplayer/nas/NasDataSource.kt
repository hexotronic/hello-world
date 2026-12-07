package com.hexotronic.fluxplayer.nas

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Media3-Datenquelle für nas://-Adressen: liest in großen Stücken (1 MB) und holt das nächste Stück schon im
 * Hintergrund, damit SMB-/WebDAV-Laufzeiten im WLAN nicht ruckeln. Spulen = einfach an anderer Stelle weiterlesen.
 */
@OptIn(UnstableApi::class)
class NasDataSource(private val opener: (String) -> NasReader) : BaseDataSource(true) {
    constructor(mgr: NasManager) : this({ mgr.open(it) })

    private class Chunk(val start: Long, val data: ByteArray, val len: Int)

    private var reader: NasReader? = null
    private var uri: Uri? = null
    private var pos = 0L
    private var left = 0L
    private var cur: Chunk? = null
    private var next: Future<Chunk>? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val r = try { opener(dataSpec.uri.toString()) } catch (e: Exception) { throw asDataSourceException(e) }
        reader = r
        if (r.size >= 0 && dataSpec.position > r.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        pos = dataSpec.position
        left = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            r.size >= 0 -> r.size - pos
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return left
    }

    private fun fetch(r: NasReader, start: Long): Chunk {
        val want = if (r.size >= 0) minOf(CHUNK.toLong(), r.size - start).toInt() else CHUNK
        if (want <= 0) return Chunk(start, ByteArray(0), 0)
        val b = ByteArray(want)
        var n = 0
        while (n < want) {
            val k = r.read(start + n, b, n, want - n)
            if (k <= 0) break
            n += k
        }
        return Chunk(start, b, n)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: return C.RESULT_END_OF_INPUT
        var c = cur
        if (c == null || pos < c.start || pos >= c.start + c.len) {
            val f = next
            c = try {
                if (f != null && !f.isCancelled) {
                    val got = runCatching { f.get() }.getOrNull()
                    if (got != null && pos >= got.start && pos < got.start + got.len) got else fetch(r, pos)
                } else fetch(r, pos)
            } catch (e: Exception) { throw asDataSourceException(e) }
            next = null
            cur = c
            if (c.len == 0) return C.RESULT_END_OF_INPUT
            // nächstes Stück schon holen
            val nextStart = c.start + c.len
            if (r.size < 0 || nextStart < r.size) next = pool.submit<Chunk> { fetch(r, nextStart) }
        }
        val inChunk = (pos - c.start).toInt()
        var n = minOf(length, c.len - inChunk)
        if (left != C.LENGTH_UNSET.toLong()) n = minOf(n.toLong(), left).toInt()
        System.arraycopy(c.data, inChunk, buffer, offset, n)
        pos += n
        if (left != C.LENGTH_UNSET.toLong()) left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        next?.cancel(false)
        next = null
        cur = null
        runCatching { reader?.close() }
        reader = null
        uri = null
        if (opened) { opened = false; transferEnded() }
    }

    class Factory(private val mgr: NasManager) : DataSource.Factory {
        override fun createDataSource(): DataSource = NasDataSource(mgr)
    }

    companion object {
        const val CHUNK = 1024 * 1024
        private val pool: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "nas-read").apply { isDaemon = true } }

        fun asDataSourceException(e: Throwable): DataSourceException {
            if (e is DataSourceException) return e
            val ne = e as? NasException ?: (e.cause as? NasException)
            val code = when {
                ne == null -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                ne.code == "ENOENT" || ne.status == SmbStatus.OBJECT_NAME_NOT_FOUND || ne.status == SmbStatus.OBJECT_PATH_NOT_FOUND || ne.status == SmbStatus.NO_SUCH_FILE -> PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                ne.code == "EAUTH" || ne.code == "EACCES" || ne.code == "EPRIVATE" || ne.code == "ECLIENT" || ne.code == "ENOCLIENT" || ne.status in SmbStatus.AUTH || ne.code.startsWith("CERT_") -> PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                else -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            }
            return DataSourceException(ne?.message ?: e.message, e, code)
        }
    }
}

/** Wählt je Adresse: nas:// → NAS, gdrive:// → Google Drive, sonst die normale Datenquelle (Datei, content://, http …) */
@OptIn(UnstableApi::class)
class NasAwareDataSource(private val nas: DataSource, private val other: DataSource, private val gdrive: DataSource? = null) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        nas.addTransferListener(transferListener)
        gdrive?.addTransferListener(transferListener)
        other.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme
        val ds = when {
            scheme.equals("nas", true) -> nas
            scheme.equals("gdrive", true) && gdrive != null -> gdrive
            else -> other
        }
        active = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        try { active?.close() } finally { active = null }
    }

    class Factory(private val context: Context, private val fallback: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val gd = com.hexotronic.fluxplayer.gdrive.GDrive.get(context)
            return NasAwareDataSource(NasDataSource(NasManager.get(context)), fallback.createDataSource(), NasDataSource { gd.open(it) })
        }
    }
}

/** Für MediaExtractor („Ausschnitt speichern“): NAS-Datei als MediaDataSource, mit 1-MB-Zwischenspeicher */
class NasMediaDataSource(private val reader: NasReader) : android.media.MediaDataSource() {
    private val block = ByteArray(NasDataSource.CHUNK)
    private var blockStart = -1L
    private var blockLen = 0

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (reader.size in 0..position) return -1
        if (blockStart < 0 || position < blockStart || position >= blockStart + blockLen) {
            // große Lesewünsche direkt, kleine über den Block
            if (size >= block.size) return reader.read(position, buffer, offset, size)
            var n = 0
            val want = if (reader.size >= 0) minOf(block.size.toLong(), reader.size - position).toInt() else block.size
            while (n < want) { val k = reader.read(position + n, block, n, want - n); if (k <= 0) break; n += k }
            if (n <= 0) return -1
            blockStart = position; blockLen = n
        }
        val at = (position - blockStart).toInt()
        val n = minOf(size, blockLen - at)
        System.arraycopy(block, at, buffer, offset, n)
        return n
    }

    override fun getSize(): Long = reader.size

    override fun close() = reader.close()
}

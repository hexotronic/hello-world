package com.hexotronic.fluxplayer.player

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Ein Kapitel: Beginn/Ende in Millisekunden. */
data class Chapter(val startMs: Long, val endMs: Long, val title: String)

/**
 * Kapitel aus MKV/WebM (Matroska „Chapters“) und MP4/MOV/M4V (Nero „chpl“ bzw. QuickTime-Kapitelspur) lesen.
 * Media3 liefert keine Kapitel, daher ein eigener, kleiner Leser: liest nur die nötigen Bereiche der Datei
 * (Kopf, SeekHead, Kapitel bzw. „moov“), nie die Videodaten.
 */
object ChapterReader {

    /** Lesezugriff an beliebiger Stelle (Datei, ParcelFileDescriptor oder Byte-Array im Test). */
    interface Source {
        val size: Long
        /** Liest bis zu [len] Bytes ab [pos]; Anzahl oder -1 am Ende. */
        fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int
    }

    class BytesSource(private val data: ByteArray) : Source {
        override val size: Long get() = data.size.toLong()
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len.toLong(), data.size - pos).toInt()
            System.arraycopy(data, pos.toInt(), buf, off, n)
            return n
        }
    }

    class ChannelSource(private val ch: FileChannel) : Source {
        override val size: Long = ch.size()
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = ch.read(ByteBuffer.wrap(buf, off, len), pos)
    }

    fun read(file: java.io.File, durationMs: Long = 0L): List<Chapter> =
        RandomAccessFile(file, "r").use { read(ChannelSource(it.channel), durationMs) }

    /** Kapitel (sortiert, mit Ende) oder leer. [durationMs] ergänzt das Ende des letzten Kapitels. */
    fun read(src: Source, durationMs: Long = 0L): List<Chapter> {
        val head = ByteArray(12)
        if (readFully(src, 0, head, 12) < 12) return emptyList()
        val raw = try {
            when {
                u32(head, 0) == 0x1A45DFA3L -> Matroska(src).chapters()
                String(head, 4, 4, Charsets.ISO_8859_1) in MP4_FIRST -> Mp4(src).chapters()
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
        return finish(raw, durationMs)
    }

    /** Sortieren, Doppelte entfernen, Ende = Beginn des nächsten (bzw. Dauer), leere Titel benennen. */
    internal fun finish(raw: List<Pair<Long, String>>, durationMs: Long): List<Chapter> {
        val sorted = raw.filter { it.first >= 0 }.sortedBy { it.first }.distinctBy { it.first }
        if (sorted.isEmpty()) return emptyList()
        return sorted.mapIndexed { i, (start, title) ->
            val end = if (i + 1 < sorted.size) sorted[i + 1].first else if (durationMs > start) durationMs else Long.MAX_VALUE
            Chapter(start, end, title.trim().ifEmpty { "Kapitel ${i + 1}" })
        }
    }

    /** Index des Kapitels zur Zeit [ms] oder -1. */
    fun indexAt(chapters: List<Chapter>, ms: Long): Int {
        for (i in chapters.indices.reversed()) if (ms >= chapters[i].startMs - 50) return i
        return -1
    }

    enum class Skip { INTRO, CREDITS }

    // gleiche Regeln wie am PC (features.js)
    private val INTRO_RE = Regex("""\b(intro|opening|vorspann|recap|rückblick|previously|zuvor|cold open)\b|^op\d*$|^op\s|^prologue$""", RegexOption.IGNORE_CASE)
    private val CREDITS_RE = Regex("""\b(credits?|abspann|ending|outro|end ?roll|nachspann)\b|^ed\d*$|^ed\s""", RegexOption.IGNORE_CASE)

    /** Kapitel zum Überspringen? Intro/Rückblick bzw. Abspann. */
    fun skipKind(title: String?): Skip? {
        val t = title?.trim().orEmpty()
        if (t.isEmpty()) return null
        if (INTRO_RE.containsMatchIn(t)) return Skip.INTRO
        if (CREDITS_RE.containsMatchIn(t)) return Skip.CREDITS
        return null
    }

    private val MP4_FIRST = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "pnot")

    // ------------------------------------------------------------------ Hilfen
    private fun readFully(src: Source, pos: Long, buf: ByteArray, len: Int): Int {
        var got = 0
        while (got < len) {
            val n = src.read(pos + got, buf, got, len - got)
            if (n <= 0) break
            got += n
        }
        return got
    }

    private fun bytes(src: Source, pos: Long, len: Long): ByteArray {
        require(len in 0..MAX_BLOCK) { "zu groß" }
        val b = ByteArray(len.toInt())
        if (readFully(src, pos, b, b.size) < b.size) throw IllegalStateException("Datei zu kurz")
        return b
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)
    private fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private const val MAX_BLOCK = 16L shl 20

    // ------------------------------------------------------------------ Matroska / WebM
    private class Matroska(val src: Source) {
        private class El(val id: Long, val dataPos: Long, val size: Long) {
            val end: Long get() = if (size < 0) Long.MAX_VALUE else dataPos + size
        }

        /** Element-Kopf an [pos]: ID (mit Längenbit) und Größe (−1 = unbekannt) */
        private fun header(pos: Long): El? {
            val b = ByteArray(12)
            val n = readFully(src, pos, b, 12)
            if (n < 2) return null
            val idLen = vintLen(b[0])
            if (idLen == 0 || idLen > 4 || idLen >= n) return null
            var id = 0L
            for (i in 0 until idLen) id = (id shl 8) or (b[i].toLong() and 0xFF)
            val sLen = vintLen(b[idLen])
            if (sLen == 0 || idLen + sLen > n) return null
            var size = (b[idLen].toLong() and 0xFF) and (0xFF shr sLen).toLong()
            var allOnes = size == (0xFF shr sLen).toLong()
            for (i in 1 until sLen) {
                val v = b[idLen + i].toLong() and 0xFF
                if (v != 0xFFL) allOnes = false
                size = (size shl 8) or v
            }
            return El(id, pos + idLen + sLen, if (allOnes) -1 else size)
        }

        private fun vintLen(first: Byte): Int {
            val v = first.toInt() and 0xFF
            for (i in 0 until 8) if (v and (0x80 shr i) != 0) return i + 1
            return 0
        }

        private fun children(parent: El, limit: Long = parent.end): Sequence<El> = sequence {
            var p = parent.dataPos
            val end = minOf(limit, src.size)
            while (p < end) {
                val e = header(p) ?: break
                yield(e)
                if (e.size < 0) break
                p = e.end
            }
        }

        private fun uint(e: El): Long {
            if (e.size !in 1..8) return 0
            val b = bytes(src, e.dataPos, e.size)
            var v = 0L
            for (x in b) v = (v shl 8) or (x.toLong() and 0xFF)
            return v
        }

        private fun str(e: El): String = String(bytes(src, e.dataPos, e.size.coerceIn(0, 4096)), Charsets.UTF_8).trimEnd('\u0000')

        fun chapters(): List<Pair<Long, String>> {
            val ebml = header(0) ?: return emptyList()
            val seg = header(ebml.end) ?: return emptyList()
            if (seg.id != 0x18538067L) return emptyList()
            var chaptersPos = -1L
            // Kopf des Segments bis zum ersten Cluster durchsehen; SeekHead verweist auf Kapitel am Dateiende
            for (e in children(seg)) {
                when (e.id) {
                    0x1043A770L -> return parseChapters(e)
                    0x114D9B74L -> chaptersPos = seekTo(e, 0x1043A770L)?.let { seg.dataPos + it } ?: chaptersPos
                    0x1F43B675L -> break
                }
                if (e.size < 0) break
            }
            if (chaptersPos >= 0 && chaptersPos < src.size) {
                val e = header(chaptersPos)
                if (e != null && e.id == 0x1043A770L) return parseChapters(e)
            }
            return emptyList()
        }

        /** SeekHead: Position (relativ zum Segment) des Elements [target] */
        private fun seekTo(seekHead: El, target: Long): Long? {
            for (s in children(seekHead)) {
                if (s.id != 0x4DBBL) continue
                var id = -1L
                var pos = -1L
                for (f in children(s)) {
                    when (f.id) {
                        0x53ABL -> id = bytes(src, f.dataPos, f.size.coerceIn(0, 8)).fold(0L) { a, x -> (a shl 8) or (x.toLong() and 0xFF) }
                        0x53ACL -> pos = uint(f)
                    }
                }
                if (id == target && pos >= 0) return pos
            }
            return null
        }

        private fun parseChapters(ch: El): List<Pair<Long, String>> {
            val editions = children(ch).filter { it.id == 0x45B9L }.map { ed ->
                var hidden = false
                var default = false
                val atoms = mutableListOf<Pair<Long, String>>()
                for (e in children(ed)) {
                    when (e.id) {
                        0x45BDL -> hidden = uint(e) == 1L
                        0x45DBL -> default = uint(e) == 1L
                        0xB6L -> atom(e)?.let { atoms += it }
                    }
                }
                Triple(hidden, default, atoms)
            }.toList()
            val pick = editions.firstOrNull { it.second && !it.first && it.third.isNotEmpty() }
                ?: editions.firstOrNull { !it.first && it.third.isNotEmpty() }
                ?: editions.firstOrNull { it.third.isNotEmpty() }
            return pick?.third.orEmpty()
        }

        /** Ein Kapitel (Unterkapitel werden nicht einzeln gezeigt) */
        private fun atom(a: El): Pair<Long, String>? {
            var start = -1L
            var hidden = false
            var enabled = true
            val names = mutableListOf<Pair<String, String>>() // Sprache, Titel
            for (e in children(a)) {
                when (e.id) {
                    0x91L -> start = uint(e)
                    0x98L -> hidden = uint(e) == 1L
                    0x4598L -> enabled = uint(e) != 0L
                    0x80L -> {
                        var s = ""
                        var lang = ""
                        for (d in children(e)) {
                            when (d.id) {
                                0x85L -> s = str(d)
                                0x437CL -> if (lang.isEmpty()) lang = str(d)
                                0x437DL -> lang = str(d)
                            }
                        }
                        if (s.isNotBlank()) names += lang.lowercase(Locale.ROOT) to s
                    }
                }
            }
            if (start < 0 || hidden || !enabled) return null
            val want = Locale.getDefault().language
            val title = names.firstOrNull { it.first.startsWith(want) || (want == "de" && it.first.startsWith("ger")) }?.second
                ?: names.firstOrNull()?.second.orEmpty()
            return start / 1_000_000 to title
        }
    }

    // ------------------------------------------------------------------ MP4 / MOV
    private class Mp4(val src: Source) {
        private class Box(val type: String, val dataPos: Long, val end: Long)

        private fun boxes(from: Long, to: Long): Sequence<Box> = sequence {
            var p = from
            val end = minOf(to, src.size)
            val h = ByteArray(16)
            while (p + 8 <= end) {
                if (readFully(src, p, h, 16) < 8) break
                var size = u32(h, 0)
                val type = String(h, 4, 4, Charsets.ISO_8859_1)
                var hdr = 8
                if (size == 1L) { size = u64(h, 8); hdr = 16 } else if (size == 0L) size = end - p
                if (size < hdr) break
                yield(Box(type, p + hdr, minOf(p + size, end)))
                p += size
            }
        }

        private fun child(b: Box, type: String) = boxes(b.dataPos, b.end).firstOrNull { it.type == type }
        private fun data(b: Box) = bytes(src, b.dataPos, b.end - b.dataPos)

        fun chapters(): List<Pair<Long, String>> {
            val moov = boxes(0, src.size).firstOrNull { it.type == "moov" } ?: return emptyList()
            val chpl = child(moov, "udta")?.let { child(it, "chpl") }
            val nero = chpl?.let { nero(data(it)) }.orEmpty()
            return nero.ifEmpty { quickTime(moov) }
        }

        /** Nero-Kapitel: Version/Flags, (Version 1: 4 Bytes), Anzahl, je Start (100 ns) + Titel */
        fun nero(b: ByteArray): List<Pair<Long, String>> {
            var o = 4
            if (b[0].toInt() != 0) o += 4
            val n = b[o].toInt() and 0xFF
            o += 1
            val out = mutableListOf<Pair<Long, String>>()
            repeat(n) {
                if (o + 9 > b.size) return out
                val start = u64(b, o) / 10_000
                val len = b[o + 8].toInt() and 0xFF
                o += 9
                if (o + len > b.size) return out
                out += start to String(b, o, len, Charsets.UTF_8)
                o += len
            }
            return out
        }

        /** QuickTime-Kapitel: Textspur, auf die eine andere Spur per tref/chap verweist */
        fun quickTime(moov: Box): List<Pair<Long, String>> {
            val traks = boxes(moov.dataPos, moov.end).filter { it.type == "trak" }.toList()
            val ids = traks.mapNotNull { t -> trackId(t)?.let { it to t } }.toMap()
            val chapIds = traks.flatMap { t ->
                child(t, "tref")?.let { child(it, "chap") }?.let { c -> val b = data(c); (0 until b.size / 4).map { u32(b, it * 4) } }.orEmpty()
            }
            val trak = chapIds.firstNotNullOfOrNull { ids[it] } ?: return emptyList()
            return textSamples(trak)
        }

        private fun trackId(t: Box): Long? {
            val tkhd = child(t, "tkhd") ?: return null
            val b = data(tkhd)
            return if (b[0].toInt() == 1) u32(b, 20) else u32(b, 12)
        }

        private fun textSamples(trak: Box): List<Pair<Long, String>> {
            val mdia = child(trak, "mdia") ?: return emptyList()
            val mdhd = data(child(mdia, "mdhd") ?: return emptyList())
            val timescale = if (mdhd[0].toInt() == 1) u32(mdhd, 20) else u32(mdhd, 12)
            if (timescale <= 0) return emptyList()
            val stbl = child(mdia, "minf")?.let { child(it, "stbl") } ?: return emptyList()
            // Zeiten
            val stts = data(child(stbl, "stts") ?: return emptyList())
            val times = mutableListOf<Long>()
            var t = 0L
            for (i in 0 until u32(stts, 4).toInt().coerceAtMost(10000)) {
                val count = u32(stts, 8 + i * 8)
                val delta = u32(stts, 12 + i * 8)
                for (k in 0 until count.coerceAtMost(10000)) { times += t; t += delta }
            }
            // Größen
            val stsz = data(child(stbl, "stsz") ?: return emptyList())
            val fixed = u32(stsz, 4)
            val nSamples = u32(stsz, 8).toInt().coerceAtMost(times.size)
            val sizes = List(nSamples) { if (fixed != 0L) fixed else u32(stsz, 12 + it * 4) }
            // Chunk-Offsets
            val offsets = child(stbl, "stco")?.let { c -> val b = data(c); List(u32(b, 4).toInt()) { u32(b, 8 + it * 4) } }
                ?: child(stbl, "co64")?.let { c -> val b = data(c); List(u32(b, 4).toInt()) { u64(b, 8 + it * 8) } }
                ?: return emptyList()
            val stsc = data(child(stbl, "stsc") ?: return emptyList())
            val runs = List(u32(stsc, 4).toInt()) { Pair(u32(stsc, 8 + it * 12).toInt(), u32(stsc, 12 + it * 12).toInt()) }
            val out = mutableListOf<Pair<Long, String>>()
            var sample = 0
            for (chunk in 1..offsets.size) {
                val per = runs.lastOrNull { it.first <= chunk }?.second ?: break
                var pos = offsets[chunk - 1]
                for (k in 0 until per) {
                    if (sample >= nSamples) break
                    val size = sizes[sample]
                    if (size >= 2 && size < 4096) {
                        val b = bytes(src, pos, size)
                        val len = u16(b, 0).coerceAtMost(b.size - 2)
                        val text = if (len >= 2 && (b[2].toInt() and 0xFF) == 0xFE && (b[3].toInt() and 0xFF) == 0xFF) String(b, 2, len, Charsets.UTF_16)
                        else String(b, 2, len, Charsets.UTF_8)
                        out += times[sample] * 1000 / timescale to text
                    }
                    pos += size
                    sample++
                }
            }
            return out
        }
    }
}

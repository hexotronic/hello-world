package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure

/**
 * QR code encoder (ISO/IEC 18004, model 2) for QR code generate: one segment in numeric,
 * alphanumeric or byte (UTF-8) mode, versions 1 to 40, automatic mask selection.
 */
class QrCode private constructor(val version: Int, val size: Int, private val modules: Array<BooleanArray>, val mask: Int) {
    /** True for a dark module at column [x], row [y]. */
    fun dark(x: Int, y: Int): Boolean = modules[y][x]

    /** Error correction levels with the bits used in the format information. */
    enum class Ecc(val id: String, val label: String, val formatBits: Int) {
        LOW("low", "Low (7 %)", 1),
        MEDIUM("medium", "Medium (15 %)", 0),
        QUARTILE("quartile", "Quartile (25 %)", 3),
        HIGH("high", "High (30 %)", 2),
        ;

        companion object {
            val CHOICES = entries.map { app.flowpilot.engine.Choice(it.id, it.label) }

            fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
        }
    }

    private enum class Mode(val indicator: Int, val countBits: IntArray) {
        NUMERIC(0x1, intArrayOf(10, 12, 14)),
        ALPHANUMERIC(0x2, intArrayOf(9, 11, 13)),
        BYTE(0x4, intArrayOf(8, 16, 16)),
        ;

        fun countBits(version: Int) = countBits[if (version <= 9) 0 else if (version <= 26) 1 else 2]
    }

    private class Bits {
        val data = ArrayList<Boolean>()

        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) data += (value ushr i) and 1 != 0
        }
    }

    companion object {
        private const val ALPHANUMERIC = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

        // error correction codewords per block and number of blocks, by level (L, M, Q, H) and version
        private val ECC_PER_BLOCK = arrayOf(
            intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
            intArrayOf(-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        )
        private val BLOCKS = arrayOf(
            intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
            intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
            intArrayOf(-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68),
            intArrayOf(-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81),
        )

        private fun levelIndex(ecc: Ecc) = when (ecc) {
            Ecc.LOW -> 0
            Ecc.MEDIUM -> 1
            Ecc.QUARTILE -> 2
            Ecc.HIGH -> 3
        }

        /** Modules available for data and error correction after all function patterns. */
        internal fun rawDataModules(version: Int): Int {
            var result = (16 * version + 128) * version + 64
            if (version >= 2) {
                val align = version / 7 + 2
                result -= (25 * align - 10) * align - 55
                if (version >= 7) result -= 36
            }
            return result
        }

        internal fun dataCodewords(version: Int, ecc: Ecc): Int {
            val level = levelIndex(ecc)
            return rawDataModules(version) / 8 - ECC_PER_BLOCK[level][version] * BLOCKS[level][version]
        }

        /**
         * Encodes [text] with at least [ecc]; [forceMask] 0..7 skips the mask selection,
         * [minVersion] forces a larger symbol. Fails if the text doesn't fit into version 40.
         */
        fun encode(text: String, ecc: Ecc = Ecc.MEDIUM, forceMask: Int? = null, minVersion: Int = 1): QrCode {
            require(forceMask == null || forceMask in 0..7)
            val mode = when {
                text.isNotEmpty() && text.all { it in '0'..'9' } -> Mode.NUMERIC
                text.isNotEmpty() && text.all { it in ALPHANUMERIC } -> Mode.ALPHANUMERIC
                else -> Mode.BYTE
            }
            val bytes = text.toByteArray(Charsets.UTF_8)
            val count = if (mode == Mode.BYTE) bytes.size else text.length
            val payload = Bits()
            when (mode) {
                Mode.NUMERIC -> {
                    var i = 0
                    while (i < text.length) {
                        val n = minOf(3, text.length - i)
                        payload.append(text.substring(i, i + n).toInt(), n * 3 + 1)
                        i += n
                    }
                }
                Mode.ALPHANUMERIC -> {
                    var i = 0
                    while (i + 1 < text.length) {
                        payload.append(ALPHANUMERIC.indexOf(text[i]) * 45 + ALPHANUMERIC.indexOf(text[i + 1]), 11)
                        i += 2
                    }
                    if (i < text.length) payload.append(ALPHANUMERIC.indexOf(text[i]), 6)
                }
                Mode.BYTE -> bytes.forEach { payload.append(it.toInt() and 0xFF, 8) }
            }
            var version = minVersion.coerceIn(1, 40)
            while (true) {
                val needed = 4 + mode.countBits(version) + payload.data.size
                if (count < (1 shl mode.countBits(version)) && needed <= dataCodewords(version, ecc) * 8) break
                if (version == 40) throw BlockFailure("Content too long for a QR code (${bytes.size} bytes)")
                version++
            }
            val bits = Bits()
            bits.append(mode.indicator, 4)
            bits.append(count, mode.countBits(version))
            bits.data += payload.data
            val capacity = dataCodewords(version, ecc) * 8
            bits.append(0, minOf(4, capacity - bits.data.size))
            bits.append(0, (8 - bits.data.size % 8) % 8)
            var pad = 0xEC
            while (bits.data.size < capacity) {
                bits.append(pad, 8)
                pad = pad xor 0xEC xor 0x11
            }
            val data = IntArray(bits.data.size / 8) { i -> (0 until 8).fold(0) { acc, b -> (acc shl 1) or if (bits.data[i * 8 + b]) 1 else 0 } }
            return Builder(version, ecc).build(interleave(data, version, ecc), forceMask)
        }

        /** Splits the data codewords into blocks, appends Reed-Solomon codewords and interleaves them. */
        private fun interleave(data: IntArray, version: Int, ecc: Ecc): IntArray {
            val level = levelIndex(ecc)
            val blocks = BLOCKS[level][version]
            val eccLength = ECC_PER_BLOCK[level][version]
            val raw = rawDataModules(version) / 8
            val shortBlocks = blocks - raw % blocks
            val shortLength = raw / blocks
            val divisor = ReedSolomon.divisor(eccLength)
            val all = ArrayList<IntArray>()
            var k = 0
            for (i in 0 until blocks) {
                val length = shortLength - eccLength + if (i < shortBlocks) 0 else 1
                val dat = data.copyOfRange(k, k + length)
                k += length
                val ec = ReedSolomon.remainder(dat, divisor)
                // short blocks get a placeholder so all blocks have the same length
                val block = if (i < shortBlocks) dat + intArrayOf(-1) + ec else dat + ec
                all += block
            }
            val result = ArrayList<Int>(raw)
            for (i in all[0].indices) {
                for (j in all.indices) {
                    if (i != shortLength - eccLength || j >= shortBlocks) result += all[j][i]
                }
            }
            return result.toIntArray()
        }
    }

    private object ReedSolomon {
        private fun multiply(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor ((y ushr i) and 1) * x
            }
            return z
        }

        fun divisor(degree: Int): IntArray {
            val result = IntArray(degree)
            result[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in result.indices) {
                    result[j] = multiply(result[j], root)
                    if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
                }
                root = multiply(root, 0x02)
            }
            return result
        }

        fun remainder(data: IntArray, divisor: IntArray): IntArray {
            val result = IntArray(divisor.size)
            for (b in data) {
                val factor = b xor result[0]
                System.arraycopy(result, 1, result, 0, result.size - 1)
                result[result.size - 1] = 0
                for (i in result.indices) result[i] = result[i] xor multiply(divisor[i], factor)
            }
            return result
        }
    }

    private class Builder(val version: Int, val ecc: Ecc) {
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val function = Array(size) { BooleanArray(size) }

        fun set(x: Int, y: Int, dark: Boolean) {
            modules[y][x] = dark
            function[y][x] = true
        }

        fun build(codewords: IntArray, forceMask: Int?): QrCode {
            drawFunctionPatterns()
            drawCodewords(codewords)
            val mask = forceMask ?: (0 until 8).minBy { m ->
                applyMask(m)
                drawFormat(m)
                penalty().also { applyMask(m) }
            }
            applyMask(mask)
            drawFormat(mask)
            return QrCode(version, size, modules, mask)
        }

        private fun drawFunctionPatterns() {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            finder(3, 3)
            finder(size - 4, 3)
            finder(3, size - 4)
            val positions = alignmentPositions()
            val last = positions.size - 1
            for (i in positions.indices) for (j in positions.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0)) continue
                alignment(positions[i], positions[j])
            }
            drawFormat(0)
            drawVersion()
        }

        private fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                set(x, y, dist != 2 && dist != 4)
            }
        }

        private fun alignment(cx: Int, cy: Int) {
            for (dy in -2..2) for (dx in -2..2) set(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
        }

        private fun alignmentPositions(): IntArray {
            if (version == 1) return IntArray(0)
            val count = version / 7 + 2
            val step = (version * 8 + count * 3 + 5) / (count * 4 - 4) * 2
            val result = IntArray(count)
            result[0] = 6
            var pos = size - 7
            for (i in count - 1 downTo 1) {
                result[i] = pos
                pos -= step
            }
            return result
        }

        private fun drawFormat(mask: Int) {
            val data = ecc.formatBits shl 3 or mask
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = (data shl 10 or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9 until 15) set(14 - i, 8, bit(i))
            for (i in 0 until 8) set(size - 1 - i, 8, bit(i))
            for (i in 8 until 15) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        private fun drawVersion() {
            if (version < 7) return
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = version shl 12 or rem
            for (i in 0 until 18) {
                val dark = (bits ushr i) and 1 != 0
                val a = size - 11 + i % 3
                val b = i / 3
                set(a, b, dark)
                set(b, a, dark)
            }
        }

        private fun drawCodewords(codewords: IntArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) {
                    for (j in 0 until 2) {
                        val x = right - j
                        val upward = (right + 1) and 2 == 0
                        val y = if (upward) size - 1 - vert else vert
                        if (!function[y][x] && i < codewords.size * 8) {
                            modules[y][x] = (codewords[i ushr 3] ushr (7 - (i and 7))) and 1 != 0
                            i++
                        }
                    }
                }
                right -= 2
            }
        }

        private fun applyMask(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                if (function[y][x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (invert) modules[y][x] = !modules[y][x]
            }
        }

        private fun penalty(): Int {
            var result = 0
            fun at(x: Int, y: Int, horizontal: Boolean) = if (horizontal) modules[y][x] else modules[x][y]
            for (horizontal in listOf(true, false)) {
                for (a in 0 until size) {
                    var run = 1
                    for (b in 1 until size) {
                        if (at(b, a, horizontal) == at(b - 1, a, horizontal)) {
                            run++
                        } else {
                            if (run >= 5) result += 3 + run - 5
                            run = 1
                        }
                    }
                    if (run >= 5) result += 3 + run - 5
                    // finder-like 1:1:3:1:1 with four light modules on one side
                    for (b in 0..size - 11) {
                        val p1 = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
                        val m1 = p1.indices.all { at(b + it, a, horizontal) == p1[it] }
                        val m2 = p1.indices.all { at(b + it, a, horizontal) == p1[p1.size - 1 - it] }
                        if (m1) result += 40
                        if (m2) result += 40
                    }
                }
            }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = modules[y][x]
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3
            }
            val dark = modules.sumOf { row -> row.count { it } }
            val total = size * size
            val k = (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1
            result += k.coerceAtLeast(0) * 10
            return result
        }
    }

    /** SVG document with [padding] light modules around, one unit per module. */
    fun toSvg(padding: Int): String {
        val full = size + padding * 2
        val path = StringBuilder()
        for (y in 0 until size) for (x in 0 until size) {
            if (dark(x, y)) path.append("M${x + padding},${y + padding}h1v1h-1z")
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<svg xmlns=\"http://www.w3.org/2000/svg\" version=\"1.1\" viewBox=\"0 0 $full $full\" shape-rendering=\"crispEdges\">\n" +
            "<rect width=\"100%\" height=\"100%\" fill=\"#FFFFFF\"/>\n" +
            "<path d=\"$path\" fill=\"#000000\"/>\n</svg>\n"
    }

    /** Opaque black and white raster, one pixel per module, with [padding] light pixels around. */
    fun toRaster(padding: Int, mimeType: String): Raster {
        val full = size + padding * 2
        val pixels = IntArray(full * full) { WHITE }
        for (y in 0 until size) for (x in 0 until size) {
            if (dark(x, y)) pixels[(y + padding) * full + x + padding] = BLACK
        }
        return Raster(full, full, pixels, mimeType)
    }

    private val WHITE get() = 0xFFFFFFFF.toInt()
    private val BLACK get() = 0xFF000000.toInt()
}

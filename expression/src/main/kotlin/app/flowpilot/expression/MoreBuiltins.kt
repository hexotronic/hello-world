package app.flowpilot.expression

import java.math.BigInteger
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException
import java.security.MessageDigest
import java.text.Normalizer
import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.tan
import kotlin.math.truncate

/**
 * Functions added in Phase 5 (package 1) from the Automate function reference
 * (RESEARCH §13). Behaviour the documentation leaves open is marked "assumed".
 */
object MoreBuiltins {
    private fun fn(
        name: String, min: Int, max: Int, description: String,
        impl: (List<Value>, CallContext) -> Value,
    ) = FunctionSpec(name, min, max, description, impl)

    private fun List<Value>.arg(i: Int): Value = getOrElse(i) { Value.Null }
    private fun List<Value>.has(i: Int): Boolean = i < size && this[i] !== Value.Null
    private fun List<Value>.flags(i: Int): String = if (has(i)) this[i].toText() else ""

    /** Number argument of functions documented to fail for bigint. */
    private fun noBig(v: Value, call: CallContext): Double {
        if (v is Value.Big) call.fail("This function does not accept a bigint")
        return v.toNumber()
    }

    private fun unary(name: String, description: String, op: (Double) -> Double) =
        fn(name, 1, 1, description) { a, call -> Value.Num(op(noBig(a.arg(0), call))) }

    private fun charset(v: Value, call: CallContext): Charset =
        if (v === Value.Null) Charsets.UTF_8 else try {
            Charset.forName(v.toText())
        } catch (e: IllegalCharsetNameException) {
            call.fail("Unknown charset '${v.toText()}'")
        } catch (e: UnsupportedCharsetException) {
            call.fail("Unknown charset '${v.toText()}'")
        }

    private val HEX = "0123456789abcdef".toCharArray()

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX[(b.toInt() shr 4) and 0xF])
            append(HEX[b.toInt() and 0xF])
        }
    }

    fun unhex(text: String, call: CallContext): ByteArray {
        val s = text.filterNot { it.isWhitespace() }
        if (s.length % 2 != 0) call.fail("Hexadecimal text must have an even number of digits")
        return ByteArray(s.length / 2) { i ->
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) call.fail("Invalid hexadecimal text")
            ((hi shl 4) or lo).toByte()
        }
    }

    /** Input bytes of the hash/encode functions: UTF-8 text, or hexadecimal with flag "h". */
    private fun inputBytes(a: List<Value>, flagIndex: Int, call: CallContext): ByteArray {
        val text = a.arg(0).toText()
        return if ('h' in a.flags(flagIndex)) unhex(text, call) else text.toByteArray(Charsets.UTF_8)
    }

    private fun digest(algorithm: String) = { a: List<Value>, call: CallContext ->
        Value.Text(hex(MessageDigest.getInstance(algorithm).digest(inputBytes(a, 1, call))))
    }

    private fun zone(v: Value, default: ZoneId, call: CallContext): ZoneId =
        if (v === Value.Null) default else try {
            ZoneId.of(v.toText())
        } catch (e: Exception) {
            call.fail("Unknown time zone '${v.toText()}'")
        }

    private fun locale(v: Value, env: Environment): Locale =
        if (v === Value.Null) env.locale else Locale.forLanguageTag(v.toText().replace('_', '-'))

    private fun seconds(v: Value, env: Environment): Double = if (v === Value.Null) env.now else v.toNumber()

    private fun epochToWall(seconds: Double, zone: ZoneId): LocalDateTime {
        val whole = floor(seconds).toLong()
        val nanos = ((seconds - whole) * 1e9).toLong().toInt()
        return LocalDateTime.ofInstant(Instant.ofEpochSecond(whole, nanos.toLong()), zone)
    }

    private fun wallToEpoch(wall: LocalDateTime, zone: ZoneId): Double {
        val instant = wall.atZone(zone).toInstant()
        return instant.epochSecond + instant.nano / 1e9
    }

    /** Elements (array) or keys (dictionary) of a container, for the set functions. */
    private fun sameKind(a: Value, b: Value, call: CallContext) {
        val ok = (a is Value.Arr && b is Value.Arr) || (a is Value.Dict && b is Value.Dict)
        if (!ok) call.fail("Both containers must be arrays or both dictionaries")
    }

    private fun Value.Arr.containsValue(v: Value) = items.any { Operators.same(it, v) }

    private fun copyDict(d: Value.Dict, keep: (String) -> Boolean): Value.Dict {
        val out = Value.Dict()
        for ((k, v) in d.entries) if (keep(k)) {
            out.entries[k] = v
            d.convTypes[k]?.let { out.convTypes[k] = it }
        }
        return out
    }

    private fun globRegex(pattern: String): Regex = buildString {
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> { append(Regex.escape(pattern[i + 1].toString())); i++ }
                c == '*' -> append("(?s).*")
                c == '?' -> append("(?s).")
                else -> append(Regex.escape(c.toString()))
            }
            i++
        }
    }.let(::Regex)

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun versionCompare(a: String, b: String): Int {
        val x = a.trim().split('.')
        val y = b.trim().split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i)?.trim()?.takeWhile { it.isDigit() }?.toBigIntegerOrNull() ?: BigInteger.ZERO
            val q = y.getOrNull(i)?.trim()?.takeWhile { it.isDigit() }?.toBigIntegerOrNull() ?: BigInteger.ZERO
            val c = p.compareTo(q)
            if (c != 0) return c
        }
        return 0
    }

    private fun base64Encode(bytes: ByteArray, flags: String): String {
        var encoder = if ('u' in flags) Base64.getUrlEncoder() else Base64.getEncoder()
        if ('p' in flags) encoder = encoder.withoutPadding()
        val encoded = encoder.encodeToString(bytes)
        if ('w' in flags || encoded.isEmpty()) return encoded
        // without "w": lines of 76 characters, each terminated (assumed from Android's Base64 flags)
        val eol = if ('c' in flags) "\r\n" else "\n"
        return encoded.chunked(76).joinToString("") { it + eol }
    }

    private fun base64Decode(text: String, flags: String, call: CallContext): ByteArray {
        val clean = text.filterNot { it.isWhitespace() }
        return try {
            if ('u' in flags) Base64.getUrlDecoder().decode(clean) else Base64.getDecoder().decode(clean)
        } catch (e: IllegalArgumentException) {
            call.fail("Invalid Base64 text")
        }
    }

    /** Characters kept escaped by urlDecode flag "u" (they carry meaning in a URL). */
    private const val URL_RESERVED = ";/?:@&=+$,#"

    private fun urlDecodeKeepReserved(text: String, charset: Charset): String {
        val out = StringBuilder()
        val pending = java.io.ByteArrayOutputStream()
        fun flush() {
            if (pending.size() > 0) {
                out.append(String(pending.toByteArray(), charset))
                pending.reset()
            }
        }
        var i = 0
        while (i < text.length) {
            val code = if (text[i] == '%' && i + 3 <= text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (code != null && !(code < 0x80 && code.toChar() in URL_RESERVED)) {
                pending.write(code)
                i += 3
            } else {
                flush()
                val n = if (code != null) 3 else 1
                out.append(text, i, i + n)
                i += n
            }
        }
        flush()
        return out.toString()
    }

    /**
     * WGS84 distance (m) and initial bearing (degrees) with Vincenty's inverse formula, the
     * method Android uses for Location.distanceBetween.
     */
    fun geodesic(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Double> {
        val a = 6378137.0
        val b = 6356752.3142
        val f = (a - b) / a
        val l = Math.toRadians(lon2 - lon1)
        val u1 = atan((1 - f) * tan(Math.toRadians(lat1)))
        val u2 = atan((1 - f) * tan(Math.toRadians(lat2)))
        val sinU1 = kotlin.math.sin(u1)
        val cosU1 = kotlin.math.cos(u1)
        val sinU2 = kotlin.math.sin(u2)
        val cosU2 = kotlin.math.cos(u2)
        var lambda = l
        var sinSigma = 0.0
        var cosSigma = 0.0
        var sigma = 0.0
        var cosSqAlpha = 0.0
        var cos2SigmaM = 0.0
        for (iter in 0 until 20) {
            val sinLambda = kotlin.math.sin(lambda)
            val cosLambda = kotlin.math.cos(lambda)
            val t1 = cosU2 * sinLambda
            val t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda
            sinSigma = kotlin.math.sqrt(t1 * t1 + t2 * t2)
            if (sinSigma == 0.0) return 0.0 to 0.0
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
            sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
            cosSqAlpha = 1 - sinAlpha * sinAlpha
            cos2SigmaM = if (cosSqAlpha == 0.0) 0.0 else cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha
            val c = f / 16 * cosSqAlpha * (4 + f * (4 - 3 * cosSqAlpha))
            val previous = lambda
            lambda = l + (1 - c) * f * sinAlpha *
                (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
            if (abs(lambda - previous) < 1e-12) break
        }
        val uSq = cosSqAlpha * (a * a - b * b) / (b * b)
        val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
        val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
        val deltaSigma = bigB * sinSigma * (cos2SigmaM + bigB / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
            bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)))
        val distance = b * bigA * (sigma - deltaSigma)
        val bearing = Math.toDegrees(
            atan2(cosU2 * kotlin.math.sin(lambda), cosU1 * sinU2 - sinU1 * cosU2 * kotlin.math.cos(lambda)),
        )
        return distance to bearing
    }

    /** Pattern tokens: (symbol, count) or literal text. */
    private sealed interface PatternPart {
        data class Symbol(val c: Char, val count: Int, val fraction: Int) : PatternPart
        data class Literal(val text: String) : PatternPart
    }

    /**
     * Splits a pattern of repeated symbol letters with quote escaping; "x.xx" after a symbol
     * gives it fraction digits.
     */
    private fun tokenize(pattern: String, symbols: String): List<PatternPart> {
        val parts = ArrayList<PatternPart>()
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\'' -> {
                    if (i + 1 < pattern.length && pattern[i + 1] == '\'') {
                        parts += PatternPart.Literal("'")
                        i += 2
                        continue
                    }
                    val end = pattern.indexOf('\'', i + 1).let { if (it < 0) pattern.length else it }
                    parts += PatternPart.Literal(pattern.substring(i + 1, end))
                    i = end + 1
                }
                c in symbols -> {
                    var j = i
                    while (j < pattern.length && pattern[j] == c) j++
                    var fraction = 0
                    if (j + 1 < pattern.length && pattern[j] == '.' && pattern[j + 1] == c) {
                        var k = j + 1
                        while (k < pattern.length && pattern[k] == c) k++
                        fraction = k - j - 1
                        parts += PatternPart.Symbol(c, j - i, fraction)
                        i = k
                    } else {
                        parts += PatternPart.Symbol(c, j - i, 0)
                        i = j
                    }
                }
                else -> {
                    parts += PatternPart.Literal(c.toString())
                    i++
                }
            }
        }
        return parts
    }

    private fun formatPart(value: Double, count: Int, fraction: Int): String {
        // the small epsilon keeps 677.99999… (from 0.678 / 0.001) at 678
        if (fraction == 0) return floor(value + 1e-7).toLong().toString().padStart(count, '0')
        val scaled = Math.round(value * 10.0.pow(fraction)) / 10.0.pow(fraction)
        val whole = floor(scaled).toLong()
        val frac = ((scaled - whole) * 10.0.pow(fraction)).let { Math.round(it) }.toString().padStart(fraction, '0').trimEnd('0')
        val head = whole.toString().padStart(count, '0')
        return if (frac.isEmpty()) head else "$head.$frac"
    }

    private fun durationFormat(seconds: Double, pattern: String): String {
        val parts = tokenize(pattern, "dHmsS")
        val present = parts.filterIsInstance<PatternPart.Symbol>().map { it.c }.toSet()
        val negative = seconds < 0
        var rest = abs(seconds)
        val values = HashMap<Char, Double>()
        // larger units take what they can; the smallest present unit keeps the remainder
        val order = listOf('d' to 86400.0, 'H' to 3600.0, 'm' to 60.0, 's' to 1.0, 'S' to 0.001)
        val smallest = order.lastOrNull { it.first in present }?.first
        for ((c, unit) in order) {
            if (c !in present) continue
            if (c == smallest) {
                values[c] = rest / unit
            } else {
                val whole = floor(rest / unit + 1e-9)
                values[c] = whole
                rest -= whole * unit
            }
        }
        val body = parts.joinToString("") { p ->
            when (p) {
                is PatternPart.Literal -> p.text
                is PatternPart.Symbol -> formatPart(values[p.c] ?: 0.0, p.count, p.fraction)
            }
        }
        return if (negative) "-$body" else body
    }

    private fun coordFormat(degree: Double, pattern: String): String {
        val parts = tokenize(pattern, "DdmsNSEW")
        val present = parts.filterIsInstance<PatternPart.Symbol>().map { it.c }.toSet()
        val a = abs(degree)
        val hasMin = 'm' in present
        val hasSec = 's' in present
        val deg = if (hasMin || hasSec) floor(a) else a
        val minutesTotal = (a - floor(a)) * 60
        val min = if (hasSec) floor(minutesTotal) else minutesTotal
        val sec = (minutesTotal - floor(minutesTotal)) * 60
        val north = degree >= 0
        return parts.joinToString("") { p ->
            when (p) {
                is PatternPart.Literal -> p.text
                is PatternPart.Symbol -> when (p.c) {
                    'D' -> (if (degree < 0) "-" else "") + formatPart(deg, p.count, p.fraction)
                    'd' -> formatPart(deg, p.count, p.fraction)
                    'm' -> formatPart(min, p.count, p.fraction)
                    's' -> formatPart(sec, p.count, p.fraction)
                    'N' -> if (north) "N" else "S"
                    'S' -> if (north) "S" else "N"
                    'E' -> if (north) "E" else "W"
                    else -> if (north) "W" else "E"
                }
            }
        }
    }

    /** SI byte units with 1000 steps, as Android's Formatter (assumed rounding). */
    private fun sizeFormat(size: Double, locale: Locale): String {
        val units = listOf("B", "kB", "MB", "GB", "TB", "PB")
        var value = size
        var unit = 0
        while (abs(value) > 900 && unit < units.lastIndex) {
            value /= 1000
            unit++
        }
        if (unit == 0) return "${value.toLong()} ${units[0]}"
        val text = when {
            abs(value) < 10 -> String.format(locale, "%.2f", value)
            abs(value) < 100 -> String.format(locale, "%.1f", value)
            else -> String.format(locale, "%.0f", value)
        }
        return "$text ${units[unit]}"
    }

    private fun sqlEncode(v: Value): String = when (v) {
        Value.Null -> "NULL"
        is Value.Num -> v.toText()
        is Value.Big -> v.value.toString()
        is Value.Text -> "'" + v.value.replace("'", "''") + "'"
        is Value.Arr -> v.items.joinToString(",", "(", ")") { sqlEncode(it) }
        is Value.Dict -> v.entries.keys.joinToString(",", "(", ")") { sqlEncode(Value.Text(it)) }
    }

    private fun xpathEncode(text: String): String = when {
        '\'' !in text -> "'$text'"
        '"' !in text -> "\"$text\""
        else -> text.split('\'').joinToString(",\"'\",", "concat(", ")") { "'$it'" }
    }

    val all: List<FunctionSpec> = listOf(
        // ---------- math ----------
        unary("acos", "Arc cosine; fails for bigint.", ::acos),
        unary("asin", "Arc sine; fails for bigint.", ::asin),
        unary("atan", "Arc tangent; fails for bigint.", ::atan),
        unary("tan", "Tangent of an angle in radians; fails for bigint.", ::tan),
        fn("atan2", 2, 2, "Angle theta of the point (x, y): atan2(y, x); fails for bigint.") { a, call ->
            Value.Num(atan2(noBig(a.arg(0), call), noBig(a.arg(1), call)))
        },
        fn("trunc", 1, 1, "Integral part (fraction removed); bigint stays bigint.") { a, _ ->
            when (val v = a.arg(0)) {
                is Value.Big -> v
                else -> Value.Num(truncate(v.toNumber()))
            }
        },
        fn("ctz", 1, 1, "Number of zero bits after the lowest one bit of a 32-bit value; 32 for zero.") { a, call ->
            Value.of(Integer.numberOfTrailingZeros(Operators.toInt32(noBig(a.arg(0), call))))
        },
        unary("celsius", "Celsius from Fahrenheit; fails for bigint.") { (it - 32) * 5 / 9 },
        unary("fahrenheit", "Fahrenheit from Celsius; fails for bigint.") { it * 9 / 5 + 32 },
        fn("distance", 4, 4, "Approximate distance in meters between two coordinates (WGS84).") { a, _ ->
            Value.Num(geodesic(a.arg(0).toNumber(), a.arg(1).toNumber(), a.arg(2).toNumber(), a.arg(3).toNumber()).first)
        },
        fn("bearing", 4, 4, "Initial bearing in degrees east of true north from the first to the second coordinate (WGS84).") { a, _ ->
            Value.Num(geodesic(a.arg(0).toNumber(), a.arg(1).toNumber(), a.arg(2).toNumber(), a.arg(3).toNumber()).second)
        },

        // ---------- text ----------
        fn("char", 1, 1, "Text with the character of a Unicode code point.") { a, call ->
            val code = a.arg(0).toNumber()
            if (code.isNaN() || code < 0 || code > Character.MAX_CODE_POINT) call.fail("Invalid character code $code")
            Value.Text(String(Character.toChars(code.toInt())))
        },
        fn("reverse", 1, 1, "Reversed copy of an array or text; null for other values.") { a, _ ->
            when (val v = a.arg(0)) {
                is Value.Arr -> Value.Arr(v.items.asReversed().toMutableList())
                is Value.Text -> Value.Text(StringBuilder(v.value).reverse().toString())
                else -> Value.Null
            }
        },
        fn("levenshtein", 2, 2, "Levenshtein distance between two texts (0 if equal).") { a, _ ->
            Value.of(levenshtein(a.arg(0).toText(), a.arg(1).toText()))
        },
        fn("glob", 2, 2, "1 if the text matches the glob pattern (? one character, * any, \\ escapes), else 0.") { a, _ ->
            Value.of(globRegex(a.arg(1).toText()).matches(a.arg(0).toText()))
        },
        fn("vercmp", 2, 2, "Negative, zero or positive as the first version text is lower, equal or higher (\"1.10\" > \"1.9\").") { a, _ ->
            Value.of(versionCompare(a.arg(0).toText(), a.arg(1).toText()))
        },
        fn("unorm", 1, 2, "Text in Unicode normalization form \"nfc\" (default), \"nfd\", \"nfkc\" or \"nfkd\"; null for other forms.") { a, _ ->
            val form = when (if (a.has(1)) a[1].toText().lowercase() else "nfc") {
                "nfc" -> Normalizer.Form.NFC
                "nfd" -> Normalizer.Form.NFD
                "nfkc" -> Normalizer.Form.NFKC
                "nfkd" -> Normalizer.Form.NFKD
                else -> null
            }
            if (form == null) Value.Null else Value.Text(Normalizer.normalize(a.arg(0).toText(), form))
        },
        fn("coalesce", 0, -1, "Leftmost argument that is not null, or null.") { a, _ ->
            a.firstOrNull { it !== Value.Null } ?: Value.Null
        },
        fn("uuid4", 0, 0, "Random version 4 UUID.") { _, _ -> Value.Text(UUID.randomUUID().toString()) },
        fn("cliEncode", 1, 1, "Text quoted as one shell argument.") { a, _ ->
            Value.Text("'" + a.arg(0).toText().replace("'", "'\\''") + "'")
        },
        fn("sqlEncode", 1, 1, "Value as SQL literal; arrays and dictionary keys as (a,b) list for IN.") { a, _ ->
            Value.Text(sqlEncode(a.arg(0)))
        },
        fn("xpathEncode", 1, 1, "Text as XPath string literal (quoted, or concat(…) if it holds both quote kinds).") { a, _ ->
            Value.Text(xpathEncode(a.arg(0).toText()))
        },
        fn("durationFormat", 1, 3, "Duration in seconds formatted with d H m s S (default H'h'm'm's's').") { a, _ ->
            Value.Text(durationFormat(a.arg(0).toNumber(), if (a.has(1)) a[1].toText() else "H'h'm'm's's'"))
        },
        fn("coordFormat", 2, 3, "Coordinate degrees formatted with D d m s N S E W, e.g. \"d°m′s″ N\".") { a, _ ->
            Value.Text(coordFormat(a.arg(0).toNumber(), a.arg(1).toText()))
        },
        fn("sizeFormat", 1, 3, "Byte size with SI units (kB, MB …); the pattern is ignored.") { a, call ->
            Value.Text(sizeFormat(a.arg(0).toNumber(), locale(a.arg(2), call.environment)))
        },

        // ---------- encoding and hashes ----------
        fn("base64Encode", 1, 2, "Base64 of UTF-8 text (or hex bytes with flag h); flags c, h, p, u, w.") { a, call ->
            Value.Text(base64Encode(inputBytes(a, 1, call), a.flags(1)))
        },
        fn("base64Decode", 1, 2, "Text decoded from Base64 (UTF-8, or hex with flag h); flag u for the URL-safe variant.") { a, call ->
            val bytes = base64Decode(a.arg(0).toText(), a.flags(1), call)
            Value.Text(if ('h' in a.flags(1)) hex(bytes) else String(bytes, Charsets.UTF_8))
        },
        fn("hexEncode", 1, 2, "Hexadecimal of a number (unsigned 32 bit), bigint (signed) or the bytes of a text.") { a, call ->
            when (val v = a.arg(0)) {
                is Value.Num -> Value.Text(Integer.toHexString(Operators.toInt32(v.value)))
                is Value.Big -> Value.Text(v.value.toString(16))
                else -> Value.Text(hex(v.toText().toByteArray(charset(a.arg(1), call))))
            }
        },
        fn("hexDecode", 1, 2, "Text decoded from hexadecimal bytes in a charset (default UTF-8).") { a, call ->
            Value.Text(String(unhex(a.arg(0).toText(), call), charset(a.arg(1), call)))
        },
        fn("urlEncode", 1, 2, "Text form-URL-encoded; a dictionary becomes key=value&… .") { a, call ->
            val cs = charset(a.arg(1), call)
            fun enc(s: String) = URLEncoder.encode(s, cs)
            when (val v = a.arg(0)) {
                is Value.Dict -> Value.Text(
                    v.entries.flatMap { (k, value) ->
                        val values = if (value is Value.Arr) value.items else listOf(value)
                        values.map { enc(k) + "=" + enc(it.toText()) }
                    }.joinToString("&"),
                )
                else -> Value.Text(enc(v.toText()))
            }
        },
        fn("urlDecode", 1, 3, "Form-URL-decoded text; flag u keeps reserved characters escaped, p returns query parameters as dictionary of arrays.") { a, call ->
            val text = a.arg(0).toText()
            val flags = a.flags(1)
            val cs = charset(a.arg(2), call)
            try {
                when {
                    'p' in flags -> {
                        val dict = Value.Dict()
                        for (pair in text.substringAfter('?').split('&')) {
                            if (pair.isEmpty()) continue
                            val key = URLDecoder.decode(pair.substringBefore('='), cs)
                            val value = if ('=' in pair) URLDecoder.decode(pair.substringAfter('='), cs) else ""
                            val list = dict.entries.getOrPut(key) { Value.Arr() } as Value.Arr
                            list.items += Value.Text(value)
                        }
                        dict
                    }
                    'u' in flags -> Value.Text(urlDecodeKeepReserved(text, cs))
                    else -> Value.Text(URLDecoder.decode(text, cs))
                }
            } catch (e: IllegalArgumentException) {
                call.fail("Invalid URL encoding: ${e.message}")
            }
        },
        fn("crc32", 1, 2, "CRC-32 checksum as 8 hexadecimal digits (UTF-8 text, or hex bytes with flag h).") { a, call ->
            val crc = CRC32().apply { update(inputBytes(a, 1, call)) }.value
            Value.Text(crc.toString(16).padStart(8, '0'))
        },
        fn("md5", 1, 2, "MD5 hash as hexadecimal (not secure).", digest("MD5")),
        fn("sha1", 1, 2, "SHA-1 hash as hexadecimal (not secure).", digest("SHA-1")),
        fn("sha256", 1, 2, "SHA-256 hash as hexadecimal.", digest("SHA-256")),

        // ---------- containers ----------
        fn("copy", 1, 2, "Shallow copy of an array or dictionary; deep copy if the second argument is true.") { a, _ ->
            if (a.arg(1).truthy) a.arg(0).deepCopy() else a.arg(0).shallowCopy()
        },
        fn("distinct", 1, 1, "Copy of an array without duplicate elements.") { a, _ ->
            val v = a.arg(0)
            if (v !is Value.Arr) Value.Null else {
                val out = Value.Arr()
                for (item in v.items) if (!out.containsValue(item)) out.items += item
                out
            }
        },
        fn("shuffle", 1, 1, "Copy of an array in random order.") { a, call ->
            val v = a.arg(0)
            if (v !is Value.Arr) Value.Null else Value.Arr(v.items.shuffled(call.environment.random).toMutableList())
        },
        fn("union", 1, -1, "Copy of the first container with the elements/entries of the others that it lacks (left-most wins).") { a, call ->
            val first = a.arg(0)
            for (other in a.drop(1)) sameKind(first, other, call)
            when (first) {
                is Value.Arr -> {
                    val out = Value.Arr(ArrayList(first.items))
                    for (other in a.drop(1)) for (item in (other as Value.Arr).items) if (!out.containsValue(item)) out.items += item
                    out
                }
                is Value.Dict -> {
                    val out = copyDict(first) { true }
                    for (other in a.drop(1)) for ((k, v) in (other as Value.Dict).entries) if (k !in out.entries) {
                        out.entries[k] = v
                        other.convTypes[k]?.let { out.convTypes[k] = it }
                    }
                    out
                }
                else -> call.fail("union needs arrays or dictionaries")
            }
        },
        fn("intersect", 2, 2, "Copy of the first container with only the elements/keys also in the second.") { a, call ->
            val x = a.arg(0)
            val y = a.arg(1)
            sameKind(x, y, call)
            if (x is Value.Arr) Value.Arr(x.items.filterTo(ArrayList()) { (y as Value.Arr).containsValue(it) })
            else copyDict(x as Value.Dict) { it in (y as Value.Dict).entries }
        },
        fn("except", 2, 2, "Copy of the first container without the elements/keys of the second.") { a, call ->
            val x = a.arg(0)
            val y = a.arg(1)
            sameKind(x, y, call)
            if (x is Value.Arr) Value.Arr(x.items.filterTo(ArrayList()) { !(y as Value.Arr).containsValue(it) })
            else copyDict(x as Value.Dict) { it !in (y as Value.Dict).entries }
        },
        fn("disjoint", 2, 2, "New container with the elements/entries of both containers they do not have in common.") { a, call ->
            val x = a.arg(0)
            val y = a.arg(1)
            sameKind(x, y, call)
            if (x is Value.Arr) {
                y as Value.Arr
                Value.Arr((x.items.filter { !y.containsValue(it) } + y.items.filter { !x.containsValue(it) }).toMutableList())
            } else {
                x as Value.Dict
                y as Value.Dict
                val out = copyDict(x) { it !in y.entries }
                for ((k, v) in y.entries) if (k !in x.entries) {
                    out.entries[k] = v
                    y.convTypes[k]?.let { out.convTypes[k] = it }
                }
                out
            }
        },
        fn("extend", 1, -1, "New dictionary with the entries of all dictionaries (right-most wins); null if empty.") { a, call ->
            val out = Value.Dict()
            for (d in a) {
                if (d === Value.Null) continue
                if (d !is Value.Dict) call.fail("extend needs dictionaries")
                for ((k, v) in d.entries) {
                    out.entries[k] = v
                    d.convTypes[k]?.let { out.convTypes[k] = it } ?: out.convTypes.remove(k)
                }
            }
            if (out.entries.isEmpty()) Value.Null else out
        },
        fn("filter", 1, 2, "Copy of an array or dictionary without null values (flag n), or without false values (flag f).") { a, call ->
            val dropFalse = 'f' in a.flags(1)
            fun keep(v: Value) = if (dropFalse) v.truthy else v !== Value.Null
            when (val c = a.arg(0)) {
                is Value.Arr -> Value.Arr(c.items.filterTo(ArrayList(), ::keep))
                is Value.Dict -> copyDict(c) { keep(c.entries.getValue(it)) }
                else -> call.fail("filter needs an array or dictionary")
            }
        },
        fn("sift", 2, 2, "Copy of an array or dictionary with only the indices/keys in the selection array.") { a, call ->
            val selection = (a.arg(1) as? Value.Arr)?.items ?: call.fail("The selection must be an array")
            when (val c = a.arg(0)) {
                is Value.Arr -> Value.Arr(
                    selection.mapNotNullTo(ArrayList()) { s ->
                        val d = s.toNumber()
                        if (d.isNaN()) null else {
                            val i = d.toInt().let { if (it < 0) it + c.items.size else it }
                            c.items.getOrNull(i)
                        }
                    },
                )
                is Value.Dict -> {
                    val keys = selection.map { it.toText() }.toSet()
                    copyDict(c) { it in keys }
                }
                else -> call.fail("sift needs an array or dictionary")
            }
        },
        fn("associate", 2, 2, "Dictionary of the keys of the first container with the values of the second.") { a, _ ->
            val keys: List<String> = when (val k = a.arg(0)) {
                is Value.Arr -> k.items.map { it.toText() }
                is Value.Dict -> k.entries.keys.toList()
                Value.Null -> return@fn Value.Null
                else -> listOf(k.toText())
            }
            val values = a.arg(1)
            val out = Value.Dict()
            keys.forEachIndexed { i, key ->
                out.entries[key] = when (values) {
                    is Value.Arr -> values.items.getOrElse(i) { Value.Null }
                    is Value.Dict -> values.entries.values.elementAtOrElse(i) { Value.Null }
                    else -> values
                }
            }
            out
        },

        // ---------- date and time ----------
        fn("dateParts", 0, 2, "Array [year, month 0-11, day, hour, minute, second, millisecond, weekday 0-6, week, day of year, DST offset s].") { a, call ->
            val env = call.environment
            val seconds = seconds(a.arg(0), env)
            val cal = Calendar.getInstance(TimeZone.getTimeZone(zone(a.arg(1), env.zone, call)), env.locale)
            cal.timeInMillis = floor(seconds * 1000).toLong()
            Value.Arr(
                mutableListOf(
                    Value.of(cal.get(Calendar.YEAR)),
                    Value.of(cal.get(Calendar.MONTH)),
                    Value.of(cal.get(Calendar.DAY_OF_MONTH)),
                    Value.of(cal.get(Calendar.HOUR_OF_DAY)),
                    Value.of(cal.get(Calendar.MINUTE)),
                    Value.of(cal.get(Calendar.SECOND)),
                    Value.of(cal.get(Calendar.MILLISECOND)),
                    Value.of(cal.get(Calendar.DAY_OF_WEEK) - 1),
                    Value.of(cal.get(Calendar.WEEK_OF_YEAR)),
                    Value.of(cal.get(Calendar.DAY_OF_YEAR)),
                    Value.of(cal.get(Calendar.DST_OFFSET) / 1000.0),
                ),
            )
        },
        fn("timePart", 0, 2, "Seconds past midnight of a timestamp in a time zone.") { a, call ->
            val env = call.environment
            val wall = epochToWall(seconds(a.arg(0), env), zone(a.arg(1), env.zone, call))
            Value.Num(wall.toLocalTime().toNanoOfDay() / 1e9)
        },
        fn("localTime", 1, 2, "Timestamp moved from a time zone (default UTC) to the local zone, keeping the wall-clock time (assumed).") { a, call ->
            val env = call.environment
            val wall = epochToWall(a.arg(0).toNumber(), zone(a.arg(1), ZoneOffset.UTC, call))
            Value.Num(wallToEpoch(wall, env.zone))
        },
        fn("utcTime", 1, 2, "Timestamp moved from a time zone (default local) to UTC, keeping the wall-clock time (assumed).") { a, call ->
            val env = call.environment
            val wall = epochToWall(a.arg(0).toNumber(), zone(a.arg(1), env.zone, call))
            Value.Num(wallToEpoch(wall, ZoneOffset.UTC))
        },
        fn("dateParse", 2, 4, "Timestamp parsed from text with a date pattern; null if it does not match.") { a, call ->
            val env = call.environment
            val format = try {
                SimpleDateFormat(a.arg(1).toText(), locale(a.arg(3), env))
            } catch (e: IllegalArgumentException) {
                call.fail("Invalid date pattern: ${e.message}")
            }
            format.timeZone = TimeZone.getTimeZone(zone(a.arg(2), env.zone, call))
            format.isLenient = false
            try {
                Value.Num(format.parse(a.arg(0).toText()).time / 1000.0)
            } catch (e: ParseException) {
                Value.Null
            }
        },

        // ---------- runtime ----------
        fn("runtime", 0, 1, "Property of the running flow: \"fiberUri\" or \"flowUri\" (case-insensitive).") { a, call ->
            if (!a.has(0)) Value.Null else call.environment.runtime(a[0].toText().lowercase(Locale.ROOT))
        },
    )
}

package app.flowpilot.expression

import java.math.BigDecimal
import java.math.BigInteger
import java.text.DateFormat
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Built-in functions. Names and argument order follow the Automate documentation where it could
 * be researched (RESEARCH.md §2 and §10). Behaviour that is not documented is marked "assumed"
 * in the description and listed in RESEARCH.md §10.
 */
object Builtins {
    private fun fn(
        name: String, min: Int, max: Int, description: String,
        impl: (List<Value>, CallContext) -> Value,
    ) = FunctionSpec(name, min, max, description, impl)

    private fun List<Value>.arg(i: Int): Value = getOrElse(i) { Value.Null }
    private fun List<Value>.has(i: Int): Boolean = i < size && this[i] !== Value.Null

    private fun num(v: Value, call: CallContext): Double {
        if (v is Value.Big) return v.value.toDouble()
        return v.toNumber()
    }

    private fun numeric(v: Value, onBig: (BigInteger) -> Value, onNum: (Double) -> Double): Value =
        if (v is Value.Big) onBig(v.value) else Value.Num(onNum(v.toNumber()))

    private fun regex(pattern: Value, call: CallContext): Pattern = try {
        Pattern.compile(pattern.toText())
    } catch (e: PatternSyntaxException) {
        call.fail("Invalid regular expression: ${e.description}")
    }

    private fun zone(v: Value, env: Environment, call: CallContext): ZoneId =
        if (v === Value.Null) env.zone else try {
            ZoneId.of(v.toText())
        } catch (e: Exception) {
            call.fail("Unknown time zone '${v.toText()}'")
        }

    private fun locale(v: Value, env: Environment): Locale =
        if (v === Value.Null) env.locale else Locale.forLanguageTag(v.toText().replace('_', '-'))

    /** Group values of a match: element 0 is the whole match, then the capture groups. */
    private fun groups(m: java.util.regex.Matcher): Value =
        Value.Arr((0..m.groupCount()).mapTo(ArrayList()) { Value.of(m.group(it)) })

    private fun flattenArgs(args: List<Value>): List<Value> =
        if (args.size == 1 && args[0] is Value.Arr) (args[0] as Value.Arr).items else args

    private fun containerValues(v: Value): List<Value> = when (v) {
        is Value.Arr -> v.items
        is Value.Dict -> v.entries.values.toList()
        else -> emptyList()
    }

    private fun sliceBounds(size: Int, start: Value, end: Value): IntRange {
        fun norm(v: Value, default: Int): Int {
            if (v === Value.Null) return default
            val d = v.toNumber()
            if (d.isNaN()) return 0
            var i = if (d.isInfinite()) (if (d > 0) size.toLong() else -size.toLong()) else d.toLong()
            if (i < 0) i += size
            return i.coerceIn(0, size.toLong()).toInt()
        }
        val s = norm(start, 0)
        val e = norm(end, size)
        return s until maxOf(s, e)
    }

    val all: List<FunctionSpec> = listOf(
        // ---------- math ----------
        fn("abs", 1, 1, "Absolute value.") { a, _ -> numeric(a.arg(0), { Value.Big(it.abs()) }, Math::abs) },
        fn("ceil", 1, 1, "Smallest integer greater than or equal to the value.") { a, _ ->
            numeric(a.arg(0), { Value.Big(it) }, ::ceil)
        },
        fn("floor", 1, 1, "Largest integer less than or equal to the value.") { a, _ ->
            numeric(a.arg(0), { Value.Big(it) }, ::floor)
        },
        fn("round", 1, 1, "Value rounded to the nearest integer (halves round up; assumed).") { a, _ ->
            numeric(a.arg(0), { Value.Big(it) }) { if (it.isNaN() || it.isInfinite()) it else floor(it + 0.5) }
        },
        fn("min", 1, -1, "Smallest of the arguments (or of the elements of a single array).") { a, _ ->
            flattenArgs(a).reduceOrNull { x, y -> if ((Operators.compare(y, x) ?: 0) < 0) y else x } ?: Value.Null
        },
        fn("max", 1, -1, "Largest of the arguments (or of the elements of a single array).") { a, _ ->
            flattenArgs(a).reduceOrNull { x, y -> if ((Operators.compare(y, x) ?: 0) > 0) y else x } ?: Value.Null
        },
        fn("pow", 2, 2, "Base raised to the power of the exponent.") { a, call ->
            val base = a.arg(0)
            val exponent = a.arg(1)
            if (base is Value.Big) {
                val e = if (exponent is Value.Big) exponent.value.toDouble() else exponent.toNumber()
                if (e < 0 || e != floor(e) || e > Int.MAX_VALUE) call.fail("bigint exponent must be a non-negative integer")
                Value.Big(base.value.pow(e.toInt()))
            } else {
                Value.Num(num(base, call).pow(num(exponent, call)))
            }
        },
        fn("sqrt", 1, 1, "Positive square root.") { a, call -> Value.Num(sqrt(num(a.arg(0), call))) },
        fn("exp", 1, 1, "e raised to the power of the value.") { a, call -> Value.Num(exp(num(a.arg(0), call))) },
        fn("log", 1, 1, "Natural logarithm.") { a, call -> Value.Num(ln(num(a.arg(0), call))) },
        fn("sin", 1, 1, "Sine of an angle in radians.") { a, call -> Value.Num(sin(num(a.arg(0), call))) },
        fn("cos", 1, 1, "Cosine of an angle in radians.") { a, call -> Value.Num(cos(num(a.arg(0), call))) },
        fn("random", 0, 2, "Pseudo-random number: random() in [0,1); random(min, max) in [min,max) (assumed).") { a, call ->
            val r = call.environment.random.nextDouble()
            if (a.size == 2) {
                val lo = num(a[0], call)
                val hi = num(a[1], call)
                Value.Num(lo + r * (hi - lo))
            } else {
                Value.Num(r)
            }
        },
        fn("sum", 1, 1, "Total of the values of an array or dictionary.") { a, call ->
            val values = containerValues(a.arg(0))
            if (values.isNotEmpty() && values.all { it is Value.Big }) {
                Value.Big(values.fold(BigInteger.ZERO) { acc, v -> acc + (v as Value.Big).value })
            } else {
                Value.Num(values.sumOf { num(it, call) })
            }
        },

        // ---------- text ----------
        fn("lowerCase", 1, 2, "Text in lower case (optional language tag).") { a, call ->
            Value.Text(a.arg(0).toText().lowercase(locale(a.arg(1), call.environment)))
        },
        fn("upperCase", 1, 2, "Text in upper case (optional language tag).") { a, call ->
            Value.Text(a.arg(0).toText().uppercase(locale(a.arg(1), call.environment)))
        },
        fn("trim", 1, 1, "Text without leading and trailing whitespace.") { a, _ -> Value.Text(a.arg(0).toText().trim()) },
        fn("substr", 2, 3, "Part of a text from start index with optional length; negative start counts from the end.") { a, _ ->
            val text = a.arg(0).toText()
            var start = a.arg(1).toNumber().let { if (it.isNaN()) 0L else it.toLong() }
            if (start < 0) start = maxOf(0L, text.length + start)
            start = minOf(start, text.length.toLong())
            val length = if (a.has(2)) a[2].toNumber().let { if (it.isNaN()) 0L else it.toLong() } else Long.MAX_VALUE
            val end = if (length <= 0) start else minOf(text.length.toLong(), start + minOf(length, text.length.toLong()))
            Value.Text(text.substring(start.toInt(), end.toInt()))
        },
        fn("split", 1, 2, "Array of the parts of a text split by a regular expression; capture groups are included; without expression every character.") { a, call ->
            val text = a.arg(0).toText()
            if (!a.has(1)) {
                Value.Arr(text.map { Value.Text(it.toString()) }.toMutableList())
            } else {
                val m = regex(a[1], call).matcher(text)
                val parts = ArrayList<Value>()
                var last = 0
                while (m.find()) {
                    if (m.end() == 0 && m.start() == 0) continue
                    parts += Value.Text(text.substring(last, m.start()))
                    for (g in 1..m.groupCount()) parts += Value.of(m.group(g))
                    last = m.end()
                    if (m.end() == m.start()) {
                        if (m.end() >= text.length) break
                    }
                }
                parts += Value.Text(text.substring(last))
                Value.Arr(parts)
            }
        },
        fn("matches", 2, 2, "If the whole text matches the expression: array of the match and its groups, otherwise null.") { a, call ->
            val m = regex(a.arg(1), call).matcher(a.arg(0).toText())
            if (m.matches()) groups(m) else Value.Null
        },
        fn("findAll", 2, 2, "Array of all matches, each an array of the match and its groups; null if none (structure assumed).") { a, call ->
            val m = regex(a.arg(1), call).matcher(a.arg(0).toText())
            val found = ArrayList<Value>()
            while (m.find()) found += groups(m)
            if (found.isEmpty()) Value.Null else Value.Arr(found)
        },
        fn("replaceAll", 3, 3, "Replaces every match of a regular expression; \$1 refers to a group.") { a, call ->
            try {
                Value.Text(regex(a.arg(1), call).matcher(a.arg(0).toText()).replaceAll(a.arg(2).toText()))
            } catch (e: IllegalArgumentException) {
                call.fail("Invalid replacement: ${e.message}")
            } catch (e: IndexOutOfBoundsException) {
                call.fail("Invalid replacement: ${e.message}")
            }
        },
        fn("numberFormat", 1, 3, "Number as text, optionally with a decimal pattern (0 # , . ; ') and language.") { a, call ->
            val loc = locale(a.arg(2), call.environment)
            val format: NumberFormat = if (a.has(1)) {
                try {
                    DecimalFormat(a[1].toText(), DecimalFormatSymbols.getInstance(loc))
                } catch (e: IllegalArgumentException) {
                    call.fail("Invalid number pattern: ${e.message}")
                }
            } else {
                NumberFormat.getInstance(loc).apply { maximumFractionDigits = 340 }
            }
            when (val v = a.arg(0)) {
                is Value.Big -> Value.Text(format.format(v.value))
                else -> Value.Text(format.format(v.toNumber()))
            }
        },

        // ---------- containers ----------
        fn("concat", 0, -1, "New array of all arguments; array arguments are spread.") { a, _ ->
            val out = ArrayList<Value>()
            for (v in a) if (v is Value.Arr) out.addAll(v.items) else out.add(v)
            Value.Arr(out)
        },
        fn("join", 1, 2, "Text of the array elements separated by a delimiter.") { a, _ ->
            val delimiter = if (a.has(1)) a[1].toText() else ""
            Value.Text(containerValues(a.arg(0)).joinToString(delimiter) { it.toText() })
        },
        fn("slice", 2, 3, "Section of an array or text from start to end (exclusive); negative indexes count from the end.") { a, _ ->
            when (val c = a.arg(0)) {
                is Value.Arr -> Value.Arr(sliceBounds(c.items.size, a.arg(1), a.arg(2)).mapTo(ArrayList()) { c.items[it] })
                else -> {
                    val text = c.toText()
                    val r = sliceBounds(text.length, a.arg(1), a.arg(2))
                    Value.Text(if (r.isEmpty()) "" else text.substring(r.first, r.last + 1))
                }
            }
        },
        fn("sort", 1, 1, "Sorted copy of an array, ascending.") { a, _ ->
            val c = a.arg(0)
            if (c !is Value.Arr) Value.Null
            else Value.Arr(c.items.sortedWith { x, y -> Operators.compare(x, y) ?: 0 }.toMutableList())
        },
        fn("keys", 1, 1, "Array of the keys of a dictionary.") { a, _ ->
            val d = a.arg(0)
            if (d is Value.Dict) Value.Arr(d.entries.keys.mapTo(ArrayList()) { Value.Text(it) }) else Value.Null
        },
        fn("values", 1, 1, "Array of the values of a dictionary.") { a, _ ->
            val d = a.arg(0)
            if (d is Value.Dict) Value.Arr(ArrayList(d.entries.values)) else Value.Null
        },
        fn("indexOf", 2, 3, "Index of a value in an array or of a text in a text, -1 if not found.") { a, _ ->
            val start = if (a.has(2)) a[2].toNumber().toInt().coerceAtLeast(0) else 0
            when (val c = a.arg(0)) {
                is Value.Arr -> Value.of(
                    (start until c.items.size).firstOrNull { Operators.same(c.items[it], a.arg(1)) } ?: -1,
                )
                else -> Value.of(c.toText().indexOf(a.arg(1).toText(), start))
            }
        },
        fn("contains", 2, 2, "1 if an array holds the value, a dictionary the key (assumed) or a text the text, else 0.") { a, _ ->
            Value.of(
                when (val c = a.arg(0)) {
                    is Value.Arr -> c.items.any { Operators.same(it, a.arg(1)) }
                    is Value.Dict -> c.entries.containsKey(a.arg(1).toText())
                    is Value.Text -> c.value.contains(a.arg(1).toText())
                    else -> false
                },
            )
        },
        fn("convType", 2, 2, "Conversion type of a dictionary entry, or null.") { a, _ ->
            val d = a.arg(0)
            if (d is Value.Dict) Value.of(d.convTypes[a.arg(1).toText()]) else Value.Null
        },

        // ---------- types and JSON ----------
        fn("type", 1, 1, "Type name: null, number, bigint, text, array or dictionary.") { a, _ -> Value.Text(a.arg(0).typeName) },
        fn("bigint", 1, 1, "Value converted to bigint.") { a, call ->
            when (val v = a.arg(0)) {
                is Value.Big -> v
                is Value.Text -> Value.Big(parseBigInteger(v.value) ?: call.fail("Not an integer: '${v.value}'"))
                else -> {
                    val d = v.toNumber()
                    if (d.isNaN() || d.isInfinite()) call.fail("Cannot convert $d to bigint")
                    Value.Big(BigDecimal(d).toBigInteger())
                }
            }
        },
        fn("jsonEncode", 1, 2, "Value as JSON text; optional indentation.") { a, _ ->
            Value.Text(JsonValues.encode(a.arg(0), if (a.has(1)) a[1].toNumber().toInt() else null))
        },
        fn("jsonDecode", 1, 1, "Value parsed from JSON text.") { a, call ->
            try {
                JsonValues.decode(a.arg(0).toText())
            } catch (e: EvaluationException) {
                call.fail(e.message ?: "Invalid JSON")
            }
        },

        // ---------- date and time ----------
        fn("dateFormat", 0, 4, "Timestamp as text: pattern \"datetime\" (default), \"date\", \"time\", \"iso8601\" or a date pattern; optional time zone and language.") { a, call ->
            val env = call.environment
            val seconds = if (a.has(0)) a[0].toNumber() else env.now
            val pattern = if (a.has(1)) a[1].toText() else "datetime"
            val loc = locale(a.arg(3), env)
            val tz = TimeZone.getTimeZone(zone(a.arg(2), env, call))
            val format: DateFormat = when (pattern) {
                "datetime" -> DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, loc)
                "date" -> DateFormat.getDateInstance(DateFormat.MEDIUM, loc)
                "time" -> DateFormat.getTimeInstance(DateFormat.MEDIUM, loc)
                "iso8601" -> SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT)
                else -> try {
                    SimpleDateFormat(pattern, loc)
                } catch (e: IllegalArgumentException) {
                    call.fail("Invalid date pattern: ${e.message}")
                }
            }
            format.timeZone = tz
            Value.Text(format.format(Date((seconds * 1000).toLong())))
        },
        fn("date", 3, 4, "Timestamp of midnight of the given year, month (0-11) and day; optional time zone.") { a, call ->
            val zoneId = zone(a.arg(3), call.environment, call)
            val year = a.arg(0).toNumber().toInt()
            val month = a.arg(1).toNumber().toLong()
            val day = a.arg(2).toNumber().toLong()
            // Month and day overflow roll over, like java.util.Calendar in lenient mode.
            val local = LocalDate.of(year, 1, 1).plusMonths(month).plusDays(day - 1)
            Value.of(local.atStartOfDay(zoneId).toEpochSecond())
        },
        fn("time", 1, 3, "Seconds of a time of day: time(hour, minute, second) (signature assumed).") { a, _ ->
            Value.Num(a.arg(0).toNumber() * 3600 + a.arg(1).toNumber() * 60 + a.arg(2).toNumber())
        },
        fn("timeMerge", 2, 3, "Date of the timestamp combined with a time of day in seconds; timeMerge(Now, 0) = start of today.") { a, call ->
            val zoneId = zone(a.arg(2), call.environment, call)
            val seconds = a.arg(0).toNumber()
            val day = Instant.ofEpochMilli((seconds * 1000).toLong()).atZone(zoneId).toLocalDate()
            Value.Num(day.atStartOfDay(zoneId).toEpochSecond() + a.arg(1).toNumber())
        },
        fn("clock", 0, 1, "Current value of a clock in seconds: \"realtime\" (default), \"monotonic\" or \"boottime\"; not idempotent.") { a, call ->
            val type = if (a.has(0)) a[0].toText() else "realtime"
            if (type !in setOf("realtime", "monotonic", "boottime")) call.fail("Unknown clock '$type'")
            Value.Num(call.environment.clock(type))
        },
    )
}

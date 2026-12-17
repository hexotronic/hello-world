package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** Functions added in Phase 5 package 1 (RESEARCH §13). */
class MoreBuiltinsTest {
    private val env = MapEnvironment(now = 1_796_846_400.0, zone = ZoneId.of("Europe/Berlin"), locale = Locale.US)

    private fun eval(source: String): Value = Expression.eval(source, env)
    private fun text(source: String): String = eval(source).toText()

    @Test
    fun `function count against the Automate reference`() {
        // 103 documented functions; the Android-only ones follow with their block packages
        val missing = setOf(
            "colorRecode", "declination", "fileUri", "mimeType", "phoneq", "phoneFormat", "storage", "undead",
            "xmlDecode", "xmlEncode",
        )
        assertEquals(93, FunctionRegistry.DEFAULT.names.size)
        assertTrue(FunctionRegistry.DEFAULT.names.none { it in missing })
    }

    @Test
    fun math() {
        assertEquals("3.141592653589793", text("acos(-1)"))
        assertEquals("0.7853981633974483", text("atan2(1, 1)"))
        assertEquals("-2", text("trunc(-2.7)"))
        assertTrue(eval("trunc(5n)") is Value.Big)
        assertEquals("3", text("ctz(8)"))
        assertEquals("32", text("ctz(0)"))
        assertEquals("100", text("celsius(212)"))
        assertEquals("212", text("fahrenheit(100)"))
        assertThrows<EvaluationException> { eval("tan(1n)") }
    }

    @Test
    fun geodesy() {
        // one degree of longitude on the WGS84 equator
        val d = eval("distance(0, 0, 0, 1)").toNumber()
        assertTrue(abs(d - 111319.49) < 0.01, "distance $d")
        val b = eval("bearing(0, 0, 0, 1)").toNumber()
        assertTrue(abs(b - 90) < 1e-6, "bearing $b")
        assertEquals("0", text("distance(1, 2, 1, 2)"))
    }

    @Test
    fun `text functions`() {
        assertEquals("A😀", text("char(65) ++ char(128512)"))
        assertEquals("cba", text("reverse(\"abc\")"))
        assertEquals("[3,2,1]", text("reverse([1, 2, 3])"))
        assertEquals("3", text("levenshtein(\"kitten\", \"sitting\")"))
        assertEquals("1", text("glob(\"report.txt\", \"*.txt\")"))
        assertEquals("0", text("glob(\"a*\", \"a\\\\?\")"))
        assertEquals("1", text("glob(\"a?\", \"a\\\\?\")"))
        assertEquals("1", text("vercmp(\"1.10\", \"1.9\") > 0"))
        assertEquals("0", text("vercmp(\"2.0\", \"2\")"))
        assertEquals("é", text("unorm(\"e\\u0301\")"))
        assertEquals("1", text("unorm(\"x\", \"bad\") = null"))
        assertEquals("b", text("coalesce(null, \"b\", \"c\")"))
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(text("uuid4()")))
        assertEquals("'it'\\''s'", text("cliEncode(\"it's\")"))
        assertEquals("('a''b',NULL)", text("sqlEncode([\"a'b\", null])"))
        assertEquals("(1,2.5)", text("sqlEncode([1, 2.5])"))
        assertEquals("concat('a',\"'\",'b\"c')", text("xpathEncode(\"a'b\\\"c\")"))
    }

    @Test
    fun `duration, coordinate and size formats`() {
        assertEquals("1:34:12.678", text("durationFormat(5652.678, \"H:mm:ss.SSS\")"))
        assertEquals("1h34m12s", text("durationFormat(5652)"))
        assertEquals("1 hours, 34 minutes, 12 seconds", text("durationFormat(5652, \"H 'hours', m 'minutes', s 'seconds'\")"))
        assertEquals("94 min", text("durationFormat(5652, \"m 'min'\")"))
        assertEquals("15°8′29″ N", text("coordFormat(15.1414, \"d°m′s″ N\")"))
        assertEquals("15.123456 S", text("coordFormat(-15.123456, \"d.dddddd N\")"))
        assertEquals("500 B", text("sizeFormat(500)"))
        assertEquals("1.50 kB", text("sizeFormat(1500)"))
        assertEquals("12.3 MB", text("sizeFormat(12345678)"))
    }

    @Test
    fun `encodings and hashes`() {
        assertEquals("SGk=\n", text("base64Encode(\"Hi\")"))
        assertEquals("SGk", text("base64Encode(\"Hi\", \"wp\")"))
        assertEquals("Hi", text("base64Decode(\"SGk=\")"))
        assertEquals("4869", text("base64Decode(\"SGk=\", \"h\")"))
        assertEquals("__v_", text("base64Encode(\"fffbff\", \"hwup\")"))
        assertEquals("ffffffff", text("hexEncode(-1)"))
        assertEquals("-ff", text("hexEncode(-255n)"))
        assertEquals("c3a4", text("hexEncode(\"ä\")"))
        assertEquals("ä", text("hexDecode(\"c3a4\")"))
        assertEquals("a+b%26c", text("urlEncode(\"a b&c\")"))
        assertEquals("q=a+b&n=1&n=2", text("urlEncode({\"q\": \"a b\", \"n\": [1, 2]})"))
        assertEquals("a b&c", text("urlDecode(\"a+b%26c\")"))
        assertEquals("ä%2F", text("urlDecode(\"%C3%A4%2F\", \"u\")"))
        assertEquals("{\"a\":[\"1\",\"2\"],\"b\":[\"x y\"]}", text("urlDecode(\"a=1&a=2&b=x+y\", \"p\")"))
        assertEquals("cbf43926", text("crc32(\"123456789\")"))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", text("md5(\"abc\")"))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", text("sha1(\"abc\")"))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", text("sha256(\"abc\")"))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", text("md5(\"616263\", \"h\")"))
    }

    @Test
    fun containers() {
        val copy = MoreBuiltins.all.first { it.name == "copy" }
        val original = eval("[[1]]") as Value.Arr
        val shallow = copy.impl(listOf(original), CallContext(env, null)) as Value.Arr
        val deep = copy.impl(listOf(original, Value.TRUE), CallContext(env, null)) as Value.Arr
        assertTrue(shallow !== original && shallow.items[0] === original.items[0])
        assertTrue(deep.items[0] !== original.items[0] && deep == original)
        assertEquals("[1,2,3]", text("distinct([1, 2, 1, 3, 2])"))
        assertEquals("[1,2,3,4]", text("sort(shuffle([4, 3, 2, 1]))"))
        assertEquals("[1,2,3,4]", text("union([1, 2], [2, 3], [4])"))
        assertEquals("{\"a\":1,\"b\":3}", text("union({\"a\": 1}, {\"a\": 2, \"b\": 3})"))
        assertEquals("[2,3]", text("intersect([1, 2, 3], [3, 2, 9])"))
        assertEquals("[1]", text("except([1, 2, 3], [2, 3])"))
        assertEquals("[1,4]", text("disjoint([1, 2, 3], [2, 3, 4])"))
        assertEquals("{\"a\":1,\"c\":3}", text("disjoint({\"a\": 1, \"b\": 2}, {\"b\": 0, \"c\": 3})"))
        assertEquals("{\"a\":2,\"b\":3}", text("extend({\"a\": 1}, {\"a\": 2, \"b\": 3})"))
        assertEquals("1", text("extend({}) = null"))
        assertEquals("[0,\"\",1]", text("filter([0, null, \"\", 1])"))
        assertEquals("[1]", text("filter([0, null, \"\", 1], \"f\")"))
        assertEquals("{\"b\":2}", text("filter({\"a\": null, \"b\": 2})"))
        assertEquals("[\"c\",\"a\"]", text("sift([\"a\", \"b\", \"c\"], [-1, 0])"))
        assertEquals("{\"x\":1}", text("sift({\"x\": 1, \"y\": 2}, [\"x\"])"))
        assertEquals("{\"a\":1,\"b\":null}", text("associate([\"a\", \"b\"], [1])"))
        assertEquals("{\"a\":0,\"b\":0}", text("associate([\"a\", \"b\"], 0)"))
        assertThrows<EvaluationException> { eval("intersect([1], {\"a\": 1})") }
    }

    @Test
    fun `date functions`() {
        // 2026-12-09T20:00:00Z = 21:00 in Berlin
        assertEquals("[2026,11,9,21,0,0,0,3,50,343,0]", text("dateParts()"))
        assertEquals("75600", text("timePart()"))
        assertEquals("72000", text("timePart(Now, \"UTC\")"))
        // 12:00 wall time in UTC → 12:00 in Berlin is 11:00 UTC
        assertEquals("-3600", text("localTime(43200) - 43200"))
        assertEquals("3600", text("utcTime(43200) - 43200"))
        assertEquals("1796860800", text("dateParse(\"2026-12-10\", \"yyyy-MM-dd\", \"UTC\")"))
        assertEquals("1", text("dateParse(\"nope\", \"yyyy-MM-dd\") = null"))
    }

    @Test
    fun `runtime without a running flow is null`() {
        assertEquals("1", text("runtime(\"fiberUri\") = null"))
    }

    @Test
    fun `numbers become text without an exponent between 1e-7 and 1e21`() {
        org.junit.jupiter.api.Assertions.assertEquals("1700000005.5", formatNumber(1700000005.5))
        org.junit.jupiter.api.Assertions.assertEquals("0.1", formatNumber(0.1))
        org.junit.jupiter.api.Assertions.assertEquals("0.0000123", formatNumber(0.0000123))
        org.junit.jupiter.api.Assertions.assertEquals("-2.5", formatNumber(-2.5))
        org.junit.jupiter.api.Assertions.assertEquals("42", formatNumber(42.0))
        org.junit.jupiter.api.Assertions.assertEquals("1.0E-8", formatNumber(1e-8))
        org.junit.jupiter.api.Assertions.assertEquals("1.5E21", formatNumber(1.5e21))
    }
}

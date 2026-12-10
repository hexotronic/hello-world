package app.flowpilot.engine

import app.flowpilot.engine.blocks.TimeRule
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

/**
 * Time await and Time window? (package 2, RESEARCH §14). The test clock starts on
 * Wednesday 2026-12-09 20:00:00 UTC (unix 1796846400).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TimeBlocksTest {
    private val start = 1_796_846_400L
    private fun ids(vararg ids: Int): ParamValue = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive("$it") }))
    private fun unix(iso: String) = Instant.parse(iso).epochSecond

    private fun TimeRule.next(iso: String) = nextStart(Instant.parse(iso).toEpochMilli())?.let { Instant.ofEpochMilli(it).toString() }

    @Test
    fun `time rule finds the next matching start`() {
        val utc = ZoneId.of("UTC")
        assertEquals("2026-12-09T21:00:00Z", TimeRule(timeOfDay = 75600.0, zone = utc).next("2026-12-09T20:00:00Z"))
        assertEquals("2026-12-10T19:00:00Z", TimeRule(timeOfDay = 68400.0, zone = utc).next("2026-12-09T20:00:00Z"))
        // Friday (5) at 08:00
        assertEquals("2026-12-11T08:00:00Z", TimeRule(28800.0, weekdays = setOf(5), zone = utc).next("2026-12-09T20:00:00Z"))
        // 29 February
        assertEquals("2028-02-29T00:00:00Z", TimeRule(dayOfMonth = 29, months = setOf(1), zone = utc).next("2026-12-09T20:00:00Z"))
        // year in the past: never
        assertNull(TimeRule(year = 2025, zone = utc).next("2026-12-09T20:00:00Z"))
        // 02:30 does not exist on 2027-03-28 in Berlin; the start moves forward to 03:30 CEST
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals("2027-03-28T01:30:00Z", TimeRule(9000.0, dayOfMonth = 28, months = setOf(2), zone = berlin).next("2027-03-01T00:00:00Z"))
    }

    @Test
    fun `time rule windows may reach past midnight`() {
        val rule = TimeRule(timeOfDay = 82800.0, weekdays = setOf(3), zone = ZoneId.of("UTC")) // Wednesday 23:00
        val fourHours = 4 * 3_600_000L
        assertTrue(rule.windowAt(Instant.parse("2026-12-10T01:00:00Z").toEpochMilli(), fourHours) != null)
        assertNull(rule.windowAt(Instant.parse("2026-12-10T03:00:00Z").toEpochMilli(), fourHours))
        assertNull(rule.windowAt(Instant.parse("2026-12-09T22:59:59Z").toEpochMilli(), fourHours))
    }

    @Test
    fun `time await pauses until the time of day`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "date_time.time_await", Port.OK to 3, params = mapOf("timeOfDay" to fixed(75600)), proceed = "exact"),
            logLine(3, "{Now}"),
        )
        engine.start(flow)
        advanceTimeBy(3_599_000)
        runCurrent()
        assertTrue(engine.fibers(flow.id).single().waiting)
        advanceUntilIdle()
        assertEquals(listOf("${start + 3600}"), engine.appended())
    }

    @Test
    fun `time await honours weekdays months and day of month`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "date_time.time_await", Port.OK to 3, params = mapOf("weekdays" to ids(5), "timeOfDay" to fixed(28800))),
            logLine(3, "{Now}", 4),
            block(4, "date_time.time_await", Port.OK to 5, params = mapOf("months" to ids(0), "dayOfMonth" to fixed(1))),
            logLine(5, "{Now}", 6),
            block(6, "date_time.time_await", Port.OK to 7, params = mapOf("weekdays" to expr("[1]"), "timeZone" to fixed("Asia/Tokyo"))),
            logLine(7, "{Now}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(
            listOf(
                "${unix("2026-12-11T08:00:00Z")}",
                "${unix("2027-01-01T00:00:00Z")}",
                // Monday 00:00 in Tokyo is Sunday 15:00 UTC
                "${unix("2027-01-03T15:00:00Z")}",
            ),
            engine.appended(),
        )
    }

    @Test
    fun `time await fails for bad arguments and times in the past`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.failure_catch", Port.OK to 3, Port.FAIL to 10, outputs = mapOf("failureMessage" to "m")),
            block(3, "date_time.time_await", Port.OK to 4, params = mapOf("year" to fixed(2020))),
            logLine(4, "never"),
            logLine(10, "{m}", 11),
            block(11, "date_time.time_await", Port.OK to 4, params = mapOf("weekdays" to expr("[7]"))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals("No matching time of day in the future", engine.appended().first())
        assertTrue(engine.log.entries(flow.id).any { it.level == LogLevel.FAILURE && it.message.contains("Weekdays") })
    }

    @Test
    fun `time window checks the current time or a timestamp immediately`() = runTest {
        val engine = testEngine()
        fun window(id: Int, yes: Int, no: Int, vararg params: Pair<String, ParamValue>) =
            block(id, "date_time.time_window", Port.YES to yes, Port.NO to no, params = params.toMap())
        val flow = testFlow(
            begin(1, 2),
            // 19:00 for two hours contains 20:00
            window(2, 3, 3, "timeOfDay" to fixed(68400), "duration" to fixed(7200)),
            // the same window does not contain 22:00
            window(3, 4, 4, "timeOfDay" to fixed(68400), "duration" to fixed(7200), "timestamp" to fixed(start + 7200)),
            // default duration lasts until midnight
            window(4, 5, 5, "timeOfDay" to fixed(72000), "timestamp" to fixed(start + 3 * 3600 + 59 * 60)),
            // 21:00 in Berlin is 20:00 UTC
            window(5, 6, 6, "timeOfDay" to fixed(75600), "duration" to fixed(60), "timeZone" to fixed("Europe/Berlin")),
            // Thursdays only: Wednesday evening is outside
            window(6, 7, 7, "weekdays" to ids(4)),
            logLine(7, "done"),
        )
        engine.start(flow)
        advanceUntilIdle()
        val decisions = engine.log.entries(flow.id).filter { it.entered && it.message == "Time window?" }.map { it.blockId }
        assertEquals(listOf(2, 3, 4, 5, 6), decisions)
        // read the taken paths from the order of entered blocks: every window leads to the next one
        val flow2 = testFlow(
            begin(1, 2),
            window(2, 10, 11, "timeOfDay" to fixed(68400), "duration" to fixed(7200)),
            window(3, 12, 13, "timeOfDay" to fixed(68400), "duration" to fixed(7200), "timestamp" to fixed(start + 7200)),
            logLine(10, "yes", 3),
            logLine(11, "no", 3),
            logLine(12, "yes", 4),
            logLine(13, "no", 4),
            window(4, 14, 15, "timeOfDay" to fixed(72000), "timestamp" to fixed(start + 3 * 3600 + 59 * 60)),
            logLine(14, "yes", 5),
            logLine(15, "no", 5),
            window(5, 16, 17, "timeOfDay" to fixed(75600), "duration" to fixed(60), "timeZone" to fixed("Europe/Berlin")),
            logLine(16, "yes", 6),
            logLine(17, "no", 6),
            window(6, 18, 19, "weekdays" to ids(4)),
            logLine(18, "yes"),
            logLine(19, "no"),
            id = "flow-2",
        )
        engine.start(flow2)
        advanceUntilIdle()
        assertEquals(listOf("yes", "no", "yes", "yes", "no"), engine.appended("flow-2"))
    }

    @Test
    fun `time window waits for the start on odd and for the end on even visits`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "general.variable_set", Port.OK to 3, params = mapOf("value" to expr("0")), outputs = mapOf("variable" to "n")),
            block(
                3, "date_time.time_window", Port.YES to 4, Port.NO to 5,
                params = mapOf("timeOfDay" to fixed(75600), "duration" to fixed(1800)), proceed = "exact",
            ),
            logLine(4, "on {Now}", 3),
            logLine(5, "off {Now}", 6),
            block(6, "general.variable_set", Port.OK to 7, params = mapOf("value" to expr("n + 1")), outputs = mapOf("variable" to "n")),
            block(7, "general.expression_decision", Port.YES to 3, params = mapOf("formula" to expr("n < 2"))),
        )
        engine.start(flow)
        advanceUntilIdle()
        val day = 86_400
        assertEquals(
            listOf(
                "on ${start + 3600}", "off ${start + 5400}",
                "on ${start + 3600 + day}", "off ${start + 5400 + day}",
            ),
            engine.appended(),
        )
    }

    @Test
    fun `time window entered while open proceeds yes at once`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(
                2, "date_time.time_window", Port.YES to 3, Port.NO to 4,
                params = mapOf("timeOfDay" to fixed(68400), "duration" to fixed(7200)), proceed = "inexact",
            ),
            logLine(3, "on {Now}", 2),
            logLine(4, "off {Now}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("on $start", "off ${start + 3600}"), engine.appended())
    }
}

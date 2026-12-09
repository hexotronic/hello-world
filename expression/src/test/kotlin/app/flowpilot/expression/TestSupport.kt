package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import java.time.ZoneId
import java.util.Locale
import kotlin.random.Random

/** Fixed environment: 2026-12-09T20:00:00Z, UTC, English, seeded random. */
fun testEnv(vararg vars: Pair<String, Value>) = MapEnvironment(
    variables = mapOf(*vars),
    now = 1_796_846_400.0,
    zone = ZoneId.of("UTC"),
    locale = Locale.US,
    random = Random(42),
)

fun ev(source: String, vararg vars: Pair<String, Value>): Value = Expression.parse(source).evaluate(testEnv(*vars))

fun assertValue(expected: Value, source: String, vararg vars: Pair<String, Value>) =
    assertEquals(expected, ev(source, *vars), source)

fun num(d: Number): Value = Value.Num(d.toDouble())
fun text(s: String): Value = Value.Text(s)
fun arr(vararg v: Value): Value = Value.Arr(v.toMutableList())

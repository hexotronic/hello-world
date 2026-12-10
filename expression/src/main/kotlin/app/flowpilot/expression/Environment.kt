package app.flowpilot.expression

import java.time.ZoneId
import java.util.Locale
import kotlin.random.Random

/** Everything an expression can read from outside: variables, time, locale. */
interface Environment {
    /** Value of a user variable; [Value.Null] if unset. */
    fun variable(name: String): Value

    /**
     * Current time as unix timestamp in seconds, fixed for the duration of one block execution
     * (the Automate `Now` variable is idempotent within a block).
     */
    val now: Double

    val zone: ZoneId get() = ZoneId.systemDefault()

    val locale: Locale get() = Locale.getDefault()

    val random: Random get() = Random.Default

    /**
     * Property of the runtime environment for the `runtime` function ("fiberUri", "flowUri"),
     * name already lower-cased; [Value.Null] if unknown or outside a running flow.
     */
    fun runtime(name: String): Value = Value.Null

    /** Clock for the `clock` function: "realtime", "monotonic" or "boottime", in seconds. */
    fun clock(type: String): Double = when (type) {
        "monotonic", "boottime" -> System.nanoTime() / 1e9
        else -> System.currentTimeMillis() / 1000.0
    }
}

/** Simple environment backed by a map; handy for tests and the editor's expression preview. */
open class MapEnvironment(
    private val variables: Map<String, Value> = emptyMap(),
    override val now: Double = System.currentTimeMillis() / 1000.0,
    override val zone: ZoneId = ZoneId.systemDefault(),
    override val locale: Locale = Locale.getDefault(),
    override val random: Random = Random.Default,
) : Environment {
    override fun variable(name: String): Value = variables[name] ?: Value.Null
}

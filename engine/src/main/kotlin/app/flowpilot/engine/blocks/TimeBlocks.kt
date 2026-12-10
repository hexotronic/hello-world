package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.floor

/**
 * Recurring times of day limited by weekdays, day of month, months and year, as used by
 * Time await and Time window (Automate doc, RESEARCH §14). Weekdays are numbered 0–6 from
 * Sunday and months 0–11, like the dateParts function.
 */
data class TimeRule(
    /** Seconds past midnight. */
    val timeOfDay: Double = 0.0,
    /** Allowed weekdays (0 = Sunday); null = every weekday. */
    val weekdays: Set<Int>? = null,
    /** 1–31; null = every day of the month. */
    val dayOfMonth: Int? = null,
    /** Allowed months (0 = January); null = every month. */
    val months: Set<Int>? = null,
    val year: Int? = null,
    val zone: ZoneId,
) {
    fun matches(date: LocalDate): Boolean =
        (weekdays == null || date.dayOfWeek.value % 7 in weekdays) &&
            (dayOfMonth == null || date.dayOfMonth == dayOfMonth) &&
            (months == null || date.monthValue - 1 in months) &&
            (year == null || date.year == year)

    /** Start of the occurrence on [date], in epoch milliseconds (DST gaps shift forward). */
    fun startOn(date: LocalDate): Long {
        val whole = floor(timeOfDay).toLong()
        val millis = ((timeOfDay - whole) * 1000).toLong()
        val start = if (whole in 0 until SECONDS_PER_DAY) {
            ZonedDateTime.of(date, LocalTime.ofSecondOfDay(whole), zone)
        } else {
            date.atStartOfDay(zone).plusSeconds(whole)
        }
        return start.toInstant().toEpochMilli() + millis
    }

    /** First occurrence that starts after [afterMillis] (strictly), or null if there is none. */
    fun nextStart(afterMillis: Long): Long? {
        var date = Instant.ofEpochMilli(afterMillis).atZone(zone).toLocalDate().minusDays(1)
        repeat(SEARCH_DAYS) {
            if (year != null && date.year > year) return null
            if (matches(date)) {
                val start = startOn(date)
                if (start > afterMillis) return start
            }
            date = date.plusDays(1)
        }
        return null
    }

    /**
     * The window `[start, start + durationMillis)` that contains [atMillis], or null.
     * A window may reach into the following days.
     */
    fun windowAt(atMillis: Long, durationMillis: Long): LongRange? {
        val day = Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate()
        val back = durationMillis / MILLIS_PER_DAY + 2
        for (offset in 0..back) {
            val date = day.minusDays(offset)
            if (!matches(date)) continue
            val start = startOn(date)
            if (atMillis >= start && atMillis < start + durationMillis) return start until start + durationMillis
        }
        return null
    }

    companion object {
        const val SECONDS_PER_DAY = 86_400L
        const val MILLIS_PER_DAY = 86_400_000L

        /** Search horizon: long enough for "29 February" and weekday + day-of-month combinations. */
        private const val SEARCH_DAYS = 366 * 8 + 2

        /** Reads the time arguments shared by Time await and Time window. */
        fun read(ctx: BlockContext): TimeRule {
            val zone = timeZone(ctx, "timeZone")
            val timeOfDay = ctx.param("timeOfDay").toNumber()
            if (timeOfDay.isNaN() || timeOfDay < 0) invalidArgument("Time of day", "must be seconds past midnight")
            val day = ctx.param("dayOfMonth").takeIf { it != Value.Null }?.let { v ->
                val n = v.toNumber()
                if (n.isNaN() || n < 1 || n > 31) invalidArgument("Day of month", "must be 1 to 31")
                n.toInt()
            }
            val year = ctx.param("year").takeIf { it != Value.Null }?.let { v ->
                val n = v.toNumber()
                if (n.isNaN()) invalidArgument("Year", "must be a number")
                n.toInt()
            }
            return TimeRule(
                timeOfDay = timeOfDay,
                weekdays = indexSet(ctx.param("weekdays"), "Weekdays", 0..6),
                dayOfMonth = day,
                months = indexSet(ctx.param("months"), "Month", 0..11),
                year = year,
                zone = zone,
            )
        }

        /** Time zone argument: an ID like "Europe/Berlin"; null = the current time zone. */
        fun timeZone(ctx: BlockContext, id: String): ZoneId {
            val value = ctx.param(id)
            if (value == Value.Null) return ctx.settings.zone
            return try {
                ZoneId.of(value.toText())
            } catch (e: DateTimeException) {
                invalidArgument("Time zone", "unknown time zone '${value.toText()}'")
            }
        }

        /**
         * A set of indices from a CHOICES argument: an array of numbers (or numeric ids), or a
         * single number; null = no limit. An empty array matches nothing.
         */
        private fun indexSet(value: Value, label: String, range: IntRange): Set<Int>? {
            val items = when (value) {
                Value.Null -> return null
                is Value.Arr -> value.items
                else -> listOf(value)
            }
            return items.mapTo(HashSet()) { item ->
                val n = item.toNumber()
                if (n.isNaN() || n != floor(n) || n.toInt() !in range) {
                    invalidArgument(label, "'${item.toText()}' is not in ${range.first}..${range.last}")
                }
                n.toInt()
            }
        }

        private val WEEKDAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
        private val MONTHS = listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December",
        )

        /** Arguments shared by Time await and Time window, in Automate's order. */
        val PARAMS = listOf(
            ParamSpec("timeOfDay", "Time of day", ParamType.DURATION, Value.ZERO,
                help = "Seconds past midnight; default is midnight."),
            ParamSpec("weekdays", "Weekdays", ParamType.CHOICES,
                choices = WEEKDAYS.mapIndexed { i, name -> Choice("$i", name) },
                help = "Limit to these weekdays; none checked = every weekday. As expression: an array of 0 (Sunday) to 6 (Saturday)."),
            ParamSpec("dayOfMonth", "Day of month", ParamType.NUMBER,
                help = "Limit to this day of the month (1–31); default is every day."),
            ParamSpec("months", "Month", ParamType.CHOICES,
                choices = MONTHS.mapIndexed { i, name -> Choice("$i", name) },
                help = "Limit to these months; none checked = every month. As expression: an array of 0 (January) to 11."),
            ParamSpec("year", "Year", ParamType.NUMBER, help = "Limit to this year; default is every year."),
            ParamSpec("timeZone", "Time zone", ParamType.TEXT,
                help = "Time zone ID such as Europe/Berlin; default is the current time zone.",
                suggestions = ZoneId.getAvailableZoneIds().sorted()),
            ParamSpec("wakeUp", "Wake up", ParamType.BOOLEAN, Value.FALSE, help = "Awake the device from sleep."),
        )
    }
}

private val INEXACT = ProceedMode("inexact", "Inexact",
    "The fiber may proceed somewhat later, so that the system can batch alarms and save battery.")
private val EXACT = ProceedMode("exact", "Exact", "Proceed as timely as possible.")

private fun Block.timeSummary(prefix: String): String {
    val tod = paramText("timeOfDay") ?: return prefix
    val seconds = tod.toDoubleOrNull() ?: return "$prefix $tod"
    val total = seconds.toLong()
    return "$prefix %02d:%02d".format(total / 3600 % 24, total / 60 % 60)
}

/** Time await: pauses the fiber until a specific or recurring time of day. */
object TimeAwaitBlock : BlockDefinition {
    override val typeId = "date_time.time_await"
    override val displayName = "Time await"
    override val description = "Pauses the fiber until a specific or recurring time of day. " +
        "Inexact may proceed later to batch alarms; Exact proceeds as timely as possible."
    override val category = BlockCategory.DATE_TIME
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(INEXACT, EXACT)
    override val params = TimeRule.PARAMS

    override fun summary(block: Block) = block.timeSummary(displayName)

    override suspend fun execute(ctx: BlockContext): Port {
        val rule = TimeRule.read(ctx)
        val now = ctx.currentTimeMillis()
        val next = rule.nextStart(now) ?: throw BlockFailure("No matching time of day in the future", "IllegalArgument")
        ctx.sleep((next - now) / 1000.0, exact = ctx.proceed == EXACT.id, wakeUp = ctx.param("wakeUp").truthy)
        return Port.OK
    }
}

/**
 * Time window?: checks whether a timestamp lies within a recurring window of time (Immediately),
 * or waits for the window: odd visits wait until it begins (YES), even visits until it ends (NO).
 * Entering on an odd visit while a window is open proceeds YES at once (assumed, RESEARCH §14).
 */
object TimeWindowBlock : BlockDefinition {
    private val IMMEDIATELY = ProceedMode("immediately", "Immediately",
        "Check if the time is within the window, without pausing the fiber.")

    override val typeId = "date_time.time_window"
    override val displayName = "Time window?"
    override val description = "Checks, or awaits, a specific or recurring window of time. " +
        "Immediately checks the current time or a timestamp. Inexact/Exact pause until the window " +
        "begins and proceed YES, then on the next visit pause until it ends and proceed NO."
    override val category = BlockCategory.DATE_TIME
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(IMMEDIATELY, INEXACT, EXACT)
    override val params = listOf(
        ParamSpec("timestamp", "Timestamp", ParamType.NUMBER,
            help = "Unix timestamp to check; default is the current time. Only used with Immediately."),
        ParamSpec("duration", "Duration", ParamType.DURATION,
            help = "Length of the window in seconds, starting at the time of day; default lasts until midnight."),
    ) + TimeRule.PARAMS

    override fun summary(block: Block) = block.timeSummary("Time window").let { "$it ?" }

    override suspend fun execute(ctx: BlockContext): Port {
        val rule = TimeRule.read(ctx)
        val durationMillis = if (ctx.param("duration") == Value.Null) {
            ((TimeRule.SECONDS_PER_DAY - rule.timeOfDay % TimeRule.SECONDS_PER_DAY) * 1000).toLong()
        } else {
            val seconds = ctx.param("duration").toNumber()
            if (seconds.isNaN() || seconds <= 0) invalidArgument("Duration", "must be a positive number of seconds")
            (seconds * 1000).toLong()
        }
        if (ctx.proceed == IMMEDIATELY.id) {
            val at = ctx.param("timestamp").takeIf { it != Value.Null }?.toNumber()?.let { (it * 1000).toLong() }
                ?: ctx.currentTimeMillis()
            return if (rule.windowAt(at, durationMillis) != null) Port.YES else Port.NO
        }
        val exact = ctx.proceed == EXACT.id
        val wakeUp = ctx.param("wakeUp").truthy
        val now = ctx.currentTimeMillis()
        val pendingEnd = (ctx.state as? Value.Num)?.value?.toLong()
        if (pendingEnd != null) {
            // even visit: wait for the end of the window entered before
            if (pendingEnd > now) ctx.sleep((pendingEnd - now) / 1000.0, exact, wakeUp)
            ctx.state = Value.Null
            return Port.NO
        }
        val open = rule.windowAt(now, durationMillis)
        val end = if (open != null) {
            open.last + 1
        } else {
            val start = rule.nextStart(now) ?: throw BlockFailure("No matching time window in the future", "IllegalArgument")
            // after a resume this visit starts over and finds the window again
            ctx.sleep((start - ctx.currentTimeMillis()).coerceAtLeast(0) / 1000.0, exact, wakeUp)
            start + durationMillis
        }
        ctx.state = Value.Num(end.toDouble())
        return Port.YES
    }
}

package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.expression.Value
import app.flowpilot.model.Port
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.math.acos
import kotlin.math.log10
import kotlin.math.sqrt

/** Activity types with the numbers of Google's DetectedActivity, which Automate outputs (RESEARCH §12.7). */
enum class ActivityType(val id: String, val label: String, val code: Int) {
    IN_VEHICLE("in_vehicle", "In vehicle", 0),
    ON_BICYCLE("on_bicycle", "On bicycle", 1),
    ON_FOOT("on_foot", "On foot", 2),
    STILL("still", "Still", 3),
    UNKNOWN("unknown", "Unknown", 4),
    TILTING("tilting", "Tilting", 5),
    WALKING("walking", "Walking", 7),
    RUNNING("running", "Running", 8),
    ;

    val bit: Long get() = 1L shl code
}

/** What the sensors showed during one detection window. */
data class ActivityFeatures(
    /** Steps per minute. */
    val cadence: Double,
    /** Standard deviation of the acceleration strength in m/s². */
    val vibration: Double,
    /** Change of the device's angle to gravity in degrees. */
    val tilt: Double,
    /** Speed from the location in m/s, null without location. */
    val speed: Double?,
)

/**
 * Own activity detection without Play Services (decision E24). ⚠ The thresholds are own
 * assumptions: running from 140 steps/min, in vehicle from 25 km/h without steps, bicycle
 * 8–25 km/h without steps.
 */
object ActivityDetector {
    const val RUNNING_CADENCE = 140.0
    const val WALKING_CADENCE = 40.0
    const val VEHICLE_SPEED = 6.94
    const val BICYCLE_SPEED = 2.2
    const val STILL_VIBRATION = 0.15
    const val VEHICLE_VIBRATION = 2.0
    const val TILT_DEGREES = 35.0

    /** Probable activities with confidence in percent, most confident first. */
    fun detect(f: ActivityFeatures): List<Pair<ActivityType, Int>> {
        val result = ArrayList<Pair<ActivityType, Int>>()
        val speed = f.speed
        when {
            f.cadence >= RUNNING_CADENCE -> { result += ActivityType.RUNNING to 80; result += ActivityType.ON_FOOT to 80 }
            f.cadence >= WALKING_CADENCE -> { result += ActivityType.WALKING to 75; result += ActivityType.ON_FOOT to 75 }
            speed != null && speed >= VEHICLE_SPEED -> result += ActivityType.IN_VEHICLE to 80
            speed != null && speed >= BICYCLE_SPEED -> result += ActivityType.ON_BICYCLE to 60
            f.vibration < STILL_VIBRATION -> result += ActivityType.STILL to 90
            f.vibration < VEHICLE_VIBRATION && speed == null -> {
                result += ActivityType.IN_VEHICLE to 35
                result += ActivityType.UNKNOWN to 30
            }
            else -> result += ActivityType.UNKNOWN to 30
        }
        if (f.tilt >= TILT_DEGREES) result += ActivityType.TILTING to 60
        return result.sortedByDescending { it.second }
    }

    /** Steps estimated from acceleration strengths (with gravity) when there is no step sensor. */
    fun estimateSteps(strengths: List<Double>, rateHz: Int): Int {
        if (strengths.size < 2) return 0
        val mean = strengths.average()
        val gap = rateHz / 4
        var steps = 0
        var lastPeak = -gap
        var above = false
        strengths.forEachIndexed { i, s ->
            if (!above && s > mean + 1.2 && i - lastPeak >= gap) {
                steps++
                lastPeak = i
                above = true
            } else if (s < mean) {
                above = false
            }
        }
        return steps
    }

    /** Standard deviation of the strengths. */
    fun vibration(strengths: List<Double>): Double {
        if (strengths.isEmpty()) return 0.0
        val mean = strengths.average()
        return sqrt(strengths.sumOf { (it - mean) * (it - mean) } / strengths.size)
    }

    /** Angle in degrees between the mean gravity of the first and the second half of [samples]. */
    fun tilt(samples: List<FloatArray>): Double {
        if (samples.size < 4) return 0.0
        val half = samples.size / 2
        val a = mean(samples.subList(0, half))
        val b = mean(samples.subList(half, samples.size))
        val la = sqrt(a.sumOf { it * it })
        val lb = sqrt(b.sumOf { it * it })
        if (la < 1e-3 || lb < 1e-3) return 0.0
        val cos = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (la * lb)
        return Math.toDegrees(acos(cos.coerceIn(-1.0, 1.0)))
    }

    private fun mean(samples: List<FloatArray>) = DoubleArray(3) { i -> samples.sumOf { it[i].toDouble() } / samples.size }
}

/** Accelerometer, steps and speed gathered over [windowMillis]. */
internal suspend fun SensorHost.sampleActivity(windowMillis: Long): ActivityFeatures {
    val samples = ArrayList<FloatArray>()
    var steps = 0
    var speed: Double? = null
    val useDetector = has(SensorKind.STEP_DETECTOR)
    withTimeoutOrNull(windowMillis) {
        coroutineScope {
            if (has(SensorKind.ACCELEROMETER)) launch { readings(SensorKind.ACCELEROMETER, ACTIVITY_PERIOD_MICROS).collect { samples += it.values.copyOf() } }
            if (useDetector) launch { readings(SensorKind.STEP_DETECTOR, 0).collect { steps++ } }
            launch { speeds(1_000).collect { speed = it.toDouble() } }
        }
    }
    val strengths = samples.map { s -> sqrt(s.take(3).sumOf { (it * it).toDouble() }) }
    if (!useDetector) steps = ActivityDetector.estimateSteps(strengths, 1_000_000 / ACTIVITY_PERIOD_MICROS)
    return ActivityFeatures(
        cadence = steps * 60_000.0 / windowMillis,
        vibration = ActivityDetector.vibration(strengths),
        tilt = ActivityDetector.tilt(samples),
        speed = speed,
    )
}

private const val ACTIVITY_PERIOD_MICROS = 50_000
private const val ACTIVITY_WINDOW_MILLIS = 8_000L

/** Physical activity: waits for an activity such as walking or running. */
class PhysicalActivityBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.physical_activity"
    override val displayName = "Physical activity"
    override val description = "Waits for a physical activity such as walking or running: the fiber pauses until one " +
        "of the activities is detected with at least the minimum confidence. FlowPilot detects without Google Play " +
        "services, from steps, motion and (with the location privilege) the speed; this is less accurate. Needs the " +
        "\"physical activity\" privilege."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.ACTION
    override val permissions = listOf(SensorPermissions.activity, SensorPermissions.location, SensorPermissions.backgroundLocation)
    override val params = listOf(
        ParamSpec(
            "activities", "Activities", ParamType.CHOICES,
            choices = ActivityType.entries.map { Choice(it.id, it.label) },
            help = "Activities to await; none = any.",
        ),
        ParamSpec("minConfidence", "Minimum confidence", ParamType.NUMBER, Value.of(0), help = "Minimum percent of confidence, default 0."),
        ParamSpec("interval", "Detection interval", ParamType.DURATION, Value.of(30), help = "Detection interval, default is 30 seconds."),
    )
    override val outputs = listOf(
        OutputSpec("activity", "Current activity", "Detected activity as bit: 1 << type (in vehicle 0, on bicycle 1, on foot 2, still 3, unknown 4, tilting 5, walking 7, running 8)."),
        OutputSpec("confidence", "Confidence", "Percent of confidence in the detected activity."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val ids = ctx.choiceIds("activities")
        val wanted = if (ids.isEmpty()) ActivityType.entries.toSet() else ids.map { id ->
            ActivityType.entries.firstOrNull { it.id == id } ?: invalidArgument("Activities", "unknown activity '$id'")
        }.toSet()
        val minConfidence = ctx.number("minConfidence", "Minimum confidence") ?: 0.0
        val interval = ctx.number("interval", "Detection interval") ?: 30.0
        if (interval <= 0) invalidArgument("Detection interval", "must be positive")
        val window = minOf(ACTIVITY_WINDOW_MILLIS, (interval * 1000).toLong())
        while (true) {
            val detected = ctx.waitFor { ActivityDetector.detect(sensors.sampleActivity(window)) }
            val match = detected.firstOrNull { (type, confidence) -> type in wanted && confidence >= minConfidence }
            if (match != null) {
                ctx.setOutput("activity", Value.of(match.first.bit))
                ctx.setOutput("confidence", Value.of(match.second))
                return Port.OK
            }
            ctx.sleep((interval - window / 1000.0).coerceAtLeast(0.0))
        }
    }
}

/** One sleep estimate in percent. */
data class SleepReport(val confidence: Int, val light: Int?, val motion: Int)

/**
 * Own sleep estimate without Play Services (decision E24): time of night, screen off, darkness
 * and stillness. ⚠ Much less accurate than Google's Sleep API.
 */
object SleepEstimator {
    /** Reports come every 10 minutes, as with the Sleep API. */
    const val INTERVAL_SECONDS = 600.0
    const val WINDOW_MILLIS = 10_000L

    /** Lux → percent on a logarithmic scale (10 000 lux = 100 %). */
    fun lightPercent(lux: Double): Int = (log10(lux.coerceAtLeast(0.0) + 1) / 4 * 100).toInt().coerceIn(0, 100)

    /** Vibration (m/s²) → percent (2 m/s² = 100 %). */
    fun motionPercent(vibration: Double): Int = (vibration / 2.0 * 100).toInt().coerceIn(0, 100)

    fun confidence(hour: Int, screenOn: Boolean, light: Int?, motion: Int): Int {
        var c = when (hour) {
            in 0..5, 22, 23 -> 60
            6, 21 -> 35
            7, 8, 20 -> 15
            else -> 5
        }
        if (light != null) c += when {
            light < 15 -> 20
            light > 40 -> -30
            else -> 0
        }
        c += when {
            motion < 5 -> 15
            motion > 30 -> -40
            else -> 0
        }
        if (screenOn) c = minOf(c, 5)
        return c.coerceIn(0, 100)
    }
}

/** User asleep?: waits for a sleep update and checks its confidence. */
class UserAsleepBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.user_asleep"
    override val displayName = "User asleep?"
    override val description = "Waits for the user falling asleep or waking up: the fiber pauses until a sleep update, " +
        "about every 10 minutes, then checks its confidence against the range; without a range only the outputs are " +
        "set. FlowPilot estimates without Google Play services from the time of night, the screen, the ambient light " +
        "and the device motion; this is much less accurate."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("min", "Minimum confidence", ParamType.NUMBER, help = "Minimum percent of confidence."),
        ParamSpec("max", "Maximum confidence", ParamType.NUMBER, help = "Maximum percent of confidence."),
    )
    override val outputs = listOf(
        OutputSpec("confidence", "Confidence", "Percent of confidence that the user is asleep."),
        OutputSpec("light", "Ambient light", "Brightness around the device in percent."),
        OutputSpec("motion", "Device motion", "Amount of device motion in percent."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("min", "Minimum confidence")
        val max = ctx.number("max", "Maximum confidence")
        ctx.sleep(SleepEstimator.INTERVAL_SECONDS)
        val report = ctx.waitFor { measure(ctx) }
        ctx.setOutput("confidence", Value.of(report.confidence))
        ctx.setOutput("light", report.light?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("motion", Value.of(report.motion))
        val ok = (min == null || report.confidence >= min) && (max == null || report.confidence <= max)
        return if (ok) Port.YES else Port.NO
    }

    private suspend fun measure(ctx: BlockContext): SleepReport {
        var lux: Double? = null
        val strengths = ArrayList<Double>()
        withTimeoutOrNull(SleepEstimator.WINDOW_MILLIS) {
            coroutineScope {
                if (sensors.has(SensorKind.LIGHT)) launch { sensors.readings(SensorKind.LIGHT).collect { lux = it.values[0].toDouble() } }
                if (sensors.has(SensorKind.ACCELEROMETER)) launch {
                    sensors.readings(SensorKind.ACCELEROMETER, ACTIVITY_PERIOD_MICROS).collect { r ->
                        strengths += sqrt(r.values.take(3).sumOf { (it * it).toDouble() })
                    }
                }
            }
        }
        val light = lux?.let { SleepEstimator.lightPercent(it) }
        val motion = SleepEstimator.motionPercent(ActivityDetector.vibration(strengths))
        val hour = Instant.ofEpochMilli(ctx.currentTimeMillis()).atZone(ctx.settings.zone).hour
        return SleepReport(SleepEstimator.confidence(hour, sensors.screenOn(), light, motion), light, motion)
    }
}

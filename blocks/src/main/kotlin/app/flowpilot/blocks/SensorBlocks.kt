package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.GestureMatcher
import app.flowpilot.engine.GestureSegmenter
import app.flowpilot.engine.MotionDetector
import app.flowpilot.engine.MotionGesture
import app.flowpilot.engine.MotionSensitivity
import app.flowpilot.engine.Movement
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt

private val SENSOR_WHEN_CHANGED = ProceedMode(
    "when_changed", "When changed", "Pause until the value comes within the range, or goes out of it.",
)

/** How long Immediately waits for the first reading before failing. */
private const val FIRST_READING_MILLIS = 5_000L

/** The same for the speed: GPS needs a while to find its satellites. */
private const val FIRST_SPEED_MILLIS = 60_000L

/** Fails unless the device has the sensor. */
internal fun SensorHost.require(kind: SensorKind) {
    if (!has(kind)) throw BlockFailure("No ${kind.label} sensor", "UnsupportedOperationException")
}

/** First reading of [readings], or a failure after a while. */
internal suspend fun <T> firstReading(kind: SensorKind, readings: Flow<T>): T =
    withTimeoutOrNull(if (kind == SensorKind.SPEED) FIRST_SPEED_MILLIS else FIRST_READING_MILLIS) { readings.first() }
        ?: throw BlockFailure("The ${kind.label} sensor didn't report", "TimeoutException")

/**
 * Live readings of [kind] for the block editor's "Current values": [empty] first (and when the
 * sensor is missing or not permitted) with a note why, then every reading.
 */
internal fun <T> SensorHost.live(
    kind: SensorKind,
    empty: List<CurrentValue>,
    read: (SensorReading) -> T?,
    show: (T) -> List<CurrentValue>,
): Flow<List<CurrentValue>> {
    fun noted(note: String) = empty.mapIndexed { i, v -> if (i == 0) v.copy(note = note) else v }
    if (!has(kind)) return flowOf(noted("This device has no ${kind.label} sensor. ${kind.instead}".trim()))
    return readings(kind).mapNotNull { read(it) }.map(show)
        .onStart { emit(noted("Waiting for the ${kind.label} sensor…")) }
        .catch { emit(noted(it.message ?: "The ${kind.label} sensor can't be read")) }
}

/**
 * Canvas text of a sensor check: "When ambient light" while it waits for changes (Automate,
 * video V11), else the block name.
 */
internal fun whenSummary(definition: BlockDefinition, block: Block): String {
    val proceed = block.proceed ?: definition.proceedModes.firstOrNull()?.id
    if (proceed != "when_changed") return definition.displayName
    val name = definition.displayName.removeSuffix("?")
    return "When " + name.replaceFirstChar { it.lowercase() }
}

private fun magnitude(v: FloatArray): Double = sqrt(v.take(3).sumOf { (it * it).toDouble() })

/**
 * Decision block for one sensor value in a range (Ambient light? and the like): Immediately
 * checks the current value, When changed (the default, as in Automate) waits until the value
 * enters or leaves the range (without a range: until it changes). The block editor shows the
 * live value under "Current values" and the sensor's power use.
 */
abstract class RangeSensorBlock(
    protected val sensors: SensorHost,
    private val sensor: SensorKind,
    private val unit: String,
    minLabel: String,
    maxLabel: String,
    outputLabel: String,
    /** A further argument (a number) the value depends on. */
    private val setting: ParamSpec? = null,
) : BlockDefinition {
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(SENSOR_WHEN_CHANGED, ProceedMode.IMMEDIATELY)
    override val params = listOfNotNull(
        ParamSpec("min", minLabel, ParamType.NUMBER, help = "$minLabel in $unit.", unit = unit),
        ParamSpec("max", maxLabel, ParamType.NUMBER, help = "$maxLabel in $unit.", unit = unit),
        setting,
    )
    override val outputs = listOf(OutputSpec("current", outputLabel, "Current value in $unit."))

    /** Label of the live value: "Current level" → "Level". */
    private val liveLabel = outputLabel.removePrefix("Current ").replaceFirstChar { it.uppercase() }

    /** Sensor values → the block's value; null skips the reading (e.g. heart rate 0 = no contact). */
    protected open fun value(values: FloatArray): Double? = values[0].toDouble()

    /** Like [value] with the number given for [setting]; null = not given. */
    protected open fun value(values: FloatArray, setting: Double?): Double? = value(values)

    override fun summary(block: Block) = whenSummary(this, block)

    override fun liveValues(block: Block) = sensors.live(
        sensor,
        listOf(CurrentValue(liveLabel, null, unit)),
        { reading -> value(reading.values, setting?.let { block.paramText(it.id)?.toDoubleOrNull() }) },
        { listOf(CurrentValue.number(liveLabel, it, unit)) },
    )

    override fun powerUsage() = sensors.power(sensor)

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("min", params[0].label)
        val max = ctx.number("max", params[1].label)
        fun inRange(v: Double) = (min == null || v >= min) && (max == null || v <= max)
        val given = setting?.let { ctx.number(it.id, it.label) }
        sensors.require(sensor)
        val values = sensors.readings(sensor).map { value(it.values, given) }.filter { it != null }.map { it!! }
        val current = if (ctx.proceed == SENSOR_WHEN_CHANGED.id) {
            ctx.waitFor {
                var start: Double? = null
                values.first { v ->
                    val first = start
                    when {
                        first == null -> { start = v; false }
                        min == null && max == null -> v != first
                        else -> inRange(v) != inRange(first)
                    }
                }
            }
        } else {
            ctx.waitFor { firstReading(sensor, values) }
        }
        ctx.setOutput("current", Value.of(current))
        return if (inRange(current)) Port.YES else Port.NO
    }
}

class AmbientLightBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.LIGHT, "lx", "Minimum level", "Maximum level", "Current level") {
    override val typeId = "sensor.ambient_light"
    override val displayName = "Ambient light?"
    override val description = "Checks the ambient light level in lux with the light sensor. Without a range only the " +
        "output is set. With When changed the fiber pauses until the level comes within the range, or goes out of it."
}

class AmbientTemperatureBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.TEMPERATURE, "°C", "Minimum temperature", "Maximum temperature", "Current temperature",
) {
    override val typeId = "sensor.ambient_temperature"
    override val displayName = "Ambient temperature?"
    override val description = "Checks the ambient (room) temperature in degrees Celsius. Few devices have this " +
        "sensor. With When changed the fiber pauses until the temperature comes within the range, or goes out of it."
}

class AtmosphericPressureBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.PRESSURE, "hPa", "Minimum pressure", "Maximum pressure", "Current pressure",
) {
    override val typeId = "sensor.atmospheric_pressure"
    override val displayName = "Atmospheric pressure?"
    override val description = "Checks the atmospheric pressure in hectopascal with the barometer. With When changed " +
        "the fiber pauses until the pressure comes within the range, or goes out of it."
}

class RelativeHumidityBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.HUMIDITY, "%", "Minimum level", "Maximum level", "Current level") {
    override val typeId = "sensor.relative_humidity"
    override val displayName = "Relative humidity?"
    override val description = "Checks the relative humidity of the air in percent. Few devices have this sensor. " +
        "With When changed the fiber pauses until the humidity comes within the range, or goes out of it."
}

class DeviceAccelerationBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.LINEAR_ACCELERATION, "m/s²", "Minimum acceleration", "Maximum acceleration", "Current acceleration",
) {
    override val typeId = "sensor.device_acceleration"
    override val displayName = "Device acceleration?"
    override val description = "Checks the acceleration of the device in m/s², without gravity. Too insensitive to " +
        "notice a car speeding up. With When changed the fiber pauses until the acceleration comes within the range, " +
        "or goes out of it."

    override fun value(values: FloatArray) = magnitude(values)
}

/** Speed?: speed over ground by GPS. FlowPilot's own block. */
class SpeedBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.SPEED, "km/h", "Minimum speed", "Maximum speed", "Current speed") {
    override val typeId = "sensor.speed"
    override val displayName = "Speed?"
    override val description = "Checks how fast the device moves over ground, in km/h by GPS, e.g. in a car or on a " +
        "bike. Needs a view of the sky; the first value may take up to a minute. With When changed the fiber pauses until the " +
        "speed comes within the range, or goes out of it; GPS stays on meanwhile and uses much battery."
    override val permissions = listOf(SensorPermissions.speed, SensorPermissions.backgroundLocation)

    override fun value(values: FloatArray) = values[0] * 3.6
}

/** Altitude?: height by the barometer. FlowPilot's own block. */
class AltitudeBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.PRESSURE, "m", "Minimum altitude", "Maximum altitude", "Current altitude",
    ParamSpec("seaLevel", "Sea-level pressure", ParamType.NUMBER, Value.Num(STANDARD_PRESSURE), unit = "hPa",
        help = "Present air pressure at sea level, as weather services give it. With the default of $STANDARD_PRESSURE hPa " +
            "the altitude is off by up to some hundred meters depending on the weather; differences, e.g. between floors, are right."),
) {
    override val typeId = "sensor.altitude"
    override val displayName = "Altitude?"
    override val description = "Checks the altitude above sea level in meters with the barometer. Fine enough to " +
        "notice a change of floor. With When changed the fiber pauses until the altitude comes within the range, or goes out of it."

    override fun value(values: FloatArray, setting: Double?): Double? {
        val sea = setting ?: STANDARD_PRESSURE
        if (sea <= 0) invalidArgument("Sea-level pressure", "must be positive")
        // international barometric formula, as SensorManager.getAltitude
        return 44_330.0 * (1.0 - (values[0] / sea).pow(1.0 / 5.255))
    }

    private companion object {
        const val STANDARD_PRESSURE = 1013.25
    }
}

/** Rotation speed?: how fast the device turns, by the gyroscope. FlowPilot's own block. */
class RotationSpeedBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.GYROSCOPE, "°/s", "Minimum rotation speed", "Maximum rotation speed", "Current rotation speed",
) {
    override val typeId = "sensor.rotation_speed"
    override val displayName = "Rotation speed?"
    override val description = "Checks how fast the device turns, in degrees per second around any axis, with the " +
        "gyroscope. With When changed the fiber pauses until the speed comes within the range, or goes out of it."

    override fun value(values: FloatArray) = Math.toDegrees(magnitude(values))
}

class MagneticFieldStrengthBlock(sensors: SensorHost) : RangeSensorBlock(
    sensors, SensorKind.MAGNETIC_FIELD, "µT", "Minimum field strength", "Maximum field strength", "Current field strength",
) {
    override val typeId = "sensor.magnetic_field_strength"
    override val displayName = "Magnetic field strength?"
    override val description = "Checks the strength of the magnetic field in microtesla; the earth's field is " +
        "25–65 µT, a magnet near the device raises it. With When changed the fiber pauses until the strength comes " +
        "within the range, or goes out of it."

    override fun value(values: FloatArray) = magnitude(values)
}

class ProximityBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.PROXIMITY, "cm", "Minimum distance", "Maximum distance", "Current distance") {
    override val typeId = "sensor.proximity"
    override val displayName = "Proximity?"
    override val description = "Checks the distance of an object to the screen in centimeter. Most proximity sensors " +
        "only report \"near\" (0) and \"far\" (their largest value). May not work with a \"virtual\" proximity sensor. " +
        "With When changed the fiber pauses until the distance comes within the range, or goes out of it."
}

class DeviceHingeAngleBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.HINGE_ANGLE, "°", "Minimum angle", "Maximum angle", "Current angle") {
    override val typeId = "sensor.hinge_angle"
    override val displayName = "Device hinge angle?"
    override val description = "Checks the angle between the two halves of a foldable device in degrees (Android 11+). " +
        "With When changed the fiber pauses until the angle comes within the range, or goes out of it."
}

class HeartRateBlock(sensors: SensorHost) :
    RangeSensorBlock(sensors, SensorKind.HEART_RATE, "bpm", "Minimum rate", "Maximum rate", "Current rate") {
    override val typeId = "sensor.heart_rate"
    override val displayName = "Heart rate?"
    override val description = "Checks the heart rate in beats per minute with a heart rate sensor (e.g. of a watch). " +
        "Needs the \"heart rate\" privilege. With When changed the fiber pauses until the rate comes within the " +
        "range, or goes out of it."
    override val permissions = listOf(SensorPermissions.heartRate)

    /** 0 means the sensor has no skin contact. */
    override fun value(values: FloatArray) = values[0].toDouble().takeIf { it > 0 }
}

/**
 * Orientation angles in degrees: azimuth −180…180 (compass heading, 0 = north, as Automate shows
 * it, video V11), pitch −90…90, roll −180…180.
 */
data class Orientation(val azimuth: Double, val pitch: Double, val roll: Double) {
    companion object {
        /**
         * From a rotation vector (x, y, z[, w]) as Android's SensorManager.getRotationMatrixFromVector
         * followed by getOrientation does.
         */
        fun fromRotationVector(v: FloatArray): Orientation {
            val x = v[0].toDouble()
            val y = v[1].toDouble()
            val z = v[2].toDouble()
            val w = if (v.size >= 4) v[3].toDouble() else sqrt((1 - x * x - y * y - z * z).coerceAtLeast(0.0))
            // rotation matrix entries (row-major 3×3) as getRotationMatrixFromVector builds them
            val r1 = 2 * x * y - 2 * z * w
            val r4 = 1 - 2 * x * x - 2 * z * z
            val r6 = 2 * x * z - 2 * y * w
            val r7 = 2 * y * z + 2 * x * w
            val r8 = 1 - 2 * x * x - 2 * y * y
            val azimuth = Math.toDegrees(atan2(r1, r4))
            val pitch = Math.toDegrees(asin((-r7).coerceIn(-1.0, 1.0)))
            val roll = Math.toDegrees(atan2(-r6, r8))
            return Orientation(azimuth, pitch, roll)
        }

        /** Smallest difference between two angles in degrees (0–180). */
        fun angleDiff(a: Double, b: Double): Double {
            val d = abs(a - b) % 360
            return if (d > 180) 360 - d else d
        }
    }
}

/** Device orientation?: checks the azimuth, pitch and roll of the device. */
class DeviceOrientationBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.device_orientation"
    override val displayName = "Device orientation?"
    override val description = "Checks the device orientation with the rotation sensor. Every angle that is set must " +
        "be within the tolerance; without any angle only the outputs are set. Azimuth is the compass heading −180…180° " +
        "(0 = north, 90 = east), pitch −90…90°, roll −180…180°. With When changed the fiber pauses until the device gets within the " +
        "orientation, or leaves it."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(
        ProceedMode("when_changed", "When changed", "Pause until the device gets within the orientation, or leaves it."),
        ProceedMode.IMMEDIATELY,
    )
    override val params = listOf(
        ParamSpec("azimuth", "Azimuth", ParamType.NUMBER, help = "Azimuth (yaw) in degrees, 0 = north.", unit = "°"),
        ParamSpec("pitch", "Pitch", ParamType.NUMBER, help = "Pitch in degrees.", unit = "°"),
        ParamSpec("roll", "Roll", ParamType.NUMBER, help = "Roll in degrees.", unit = "°"),
        ParamSpec("tolerance", "Tolerance", ParamType.NUMBER, Value.of(30), help = "Tolerance in degrees, default is 30°.", unit = "°"),
    )

    override fun summary(block: Block) = whenSummary(this, block)

    override fun liveValues(block: Block) = sensors.live(
        SensorKind.ROTATION_VECTOR,
        listOf(CurrentValue("Azimuth", null, "°"), CurrentValue("Pitch", null, "°"), CurrentValue("Roll", null, "°")),
        { Orientation.fromRotationVector(it.values) },
        { o ->
            listOf(
                CurrentValue.number("Azimuth", o.azimuth, "°"),
                CurrentValue.number("Pitch", o.pitch, "°"),
                CurrentValue.number("Roll", o.roll, "°"),
            )
        },
    )

    override fun powerUsage() = sensors.power(SensorKind.ROTATION_VECTOR)
    override val outputs = listOf(
        OutputSpec("azimuth", "Azimuth", "Current azimuth in degrees."),
        OutputSpec("pitch", "Pitch", "Current pitch in degrees."),
        OutputSpec("roll", "Roll", "Current roll in degrees."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val azimuth = ctx.number("azimuth", "Azimuth")
        val pitch = ctx.number("pitch", "Pitch")
        val roll = ctx.number("roll", "Roll")
        val tolerance = ctx.number("tolerance", "Tolerance") ?: 30.0
        if (tolerance < 0) invalidArgument("Tolerance", "must not be negative")
        fun matches(o: Orientation) =
            (azimuth == null || Orientation.angleDiff(o.azimuth, azimuth) <= tolerance) &&
                (pitch == null || Orientation.angleDiff(o.pitch, pitch) <= tolerance) &&
                (roll == null || Orientation.angleDiff(o.roll, roll) <= tolerance)
        sensors.require(SensorKind.ROTATION_VECTOR)
        val orientations = sensors.readings(SensorKind.ROTATION_VECTOR).map { Orientation.fromRotationVector(it.values) }
        val current = if (ctx.proceed == "when_changed") {
            ctx.waitFor {
                var initial: Boolean? = null
                orientations.first { o ->
                    val start = initial
                    if (start == null) { initial = matches(o); false } else matches(o) != start
                }
            }
        } else {
            ctx.waitFor { firstReading(SensorKind.ROTATION_VECTOR, orientations) }
        }
        ctx.setOutput("azimuth", Value.of(current.azimuth))
        ctx.setOutput("pitch", Value.of(current.pitch))
        ctx.setOutput("roll", Value.of(current.roll))
        return if (matches(current)) Port.YES else Port.NO
    }
}

private val WHEN_STEPS = ProceedMode("when_steps_taken", "When steps taken", "Pause until at least the minimum steps have been taken.")
private val WHEN_STANDSTILL = ProceedMode(
    "when_standstill", "When standstill", "Pause until standing still for the minimum standstill duration after the minimum steps.",
)

/** Pedometer: counts steps. */
class PedometerBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.pedometer"
    override val displayName = "Pedometer"
    override val description = "Counts the steps a person takes. Immediately gets the steps since the sensor's " +
        "\"hardware reset\" (usually a reboot; the count may restart at any time). When steps taken pauses until the " +
        "minimum steps have been taken; with 1 step a sensor without counter is used, which may be less accurate. " +
        "When standstill pauses until standing still for the minimum standstill duration after the minimum steps. " +
        "Needs the \"physical activity\" privilege."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_STEPS, WHEN_STANDSTILL)
    override val permissions = listOf(SensorPermissions.activity)
    override val params = listOf(
        ParamSpec("minSteps", "Minimum steps", ParamType.NUMBER, Value.of(1), help = "Minimum steps to be taken; ignored for Immediately, default 1."),
        ParamSpec(
            "standstill", "Minimum standstill duration", ParamType.DURATION, Value.of(5),
            help = "Time without a step counted as standstill, only for When standstill; default 5 seconds.",
        ),
    )
    override val outputs = listOf(
        OutputSpec("steps", "Steps taken", "Steps since the \"hardware reset\" for Immediately, else the steps taken during this block."),
        OutputSpec("lastStep", "Last step", "Unix time of the last step."),
    )

    override fun summary(block: Block) = block.paramText("minSteps")?.let { "Pedometer $it steps" } ?: displayName

    override fun liveValues(block: Block) = sensors.live(
        SensorKind.STEP_COUNTER,
        listOf(CurrentValue("Steps", null)),
        { it.values[0].toLong() },
        { listOf(CurrentValue("Steps", it.toString())) },
    )

    override fun powerUsage() = sensors.power(SensorKind.STEP_COUNTER)

    override suspend fun execute(ctx: BlockContext): Port {
        val minSteps = (ctx.number("minSteps", "Minimum steps") ?: 1.0).toLong()
        if (minSteps < 1) invalidArgument("Minimum steps", "must be at least 1")
        val standstill = ctx.number("standstill", "Minimum standstill duration") ?: 5.0
        if (standstill <= 0) invalidArgument("Minimum standstill duration", "must be positive")
        when (ctx.proceed) {
            WHEN_STEPS.id -> {
                val (steps, last) = ctx.waitFor {
                    if (minSteps == 1L) {
                        sensors.require(SensorKind.STEP_DETECTOR)
                        1L to sensors.readings(SensorKind.STEP_DETECTOR, 0).first().timeMillis
                    } else {
                        countSteps(minSteps)
                    }
                }
                ctx.setOutput("steps", Value.of(steps))
                ctx.setOutput("lastStep", Value.of(last / 1000.0))
            }
            WHEN_STANDSTILL.id -> {
                sensors.require(SensorKind.STEP_DETECTOR)
                val (steps, last) = ctx.waitFor {
                    var count = 0L
                    var last = 0L
                    val events = sensors.readings(SensorKind.STEP_DETECTOR, 0)
                    // steps until the minimum, then until a step-free period of the standstill duration
                    coroutineScope {
                        val channel = Channel<Long>(Channel.UNLIMITED)
                        val job = launch { events.collect { channel.send(it.timeMillis) } }
                        try {
                            while (true) {
                                val next = if (count < minSteps) channel.receive()
                                else withTimeoutOrNull((standstill * 1000).toLong()) { channel.receive() } ?: break
                                count++
                                last = next
                            }
                        } finally {
                            job.cancel()
                        }
                    }
                    count to last
                }
                ctx.setOutput("steps", Value.of(steps))
                ctx.setOutput("lastStep", Value.of(last / 1000.0))
            }
            else -> {
                sensors.require(SensorKind.STEP_COUNTER)
                val reading = ctx.waitFor { firstReading(SensorKind.STEP_COUNTER, sensors.readings(SensorKind.STEP_COUNTER, 0)) }
                ctx.setOutput("steps", Value.of(reading.values[0].toLong()))
                ctx.setOutput("lastStep", Value.of(reading.timeMillis / 1000.0))
            }
        }
        return Port.OK
    }

    /** Waits on the step counter until [minSteps] were added; returns the steps and the last step time. */
    private suspend fun countSteps(minSteps: Long): Pair<Long, Long> {
        sensors.require(SensorKind.STEP_COUNTER)
        var start: Long? = null
        val reading = sensors.readings(SensorKind.STEP_COUNTER, 0).first { r ->
            val count = r.values[0].toLong()
            val first = start
            if (first == null || count < first) { start = count; false } else count - first >= minSteps
        }
        return (reading.values[0].toLong() - start!!) to reading.timeMillis
    }
}

/** Significant device motion: waits until the device moves significantly after being stationary. */
class SignificantMotionBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.significant_motion"
    override val displayName = "Significant device motion"
    override val description = "Waits for a significant device motion after being stationary, e.g. walking or " +
        "riding. The sensor works while the device sleeps and wakes it; use Device keep awake directly after this " +
        "block to keep it awake."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.waitFor { sensors.significantMotion() }
        return Port.OK
    }
}

/** Motion gesture: waits until the recorded gesture is performed. */
class MotionGestureBlock(private val sensors: SensorHost) : BlockDefinition {
    override val typeId = "sensor.motion_gesture"
    override val displayName = "Motion gesture"
    override val description = "Waits for a device motion gesture: one of the ready-made Movements (shakes by direction, " +
        "twist, turning the device over …), or a gesture you recorded. Gestures need half a second without motion " +
        "between them to tell them apart. How a recorded gesture is performed is personal: the user of a shared flow " +
        "may have to record it again; the Movements work for everyone."
    override val category = BlockCategory.SENSOR
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("movements", "Movements", ParamType.CHOICES, section = ParamSection.OPTIONS,
            choices = Movement.entries.map { Choice(it.id, it.label) },
            help = "Ready-made movements to wait for, no recording needed; directions are for the device held in portrait. " +
                "Default is none: the recorded gesture."),
        ParamSpec("sensitivity", "Sensitivity", ParamType.CHOICE, Value.Text(MotionSensitivity.MEDIUM.id), section = ParamSection.OPTIONS,
            choices = MotionSensitivity.entries.map { Choice(it.id, it.label) }, help = "How gentle a shake or twist may be; for Movements only."),
        ParamSpec("gesture", "Record gesture", ParamType.GESTURE, section = ParamSection.OPTIONS, help = "Tap the button and perform the gesture. " +
            "Test shows how accurately you repeat it, until you close the block."),
        ParamSpec("accuracy", "Accuracy", ParamType.NUMBER, Value.Num(GestureMatcher.DEFAULT_ACCURACY.toDouble()), section = ParamSection.OPTIONS,
            help = "How closely a movement must resemble the recorded gesture, 1 to 100 %; for the recorded gesture only. " +
                "Lower recognises more, but also other movements. Default is ${GestureMatcher.DEFAULT_ACCURACY}."),
        ParamSpec("name", "Gesture name", ParamType.TEXT, section = ParamSection.OPTIONS, help = "Name of the gesture, shown in the block."),
    )
    override val outputs = listOf(OutputSpec("movement", "Movement", "Id of the performed movement, e.g. shake_sideways; null for a recorded gesture."))

    override fun summary(block: Block) = block.paramText("name")?.takeIf { it.isNotBlank() }?.let { "Gesture $it" } ?: displayName

    override fun powerUsage() = sensors.power(SensorKind.LINEAR_ACCELERATION)

    /** Waits for one of [wanted] with the accelerometer, and the gyroscope if there is one (twist). */
    private suspend fun awaitMovement(wanted: Set<Movement>, sensitivity: MotionSensitivity): Movement {
        sensors.require(SensorKind.ACCELEROMETER)
        val gyroscope = sensors.has(SensorKind.GYROSCOPE)
        if (!gyroscope && wanted == setOf(Movement.TWIST)) sensors.require(SensorKind.GYROSCOPE)
        val detector = MotionDetector(sensitivity)
        val acceleration = sensors.readings(SensorKind.ACCELEROMETER, MotionGesture.PERIOD_MICROS).map { false to it.values }
        val rotation = if (gyroscope) sensors.readings(SensorKind.GYROSCOPE, MotionGesture.PERIOD_MICROS).map { true to it.values } else emptyFlow()
        return merge(acceleration, rotation).mapNotNull { (turning, values) ->
            if (turning) {
                detector.rotation(values)
                null
            } else {
                detector.acceleration(values).firstOrNull { it in wanted }
            }
        }.first()
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.choiceIds("movements").mapTo(LinkedHashSet()) { Movement.of(it) ?: invalidArgument("Movements", "unknown '$it'") }
        if (wanted.isNotEmpty()) {
            val id = ctx.text("sensitivity")?.trim()?.ifEmpty { null } ?: MotionSensitivity.MEDIUM.id
            val sensitivity = MotionSensitivity.entries.firstOrNull { it.id == id } ?: invalidArgument("Sensitivity", "unknown '$id'")
            ctx.setOutput("movement", Value.Text(ctx.waitFor { awaitMovement(wanted, sensitivity) }.id))
            return Port.OK
        }
        val gesture = MotionGesture.decode(ctx.text("gesture")) ?: invalidArgument("Record gesture", "no gesture recorded, and no Movements chosen")
        val accuracy = ctx.number("accuracy", "Accuracy")?.toInt() ?: GestureMatcher.DEFAULT_ACCURACY
        if (accuracy !in 1..100) invalidArgument("Accuracy", "must be 1 to 100")
        ctx.setOutput("movement", Value.Null)
        sensors.require(SensorKind.LINEAR_ACCELERATION)
        ctx.waitFor {
            val segmenter = GestureSegmenter()
            sensors.readings(SensorKind.LINEAR_ACCELERATION, MotionGesture.PERIOD_MICROS).first { r ->
                val performed = segmenter.add(r.values)
                performed != null && GestureMatcher.matches(gesture, performed, accuracy)
            }
        }
        return Port.OK
    }
}

package app.flowpilot.blocks

import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.flow.Flow

/** Hardware sensors the Sensor blocks read. */
enum class SensorKind(val label: String, /** What helps on a device without the sensor. */ val instead: String = "") {
    LIGHT("light"),
    TEMPERATURE("ambient temperature", "Weather? gives the outdoor temperature, Battery properties that of the battery."),
    PRESSURE("pressure"),
    HUMIDITY("relative humidity", "Weather? gives the outdoor humidity."),
    /** Acceleration without gravity (m/s², x/y/z). */
    LINEAR_ACCELERATION("linear acceleration"),
    /** Acceleration including gravity (m/s², x/y/z). */
    ACCELEROMETER("accelerometer"),
    /** Rotation speed (rad/s, around x/y/z). */
    GYROSCOPE("gyroscope"),
    MAGNETIC_FIELD("magnetic field"),
    PROXIMITY("proximity"),
    HINGE_ANGLE("hinge angle"),
    HEART_RATE("heart rate"),
    /** Rotation vector (x, y, z[, w]) for the device orientation. */
    ROTATION_VECTOR("rotation vector"),
    /** Steps since the sensor's last reset (usually the reboot). */
    STEP_COUNTER("step counter"),
    /** One event per step. */
    STEP_DETECTOR("step detector"),
    /** Speed over ground (m/s) from GPS; no hardware sensor of its own. */
    SPEED("speed (GPS)"),
}

/** One sensor event: its values and the wall-clock time (ms) it happened. */
class SensorReading(val values: FloatArray, val timeMillis: Long)

/** Sensors, location speed and screen state for the Sensor blocks. */
interface SensorHost {
    fun has(kind: SensorKind): Boolean

    /**
     * Readings of [kind] while collected; the first arrives as soon as the sensor reports.
     * Fails with a BlockFailure if the sensor is missing or its privilege isn't granted.
     */
    fun readings(kind: SensorKind, periodMicros: Int = 200_000): Flow<SensorReading>

    /** Suspends until the significant motion sensor fires (it wakes the device). */
    suspend fun significantMotion()

    /** Speeds (m/s) from location updates; completes at once without the location privilege. */
    fun speeds(intervalMillis: Long): Flow<Float>

    /** True if the screen is on (device interactive). */
    fun screenOn(): Boolean

    /** Power the sensor draws while in use, in mA (Android's Sensor.getPower); null without the sensor. */
    fun power(kind: SensorKind): Double? = null
}

/** Permissions of the Sensor blocks; the app maps them to privileges. */
object SensorPermissions {
    const val ACTIVITY_RECOGNITION = "android.permission.ACTIVITY_RECOGNITION"
    /** Heart rate from Android 16 (targetSdk 36+); before, BODY_SENSORS. */
    const val READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
    const val BODY_SENSORS = "android.permission.BODY_SENSORS"
    const val FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"
    const val BACKGROUND_LOCATION = "android.permission.ACCESS_BACKGROUND_LOCATION"

    internal val activity = PermissionSpec(ACTIVITY_RECOGNITION, "physical activity")
    internal val heartRate = PermissionSpec(READ_HEART_RATE, "heart rate")
    internal val location = PermissionSpec(FINE_LOCATION, "location (optional, for the speed)")
    internal val speed = PermissionSpec(FINE_LOCATION, "location")
    internal val backgroundLocation = PermissionSpec(BACKGROUND_LOCATION, "location in the background (optional)")
}

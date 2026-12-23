package app.flowpilot.blocks.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.SensorHost
import app.flowpilot.blocks.SensorKind
import app.flowpilot.blocks.SensorPermissions
import app.flowpilot.blocks.SensorReading
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Sensors through SensorManager. Since Android 9 sensor events only reach apps in the
 * foreground; the engine's foreground service keeps that while flows run (RESEARCH §17.2).
 */
class AndroidSensorHost(private val context: Context) : SensorHost {
    private val manager = context.getSystemService(SensorManager::class.java)

    private fun sensor(kind: SensorKind): Sensor? {
        val type = when (kind) {
            SensorKind.LIGHT -> Sensor.TYPE_LIGHT
            SensorKind.TEMPERATURE -> Sensor.TYPE_AMBIENT_TEMPERATURE
            SensorKind.PRESSURE -> Sensor.TYPE_PRESSURE
            SensorKind.HUMIDITY -> Sensor.TYPE_RELATIVE_HUMIDITY
            SensorKind.LINEAR_ACCELERATION -> Sensor.TYPE_LINEAR_ACCELERATION
            SensorKind.ACCELEROMETER -> Sensor.TYPE_ACCELEROMETER
            SensorKind.GYROSCOPE -> Sensor.TYPE_GYROSCOPE
            SensorKind.MAGNETIC_FIELD -> Sensor.TYPE_MAGNETIC_FIELD
            SensorKind.PROXIMITY -> Sensor.TYPE_PROXIMITY
            SensorKind.HINGE_ANGLE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Sensor.TYPE_HINGE_ANGLE else return null
            SensorKind.HEART_RATE -> Sensor.TYPE_HEART_RATE
            SensorKind.ROTATION_VECTOR -> Sensor.TYPE_ROTATION_VECTOR
            SensorKind.STEP_COUNTER -> Sensor.TYPE_STEP_COUNTER
            SensorKind.STEP_DETECTOR -> Sensor.TYPE_STEP_DETECTOR
            SensorKind.SPEED -> return null
        }
        // getDefaultSensor misses sensors that a device only has as wake-up variant
        return manager?.getDefaultSensor(type) ?: manager?.getSensorList(type)?.firstOrNull()
    }

    override fun has(kind: SensorKind): Boolean =
        if (kind == SensorKind.SPEED) context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS) else sensor(kind) != null

    override fun power(kind: SensorKind): Double? = sensor(kind)?.power?.toDouble()

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun checkPrivilege(kind: SensorKind) {
        val (permission, name) = when (kind) {
            SensorKind.STEP_COUNTER, SensorKind.STEP_DETECTOR ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) SensorPermissions.ACTIVITY_RECOGNITION to "physical activity" else return
            SensorKind.HEART_RATE ->
                (if (Build.VERSION.SDK_INT >= 36) SensorPermissions.READ_HEART_RATE else SensorPermissions.BODY_SENSORS) to "heart rate"
            else -> return
        }
        if (!granted(permission)) throw BlockFailure("The \"$name\" privilege isn't granted", "SecurityException")
    }

    override fun readings(kind: SensorKind, periodMicros: Int): Flow<SensorReading> =
        if (kind == SensorKind.SPEED) gpsSpeeds() else hardwareReadings(kind, periodMicros)

    private fun gpsSpeeds(): Flow<SensorReading> = flow {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            throw BlockFailure("The \"location\" privilege isn't granted", "SecurityException")
        }
        if (context.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) != true) {
            throw BlockFailure("Location (GPS) is switched off")
        }
        emitAll(speeds(1_000).map { SensorReading(floatArrayOf(it), System.currentTimeMillis()) })
    }

    private fun hardwareReadings(kind: SensorKind, periodMicros: Int): Flow<SensorReading> = callbackFlow {
        val sensor = sensor(kind) ?: throw BlockFailure("No ${kind.label} sensor", "UnsupportedOperationException")
        checkPrivilege(kind)
        // event timestamps are elapsed realtime in ns; convert to wall-clock ms
        val offset = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                trySend(SensorReading(event.values.copyOf(), offset + event.timestamp / 1_000_000))
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (!manager.registerListener(listener, sensor, periodMicros)) {
            throw BlockFailure("The ${kind.label} sensor can't be used", "UnsupportedOperationException")
        }
        awaitClose { manager.unregisterListener(listener) }
    }

    override suspend fun significantMotion() {
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
            ?: throw BlockFailure("No significant motion sensor", "UnsupportedOperationException")
        suspendCancellableCoroutine { cont ->
            val listener = object : TriggerEventListener() {
                override fun onTrigger(event: TriggerEvent) {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            if (!manager.requestTriggerSensor(listener, sensor)) {
                cont.cancel(BlockFailure("The significant motion sensor can't be used", "UnsupportedOperationException"))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { manager.cancelTriggerSensor(listener, sensor) }
        }
    }

    override fun speeds(intervalMillis: Long): Flow<Float> {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) return emptyFlow()
        val locations = context.getSystemService(LocationManager::class.java) ?: return emptyFlow()
        if (!locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) return emptyFlow()
        return callbackFlow {
            val listener = LocationListener { location: Location -> if (location.hasSpeed()) trySend(location.speed) }
            try {
                // a recent fix gives a speed before the first update
                locations.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { last ->
                    val age = SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos
                    if (last.hasSpeed() && age < 120_000_000_000L) trySend(last.speed)
                }
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMillis, 0f, listener, Looper.getMainLooper())
            } catch (e: SecurityException) {
                close()
            }
            awaitClose { locations.removeUpdates(listener) }
        }
    }

    override fun screenOn(): Boolean = context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
}

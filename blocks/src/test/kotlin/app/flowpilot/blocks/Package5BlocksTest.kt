package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.engine.MotionGesture
import app.flowpilot.model.Block
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Package 5 "Sensor" (RESEARCH §17). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package5BlocksTest {
    private val fakes = Fakes()
    private val sensors = fakes.sensors

    /** Flow: [b] (block 2), then log [message] (block 3); NO logs "no: [message]". */
    private fun single(b: Block, message: String = "{v}"): app.flowpilot.model.Flow {
        val exits = b.exits.keys.associateWith { port -> if (port == Port.NO) 4 else 3 }
        return testFlow(begin(1, 2), b.copy(exits = exits), log(3, message), log(4, "no: $message"))
    }

    /** A sensor check; without [proceed] it checks Immediately (the blocks' default is When changed). */
    private fun decision(type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = mapOf("current" to "v"), proceed: String? = null) =
        block(
            2, type, Port.YES to 0, Port.NO to 0, params = params.toMap(), outputs = outputs,
            proceed = proceed ?: "immediately".takeIf { type != "sensor.user_asleep" },
        )

    private fun action(type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap(), proceed: String? = null) =
        block(2, type, Port.OK to 0, params = params.toMap(), outputs = outputs, proceed = proceed)

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        return engine
    }

    @Test
    fun `registry has the sensor blocks with Automate names and three of its own`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        assertEquals(
            listOf(
                "Altitude?", "Ambient light?", "Ambient temperature?", "Atmospheric pressure?", "Device acceleration?", "Device hinge angle?",
                "Device orientation?", "Heart rate?", "Magnetic field strength?", "Motion gesture", "Pedometer",
                "Physical activity", "Proximity?", "Relative humidity?", "Rotation speed?", "Significant device motion", "Speed?", "User asleep?",
            ),
            registry.byCategory()[BlockCategory.SENSOR]!!.map { it.displayName },
        )
    }

    @Test
    fun `ambient light checks the current level immediately`() = runTest {
        sensors.emit(SensorKind.LIGHT, 120f)
        val engine = run(single(decision("sensor.ambient_light", "min" to fixed(100))))
        advanceUntilIdle()
        assertEquals(listOf("120"), engine.appended())
        val below = run(single(decision("sensor.ambient_light", "min" to fixed(10), "max" to fixed(50))))
        advanceUntilIdle()
        assertEquals(listOf("no: 120"), below.appended())
    }

    @Test
    fun `range sensor with When changed waits until the value enters the range`() = runTest {
        sensors.emit(SensorKind.PRESSURE, 990f)
        val engine = run(single(decision("sensor.atmospheric_pressure", "min" to fixed(1000), proceed = "when_changed")))
        sensors.emit(SensorKind.PRESSURE, 995f)
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        sensors.emit(SensorKind.PRESSURE, 1013f)
        advanceUntilIdle()
        assertEquals(listOf("1013"), engine.appended())
        assertEquals(0, sensors.listening(SensorKind.PRESSURE))
    }

    @Test
    fun `When changed without a range waits for any change`() = runTest {
        sensors.emit(SensorKind.HUMIDITY, 40f)
        val engine = run(single(decision("sensor.relative_humidity", proceed = "when_changed")))
        sensors.emit(SensorKind.HUMIDITY, 40f)
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        sensors.emit(SensorKind.HUMIDITY, 42f)
        advanceUntilIdle()
        assertEquals(listOf("42"), engine.appended())
    }

    @Test
    fun `vector sensors use the strength and heart rate skips missing contact`() = runTest {
        sensors.emit(SensorKind.MAGNETIC_FIELD, 30f, 40f, 0f)
        val magnetic = run(single(decision("sensor.magnetic_field_strength", "max" to fixed(65))))
        advanceUntilIdle()
        assertEquals(listOf("50"), magnetic.appended())

        sensors.emit(SensorKind.HEART_RATE, 0f)
        val heart = run(single(decision("sensor.heart_rate", "min" to fixed(100))))
        runCurrent()
        assertTrue(heart.appended().isEmpty())
        sensors.emit(SensorKind.HEART_RATE, 72f)
        advanceUntilIdle()
        assertEquals(listOf("no: 72"), heart.appended())
    }

    @Test
    fun `missing sensor and silent sensor fail`() = runTest {
        sensors.available -= SensorKind.TEMPERATURE
        val missing = run(single(decision("sensor.ambient_temperature")))
        advanceUntilIdle()
        assertTrue(failures(missing).any { "No ambient temperature sensor" in it }, failures(missing).toString())

        val silent = run(single(decision("sensor.proximity")))
        advanceTimeBy(4_000)
        assertTrue(failures(silent).isEmpty())
        advanceUntilIdle()
        assertTrue(failures(silent).any { "proximity sensor didn't report" in it }, failures(silent).toString())
    }

    @Test
    fun `orientation from the rotation vector`() {
        val flat = Orientation.fromRotationVector(floatArrayOf(0f, 0f, 0f, 1f))
        assertEquals(0.0, flat.azimuth, 1e-6)
        assertEquals(0.0, flat.pitch, 1e-6)
        assertEquals(0.0, flat.roll, 1e-6)
        // 90° around z (counter-clockwise seen from above): the top points west
        val s = sqrt(0.5).toFloat()
        assertEquals(-90.0, Orientation.fromRotationVector(floatArrayOf(0f, 0f, s, s)).azimuth, 1e-4)
        // 30° around x: the top edge up gives a negative pitch, as getOrientation does
        val h = (PI / 12)
        val tilted = Orientation.fromRotationVector(floatArrayOf(sin(h).toFloat(), 0f, 0f))
        assertEquals(-30.0, tilted.pitch, 1e-3)
        assertEquals(0.0, tilted.roll, 1e-3)
        assertEquals(10.0, Orientation.angleDiff(355.0, 5.0), 1e-9)
        assertEquals(180.0, Orientation.angleDiff(-90.0, 90.0), 1e-9)
    }

    @Test
    fun `device orientation compares angles within the tolerance around north`() = runTest {
        // 10° around z (azimuth −10°, as Automate shows it)
        val half = Math.toRadians(5.0)
        sensors.emit(SensorKind.ROTATION_VECTOR, 0f, 0f, sin(half).toFloat(), kotlin.math.cos(half).toFloat())
        val outputs = mapOf("azimuth" to "a", "pitch" to "p")
        val near = run(single(decision("sensor.device_orientation", "azimuth" to fixed(10), outputs = outputs), "{round(a)} {abs(round(p))}"))
        advanceUntilIdle()
        assertEquals(listOf("-10 0"), near.appended())
        val strict = run(single(decision("sensor.device_orientation", "azimuth" to fixed(10), "tolerance" to fixed(15), outputs = outputs), "{round(a)}"))
        advanceUntilIdle()
        assertEquals(listOf("no: -10"), strict.appended())
    }

    @Test
    fun `pedometer reads the counter and awaits steps`() = runTest {
        sensors.emit(SensorKind.STEP_COUNTER, 1234f)
        val outputs = mapOf("steps" to "s", "lastStep" to "t")
        val now = run(single(action("sensor.pedometer", outputs = outputs), "{s}"))
        advanceUntilIdle()
        assertEquals(listOf("1234"), now.appended())

        val taken = run(single(action("sensor.pedometer", "minSteps" to fixed(3), outputs = outputs, proceed = "when_steps_taken"), "{s} {t}"))
        sensors.emit(SensorKind.STEP_COUNTER, 1235f)
        sensors.emit(SensorKind.STEP_COUNTER, 1236f)
        runCurrent()
        assertTrue(taken.appended().isEmpty())
        sensors.time += 5_000
        sensors.emit(SensorKind.STEP_COUNTER, 1238f)
        advanceUntilIdle()
        assertEquals(listOf("4 ${sensors.time / 1000}"), taken.appended())

        val one = run(single(action("sensor.pedometer", outputs = outputs, proceed = "when_steps_taken"), "{s}"))
        sensors.emit(SensorKind.STEP_DETECTOR, 1f)
        advanceUntilIdle()
        assertEquals(listOf("1"), one.appended())
    }

    @Test
    fun `pedometer When standstill waits for a pause after the minimum steps`() = runTest {
        val engine = run(
            single(action("sensor.pedometer", "minSteps" to fixed(2), "standstill" to fixed(3), outputs = mapOf("steps" to "s"), proceed = "when_standstill"), "{s}"),
        )
        repeat(3) {
            advanceTimeBy(2_000)
            sensors.emit(SensorKind.STEP_DETECTOR, 1f)
            runCurrent()
        }
        advanceTimeBy(2_900)
        assertTrue(engine.appended().isEmpty())
        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf("3"), engine.appended())
    }

    @Test
    fun `significant device motion waits for the trigger`() = runTest {
        val engine = run(single(action("sensor.significant_motion"), "moved"))
        assertTrue(sensors.motionWaiting)
        sensors.move()
        advanceUntilIdle()
        assertEquals(listOf("moved"), engine.appended())
    }

    /** A shake along [axis] followed by half a second of calm. */
    private fun shake(axis: Int, samples: Int = 40): List<FloatArray> = List(samples) { i ->
        FloatArray(3).also { it[axis] = 8f * sin(4 * PI * i / samples).toFloat() + if (i == 0) 8f else 0f }
    } + List(30) { floatArrayOf(0.02f, 0.01f, 0f) }

    @Test
    fun `motion gesture waits for the recorded gesture`() = runTest {
        val recorded = MotionGesture(shake(0).take(40)).encode()
        val engine = run(single(action("sensor.motion_gesture", "gesture" to fixed(recorded), "name" to fixed("Shake")), "shaken"))
        shake(2).forEach { sensors.emit(SensorKind.LINEAR_ACCELERATION, *it) }
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        shake(0, samples = 36).forEach { sensors.emit(SensorKind.LINEAR_ACCELERATION, *it) }
        advanceUntilIdle()
        assertEquals(listOf("shaken"), engine.appended())

        val none = run(single(action("sensor.motion_gesture"), "x"))
        advanceUntilIdle()
        assertTrue(failures(none).any { "Record gesture" in it }, failures(none).toString())
    }

    @Test
    fun `motion gesture accuracy decides what counts`() = runTest {
        val recorded = MotionGesture(shake(0).take(40)).encode()
        fun flow(accuracy: Int) =
            single(action("sensor.motion_gesture", "gesture" to fixed(recorded), "accuracy" to fixed(accuracy)), "shaken")
        // 95: storing a recording rounds it, so even the same movement stays just below 100
        val strict = run(flow(95))
        shake(0, samples = 32).forEach { sensors.emit(SensorKind.LINEAR_ACCELERATION, *it) }
        runCurrent()
        assertTrue(strict.appended().isEmpty())
        shake(0).forEach { sensors.emit(SensorKind.LINEAR_ACCELERATION, *it) }
        advanceUntilIdle()
        assertEquals(listOf("shaken"), strict.appended())

        val wrong = run(flow(0))
        advanceUntilIdle()
        assertTrue(failures(wrong).any { "1 to 100" in it }, failures(wrong).toString())
    }

    @Test
    fun `speed, altitude and rotation speed convert the readings`() = runTest {
        sensors.emit(SensorKind.SPEED, 25f)
        val speed = run(single(decision("sensor.speed", "min" to fixed(80), "max" to fixed(100))))
        sensors.emit(SensorKind.PRESSURE, 1000f)
        val high = run(single(decision("sensor.altitude", "min" to fixed(110), "max" to fixed(112))))
        val sea = run(single(decision("sensor.altitude", "seaLevel" to fixed(1000), "min" to fixed(1))))
        val turning = run(single(decision("sensor.rotation_speed", "min" to fixed(179), "max" to fixed(181))))
        sensors.emit(SensorKind.GYROSCOPE, 0f, Math.PI.toFloat(), 0f)
        advanceUntilIdle()
        assertEquals(listOf("90"), speed.appended())
        assertTrue(high.appended().single().startsWith("110."), high.appended().toString())
        assertEquals(listOf("no: 0"), sea.appended())
        assertTrue(turning.appended().single().startsWith("180"), turning.appended().toString())
    }

    @Test
    fun `a missing sensor names the alternative`() = runTest {
        sensors.available -= SensorKind.TEMPERATURE
        val note = AmbientTemperatureBlock(sensors).liveValues(Block(2, "sensor.ambient_temperature")).toList().single().single().note
        assertTrue("Weather?" in note, note)
    }

    @Test
    fun `activity detector rules`() {
        fun best(cadence: Double = 0.0, vibration: Double = 0.0, tilt: Double = 0.0, speed: Double? = null) =
            ActivityDetector.detect(ActivityFeatures(cadence, vibration, tilt, speed)).first().first
        assertEquals(ActivityType.RUNNING, best(cadence = 160.0))
        assertEquals(ActivityType.WALKING, best(cadence = 100.0, vibration = 3.0))
        assertEquals(ActivityType.IN_VEHICLE, best(vibration = 0.5, speed = 15.0))
        assertEquals(ActivityType.ON_BICYCLE, best(vibration = 1.0, speed = 4.0))
        assertEquals(ActivityType.STILL, best(vibration = 0.05))
        assertEquals(ActivityType.UNKNOWN, best(vibration = 4.0))
        assertTrue(ActivityDetector.detect(ActivityFeatures(0.0, 0.05, 60.0, null)).any { it.first == ActivityType.TILTING })
        // peaks every half second at 20 Hz: 8 steps in 4 s
        val strengths = List(80) { i -> 9.81 + if (i % 10 == 0) 3.0 else 0.0 }
        assertEquals(8, ActivityDetector.estimateSteps(strengths, 20))
        assertEquals(90.0, ActivityDetector.tilt(List(4) { floatArrayOf(0f, 0f, 9.8f) } + List(4) { floatArrayOf(9.8f, 0f, 0f) }), 1e-6)
    }

    @Test
    fun `physical activity waits until walking is detected`() = runTest {
        val walking = ParamValue.Fixed(JsonArray(listOf(JsonPrimitive("walking"))))
        val engine = run(
            single(
                action("sensor.physical_activity", "activities" to walking, "interval" to fixed(10), outputs = mapOf("activity" to "a", "confidence" to "c")),
                "{a} {c}",
            ),
        )
        // first window: lying still
        repeat(160) { sensors.emit(SensorKind.ACCELEROMETER, 0f, 0f, 9.81f) }
        advanceTimeBy(10_500)
        assertTrue(engine.appended().isEmpty())
        // second window: 12 steps in 8 s = 90 steps/min
        repeat(12) {
            sensors.emit(SensorKind.STEP_DETECTOR, 1f)
            advanceTimeBy(600)
        }
        advanceUntilIdle()
        assertEquals(listOf("128 75"), engine.appended())
    }

    @Test
    fun `user asleep estimates from night, darkness and stillness`() = runTest {
        assertEquals(0, SleepEstimator.lightPercent(0.0))
        assertEquals(100, SleepEstimator.lightPercent(20_000.0))
        assertEquals(95, SleepEstimator.confidence(hour = 2, screenOn = false, light = 0, motion = 0))
        assertEquals(5, SleepEstimator.confidence(hour = 2, screenOn = true, light = 0, motion = 0))
        assertEquals(0, SleepEstimator.confidence(hour = 14, screenOn = false, light = 80, motion = 50))

        sensors.emit(SensorKind.LIGHT, 0f)
        val engine = run(
            single(
                decision("sensor.user_asleep", "min" to fixed(50), outputs = mapOf("confidence" to "c", "light" to "l", "motion" to "m")),
                "{c} {l} {m}",
            ),
        )
        advanceTimeBy(500_000)
        assertTrue(engine.appended().isEmpty())
        advanceUntilIdle()
        // 20:10 UTC: evening (15) + dark (20) + still (15)
        assertEquals(listOf("50 0 0"), engine.appended())
    }

    @Test
    fun `sensor checks wait for changes by default and say so on the canvas`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        for (type in listOf("sensor.ambient_light", "sensor.atmospheric_pressure", "sensor.device_orientation")) {
            assertEquals("when_changed", registry[type]!!.proceedModes.first().id, type)
        }
        val light = registry["sensor.ambient_light"]!!
        assertEquals("When ambient light", light.summary(Block(2, "sensor.ambient_light")))
        assertEquals("Ambient light?", light.summary(Block(2, "sensor.ambient_light", proceed = "immediately")))
        assertEquals("When device orientation", registry["sensor.device_orientation"]!!.summary(Block(2, "sensor.device_orientation")))
        assertEquals("lx", light.params.first().unit)
    }

    @Test
    fun `the editor gets live values and the power use`() = runTest {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        val light = registry["sensor.ambient_light"]!!
        sensors.powers[SensorKind.LIGHT] = 0.001
        assertEquals(0.001, light.powerUsage())
        sensors.emit(SensorKind.LIGHT, 599f)
        val values = light.liveValues(Block(2, "sensor.ambient_light"))!!.take(2).toList()
        assertEquals(listOf(CurrentValue("Level", null, "lx", "Waiting for the light sensor…")), values[0])
        assertEquals(listOf(CurrentValue("Level", "599.00", "lx")), values[1])

        sensors.available -= SensorKind.PRESSURE
        val pressure = registry["sensor.atmospheric_pressure"]!!
        assertEquals(null, pressure.powerUsage())
        assertEquals(
            listOf(listOf(CurrentValue("Pressure", null, "hPa", "This device has no pressure sensor."))),
            pressure.liveValues(Block(2, "sensor.atmospheric_pressure"))!!.toList(),
        )

        val half = Math.toRadians(5.0)
        sensors.emit(SensorKind.ROTATION_VECTOR, 0f, 0f, sin(half).toFloat(), kotlin.math.cos(half).toFloat())
        val orientation = registry["sensor.device_orientation"]!!.liveValues(Block(2, "sensor.device_orientation"))!!.take(2).toList().last()
        assertEquals(listOf("Azimuth" to "-10.00", "Pitch" to "0.00", "Roll" to "0.00"), orientation.map { it.label to it.value!!.replace("-0.00", "0.00") })
    }
}

package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Location category (RESEARCH §25). */
@OptIn(ExperimentalCoroutinesApi::class)
class LocationBlocksTest {
    private val fakes = Fakes()
    private val location get() = fakes.location

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue>, outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs, proceed = proceed), log(3, message))

    private fun decision(
        type: String,
        params: Map<String, ParamValue> = emptyMap(),
        outputs: Map<String, String> = emptyMap(),
        proceed: String? = null,
        message: String = "{v}",
    ) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes $message"),
        log(4, "no $message"),
    )

    private val berlin = mapOf("latitude" to fixed(52.52), "longitude" to fixed(13.405))

    @Test
    fun `registry has the Location blocks with Automate names`() {
        val blocks = AndroidBlocks.location(fakes.hosts, location, fakes.apps, fakes.shells)
        assertEquals(10, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.LOCATION })
        assertEquals(
            setOf(
                "Geocoding?", "Geocoding reverse?", "Location at?", "Location get", "Location mock", "Location pick?",
                "Location provider enabled?", "Location provider set state", "Location show", "Weather?",
            ),
            blocks.map { it.displayName }.toSet(),
        )
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
    }

    @Test
    fun `distance uses the haversine formula`() {
        // Berlin → Paris is about 878 km
        val d = Geo.distance(52.5200, 13.4050, 48.8566, 2.3522)
        assertTrue(d in 875_000.0..881_000.0, "$d")
        assertEquals(0.0, Geo.distance(1.0, 2.0, 1.0, 2.0))
        assertThrows<BlockFailure> { Geo.checkLatitude("Latitude", 91.0) }
        assertThrows<BlockFailure> { Geo.checkLongitude("Longitude", -181.0) }
    }

    @Test
    fun `Location get assigns the known fix immediately`() = runTest {
        location.known = location.fix(52.52, 13.405, ageMillis = 5_000)
        val flow = action(
            "location.location_get", emptyMap(),
            mapOf("latitude" to "a", "longitude" to "o", "altitude" to "h", "accuracy" to "c", "flags" to "f",
                "timestamp" to "t", "provider" to "p", "speed" to "s"),
            message = "{a} {o} {h} {c} {f} {t} {p} {s}",
        )
        assertEquals(listOf("52.52 13.405 35 12 0 1796846395 fused "), run(flow).appended())

        location.known = null
        val none = run(flow)
        assertEquals(listOf("No known location fix", "       "), none.appended())
        assertTrue(location.requests.isEmpty())
    }

    @Test
    fun `Location get maybe immediately waits for a fresh fix when the known one is too old`() = runTest {
        location.known = location.fix(1.0, 2.0, ageMillis = 120_000)
        val young = action("location.location_get", mapOf("maxAge" to fixed(300)), mapOf("latitude" to "a"),
            proceed = "maybe_immediately", message = "{a}")
        assertEquals(listOf("1"), run(young).appended())

        val old = action("location.location_get", mapOf("maxAge" to fixed(60)), mapOf("latitude" to "a"),
            proceed = "maybe_immediately", message = "{a}")
        val engine = engineWith(fakes)
        engine.start(old)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        location.fixes.tryEmit(location.fix(3.0, 4.0))
        runCurrent()
        assertEquals(listOf("3"), engine.appended())
        assertEquals(LocationProvider.BALANCED, location.requests.single().first)
    }

    @Test
    fun `Location get when changed waits for the minimum distance`() = runTest {
        location.known = location.fix(52.52, 13.405)
        val flow = action("location.location_get", mapOf("minDistance" to fixed(500), "provider" to fixed("gps")),
            mapOf("latitude" to "a"), proceed = "when_changed", message = "{a}")
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        location.fixes.tryEmit(location.fix(52.521, 13.405)) // ~111 m
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        location.fixes.tryEmit(location.fix(52.53, 13.405)) // ~1.1 km
        runCurrent()
        assertEquals(listOf("52.53"), engine.appended())
        assertEquals(LocationProvider.GPS, location.requests.single().first)
        assertEquals(250f, location.requests.single().third)
    }

    @Test
    fun `Location get fails for an unknown provider`() = runTest {
        val engine = run(action("location.location_get", mapOf("provider" to fixed("satellite"))))
        assertTrue(failures(engine).single().contains("unknown provider"))
    }

    @Test
    fun `Location at checks the radius immediately`() = runTest {
        location.known = location.fix(52.5205, 13.405) // ~55 m away
        assertEquals(listOf("yes "), run(decision("location.location_at", berlin)).appended())
        val small = run(decision("location.location_at", berlin + ("radius" to fixed(20))))
        assertEquals(listOf("no "), small.appended())
    }

    @Test
    fun `Location at waits for a fresh fix when the known one is old`() = runTest {
        location.known = location.fix(52.52, 13.405, ageMillis = 3_600_000)
        val engine = engineWith(fakes)
        engine.start(decision("location.location_at", berlin))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        location.fixes.tryEmit(location.fix(10.0, 10.0))
        runCurrent()
        assertEquals(listOf("no "), engine.appended())
    }

    @Test
    fun `Location at when changed proceeds on entering`() = runTest {
        location.known = location.fix(52.6, 13.405) // ~9 km away
        val engine = engineWith(fakes)
        engine.start(decision("location.location_at", berlin + ("responsiveness" to fixed(10)), proceed = "when_changed"))
        runCurrent()
        location.fixes.tryEmit(location.fix(52.55, 13.405))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        location.fixes.tryEmit(location.fix(52.5201, 13.405))
        runCurrent()
        assertEquals(listOf("yes "), engine.appended())
        assertEquals(Triple(LocationProvider.BALANCED, 10_000L, 50f), location.requests.single())
    }

    @Test
    fun `Location at fails without coordinate`() = runTest {
        val engine = run(decision("location.location_at", mapOf("latitude" to fixed(100))))
        assertTrue(failures(engine).single().contains("Latitude"))
    }

    @Test
    fun `Location mock reports the fix unless the provider is off`() = runTest {
        val flow = action("location.location_mock", berlin + ("provider" to fixed("network")))
        assertEquals(listOf("done"), run(flow).appended())
        assertEquals(Triple(LocationProvider.NETWORK, 52.52, 13.405), location.mocked.single())
        location.enabled = false
        assertEquals(listOf("Location provider Network is disabled; nothing mocked", "done"), run(flow).appended())
        assertEquals(1, location.mocked.size)
        val balanced = run(action("location.location_mock", berlin + ("provider" to fixed("balanced"))))
        assertTrue(failures(balanced).single().contains("unknown provider"))
    }

    @Test
    fun `Location provider enabled waits for a switch`() = runTest {
        assertEquals(listOf("yes "), run(decision("location.location_provider_enabled")).appended())
        val engine = engineWith(fakes)
        engine.start(decision("location.location_provider_enabled", proceed = "when_changed"))
        runCurrent()
        location.switches.tryEmit(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        location.enabled = false
        location.switches.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("no "), engine.appended())
    }

    @Test
    fun `Location provider set state uses the location command`() = runTest {
        location.enabled = true
        fakes.privileged.onExec = { command ->
            if (command.take(3) == listOf("cmd", "location", "set-location-enabled")) location.enabled = command[3] == "true"
        }
        val flow = action("location.location_provider_set_state", mapOf("state" to fixed(false)))
        assertEquals(listOf("done"), run(flow).appended())
        assertEquals(false, location.enabled)
        assertEquals(listOf("cmd", "location", "set-location-enabled", "false"), fakes.privileged.commands.last().first)

        assertEquals(
            listOf(listOf("settings", "put", "secure", "location_providers_allowed", "+gps")),
            LocationCommands.candidates(true, LocationProvider.GPS, 26),
        )
        assertEquals(listOf("settings", "put", "secure", "location_mode", "0"),
            LocationCommands.candidates(false, LocationProvider.GPS, 29).single())
    }

    @Test
    fun `Location provider set state needs the privileged service`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val engine = run(action("location.location_provider_set_state", mapOf("state" to fixed(false))))
        assertTrue(failures(engine).single().contains("Privileged service not running: start it"))
    }

    @Test
    fun `Location show builds geo URIs`() = runTest {
        val flow = action("location.location_show", berlin + mapOf("zoom" to fixed(14), "label" to fixed("Café & Co")))
        assertEquals(listOf("done"), run(flow).appended())
        assertTrue(fakes.apps.started.single().contains("geo:52.520000,13.405000?z=14&q=52.520000,13.405000(Caf%C3%A9%20%26%20Co)"),
            fakes.apps.started.single())
        val named = action("location.location_show", mapOf("name" to fixed("Alexanderplatz, Berlin")))
        assertEquals(listOf("done"), run(named).appended())
        assertTrue(fakes.apps.started.last().contains("geo:0,0?q=Alexanderplatz%2C%20Berlin"), fakes.apps.started.last())
        val empty = run(action("location.location_show", emptyMap()))
        assertTrue(failures(empty).single().contains("location name"))
    }

    @Test
    fun `Location pick assigns the picked location`() = runTest {
        fakes.dialogs.answers += DialogResult.Location(48.1, 11.5, 300.0)
        val flow = decision(
            "location.location_pick",
            berlin + mapOf("radiusSelection" to fixed(true), "radius" to fixed(400)),
            mapOf("latitude" to "v", "longitude" to "o", "radius" to "r"),
            message = "{v} {o} {r}",
        )
        assertEquals(listOf("yes 48.1 11.5 300"), run(flow).appended())
        assertEquals(DialogRequest.LocationPick(null, 52.52 to 13.405, true, 400.0), fakes.dialogs.requests.single())
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no   "), run(flow).appended())
    }

    @Test
    fun `Geocoding decodes names and addresses`() = runTest {
        location.places = mapOf("Brandenburger Tor" to (52.5163 to 13.3777))
        val forward = decision("location.geocoding", mapOf("name" to fixed("Brandenburger Tor"), "language" to fixed("de-DE")),
            mapOf("latitude" to "v", "longitude" to "o"), message = "{v},{o}")
        assertEquals(listOf("yes 52.5163,13.3777"), run(forward).appended())
        assertEquals("de-DE", location.lastLanguage)
        val unknown = decision("location.geocoding", mapOf("name" to fixed("Nowhere")), mapOf("latitude" to "v"))
        assertEquals(listOf("no "), run(unknown).appended())

        location.addresses = mapOf(
            (52.52 to 13.405) to GeoAddress(
                listOf("Rathausstraße 1", "10178 Berlin", "Germany"),
                thoroughfare = "Rathausstraße", subThoroughfare = "1", locality = "Berlin", postalCode = "10178",
                countryName = "Germany", countryCode = "DE",
            ),
        )
        val reverse = decision("location.geocoding_reverse", berlin,
            mapOf("locationName" to "v", "addressLines" to "l", "countryCode" to "c", "featureName" to "f"),
            message = "{v}|{l[2]}|{c}|{f}")
        assertEquals(listOf("yes Rathausstraße 1, 10178 Berlin, Germany|Germany|DE|"), run(reverse).appended())

        location.geocoder = false
        val missing = run(reverse)
        assertTrue(failures(missing).single().contains("No geocoder"))
    }

    @Test
    fun `weather window is the current hour or the forecast period`() {
        val now = 1_796_846_400L + 1_234 // 2026-12-10 20:20:34 UTC
        val hour = now - now % 3600
        assertEquals(hour until hour + 3600, OpenMeteo.window(now, null, null))
        assertEquals(hour until hour + 3600, OpenMeteo.window(now, 7_000.0, 86_400.0))
        val day = OpenMeteo.window(now, 86_400.0, 6 * 3600.0)!!
        assertEquals(hour + 86_400, day.first)
        assertEquals(hour + 86_400 + 6 * 3600 - 1, day.last)
        assertNull(OpenMeteo.window(now, 17 * 86_400.0, null))
        val url = OpenMeteo.url(52.52, 13.405, day, now)
        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=52.52000&longitude=13.40500&hourly="), url)
        // today, tomorrow and the day after (the period ends at 02:00 two days ahead)
        assertTrue(url.endsWith("&forecast_days=3"), url)
    }

    @Test
    fun `weather averages the hours of the period`() {
        val body = """
            {"latitude":52.52,"longitude":13.41,"hourly":{
              "time":[1000800,1004400,1008000],
              "temperature_2m":[1.0,3.0,99.0],
              "relative_humidity_2m":[80,90,0],
              "surface_pressure":[1000.0,1002.0,0],
              "cloud_cover":[100,50,0],
              "wind_speed_10m":[2.0,4.0,0],
              "wind_direction_10m":[350,10,180],
              "rain":[0.5,1.5,0],
              "showers":[0.0,1.0,0],
              "snowfall":[0.7,0.0,0]}}
        """.trimIndent()
        val report = OpenMeteo.parse(body, 1_000_800L until 1_008_000L)!!
        assertEquals(2.0, report.temperature)
        assertEquals(85.0, report.humidity)
        assertEquals(1001.0, report.pressure)
        assertEquals(75.0, report.cloudiness)
        assertEquals(3.0, report.windSpeed)
        assertTrue(report.windDirection!! < 0.001 || report.windDirection!! > 359.999, "${report.windDirection}")
        assertEquals(1.5, report.rain!!, 1e-9)
        assertEquals(0.5, report.snow!!, 1e-9)
        assertEquals(1_000_800L, report.timestamp)
        assertNull(OpenMeteo.parse(body, 2_000_000L until 2_003_600L))
        val error = assertThrows<BlockFailure> { OpenMeteo.parse("""{"error":true,"reason":"Latitude must be in range"}""", 0L until 1L) }
        assertTrue(error.message!!.contains("Latitude must be in range"))
    }

    @Test
    fun `Weather block asks Open-Meteo`() = runTest {
        val hour = location.now / 1000 - (location.now / 1000) % 3600
        location.response = """{"hourly":{"time":[$hour],"temperature_2m":[4.5],"relative_humidity_2m":[70],""" +
            """"surface_pressure":[1010],"cloud_cover":[20],"wind_speed_10m":[3.5],"wind_direction_10m":[270],""" +
            """"rain":[0],"showers":[0],"snowfall":[0]}}"""
        val flow = decision("location.weather", berlin,
            mapOf("temperature" to "v", "windDirection" to "d", "timestamp" to "t"), message = "{v} {d} {t}")
        assertEquals(listOf("yes 4.5 270 $hour"), run(flow).appended())
        assertTrue(location.urls.single().contains("forecast_days=1"))

        val far = decision("location.weather", berlin + ("advance" to fixed(20 * 86_400)), mapOf("temperature" to "v"))
        assertEquals(listOf("no "), run(far).appended())
        assertEquals(1, location.urls.size)
    }

    @Test
    fun `OpenWeatherMap request picks current, 3-hour or daily forecast`() {
        val now = 1_796_846_400L
        assertEquals(OpenWeatherMap.Kind.CURRENT, OpenWeatherMap.request(now, null, null)!!.kind)
        assertEquals(OpenWeatherMap.Kind.CURRENT, OpenWeatherMap.request(now, 3_600.0, null)!!.kind)
        val day = OpenWeatherMap.request(now, 86_400.0, 6 * 3600.0)!!
        assertEquals(OpenWeatherMap.Kind.FORECAST, day.kind)
        assertEquals(now + 86_400 until now + 86_400 + 6 * 3600, day.window)
        assertEquals(OpenWeatherMap.Kind.DAILY, OpenWeatherMap.request(now, 7 * 86_400.0, null)!!.kind)
        assertNull(OpenWeatherMap.request(now, 17 * 86_400.0, null))
        assertEquals(
            "https://api.openweathermap.org/data/2.5/forecast/daily?lat=52.52000&lon=13.40500&units=metric&cnt=16&appid=k%2By",
            OpenWeatherMap.url(OpenWeatherMap.request(now, 7 * 86_400.0, null)!!, 52.52, 13.405, " k+y "),
        )
    }

    @Test
    fun `OpenWeatherMap responses become reports`() {
        val current = """{"main":{"temp":21.5,"pressure":1015,"humidity":64},"wind":{"speed":0.62,"deg":349},""" +
            """"clouds":{"all":100},"rain":{"1h":3.16},"dt":1661870592,"cod":200}"""
        val now = OpenWeatherMap.Request(OpenWeatherMap.Kind.CURRENT, 0L..0L)
        val report = OpenWeatherMap.parse(current, now)!!
        assertEquals(21.5, report.temperature)
        assertEquals(64.0, report.humidity)
        assertEquals(1015.0, report.pressure)
        assertEquals(100.0, report.cloudiness)
        assertEquals(349.0, report.windDirection)
        assertEquals(3.16, report.rain)
        assertEquals(0.0, report.snow)
        assertEquals(1_661_870_592L, report.timestamp)

        val forecast = """{"cod":"200","list":[
            {"dt":1000,"main":{"temp":10,"humidity":50,"pressure":1000},"clouds":{"all":0},"wind":{"speed":1,"deg":0},"rain":{"3h":3.0}},
            {"dt":11800,"main":{"temp":14,"humidity":70,"pressure":1010},"clouds":{"all":50},"wind":{"speed":3,"deg":90}},
            {"dt":22600,"main":{"temp":99,"humidity":0,"pressure":0},"clouds":{"all":0},"wind":{"speed":0,"deg":0}}]}"""
        val two = OpenWeatherMap.parse(forecast, OpenWeatherMap.Request(OpenWeatherMap.Kind.FORECAST, 5_000L until 15_000L))!!
        assertEquals(12.0, two.temperature)
        assertEquals(1005.0, two.pressure)
        assertEquals(45.0, two.windDirection!!, 1e-9)
        assertEquals(0.5, two.rain!!, 1e-9)
        assertEquals(1_000L, two.timestamp)
        assertNull(OpenWeatherMap.parse(forecast, OpenWeatherMap.Request(OpenWeatherMap.Kind.FORECAST, 90_000L until 95_000L)))

        val daily = """{"cod":"200","list":[{"dt":86400,"temp":{"day":7.5,"min":2}},{"dt":172800,"temp":{"day":9.5}}]}"""
        val days = OpenWeatherMap.parse(daily, OpenWeatherMap.Request(OpenWeatherMap.Kind.DAILY, 100_000L until 200_000L))!!
        assertEquals(8.5, days.temperature)
        assertNull(days.humidity)
        assertEquals(86_400L, days.timestamp)

        val denied = assertThrows<BlockFailure> {
            OpenWeatherMap.parse("""{"cod":401,"message":"Invalid API key."}""", OpenWeatherMap.Request(OpenWeatherMap.Kind.DAILY, 0L..1L))
        }
        assertTrue(denied.message!!.contains("Invalid API key") && denied.message!!.contains("paid plan"), denied.message)
    }

    @Test
    fun `Weather block uses OpenWeatherMap when chosen in the settings`() = runTest {
        location.weather = WeatherConfig(WeatherSource.OPEN_WEATHER_MAP, "secret")
        location.response = """{"main":{"temp":-2.5,"humidity":90,"pressure":1020},"wind":{"speed":5,"deg":180},""" +
            """"clouds":{"all":75},"snow":{"1h":0.4},"dt":1796846000,"cod":200}"""
        val flow = decision("location.weather", berlin, mapOf("temperature" to "v", "snow" to "s", "rain" to "r"),
            message = "{v} {s} {r}")
        assertEquals(listOf("yes -2.5 0.4 0"), run(flow).appended())
        assertTrue(location.urls.single().startsWith("https://api.openweathermap.org/data/2.5/weather?lat=52.52000"))

        location.weather = WeatherConfig(WeatherSource.OPEN_WEATHER_MAP, null)
        val missing = run(flow)
        assertTrue(failures(missing).single().contains("API key missing"))
        assertEquals(1, location.urls.size)
    }
}

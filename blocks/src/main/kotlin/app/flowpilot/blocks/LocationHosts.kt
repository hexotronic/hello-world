package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a location fix comes from. Automate's "Balanced", "High accuracy" and "Low power" are
 * Google Play services qualities; without Play services FlowPilot maps them to the platform's
 * fused provider (Android 12+) or to the GPS and network providers (RESEARCH §25).
 */
enum class LocationProvider(val id: String, val label: String) {
    BALANCED("balanced", "Balanced"),
    HIGH_ACCURACY("high_accuracy", "High accuracy"),
    LOW_POWER("low_power", "Low power"),
    PASSIVE("passive", "Passive"),
    GPS("gps", "GPS"),
    NETWORK("network", "Network"),
    ;

    companion object {
        fun byId(id: String?): LocationProvider? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

        /** The choices of the "Location provider" argument of Location get. */
        val CHOICES = entries.map { Choice(it.id, it.label) }

        /** Providers of the platform itself (Location mock, Location provider enabled/set state). */
        val PLATFORM = listOf(GPS, NETWORK, PASSIVE)
    }
}

/** A location fix; [timeMillis] is wall-clock time, [provider] the platform provider name. */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
    val bearing: Double? = null,
    val speed: Double? = null,
    val accuracy: Double? = null,
    val mock: Boolean = false,
    val timeMillis: Long,
    val provider: String? = null,
)

/** An address of the geocoder; every part is null when unknown. */
data class GeoAddress(
    val lines: List<String>,
    val featureName: String? = null,
    val thoroughfare: String? = null,
    val subThoroughfare: String? = null,
    val locality: String? = null,
    val subLocality: String? = null,
    val adminArea: String? = null,
    val subAdminArea: String? = null,
    val postalCode: String? = null,
    val countryName: String? = null,
    val countryCode: String? = null,
)

/** Weather of a place and time; every value is null when the service didn't report it. */
data class WeatherReport(
    /** °C */
    val temperature: Double?,
    /** % */
    val humidity: Double?,
    /** hPa */
    val pressure: Double?,
    /** % */
    val cloudiness: Double?,
    /** m/s */
    val windSpeed: Double?,
    /** degrees */
    val windDirection: Double?,
    /** mm/h */
    val rain: Double?,
    /** mm/h, water equivalent */
    val snow: Double?,
    /** Start of the forecast period, epoch seconds. */
    val timestamp: Long,
)

/** Weather services of Weather? (Settings → Weather). */
enum class WeatherSource(val id: String, val label: String) {
    OPEN_METEO("open_meteo", "Open-Meteo"),
    OPEN_WEATHER_MAP("openweathermap", "OpenWeatherMap"),
    ;

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id } ?: OPEN_METEO
    }
}

/** The chosen weather service; [apiKey] only for OpenWeatherMap. */
data class WeatherConfig(val source: WeatherSource = WeatherSource.OPEN_METEO, val apiKey: String? = null)

/** Location, geocoding and weather for the Location blocks. */
interface LocationHost {
    val sdk: Int

    /** The provider's last known fix without waiting, null if none (or no permission). */
    fun lastKnown(provider: LocationProvider): LocationFix?

    /**
     * Fixes of [provider] while collected, at most every [intervalMillis] and after moving at
     * least [minDistance] meters. Fails with a BlockFailure without permission or provider.
     */
    fun updates(provider: LocationProvider, intervalMillis: Long, minDistance: Float): Flow<LocationFix>

    /** The location switch; [provider] is only checked on Android 8 (on 9+ it can't be switched alone). */
    fun isEnabled(provider: LocationProvider?): Boolean

    /** Emits when the location switch or a provider was switched. */
    fun enabledChanges(): Flow<Unit>

    /** Reports a fake fix through a test provider; needs FlowPilot as mock location app. */
    suspend fun mock(provider: LocationProvider, latitude: Double, longitude: Double)

    /** False if the device has no geocoder backend (common without Google services). */
    fun geocoderPresent(): Boolean

    suspend fun reverseGeocode(latitude: Double, longitude: Double, language: String?): GeoAddress?

    /** Coordinate of a location name, null if not found. */
    suspend fun geocode(name: String, language: String?): Pair<Double, Double>?

    /** Body of a HTTPS GET (weather service); fails with a BlockFailure. */
    suspend fun httpGet(url: String): String

    /** The weather service chosen in Settings → Weather. */
    fun weatherConfig(): WeatherConfig = WeatherConfig()

    fun nowMillis(): Long = System.currentTimeMillis()
}

/** Permissions of the Location blocks; the app maps them to the location privileges. */
object LocationPermissions {
    internal val location = PermissionSpec(SensorPermissions.FINE_LOCATION, "location")
    internal val background = PermissionSpec(SensorPermissions.BACKGROUND_LOCATION, "location while no FlowPilot screen is shown")
}

/** Distances on the earth (WGS84 mean radius, haversine formula). */
object Geo {
    private const val EARTH_RADIUS = 6_371_008.8

    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun distance(fix: LocationFix, lat: Double, lon: Double) = distance(fix.latitude, fix.longitude, lat, lon)

    fun checkLatitude(label: String, value: Double): Double {
        if (value.isNaN() || value < -90 || value > 90) throw BlockFailure("Invalid argument $label: must be -90 to 90")
        return value
    }

    fun checkLongitude(label: String, value: Double): Double {
        if (value.isNaN() || value < -180 || value > 180) throw BlockFailure("Invalid argument $label: must be -180 to 180")
        return value
    }
}

/**
 * The weather service of Weather? (RESEARCH §25): Open-Meteo, free for personal use without a key,
 * data CC BY 4.0. FlowPilot reads hourly values: the current weather is the current hour, a
 * forecast averages the hours of the forecast period.
 */
object OpenMeteo {
    const val ATTRIBUTION = "Weather data by Open-Meteo.com (CC BY 4.0)"
    private const val BASE = "https://api.open-meteo.com/v1/forecast"
    private const val HOURLY = "temperature_2m,relative_humidity_2m,surface_pressure,cloud_cover,wind_speed_10m," +
        "wind_direction_10m,rain,showers,snowfall"

    /** Forecasts reach 16 days ahead. */
    const val MAX_DAYS = 16

    /** Advances below 3 hours give the current weather, as in Automate. */
    const val CURRENT_LIMIT = 3 * 3600.0

    /** The hours [start, end) (epoch seconds) asked for, or null if they are beyond the forecast. */
    fun window(nowSeconds: Long, advance: Double?, period: Double?): LongRange? {
        val hour = 3600L
        if (advance == null || advance < CURRENT_LIMIT) {
            val start = nowSeconds - Math.floorMod(nowSeconds, hour)
            return start until start + hour
        }
        val target = nowSeconds + advance.toLong()
        val start = target - Math.floorMod(target, hour)
        val length = maxOf(hour, ceil((period ?: 0.0) / hour).toLong() * hour)
        val end = start + length
        val dayStart = nowSeconds - Math.floorMod(nowSeconds, 86_400L)
        if (end > dayStart + MAX_DAYS * 86_400L) return null
        return start until end
    }

    fun url(latitude: Double, longitude: Double, window: LongRange, nowSeconds: Long): String {
        val dayStart = nowSeconds - Math.floorMod(nowSeconds, 86_400L)
        val days = ceil((window.last + 1 - dayStart) / 86_400.0).toInt().coerceIn(1, MAX_DAYS)
        return String.format(
            Locale.ROOT,
            "%s?latitude=%.5f&longitude=%.5f&hourly=%s&wind_speed_unit=ms&timeformat=unixtime&timezone=GMT&forecast_days=%d",
            BASE, latitude, longitude, HOURLY, days,
        )
    }

    /** The report for [window] from a response body; null if the response has no hour of it. */
    fun parse(body: String, window: LongRange): WeatherReport? {
        val root = try {
            Json.parseToJsonElement(body).jsonObject
        } catch (e: IllegalArgumentException) {
            throw BlockFailure("Weather service answered no JSON: ${e.message}")
        }
        root["reason"]?.let { throw BlockFailure("Weather service: ${it.jsonPrimitive.content}") }
        val hourly = root["hourly"] as? JsonObject ?: return null
        val times = (hourly["time"] as? JsonArray)?.map { it.jsonPrimitive.longOrNull } ?: return null
        val rows = times.indices.filter { i -> times[i]?.let { it in window } == true }
        if (rows.isEmpty()) return null
        fun column(name: String): List<Double> {
            val values = hourly[name]?.jsonArray ?: return emptyList()
            return rows.mapNotNull { i -> values.getOrNull(i)?.jsonPrimitive?.doubleOrNull }
        }
        fun mean(name: String) = column(name).takeIf { it.isNotEmpty() }?.average()
        val speeds = column("wind_speed_10m")
        val directions = column("wind_direction_10m")
        val direction = if (directions.isEmpty()) null else {
            // vector mean, so 350° and 10° give 0°, not 180°
            val x = directions.sumOf { cos(Math.toRadians(it)) }
            val y = directions.sumOf { sin(Math.toRadians(it)) }
            ((Math.toDegrees(atan2(y, x)) + 360) % 360)
        }
        val rain = column("rain").takeIf { it.isNotEmpty() }?.let { it.sum() + column("showers").sum() }?.div(rows.size)
        // snowfall comes in cm of snow; 7 cm of snow are about 10 mm of water (Open-Meteo docs)
        val snow = column("snowfall").takeIf { it.isNotEmpty() }?.let { it.sum() * 10.0 / 7.0 / rows.size }
        return WeatherReport(
            temperature = mean("temperature_2m"),
            humidity = mean("relative_humidity_2m"),
            pressure = mean("surface_pressure"),
            cloudiness = mean("cloud_cover"),
            windSpeed = speeds.takeIf { it.isNotEmpty() }?.average(),
            windDirection = direction,
            rain = rain,
            snow = snow,
            timestamp = times[rows.first()]!!,
        )
    }
}

/**
 * OpenWeatherMap, the service Automate uses (RESEARCH §25.4), with the user's own API key. The
 * free plan has the current weather and the 3-hour forecast for 5 days; the daily forecast
 * (16 days) needs a paid plan. Daily forecasts give only temperature and timestamp, as in Automate.
 */
object OpenWeatherMap {
    const val ATTRIBUTION = "Weather data by OpenWeather (ODbL)"
    private const val BASE = "https://api.openweathermap.org/data/2.5"
    private const val FORECAST_DAYS = 5

    enum class Kind { CURRENT, FORECAST, DAILY }

    /** What to ask for: the endpoint and the seconds [start, end) to cover; null = beyond 16 days. */
    data class Request(val kind: Kind, val window: LongRange)

    fun request(nowSeconds: Long, advance: Double?, period: Double?): Request? {
        if (advance == null || advance < OpenMeteo.CURRENT_LIMIT) return Request(Kind.CURRENT, nowSeconds..nowSeconds)
        val start = nowSeconds + advance.toLong()
        val end = start + maxOf(1L, (period ?: 0.0).toLong())
        return when {
            end <= nowSeconds + FORECAST_DAYS * 86_400L -> Request(Kind.FORECAST, start until end)
            end <= nowSeconds + OpenMeteo.MAX_DAYS * 86_400L -> Request(Kind.DAILY, start until end)
            else -> null
        }
    }

    fun url(request: Request, latitude: Double, longitude: Double, apiKey: String): String {
        val path = when (request.kind) {
            Kind.CURRENT -> "weather"
            Kind.FORECAST -> "forecast"
            Kind.DAILY -> "forecast/daily"
        }
        val count = if (request.kind == Kind.DAILY) "&cnt=${OpenMeteo.MAX_DAYS}" else ""
        return String.format(Locale.ROOT, "%s/%s?lat=%.5f&lon=%.5f&units=metric%s&appid=%s",
            BASE, path, latitude, longitude, count, java.net.URLEncoder.encode(apiKey.trim(), "UTF-8"))
    }

    private fun JsonObject.num(vararg path: String): Double? {
        var node: JsonObject = this
        for (key in path.dropLast(1)) node = node[key] as? JsonObject ?: return null
        return (node[path.last()] as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull
    }

    /** The report for [request] from a response body; null if no forecast covers it. */
    fun parse(body: String, request: Request): WeatherReport? {
        val root = try {
            Json.parseToJsonElement(body).jsonObject
        } catch (e: IllegalArgumentException) {
            throw BlockFailure("Weather service answered no JSON: ${e.message}")
        }
        val code = (root["cod"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        if (code != null && code != "200") {
            val message = (root["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "error $code"
            val hint = if (code == "401" && request.kind == Kind.DAILY) " (forecasts beyond 5 days need a paid plan)" else ""
            throw BlockFailure("OpenWeatherMap: $message$hint")
        }
        return when (request.kind) {
            Kind.CURRENT -> WeatherReport(
                temperature = root.num("main", "temp"),
                humidity = root.num("main", "humidity"),
                pressure = root.num("main", "pressure"),
                cloudiness = root.num("clouds", "all"),
                windSpeed = root.num("wind", "speed"),
                windDirection = root.num("wind", "deg"),
                // OpenWeatherMap leaves rain and snow out when there is none
                rain = root.num("rain", "1h") ?: 0.0,
                snow = root.num("snow", "1h") ?: 0.0,
                timestamp = root.num("dt")?.toLong() ?: return null,
            )
            Kind.FORECAST -> average(entries(root, request.window, 3 * 3600L))
            Kind.DAILY -> {
                val days = entries(root, request.window, 86_400L)
                if (days.isEmpty()) null else WeatherReport(
                    temperature = days.mapNotNull { it.num("temp", "day") }.takeIf { it.isNotEmpty() }?.average(),
                    humidity = null, pressure = null, cloudiness = null, windSpeed = null, windDirection = null,
                    rain = null, snow = null,
                    timestamp = days.first().num("dt")!!.toLong(),
                )
            }
        }
    }

    /** List entries whose span [dt, dt + [span]) overlaps [window]. */
    private fun entries(root: JsonObject, window: LongRange, span: Long): List<JsonObject> =
        (root["list"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { entry ->
            val dt = entry.num("dt")?.toLong() ?: return@filter false
            dt <= window.last && dt + span > window.first
        }

    private fun average(entries: List<JsonObject>): WeatherReport? {
        if (entries.isEmpty()) return null
        fun mean(vararg path: String) = entries.mapNotNull { it.num(*path) }.takeIf { it.isNotEmpty() }?.average()
        val directions = entries.mapNotNull { it.num("wind", "deg") }
        val direction = if (directions.isEmpty()) null else {
            val x = directions.sumOf { cos(Math.toRadians(it)) }
            val y = directions.sumOf { sin(Math.toRadians(it)) }
            (Math.toDegrees(atan2(y, x)) + 360) % 360
        }
        return WeatherReport(
            temperature = mean("main", "temp"),
            humidity = mean("main", "humidity"),
            pressure = mean("main", "pressure"),
            cloudiness = mean("clouds", "all"),
            windSpeed = mean("wind", "speed"),
            windDirection = direction,
            // 3-hour sums → mm/h
            rain = entries.sumOf { it.num("rain", "3h") ?: 0.0 } / (entries.size * 3.0),
            snow = entries.sumOf { it.num("snow", "3h") ?: 0.0 } / (entries.size * 3.0),
            timestamp = entries.first().num("dt")!!.toLong(),
        )
    }
}

/** Shell commands of Location provider set state (RESEARCH §25). */
object LocationCommands {
    fun candidates(enabled: Boolean, provider: LocationProvider, sdk: Int): List<List<String>> = buildList {
        if (sdk >= 30) add(listOf("cmd", "location", "set-location-enabled", enabled.toString()))
        if (sdk >= 28) {
            add(listOf("settings", "put", "secure", "location_mode", if (enabled) "3" else "0"))
        } else {
            add(listOf("settings", "put", "secure", "location_providers_allowed", (if (enabled) "+" else "-") + provider.id))
        }
    }
}

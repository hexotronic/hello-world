package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.LogLevel
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.net.URLEncoder
import java.util.Locale

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

private const val LOCATION_ISSUES = "Power saving, doze and task killers may delay location updates; exclude FlowPilot " +
    "from battery optimization."

private val LATITUDE = ParamSpec("latitude", "Latitude", ParamType.NUMBER, help = "Latitude in degrees, -90 to 90.", unit = "°")
private val LONGITUDE = ParamSpec("longitude", "Longitude", ParamType.NUMBER, help = "Longitude in degrees, -180 to 180.", unit = "°")
private val LANGUAGE = ParamSpec("language", "Language", ParamType.TEXT,
    help = "IETF language tag of the result, e.g. de-DE; default is the device language.", picker = ParamPicker.LANGUAGE)

private fun BlockContext.latitude(id: String = "latitude", label: String = "Latitude"): Double =
    Geo.checkLatitude(label, number(id, label) ?: invalidArgument(label, "must be set"))

private fun BlockContext.longitude(id: String = "longitude", label: String = "Longitude"): Double =
    Geo.checkLongitude(label, number(id, label) ?: invalidArgument(label, "must be set"))

private fun BlockContext.platformProvider(default: LocationProvider): LocationProvider {
    val text = text("provider")?.trim()?.ifEmpty { null } ?: return default
    return LocationProvider.byId(text)?.takeIf { it in LocationProvider.PLATFORM }
        ?: invalidArgument("Location provider", "unknown provider '$text'")
}

private fun platformProviderParam(default: LocationProvider, help: String) = ParamSpec(
    "provider", "Location provider", ParamType.CHOICE, Value.Text(default.id),
    choices = LocationProvider.PLATFORM.map { Choice(it.id, it.label) }, help = help,
)

private fun format(value: Double) = String.format(Locale.ROOT, "%.6f", value)

/** Location get: the current device location. */
class LocationGetBlock(private val host: LocationHost) : BlockDefinition {
    private val maybeImmediately = ProceedMode("maybe_immediately", "Maybe immediately",
        "Proceed at once if the known fix is younger than the maximum fix age, otherwise pause for a fresh fix.")

    override val typeId = "location.location_get"
    override val displayName = "Location get"
    override val description = "Gets the current device location. Immediately uses the known fix (null without one); " +
        "Maybe immediately uses it only if younger than the maximum fix age, otherwise the fiber pauses until a " +
        "fresh fix has been acquired; When changed pauses until the device moved at least the minimum distance. " +
        "GPS and High accuracy may get no fix indoors."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, maybeImmediately, WHEN_CHANGED)
    override val permissions = listOf(LocationPermissions.location, LocationPermissions.background)
    override val params = listOf(
        ParamSpec("provider", "Location provider", ParamType.CHOICE, Value.Text(LocationProvider.BALANCED.id),
            choices = LocationProvider.CHOICES, help = "Location provider to use; default is Balanced."),
        ParamSpec("maxAge", "Maximum fix age", ParamType.DURATION,
            help = "Maximum age of the known fix, 0 forces a new fix; default is no limit. Only for Maybe immediately."),
        ParamSpec("minDistance", "Minimum distance", ParamType.NUMBER, Value.of(100),
            help = "Distance in meters the device has to move; default is 100. Only for When changed.", unit = "m"),
    )
    override val outputs = listOf(
        OutputSpec("latitude", "Location fix latitude", "Latitude of the fix."),
        OutputSpec("longitude", "Location fix longitude", "Longitude of the fix."),
        OutputSpec("altitude", "Location fix altitude", "Altitude in meters, or null if unavailable."),
        OutputSpec("bearing", "Location fix bearing", "Bearing in degrees, or null if unavailable."),
        OutputSpec("speed", "Location fix speed", "Speed in meter/second, or null if unavailable."),
        OutputSpec("accuracy", "Location fix accuracy", "Estimated accuracy in meters, or null if unavailable."),
        OutputSpec("flags", "Location fix flags", "Flags (bitwise): 0x01 mock."),
        OutputSpec("timestamp", "Location fix timestamp", "Unix timestamp when the fix was acquired."),
        OutputSpec("provider", "Location fix provider", "Provider of the fix, or null if unknown."),
    )
    override val notice = LOCATION_ISSUES

    override fun summary(block: Block) =
        "Location get" + (LocationProvider.byId(block.paramText("provider"))?.let { " (${it.label})" } ?: "")

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        val fix = host.lastKnown(LocationProvider.byId(block.paramText("provider")) ?: LocationProvider.BALANCED)
        emit(
            listOf(
                CurrentValue("Known latitude", fix?.let { format(it.latitude) }),
                CurrentValue("Known longitude", fix?.let { format(it.longitude) }),
                CurrentValue.number("Accuracy", fix?.accuracy, "m"),
                CurrentValue("Fix age", fix?.let { "${((host.nowMillis() - it.timeMillis) / 1000).coerceAtLeast(0)}" }, "s"),
            ),
        )
    }.catch { }

    override suspend fun execute(ctx: BlockContext): Port {
        val providerText = ctx.text("provider")?.trim()?.ifEmpty { null }
        val provider = if (providerText == null) LocationProvider.BALANCED
        else LocationProvider.byId(providerText) ?: invalidArgument("Location provider", "unknown provider '$providerText'")
        val fix: LocationFix? = when (ctx.proceed) {
            maybeImmediately.id -> {
                val maxAge = ctx.number("maxAge", "Maximum fix age")
                if (maxAge != null && maxAge < 0) invalidArgument("Maximum fix age", "must not be negative")
                val known = host.lastKnown(provider)
                if (known != null && (maxAge == null || host.nowMillis() - known.timeMillis <= maxAge * 1000)) known
                else ctx.waitFor { host.updates(provider, 1_000, 0f).first() }
            }
            WHEN_CHANGED.id -> {
                val min = ctx.number("minDistance", "Minimum distance") ?: 100.0
                if (min < 0) invalidArgument("Minimum distance", "must not be negative")
                // the reference survives an app restart, so the fiber still waits for the same move
                val reference = (ctx.state as? Value.Arr)?.items?.map { it.toNumber() }
                    ?: (host.lastKnown(provider) ?: ctx.waitFor { host.updates(provider, 1_000, 0f).first() })
                        .let { listOf(it.latitude, it.longitude) }
                        .also { ctx.state = Value.Arr(it.mapTo(ArrayList()) { v -> Value.of(v) }) }
                val moved = ctx.waitFor {
                    host.updates(provider, 30_000, (min / 2).toFloat()).first {
                        Geo.distance(it, reference[0], reference[1]) >= min
                    }
                }
                ctx.state = Value.Null
                moved
            }
            else -> host.lastKnown(provider).also { if (it == null) ctx.log("No known location fix", LogLevel.WARNING) }
        }
        assign(ctx, fix)
        return Port.OK
    }

    private fun assign(ctx: BlockContext, fix: LocationFix?) {
        ctx.setOutput("latitude", fix?.let { Value.of(it.latitude) } ?: Value.Null)
        ctx.setOutput("longitude", fix?.let { Value.of(it.longitude) } ?: Value.Null)
        ctx.setOutput("altitude", fix?.altitude?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("bearing", fix?.bearing?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("speed", fix?.speed?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("accuracy", fix?.accuracy?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("flags", fix?.let { Value.of(if (it.mock) 1 else 0) } ?: Value.Null)
        ctx.setOutput("timestamp", fix?.let { Value.of(it.timeMillis / 1000.0) } ?: Value.Null)
        ctx.setOutput("provider", Value.of(fix?.provider))
    }
}

/** Location at?: whether the device is within a radius around a coordinate. */
class LocationAtBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.location_at"
    override val displayName = "Location at?"
    override val description = "Checks whether the device is at a location: within the radius around the coordinate. " +
        "With When changed the fiber pauses until the device enters or leaves the location. Even with Immediately " +
        "the fiber may pause until a fresh fix has been acquired. Prefer this block to a loop of Location get."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(LocationPermissions.location, LocationPermissions.background)
    override val params = listOf(
        LATITUDE,
        LONGITUDE,
        ParamSpec("radius", "Radius", ParamType.NUMBER, Value.of(250),
            help = "Area around the coordinate in meters; default is 250.", unit = "m"),
        ParamSpec("responsiveness", "Responsiveness", ParamType.DURATION, Value.of(30),
            help = "Best-effort time between location checks while waiting; shorter uses more battery. Default 30 s."),
    )
    override val notice = "Without Google Play services FlowPilot checks the location itself (balanced provider, " +
        "every Responsiveness seconds) instead of using a geofence. $LOCATION_ISSUES"

    /** A known fix younger than this counts as fresh. */
    private val freshMillis = 60_000L

    override fun summary(block: Block): String {
        val lat = block.paramText("latitude")
        val lon = block.paramText("longitude")
        return if (lat != null && lon != null) "At $lat, $lon?" else displayName
    }

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val lat = block.paramText("latitude")?.toDoubleOrNull()
        val lon = block.paramText("longitude")?.toDoubleOrNull()
        if (lat == null || lon == null) return flowOf(listOf(CurrentValue("Distance", null, "m")))
        return flow {
            val fix = host.lastKnown(LocationProvider.BALANCED)
            emit(listOf(CurrentValue.number("Distance", fix?.let { Geo.distance(it, lat, lon) }, "m")))
        }.catch { emit(listOf(CurrentValue("Distance", null, "m"))) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val lat = ctx.latitude()
        val lon = ctx.longitude()
        val radius = ctx.number("radius", "Radius") ?: 250.0
        if (radius <= 0) invalidArgument("Radius", "must be greater than 0")
        val every = ((ctx.number("responsiveness", "Responsiveness") ?: 30.0) * 1000).toLong().coerceAtLeast(1_000)
        fun inside(fix: LocationFix) = Geo.distance(fix, lat, lon) <= radius
        val known = host.lastKnown(LocationProvider.BALANCED)?.takeIf { host.nowMillis() - it.timeMillis <= freshMillis }
        val first = known ?: ctx.waitFor { host.updates(LocationProvider.BALANCED, 1_000, 0f).first() }
        if (ctx.proceed != WHEN_CHANGED.id) return if (inside(first)) Port.YES else Port.NO
        val initial = inside(first)
        val minDistance = (radius / 4).coerceAtMost(50.0).toFloat()
        val changed = ctx.waitFor { host.updates(LocationProvider.BALANCED, every, minDistance).first { inside(it) != initial } }
        return if (inside(changed)) Port.YES else Port.NO
    }
}

/** Location mock: a fake fix through a test provider. */
class LocationMockBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.location_mock"
    override val displayName = "Location mock"
    override val description = "Mocks (fakes) a location fix update of a provider. Does nothing if the provider is " +
        "disabled; check with Location provider enabled?. Needs FlowPilot as \"Mock location app\" in the developer options."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.ACTION
    override val params = listOf(
        platformProviderParam(LocationProvider.GPS, "Provider to mock the fix for; default is GPS."),
        LATITUDE.copy(label = "Latitude", help = "Latitude of the mock fix."),
        LONGITUDE.copy(label = "Longitude", help = "Longitude of the mock fix."),
    )
    override val notice = "Select FlowPilot under Developer options → Select mock location app. While mocked, the " +
        "provider reports only mock fixes."

    override suspend fun execute(ctx: BlockContext): Port {
        val provider = ctx.platformProvider(LocationProvider.GPS)
        val lat = ctx.latitude()
        val lon = ctx.longitude()
        if (!host.isEnabled(provider)) {
            ctx.log("Location provider ${provider.label} is disabled; nothing mocked")
            return Port.OK
        }
        host.mock(provider, lat, lon)
        return Port.OK
    }
}

/** Location provider enabled?: the location switch (on Android 8 one provider). */
class LocationProviderEnabledBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.location_provider_enabled"
    override val displayName = "Location provider enabled?"
    override val description = "Checks whether location is enabled. With When changed the fiber pauses until it has " +
        "been enabled or disabled. On Android 9+ the provider is ignored, as providers can't be switched one by one."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(platformProviderParam(LocationProvider.GPS, "Provider to check; default is GPS (Android 8 only)."))

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        val provider = LocationProvider.byId(block.paramText("provider")) ?: LocationProvider.GPS
        fun current() = listOf(CurrentValue("Location", if (host.isEnabled(provider)) "On" else "Off"))
        emit(current())
        host.enabledChanges().collect { emit(current()) }
    }.catch { emit(listOf(CurrentValue("Location", null))) }

    override suspend fun execute(ctx: BlockContext): Port {
        val provider = ctx.platformProvider(LocationProvider.GPS)
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = host.isEnabled(provider)
            ctx.waitFor { host.enabledChanges().first { host.isEnabled(provider) != initial } }
        }
        return if (host.isEnabled(provider)) Port.YES else Port.NO
    }
}

/** Location provider set state: switches location through the privileged service. */
class LocationProviderSetStateBlock(private val host: LocationHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "location.location_provider_set_state"
    override val displayName = "Location provider set state"
    override val description = "Enables or disables location. On Android 9+ the provider is ignored; providers can't be " +
        "switched one by one."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("state", "State", ParamType.BOOLEAN, Value.TRUE, help = "Enable (checked) or disable location."),
        platformProviderParam(LocationProvider.GPS, "Provider to switch; default is GPS (Android 8 only)."),
    )
    override val notice = "Needs the privileged service. This feature isn't officially supported by Android."

    /** Time Android takes to report the new state. */
    private val settleMillis = 3_000L

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Location on"
        "false" -> "Location off"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val enabled = ctx.param("state").truthy
        val provider = ctx.platformProvider(LocationProvider.GPS)
        if (host.isEnabled(provider) == enabled) return Port.OK
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        for (command in LocationCommands.candidates(enabled, provider, host.sdk)) {
            val result = try {
                ctx.waitFor { privileged.exec(command) }
            } catch (_: BlockFailure) {
                continue
            }
            if (!SwitchCommands.accepted(result)) continue
            val reached = ctx.waitFor {
                kotlinx.coroutines.withTimeoutOrNull(settleMillis) {
                    if (host.isEnabled(provider) != enabled) host.enabledChanges().first { host.isEnabled(provider) == enabled }
                    true
                } ?: (host.isEnabled(provider) == enabled)
            }
            if (reached) return Port.OK
        }
        throw BlockFailure("Location wasn't switched ${if (enabled) "on" else "off"}; the device refused the commands")
    }
}

/** Location show: the location in the default map app. */
class LocationShowBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "location.location_show"
    override val displayName = "Location show"
    override val description = "Shows a location in the default map app: a coordinate (latitude and longitude) or a " +
        "location name. Zoom level and marker label may not be supported by all map apps."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.ACTION
    override val params = listOf(
        LATITUDE.copy(help = "Latitude of the location."),
        LONGITUDE.copy(help = "Longitude of the location."),
        ParamSpec("name", "Location name", ParamType.TEXT, help = "Name or address of the location."),
        ParamSpec("zoom", "Zoom level", ParamType.NUMBER, help = "Zoom level of the map, 1 (world) to 21 (buildings)."),
        ParamSpec("label", "Marker label", ParamType.TEXT, help = "Text of the marker."),
    )

    override fun summary(block: Block) = block.paramText("name")?.let { "Show $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        apps.startActivity(IntentSpec(action = "android.intent.action.VIEW", dataUri = uri(ctx)), null, false)
        return Port.OK
    }

    /** A geo: URI (RFC 5870 plus Android's q and z parameters). */
    internal fun uri(ctx: BlockContext): String {
        val lat = ctx.number("latitude", "Latitude")?.let { Geo.checkLatitude("Latitude", it) }
        val lon = ctx.number("longitude", "Longitude")?.let { Geo.checkLongitude("Longitude", it) }
        val name = ctx.text("name")?.trim()?.ifEmpty { null }
        val zoom = ctx.number("zoom", "Zoom level")?.toInt()?.coerceIn(1, 21)
        val label = ctx.text("label")?.trim()?.ifEmpty { null }
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val query = mutableListOf<String>()
        val base = if (lat != null && lon != null) {
            "geo:${format(lat)},${format(lon)}".also {
                query += "q=" + "${format(lat)},${format(lon)}" + (label?.let { l -> "(${enc(l)})" } ?: "")
            }
        } else if (name != null) {
            query += "q=${enc(name)}"
            "geo:0,0"
        } else {
            invalidArgument("Latitude", "set latitude and longitude, or a location name")
        }
        if (zoom != null) query.add(0, "z=$zoom")
        return base + "?" + query.joinToString("&")
    }
}

/** Location pick?: the user picks a location on a map. */
class LocationPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "location.location_pick"
    override val displayName = "Location pick?"
    override val description = "Lets the user choose a location on a map. The fiber pauses until the user has chosen " +
        "one (YES), cancelled the dialog or the timeout expired (NO). The map shows OpenStreetMap tiles and needs " +
        "internet."
    override val category = BlockCategory.LOCATION
    override val params = listOf(
        ParamSpec("latitude", "Initial latitude", ParamType.NUMBER, help = "Latitude of the initially selected location.", unit = "°"),
        ParamSpec("longitude", "Initial longitude", ParamType.NUMBER, help = "Longitude of the initially selected location.", unit = "°"),
        ParamSpec("radiusSelection", "Radius selection", ParamType.BOOLEAN, Value.FALSE,
            help = "Allow choosing a radius around the location."),
        ParamSpec("radius", "Default radius", ParamType.NUMBER, Value.of(250),
            help = "Radius shown around the location if radius selection is on; default is 250.", unit = "m"),
    ) + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("latitude", "Picked latitude", "Latitude of the picked location."),
        OutputSpec("longitude", "Picked longitude", "Longitude of the picked location."),
        OutputSpec("radius", "Picked radius", "Picked radius in meters."),
    )

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val lat = ctx.number("latitude", "Initial latitude")?.let { Geo.checkLatitude("Initial latitude", it) }
        val lon = ctx.number("longitude", "Initial longitude")?.let { Geo.checkLongitude("Initial longitude", it) }
        val radius = ctx.number("radius", "Default radius") ?: 250.0
        if (radius <= 0) invalidArgument("Default radius", "must be greater than 0")
        val initial = if (lat != null && lon != null) lat to lon else null
        return DialogRequest.LocationPick(null, initial, ctx.param("radiusSelection").truthy, radius)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        if (result !is DialogResult.Location) return Port.NO
        ctx.setOutput("latitude", Value.of(result.latitude))
        ctx.setOutput("longitude", Value.of(result.longitude))
        ctx.setOutput("radius", Value.of(result.radius))
        return Port.YES
    }
}

/** Geocoding?: the coordinate of a location name. */
class GeocodingBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.geocoding"
    override val displayName = "Geocoding?"
    override val description = "Decodes a location name, like an address, into a coordinate. The fiber pauses until " +
        "done: YES if found, NO if not. Uses the device's geocoder, which needs internet; some devices without " +
        "Google services have none."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("name", "Location name", ParamType.TEXT, help = "Name or address to decode."),
        LANGUAGE,
    )
    override val outputs = listOf(
        OutputSpec("latitude", "Decoded latitude", "Latitude of the location."),
        OutputSpec("longitude", "Decoded longitude", "Longitude of the location."),
    )

    override fun summary(block: Block) = block.paramText("name")?.let { "Geocode $it?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.text("name")?.trim()?.ifEmpty { null } ?: invalidArgument("Location name", "must be set")
        if (!host.geocoderPresent()) throw BlockFailure("No geocoder on this device")
        val found = ctx.waitFor { host.geocode(name, ctx.text("language")?.trim()?.ifEmpty { null }) }
        ctx.setOutput("latitude", found?.let { Value.of(it.first) } ?: Value.Null)
        ctx.setOutput("longitude", found?.let { Value.of(it.second) } ?: Value.Null)
        return if (found != null) Port.YES else Port.NO
    }
}

/** Geocoding reverse?: the address of a coordinate. */
class GeocodingReverseBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.geocoding_reverse"
    override val displayName = "Geocoding reverse?"
    override val description = "Gets the address of a coordinate. The fiber pauses until done: YES if found, NO if " +
        "not. Every part is null if unknown. Uses the device's geocoder, which needs internet; some devices " +
        "without Google services have none."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.DECISION
    override val params = listOf(LATITUDE, LONGITUDE, LANGUAGE)
    override val outputs = listOf(
        OutputSpec("locationName", "Location name", "The address on one line."),
        OutputSpec("addressLines", "Address lines", "Array of the address lines."),
        OutputSpec("featureName", "Feature name", "Name of the place, e.g. a building."),
        OutputSpec("thoroughfare", "Thoroughfare", "Street."),
        OutputSpec("subThoroughfare", "Sub-thoroughfare", "House number."),
        OutputSpec("locality", "Locality", "City or town."),
        OutputSpec("subLocality", "Sub-locality", "District."),
        OutputSpec("adminArea", "Administrative area", "State or province."),
        OutputSpec("subAdminArea", "Sub-administrative area", "County."),
        OutputSpec("postalCode", "Postal code", "Postal code."),
        OutputSpec("countryName", "Country name", "Name of the country."),
        OutputSpec("countryCode", "Country code", "ISO 3166-1 alpha-2 country code."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val lat = ctx.latitude()
        val lon = ctx.longitude()
        if (!host.geocoderPresent()) throw BlockFailure("No geocoder on this device")
        val a = ctx.waitFor { host.reverseGeocode(lat, lon, ctx.text("language")?.trim()?.ifEmpty { null }) }
        ctx.setOutput("locationName", Value.of(a?.lines?.takeIf { it.isNotEmpty() }?.joinToString(", ")))
        ctx.setOutput("addressLines", a?.let { Value.Arr(it.lines.mapTo(ArrayList()) { l -> Value.Text(l) }) } ?: Value.Null)
        ctx.setOutput("featureName", Value.of(a?.featureName))
        ctx.setOutput("thoroughfare", Value.of(a?.thoroughfare))
        ctx.setOutput("subThoroughfare", Value.of(a?.subThoroughfare))
        ctx.setOutput("locality", Value.of(a?.locality))
        ctx.setOutput("subLocality", Value.of(a?.subLocality))
        ctx.setOutput("adminArea", Value.of(a?.adminArea))
        ctx.setOutput("subAdminArea", Value.of(a?.subAdminArea))
        ctx.setOutput("postalCode", Value.of(a?.postalCode))
        ctx.setOutput("countryName", Value.of(a?.countryName))
        ctx.setOutput("countryCode", Value.of(a?.countryCode))
        return if (a != null) Port.YES else Port.NO
    }
}

/** Weather?: current weather or a forecast (Open-Meteo instead of OpenWeatherMap). */
class WeatherBlock(private val host: LocationHost) : BlockDefinition {
    override val typeId = "location.weather"
    override val displayName = "Weather?"
    override val description = "Gets the current weather or a forecast. The fiber pauses until done: YES if weather " +
        "for the location and period was found, NO if not. Without a forecast advance, or one below 3 hours, it " +
        "gets the current weather; forecasts reach up to 16 days ahead. A forecast period averages its hours. " +
        "The weather service is chosen in Settings → Weather: Open-Meteo (default, no key) or OpenWeatherMap " +
        "(own API key; the free plan forecasts 5 days)."
    override val category = BlockCategory.LOCATION
    override val kind = BlockKind.DECISION
    override val params = listOf(
        LATITUDE.copy(help = "Latitude of the location."),
        LONGITUDE.copy(help = "Longitude of the location."),
        ParamSpec("advance", "Forecast advance", ParamType.DURATION,
            help = "Time into the future to forecast; default is the current weather."),
        ParamSpec("period", "Forecast period", ParamType.DURATION, help = "Length of the forecast period; default is one hour."),
    )
    override val outputs = listOf(
        OutputSpec("temperature", "Temperature", "Temperature in degrees Celsius."),
        OutputSpec("humidity", "Humidity", "Relative humidity in percent."),
        OutputSpec("pressure", "Atmospheric pressure", "Pressure at the surface in hectopascal."),
        OutputSpec("cloudiness", "Cloudiness", "Cloud cover in percent."),
        OutputSpec("windSpeed", "Wind speed", "Wind speed in meter/second."),
        OutputSpec("windDirection", "Wind direction", "Wind direction in degrees."),
        OutputSpec("rain", "Rain volume", "Rain in millimeters/hour."),
        OutputSpec("snow", "Snow volume", "Snow in millimeters/hour (water equivalent)."),
        OutputSpec("timestamp", "Forecast timestamp", "Unix timestamp of the start of the forecast period."),
    )
    override val notice = "Needs internet. ${OpenMeteo.ATTRIBUTION}, free for personal use; or ${OpenWeatherMap.ATTRIBUTION} " +
        "with your API key (Settings → Weather)."

    override suspend fun execute(ctx: BlockContext): Port {
        val lat = ctx.latitude()
        val lon = ctx.longitude()
        val advance = ctx.number("advance", "Forecast advance")
        val period = ctx.number("period", "Forecast period")
        if (period != null && period < 0) invalidArgument("Forecast period", "must not be negative")
        val now = host.nowMillis() / 1000
        val config = host.weatherConfig()
        val report = when (config.source) {
            WeatherSource.OPEN_METEO -> OpenMeteo.window(now, advance, period)?.let {
                ctx.waitFor { OpenMeteo.parse(host.httpGet(OpenMeteo.url(lat, lon, it, now)), it) }
            }
            WeatherSource.OPEN_WEATHER_MAP -> {
                val key = config.apiKey?.trim()?.ifEmpty { null }
                    ?: throw BlockFailure("OpenWeatherMap API key missing, see Settings → Weather")
                OpenWeatherMap.request(now, advance, period)?.let {
                    ctx.waitFor { OpenWeatherMap.parse(host.httpGet(OpenWeatherMap.url(it, lat, lon, key)), it) }
                }
            }
        }
        fun out(id: String, v: Double?) = ctx.setOutput(id, v?.let { Value.of(it) } ?: Value.Null)
        out("temperature", report?.temperature)
        out("humidity", report?.humidity)
        out("pressure", report?.pressure)
        out("cloudiness", report?.cloudiness)
        out("windSpeed", report?.windSpeed)
        out("windDirection", report?.windDirection)
        out("rain", report?.rain)
        out("snow", report?.snow)
        ctx.setOutput("timestamp", report?.let { Value.of(it.timestamp) } ?: Value.Null)
        return if (report != null) Port.YES else Port.NO
    }
}

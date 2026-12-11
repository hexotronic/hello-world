package app.flowpilot.blocks.android

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Address
import android.location.Criteria
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import app.flowpilot.blocks.GeoAddress
import app.flowpilot.blocks.LocationFix
import app.flowpilot.blocks.LocationHost
import app.flowpilot.blocks.LocationProvider
import app.flowpilot.blocks.WeatherConfig
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Location through the platform's LocationManager and Geocoder, without Google Play services
 * (RESEARCH §25): Balanced, High accuracy and Low power use the fused provider on Android 12+,
 * before that the network or GPS provider.
 */
class AndroidLocationHost(
    private val context: Context,
    /** Settings → Weather, read at every Weather? block. */
    private val weather: () -> WeatherConfig = { WeatherConfig() },
) : LocationHost {
    override fun weatherConfig(): WeatherConfig = weather()

    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)

    override val sdk: Int get() = Build.VERSION.SDK_INT

    private fun locations(): LocationManager = manager ?: throw BlockFailure("Location not available on this device")

    private fun granted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasFused(lm: LocationManager) =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in lm.allProviders

    /** Platform provider and request quality for [provider]. */
    private fun resolve(lm: LocationManager, provider: LocationProvider): Pair<String, Int> {
        val all = lm.allProviders
        val fused = hasFused(lm)
        val name = when (provider) {
            LocationProvider.BALANCED -> when {
                fused -> fusedName()
                LocationManager.NETWORK_PROVIDER in all && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                    LocationManager.NETWORK_PROVIDER
                else -> LocationManager.GPS_PROVIDER
            }
            LocationProvider.HIGH_ACCURACY -> if (fused) fusedName() else LocationManager.GPS_PROVIDER
            LocationProvider.LOW_POWER -> when {
                fused -> fusedName()
                LocationManager.NETWORK_PROVIDER in all -> LocationManager.NETWORK_PROVIDER
                else -> LocationManager.PASSIVE_PROVIDER
            }
            LocationProvider.PASSIVE -> LocationManager.PASSIVE_PROVIDER
            LocationProvider.GPS -> LocationManager.GPS_PROVIDER
            LocationProvider.NETWORK -> LocationManager.NETWORK_PROVIDER
        }
        if (name !in all) throw BlockFailure("Location provider ${provider.label} isn't available on this device")
        val quality = when (provider) {
            LocationProvider.HIGH_ACCURACY, LocationProvider.GPS -> LocationRequestCompat.QUALITY_HIGH_ACCURACY
            LocationProvider.LOW_POWER, LocationProvider.PASSIVE -> LocationRequestCompat.QUALITY_LOW_POWER
            else -> LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY
        }
        return name to quality
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun fusedName() = LocationManager.FUSED_PROVIDER

    private fun fix(location: Location) = LocationFix(
        latitude = location.latitude,
        longitude = location.longitude,
        altitude = location.altitude.takeIf { location.hasAltitude() },
        bearing = location.bearing.toDouble().takeIf { location.hasBearing() },
        speed = location.speed.toDouble().takeIf { location.hasSpeed() },
        accuracy = location.accuracy.toDouble().takeIf { location.hasAccuracy() },
        mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) location.isMock else @Suppress("DEPRECATION") location.isFromMockProvider,
        timeMillis = location.time,
        provider = location.provider,
    )

    override fun lastKnown(provider: LocationProvider): LocationFix? {
        val lm = manager ?: return null
        if (!granted()) return null
        return try {
            val names = when (provider) {
                // the newest fix of any provider a quality may use
                LocationProvider.BALANCED, LocationProvider.HIGH_ACCURACY, LocationProvider.LOW_POWER ->
                    listOf(resolve(lm, provider).first, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).distinct()
                else -> listOf(resolve(lm, provider).first)
            }
            names.filter { it in lm.allProviders }
                .mapNotNull { lm.getLastKnownLocation(it) }
                .maxByOrNull { it.elapsedRealtimeNanos }
                ?.let(::fix)
        } catch (_: SecurityException) {
            null
        } catch (_: BlockFailure) {
            null
        }
    }

    override fun updates(provider: LocationProvider, intervalMillis: Long, minDistance: Float): Flow<LocationFix> = callbackFlow {
        val lm = locations()
        if (!granted()) throw BlockFailure("Location permission not granted", "SecurityException")
        val (name, quality) = resolve(lm, provider)
        val request = LocationRequestCompat.Builder(intervalMillis)
            .setQuality(quality)
            .setMinUpdateDistanceMeters(minDistance)
            .setMinUpdateIntervalMillis(intervalMillis.coerceAtMost(1_000))
            .build()
        val listener = LocationListenerCompat { location -> trySend(fix(location)) }
        try {
            LocationManagerCompat.requestLocationUpdates(lm, name, request, ContextCompat.getMainExecutor(context), listener)
        } catch (e: SecurityException) {
            throw BlockFailure("Location permission not granted", "SecurityException")
        }
        awaitClose { LocationManagerCompat.removeUpdates(lm, listener) }
    }

    override fun isEnabled(provider: LocationProvider?): Boolean {
        val lm = manager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || provider == null) return LocationManagerCompat.isLocationEnabled(lm)
        val name = when (provider) {
            LocationProvider.NETWORK -> LocationManager.NETWORK_PROVIDER
            LocationProvider.PASSIVE -> LocationManager.PASSIVE_PROVIDER
            else -> LocationManager.GPS_PROVIDER
        }
        return name in lm.allProviders && lm.isProviderEnabled(name)
    }

    override fun enabledChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override suspend fun mock(provider: LocationProvider, latitude: Double, longitude: Double) {
        val lm = locations()
        val name = when (provider) {
            LocationProvider.NETWORK -> LocationManager.NETWORK_PROVIDER
            LocationProvider.PASSIVE -> LocationManager.PASSIVE_PROVIDER
            else -> LocationManager.GPS_PROVIDER
        }
        try {
            try {
                addTestProvider(lm, name)
            } catch (_: IllegalArgumentException) {
                // already a test provider
            }
            lm.setTestProviderEnabled(name, true)
            val location = Location(name).apply {
                this.latitude = latitude
                this.longitude = longitude
                altitude = 0.0
                accuracy = 1f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            lm.setTestProviderLocation(name, location)
        } catch (_: SecurityException) {
            throw BlockFailure(
                "FlowPilot isn't the mock location app (Developer options → Select mock location app)", "SecurityException",
            )
        } catch (e: IllegalArgumentException) {
            throw BlockFailure("Location mock failed: ${e.message}")
        }
    }

    private fun addTestProvider(lm: LocationManager, name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val properties = ProviderProperties.Builder()
                .setHasAltitudeSupport(true)
                .setHasSpeedSupport(true)
                .setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(ProviderProperties.ACCURACY_FINE)
                .build()
            lm.addTestProvider(name, properties)
        } else {
            @Suppress("DEPRECATION")
            lm.addTestProvider(name, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
        }
    }

    override fun geocoderPresent(): Boolean = Geocoder.isPresent()

    private fun geocoder(language: String?) =
        Geocoder(context, language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault())

    override suspend fun reverseGeocode(latitude: Double, longitude: Double, language: String?): GeoAddress? {
        val geocoder = geocoder(language)
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            reverseAsync(geocoder, latitude, longitude)
        } else {
            blocking { @Suppress("DEPRECATION") geocoder.getFromLocation(latitude, longitude, 1) }
        }
        return address?.let { a ->
            GeoAddress(
                lines = (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) },
                featureName = a.featureName,
                thoroughfare = a.thoroughfare,
                subThoroughfare = a.subThoroughfare,
                locality = a.locality,
                subLocality = a.subLocality,
                adminArea = a.adminArea,
                subAdminArea = a.subAdminArea,
                postalCode = a.postalCode,
                countryName = a.countryName,
                countryCode = a.countryCode,
            )
        }
    }

    override suspend fun geocode(name: String, language: String?): Pair<Double, Double>? {
        val geocoder = geocoder(language)
        val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            nameAsync(geocoder, name)
        } else {
            blocking { @Suppress("DEPRECATION") geocoder.getFromLocationName(name, 1) }
        }
        return address?.takeIf { it.hasLatitude() && it.hasLongitude() }?.let { it.latitude to it.longitude }
    }

    private suspend fun blocking(query: () -> List<Address>?): Address? = withContext(Dispatchers.IO) {
        try {
            query()?.firstOrNull()
        } catch (e: IOException) {
            throw BlockFailure("Geocoding failed: ${e.message}", "IOException")
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun reverseAsync(geocoder: Geocoder, latitude: Double, longitude: Double): Address? =
        suspendCancellableCoroutine { cont -> geocoder.getFromLocation(latitude, longitude, 1, listener(cont)) }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun nameAsync(geocoder: Geocoder, name: String): Address? =
        suspendCancellableCoroutine { cont -> geocoder.getFromLocationName(name, 1, listener(cont)) }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun listener(cont: kotlinx.coroutines.CancellableContinuation<Address?>) = object : Geocoder.GeocodeListener {
        override fun onGeocode(addresses: MutableList<Address>) {
            if (cont.isActive) cont.resume(addresses.firstOrNull())
        }

        override fun onError(errorMessage: String?) {
            if (cont.isActive) cont.resumeWithException(BlockFailure("Geocoding failed: ${errorMessage ?: "unknown error"}"))
        }
    }

    private val userAgent: String by lazy {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        "FlowPilot/${version ?: "1"} (private Android automation app)"
    }

    override suspend fun httpGet(url: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code in 200..299) return@withContext connection.inputStream.bufferedReader().use { it.readText() }
            val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            // the weather service explains errors in a JSON "reason"
            if (error.trimStart().startsWith("{")) return@withContext error
            throw BlockFailure("HTTP $code from ${connection.url.host}", "IOException")
        } catch (e: IOException) {
            throw BlockFailure("No connection: ${e.message}", "IOException")
        } finally {
            connection.disconnect()
        }
    }
}

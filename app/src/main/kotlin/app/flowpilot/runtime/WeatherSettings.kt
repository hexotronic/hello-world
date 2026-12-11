package app.flowpilot.runtime

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.flowpilot.blocks.WeatherConfig
import app.flowpilot.blocks.WeatherSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Settings → Weather as the screen shows it; the key itself never leaves [WeatherSettings]. */
data class WeatherState(val source: WeatherSource, val hasKey: Boolean)

/**
 * Settings → Weather: the service of Weather? and the user's OpenWeatherMap API key. The key is
 * stored encrypted with an AndroidKeyStore AES-GCM key, as the Google client secret (E23).
 */
class WeatherSettings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    private val _state = MutableStateFlow(read())
    val state: StateFlow<WeatherState> = _state.asStateFlow()

    fun setSource(source: WeatherSource) {
        prefs.edit().putString(KEY_SOURCE, source.id).apply()
        _state.value = read()
    }

    /** Saves the API key; a blank key removes it. */
    fun setApiKey(key: String) {
        val trimmed = key.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_API_KEY) else putString(KEY_API_KEY, encrypt(trimmed))
        }.apply()
        _state.value = read()
    }

    fun config(): WeatherConfig {
        val source = WeatherSource.byId(prefs.getString(KEY_SOURCE, null))
        val key = if (source == WeatherSource.OPEN_WEATHER_MAP) prefs.getString(KEY_API_KEY, null)?.let(::decrypt) else null
        return WeatherConfig(source, key)
    }

    private fun read() = WeatherState(WeatherSource.byId(prefs.getString(KEY_SOURCE, null)), prefs.contains(KEY_API_KEY))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(data: String): String? = runCatching {
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        }
        String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }.getOrNull()

    private companion object {
        const val FILE = "weather"
        const val KEY_SOURCE = "source"
        const val KEY_API_KEY = "api_key"
        const val KEY_ALIAS = "flowpilot_weather"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

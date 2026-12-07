package com.hexotronic.fluxplayer.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.hexotronic.fluxplayer.data.Prefs

/**
 * Ton-Versatz je Ausgabegerät (z. B. Bluetooth-Kopfhörer, deren Ton später ankommt). Positiv = Ton später,
 * negativ = Ton früher – dafür läuft die Bild-Uhr des Players um den Betrag hinterher (siehe [clockShiftUs]).
 */
object AudioOutput {
    const val MIN_MS = -1000
    const val MAX_MS = 1000

    /** Aktuell wirksamer Versatz in ms (vom Player gelesen) */
    @Volatile var offsetMs: Int = 0

    /** Aktuelles Ausgabegerät (Anzeigename = Schlüssel), "" = nicht erkannt */
    @Volatile var deviceKey: String = ""
        private set
    @Volatile var deviceBluetooth: Boolean = false
        private set

    private var listeners = listOf<() -> Unit>()

    fun clamp(ms: Int) = ms.coerceIn(MIN_MS, MAX_MS)

    /**
     * Verschiebung der Uhr, nach der das Bild läuft (µs Medienzeit): Ton später -> Bild früher (Uhr vor),
     * Ton früher -> Bild später (Uhr zurück)
     */
    fun clockShiftUs(speed: Float): Long = (offsetMs * 1000L * speed.coerceIn(0.05f, 16f)).toLong()

    /** Versatz für dieses Gerät: eigener Wert, sonst der allgemeine */
    fun delayFor(map: Map<String, Int>, key: String, fallback: Int): Int = clamp(if (key.isNotEmpty() && key in map) map.getValue(key) else fallback)

    /** Gerätewerte bearbeiten: setzen oder (null) entfernen; höchstens 30 Geräte */
    fun withDelay(map: Map<String, Int>, key: String, ms: Int?): Map<String, Int> {
        if (key.isEmpty()) return map
        val out = LinkedHashMap(map)
        out.remove(key)
        if (ms != null) out[key] = clamp(ms)
        while (out.size > 30) out.remove(out.keys.first())
        return out
    }

    // Vorrang, wenn mehrere Ausgänge verbunden sind (Android spielt über den „besten“)
    private fun rank(t: Int): Int = when (t) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */, 30 /* BLE_BROADCAST */ -> 6
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 5
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 4
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, 29 /* HDMI_EARC */ -> 3
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 1
        else -> 0
    }

    private fun isBt(t: Int) = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == 26 || t == 27 || t == 30

    /** Name für den Schlüssel: Produktname, sonst Art des Geräts */
    internal fun label(type: Int, product: String?): String {
        val p = product?.trim().orEmpty()
        val kind = when {
            isBt(type) -> "Bluetooth"
            type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Kopfhörer (Kabel)"
            type == AudioDeviceInfo.TYPE_HDMI || type == AudioDeviceInfo.TYPE_HDMI_ARC || type == 29 -> "HDMI"
            type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Lautsprecher"
            else -> "Ausgang"
        }
        // eingebauter Lautsprecher meldet den Gerätenamen (z. B. „Pixel 8“) – „Lautsprecher“ ist klarer
        if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || p.isEmpty()) return kind
        return if (isBt(type)) "$p (Bluetooth)" else "$p ($kind)"
    }

    private var started = false
    private var appCtx: Context? = null

    /** Gerät beobachten und den Versatz aus den Einstellungen anwenden (idempotent) */
    fun start(context: Context) {
        val app = context.applicationContext
        appCtx = app
        if (!started) {
            started = true
            val am = app.getSystemService(AudioManager::class.java) ?: return
            am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
            }, Handler(Looper.getMainLooper()))
        }
        refresh()
    }

    /** Gerät neu bestimmen und Versatz anwenden */
    fun refresh() {
        val ctx = appCtx ?: return
        val am = ctx.getSystemService(AudioManager::class.java)
        val best = try {
            am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.filter { rank(it.type) > 0 }?.maxByOrNull { rank(it.type) }
        } catch (_: Exception) {
            null
        }
        deviceKey = best?.let { label(it.type, it.productName?.toString()) } ?: ""
        deviceBluetooth = best != null && isBt(best.type)
        apply(Prefs(ctx))
    }

    /** Versatz aus den Einstellungen für das aktuelle Gerät übernehmen */
    fun apply(prefs: Prefs) {
        offsetMs = delayFor(prefs.audioDelays, deviceKey, prefs.audioDelayMs)
        listeners.forEach { runCatching { it() } }
    }

    /** Wert für das aktuelle Gerät speichern (ohne erkanntes Gerät: allgemein) */
    fun set(prefs: Prefs, ms: Int) {
        if (deviceKey.isNotEmpty()) prefs.audioDelays = withDelay(prefs.audioDelays, deviceKey, ms) else prefs.audioDelayMs = clamp(ms)
        apply(prefs)
    }

    fun resetDevice(prefs: Prefs) {
        prefs.audioDelays = withDelay(prefs.audioDelays, deviceKey, null)
        apply(prefs)
    }

    fun hasOwn(prefs: Prefs) = deviceKey.isNotEmpty() && deviceKey in prefs.audioDelays

    fun addListener(l: () -> Unit) { listeners = listeners + l }
    fun removeListener(l: () -> Unit) { listeners = listeners - l }

    /** nur für Tests */
    internal fun setDeviceForTest(key: String, bluetooth: Boolean) { deviceKey = key; deviceBluetooth = bluetooth }
}

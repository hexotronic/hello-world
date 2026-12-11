package app.flowpilot.blocks.android

import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.NightMode
import app.flowpilot.blocks.SwitchHost
import app.flowpilot.blocks.SystemSwitch
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Reads Android's switches; switching itself needs the privileged service on current versions (RESEARCH §22). */
class AndroidSwitchHost(context: Context) : SwitchHost {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver

    override val sdk: Int = Build.VERSION.SDK_INT

    private val wifi: WifiManager? get() = context.getSystemService(WifiManager::class.java)
    private val telephony: TelephonyManager? get() = context.getSystemService(TelephonyManager::class.java)
    private val power: PowerManager get() = context.getSystemService(PowerManager::class.java)
    private val uiMode: UiModeManager get() = context.getSystemService(UiModeManager::class.java)
    private val nfc: NfcAdapter? get() = NfcAdapter.getDefaultAdapter(context)

    override fun available(switch: SystemSwitch): Boolean = when (switch) {
        SystemSwitch.WIFI -> wifi != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI)
        SystemSwitch.AIRPLANE_MODE -> true
        SystemSwitch.MOBILE_DATA -> telephony != null && context.packageManager.hasSystemFeature(
            if (Build.VERSION.SDK_INT >= 33) PackageManager.FEATURE_TELEPHONY_DATA else PackageManager.FEATURE_TELEPHONY,
        )
        SystemSwitch.NFC -> nfc != null
        SystemSwitch.POWER_SAVE -> true
    }

    override fun isEnabled(switch: SystemSwitch, subscriptionId: Int?): Boolean = when (switch) {
        SystemSwitch.WIFI -> wifi?.isWifiEnabled == true
        SystemSwitch.AIRPLANE_MODE -> Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        SystemSwitch.MOBILE_DATA -> mobileData(subscriptionId)
        SystemSwitch.NFC -> nfc?.isEnabled == true
        SystemSwitch.POWER_SAVE -> power.isPowerSaveMode
    }

    private fun mobileData(subscriptionId: Int?): Boolean {
        val base = telephony ?: return false
        val tm = if (subscriptionId != null) base.createForSubscriptionId(subscriptionId) else base
        return try {
            tm.isDataEnabled
        } catch (e: SecurityException) {
            throw BlockFailure("Reading mobile data needs the privilege \"read phone status and identity\"", "SecurityException", e)
        }
    }

    override fun changes(switch: SystemSwitch): Flow<Unit> = when (switch) {
        SystemSwitch.WIFI -> broadcasts(WifiManager.WIFI_STATE_CHANGED_ACTION)
        SystemSwitch.AIRPLANE_MODE -> broadcasts(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        SystemSwitch.NFC -> broadcasts(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
        SystemSwitch.POWER_SAVE -> broadcasts(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        // no public broadcast: watch the global settings, where Android keeps "mobile_data" per SIM (⚠ RESEARCH §22.3)
        SystemSwitch.MOBILE_DATA -> globalSettingsChanges()
    }

    override fun defaultDataSubscription(): Int? =
        SubscriptionManager.getDefaultDataSubscriptionId().takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }

    override suspend fun setDirect(switch: SystemSwitch, enabled: Boolean): Boolean {
        // Before Android 10 apps may switch Wi-Fi themselves; everything else needs system rights.
        if (switch != SystemSwitch.WIFI || Build.VERSION.SDK_INT >= 29) return false
        @Suppress("DEPRECATION")
        return wifi?.setWifiEnabled(enabled) == true
    }

    override fun nightActive(): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    override fun nightChanges(): Flow<Unit> = callbackFlow {
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                trySend(Unit)
            }

            @Deprecated("Deprecated in Android")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        awaitClose { context.unregisterComponentCallbacks(callbacks) }
    }

    override suspend fun setNightDirect(mode: NightMode): Boolean {
        val manager = uiMode
        // Android applies an app's request only in car or desk mode (Automate's documentation says the same).
        val type = manager.currentModeType
        if (type != Configuration.UI_MODE_TYPE_CAR && type != Configuration.UI_MODE_TYPE_DESK) return false
        manager.nightMode = when (mode) {
            NightMode.OFF -> UiModeManager.MODE_NIGHT_NO
            NightMode.ON -> UiModeManager.MODE_NIGHT_YES
            NightMode.AUTO -> UiModeManager.MODE_NIGHT_AUTO
        }
        return true
    }

    private fun broadcasts(vararg actions: String): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun globalSettingsChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(Settings.Global.CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }
}

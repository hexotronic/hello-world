package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.BatteryProperties
import app.flowpilot.blocks.BatteryState
import app.flowpilot.blocks.CpuAwake
import app.flowpilot.blocks.PowerHost
import app.flowpilot.blocks.WifiAwake
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Battery, power and display state from Android; wake locks per fiber (RESEARCH §23). */
class AndroidPowerHost(context: Context) : PowerHost {
    private val context = context.applicationContext
    private val powerManager: PowerManager get() = context.getSystemService(PowerManager::class.java)
    private val batteryManager: BatteryManager get() = context.getSystemService(BatteryManager::class.java)
    private val displays: DisplayManager get() = context.getSystemService(DisplayManager::class.java)
    private val locks = HashMap<String, Pair<PowerManager.WakeLock?, WifiManager.WifiLock?>>()

    /** The sticky battery broadcast: registering without a receiver just returns it. */
    private fun sticky(): Intent? =
        ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED)

    override fun battery(): BatteryState {
        val intent = sticky() ?: return BatteryState(present = false)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val charging = batteryManager.isCharging
        return BatteryState(
            present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true),
            level = if (level >= 0 && scale > 0) Math.round(level * 100f / scale) else null,
            charging = charging,
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            chargeTimeMillis = if (Build.VERSION.SDK_INT >= 28 && charging) batteryManager.computeChargeTimeRemaining().takeIf { it >= 0 } else null,
            voltageMillivolts = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1).takeIf { it > 0 },
            temperatureCelsius = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                .takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 },
            technology = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)?.takeIf { it.isNotBlank() },
        )
    }

    override fun batteryChanges(): Flow<Unit> = broadcasts(
        Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED,
        BatteryManager.ACTION_CHARGING, BatteryManager.ACTION_DISCHARGING,
    )

    override fun properties(): BatteryProperties {
        val bm = batteryManager
        fun int(id: Int) = bm.getIntProperty(id).takeIf { it != Int.MIN_VALUE }
        val percent = int(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charge = int(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }?.let { it / 1000.0 }
        val energy = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
            .takeIf { it != Long.MIN_VALUE && it > 0 }?.let { it / 1_000_000.0 }
        return BatteryProperties(
            capacityMah = designCapacity() ?: if (charge != null && percent != null && percent > 0) charge * 100 / percent else null,
            remainingPercent = percent,
            remainingChargeMah = charge,
            remainingEnergyMwh = energy,
            currentMa = int(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.let { it / 1000.0 },
            currentAverageMa = int(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)?.let { it / 1000.0 },
        )
    }

    /**
     * Design capacity from the manufacturer's power profile (a hidden class, read by reflection);
     * null if unreadable or a placeholder (⚠ RESEARCH §23.2).
     */
    @SuppressLint("PrivateApi")
    private fun designCapacity(): Double? = try {
        val cls = Class.forName("com.android.internal.os.PowerProfile")
        val profile = cls.getConstructor(Context::class.java).newInstance(context)
        (cls.getMethod("getBatteryCapacity").invoke(profile) as? Double)?.takeIf { it > 0 && it != PLACEHOLDER_CAPACITY }
    } catch (_: Throwable) {
        null
    }

    override fun interactive(): Boolean = powerManager.isInteractive

    override fun interactiveChanges(): Flow<Unit> = broadcasts(Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF)

    override fun dozing(): Boolean = powerManager.isDeviceIdleMode

    override fun dozeChanges(): Flow<Unit> = broadcasts(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)

    override fun displayState(displayId: Int?): Int? = displays.getDisplay(displayId ?: Display.DEFAULT_DISPLAY)?.state

    override fun displayChanges(): Flow<Unit> = callbackFlow {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                trySend(Unit)
            }

            override fun onDisplayRemoved(displayId: Int) {
                trySend(Unit)
            }

            override fun onDisplayChanged(displayId: Int) {
                trySend(Unit)
            }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        awaitClose { displays.unregisterDisplayListener(listener) }
    }

    override fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout")
    override fun keepAwake(key: String, cpu: CpuAwake, wifi: WifiAwake, illuminate: Boolean) = synchronized(locks) {
        locks.remove(key)?.let { (wake, wifiLock) ->
            if (wake?.isHeld == true) wake.release()
            if (wifiLock?.isHeld == true) wifiLock.release()
        }
        val level = when (cpu) {
            CpuAwake.ALLOW_SLEEP -> null
            CpuAwake.CPU -> PowerManager.PARTIAL_WAKE_LOCK
            CpuAwake.SCREEN_DIM -> PowerManager.SCREEN_DIM_WAKE_LOCK
            CpuAwake.SCREEN_BRIGHT -> PowerManager.SCREEN_BRIGHT_WAKE_LOCK
            CpuAwake.FULL -> PowerManager.FULL_WAKE_LOCK
        }
        val wake = level?.let {
            val flags = if (illuminate && it != PowerManager.PARTIAL_WAKE_LOCK) it or PowerManager.ACQUIRE_CAUSES_WAKEUP else it
            powerManager.newWakeLock(flags, "FlowPilot:keepAwake").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val wifiMode = when (wifi) {
            WifiAwake.ALLOW_SLEEP -> null
            WifiAwake.HIGH_PERFORMANCE -> WifiManager.WIFI_MODE_FULL_HIGH_PERF
            WifiAwake.LOW_LATENCY ->
                if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        val wifiLock = wifiMode?.let { mode ->
            context.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "FlowPilot:keepAwake")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (wake != null || wifiLock != null) locks[key] = wake to wifiLock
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

    private companion object {
        /** AOSP's sample power profile uses 1000 mAh as a placeholder. */
        const val PLACEHOLDER_CAPACITY = 1000.0
    }
}

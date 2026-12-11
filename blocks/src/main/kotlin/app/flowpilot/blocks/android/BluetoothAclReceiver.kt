package app.flowpilot.blocks.android

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.IntentCompat

/**
 * Remembers which devices have a Bluetooth link (ACL), also while no flow runs: Android delivers
 * ACL_CONNECTED/DISCONNECTED to manifest receivers (implicit broadcast exception, RESEARCH §19).
 * Devices without a profile Android reports (watches, LE devices of other apps) count as connected.
 */
class BluetoothAclReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = BluetoothAclStore(context)
        when (intent.action) {
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF) store.clear()
            }
            BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                store.set(device.address, intent.action == BluetoothDevice.ACTION_ACL_CONNECTED)
            }
        }
    }
}

/** ACL links seen in this boot (a reboot drops them all). */
class BluetoothAclStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("bluetooth_acl", Context.MODE_PRIVATE)
    private val resolver = context.applicationContext.contentResolver

    private fun boot(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)

    @Synchronized
    fun set(address: String, connected: Boolean) {
        val current = connected().toMutableSet()
        if (connected) current += address.uppercase() else current -= address.uppercase()
        prefs.edit().putInt(KEY_BOOT, boot()).putStringSet(KEY_DEVICES, current).apply()
    }

    @Synchronized
    fun connected(): Set<String> {
        if (prefs.getInt(KEY_BOOT, Int.MIN_VALUE) != boot()) return emptySet()
        return prefs.getStringSet(KEY_DEVICES, emptySet()).orEmpty().toSet()
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_DEVICES).apply()
    }

    private companion object {
        const val KEY_BOOT = "boot"
        const val KEY_DEVICES = "devices"
    }
}

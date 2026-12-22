package app.flowpilot.blocks.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.flowpilot.blocks.BluetoothHost
import app.flowpilot.blocks.BluetoothPermissions
import app.flowpilot.blocks.BtAdvertising
import app.flowpilot.blocks.BtConnectionEvent
import app.flowpilot.blocks.BtDevice
import app.flowpilot.blocks.BtProfile
import app.flowpilot.blocks.BtScanFilter
import app.flowpilot.blocks.BtScanMode
import app.flowpilot.blocks.BtConnectedDevices
import app.flowpilot.blocks.GattTarget
import app.flowpilot.blocks.GattTransientFailure
import app.flowpilot.blocks.GattValue
import app.flowpilot.blocks.PrivilegedBtOp
import app.flowpilot.blocks.PrivilegedHost
import app.flowpilot.blocks.PrivilegedState
import app.flowpilot.blocks.ScanThrottle
import app.flowpilot.blocks.retrying
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Bluetooth through BluetoothAdapter, the profile proxies and AudioManager. Calls Android reserves
 * for system apps (switching on/off on 13+, connect, disconnect, unpair, active device, tethering)
 * go through the privileged service when Shizuku is ready, else through reflection, and report
 * failure if Android refuses them (RESEARCH §18.3, §19).
 */
@SuppressLint("MissingPermission") // every call checks the privilege first (requireConnect / requireScan)
class AndroidBluetoothHost(
    private val context: Context,
    private val privileged: PrivilegedHost,
) : BluetoothHost {
    init {
        // reflection on hidden Bluetooth methods (isConnected, removeBond …) is blocked from Android 9 on
        // an Error (not an Exception) where the runtime isn't ART, e.g. in JVM tests
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/")
            } catch (_: Throwable) {
            }
        }
    }

    private val acl = BluetoothAclStore(context)
    private val leThrottle = ScanThrottle()
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter
    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var keepSco: Job? = null

    private fun requireAdapter(): BluetoothAdapter =
        adapter ?: throw BlockFailure("Bluetooth not available", "UnsupportedOperationException")

    private fun requireConnect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.requirePermission(BluetoothPermissions.CONNECT, "connect to paired Bluetooth devices")
        }
    }

    private fun requireScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.requirePermission(BluetoothPermissions.SCAN, "scan for nearby Bluetooth devices")
        } else {
            // up to Android 11 a scan needs the location (RESEARCH §18.2)
            context.requirePermission(Manifest.permission.ACCESS_FINE_LOCATION, "scan for nearby Bluetooth devices")
        }
    }

    private fun privilegedReady() = privileged.state() == PrivilegedState.READY

    /** [op] through the privileged service; null if it isn't ready or failed (then the caller falls back). */
    private suspend fun privilegedOp(op: PrivilegedBtOp, profile: Int = 0, device: BtDevice? = null, flag: Boolean = false): Boolean? {
        if (!privilegedReady()) return null
        return try {
            privileged.bluetooth(op, profile, device?.address?.uppercase(), flag)
        } catch (_: BlockFailure) {
            null
        }
    }

    private fun canConnect() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.hasPermission(BluetoothPermissions.CONNECT)

    private fun BluetoothDevice.toBt(rssi: Double? = null, scanName: String? = null, connectable: Boolean = true, ad: ByteArray? = null) =
        BtDevice(
            address = address,
            name = scanName ?: (if (canConnect()) runCatching { name }.getOrNull() else null),
            deviceClass = if (canConnect()) runCatching { bluetoothClass?.deviceClass }.getOrNull() ?: 0 else 0,
            paired = canConnect() && runCatching { bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false),
            connectable = connectable,
            rssi = rssi,
            advertisement = ad?.let { BtAdvertising.parse(it) },
        )

    private fun remote(device: BtDevice): BluetoothDevice = requireAdapter().getRemoteDevice(device.address.uppercase())

    /** Broadcasts of [actions] as a flow; registered while collected. */
    private fun broadcasts(vararg actions: String): Flow<Intent> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(intent)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun Intent.device(): BluetoothDevice? =
        IntentCompat.getParcelableExtra(this, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    override fun available(): Boolean = adapter != null

    override fun isEnabled(): Boolean = adapter?.isEnabled == true

    override fun enabledChanges(): Flow<Boolean> = broadcasts(BluetoothAdapter.ACTION_STATE_CHANGED)
        .map { it.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) }
        .filter { it == BluetoothAdapter.STATE_ON || it == BluetoothAdapter.STATE_OFF }
        .map { it == BluetoothAdapter.STATE_ON }

    override suspend fun setEnabled(enabled: Boolean) {
        val adapter = requireAdapter()
        if (adapter.isEnabled == enabled) return
        requireConnect()
        if (privilegedReady() && setEnabledPrivileged(enabled)) {
            awaitEnabled(enabled, 15_000) ?: throw BlockFailure("Bluetooth didn't switch ${if (enabled) "on" else "off"}")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            val accepted = if (enabled) adapter.enable() else adapter.disable()
            if (!accepted) throw BlockFailure("Android refused to switch Bluetooth ${if (enabled) "on" else "off"}")
            awaitEnabled(enabled, 15_000) ?: throw BlockFailure("Bluetooth didn't switch ${if (enabled) "on" else "off"}")
            return
        }
        // Android 13+: apps can only ask the user (RESEARCH §18.3)
        val action = if (enabled) BluetoothAdapter.ACTION_REQUEST_ENABLE else ACTION_REQUEST_DISABLE
        try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            throw BlockFailure(NEEDS_PRIVILEGED, "UnsupportedOperationException", e)
        } catch (e: SecurityException) {
            throw BlockFailure(NEEDS_PRIVILEGED, "SecurityException", e)
        }
        awaitEnabled(enabled, 60_000)
            ?: throw BlockFailure("Bluetooth wasn't switched ${if (enabled) "on" else "off"}; the user may have declined")
    }

    /** Shell commands first (they work as the shell user on every version), then the service's own call. */
    private suspend fun setEnabledPrivileged(enabled: Boolean): Boolean {
        val word = if (enabled) "enable" else "disable"
        for (command in listOf(listOf("cmd", "bluetooth_manager", word), listOf("svc", "bluetooth", word))) {
            val result = try {
                privileged.exec(command)
            } catch (_: BlockFailure) {
                continue
            }
            if (result.exitCode == 0 && !result.output.contains("Unknown", ignoreCase = true)) return true
        }
        return privilegedOp(PrivilegedBtOp.SET_ENABLED, flag = enabled) == true
    }

    private suspend fun awaitEnabled(enabled: Boolean, millis: Long): Unit? = withTimeoutOrNull(millis) {
        if (isEnabled() != enabled) enabledChanges().first { it == enabled }
    }

    override fun paired(): List<BtDevice> {
        val adapter = requireAdapter()
        requireConnect()
        return adapter.bondedDevices.orEmpty().map { it.toBt() }
    }

    override fun device(address: String): BtDevice? {
        val adapter = requireAdapter()
        val normalized = address.trim().uppercase()
        if (!BluetoothAdapter.checkBluetoothAddress(normalized)) return null
        return adapter.getRemoteDevice(normalized).toBt()
    }

    override suspend fun connected(): List<BtDevice> {
        val adapter = requireAdapter()
        requireConnect()
        if (!adapter.isEnabled) return emptyList()
        // profiles that list their connected devices, asked at the same time
        val codes = listOfNotNull(
            BluetoothProfile.HEADSET, BluetoothProfile.A2DP,
            HID_HOST.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.P },
            BluetoothProfile.HEARING_AID.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q },
            BluetoothProfile.LE_AUDIO.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
        )
        val profiles = coroutineScope {
            codes.map { code -> async { withProxy(code) { proxy -> proxy.connectedDevices.map { it.address } }.orEmpty() } }
                .awaitAll().flatten()
        } + manager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty().map { it.address }
        // paired devices connected otherwise (hidden isConnected, "unreliable" as Automate says)
        val bonded = adapter.bondedDevices.orEmpty()
        val hidden = bonded.associate { it.address to hiddenBoolean(it, "isConnected") }
        // links the manifest receiver saw (watches, other apps' LE devices)
        val addresses = BtConnectedDevices.merge(profiles, hidden, acl.connected())
        return addresses.map { adapter.getRemoteDevice(it).toBt() }
    }

    override fun connectionEvents(): Flow<BtConnectionEvent> =
        broadcasts(BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED).map { intent ->
            val connected = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
            intent.device()?.let { acl.set(it.address, connected) }
            BtConnectionEvent(intent.device()?.toBt(), connected)
        }

    /** Runs [action] with the proxy of profile [code]; null if Android has no such proxy. */
    private suspend fun <T> withProxy(code: Int, action: suspend (BluetoothProfile) -> T): T? {
        val adapter = requireAdapter()
        val proxy = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<BluetoothProfile?> { cont ->
                val listener = object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        if (cont.isActive) cont.resume(proxy) else adapter.closeProfileProxy(code, proxy)
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit
                }
                if (!adapter.getProfileProxy(context, listener, code) && cont.isActive) cont.resume(null)
            }
        } ?: return null
        return try {
            action(proxy)
        } finally {
            adapter.closeProfileProxy(code, proxy)
        }
    }

    override suspend fun connect(device: BtDevice, profile: BtProfile, wait: Boolean): Boolean {
        requireConnect()
        val remote = remote(device)
        quietly { if (adapter?.isDiscovering == true) adapter?.cancelDiscovery() }
        // one proxy for the call and the wait, so the state isn't asked through a fresh binding each time
        return withProxy(profile.code) { proxy ->
            if (proxy.getConnectionState(remote) == BluetoothProfile.STATE_CONNECTED) return@withProxy true
            val accepted = privilegedOp(PrivilegedBtOp.CONNECT, profile.code, device)
                ?: (hiddenCall(proxy, "connect", remote) == true)
            if (!accepted || !wait) return@withProxy accepted
            withTimeoutOrNull(30_000) {
                while (proxy.getConnectionState(remote) != BluetoothProfile.STATE_CONNECTED) delay(500)
                true
            } ?: false
        } ?: false
    }

    override suspend fun disconnect(device: BtDevice, profile: BtProfile): Boolean {
        requireConnect()
        val remote = remote(device)
        return withProxy(profile.code) { proxy ->
            if (proxy.getConnectionState(remote) == BluetoothProfile.STATE_DISCONNECTED) return@withProxy true
            privilegedOp(PrivilegedBtOp.DISCONNECT, profile.code, device) ?: (hiddenCall(proxy, "disconnect", remote) == true)
        } ?: false
    }

    override suspend fun pair(device: BtDevice): Boolean {
        requireConnect()
        val remote = remote(device)
        if (remote.bondState == BluetoothDevice.BOND_BONDED) return true
        val events = Channel<Int>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.device()?.address == remote.address) {
                    events.trySend(intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR))
                }
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            // a running discovery makes bonding fail on many devices
            quietly { if (adapter?.isDiscovering == true) adapter?.cancelDiscovery() }
            if (!remote.createBond()) return false
            return withTimeoutOrNull(120_000) {
                while (true) {
                    when (events.receive()) {
                        BluetoothDevice.BOND_BONDED -> return@withTimeoutOrNull true
                        BluetoothDevice.BOND_NONE -> return@withTimeoutOrNull false
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                false
            } ?: false
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    override suspend fun unpair(device: BtDevice): Boolean {
        requireConnect()
        val remote = remote(device)
        if (remote.bondState == BluetoothDevice.BOND_NONE) return true
        val removed = privilegedOp(PrivilegedBtOp.REMOVE_BOND, device = device) ?: (hiddenCall(remote, "removeBond") == true)
        if (!removed) return false
        return withTimeoutOrNull(10_000) {
            while (remote.bondState != BluetoothDevice.BOND_NONE) delay(250)
            true
        } ?: false
    }

    override suspend fun scan(mode: BtScanMode, filters: List<BtScanFilter>, connectableOnly: Boolean): List<BtDevice> {
        val adapter = requireAdapter()
        requireScan()
        if (!mode.lowEnergy) return scanClassic(adapter, mode.active)
        // a scan failing to register (error 2, too many scanners) often works a moment later
        return retrying(2, 2_000, { it is ScanStartFailure }) { scanLowEnergy(adapter, mode.active, filters) }
    }

    private suspend fun scanClassic(adapter: BluetoothAdapter, active: Boolean): List<BtDevice> {
        val found = ArrayList<BtDevice>()
        val finished = Channel<Unit>(Channel.CONFLATED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> intent.device()?.let { d ->
                        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                        synchronized(found) {
                            found += d.toBt(
                                rssi = rssi.takeIf { it != Short.MIN_VALUE }?.toDouble(),
                                scanName = intent.getStringExtra(BluetoothDevice.EXTRA_NAME),
                            )
                        }
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> finished.trySend(Unit)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            if (active) {
                if (adapter.isDiscovering) adapter.cancelDiscovery()
                if (!adapter.startDiscovery()) throw BlockFailure("Bluetooth discovery couldn't be started")
                withTimeoutOrNull(30_000) { finished.receive() }
            } else {
                // passive: only hear what other apps' discoveries find (⚠ RESEARCH §18.3)
                delay(CLASSIC_MILLIS)
            }
        } finally {
            context.unregisterReceiver(receiver)
            if (active) quietly { adapter.cancelDiscovery() }
        }
        return synchronized(found) { found.toList() }
    }

    private suspend fun scanLowEnergy(adapter: BluetoothAdapter, active: Boolean, filters: List<BtScanFilter>): List<BtDevice> {
        val scanner = adapter.bluetoothLeScanner ?: throw BlockFailure("Bluetooth disabled", "IllegalStateException")
        val found = ArrayList<BtDevice>()
        var error: Int? = null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                synchronized(found) { found += result.toBt() }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                synchronized(found) { results.forEach { found += it.toBt() } }
            }

            override fun onScanFailed(errorCode: Int) {
                error = errorCode
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(if (active) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_OPPORTUNISTIC)
            .build()
        // hardware filters keep the scan running with the screen off; the block checks every key itself
        val hardware = filters.map { hardwareFilter(it) }.takeIf { list -> list.isNotEmpty() && list.all { it != null } }?.filterNotNull()
        // Android silently ignores the 6th scan start within 30 s; wait instead (RESEARCH §19)
        val wait = synchronized(leThrottle) { leThrottle.waitMillis(System.currentTimeMillis()) }
        if (wait > 0) delay(wait)
        synchronized(leThrottle) { leThrottle.record(System.currentTimeMillis()) }
        scanner.startScan(hardware, settings, callback)
        try {
            delay(LOW_ENERGY_MILLIS)
        } finally {
            quietly { scanner.stopScan(callback) }
        }
        error?.let { code ->
            if (code == ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) throw ScanStartFailure(code)
            throw BlockFailure("Bluetooth LE scan failed (error $code)")
        }
        return synchronized(found) { found.toList() }
    }

    private fun ScanResult.toBt(): BtDevice = device.toBt(
        rssi = rssi.toDouble(),
        scanName = scanRecord?.deviceName,
        connectable = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isConnectable,
        ad = scanRecord?.bytes,
    )

    /** A hardware scan filter for the keys Android can filter by; null if none of them is given. */
    private fun hardwareFilter(f: BtScanFilter): ScanFilter? {
        val b = ScanFilter.Builder()
        var any = false
        f.address?.uppercase()?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }?.let { b.setDeviceAddress(it); any = true }
        f.name?.let { b.setDeviceName(it); any = true }
        f.service?.let { s -> runCatching { ParcelUuid.fromString(s) }.getOrNull()?.let { b.setServiceUuid(it); any = true } }
        f.manufacturerId?.let { b.setManufacturerData(it, ByteArray(0)); any = true }
        if (!any && (f.eddystoneUid != null || f.eddystoneUrl != null)) {
            b.setServiceData(ParcelUuid.fromString(BtAdvertising.uuid16(0xFEAA)), ByteArray(0)); any = true
        }
        if (!any && f.iBeaconUuid != null) {
            b.setManufacturerData(0x004C, ByteArray(0)); any = true
        }
        return if (any) b.build() else null
    }

    override fun discover(): Flow<BtDevice> = callbackFlow {
        val adapter = requireAdapter()
        requireConnect()
        adapter.bondedDevices.orEmpty().forEach { trySend(it.toBt()) }
        val canScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.hasPermission(BluetoothPermissions.SCAN)
        } else {
            context.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothDevice.ACTION_FOUND -> intent.device()?.let { d ->
                        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                        trySend(d.toBt(rssi.takeIf { it != Short.MIN_VALUE }?.toDouble(), intent.getStringExtra(BluetoothDevice.EXTRA_NAME)))
                    }
                    // keep searching while the dialog is open
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> quietly { adapter.startDiscovery() }
                }
            }
        }
        if (canScan) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            quietly { adapter.startDiscovery() }
        }
        awaitClose {
            if (canScan) {
                context.unregisterReceiver(receiver)
                quietly { adapter.cancelDiscovery() }
            }
        }
    }

    override suspend fun gattRead(device: BtDevice, target: GattTarget, notify: Boolean): GattValue? {
        requireConnect()
        val remote = remote(device)
        quietly { if (adapter?.isDiscovering == true) adapter?.cancelDiscovery() }
        // status 133 and friends: close, wait a moment, connect again (RESEARCH §19)
        return retrying(GATT_ATTEMPTS, GATT_PAUSE_MILLIS, { it is GattTransientFailure }) { gattAttempt(remote, target, notify) }
    }

    private suspend fun gattAttempt(remote: BluetoothDevice, target: GattTarget, notify: Boolean): GattValue? {
        val events = Channel<GattEvent>(Channel.UNLIMITED)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                events.trySend(GattEvent.State(status, newState))
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                events.trySend(GattEvent.Discovered(status))
            }

            override fun onCharacteristicRead(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                events.trySend(GattEvent.Value(value, status))
            }

            @Deprecated("Android 12 and older")
            override fun onCharacteristicRead(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                @Suppress("DEPRECATION")
                events.trySend(GattEvent.Value(c.value ?: ByteArray(0), status))
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                events.trySend(GattEvent.Value(value, BluetoothGatt.GATT_SUCCESS))
            }

            @Deprecated("Android 12 and older")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                events.trySend(GattEvent.Value(c.value ?: ByteArray(0), BluetoothGatt.GATT_SUCCESS))
            }

            override fun onDescriptorRead(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) {
                events.trySend(GattEvent.Descriptor(value, status))
            }

            @Deprecated("Android 12 and older")
            override fun onDescriptorRead(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                @Suppress("DEPRECATION")
                events.trySend(GattEvent.Descriptor(d.value ?: ByteArray(0), status))
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                events.trySend(GattEvent.Descriptor(ByteArray(0), status))
            }
        }
        @Suppress("DEPRECATION")
        val gatt = remote.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw BlockFailure("GATT connection failed")
        try {
            suspend fun <T : GattEvent> next(type: Class<T>, millis: Long = 30_000): T {
                val event = withTimeoutOrNull(millis) {
                    var e: GattEvent
                    do {
                        e = events.receive()
                        if (e is GattEvent.State && e.newState == BluetoothProfile.STATE_DISCONNECTED) {
                            throw GattTransientFailure(e.status)
                        }
                    } while (!type.isInstance(e))
                    type.cast(e)
                }
                return event ?: throw BlockFailure("GATT timeout")
            }
            next(GattEvent.State::class.java)
            if (!gatt.discoverServices()) throw BlockFailure("GATT service discovery failed")
            val discovered = next(GattEvent.Discovered::class.java)
            if (discovered.status != BluetoothGatt.GATT_SUCCESS) throw GattTransientFailure(discovered.status)
            val service = gatt.services.filter { it.uuid == target.service }
                .let { list -> target.serviceInstance?.let { id -> list.firstOrNull { it.instanceId == id } } ?: list.firstOrNull() }
                ?: return null
            val characteristic = service.characteristics.filter { it.uuid == target.characteristic }
                .let { list -> target.characteristicInstance?.let { id -> list.firstOrNull { it.instanceId == id } } ?: list.firstOrNull() }
                ?: return null
            // presentation format: format byte, exponent byte (Bluetooth descriptor 0x2904)
            var formatCode: Int? = null
            var exponent = 0
            characteristic.getDescriptor(PRESENTATION_FORMAT)?.let { d ->
                @Suppress("DEPRECATION")
                if (gatt.readDescriptor(d)) {
                    val read = next(GattEvent.Descriptor::class.java)
                    if (read.status == BluetoothGatt.GATT_SUCCESS && read.value.size >= 2) {
                        formatCode = read.value[0].toInt() and 0xFF
                        exponent = read.value[1].toInt()
                    }
                }
            }
            if (notify) {
                if (!gatt.setCharacteristicNotification(characteristic, true)) throw BlockFailure("GATT notification refused")
                val ccc = characteristic.getDescriptor(CLIENT_CONFIG)
                if (ccc != null) {
                    val value = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    } else {
                        BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    }
                    val written = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(ccc, value) == BluetoothGatt.GATT_SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        ccc.value = value
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(ccc)
                    }
                    if (!written) throw BlockFailure("GATT notification refused")
                    next(GattEvent.Descriptor::class.java)
                }
                // wait as long as it takes for the device to notify
                val changed = next(GattEvent.Value::class.java, Long.MAX_VALUE)
                return GattValue(changed.value, formatCode, exponent)
            }
            @Suppress("DEPRECATION")
            if (!gatt.readCharacteristic(characteristic)) throw BlockFailure("GATT read refused")
            val read = next(GattEvent.Value::class.java)
            if (read.status != BluetoothGatt.GATT_SUCCESS) throw BlockFailure("GATT read failed (status ${read.status})")
            return GattValue(read.value, formatCode, exponent)
        } finally {
            quietly { gatt.disconnect() }
            gatt.close()
        }
    }

    private sealed interface GattEvent {
        class State(val status: Int, val newState: Int) : GattEvent
        class Discovered(val status: Int) : GattEvent
        class Value(val value: ByteArray, val status: Int) : GattEvent
        class Descriptor(val value: ByteArray, val status: Int) : GattEvent
    }

    override suspend fun tetheringOn(): Boolean {
        requireConnect()
        privilegedOp(PrivilegedBtOp.TETHERING_ON)?.let { return it }
        return withProxy(PAN) { proxy -> invokeHidden(proxy, "isTetheringOn", emptyArray(), emptyArray()) as? Boolean }
            ?: throw BlockFailure("Android refused to tell the Bluetooth tethering state", "UnsupportedOperationException")
    }

    override suspend fun setTethering(enabled: Boolean) {
        requireConnect()
        if (privilegedOp(PrivilegedBtOp.SET_TETHERING, flag = enabled) == true) return
        val done = withProxy(PAN) { proxy ->
            invokeHidden(proxy, "setBluetoothTethering", arrayOf(Boolean::class.javaPrimitiveType!!), arrayOf(enabled))
            true
        }
        if (done != true) throw BlockFailure("Bluetooth tethering not available", "UnsupportedOperationException")
    }

    override suspend fun setActive(device: BtDevice?, profile: BtProfile): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        requireConnect()
        val remote = device?.let { remote(it) }
        val op = if (device == null) PrivilegedBtOp.CLEAR_ACTIVE else PrivilegedBtOp.SET_ACTIVE
        privilegedOp(op, profile.code, device)?.let { if (it) return true }
        return withProxy(profile.code) { proxy ->
            runCatching {
                invokeHidden(proxy, "setActiveDevice", arrayOf(BluetoothDevice::class.java), arrayOf(remote)) as? Boolean
            }.getOrNull() == true
        } ?: false
    }

    override suspend fun startSco(keepEnabled: Boolean) {
        requireConnect()
        val audio = audio ?: throw BlockFailure("Audio not available", "UnsupportedOperationException")
        keepSco?.cancel()
        connectSco(audio)
        if (keepEnabled) {
            keepSco = scope.launch {
                // whenever SCO stops (a call, another app …), start it again
                while (true) {
                    delay(2_000)
                    if (!scoOn(audio)) quietly { connectSco(audio) }
                }
            }
        }
    }

    private fun scoOn(audio: AudioManager): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    } else {
        @Suppress("DEPRECATION")
        audio.isBluetoothScoOn
    }

    @Suppress("DEPRECATION") // SCO broadcasts: the only way before Android 12
    private suspend fun connectSco(audio: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val sco = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: throw BlockFailure("No Bluetooth headset connected", "IllegalStateException")
            if (!audio.setCommunicationDevice(sco)) throw BlockFailure("Bluetooth SCO couldn't be started")
            withTimeoutOrNull(10_000) { while (!scoOn(audio)) delay(200) }
                ?: throw BlockFailure("Bluetooth SCO didn't connect")
            return
        }
        @Suppress("DEPRECATION")
        if (!audio.isBluetoothScoAvailableOffCall) throw BlockFailure("Bluetooth SCO not supported", "UnsupportedOperationException")
        val connected = withTimeoutOrNull(10_000) {
            broadcasts(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
                .map { it.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR) }
                .first { state ->
                    @Suppress("DEPRECATION")
                    if (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED || state == AudioManager.SCO_AUDIO_STATE_ERROR) {
                        // the sticky broadcast arrives first; start SCO once it is registered
                        audio.startBluetoothSco()
                    }
                    state == AudioManager.SCO_AUDIO_STATE_CONNECTED
                }
        }
        if (connected == null) {
            @Suppress("DEPRECATION")
            audio.stopBluetoothSco()
            throw BlockFailure("Bluetooth SCO didn't connect")
        }
    }

    override fun stopSco() {
        keepSco?.cancel()
        keepSco = null
        val audio = audio ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audio.stopBluetoothSco()
        }
    }

    /** Runs [action], ignoring failures (clean-up calls). */
    private inline fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
        }
    }

    /** Calls a hidden boolean method; null if it is missing or Android refused (SecurityException). */
    private fun hiddenCall(target: Any, method: String, device: BluetoothDevice? = null): Boolean? = runCatching {
        if (device == null) {
            invokeHidden(target, method, emptyArray(), emptyArray())
        } else {
            invokeHidden(target, method, arrayOf(BluetoothDevice::class.java), arrayOf(device))
        } as? Boolean
    }.getOrNull()

    private fun hiddenBoolean(target: Any, method: String): Boolean? = hiddenCall(target, method)

    /** Reflection call that unwraps the exception the method threw (e.g. SecurityException). */
    private fun invokeHidden(target: Any, method: String, types: Array<Class<*>>, args: Array<Any?>): Any? = try {
        target.javaClass.getMethod(method, *types).invoke(target, *args)
    } catch (e: InvocationTargetException) {
        val cause = e.targetException
        throw BlockFailure(cause.message ?: cause.javaClass.simpleName, cause.javaClass.simpleName, cause)
    } catch (e: ReflectiveOperationException) {
        throw BlockFailure("Not supported on this device ($method)", "UnsupportedOperationException", e)
    }

    /** The LE scanner couldn't register the scan; worth another try. */
    private class ScanStartFailure(code: Int) : BlockFailure("Bluetooth LE scan failed (error $code)")

    private companion object {
        const val NEEDS_PRIVILEGED =
            "Android 13+ only lets apps switch Bluetooth with the privileged service or the user's confirmation; " +
                "allow \"Appear on top\" or set up the privileged service in Settings → Privileges"
        const val GATT_ATTEMPTS = 3
        const val GATT_PAUSE_MILLIS = 600L

        /** System-API action of BluetoothAdapter (RESEARCH §18.2), not in the public SDK. */
        const val ACTION_REQUEST_DISABLE = "android.bluetooth.adapter.action.REQUEST_DISABLE"
        const val HID_HOST = 4
        const val PAN = 5
        const val CLASSIC_MILLIS = 12_000L
        const val LOW_ENERGY_MILLIS = 10_000L
        val PRESENTATION_FORMAT: UUID = UUID.fromString(BtAdvertising.uuid16(0x2904))
        val CLIENT_CONFIG: UUID = UUID.fromString(BtAdvertising.uuid16(0x2902))
    }
}

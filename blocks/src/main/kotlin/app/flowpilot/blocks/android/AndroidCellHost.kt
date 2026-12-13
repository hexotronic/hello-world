package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.CellIdentityCdma
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityTdscdma
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoTdscdma
import android.telephony.CellInfoWcdma
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import app.flowpilot.blocks.CellConnection
import app.flowpilot.blocks.CellFormat
import app.flowpilot.blocks.CellHost
import app.flowpilot.blocks.CellTower
import app.flowpilot.blocks.MobileServiceState
import app.flowpilot.blocks.SensorPermissions
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Signal, cells, service state and ringer through TelephonyManager and TelecomManager (RESEARCH §41). */
@SuppressLint("MissingPermission") // checked before use, or SecurityException turned into a BlockFailure
class AndroidCellHost(context: Context) : CellHost {
    private val context = context.applicationContext

    private fun telephony(subscriptionId: Int?): TelephonyManager {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            throw BlockFailure("This device has no telephony", "UnsupportedOperationException")
        }
        val manager = context.getSystemService(TelephonyManager::class.java)
            ?: throw BlockFailure("This device has no telephony", "UnsupportedOperationException")
        return if (subscriptionId == null) manager else manager.createForSubscriptionId(subscriptionId)
    }

    private inline fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw BlockFailure("Android refused to tell the $what: ${e.message}", "SecurityException", e)
    }

    // ---- signal ----

    override fun signalLevel(subscriptionId: Int?): Int? = guarded("signal strength") {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) telephony(subscriptionId).signalStrength?.level else null
    }

    override fun signalChanges(subscriptionId: Int?): Flow<Unit> = callbackFlow {
        val manager = telephony(subscriptionId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                    trySend(Unit)
                }
            }
            manager.registerTelephonyCallback(context.mainExecutor, callback)
            awaitClose { manager.unregisterTelephonyCallback(callback) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                    trySend(Unit)
                }
            }
            @Suppress("DEPRECATION")
            manager.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            awaitClose {
                @Suppress("DEPRECATION")
                manager.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
        }
    }

    // ---- cells ----

    override suspend fun cells(subscriptionId: Int?): List<CellTower> {
        if (!context.hasPermission(SensorPermissions.FINE_LOCATION)) {
            throw BlockFailure("Cell towers need the location privilege", "SecurityException")
        }
        val manager = telephony(subscriptionId)
        val infos: List<CellInfo> = guarded("cell towers") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                withTimeoutOrNull(UPDATE_MILLIS) {
                    suspendCancellableCoroutine { cont ->
                        manager.requestCellInfoUpdate(context.mainExecutor, object : TelephonyManager.CellInfoCallback() {
                            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                if (cont.isActive) cont.resume(cellInfo.toList())
                            }

                            override fun onError(errorCode: Int, detail: Throwable?) {
                                if (cont.isActive) cont.resume(manager.allCellInfo.orEmpty())
                            }
                        })
                    }
                } ?: manager.allCellInfo.orEmpty()
            } else {
                manager.allCellInfo.orEmpty()
            }
        }
        return infos.mapNotNull(::tower).sortedByDescending { it.dbm ?: Int.MIN_VALUE }
    }

    override fun cellChanges(subscriptionId: Int?): Flow<Unit> = callbackFlow {
        val manager = telephony(subscriptionId)
        if (!context.hasPermission(SensorPermissions.FINE_LOCATION)) {
            awaitClose { }
            return@callbackFlow
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CellInfoListener {
                override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {
                    trySend(Unit)
                }
            }
            manager.registerTelephonyCallback(context.mainExecutor, callback)
            awaitClose { manager.unregisterTelephonyCallback(callback) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) {
                    trySend(Unit)
                }
            }
            @Suppress("DEPRECATION")
            manager.listen(listener, PhoneStateListener.LISTEN_CELL_INFO)
            awaitClose {
                @Suppress("DEPRECATION")
                manager.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
        }
    }

    private fun known(value: Int): Long? = value.takeIf { it != Int.MAX_VALUE && it >= 0 }?.toLong()

    private fun known(value: Long): Long? = value.takeIf { it != Long.MAX_VALUE && it >= 0 }

    private fun tower(info: CellInfo): CellTower? {
        val (cell, dbm) = when (info) {
            is CellInfoLte -> info.cellIdentity.let { id: CellIdentityLte ->
                CellFormat.format("lte", known(id.tac), known(id.ci), known(id.pci)) to info.cellSignalStrength.dbm
            }
            is CellInfoGsm -> info.cellIdentity.let { id: CellIdentityGsm ->
                CellFormat.format("gsm", known(id.lac), null, known(id.cid)) to info.cellSignalStrength.dbm
            }
            is CellInfoWcdma -> info.cellIdentity.let { id: CellIdentityWcdma ->
                CellFormat.format("wcdma", known(id.lac), known(id.cid)) to info.cellSignalStrength.dbm
            }
            is CellInfoCdma -> info.cellIdentity.let { id: CellIdentityCdma ->
                CellFormat.format("cdma", known(id.systemId), known(id.networkId), known(id.basestationId)) to info.cellSignalStrength.dbm
            }
            else -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr ->
                    (info.cellIdentity as CellIdentityNr).let { CellFormat.format("nr", known(it.nci)) } to info.cellSignalStrength.dbm
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoTdscdma ->
                    info.cellIdentity.let { id: CellIdentityTdscdma -> CellFormat.format("tdscdma", known(id.lac), known(id.cid)) } to
                        info.cellSignalStrength.dbm
                else -> return null
            }
        }
        val connection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) CellConnection.of(info.cellConnectionStatus) else CellConnection.UNKNOWN
        return CellTower(cell, dbm.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }, connection)
    }

    // ---- service state, preferred network, ringer ----

    override fun serviceState(subscriptionId: Int?): MobileServiceState? = guarded("mobile service state") {
        telephony(subscriptionId).serviceState?.let { MobileServiceState.of(it.state) }
    }

    override fun preferredNetwork(subscriptionId: Int?): Int? {
        // the global setting is readable up to Android 11; since then only the privileged service knows ⚠
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return null
        val resolver = context.contentResolver
        return runCatching {
            val suffix = subscriptionId?.toString().orEmpty()
            Settings.Global.getInt(resolver, "preferred_network_mode$suffix")
        }.recoverCatching {
            Settings.Global.getInt(resolver, "preferred_network_mode")
        }.getOrNull()
    }

    override fun silenceRinger(): Boolean = runCatching {
        context.getSystemService(TelecomManager::class.java)?.silenceRinger() != null
    }.getOrDefault(false)

    private companion object {
        const val UPDATE_MILLIS = 10_000L
    }
}

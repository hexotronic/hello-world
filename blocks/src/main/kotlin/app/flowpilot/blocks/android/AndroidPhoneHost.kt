package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.CallEvent
import app.flowpilot.blocks.CallState
import app.flowpilot.blocks.OperatorInfo
import app.flowpilot.blocks.PhoneHost
import app.flowpilot.blocks.PhonePermissions
import app.flowpilot.blocks.SimInfo
import app.flowpilot.blocks.SubscriptionUsage
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Throws a BlockFailure naming the privilege if [permission] is not granted. */
internal fun Context.requirePermission(permission: String, privilege: String) {
    if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
        throw BlockFailure("Missing privilege \"$privilege\"", "SecurityException")
    }
}

internal fun Context.hasPermission(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Subscription id a phone-state or SMS broadcast came through, if the device reports it. */
internal fun Intent.subscriptionExtra(): Int? {
    val id = getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        ?: getIntExtra("subscription", SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    return id.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
}

/** Starts an activity from the flow; outside the app this needs the "appear on top" privilege. */
internal fun Context.startFromFlow(intent: Intent, what: String) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: android.content.ActivityNotFoundException) {
        throw BlockFailure("No app found to $what", "ActivityNotFoundException")
    }
}

/** Telephony through TelephonyManager, TelecomManager and SubscriptionManager (RESEARCH §15). */
class AndroidPhoneHost(context: Context) : PhoneHost {
    private val context = context.applicationContext
    private val telephony get() = context.getSystemService(TelephonyManager::class.java) ?: noTelephony()
    private val telecom get() = context.getSystemService(TelecomManager::class.java) ?: noTelephony()
    private val subscriptionManager get() = context.getSystemService(SubscriptionManager::class.java) ?: noTelephony()
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { main.post(it) }

    private fun noTelephony(): Nothing = throw BlockFailure("This device has no telephony", "UnsupportedOperationException")

    private fun telephonyFor(subscriptionId: Int?): TelephonyManager {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) noTelephony()
        return if (subscriptionId == null) telephony else telephony.createForSubscriptionId(subscriptionId)
    }

    @SuppressLint("MissingPermission")
    override fun callState(subscriptionId: Int?): CallState {
        context.requirePermission(PhonePermissions.READ_PHONE_STATE, "read phone status and identity")
        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyFor(subscriptionId).callStateForSubscription
        } else {
            @Suppress("DEPRECATION")
            telephonyFor(subscriptionId).callState
        }
        return when (state) {
            TelephonyManager.CALL_STATE_RINGING -> CallState.RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> CallState.OFFHOOK
            else -> CallState.IDLE
        }
    }

    /**
     * ACTION_PHONE_STATE_CHANGED carries the number only with "read call log"; Android then sends
     * each change twice, once without the number, which is dropped (RESEARCH §15).
     */
    override fun callEvents(): Flow<CallEvent> = callbackFlow {
        context.requirePermission(PhonePermissions.READ_PHONE_STATE, "read phone status and identity")
        val withNumbers = context.hasPermission(PhonePermissions.READ_CALL_LOG)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                @Suppress("DEPRECATION")
                val numberKey = TelephonyManager.EXTRA_INCOMING_NUMBER
                if (withNumbers && !intent.hasExtra(numberKey)) return
                val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                    TelephonyManager.EXTRA_STATE_RINGING -> CallState.RINGING
                    TelephonyManager.EXTRA_STATE_OFFHOOK -> CallState.OFFHOOK
                    TelephonyManager.EXTRA_STATE_IDLE -> CallState.IDLE
                    else -> return
                }
                val number = if (withNumbers) intent.getStringExtra(numberKey).orEmpty() else null
                trySend(CallEvent(state, number, intent.subscriptionExtra()))
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override fun sameNumber(a: String, b: String): Boolean {
        @Suppress("DEPRECATION")
        return PhoneNumberUtils.compare(a, b)
    }

    override fun isEmergencyNumber(number: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            telephony.isEmergencyNumber(number)
        } else {
            @Suppress("DEPRECATION")
            PhoneNumberUtils.isEmergencyNumber(number)
        }
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    private fun accountFor(subscriptionId: Int?): PhoneAccountHandle? {
        if (subscriptionId == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!context.hasPermission(PhonePermissions.READ_PHONE_STATE)) return null
        return runCatching { telephony.createForSubscriptionId(subscriptionId).phoneAccountHandle }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    override fun placeCall(number: String, subscriptionId: Int?) {
        context.requirePermission(PhonePermissions.CALL_PHONE, "make phone calls")
        val extras = Bundle()
        accountFor(subscriptionId)?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        telecom.placeCall(Uri.fromParts("tel", number, null), extras)
    }

    override fun dial(number: String, subscriptionId: Int?) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
        accountFor(subscriptionId)?.let { intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        context.startFromFlow(intent, "dial a number")
    }

    @SuppressLint("MissingPermission")
    override fun endCall(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw BlockFailure("Call end needs Android 9+", "UnsupportedOperationException")
        context.requirePermission(PhonePermissions.ANSWER_PHONE_CALLS, "answer phone calls")
        @Suppress("DEPRECATION")
        return telecom.endCall()
    }

    @SuppressLint("MissingPermission")
    override fun answerCall() {
        context.requirePermission(PhonePermissions.ANSWER_PHONE_CALLS, "answer phone calls")
        @Suppress("DEPRECATION")
        telecom.acceptRingingCall()
    }

    @SuppressLint("MissingPermission")
    override suspend fun ussd(request: String, subscriptionId: Int?): String {
        context.requirePermission(PhonePermissions.CALL_PHONE, "make phone calls")
        val manager = telephonyFor(subscriptionId)
        return suspendCancellableCoroutine { cont ->
            manager.sendUssdRequest(request, object : TelephonyManager.UssdResponseCallback() {
                override fun onReceiveUssdResponse(telephonyManager: TelephonyManager, request: String, response: CharSequence) {
                    if (cont.isActive) cont.resume(response.toString())
                }

                override fun onReceiveUssdResponseFailed(telephonyManager: TelephonyManager, request: String, failureCode: Int) {
                    val reason = if (failureCode == TelephonyManager.USSD_ERROR_SERVICE_UNAVAIL) "service unavailable" else "code $failureCode"
                    if (cont.isActive) cont.resumeWithException(BlockFailure("USSD request failed: $reason", "UssdException"))
                }
            }, main)
        }
    }

    override fun operator(subscriptionId: Int?): OperatorInfo {
        val manager = telephonyFor(subscriptionId)
        return OperatorInfo(
            name = manager.networkOperatorName?.takeIf { it.isNotEmpty() },
            code = manager.networkOperator?.takeIf { it.isNotEmpty() },
            countryCode = manager.networkCountryIso?.takeIf { it.isNotEmpty() },
        )
    }

    override fun roaming(subscriptionId: Int?): Boolean = telephonyFor(subscriptionId).isNetworkRoaming

    override fun serviceChanges(subscriptionId: Int?): Flow<Unit> = callbackFlow {
        val manager = telephonyFor(subscriptionId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                override fun onServiceStateChanged(serviceState: ServiceState) {
                    trySend(Unit)
                }
            }
            manager.registerTelephonyCallback(mainExecutor, callback)
            awaitClose { manager.unregisterTelephonyCallback(callback) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onServiceStateChanged(serviceState: ServiceState?) {
                    trySend(Unit)
                }
            }
            main.post {
                @Suppress("DEPRECATION")
                manager.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE)
            }
            awaitClose {
                @Suppress("DEPRECATION")
                manager.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun subscriptions(): List<SimInfo> {
        context.requirePermission(PhonePermissions.READ_PHONE_STATE, "read phone status and identity")
        return subscriptionManager.activeSubscriptionInfoList.orEmpty()
            .map { SimInfo(it.subscriptionId, it.simSlotIndex, it.displayName?.toString() ?: "SIM ${it.simSlotIndex + 1}", null) }
            .sortedBy { it.slot }
    }

    override fun defaultSubscription(usage: SubscriptionUsage): Int? {
        val id = when (usage) {
            SubscriptionUsage.GENERIC -> SubscriptionManager.getDefaultSubscriptionId()
            SubscriptionUsage.VOICE -> SubscriptionManager.getDefaultVoiceSubscriptionId()
            SubscriptionUsage.SMS -> SubscriptionManager.getDefaultSmsSubscriptionId()
            SubscriptionUsage.DATA -> SubscriptionManager.getDefaultDataSubscriptionId()
        }
        return id.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    }

    override fun defaultSubscriptionChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED)
            addAction(SubscriptionManager.ACTION_DEFAULT_SMS_SUBSCRIPTION_CHANGED)
            // not public API, but sent by AOSP for voice and data defaults
            addAction("android.intent.action.ACTION_DEFAULT_VOICE_SUBSCRIPTION_CHANGED")
            addAction("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() {
                trySend(Unit)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            subscriptionManager.addOnSubscriptionsChangedListener(mainExecutor, listener)
        } else {
            main.post {
                @Suppress("DEPRECATION")
                subscriptionManager.addOnSubscriptionsChangedListener(listener)
            }
        }
        awaitClose {
            context.unregisterReceiver(receiver)
            subscriptionManager.removeOnSubscriptionsChangedListener(listener)
        }
    }
}

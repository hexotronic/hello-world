package app.flowpilot.blocks.android

import android.content.Context
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.lang.reflect.Method

/**
 * Telephony calls of the privileged service (RESEARCH §41). The shell user holds
 * MODIFY_PHONE_STATE and READ_PRIVILEGED_PHONE_STATE; the methods are system or hidden APIs,
 * reached by reflection.
 */
internal object PrivilegedTelephony {
    /** TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER. */
    private const val REASON_USER = 0

    private fun context(context: Context?) = context ?: PrivilegedSystem.systemContext()

    private fun telephony(context: Context?, subscriptionId: Int?): TelephonyManager {
        val manager = context(context).getSystemService(TelephonyManager::class.java) ?: error("No telephony")
        return if (subscriptionId == null) manager else manager.createForSubscriptionId(subscriptionId)
    }

    private fun method(type: Class<*>, name: String, vararg params: Class<*>): Method? =
        runCatching { type.getMethod(name, *params) }.getOrNull()

    private val raf: Class<*> by lazy { Class.forName("android.telephony.RadioAccessFamily") }

    /** RILConstants code of the preferred (allowed) network types. */
    fun preferredNetwork(context: Context?, subscriptionId: Int?): Int {
        val manager = telephony(context, subscriptionId)
        val bits: Long = when {
            Build.VERSION.SDK_INT >= 31 ->
                method(TelephonyManager::class.java, "getAllowedNetworkTypesForReason", Int::class.javaPrimitiveType!!)!!
                    .invoke(manager, REASON_USER) as Long
            Build.VERSION.SDK_INT >= 29 ->
                method(TelephonyManager::class.java, "getPreferredNetworkTypeBitmask")!!.invoke(manager) as Long
            else -> {
                val sub = subscriptionId ?: SubscriptionManager.getDefaultSubscriptionId()
                return method(TelephonyManager::class.java, "getPreferredNetworkType", Int::class.javaPrimitiveType!!)!!
                    .invoke(manager, sub) as Int
            }
        }
        return method(raf, "getNetworkTypeFromRaf", Int::class.javaPrimitiveType!!)!!.invoke(null, bits.toInt()) as Int
    }

    /** Sets the preferred network; [mode] -1 = the device default (RILConstants.PREFERRED_NETWORK_MODE). */
    fun setPreferredNetwork(context: Context?, subscriptionId: Int?, mode: Int) {
        val code = if (mode >= 0) mode else {
            Class.forName("com.android.internal.telephony.RILConstants").getField("PREFERRED_NETWORK_MODE").getInt(null)
        }
        val manager = telephony(context, subscriptionId)
        if (Build.VERSION.SDK_INT < 29) {
            val sub = subscriptionId ?: SubscriptionManager.getDefaultSubscriptionId()
            val ok = method(TelephonyManager::class.java, "setPreferredNetworkType", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)!!
                .invoke(manager, sub, code) as Boolean
            check(ok) { "Android refused the network type" }
            return
        }
        val bits = (method(raf, "getRafFromNetworkType", Int::class.javaPrimitiveType!!)!!.invoke(null, code) as Int).toLong()
        check(bits != 0L) { "Unknown network type $code" }
        if (Build.VERSION.SDK_INT >= 31) {
            method(TelephonyManager::class.java, "setAllowedNetworkTypesForReason", Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)!!
                .invoke(manager, REASON_USER, bits)
        } else {
            val ok = method(TelephonyManager::class.java, "setPreferredNetworkTypeBitmask", Long::class.javaPrimitiveType!!)!!
                .invoke(manager, bits) as Boolean
            check(ok) { "Android refused the network type" }
        }
    }

    fun silenceRinger(context: Context?) {
        val telecom = context(context).getSystemService(TelecomManager::class.java) ?: error("No telecom service")
        telecom.silenceRinger()
    }

    /** Sets the default subscription for "voice", "sms" or "data". */
    fun setDefaultSubscription(context: Context?, usage: String, subscriptionId: Int) {
        val manager = context(context).getSystemService(SubscriptionManager::class.java) ?: error("No subscription service")
        val names = when (usage) {
            "voice" -> listOf("setDefaultVoiceSubscriptionId", "setDefaultVoiceSubId")
            "sms" -> listOf("setDefaultSmsSubId")
            "data" -> listOf("setDefaultDataSubId")
            else -> error("Unknown usage $usage")
        }
        val setter = names.firstNotNullOfOrNull { method(SubscriptionManager::class.java, it, Int::class.javaPrimitiveType!!) }
            ?: error("This Android version can't set the default $usage SIM")
        setter.invoke(manager, subscriptionId)
    }

    /** Enables or disables a subscription (SIM). */
    fun setSubscriptionEnabled(context: Context?, subscriptionId: Int, enabled: Boolean) {
        val manager = context(context).getSystemService(SubscriptionManager::class.java) ?: error("No subscription service")
        val bool = Boolean::class.javaPrimitiveType!!
        val int = Int::class.javaPrimitiveType!!
        method(SubscriptionManager::class.java, "setSubscriptionEnabled", int, bool)?.let {
            val ok = it.invoke(manager, subscriptionId, enabled)
            check(ok != false) { "Android refused to change the SIM" }
            return
        }
        method(SubscriptionManager::class.java, "setUiccApplicationsEnabled", int, bool)?.let {
            it.invoke(manager, subscriptionId, enabled)
            return
        }
        error("This Android version can't enable or disable SIMs")
    }
}

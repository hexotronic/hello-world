package app.flowpilot.blocks

import kotlinx.coroutines.flow.Flow

/** Call state of the device (TelephonyManager.CALL_STATE_*). */
enum class CallState(val id: String, val label: String) {
    IDLE("idle", "Idle"),
    RINGING("ringing", "Ringing"),
    OFFHOOK("offhook", "Off-hook"),
}

/**
 * A change of the call state. [number] is the caller (incoming) or called number (outgoing) when
 * known, "" for a hidden caller, null without the "read call log" privilege.
 */
data class CallEvent(val state: CallState, val number: String?, val subscriptionId: Int?)

/** The registered mobile network operator. */
data class OperatorInfo(val name: String?, val code: String?, val countryCode: String?)

/** An active SIM card / subscription. [slot] counts from 0. */
data class SimInfo(val subscriptionId: Int, val slot: Int, val name: String, val number: String?)

/** What a default subscription is used for (SubscriptionManager.getDefault*SubscriptionId). */
enum class SubscriptionUsage(val id: String, val label: String) {
    GENERIC("generic", "Generic"),
    VOICE("voice", "Voice calls"),
    SMS("sms", "SMS"),
    DATA("data", "Mobile data"),
}

/**
 * Telephony services of package 3. Methods that need a privilege throw
 * [app.flowpilot.engine.BlockFailure] naming it when it is missing.
 */
interface PhoneHost {
    /** Current call state of [subscriptionId] (null = default subscription). */
    fun callState(subscriptionId: Int?): CallState

    /**
     * Call state changes from the moment of collection. Duplicate broadcasts of Android are
     * removed: with the "read call log" privilege only events with a number are emitted.
     */
    fun callEvents(): Flow<CallEvent>

    /** True if [a] and [b] denote the same phone number (formatting and prefixes ignored). */
    fun sameNumber(a: String, b: String): Boolean

    fun isEmergencyNumber(number: String): Boolean

    /** Calls [number] without user interaction ("make phone calls" privilege). */
    fun placeCall(number: String, subscriptionId: Int?)

    /** Opens the phone app with [number] entered, without calling. */
    fun dial(number: String, subscriptionId: Int?)

    /** Ends the ongoing or rejects the ringing call; false if there was none. */
    fun endCall(): Boolean

    /** Answers the ringing call. */
    fun answerCall()

    /** Sends a USSD request and suspends until the operator's response. */
    suspend fun ussd(request: String, subscriptionId: Int?): String

    fun operator(subscriptionId: Int?): OperatorInfo

    fun roaming(subscriptionId: Int?): Boolean

    /** Emits when operator or roaming of [subscriptionId] may have changed. */
    fun serviceChanges(subscriptionId: Int?): Flow<Unit>

    /** Active SIM cards, ordered by slot. */
    fun subscriptions(): List<SimInfo>

    /** Default subscription id for [usage], or null if there is none. */
    fun defaultSubscription(usage: SubscriptionUsage): Int?

    /** Emits when a default subscription may have changed. */
    fun defaultSubscriptionChanges(): Flow<Unit>
}

/** An incoming or outgoing SMS. [sentMillis] is null if unknown. */
data class SmsMessage(val number: String, val subscriptionId: Int?, val text: String?, val sentMillis: Long?)

/** What SMS send waits for. */
enum class SmsWait { NONE, SENT, DELIVERED }

/** SMS and e-mail services of package 3. */
interface MessagingHost {
    /** Splits [message] into the parts of a multipart SMS. */
    fun divide(message: String): List<String>

    /**
     * Sends [parts] as one (multipart) SMS. With [wait] SENT or DELIVERED suspends until every
     * part reached that state; throws [app.flowpilot.engine.BlockFailure] if sending failed.
     */
    suspend fun sendSms(number: String, subscriptionId: Int?, parts: List<String>, wait: SmsWait)

    /** Incoming SMS from the moment of collection. */
    fun received(): Flow<SmsMessage>

    /** SMS sent by any app from the moment of collection ("send and view SMS" privilege). */
    fun sent(): Flow<SmsMessage>

    /** Opens the messaging app with an SMS to send. */
    fun composeSms(number: String?, message: String?, packageName: String?)

    /** Opens the e-mail app with a message to send. */
    fun composeEmail(to: List<String>, cc: List<String>, bcc: List<String>, subject: String?, body: String?, packageName: String?)

    /**
     * Sends the MMS [pdu] (an m-send-req, see [MmsPdu]) and suspends until the carrier took it;
     * throws [app.flowpilot.engine.BlockFailure] if sending failed or it's too big for the carrier.
     */
    suspend fun sendMms(pdu: ByteArray, subscriptionId: Int?)

    /** Opens the messaging app with an MMS to send; [attachment] is a file of type [mimeType]. */
    fun composeMms(number: String?, subject: String?, message: String?, attachment: java.io.File?, mimeType: String?, packageName: String?)
}

/** What a safety limit counts. */
enum class LimitKind(val label: String) {
    CALL("Outgoing call limit"),
    SMS("SMS sent limit"),
}

/**
 * Safety limits of outgoing calls and SMS (Automate settings → Safety, video V2: "Max 10 calls in
 * 12 hours", "Max 10 SMS in 12 hours"). Protects against flows that call or text in a loop.
 */
fun interface SafetyLimits {
    /** Reserves [count] uses; returns false and reserves nothing if that would exceed the limit. */
    fun tryAcquire(kind: LimitKind, count: Int): Boolean
}

/** Everything the blocks of package 3 "Telephony & Messaging" need from the platform. */
data class PhoneHosts(
    val phone: PhoneHost,
    val messaging: MessagingHost,
    val limits: SafetyLimits,
    val cells: CellHost,
)

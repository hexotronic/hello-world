package app.flowpilot.blocks.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.flowpilot.blocks.MessagingHost
import app.flowpilot.blocks.PhonePermissions
import app.flowpilot.blocks.SmsMessage
import app.flowpilot.blocks.SmsWait
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** SMS through SmsManager and the SMS provider; compose intents for SMS and e-mail (RESEARCH §15). */
class AndroidMessagingHost(context: Context) : MessagingHost {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val requestCodes = AtomicInteger(0x5300)

    private fun smsManager(subscriptionId: Int?): SmsManager {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(SmsManager::class.java)
                ?: throw BlockFailure("This device can't send SMS", "UnsupportedOperationException")
            return if (subscriptionId == null) manager else manager.createForSubscriptionId(subscriptionId)
        }
        @Suppress("DEPRECATION")
        return if (subscriptionId == null) SmsManager.getDefault() else SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
    }

    override fun divide(message: String): List<String> =
        if (message.isEmpty()) emptyList() else smsManager(null).divideMessage(message).orEmpty().ifEmpty { listOf(message) }

    override suspend fun sendSms(number: String, subscriptionId: Int?, parts: List<String>, wait: SmsWait) {
        context.requirePermission(PhonePermissions.SEND_SMS, "send and view SMS messages")
        val manager = smsManager(subscriptionId)
        if (wait == SmsWait.NONE) {
            manager.sendMultipartTextMessage(number, null, ArrayList(parts), null, null)
            return
        }
        val token = UUID.randomUUID().toString()
        val sentAction = "app.flowpilot.SMS_SENT.$token"
        val deliveredAction = "app.flowpilot.SMS_DELIVERED.$token"
        val done = CompletableDeferred<Unit>()
        var sent = 0
        var delivered = 0
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    sentAction -> if (resultCode != Activity.RESULT_OK) {
                        done.completeExceptionally(BlockFailure("SMS send failed: ${sendError(resultCode)}", "SmsException"))
                    } else if (++sent == parts.size && wait == SmsWait.SENT) {
                        done.complete(Unit)
                    }
                    deliveredAction -> if (++delivered == parts.size) done.complete(Unit)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(sentAction)
            addAction(deliveredAction)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            fun pending(action: String) = PendingIntent.getBroadcast(
                context, requestCodes.incrementAndGet(), Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
            )
            val sentIntents = ArrayList(parts.map { pending(sentAction) })
            val deliveredIntents = if (wait == SmsWait.DELIVERED) ArrayList(parts.map { pending(deliveredAction) }) else null
            manager.sendMultipartTextMessage(number, null, ArrayList(parts), sentIntents, deliveredIntents)
            done.await()
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun sendError(code: Int) = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE -> "no service"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "radio off"
        SmsManager.RESULT_ERROR_NULL_PDU -> "invalid message"
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "generic failure"
        else -> "error code $code"
    }

    /** SMS_RECEIVED is only accepted from senders holding BROADCAST_SMS, i.e. the system. */
    override fun received(): Flow<SmsMessage> = callbackFlow {
        context.requirePermission(PhonePermissions.RECEIVE_SMS, "send and view SMS messages")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
                val first = parts.firstOrNull() ?: return
                val text = parts.mapNotNull { it.messageBody }.joinToString("").ifEmpty { null }
                trySend(SmsMessage(first.originatingAddress.orEmpty(), intent.subscriptionExtra(), text, first.timestampMillis))
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
            Manifest.permission.BROADCAST_SMS, null, ContextCompat.RECEIVER_EXPORTED,
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }

    /** New rows of type "sent" in the SMS provider, seen through a content observer. */
    @SuppressLint("Range")
    override fun sent(): Flow<SmsMessage> = callbackFlow {
        context.requirePermission(PhonePermissions.READ_SMS, "send and view SMS messages")
        val resolver = context.contentResolver
        val uri = Telephony.Sms.Sent.CONTENT_URI
        fun maxId(): Long = resolver.query(uri, arrayOf(Telephony.Sms._ID), null, null, "${Telephony.Sms._ID} DESC")?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        } ?: 0L
        var last = maxId()
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, changed: Uri?) {
                val columns = arrayOf(
                    Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE_SENT,
                    Telephony.Sms.DATE, Telephony.Sms.SUBSCRIPTION_ID,
                )
                try {
                    resolver.query(uri, columns, "${Telephony.Sms._ID} > ?", arrayOf(last.toString()), "${Telephony.Sms._ID} ASC")?.use { c ->
                        while (c.moveToNext()) {
                            last = maxOf(last, c.getLong(0))
                            val sentAt = c.getLong(3).takeIf { it > 0 } ?: c.getLong(4).takeIf { it > 0 }
                            val subscription = c.getInt(5).takeIf { it >= 0 }
                            trySend(SmsMessage(c.getString(1).orEmpty(), subscription, c.getString(2), sentAt))
                        }
                    }
                } catch (_: SecurityException) {
                    // privilege revoked while waiting: the block keeps waiting, as Automate does
                }
            }
        }
        resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    override fun composeSms(number: String?, message: String?, packageName: String?) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number.orEmpty())))
        message?.let { intent.putExtra("sms_body", it) }
        packageName?.takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
        context.startFromFlow(intent, "compose an SMS")
    }

    override fun composeEmail(to: List<String>, cc: List<String>, bcc: List<String>, subject: String?, body: String?, packageName: String?) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        if (to.isNotEmpty()) intent.putExtra(Intent.EXTRA_EMAIL, to.toTypedArray())
        if (cc.isNotEmpty()) intent.putExtra(Intent.EXTRA_CC, cc.toTypedArray())
        if (bcc.isNotEmpty()) intent.putExtra(Intent.EXTRA_BCC, bcc.toTypedArray())
        subject?.let { intent.putExtra(Intent.EXTRA_SUBJECT, it) }
        body?.let { intent.putExtra(Intent.EXTRA_TEXT, it) }
        packageName?.takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
        context.startFromFlow(intent, "compose an e-mail")
    }

    /** The PDU goes to the phone process as a FileProvider URI of a file in the cache (RESEARCH §45). */
    override suspend fun sendMms(pdu: ByteArray, subscriptionId: Int?) {
        context.requirePermission(PhonePermissions.SEND_SMS, "send and view SMS messages")
        val manager = smsManager(subscriptionId)
        // the carrier's limit; 0 or missing = unknown
        val max = runCatching {
            @Suppress("DEPRECATION")
            manager.carrierConfigValues.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE)
        }.getOrDefault(0)
        if (max > 0 && pdu.size > max) {
            throw BlockFailure("The MMS is ${pdu.size / 1024} KB, the carrier allows ${max / 1024} KB", "MmsException")
        }
        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File(dir, UUID.randomUUID().toString() + ".pdu")
        file.writeBytes(pdu)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val action = "app.flowpilot.MMS_SENT.${file.nameWithoutExtension}"
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (resultCode == Activity.RESULT_OK) {
                    done.complete(Unit)
                } else {
                    done.completeExceptionally(BlockFailure("MMS send failed: ${mmsError(resultCode)}", "MmsException"))
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            context.grantUriPermission(PHONE_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val sent = PendingIntent.getBroadcast(
                context, requestCodes.incrementAndGet(), Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
            )
            manager.sendMultimediaMessage(context, uri, null, null, sent)
            done.await()
        } finally {
            context.unregisterReceiver(receiver)
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            file.delete()
        }
    }

    private fun mmsError(code: Int) = when (code) {
        SmsManager.MMS_ERROR_INVALID_APN -> "invalid APN"
        SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS -> "can't connect to the MMS server"
        SmsManager.MMS_ERROR_HTTP_FAILURE -> "HTTP failure"
        SmsManager.MMS_ERROR_IO_ERROR -> "I/O error"
        SmsManager.MMS_ERROR_RETRY -> "temporary failure, retry"
        SmsManager.MMS_ERROR_CONFIGURATION_ERROR -> "carrier configuration error"
        SmsManager.MMS_ERROR_NO_DATA_NETWORK -> "no mobile data network"
        else -> "error code $code"
    }

    override fun composeMms(number: String?, subject: String?, message: String?, attachment: File?, mimeType: String?, packageName: String?) {
        val intent = if (attachment != null) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", attachment)
            Intent(Intent.ACTION_SEND).setType(mimeType ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .also { i -> number?.let { i.putExtra("address", it) } }
        } else {
            Intent(Intent.ACTION_SENDTO, Uri.parse("mmsto:" + Uri.encode(number.orEmpty())))
        }
        message?.let {
            intent.putExtra("sms_body", it)
            intent.putExtra(Intent.EXTRA_TEXT, it)
        }
        subject?.let {
            intent.putExtra("subject", it)
            intent.putExtra(Intent.EXTRA_SUBJECT, it)
        }
        // default: the default messaging app, not a chooser
        (packageName?.takeIf { it.isNotBlank() } ?: Telephony.Sms.getDefaultSmsPackage(context))?.let { intent.setPackage(it) }
        context.startFromFlow(intent, "compose an MMS")
    }

    private companion object {
        /** Process that runs the MMS service and reads the PDU. */
        const val PHONE_PACKAGE = "com.android.phone"
    }
}

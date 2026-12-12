package app.flowpilot.blocks.android

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import app.flowpilot.blocks.NdefCodec
import app.flowpilot.blocks.NdefRecordData
import app.flowpilot.blocks.NfcContent
import app.flowpilot.blocks.NfcHub
import app.flowpilot.blocks.NfcTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Connects [NfcHub] to Android's tag dispatch (RESEARCH §40): FlowPilot tags always reach
 * [NfcTagActivity]; other tags only while a fiber waits for any tag, through the alias
 * [ANY_TAG_ALIAS] that is enabled just for that time.
 */
object AndroidNfc {
    private const val ANY_TAG_ALIAS = "app.flowpilot.blocks.android.NfcAnyTagActivity"
    private var installed = false

    fun install(context: Context, hub: NfcHub = NfcHub.shared) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            hub.anyWaiting.map { it > 0 }.distinctUntilChanged().collect { on -> setAnyTags(app, on) }
        }
    }

    private fun setAnyTags(context: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        runCatching {
            context.packageManager.setComponentEnabledSetting(ComponentName(context.packageName, ANY_TAG_ALIAS), state, PackageManager.DONT_KILL_APP)
        }
    }

    /** The NDEF records of a dispatched tag intent, or of the tag's cached message. */
    fun records(intent: Intent, tag: Tag?): List<NdefRecordData>? {
        val messages: Array<out Parcelable>? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
        }
        val message = messages?.firstOrNull() as? NdefMessage
            ?: tag?.let { runCatching { Ndef.get(it)?.cachedNdefMessage }.getOrNull() }
            ?: return null
        return runCatching { NdefCodec.decode(message.toByteArray()) }.getOrNull()
    }

    fun tag(intent: Intent): Tag? = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
    }
}

/**
 * Receives scanned tags from Android (NDEF_DISCOVERED for FlowPilot tags; TECH/TAG_DISCOVERED
 * through the any-tag alias) and hands them to the waiting fibers. Shows nothing.
 */
class NfcTagActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent?) {
        if (intent == null) return
        if (intent.action !in ACTIONS) return
        val tag = AndroidNfc.tag(intent)
        val id = tag?.id ?: intent.getByteArrayExtra(NfcAdapter.EXTRA_ID) ?: ByteArray(0)
        NfcHub.shared.deliver(NfcTag(NfcContent.hex(id), AndroidNfc.records(intent, tag)))
    }

    private companion object {
        val ACTIONS = setOf(NfcAdapter.ACTION_NDEF_DISCOVERED, NfcAdapter.ACTION_TECH_DISCOVERED, NfcAdapter.ACTION_TAG_DISCOVERED)
    }
}

package app.flowpilot.blocks.android

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.widget.Toast
import app.flowpilot.blocks.AssistContext
import app.flowpilot.blocks.EntryHub
import app.flowpilot.blocks.EntryKind
import app.flowpilot.blocks.EntryOffer
import app.flowpilot.blocks.ProcessTextRequest
import app.flowpilot.expression.Value

/** Lets the user pick one of the waiting fibers of [kind]; [onPicked] gets the offer (RESEARCH §35). */
internal object EntryChooser {
    private const val DIALOG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert

    fun offers(context: Context, kind: EntryKind): List<EntryOffer> {
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        return EntryHub.shared.offers(kind, locked)
    }

    fun choose(context: Context, offers: List<EntryOffer>, onPicked: (EntryOffer?) -> Unit) {
        when (offers.size) {
            0 -> onPicked(null)
            1 -> onPicked(offers.single())
            else -> {
                val labels = offers.map { if (it.title == it.flowTitle) it.title else "${it.title} — ${it.flowTitle}" }
                var picked = false
                AlertDialog.Builder(context, DIALOG_THEME)
                    .setTitle("FlowPilot")
                    .setItems(labels.toTypedArray()) { _, which ->
                        picked = true
                        onPicked(offers[which])
                    }
                    .setOnDismissListener { if (!picked) onPicked(null) }
                    .show()
            }
        }
    }
}

/** The "FlowPilot" entry of the text selection menu (ACTION_PROCESS_TEXT): Process text selection. */
class ProcessTextActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        if (text == null) {
            finish()
            return
        }
        val readOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        val offers = EntryChooser.offers(this, EntryKind.PROCESS_TEXT)
        if (offers.isEmpty()) {
            Toast.makeText(this, "No flow is waiting for a text selection", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        EntryChooser.choose(this, offers) { offer ->
            if (offer == null) {
                finish()
                return@choose
            }
            val request = ProcessTextRequest(text, readOnly)
            if (!EntryHub.shared.deliver(offer.id, request)) {
                finish()
                return@choose
            }
            request.reply.invokeOnCompletion {
                val replacement = if (it == null) request.reply.getCompleted() else null
                main.post {
                    if (replacement != null && !readOnly) {
                        setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, replacement))
                    }
                    finish()
                }
            }
        }
    }
}

/** FlowPilot as digital assistant app: Assist request (RESEARCH §35). */
class FlowPilotAssistService : VoiceInteractionService()

class FlowPilotAssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = FlowPilotAssistSession(this)
}

/** Hands what the foreground app showed to a waiting Assist request, then closes. */
class FlowPilotAssistSession(context: Context) : VoiceInteractionSession(context) {
    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        val intent = content?.intent
        val assist = AssistContext(
            packageName = structure?.activityComponent?.packageName ?: data?.getString(Intent.EXTRA_ASSIST_PACKAGE),
            activityClass = structure?.activityComponent?.className,
            action = intent?.action,
            dataUri = intent?.dataString,
            mimeType = intent?.type,
            categories = intent?.categories?.sorted().orEmpty(),
            extras = runCatching { AndroidIntents.value(intent?.extras) }.getOrDefault(Value.Null),
            webUri = content?.webUri?.toString(),
        )
        val offers = EntryChooser.offers(context, EntryKind.ASSIST)
        if (offers.isEmpty()) {
            Toast.makeText(context, "No flow is waiting for an assist request", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        EntryChooser.choose(context, offers) { offer ->
            if (offer != null) EntryHub.shared.deliver(offer.id, assist)
            finish()
        }
    }
}

/** Required by Android for an assistant app; FlowPilot doesn't recognize speech itself. */
class FlowPilotRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}

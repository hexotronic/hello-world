package app.flowpilot.nfc

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.NdefCodec
import app.flowpilot.blocks.NdefContentType
import app.flowpilot.blocks.NfcContent
import app.flowpilot.expression.Value
import app.flowpilot.ui.dialog.nfcMessage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** NFC tag write?: FlowPilot's NDEF bytes as Android's own NdefMessage reads them (RESEARCH §40). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NfcMessageTest {
    @Test
    fun `FlowPilot tags carry the value first and the application record last`() {
        val request = DialogRequest.NfcWrite(null, NfcContent.records(Value.Text("on"), NdefContentType.FLOWPILOT), appRecord = true)
        val message = NdefMessage(nfcMessage(request, "app.flowpilot"))
        assertEquals(2, message.records.size)
        val first = message.records[0]
        assertEquals(NdefRecord.TNF_EXTERNAL_TYPE, first.tnf)
        assertEquals("vnd.android.nfc://ext/${NdefCodec.FLOWPILOT_TYPE}", first.toUri().toString())
        assertEquals("\"on\"", String(first.payload))
        assertEquals(NdefRecord.createApplicationRecord("app.flowpilot"), message.records[1])
    }

    @Test
    fun `text and URI records match Android's own`() {
        val text = DialogRequest.NfcWrite(null, listOf(NdefCodec.text("Hallo", "de")), appRecord = false)
        assertEquals(NdefRecord.createTextRecord("de", "Hallo"), NdefMessage(nfcMessage(text, "x")).records.single())
        val uri = DialogRequest.NfcWrite(null, listOf(NdefCodec.uri("https://www.example.org/a")), appRecord = false)
        assertEquals(NdefRecord.createUri("https://www.example.org/a"), NdefMessage(nfcMessage(uri, "x")).records.single())
        // and back
        val bytes = NdefMessage(NdefRecord.createUri("tel:123")).toByteArray()
        assertEquals("tel:123", NdefCodec.readUri(NdefCodec.decode(bytes).single()))
    }
}

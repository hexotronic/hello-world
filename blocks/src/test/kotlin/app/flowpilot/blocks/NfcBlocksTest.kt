package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.expression.Value
import app.flowpilot.expression.ValueCodec
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** NFC tag scanned and NFC tag write? (RESEARCH §40). */
@OptIn(ExperimentalCoroutinesApi::class)
class NfcBlocksTest {
    private val fakes = Fakes()

    private fun scanned(type: String? = null) = testFlow(
        begin(1, 2),
        block(2, "connectivity.nfc_tag_scanned", Port.OK to 3,
            params = if (type == null) emptyMap() else mapOf("type" to fixed(type)), outputs = mapOf("id" to "i", "content" to "c")),
        log(3, "{i} {c}"),
    )

    private fun write(params: Map<String, ParamValue>) = testFlow(
        begin(1, 2),
        block(2, "connectivity.nfc_tag_write", Port.YES to 3, Port.NO to 4, params = params, outputs = mapOf("id" to "i")),
        log(3, "yes {i}"),
        log(4, "no"),
    )

    private fun own(value: Value) = NfcTag("04a1b2", NfcContent.records(value, NdefContentType.FLOWPILOT) + NdefCodec.applicationRecord("app.flowpilot"))

    @Test
    fun `NDEF messages round-trip, short and long records`() {
        val long = ByteArray(300) { it.toByte() }
        val records = listOf(NdefCodec.text("Hallo", "de"), NdefCodec.external("Example.com:Thing", long), NdefCodec.applicationRecord("app.flowpilot"))
        val bytes = NdefCodec.encode(records)
        // first record: MB, SR, well-known; last: ME
        assertEquals(0x91, bytes[0].toInt() and 0xFF)
        val decoded = NdefCodec.decode(bytes)
        assertEquals(records, decoded)
        assertEquals("example.com:thing", String(decoded[1].type, Charsets.US_ASCII))
        assertThrows<IllegalArgumentException> { NdefCodec.decode(bytes.copyOf(bytes.size - 1)) }
    }

    @Test
    fun `text and URI records follow the record type definitions`() {
        val text = NdefCodec.text("Grüße", "de")
        assertArrayEquals(byteArrayOf(2, 'd'.code.toByte(), 'e'.code.toByte()) + "Grüße".toByteArray(), text.payload)
        assertEquals("Grüße", NdefCodec.readText(text))
        val uri = NdefCodec.uri("https://www.example.org/a")
        assertEquals(2, uri.payload[0].toInt())
        assertEquals("example.org/a", String(uri.payload, 1, uri.payload.size - 1))
        assertEquals("https://www.example.org/a", NdefCodec.readUri(uri))
        assertEquals(5, NdefCodec.uri("tel:+491234").payload[0].toInt())
        assertEquals(0, NdefCodec.uri("geo:1,2").payload[0].toInt())
        assertEquals("geo:1,2", NdefCodec.readUri(NdefCodec.uri("geo:1,2")))
    }

    @Test
    fun `tag content is the written value, else the first text`() {
        val value = Value.Dict(linkedMapOf("a" to Value.of(1.0), "b" to Value.Arr(arrayListOf(Value.Text("x")))))
        assertEquals(ValueCodec.encodeToString(value), ValueCodec.encodeToString(NfcContent.read(own(value).records)))
        assertEquals(Value.Text("hi"), NfcContent.read(listOf(NdefCodec.external("x.y:z", ByteArray(1)), NdefCodec.text("hi"), NdefCodec.uri("u:"))))
        assertEquals(Value.Text("https://a.b"), NfcContent.read(listOf(NdefCodec.uri("https://a.b"))))
        assertEquals(Value.Null, NfcContent.read(null))
        assertTrue(NfcContent.isFlowPilot(own(Value.Null).records))
        assertFalse(NfcContent.isFlowPilot(listOf(NdefCodec.text("x"))))
        assertEquals("0a0bff", NfcContent.hex(byteArrayOf(10, 11, -1)))
    }

    @Test
    fun `nfc tag scanned waits for FlowPilot tags, or any tag`() = runTest {
        val engine = engineWith(fakes)
        engine.start(scanned())
        runCurrent()
        assertEquals(1, fakes.nfc.waiting())
        assertEquals(0, fakes.nfc.anyWaiting.value)
        // a foreign tag doesn't reach a fiber waiting for FlowPilot tags
        assertFalse(fakes.nfc.deliver(NfcTag("01", listOf(NdefCodec.text("x")))))
        assertTrue(fakes.nfc.deliver(own(Value.Text("light on"))))
        advanceUntilIdle()
        assertEquals(listOf("04a1b2 light on"), engine.appended())

        val any = engineWith(fakes)
        any.start(scanned("any").copy(id = "flow-2"))
        runCurrent()
        assertEquals(1, fakes.nfc.anyWaiting.value)
        assertTrue(fakes.nfc.deliver(NfcTag("dead", null)))
        advanceUntilIdle()
        assertEquals(listOf("dead "), any.appended("flow-2"))
        assertEquals(0, fakes.nfc.anyWaiting.value)
        assertEquals(0, fakes.nfc.waiting())
    }

    @Test
    fun `nfc tag write asks the dialog to write the records`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Text("04a1b2")
        fakes.dialogs.answers += DialogResult.Cancelled
        engine.start(write(mapOf("content" to expr("[1, \"a\"]"))))
        advanceUntilIdle()
        engine.start(write(mapOf("content" to fixed("https://example.org"), "ndefType" to fixed("uri"))))
        advanceUntilIdle()
        assertEquals(listOf("yes 04a1b2", "no"), engine.appended())
        val own = fakes.dialogs.requests[0] as DialogRequest.NfcWrite
        assertTrue(own.appRecord)
        assertEquals("[1.0,\"a\"]", String(own.records.single().payload))
        val uri = fakes.dialogs.requests[1] as DialogRequest.NfcWrite
        assertFalse(uri.appRecord)
        assertEquals(listOf(NdefCodec.uri("https://example.org")), uri.records)
    }

    @Test
    fun `registry has both NFC blocks in Connectivity`() {
        val blocks = nfcBlocks(fakes.hosts, fakes.nfc)
        assertEquals(listOf("NFC tag scanned", "NFC tag write?"), blocks.map { it.displayName })
        assertTrue(blocks.all { it.category == BlockCategory.CONNECTIVITY })
    }
}

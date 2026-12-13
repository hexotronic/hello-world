package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.File

/** MMS send and Compose MMS (RESEARCH §45). */
@OptIn(ExperimentalCoroutinesApi::class)
class MmsBlocksTest {
    private val fakes = Fakes()

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun `uintvar and addresses follow the WSP encoding`() {
        fun uintvar(v: Long) = ByteArrayOutputStream().also { MmsPdu.uintvar(it, v) }.toByteArray()
        assertArrayEquals(bytes(0x00), uintvar(0))
        assertArrayEquals(bytes(0x7F), uintvar(127))
        assertArrayEquals(bytes(0x81, 0x00), uintvar(128))
        assertArrayEquals(bytes(0x83, 0xFF, 0x7F), uintvar(65535))
        assertEquals("+491701234/TYPE=PLMN", MmsPdu.address("+49 170 12-34"))
        assertEquals("a@b.de", MmsPdu.address(" a@b.de "))
        assertThrows<IllegalArgumentException> { MmsPdu.address("abc") }
    }

    @Test
    fun `m-send-req has the mandatory headers in order and a multipart body`() {
        val pdu = MmsPdu.sendRequest("T1", listOf("123"), "Grüße",
            listOf(MmsPart("text/plain", "text.txt", "Hi".toByteArray(), utf8Text = true), MmsPart("image/jpeg", "a.jpg", bytes(1, 2, 3))))
        val expected = ByteArrayOutputStream().apply {
            write(bytes(0x8C, 0x80, 0x98) + "T1".toByteArray() + bytes(0, 0x8D, 0x92, 0x89, 1, 0x81))
            write(bytes(0x97) + "123/TYPE=PLMN".toByteArray() + bytes(0))
            val subject = "Grüße".toByteArray()
            write(bytes(0x96, subject.size + 2, 0xEA) + subject + bytes(0))
            write(bytes(0x84, 0xA3, 2))
            // text part: headers = content type (len 3: text/plain, charset utf-8) + location
            val textHeaders = bytes(3, 0x83, 0x81, 0xEA, 0x8E) + "text.txt".toByteArray() + bytes(0)
            write(bytes(textHeaders.size, 2) + textHeaders + "Hi".toByteArray())
            val imageHeaders = bytes(8, 0x9E, 0x85) + "a.jpg".toByteArray() + bytes(0, 0x8E) + "a.jpg".toByteArray() + bytes(0)
            write(bytes(imageHeaders.size, 3) + imageHeaders + bytes(1, 2, 3))
        }.toByteArray()
        assertArrayEquals(expected, pdu)
    }

    @Test
    fun `mms send encodes the message and counts towards the SMS limit`() = runTest {
        File(fakes.root, "pic.png").writeBytes(bytes(9, 9))
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "messaging.mms_send", Port.OK to 3, params = mapOf(
                "phoneNumber" to fixed("+4930"), "subscriptionId" to fixed(2), "message" to fixed("Look"), "attachment" to fixed("pic.png"),
            )),
            log(3, "sent", next = 4),
            block(4, "messaging.mms_send", Port.OK to 3, params = mapOf("phoneNumber" to fixed("+4930"))),
        ))
        advanceUntilIdle()
        assertEquals(listOf("sent", "Message: an MMS needs a message or an attachment"), engine.appended())
        val (pdu, sub) = fakes.messaging.mms.single()
        assertEquals(2, sub)
        val text = String(pdu, Charsets.ISO_8859_1)
        assertTrue(text.contains("+4930/TYPE=PLMN") && text.contains("Look") && text.contains("pic.png\u0000"))
        assertEquals(1, fakes.limits.used[LimitKind.SMS])
    }

    @Test
    fun `compose mms hands the attachment and its type to the messaging app`() = runTest {
        File(fakes.root, "clip.mp4").writeBytes(bytes(0))
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "messaging.compose_mms", params = mapOf(
            "phoneNumber" to fixed("555"), "subject" to fixed("S"), "message" to fixed("M"), "attachment" to fixed("clip.mp4"),
        ))))
        advanceUntilIdle()
        assertEquals(listOf("mms:555:S:M:clip.mp4:video/mp4:null"), fakes.messaging.composed)
    }
}

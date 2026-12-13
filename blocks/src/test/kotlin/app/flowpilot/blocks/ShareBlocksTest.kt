package app.flowpilot.blocks

import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** Content shared, Content offer, Content offer result and Keychain credentials pick? (RESEARCH §46). */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareBlocksTest {
    private val fakes = Fakes()
    private val hub get() = fakes.share

    private fun choices(vararg ids: String) = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive(it) }))

    @Test
    fun `mime types match with wildcards on either side`() {
        assertTrue(MimeTypes.matches("image/*", "image/png"))
        assertTrue(MimeTypes.matches("image/png", "*/*"))
        assertTrue(MimeTypes.matches(null, "text/plain"))
        assertTrue(MimeTypes.matches("TEXT/Plain; charset=utf-8", "text/plain"))
        assertFalse(MimeTypes.matches("image/*", "video/mp4"))
        assertFalse(MimeTypes.matches("image/png", "image/jpeg"))
    }

    @Test
    fun `content shared takes one matching item, or arrays with Multiple`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "content.content_shared", Port.OK to 3, params = mapOf("mimeType" to fixed("image/*")),
                outputs = mapOf("uri" to "u", "mimeType" to "m", "text" to "t")),
            log(3, "{u} {m} {t}", next = 4),
            block(4, "content.content_shared", Port.OK to 5, params = mapOf("multiple" to fixed(true), "title" to fixed("Many")),
                outputs = mapOf("uri" to "u", "text" to "t")),
            log(5, "{u} {t}"),
        ))
        advanceUntilIdle()
        assertEquals(1, hub.sharing.value)
        val text = listOf(SharedItem(null, "text/plain", "hi", "s"))
        assertTrue(hub.shareTargets(text).isEmpty(), "text does not match image/*")
        val two = listOf(SharedItem("content://a/1", "image/png", null, null), SharedItem("content://a/2", "image/jpeg", null, null))
        assertTrue(hub.shareTargets(two).isEmpty(), "two items need Multiple")
        val target = hub.shareTargets(two.take(1)).single()
        assertEquals("Test", target.title)
        assertTrue(hub.deliverShare(target.id, two.take(1)))
        advanceUntilIdle()
        val many = hub.shareTargets(two + text).single()
        assertEquals("Many", many.title)
        hub.deliverShare(many.id, two + text)
        advanceUntilIdle()
        assertEquals(
            listOf("content://a/1 image/png null", "[\"content://a/1\",\"content://a/2\",null] [null,null,\"hi\"]"),
            engine.appended(),
        )
        assertEquals(0, hub.sharing.value)
    }

    @Test
    fun `content offer hands the request to the fiber and the result answers it`() = runTest {
        File(fakes.root, "out.txt").writeText("x")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "content.content_offer", Port.OK to 3, params = mapOf("mimeType" to fixed("text/*")), outputs = mapOf("mimeType" to "m")),
            log(3, "{m}", next = 4),
            block(4, "content.content_offer_result", Port.OK to 5, params = mapOf(
                "uri" to fixed("out.txt"), "flags" to choices("read", "persistable"),
            )),
            log(5, "done", next = 6),
            block(6, "content.content_offer_result", params = mapOf("uri" to fixed("content://x/y"))),
        ))
        advanceUntilIdle()
        assertTrue(hub.offerTargets("image/png").isEmpty())
        val target = hub.offerTargets("text/plain").single()
        val request = ContentRequest("text/plain")
        val answer = async { request.await() }
        assertTrue(hub.deliverRequest(target.id, request))
        advanceUntilIdle()
        val offered = answer.await()!!
        assertEquals(File(fakes.root, "out.txt").path, offered.uri)
        assertEquals(ShareHub.GRANT_READ or ShareHub.GRANT_PERSISTABLE, offered.flags)
        assertEquals(listOf("text/plain", "done"), engine.appended())
        // a second Content offer result has no request left to answer
        assertTrue(engine.log.entries("flow-1").any { it.message.startsWith("No content request to answer") })
    }

    @Test
    fun `a held request is cancelled when the fiber stops`() = runTest {
        val engine = engineWith(fakes)
        // the fiber ends right after Content offer, without a Content offer result
        engine.start(testFlow(begin(1, 2), block(2, "content.content_offer")))
        advanceUntilIdle()
        val request = ContentRequest("*/*")
        val answer = async { request.await() }
        assertTrue(hub.deliverRequest(hub.offerTargets("*/*").single().id, request))
        advanceUntilIdle()
        assertTrue(request.isAnswered)
        assertNull(answer.await())
        assertEquals(0, hub.offering.value)
    }

    @Test
    fun `keychain credentials pick asks the system and outputs the alias`() = runTest {
        fakes.dialogs.answers += DialogResult.Text("client-cert")
        fakes.dialogs.answers += DialogResult.Cancelled
        val engine = engineWith(fakes)
        val pick = { id: Int, yes: Int, no: Int, params: Map<String, ParamValue> ->
            block(id, "content.keychain_alias_pick", Port.YES to yes, Port.NO to no, params = params, outputs = mapOf("alias" to "a"))
        }
        engine.start(testFlow(
            begin(1, 2),
            pick(2, 3, 3, mapOf("keyTypes" to choices("EC"), "issuer" to fixed("CN=Test"), "alias" to fixed("old"))),
            log(3, "{a}", next = 4),
            pick(4, 5, 6, emptyMap()),
            log(5, "yes"),
            log(6, "no"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("client-cert", "no"), engine.appended())
        assertEquals(DialogRequest.KeychainPick(null, listOf("EC"), listOf("CN=Test"), "old"), fakes.dialogs.requests.first())
    }
}

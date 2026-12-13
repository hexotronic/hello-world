package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Call screening and Call screening response (RESEARCH §42). */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreeningBlocksTest {
    private val fakes = Fakes()
    private val hub get() = fakes.screening

    private fun screen(number: String? = null, action: String = "reject", silence: Boolean = false) = testFlow(
        begin(1, 2),
        block(2, "telephony.call_screening", Port.OK to 3,
            params = if (number == null) emptyMap() else mapOf("number" to fixed(number)),
            outputs = mapOf("number" to "n", "verification" to "v")),
        log(3, "call {n} {v}", next = 4),
        block(4, "telephony.call_screening_response", Port.OK to 5, params = mapOf("action" to fixed(action), "silence" to fixed(silence))),
        log(5, "answered"),
    )

    @Test
    fun `a screened call is answered by the same fiber`() = runTest {
        val engine = engineWith(fakes)
        engine.start(screen("+491701234"))
        runCurrent()
        assertEquals(1, hub.waiting())
        // another number doesn't match
        assertFalse(hub.offer(ScreenedCall("+499999", CallerVerification.PASSED)))
        val call = ScreenedCall("+491701234", CallerVerification.PASSED)
        assertTrue(hub.offer(call))
        val answer = async { call.awaitResponse() }
        advanceUntilIdle()
        assertEquals(listOf("call +491701234 passed", "answered"), engine.appended())
        assertEquals(ScreeningResponse(ScreeningAction.REJECT, silence = false), answer.await())
        assertEquals(0, hub.waiting())
    }

    @Test
    fun `allow with silence, and answering without a call only warns`() = runTest {
        val engine = engineWith(fakes)
        engine.start(screen(action = "allow", silence = true))
        runCurrent()
        val call = ScreenedCall(null, CallerVerification.NOT_VERIFIED)
        assertTrue(hub.offer(call))
        advanceUntilIdle()
        assertEquals(ScreeningResponse(ScreeningAction.ALLOW, silence = true), call.awaitResponse())
        assertEquals(listOf("call  not_verified", "answered"), engine.appended())
        assertFalse(hub.respond("fiber-none", ScreeningResponse.ALLOW))
        // a call already answered (e.g. by the service's timeout) can't be answered again
        assertFalse(call.respond(ScreeningResponse(ScreeningAction.BLOCK, silence = false)))
    }
}

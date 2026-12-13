package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Package 3 "Telephony & Messaging" (RESEARCH §15). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package3BlocksTest {
    private val fakes = Fakes()

    private fun single(type: String, vararg params: Pair<String, ParamValue>, proceed: String? = null, decision: Boolean = false) =
        testFlow(
            begin(1, 2),
            if (decision) {
                block(2, type, Port.YES to 3, Port.NO to 4, params = params.toMap(), proceed = proceed, outputs = OUTPUTS)
            } else {
                block(2, type, Port.OK to 3, params = params.toMap(), proceed = proceed, outputs = OUTPUTS)
            },
            log(3, "yes {number} {sub} {text} {count}"),
            log(4, "no"),
        )

    private fun failures(engine: app.flowpilot.engine.FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    @Test
    fun `registry has the telephony and messaging blocks with Automate names`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        assertEquals(
            listOf(
                "Call answer", "Call end", "Call incoming", "Call number", "Call outgoing", "Call screening",
                "Call screening response", "Call state",
                "Cell signal strength?", "Cell tower near?", "Cell tower pick?", "Dial number",
                "Mobile network preferred set", "Mobile network preferred?", "Mobile operator", "Mobile service state?",
                "Ringer silence", "Roaming", "Subscription default get", "Subscription default set", "Subscription pick",
                "Subscription set state", "USSD request",
            ),
            registry.byCategory()[BlockCategory.TELEPHONY]!!.map { it.displayName },
        )
        assertEquals(
            listOf("Compose MMS", "Compose SMS", "Compose e-mail", "E-mail send", "MMS send", "SMS received", "SMS send", "SMS sent"),
            registry.byCategory()[BlockCategory.MESSAGING]!!.map { it.displayName },
        )
    }

    @Test
    fun `call incoming proceeds when ringing with the caller number`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.call_incoming", proceed = "when_ringing"))
        runCurrent()
        fakes.phone.emit(CallState.RINGING, "+49301234567", 2)
        advanceUntilIdle()
        assertEquals(listOf("yes +49301234567 2  "), engine.appended())
    }

    @Test
    fun `call incoming when missed ignores answered calls`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.call_incoming", proceed = "when_missed"))
        runCurrent()
        fakes.phone.emit(CallState.RINGING, "111")
        fakes.phone.emit(CallState.OFFHOOK, "111")
        fakes.phone.emit(CallState.IDLE, "111")
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        fakes.phone.emit(CallState.RINGING, "222")
        fakes.phone.emit(CallState.IDLE, "222")
        advanceUntilIdle()
        assertEquals(listOf("yes 222 1  "), engine.appended())
    }

    @Test
    fun `call incoming filters by phone number and duplicate events are ignored`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.call_incoming", "phoneNumber" to fixed("030 1234567"), proceed = "when_hung_up"))
        runCurrent()
        fakes.phone.emit(CallState.RINGING, "+4940999999")
        fakes.phone.emit(CallState.IDLE, "+4940999999")
        fakes.phone.emit(CallState.RINGING, "+49301234567")
        fakes.phone.emit(CallState.RINGING, "+49301234567")
        fakes.phone.emit(CallState.OFFHOOK, "+49301234567")
        fakes.phone.emit(CallState.IDLE, "+49301234567")
        advanceUntilIdle()
        assertEquals(listOf("yes +49301234567 1  "), engine.appended())
    }

    @Test
    fun `call outgoing sees dialing but not incoming calls`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.call_outgoing", proceed = "when_dialing"))
        runCurrent()
        fakes.phone.emit(CallState.RINGING, "111")
        fakes.phone.emit(CallState.OFFHOOK, "111")
        fakes.phone.emit(CallState.IDLE, "111")
        fakes.phone.emit(CallState.OFFHOOK, "333")
        advanceUntilIdle()
        assertEquals(listOf("yes 333 1  "), engine.appended())
    }

    @Test
    fun `call state checks now or waits for a change`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.call_state", "state" to fixed("offhook"), decision = true))
        advanceUntilIdle()
        assertEquals(listOf("no"), engine.appended())
        engine.start(single("telephony.call_state", "state" to fixed("ringing"), proceed = "when_changed", decision = true))
        runCurrent()
        fakes.phone.emit(CallState.OFFHOOK)
        runCurrent()
        assertEquals(1, engine.appended().size)
        fakes.phone.emit(CallState.RINGING)
        advanceUntilIdle()
        assertEquals("yes", engine.appended()[1].trim())
    }

    @Test
    fun `call number calls, refuses emergency numbers and respects the safety limit`() = runTest {
        val engine = engineWith(fakes)
        fakes.limits.max = 1
        engine.start(single("telephony.call_number", "phoneNumber" to fixed("+4930123"), "simSlot" to fixed(1)))
        advanceUntilIdle()
        assertEquals(listOf("+4930123" to 2), fakes.phone.calls)
        engine.start(single("telephony.call_number", "phoneNumber" to fixed("+4930999")))
        advanceUntilIdle()
        engine.start(single("telephony.call_number", "phoneNumber" to fixed("112")))
        advanceUntilIdle()
        assertEquals(1, fakes.phone.calls.size)
        val failures = failures(engine)
        assertTrue(failures.any { it.startsWith("Outgoing call limit reached") }, failures.toString())
        assertTrue(failures.any { it.startsWith("Emergency numbers") }, failures.toString())
    }

    @Test
    fun `dial number, call end, call answer and USSD request`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "telephony.dial_number", Port.OK to 3, params = mapOf("phoneNumber" to fixed("555"))),
            block(3, "telephony.call_end", Port.OK to 4),
            block(4, "telephony.call_answer", Port.OK to 5),
            block(5, "telephony.ussd_request", Port.OK to 6, params = mapOf("request" to fixed("*100#")), outputs = mapOf("response" to "r")),
            log(6, "{r}"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("555"), fakes.phone.dialed)
        assertEquals(1, fakes.phone.ended)
        assertEquals(1, fakes.phone.answered)
        assertEquals(listOf("No call to end", "Balance 5.00"), engine.appended())
    }

    @Test
    fun `mobile operator matches name or code and assigns the current operator`() = runTest {
        val engine = engineWith(fakes)
        val outputs = mapOf("currentName" to "name", "currentCode" to "code", "currentCountry" to "country")
        fun flow(vararg params: Pair<String, ParamValue>, proceed: String? = null) = testFlow(
            begin(1, 2),
            block(2, "telephony.mobile_operator", Port.YES to 3, Port.NO to 4, params = params.toMap(), outputs = outputs, proceed = proceed),
            log(3, "yes {name} {code} {country}"),
            log(4, "no"),
        )
        engine.start(flow())
        advanceUntilIdle()
        engine.start(flow("code" to fixed("26202")))
        advanceUntilIdle()
        engine.start(flow("name" to fixed("phonix"), proceed = "when_changed"))
        runCurrent()
        fakes.phone.service.tryEmit(Unit)
        runCurrent()
        assertEquals(2, engine.appended().size)
        fakes.phone.operator = OperatorInfo("Phonix", "26203", "de")
        fakes.phone.service.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("yes Phonix 26201 DE", "no", "yes Phonix 26203 DE"), engine.appended())
    }

    @Test
    fun `roaming and subscription default get`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("telephony.roaming", proceed = "when_changed", decision = true))
        runCurrent()
        fakes.phone.roaming = true
        fakes.phone.service.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals("yes", engine.appended().single().trim())
        engine.start(testFlow(
            begin(1, 2),
            block(2, "telephony.subscription_default_get", Port.OK to 3, params = mapOf("usage" to fixed("sms")),
                outputs = mapOf("subscriptionId" to "id", "simSlot" to "slot")),
            log(3, "{id}/{slot}"),
        ))
        advanceUntilIdle()
        assertEquals("2/1", engine.appended().last())
    }

    @Test
    fun `subscription pick shows the SIM cards and assigns the chosen one`() = runTest {
        val engine = engineWith(fakes)
        fakes.dialogs.answers += DialogResult.Chosen(listOf(app.flowpilot.expression.Value.of(2)))
        engine.start(testFlow(
            begin(1, 2),
            block(2, "telephony.subscription_pick", Port.YES to 3, Port.NO to 4,
                outputs = mapOf("subscriptionId" to "id", "simSlot" to "slot")),
            log(3, "{id}/{slot}"),
            log(4, "no"),
        ))
        advanceUntilIdle()
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("Work", "Private"), request.items.map { it.title })
        assertEquals(listOf("2/1"), engine.appended())
    }

    @Test
    fun `sms send splits, truncates to the multipart limit and counts the parts`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single(
            "messaging.sms_send",
            "phoneNumber" to fixed("+4930123"),
            "message" to fixed("0123456789abcdefghijXYZ"),
            "multipartLimit" to fixed(2),
            proceed = "when_sent",
        ))
        advanceUntilIdle()
        assertEquals(listOf(Triple("+4930123", listOf("0123456789", "abcdefghij"), SmsWait.SENT)), fakes.messaging.sent)
        assertEquals(listOf("yes    2"), engine.appended())
        assertEquals(2, fakes.limits.used[LimitKind.SMS])
    }

    @Test
    fun `sms send fails over the limit and on send errors`() = runTest {
        val engine = engineWith(fakes)
        fakes.limits.max = 1
        engine.start(single("messaging.sms_send", "phoneNumber" to fixed("1"), "message" to fixed("0123456789abc"), "multipartLimit" to fixed(5)))
        advanceUntilIdle()
        fakes.messaging.failure = "SMS send failed: no service"
        engine.start(single("messaging.sms_send", "phoneNumber" to fixed("1"), "message" to fixed("hi"), proceed = "when_sent"))
        advanceUntilIdle()
        assertTrue(fakes.messaging.sent.isEmpty())
        assertEquals(listOf("SMS sent limit reached, see Settings → Safety", "SMS send failed: no service"),
            failures(engine).map { it.substringBefore(" (") })
    }

    @Test
    fun `sms received filters by sender and assigns message and timestamp`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "messaging.sms_received", Port.OK to 3, params = mapOf("phoneNumber" to fixed("+49301234567")),
                outputs = mapOf("number" to "number", "message" to "text", "timestamp" to "time")),
            log(3, "{number}: {text} @{time}"),
        ))
        runCurrent()
        fakes.messaging.incoming.tryEmit(SmsMessage("+4940999999", 1, "other", 1_000L))
        fakes.messaging.incoming.tryEmit(SmsMessage("01234567", null, "hello", 5_000L))
        advanceUntilIdle()
        assertEquals(listOf("01234567: hello @5"), engine.appended())
    }

    @Test
    fun `sms sent awaits outgoing messages`() = runTest {
        val engine = engineWith(fakes)
        engine.start(single("messaging.sms_sent", "subscriptionId" to fixed(2)))
        runCurrent()
        fakes.messaging.outgoing.tryEmit(SmsMessage("1", 1, "a", null))
        fakes.messaging.outgoing.tryEmit(SmsMessage("2", 2, "b", null))
        advanceUntilIdle()
        assertEquals(listOf("yes 2 2 b "), engine.appended())
    }

    @Test
    fun `compose sms and e-mail accept lists and arrays of addresses`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "messaging.compose_sms", Port.OK to 3, params = mapOf("phoneNumber" to fixed("555"), "message" to fixed("Hi"))),
            block(3, "messaging.compose_email", params = mapOf(
                "to" to fixed("a@example.com, b@example.com"),
                "cc" to expr("[\"c@example.com\"]"),
                "subject" to fixed("Report"),
            )),
        ))
        advanceUntilIdle()
        assertEquals(listOf("sms:555:Hi", "mail:a@example.com;b@example.com|c@example.com|:Report"), fakes.messaging.composed)
    }

    private companion object {
        val OUTPUTS = mapOf("number" to "number", "subscriptionId" to "sub", "message" to "text", "multipartCount" to "count")
    }
}

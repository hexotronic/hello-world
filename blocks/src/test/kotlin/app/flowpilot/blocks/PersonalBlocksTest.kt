package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId

/** Calendar, contact, content provider, database, Clock app and account sync blocks (RESEARCH §30). */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalBlocksTest {
    private val fakes = Fakes()

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, yes: String = "yes", no: String = "no") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, yes), log(4, no),
    )

    private val event = "content://com.android.calendar/events/7"

    private fun instance(uri: String, begin: Long, end: Long, title: String = "Meeting", allDay: Boolean = false,
        attendees: List<String> = emptyList(), availability: Int? = 0) =
        EventInstance(uri, begin, end, allDay, title, null, "Room 1", availability, attendees)

    @Test
    fun `registry has the 18 blocks with Automate names`() {
        val blocks = AndroidBlocks.personal(fakes.hosts, fakes.personal, fakes.contentHosts)
        assertEquals(
            listOf(
                "Account sync enabled?", "Account sync request", "Account sync set state", "Alarm?", "Alarm add",
                "Calendar event add", "Calendar event get", "Calendar event query?", "Calendar pick?", "Contact pick?",
                "Contact query?", "Content delete", "Content insert", "Content provider call", "Content update",
                "Database modify", "Database query", "Timer add",
            ),
            blocks.map { it.displayName },
        )
        assertTrue(blocks.all { it.category == BlockCategory.CONTENT })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
    }

    @Test
    fun `all-day events are midnights in the time zone, stored at UTC midnights`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val begin = 1_796_857_200_000L // 2026-12-10T00:00 Berlin
        assertEquals(Triple(1_796_860_800_000L, 1_796_947_200_000L, true), CalendarConstants.allDay(begin, begin + 86_400_000, berlin))
        assertEquals(Triple(begin, begin + 3_600_000, false), CalendarConstants.allDay(begin, begin + 3_600_000, berlin))
        assertFalse(CalendarConstants.allDay(begin, begin, berlin).third)
    }

    @Test
    fun `calendar event add hands over all arguments`() = runTest {
        val engine = run(
            action(
                "content.calendar_event_add",
                params = mapOf(
                    "calendar" to fixed("content://com.android.calendar/calendars/3"),
                    "begin" to fixed(1_796_850_000),
                    "timeZone" to fixed("UTC"),
                    "title" to fixed("Lunch"),
                    "location" to fixed("Cafe"),
                    "attendees" to fixed("a@example.org, b@example.org"),
                    "availability" to fixed("1"),
                    "privacy" to fixed("2"),
                    "reminderMethod" to fixed("1"),
                    "reminderPeriod" to fixed(900),
                ),
                outputs = mapOf("event" to "e"),
                message = "{e}",
            ),
        )
        assertEquals(listOf("content://com.android.calendar/events/1"), engine.appended())
        val added = fakes.calendar.added.single()
        assertEquals(1_796_850_000_000L, added.beginMillis)
        assertEquals(1_796_853_600_000L, added.endMillis) // one hour by default
        assertFalse(added.allDay)
        assertEquals("UTC", added.timeZone)
        assertEquals(listOf("a@example.org", "b@example.org"), added.attendees)
        assertEquals(1, added.availability)
        assertEquals(2, added.privacy)
        assertEquals(1, added.reminderMethod)
        assertEquals(15, added.reminderMinutes)
    }

    @Test
    fun `calendar event add makes all-day events and checks its arguments`() = runTest {
        run(
            action(
                "content.calendar_event_add",
                params = mapOf(
                    "calendar" to fixed("content://com.android.calendar/calendars/3"),
                    "begin" to fixed(1_796_857_200), "end" to fixed(1_796_943_600), "timeZone" to fixed("Europe/Berlin"),
                ),
            ),
        )
        val added = fakes.calendar.added.single()
        assertTrue(added.allDay)
        assertEquals("UTC", added.timeZone)
        assertEquals(1_796_860_800_000L, added.beginMillis)
        assertEquals(null, added.reminderMethod)

        val engine = run(action("content.calendar_event_add", params = mapOf("timeZone" to fixed("UTC"))))
        assertTrue(failures(engine).single().contains("Calendar URI"))
        val engine2 = run(
            action("content.calendar_event_add", params = mapOf("calendar" to fixed("c"), "timeZone" to fixed("Mars/Base"))),
        )
        assertTrue(failures(engine2).single().contains("Time zone"))
    }

    @Test
    fun `calendar event get assigns the details`() = runTest {
        fakes.calendar.events[event] = CalendarEvent(
            event, "content://com.android.calendar/calendars/3", 1_796_850_000_000, 1_796_853_600_000, false, "UTC",
            "Lunch", "Soup", "Cafe", -16_776_961, listOf("a@example.org"), 1, 0,
        )
        val engine = run(
            action(
                "content.calendar_event_get",
                params = mapOf("event" to fixed(event)),
                outputs = mapOf("calendar" to "c", "begin" to "b", "end" to "e", "allDay" to "d", "title" to "t",
                    "location" to "l", "attendees" to "a", "availability" to "v", "color" to "k"),
                message = "{c} {b} {e} {d} {t} {l} {a} {v} {k}",
            ),
        )
        assertEquals(
            listOf("content://com.android.calendar/calendars/3 1796850000 1796853600 0 Lunch Cafe [\"a@example.org\"] 1 -16776961"),
            engine.appended(),
        )
        val missing = run(action("content.calendar_event_get", params = mapOf("event" to fixed("content://com.android.calendar/events/9"))))
        assertTrue(failures(missing).single().contains("No such event"))
    }

    @Test
    fun `calendar event query immediately matches conditions`() = runTest {
        val now = 1_796_846_400_000L
        fakes.calendar.instanceList = listOf(
            instance("content://com.android.calendar/events/1", now - 600_000, now + 600_000, "Meeting Bob", attendees = listOf("Bob@example.org")),
            instance("content://com.android.calendar/events/2", now + 3_600_000, now + 7_200_000, "Dentist"),
            instance("content://com.android.calendar/events/3", now - 3_600_000, now + 80_000_000, "Holiday", allDay = true),
            instance("content://com.android.calendar/events/4", now + 86_400_000, now + 90_000_000, "Meeting Ann", availability = 1),
        )
        val all = run(decision("content.calendar_event_query", outputs = mapOf("events" to "e"), yes = "{e}"))
        assertEquals(listOf("[\"content://com.android.calendar/events/1\",\"content://com.android.calendar/events/2\",\"content://com.android.calendar/events/3\",\"content://com.android.calendar/events/4\"]"), all.appended())

        val filtered = run(
            decision(
                "content.calendar_event_query",
                params = mapOf("title" to fixed("meeting*"), "max" to fixed(1_796_850_000), "ignoreAllDay" to fixed(true)),
                outputs = mapOf("events" to "e"), yes = "{e}",
            ),
        )
        assertEquals(listOf("[\"content://com.android.calendar/events/1\"]"), filtered.appended())

        val attendee = run(
            decision(
                "content.calendar_event_query",
                params = mapOf("attendees" to expr("[\"bob@example.org\"]"), "availability" to expr("[0]")),
                outputs = mapOf("events" to "e"), yes = "{e}",
            ),
        )
        assertEquals(listOf("[\"content://com.android.calendar/events/1\"]"), attendee.appended())

        val none = run(decision("content.calendar_event_query", params = mapOf("title" to fixed("Party"))))
        assertEquals(listOf("no"), none.appended())
    }

    @Test
    fun `calendar event query awaits the begin and the end of events`() = runTest {
        val now = 1_796_846_400_000L
        fakes.calendar.instanceList = listOf(instance(event, now + 600_000, now + 2_400_000))
        val flow = decision("content.calendar_event_query", outputs = mapOf("events" to "e"), proceed = "when_transition",
            yes = "begun {e}", no = "ended {e}")
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceTimeBy(599_000)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf("begun [\"$event\"]"), engine.appended())

        // a second run while the event is ongoing awaits its end
        engine.start(flow)
        runCurrent()
        advanceTimeBy(1_900_000)
        runCurrent()
        assertEquals(listOf("begun [\"$event\"]", "ended [\"$event\"]"), engine.appended())
    }

    @Test
    fun `calendar event query start offset matches early, changes are noticed`() = runTest {
        val now = 1_796_846_400_000L
        fakes.calendar.instanceList = emptyList()
        val engine = engineWith(fakes)
        engine.start(
            decision("content.calendar_event_query", params = mapOf("startOffset" to fixed(-300)), proceed = "when_transition"),
        )
        runCurrent()
        // an event added later is picked up through the change notification
        fakes.calendar.instanceList = listOf(instance(event, now + 900_000, now + 1_800_000))
        fakes.calendar.changed.tryEmit(Unit)
        runCurrent()
        advanceTimeBy(599_000)
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        advanceTimeBy(2_000) // 10 minutes = 5 minutes before the begin
        runCurrent()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `calendar pick lists visible writable calendars`() = runTest {
        fakes.calendar.calendarList += CalendarInfo("content://com.android.calendar/calendars/1", "Home", "me", null, true, true)
        fakes.calendar.calendarList += CalendarInfo("content://com.android.calendar/calendars/2", "Holidays", "me", null, false, true)
        fakes.calendar.calendarList += CalendarInfo("content://com.android.calendar/calendars/3", "Hidden", "me", null, true, false)
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("content://com.android.calendar/calendars/1")))
        val engine = run(
            decision("content.calendar_pick", params = mapOf("writable" to fixed(true)), outputs = mapOf("calendar" to "c"), yes = "{c}"),
        )
        assertEquals(listOf("content://com.android.calendar/calendars/1"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("Home"), request.items.map { it.title })

        fakes.dialogs.answers += DialogResult.Cancelled
        val cancelled = run(decision("content.calendar_pick", params = mapOf("hidden" to fixed(true))))
        assertEquals(listOf("no"), cancelled.appended())
        assertEquals(listOf("Home", "Holidays", "Hidden"), (fakes.dialogs.requests.last() as DialogRequest.Choice).items.map { it.title })
    }

    @Test
    fun `contact value types are deduced`() {
        assertEquals(ContactValueType.PHONE, ContactValueType.deduce("+49 (30) 123-456"))
        assertEquals(ContactValueType.EMAIL, ContactValueType.deduce("ann@example.org"))
        assertEquals(ContactValueType.URI, ContactValueType.deduce("content://com.android.contacts/contacts/lookup/x/1"))
        assertEquals(ContactValueType.NAME, ContactValueType.deduce("Ann*"))
        assertEquals(ContactValueType.NAME, ContactValueType.deduce("+++"))
    }

    @Test
    fun `contact query finds a contact and assigns its details`() = runTest {
        fakes.contacts.list += ContactDetails(
            "content://com.android.contacts/contacts/lookup/k/1", "Ann Example", "Annie", "ACME", "+49 30 1234",
            "ann@example.org", "Main St 1", listOf("Friends", "Work"),
        )
        val outputs = mapOf("displayName" to "n", "nickname" to "k", "company" to "c", "phone" to "p", "email" to "m",
            "postal" to "a", "groups" to "g", "contact" to "u")
        val byPhone = run(
            decision("content.contact_query", params = mapOf("value" to fixed("+4930-1234")), outputs = outputs,
                yes = "{n} {k} {c} {p} {m} {a} {g} {u}"),
        )
        assertEquals(
            listOf("Ann Example Annie ACME +49 30 1234 ann@example.org Main St 1 [\"Friends\",\"Work\"] content://com.android.contacts/contacts/lookup/k/1"),
            byPhone.appended(),
        )
        assertEquals(ContactValueType.PHONE, fakes.contacts.lookups.last().second)
        val byNick = run(decision("content.contact_query", params = mapOf("value" to fixed("ann*"), "type" to fixed("nickname"))))
        assertEquals(listOf("yes"), byNick.appended())
        val missing = run(decision("content.contact_query", params = mapOf("value" to fixed("bob@example.org"))))
        assertEquals(listOf("no"), missing.appended())
        assertEquals(ContactValueType.EMAIL, fakes.contacts.lookups.last().second)
    }

    @Test
    fun `contact pick starts the contacts picker`() = runTest {
        fakes.dialogs.answers += DialogResult.ActivityResult(-1, "content://com.android.contacts/contacts/lookup/k/1", null)
        val engine = run(decision("content.contact_pick", outputs = mapOf("contact" to "c"), yes = "{c}"))
        assertEquals(listOf("content://com.android.contacts/contacts/lookup/k/1"), engine.appended())
        val intent = (fakes.dialogs.requests.single() as DialogRequest.ActivityStart).intent
        assertEquals("android.intent.action.PICK", intent.action)
        assertEquals("content://com.android.contacts/contacts", intent.dataUri)
        fakes.dialogs.answers += DialogResult.ActivityResult(0, null, null)
        assertEquals(listOf("no"), run(decision("content.contact_pick")).appended())
    }

    @Test
    fun `content insert, update and delete convert values and arguments`() = runTest {
        val insert = run(
            action(
                "content.insert",
                params = mapOf(
                    "uri" to fixed("content://com.android.calendar/events"),
                    "values" to expr("{\"title\": \"Lunch\", \"dtstart\": 1796850000000, \"weight\": 1.5, \"note\": null}"),
                ),
                outputs = mapOf("uri" to "u"), message = "{u}",
            ),
        )
        assertEquals(listOf("content://com.android.calendar/events/1"), insert.appended())
        val values = fakes.provider.inserted.single().second
        assertEquals("Lunch", values["title"])
        assertEquals(1_796_850_000_000L, values["dtstart"])
        assertEquals(1.5, values["weight"])
        assertTrue(values.containsKey("note") && values["note"] == null)

        val update = run(
            action(
                "content.update",
                params = mapOf("uri" to fixed("content://x/items"), "where" to fixed("_id = ?"), "whereArgs" to expr("[5]"),
                    "values" to expr("{\"done\": 1}")),
                outputs = mapOf("count" to "n"), message = "{n}",
            ),
        )
        assertEquals(listOf("3"), update.appended())
        assertEquals(listOf("content://x/items", mapOf("done" to 1L), "_id = ?", listOf("5")), fakes.provider.updated.single())

        val delete = run(action("content.delete", params = mapOf("uri" to fixed("content://x/items")), outputs = mapOf("count" to "n"), message = "{n}"))
        assertEquals(listOf("3"), delete.appended())
        assertEquals(listOf("content://x/items", null, emptyList<String>()), fakes.provider.deleted.single())

        val sms = run(action("content.delete", params = mapOf("uri" to fixed("content://sms/inbox"))))
        assertTrue(failures(sms).single().contains("default messaging app"))
        val noValues = run(action("content.insert", params = mapOf("uri" to fixed("content://x"), "values" to expr("[1]"))))
        assertTrue(failures(noValues).single().contains("Values"))
    }

    @Test
    fun `content provider call passes extras and returns the result`() = runTest {
        fakes.provider.callResult = Value.Dict(linkedMapOf("value" to Value.Text("1")))
        val engine = run(
            action(
                "content.provider_call",
                params = mapOf("authority" to fixed("settings"), "method" to fixed("GET_system"), "arg" to fixed("volume_ring"),
                    "extras" to expr("{\"_user\": 0}")),
                outputs = mapOf("result" to "r"), message = "{r[\"value\"]}",
            ),
        )
        assertEquals(listOf("1"), engine.appended())
        val call = fakes.provider.calls.single()
        assertEquals(listOf("settings", "GET_system", "volume_ring"), call.take(3))
        assertEquals(Value.of(0), (call[3] as Value.Dict).entries["_user"])
        val bad = run(action("content.provider_call", params = mapOf("authority" to fixed("settings"))))
        assertTrue(failures(bad).single().contains("Call method"))
    }

    @Test
    fun `database query reads rows in the chosen shape`() = runTest {
        val file = File(fakes.root, "data/app.db").apply { parentFile.mkdirs(); writeBytes(ByteArray(1)) }
        fakes.database.result = QueryResult(listOf("id", "name", "score"), listOf(listOf(9_007_199_254_740_993L, "Ann", 2.5)))
        val dicts = run(
            action(
                "content.database_query",
                params = mapOf("file" to fixed("data/app.db"), "statement" to fixed("SELECT * FROM t WHERE id > ? AND name = ?"),
                    "args" to expr("[1, \"Ann\"]"), "resultType" to fixed("dictionaries"), "columnTypes" to fixed("bigint")),
                outputs = mapOf("result" to "r"), message = "{r[0][\"id\"]} {r[0][\"name\"]} {r[0][\"score\"]}",
            ),
        )
        assertEquals(listOf("9007199254740993 Ann 2.5"), dicts.appended())
        val (path, statement, args) = fakes.database.statements.single()
        assertEquals(file.path, path.path)
        assertEquals("SELECT * FROM t WHERE id > ? AND name = ?", statement)
        assertEquals(listOf(1L, "Ann"), args)

        val flat = run(
            action("content.database_query", params = mapOf("file" to fixed(file.path), "resultType" to fixed("concatenated")),
                outputs = mapOf("result" to "r"), message = "{#r}"),
        )
        assertEquals(listOf("3"), flat.appended())

        val missing = run(action("content.database_query", params = mapOf("file" to fixed("nope.db"))))
        assertTrue(failures(missing).single().contains("No such file"))
        fakes.storage.access = false
        val denied = run(action("content.database_query", params = mapOf("file" to fixed("data/app.db"))))
        assertTrue(failures(denied).single().contains("access all files"))
    }

    @Test
    fun `database modify creates the file and returns rows or the last id`() = runTest {
        val rows = run(
            action("content.database_modify",
                params = mapOf("file" to fixed("new.db"), "statement" to fixed("UPDATE t SET a = ?"), "args" to expr("[null]")),
                outputs = mapOf("result" to "r"), message = "{r}"),
        )
        assertEquals(listOf("2"), rows.appended())
        assertTrue(File(fakes.root, "new.db").exists())
        assertEquals(listOf(null), fakes.database.statements.single().third)
        val id = run(
            action("content.database_modify", params = mapOf("file" to fixed("new.db"), "statement" to fixed("INSERT INTO t VALUES (1)"),
                "resultType" to fixed("id")), outputs = mapOf("result" to "r"), message = "{r}"),
        )
        assertEquals(listOf("42"), id.appended())
        val noDir = run(action("content.database_modify", params = mapOf("file" to fixed("missing/dir/x.db"))))
        assertTrue(failures(noDir).single().contains("No such file"))
    }

    @Test
    fun `alarm gets the next alarm immediately`() = runTest {
        fakes.clock.next = 1_796_850_000_000
        val set = run(decision("content.alarm", outputs = mapOf("time" to "t"), yes = "{t}"))
        assertEquals(listOf("1796850000"), set.appended())
        fakes.clock.next = null
        assertEquals(listOf("no"), run(decision("content.alarm")).appended())
    }

    @Test
    fun `alarm awaits changes`() = runTest {
        val engine = engineWith(fakes)
        val flow = decision("content.alarm", outputs = mapOf("time" to "t"), proceed = "when_changed", yes = "set {t}", no = "cancelled {t}")
        engine.start(flow)
        runCurrent()
        fakes.clock.changeNext(1_796_850_000_000)
        runCurrent()
        engine.start(flow)
        runCurrent()
        fakes.clock.changeNext(null)
        runCurrent()
        assertEquals(listOf("set 1796850000", "cancelled 1796850000"), engine.appended())
    }

    @Test
    fun `alarm awaits the alarm going off or being cancelled`() = runTest {
        val now = 1_796_846_400_000L
        fakes.clock.next = now + 60_000
        val engine = engineWith(fakes)
        val flow = decision("content.alarm", outputs = mapOf("time" to "t"), proceed = "when_triggered", yes = "rang {t}", no = "cancelled {t}")
        engine.start(flow)
        runCurrent()
        advanceTimeBy(30_000)
        fakes.clock.changeNext(now + 60_000) // other changes don't end the wait
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(listOf("rang 1796846460"), engine.appended())

        fakes.clock.next = now + 600_000
        engine.start(flow)
        runCurrent()
        fakes.clock.changeNext(null)
        runCurrent()
        assertEquals(listOf("rang 1796846460", "cancelled 1796847000"), engine.appended())
    }

    @Test
    fun `alarm add and timer add hand over to the Clock app`() = runTest {
        run(
            action("content.alarm_add", params = mapOf("timeOfDay" to fixed(27_030), "label" to fixed("Wake up"),
                "weekdays" to expr("[5, 1]"), "vibrate" to fixed(true))),
        )
        assertEquals(AlarmSpec(7, 30, "Wake up", listOf(2, 6), null, true), fakes.clock.alarms.single())
        val bad = run(action("content.alarm_add", params = mapOf("timeOfDay" to fixed(90_000))))
        assertTrue(failures(bad).single().contains("Time of day"))

        run(action("content.timer_add"))
        run(action("content.timer_add", params = mapOf("duration" to fixed(90), "label" to fixed("Tea"))))
        assertEquals(listOf(600 to null, 90 to "Tea"), fakes.clock.timers)
        val zero = run(action("content.timer_add", params = mapOf("duration" to fixed(0))))
        assertTrue(failures(zero).single().contains("Duration"))
    }

    @Test
    fun `account sync blocks use the master switch or a target`() = runTest {
        val master = SyncTarget(null, null, null)
        val calendar = SyncTarget("me@example.org", "com.google", "com.android.calendar")
        fakes.sync.states[master] = true
        assertEquals(listOf("yes"), run(decision("content.account_sync_enabled")).appended())
        val target = mapOf("accountName" to fixed("me@example.org"), "accountType" to fixed("com.google"),
            "authority" to fixed("com.android.calendar"))
        assertEquals(listOf("no"), run(decision("content.account_sync_enabled", params = target)).appended())

        run(action("content.account_sync_set_state", params = target))
        assertEquals(true, fakes.sync.states[calendar])
        run(action("content.account_sync_set_state", params = mapOf("enabled" to fixed(false))))
        assertEquals(false, fakes.sync.states[master])

        run(action("content.account_sync_request", params = mapOf("accountName" to fixed("me@example.org"))))
        run(action("content.account_sync_request"))
        assertEquals(listOf(SyncTarget("me@example.org", null, null), master), fakes.sync.requests)

        val engine = engineWith(fakes)
        engine.start(decision("content.account_sync_enabled", proceed = "when_changed"))
        runCurrent()
        fakes.sync.set(calendar, false) // the master switch didn't change
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.sync.set(master, true)
        runCurrent()
        assertEquals(listOf("yes"), engine.appended())
    }
}

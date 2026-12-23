package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import java.time.DateTimeException
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.roundToInt

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

private fun BlockContext.textOrNull(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun BlockContext.seconds(id: String, label: String): Long? = number(id, label)?.let {
    if (it.isInfinite()) invalidArgument(label, "must be finite")
    (it * 1000).toLong()
}

/** Values of a "Parameters" argument: an array, or a single value. */
private fun arguments(value: Value): List<Value> = when (value) {
    Value.Null -> emptyList()
    is Value.Arr -> value.items
    else -> listOf(value)
}

/** A value for SQLite or ContentValues: Long, Double, String or null. */
internal fun sqlValue(value: Value, label: String): Any? = when (value) {
    Value.Null -> null
    is Value.Num -> value.value.let { n ->
        if (n == floor(n) && n >= Long.MIN_VALUE && n <= Long.MAX_VALUE) n.toLong() else n
    }
    is Value.Text -> value.value
    else -> invalidArgument(label, "arrays and dictionaries can't be stored")
}

/** The columns of a "Values" dictionary. */
private fun columnValues(value: Value): Map<String, Any?> {
    val dict = value as? Value.Dict ?: invalidArgument("Values", "must be a dictionary")
    if (dict.entries.isEmpty()) invalidArgument("Values", "must not be empty")
    return dict.entries.mapValues { (_, v) -> sqlValue(v, "Values") }
}

/**
 * Suspends until [untilMillis] (engine clock) or until [changes] emits, whichever is first;
 * true if the time was reached. Null = no time limit.
 */
internal suspend fun BlockContext.sleepOrChange(untilMillis: Long?, changes: Flow<Unit>): Boolean {
    if (untilMillis == null) {
        waitFor { changes.first() }
        return false
    }
    val millis = untilMillis - currentTimeMillis()
    if (millis <= 0) return true
    return coroutineScope {
        val change = async { changes.first() }
        val timer = async { sleep(millis / 1000.0, exact = true, wakeUp = true) }
        val reached = select {
            timer.onAwait { true }
            change.onAwait { false }
        }
        change.cancel()
        timer.cancel()
        reached
    }
}

// ---------------------------------------------------------------- Calendar

private val CALENDAR_URI = ParamSpec("calendar", "Calendar URI", ParamType.TEXT,
    help = "URI of the calendar, as Calendar pick? gives it, e.g. content://com.android.calendar/calendars/1.", picker = ParamPicker.CALENDAR)

private val AVAILABILITY_CHOICES = CalendarConstants.AVAILABILITY.mapIndexed { i, label -> Choice("$i", label) }

/** Calendar event add: adds an event to a calendar. */
class CalendarEventAddBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.calendar_event_add"
    override val displayName = "Calendar event add"
    override val description = "Adds an event to a calendar. The fiber proceeds immediately. If start and end are both " +
        "midnights the event becomes an all-day event. Calendar apps often add a default reminder of their own."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = "Invitations may be sent to the attendees of the new event."
    override val permissions = listOf(PersonalPermissions.readCalendar, PersonalPermissions.writeCalendar)
    override val params = listOf(
        CALENDAR_URI,
        ParamSpec("begin", "Start timestamp", ParamType.NUMBER, help = "Unix timestamp when the event begins; default is now.", unit = "s"),
        ParamSpec("end", "End timestamp", ParamType.NUMBER, help = "Unix timestamp when the event ends; default is 1 hour after the start.", unit = "s"),
        ParamSpec("timeZone", "Time zone", ParamType.TEXT, suggestions = ZoneId.getAvailableZoneIds().sorted(),
            help = "Time zone of the event, e.g. Europe/Berlin; default is the current time zone."),
        ParamSpec("title", "Title", ParamType.TEXT, help = "Event title."),
        ParamSpec("description", "Description", ParamType.TEXT, multiline = true, help = "Event description."),
        ParamSpec("location", "Location name", ParamType.TEXT, help = "Where the event takes place."),
        ParamSpec("color", "Color", ParamType.NUMBER, help = "ARGB color of the event; default is the calendar color. " +
            "If the calendar has a fixed palette the provider may refuse it."),
        ParamSpec("attendees", "Attendees", ParamType.ANY, help = "E-mail addresses: an array or a comma separated list. " +
            "Invitations may be sent.", picker = ParamPicker.EMAIL),
        ParamSpec("availability", "Availability", ParamType.CHOICE, choices = AVAILABILITY_CHOICES,
            help = "Your availability during the event; default is Busy."),
        ParamSpec("privacy", "Privacy", ParamType.CHOICE,
            choices = CalendarConstants.PRIVACY.mapIndexed { i, label -> Choice("$i", label) },
            help = "Who may see the event; default is the calendar's default."),
        ParamSpec("reminderMethod", "Reminder method", ParamType.CHOICE,
            choices = CalendarConstants.REMINDER.map { (id, label) -> Choice("$id", label) },
            help = "How the reminder is made; default is no reminder."),
        ParamSpec("reminderPeriod", "Reminder period", ParamType.DURATION, Value.ZERO,
            help = "Time before the start of the event the reminder is made; whole minutes."),
    )
    override val outputs = listOf(OutputSpec("event", "Created event URI"))

    override fun summary(block: Block) = block.paramText("title")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val calendar = ctx.textOrNull("calendar") ?: invalidArgument("Calendar URI", "is required")
        val zone = ctx.textOrNull("timeZone")?.let {
            try {
                ZoneId.of(it)
            } catch (_: DateTimeException) {
                invalidArgument("Time zone", "unknown time zone '$it'")
            }
        } ?: ctx.settings.zone
        val begin = ctx.seconds("begin", "Start timestamp") ?: ctx.currentTimeMillis()
        val end = ctx.seconds("end", "End timestamp") ?: (begin + 3_600_000)
        if (end < begin) invalidArgument("End timestamp", "is before the start")
        val (b, e, allDay) = CalendarConstants.allDay(begin, end, zone)
        val method = ctx.textOrNull("reminderMethod")?.toIntOrNull()?.takeIf { it in CalendarConstants.REMINDER }
        val period = ctx.number("reminderPeriod", "Reminder period") ?: 0.0
        if (period < 0) invalidArgument("Reminder period", "must not be negative")
        val event = NewCalendarEvent(
            calendarUri = calendar,
            beginMillis = b,
            endMillis = e,
            allDay = allDay,
            timeZone = if (allDay) "UTC" else zone.id,
            title = ctx.text("title"),
            description = ctx.text("description"),
            location = ctx.text("location"),
            color = ctx.number("color", "Color")?.toLong()?.toInt(),
            attendees = textList(ctx.param("attendees")),
            availability = ctx.textOrNull("availability")?.toIntOrNull(),
            privacy = ctx.textOrNull("privacy")?.toIntOrNull(),
            reminderMethod = method,
            reminderMinutes = (period / 60).roundToInt(),
        )
        val uri = content.fileIo { hosts.calendar.addEvent(event) }
        ctx.setOutput("event", Value.of(uri))
        return Port.OK
    }
}

/** Calendar event get: gets the details of an event. */
class CalendarEventGetBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.calendar_event_get"
    override val displayName = "Calendar event get"
    override val description = "Gets the details of a calendar event. The fiber proceeds immediately."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PersonalPermissions.readCalendar)
    override val params = listOf(
        ParamSpec("event", "Event URI", ParamType.TEXT, help = "URI of the event, e.g. from Calendar event query?."),
    )
    override val outputs = listOf(
        OutputSpec("calendar", "Calendar URI"),
        OutputSpec("begin", "Start timestamp"),
        OutputSpec("end", "End timestamp"),
        OutputSpec("allDay", "All day", "1 for an all-day event, else 0."),
        OutputSpec("timeZone", "Time zone"),
        OutputSpec("title", "Title"),
        OutputSpec("description", "Description"),
        OutputSpec("location", "Location name"),
        OutputSpec("color", "Color"),
        OutputSpec("attendees", "Attendees", "Array of e-mail addresses."),
        OutputSpec("availability", "Availability", "0 busy, 1 free, 2 tentative."),
        OutputSpec("privacy", "Privacy", "0 default, 1 confidential, 2 private, 3 public."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.textOrNull("event") ?: invalidArgument("Event URI", "is required")
        val event = content.fileIo { hosts.calendar.event(uri) }
            ?: throw BlockFailure("No such event: $uri", "FileNotFoundException")
        ctx.setOutput("calendar", Value.of(event.calendarUri))
        ctx.setOutput("begin", Value.of(event.beginMillis / 1000.0))
        ctx.setOutput("end", Value.of(event.endMillis / 1000.0))
        ctx.setOutput("allDay", Value.of(event.allDay))
        ctx.setOutput("timeZone", Value.of(event.timeZone))
        ctx.setOutput("title", Value.of(event.title))
        ctx.setOutput("description", Value.of(event.description))
        ctx.setOutput("location", Value.of(event.location))
        ctx.setOutput("color", event.color?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("attendees", Value.Arr(event.attendees.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("availability", event.availability?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("privacy", event.privacy?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** Conditions of Calendar event query? and the matching of event times shifted by the offsets. */
data class EventFilter(
    val startOffsetMillis: Long = 0,
    val endOffsetMillis: Long = 0,
    val title: String? = null,
    val description: String? = null,
    val location: String? = null,
    val attendees: List<String> = emptyList(),
    val availability: Set<Int>? = null,
    val ignoreAllDay: Boolean = false,
) {
    fun matches(e: EventInstance): Boolean =
        (title == null || globMatches(title, e.title.orEmpty())) &&
            (description == null || globMatches(description, e.description.orEmpty())) &&
            (location == null || globMatches(location, e.location.orEmpty())) &&
            (attendees.isEmpty() || e.attendees.any { a -> attendees.any { it.equals(a, ignoreCase = true) } }) &&
            (availability == null || (e.availability ?: 0) in availability) &&
            !(ignoreAllDay && e.allDay)

    fun start(e: EventInstance) = e.beginMillis + startOffsetMillis

    fun end(e: EventInstance) = e.endMillis + endOffsetMillis

    /** Occurrences that are ongoing at [now], keyed by event URI and begin. */
    fun ongoing(events: List<EventInstance>, now: Long): Map<Pair<String, Long>, EventInstance> =
        events.filter { matches(it) && start(it) <= now && now < end(it) }.associateBy { it.eventUri to it.beginMillis }

    /** The next moment after [now] an occurrence starts or ends, or null. */
    fun nextTransition(events: List<EventInstance>, now: Long): Long? =
        events.filter(::matches).flatMap { listOf(start(it), end(it)) }.filter { it > now }.minOrNull()
}

/** Calendar event query?: checks for, or awaits, calendar events. */
class CalendarEventQueryBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    private val whenTransition = ProceedMode("when_transition", "When transition",
        "Pause until an event begins (YES) or an ongoing event ends (NO).")
    override val typeId = "content.calendar_event_query"
    override val displayName = "Calendar event query?"
    override val description = "Immediately: YES if an event is ongoing or intersects the period from Minimum to Maximum " +
        "timestamp. When transition: pauses until a matching event begins (YES) or an ongoing one ends (NO). Use " +
        "Calendar event get for the details."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenTransition)
    override val permissions = listOf(PersonalPermissions.readCalendar)
    override val params = listOf(
        CALENDAR_URI.copy(help = "URI of the calendar; default is every visible calendar."),
        ParamSpec("min", "Minimum timestamp", ParamType.NUMBER, unit = "s",
            help = "Earliest time of events to match; default is now. Only with Immediately."),
        ParamSpec("max", "Maximum timestamp", ParamType.NUMBER, unit = "s",
            help = "Latest time of events to match; default is every upcoming event (one year ahead). Only with Immediately."),
        ParamSpec("startOffset", "Start offset", ParamType.DURATION, Value.ZERO,
            help = "Added to the event start when matching; negative values match early."),
        ParamSpec("endOffset", "End offset", ParamType.DURATION, Value.ZERO,
            help = "Added to the event end when matching; positive values match late."),
        ParamSpec("title", "Title", ParamType.TEXT, help = "Title of events to match, may contain * and ?; default is any."),
        ParamSpec("description", "Description", ParamType.TEXT, help = "Description to match, may contain * and ?; default is any."),
        ParamSpec("location", "Location name", ParamType.TEXT, help = "Location to match, may contain * and ?; default is any."),
        ParamSpec("attendees", "Attendees", ParamType.ANY,
            help = "E-mail addresses of which at least one must attend; default is no attendee needed.", picker = ParamPicker.EMAIL),
        ParamSpec("availability", "Availability", ParamType.CHOICES, choices = AVAILABILITY_CHOICES,
            help = "Availabilities of events to match; none checked = any."),
        ParamSpec("ignoreAllDay", "Ignore all day", ParamType.BOOLEAN, Value.FALSE, help = "Ignore all-day events."),
    )
    override val outputs = listOf(OutputSpec("events", "Event URIs", "Array of the intersecting or transitioning events."))

    override fun summary(block: Block) = block.paramText("title")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val calendar = ctx.textOrNull("calendar")
        val filter = EventFilter(
            startOffsetMillis = ctx.seconds("startOffset", "Start offset") ?: 0,
            endOffsetMillis = ctx.seconds("endOffset", "End offset") ?: 0,
            title = ctx.textOrNull("title"),
            description = ctx.textOrNull("description"),
            location = ctx.textOrNull("location"),
            attendees = textList(ctx.param("attendees")),
            availability = ctx.choiceIds("availability").map {
                it.toDoubleOrNull()?.toInt() ?: invalidArgument("Availability", "'$it' is not 0, 1 or 2")
            }.toSet().ifEmpty { null },
            ignoreAllDay = ctx.param("ignoreAllDay").truthy,
        )
        // the provider is asked for a range widened by the offsets
        val before = maxOf(0, filter.startOffsetMillis)
        val after = maxOf(0, -filter.endOffsetMillis)
        suspend fun load(from: Long, to: Long) =
            content.fileIo { hosts.calendar.instances(calendar, from - before - after, to + before + after) }

        if (ctx.proceed != whenTransition.id) {
            val min = ctx.seconds("min", "Minimum timestamp") ?: ctx.currentTimeMillis()
            val max = ctx.seconds("max", "Maximum timestamp") ?: (min + YEAR)
            if (max < min) invalidArgument("Maximum timestamp", "is before the minimum")
            val found = load(min, max).filter { filter.matches(it) && filter.start(it) <= max && filter.end(it) > min }
            ctx.setOutput("events", uris(found))
            return if (found.isEmpty()) Port.NO else Port.YES
        }
        var now = ctx.currentTimeMillis()
        var ongoing = filter.ongoing(load(now, now + WINDOW), now)
        while (true) {
            val next = filter.nextTransition(load(now, now + WINDOW), now) ?: (now + WINDOW)
            ctx.sleepOrChange(next, hosts.calendar.changes())
            now = ctx.currentTimeMillis()
            val current = filter.ongoing(load(now, now + WINDOW), now)
            val begun = current.filterKeys { it !in ongoing }.values.toList()
            val ended = ongoing.filterKeys { it !in current }.values.toList()
            ongoing = current
            if (begun.isNotEmpty()) {
                ctx.setOutput("events", uris(begun))
                return Port.YES
            }
            if (ended.isNotEmpty()) {
                ctx.setOutput("events", uris(ended))
                return Port.NO
            }
        }
    }

    private fun uris(events: List<EventInstance>) =
        Value.Arr(events.map { it.eventUri }.distinct().mapTo(ArrayList()) { Value.Text(it) })

    private companion object {
        const val YEAR = 366L * 24 * 3_600_000
        /** How far ahead When transition looks for the next start or end. */
        const val WINDOW = 7L * 24 * 3_600_000
    }
}

/** Calendar pick?: lets the user choose a calendar. */
class CalendarPickBlock(ui: UiHosts, private val hosts: PersonalHosts) : DialogBlock(ui) {
    override val typeId = "content.calendar_pick"
    override val displayName = "Calendar pick?"
    override val description = "Lets the user choose a calendar. The fiber pauses until a calendar was chosen (YES), " +
        "or the dialog was cancelled or the timeout expired (NO)."
    override val category = BlockCategory.CONTENT
    override val permissions = listOf(PersonalPermissions.readCalendar)
    override val params = listOf(
        ParamSpec("writable", "Writable", ParamType.BOOLEAN, Value.FALSE, help = "Only show calendars events can be added to."),
        ParamSpec("hidden", "Hidden", ParamType.BOOLEAN, Value.FALSE,
            help = "Also show hidden calendars, which likely aren't meant to be used."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("calendar", "Calendar URI"))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val writable = ctx.param("writable").truthy
        val hidden = ctx.param("hidden").truthy
        val list = hosts.calendar.calendars().filter { (!writable || it.writable) && (hidden || it.visible) }
        if (list.isEmpty()) throw BlockFailure("No calendar", "IllegalStateException")
        return DialogRequest.Choice(
            title = "Choose calendar",
            items = list.map { ChoiceItem(Value.Text(it.uri), it.name, it.accountName) },
            preselected = emptyList(),
            multiSelect = false,
            allowNone = false,
            sort = false,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val key = (result as? DialogResult.Chosen)?.keys?.firstOrNull() ?: return Port.NO
        ctx.setOutput("calendar", key)
        return Port.YES
    }
}

// ---------------------------------------------------------------- Contacts

/** Contact query?: finds a contact and gets its details. */
class ContactQueryBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.contact_query"
    override val displayName = "Contact query?"
    override val description = "Searches for a contact and gets its details. The fiber proceeds immediately: YES if a " +
        "contact was found, NO if not."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.DECISION
    override val permissions = listOf(PersonalPermissions.readContacts)
    override val params = listOf(
        ParamSpec("value", "Lookup value", ParamType.TEXT,
            help = "Value to search for; names and nicknames may contain * and ?."),
        ParamSpec("type", "Value type", ParamType.CHOICE,
            choices = ContactValueType.entries.map { Choice(it.id, it.label) },
            help = "What the value is; default is deduced from the value (URI, e-mail, phone number, else name)."),
    )
    override val outputs = listOf(
        OutputSpec("displayName", "Display name"),
        OutputSpec("nickname", "Nickname"),
        OutputSpec("company", "Company name"),
        OutputSpec("phone", "Primary phone number"),
        OutputSpec("email", "Primary e-mail"),
        OutputSpec("postal", "Primary postal address"),
        OutputSpec("groups", "Groups", "Array of the titles of the contact's groups."),
        OutputSpec("contact", "Contact URI"),
    )

    override fun summary(block: Block) = block.paramText("value")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val value = ctx.textOrNull("value") ?: invalidArgument("Lookup value", "is required")
        val type = ContactValueType.of(ctx.textOrNull("type")) ?: ContactValueType.deduce(value)
        val found = content.fileIo { hosts.contacts.find(value, type) } ?: return Port.NO
        ctx.setOutput("displayName", Value.of(found.displayName))
        ctx.setOutput("nickname", Value.of(found.nickname))
        ctx.setOutput("company", Value.of(found.company))
        ctx.setOutput("phone", Value.of(found.phone))
        ctx.setOutput("email", Value.of(found.email))
        ctx.setOutput("postal", Value.of(found.postalAddress))
        ctx.setOutput("groups", Value.Arr(found.groups.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("contact", Value.of(found.uri))
        return Port.YES
    }
}

/** Contact pick?: lets the user choose a contact in the Contacts app. */
class ContactPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "content.contact_pick"
    override val displayName = "Contact pick?"
    override val description = "Lets the user choose a contact in the Contacts app. The fiber pauses until a contact " +
        "was chosen (YES), or the user cancelled or the timeout expired (NO). Use Contact query? for its details."
    override val category = BlockCategory.CONTENT
    override val params = DIALOG_TAIL
    override val outputs = listOf(OutputSpec("contact", "Contact URI"))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.ActivityStart(
        "Choose contact",
        IntentSpec(action = "android.intent.action.PICK", dataUri = "content://com.android.contacts/contacts"),
        null,
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val r = result as? DialogResult.ActivityResult ?: return Port.NO
        if (r.code != RESULT_OK || r.uri == null) return Port.NO
        ctx.setOutput("contact", Value.of(r.uri))
        return Port.YES
    }

    private companion object {
        const val RESULT_OK = -1
    }
}

// ---------------------------------------------------------------- Content providers

private const val SMS_NOTE = "Only the default messaging app may change content://sms and content://mms-sms."
private const val CAUTION = "Advanced: wrong use may corrupt or delete data of other apps."

private val WHERE = ParamSpec("where", "Where clause", ParamType.TEXT,
    help = "SQL WHERE clause selecting part of the content; default is all content.")
private val WHERE_ARGS = ParamSpec("whereArgs", "Parameters", ParamType.ANY,
    help = "Array of values replacing each ? in the Where clause.")
private val VALUES = ParamSpec("values", "Values", ParamType.ANY,
    help = "Dictionary of the columns and their values, e.g. {\"title\": \"Lunch\"}.")

private fun BlockContext.whereArgs() = arguments(param("whereArgs")).map { it.toText() }

private fun BlockContext.contentUri() = textOrNull("uri") ?: invalidArgument("Content URI", "is required")

/** Content delete: deletes content of another app. */
class ContentDeleteBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.delete"
    override val displayName = "Content delete"
    override val description = "Deletes content of another app, such as contacts or calendar events. The fiber pauses " +
        "until the content was deleted. $SMS_NOTE"
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = CAUTION
    override val params = listOf(CONTENT_URI.copy(help = "URI of the content to delete."), WHERE, WHERE_ARGS)
    override val outputs = listOf(OutputSpec("count", "Number of rows deleted"))

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.contentUri()
        val where = ctx.textOrNull("where")
        val args = ctx.whereArgs()
        val count = content.fileIo { hosts.provider.delete(uri, where, args) }
        ctx.setOutput("count", Value.of(count))
        return Port.OK
    }
}

/** Content insert: inserts new content into another app. */
class ContentInsertBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.insert"
    override val displayName = "Content insert"
    override val description = "Inserts new content into another app, such as contacts or calendar events. The fiber " +
        "pauses until the content was inserted. $SMS_NOTE"
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = CAUTION
    override val params = listOf(CONTENT_URI.copy(help = "URI of the content table to insert into."), VALUES)
    override val outputs = listOf(OutputSpec("uri", "Content URI", "URI of the inserted content."))

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.contentUri()
        val values = columnValues(ctx.param("values"))
        val inserted = content.fileIo { hosts.provider.insert(uri, values) }
        ctx.setOutput("uri", Value.of(inserted))
        return Port.OK
    }
}

/** Content update: updates content of another app. */
class ContentUpdateBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.update"
    override val displayName = "Content update"
    override val description = "Updates content of another app, such as contacts or calendar events. The fiber pauses " +
        "until the content was updated. $SMS_NOTE"
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = CAUTION
    override val params = listOf(CONTENT_URI.copy(help = "URI of the content to update."), WHERE, WHERE_ARGS, VALUES)
    override val outputs = listOf(OutputSpec("count", "Number of rows updated"))

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.contentUri()
        val values = columnValues(ctx.param("values"))
        val where = ctx.textOrNull("where")
        val args = ctx.whereArgs()
        val count = content.fileIo { hosts.provider.update(uri, values, where, args) }
        ctx.setOutput("count", Value.of(count))
        return Port.OK
    }
}

/** Content provider call: calls a method of a content provider. */
class ContentProviderCallBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.provider_call"
    override val displayName = "Content provider call"
    override val description = "Calls a method of a content provider. The fiber pauses until the call has completed."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = CAUTION
    override val params = listOf(
        ParamSpec("authority", "Provider authority", ParamType.TEXT, suggestions = listOf("settings", "media", "com.android.contacts"),
            help = "URI authority of the content provider, e.g. settings."),
        ParamSpec("method", "Call method", ParamType.TEXT, help = "Name of the method to call."),
        ParamSpec("arg", "Call argument", ParamType.TEXT, help = "Text argument of the call."),
        ParamSpec("extras", "Extras", ParamType.ANY,
            help = "Dictionary of call arguments; entries without a fitting type may need a conversion type."),
    )
    override val outputs = listOf(OutputSpec("result", "Result", "Dictionary with the results of the call."))

    override fun summary(block: Block) = block.paramText("method")?.let { "Call $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val authority = ctx.textOrNull("authority") ?: invalidArgument("Provider authority", "is required")
        val method = ctx.textOrNull("method") ?: invalidArgument("Call method", "is required")
        val extras = when (val v = ctx.param("extras")) {
            Value.Null -> null
            is Value.Dict -> v
            else -> invalidArgument("Extras", "must be a dictionary")
        }
        val arg = ctx.text("arg")
        val result = content.fileIo { hosts.provider.call(authority, method, arg, extras) }
        ctx.setOutput("result", result)
        return Port.OK
    }
}

// ---------------------------------------------------------------- Databases

private val DATABASE_FILE = ParamSpec("file", "Database file", ParamType.TEXT, help = "Path of the SQLite database file.", picker = ParamPicker.FILE)
private val STATEMENT = ParamSpec("statement", "Statement", ParamType.TEXT, multiline = true,
    help = "SQL statement; default is to only open the database file.")
private val RESULT_TYPE = ParamSpec("resultType", "Result type", ParamType.CHOICE, Value.Text("arrays"),
    choices = listOf(
        Choice("arrays", "Rows as arrays"), Choice("dictionaries", "Rows as dictionaries"), Choice("concatenated", "Concatenated rows"),
    ),
    help = "Rows as arrays: an array of rows, each an array of column values. Rows as dictionaries: each row a " +
        "dictionary by column name. Concatenated rows: one flat array of all values.")
private val STATEMENT_ARGS = ParamSpec("args", "Parameters", ParamType.ANY,
    help = "Array of values replacing each ? in the statement.")

/** Database query: runs a query on an SQLite database file. */
class DatabaseQueryBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.database_query"
    override val displayName = "Database query"
    override val description = "Queries an SQLite database file, opened read-only; use Database modify for statements " +
        "that change data. The fiber pauses until the statement was executed. Binary (blob) columns are left out and " +
        "at most 500 rows are returned."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        DATABASE_FILE.copy(help = "Path of an existing SQLite database file."),
        STATEMENT,
        STATEMENT_ARGS,
        RESULT_TYPE,
        ParamSpec("columnTypes", "Column result types", ParamType.CHOICE, Value.Text("default"),
            choices = listOf(Choice("default", "Default"), Choice("bigint", "Bigint")),
            help = "Default: integers and floats as numbers. Bigint: integers as text, exact for all 64-bit values."),
    )
    override val outputs = listOf(OutputSpec("result", "Result"))

    override fun summary(block: Block) = block.paramText("statement")?.let { "Query $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        content.storage.checkAccess()
        val file = content.storage.resolve(ctx.requiredPath("file", "Database file"))
        val args = arguments(ctx.param("args")).map { sqlValue(it, "Parameters") }
        val type = ctx.text("resultType") ?: "arrays"
        val bigint = ctx.text("columnTypes") == "bigint"
        val statement = ctx.textOrNull("statement")
        val result = content.fileIo {
            if (!file.isFile) notFound(file)
            hosts.database.query(file, statement, args, ContentQueryBlock.MAX_ROWS)
        }
        val rows = if (bigint) result.copy(rows = result.rows.map { row -> row.map { if (it is Long) it.toString() else it } }) else result
        ctx.setOutput("result", ContentQueryBlock.toValue(rows, type))
        return Port.OK
    }
}

/** Database modify: runs a statement that changes an SQLite database file. */
class DatabaseModifyBlock(private val hosts: PersonalHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.database_modify"
    override val displayName = "Database modify"
    override val description = "Changes an SQLite database file, created if it doesn't exist. The fiber pauses until " +
        "the statement was executed. Avoid transactions over several blocks: an unfinished one is lost if FlowPilot stops."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        DATABASE_FILE.copy(help = "Path of an existing database file, or where to create one."),
        STATEMENT,
        STATEMENT_ARGS,
        ParamSpec("resultType", "Result type", ParamType.CHOICE, Value.Text("rows"),
            choices = listOf(Choice("rows", "Number of rows affected"), Choice("id", "Last inserted row id")),
            help = "What Result gets; default is the number of rows deleted or updated."),
    )
    override val outputs = listOf(OutputSpec("result", "Result"))

    override fun summary(block: Block) = block.paramText("statement")?.let { "Modify $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        content.storage.checkAccess()
        val file = content.storage.resolve(ctx.requiredPath("file", "Database file"))
        val args = arguments(ctx.param("args")).map { sqlValue(it, "Parameters") }
        val lastId = ctx.text("resultType") == "id"
        val statement = ctx.textOrNull("statement")
        val result = content.fileIo {
            file.parentFile?.let { if (!it.isDirectory) notFound(it) }
            hosts.database.modify(file, statement, args, lastId)
        }
        ctx.setOutput("result", Value.of(result))
        return Port.OK
    }
}

// ---------------------------------------------------------------- Clock app

/** Alarm?: gets or awaits the next alarm clock. */
class AlarmBlock(private val hosts: PersonalHosts) : BlockDefinition {
    private val whenTriggered = ProceedMode("when_triggered", "When triggered",
        "Pause until the next alarm has gone off (YES) or was cancelled (NO).")
    override val typeId = "content.alarm"
    override val displayName = "Alarm?"
    override val description = "Gets or awaits the next alarm of the Clock app (any app's alarm clock). Immediately: YES " +
        "if an alarm is set. When changed: pauses until an alarm was set (YES) or cancelled (NO). When triggered: " +
        "pauses until the alarm went off (YES) or was cancelled (NO). Not all devices report alarms reliably."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED, whenTriggered)
    override val outputs = listOf(OutputSpec("time", "Alarm timestamp", "Unix timestamp of the next or cancelled alarm."))

    override suspend fun execute(ctx: BlockContext): Port {
        val clock = hosts.clock
        var next = clock.nextAlarmMillis()
        when (ctx.proceed) {
            WHEN_CHANGED.id -> {
                val before = next
                next = ctx.waitFor { clock.nextAlarmChanges().first { clock.nextAlarmMillis() != before }; clock.nextAlarmMillis() }
                if (next == null) {
                    ctx.setOutput("time", before?.let { Value.of(it / 1000.0) } ?: Value.Null)
                    return Port.NO
                }
            }
            whenTriggered.id -> {
                while (true) {
                    val target = next
                    if (target == null) {
                        next = ctx.waitFor { clock.nextAlarmChanges().first(); clock.nextAlarmMillis() }
                        continue
                    }
                    val reached = ctx.sleepOrChange(target, clock.nextAlarmChanges())
                    val now = ctx.currentTimeMillis()
                    next = clock.nextAlarmMillis()
                    when {
                        reached || now >= target - TOLERANCE -> {
                            ctx.setOutput("time", Value.of(target / 1000.0))
                            return Port.YES
                        }
                        next == null || next > target -> {
                            ctx.setOutput("time", Value.of(target / 1000.0))
                            return Port.NO
                        }
                    }
                }
            }
        }
        ctx.setOutput("time", next?.let { Value.of(it / 1000.0) } ?: Value.Null)
        return if (next == null) Port.NO else Port.YES
    }

    private companion object {
        /** A change this close before the alarm time counts as the alarm going off. */
        const val TOLERANCE = 2_000L
    }
}

/** Alarm add: adds an alarm in the Clock app. */
class AlarmAddBlock(private val hosts: PersonalHosts) : BlockDefinition {
    override val typeId = "content.alarm_add"
    override val displayName = "Alarm add"
    override val description = "Adds an alarm in the default Clock app. The fiber proceeds immediately. Android only " +
        "supports whole minutes; a Clock app may keep only one alarm per time and weekday. From the background this " +
        "needs the \"appear on top\" privilege."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("timeOfDay", "Time of day", ParamType.DURATION, Value.ZERO, help = "Seconds past midnight; default is midnight."),
        ParamSpec("label", "Label", ParamType.TEXT, help = "Alarm label."),
        ParamSpec("weekdays", "Repeat weekdays", ParamType.CHOICES,
            choices = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
                .mapIndexed { i, name -> Choice("$i", name) },
            help = "Repeat on these weekdays; none checked = no repeat. As expression: an array of 0 (Sunday) to 6."),
        ParamSpec("sound", "Sound URI", ParamType.TEXT, help = "URI of the alarm sound, e.g. from Ringtone pick?; \"silent\" for none.", picker = ParamPicker.SOUND),
        ParamSpec("vibrate", "Vibrate", ParamType.BOOLEAN, Value.Null, help = "Vibrate when the alarm goes off; unset = app default."),
    )

    override fun summary(block: Block) = block.paramText("label")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val seconds = ctx.number("timeOfDay", "Time of day") ?: 0.0
        if (seconds < 0 || seconds >= 86_400) invalidArgument("Time of day", "must be from 0 to 86399 seconds")
        val minutes = (seconds / 60).toInt()
        val days = ctx.choiceIds("weekdays").map {
            val n = it.toDoubleOrNull()?.toInt() ?: invalidArgument("Repeat weekdays", "'$it' is not 0 to 6")
            if (n !in 0..6) invalidArgument("Repeat weekdays", "'$it' is not 0 to 6")
            n + 1
        }.distinct().sorted()
        val vibrate = ctx.param("vibrate").let { if (it == Value.Null) null else it.truthy }
        hosts.clock.addAlarm(AlarmSpec(minutes / 60, minutes % 60, ctx.text("label"), days, ctx.textOrNull("sound"), vibrate))
        return Port.OK
    }
}

/** Timer add: starts a countdown timer in the Clock app. */
class TimerAddBlock(private val hosts: PersonalHosts) : BlockDefinition {
    override val typeId = "content.timer_add"
    override val displayName = "Timer add"
    override val description = "Starts a countdown timer in the default Clock app. The fiber proceeds immediately. From " +
        "the background this needs the \"appear on top\" privilege."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("duration", "Duration", ParamType.DURATION, Value.of(600), help = "Countdown in seconds; default is 10 minutes."),
        ParamSpec("label", "Label", ParamType.TEXT, help = "Timer label."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val seconds = ctx.number("duration", "Duration") ?: 600.0
        if (seconds < 1 || seconds > 86_400) invalidArgument("Duration", "must be from 1 second to 24 hours")
        hosts.clock.addTimer(seconds.roundToInt(), ctx.text("label"))
        return Port.OK
    }
}

// ---------------------------------------------------------------- Account sync

private val SYNC_PARAMS = listOf(
    ParamSpec("accountName", "Account name", ParamType.TEXT, help = "Name of the account; default is every accessible account."),
    ParamSpec("accountType", "Account type", ParamType.TEXT, suggestions = listOf("com.google"),
        help = "Type of account, e.g. com.google; default is every type."),
    ParamSpec("authority", "Data authority", ParamType.TEXT,
        suggestions = listOf("com.android.contacts", "com.android.calendar", "gmail-ls"),
        help = "Type of synced data, e.g. com.android.calendar; default is everything."),
)

private const val SYNC_NOTE = "Without any argument the master auto-sync switch is used. Since Android 8 only accounts " +
    "the user made accessible (e.g. with Account pick?) can be used."

private fun BlockContext.syncTarget() = SyncTarget(textOrNull("accountName"), textOrNull("accountType"), textOrNull("authority"))

/** Account sync request: requests a manual sync. */
class AccountSyncRequestBlock(private val hosts: PersonalHosts) : BlockDefinition {
    override val typeId = "content.account_sync_request"
    override val displayName = "Account sync request"
    override val description = "Requests a manual sync of account data. The fiber proceeds immediately. Without any " +
        "argument every accessible account is synced."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = SYNC_PARAMS

    override fun summary(block: Block) = block.paramText("accountName")?.let { "Sync $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.sync.request(ctx.syncTarget())
        return Port.OK
    }
}

/** Account sync enabled?: checks or awaits the auto-sync state. */
class AccountSyncEnabledBlock(private val hosts: PersonalHosts) : BlockDefinition {
    override val typeId = "content.account_sync_enabled"
    override val displayName = "Account sync enabled?"
    override val description = "Checks whether automatic sync of account data is enabled (YES) or disabled (NO). " + SYNC_NOTE
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = SYNC_PARAMS

    override suspend fun execute(ctx: BlockContext): Port {
        val target = ctx.syncTarget()
        val sync = hosts.sync
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = sync.enabled(target)
            ctx.waitFor { sync.changes().first { sync.enabled(target) != initial } }
        }
        return if (sync.enabled(target)) Port.YES else Port.NO
    }
}

/** Account sync set state: enables or disables auto-sync. */
class AccountSyncSetStateBlock(private val hosts: PersonalHosts) : BlockDefinition {
    override val typeId = "content.account_sync_set_state"
    override val displayName = "Account sync set state"
    override val description = "Enables or disables automatic sync of account data. The fiber proceeds immediately. " + SYNC_NOTE
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = SYNC_PARAMS + ParamSpec("enabled", "Auto-sync", ParamType.BOOLEAN, Value.TRUE,
        help = "Whether to enable (checked) or disable auto-sync.")

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.sync.setEnabled(ctx.syncTarget(), ctx.param("enabled").truthy)
        return Port.OK
    }
}

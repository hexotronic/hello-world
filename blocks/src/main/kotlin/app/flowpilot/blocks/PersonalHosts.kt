package app.flowpilot.blocks

import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Android permissions of the calendar, contact, alarm and sync blocks (RESEARCH §30). */
object PersonalPermissions {
    const val READ_CALENDAR = "android.permission.READ_CALENDAR"
    const val WRITE_CALENDAR = "android.permission.WRITE_CALENDAR"
    const val READ_CONTACTS = "android.permission.READ_CONTACTS"

    internal val readCalendar = PermissionSpec(READ_CALENDAR, "read calendar events")
    internal val writeCalendar = PermissionSpec(WRITE_CALENDAR, "add calendar events")
    internal val readContacts = PermissionSpec(READ_CONTACTS, "read contacts")
}

/** A calendar of the calendar provider. */
data class CalendarInfo(
    /** `content://com.android.calendar/calendars/ID`. */
    val uri: String,
    val name: String,
    val accountName: String?,
    val color: Int?,
    val writable: Boolean,
    val visible: Boolean,
)

/** Arguments of Calendar event add; times in epoch milliseconds, all-day events at UTC midnights. */
data class NewCalendarEvent(
    val calendarUri: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val timeZone: String,
    val title: String?,
    val description: String?,
    val location: String?,
    val color: Int?,
    val attendees: List<String>,
    val availability: Int?,
    val privacy: Int?,
    /** CalendarContract.Reminders METHOD_* or null for no reminder. */
    val reminderMethod: Int?,
    val reminderMinutes: Int,
)

/** An event as Calendar event get reports it. */
data class CalendarEvent(
    val uri: String,
    val calendarUri: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val timeZone: String?,
    val title: String?,
    val description: String?,
    val location: String?,
    val color: Int?,
    val attendees: List<String>,
    val availability: Int?,
    val privacy: Int?,
)

/** One occurrence of an event (recurring events have several). */
data class EventInstance(
    val eventUri: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val title: String?,
    val description: String?,
    val location: String?,
    val availability: Int?,
    val attendees: List<String>,
)

/** The calendar provider. */
interface CalendarHost {
    fun calendars(): List<CalendarInfo>

    /** Adds the event and its attendees and reminder; returns the event URI. */
    fun addEvent(event: NewCalendarEvent): String

    /** The event, or null if there's none at [uri]. */
    fun event(uri: String): CalendarEvent?

    /**
     * Occurrences intersecting [fromMillis]..[toMillis], of calendar [calendarUri] or of all
     * visible calendars if null.
     */
    fun instances(calendarUri: String?, fromMillis: Long, toMillis: Long): List<EventInstance>

    /** Emits each time calendar content changed. */
    fun changes(): Flow<Unit>
}

/** Event constants of the calendar provider (CalendarContract.EventsColumns, RemindersColumns). */
object CalendarConstants {
    const val EVENTS_URI = "content://com.android.calendar/events"
    const val CALENDARS_URI = "content://com.android.calendar/calendars"

    /** Availability: busy 0, free 1, tentative 2. */
    val AVAILABILITY = listOf("Busy", "Free", "Tentative")

    /** Access level: default 0, confidential 1, private 2, public 3. */
    val PRIVACY = listOf("Default", "Confidential", "Private", "Public")

    /** Reminder methods 1–4 (0 is the provider's default). */
    val REMINDER = mapOf(1 to "Alert", 2 to "E-mail", 3 to "SMS", 4 to "Alarm")

    /**
     * Calendar event add: if begin and end are midnights in [zone] the event is "all day", which
     * the provider stores as UTC midnights; returns the (possibly moved) times and the flag.
     */
    fun allDay(beginMillis: Long, endMillis: Long, zone: ZoneId): Triple<Long, Long, Boolean> {
        val begin = Instant.ofEpochMilli(beginMillis).atZone(zone)
        val end = Instant.ofEpochMilli(endMillis).atZone(zone)
        if (begin.toLocalTime() != LocalTime.MIDNIGHT || end.toLocalTime() != LocalTime.MIDNIGHT || endMillis <= beginMillis) {
            return Triple(beginMillis, endMillis, false)
        }
        fun utc(date: LocalDate) = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return Triple(utc(begin.toLocalDate()), utc(end.toLocalDate()), true)
    }
}

/** How Contact query? interprets its lookup value. */
enum class ContactValueType(val id: String, val label: String) {
    PHONE("phone", "Phone number"),
    EMAIL("email", "E-mail address"),
    NAME("name", "Display name"),
    NICKNAME("nickname", "Nickname"),
    URI("uri", "Contact URI"),
    ;

    companion object {
        fun of(id: String?): ContactValueType? = entries.firstOrNull { it.id == id }

        /** Default: deduced from the value itself. */
        fun deduce(value: String): ContactValueType {
            val v = value.trim()
            return when {
                v.startsWith("content:", ignoreCase = true) -> URI
                v.contains('@') -> EMAIL
                v.isNotEmpty() && v.all { it.isDigit() || it in "+-() ./#*" } && v.any { it.isDigit() } -> PHONE
                else -> NAME
            }
        }
    }
}

/** Details of a contact found by Contact query?. */
data class ContactDetails(
    val uri: String,
    val displayName: String?,
    val nickname: String?,
    val company: String?,
    val phone: String?,
    val email: String?,
    val postalAddress: String?,
    val groups: List<String>,
)

/** The contacts provider. */
interface ContactHost {
    /** First contact matching [value]; names and nicknames may be glob patterns. */
    fun find(value: String, type: ContactValueType): ContactDetails?
}

/** Write access to content providers and provider calls. */
interface ProviderHost {
    /** Values are Long, Double, String or null. Returns the URI of the inserted content. */
    fun insert(uri: String, values: Map<String, Any?>): String?

    fun update(uri: String, values: Map<String, Any?>, where: String?, whereArgs: List<String>): Int

    fun delete(uri: String, where: String?, whereArgs: List<String>): Int

    /** ContentResolver.call; [extras] with conversion types as Intent extras. Returns the result bundle. */
    fun call(authority: String, method: String, arg: String?, extras: Value.Dict?): Value
}

/** SQLite database files. */
interface DatabaseHost {
    /** Runs [statement] on [file] opened read-only; null = only open it. Arguments are Long, Double, String or null. */
    fun query(file: File, statement: String?, args: List<Any?>, maxRows: Int): QueryResult

    /**
     * Runs [statement] on [file], created if missing; returns the id of the last inserted row if
     * [lastInsertId], else the number of changed rows.
     */
    fun modify(file: File, statement: String?, args: List<Any?>, lastInsertId: Boolean): Long
}

/** Alarm of Alarm add, handed to the default Clock app. */
data class AlarmSpec(
    val hour: Int,
    val minutes: Int,
    val label: String?,
    /** java.util.Calendar weekdays 1 (Sunday) to 7, or empty for no repeat. */
    val days: List<Int>,
    val ringtone: String?,
    val vibrate: Boolean?,
)

/** The default Clock app and the system's next alarm clock. */
interface ClockHost {
    /** Epoch milliseconds of the next alarm clock, null if none. */
    fun nextAlarmMillis(): Long?

    /** Emits each time the next alarm clock changed. */
    fun nextAlarmChanges(): Flow<Unit>

    fun addAlarm(alarm: AlarmSpec)

    fun addTimer(seconds: Int, label: String?)
}

/** Which accounts and data of account sync a block means; all null = the master switch. */
data class SyncTarget(val accountName: String?, val accountType: String?, val authority: String?) {
    val master: Boolean get() = accountName == null && accountType == null && authority == null
}

/** Account data sync of the sync manager. */
interface SyncHost {
    fun request(target: SyncTarget)

    /** Master switch, or true if auto-sync is on for every matching account and authority. */
    fun enabled(target: SyncTarget): Boolean

    fun setEnabled(target: SyncTarget, enabled: Boolean)

    /** Emits each time sync settings changed. */
    fun changes(): Flow<Unit>
}

/** Everything the calendar, contact, provider, database, alarm and sync blocks need (RESEARCH §30). */
data class PersonalHosts(
    val calendar: CalendarHost,
    val contacts: ContactHost,
    val provider: ProviderHost,
    val database: DatabaseHost,
    val clock: ClockHost,
    val sync: SyncHost,
)

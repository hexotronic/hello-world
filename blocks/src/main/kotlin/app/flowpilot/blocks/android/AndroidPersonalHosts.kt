package app.flowpilot.blocks.android

import android.accounts.Account
import android.accounts.AccountManager
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteProgram
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.AlarmSpec
import app.flowpilot.blocks.CalendarEvent
import app.flowpilot.blocks.CalendarHost
import app.flowpilot.blocks.CalendarInfo
import app.flowpilot.blocks.ClockHost
import app.flowpilot.blocks.ContactDetails
import app.flowpilot.blocks.ContactHost
import app.flowpilot.blocks.ContactValueType
import app.flowpilot.blocks.DatabaseHost
import app.flowpilot.blocks.EventInstance
import app.flowpilot.blocks.ExtrasCodec
import app.flowpilot.blocks.NewCalendarEvent
import app.flowpilot.blocks.PersonalHosts
import app.flowpilot.blocks.ProviderHost
import app.flowpilot.blocks.QueryResult
import app.flowpilot.blocks.SyncHost
import app.flowpilot.blocks.SyncTarget
import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Android implementations of [PersonalHosts] (RESEARCH §30). */
object AndroidPersonalHosts {
    fun create(context: Context): PersonalHosts {
        val app = context.applicationContext
        return PersonalHosts(
            calendar = AndroidCalendarHost(app),
            contacts = AndroidContactHost(app),
            provider = AndroidProviderHost(app),
            database = AndroidDatabaseHost(),
            clock = AndroidClockHost(app),
            sync = AndroidSyncHost(app),
        )
    }
}

/** Runs a provider operation, turning its exceptions into block failures. */
private fun <T> guarded(what: String, block: () -> T): T = try {
    block()
} catch (e: BlockFailure) {
    throw e
} catch (e: SecurityException) {
    throw BlockFailure(e.message ?: "No permission to access $what", "SecurityException", e)
} catch (e: IllegalArgumentException) {
    throw BlockFailure(e.message ?: "Invalid argument for $what", "IllegalArgumentException", e)
} catch (e: UnsupportedOperationException) {
    throw BlockFailure(e.message ?: "Not supported by $what", "UnsupportedOperationException", e)
} catch (e: SQLiteException) {
    throw BlockFailure(e.message ?: "SQL error in $what", e.javaClass.simpleName, e)
} catch (e: IllegalStateException) {
    throw BlockFailure(e.message ?: "Can't access $what", "IllegalStateException", e)
}

private fun Cursor.string(column: String): String? = getColumnIndex(column).let { if (it < 0 || isNull(it)) null else getString(it) }

private fun Cursor.long(column: String): Long? = getColumnIndex(column).let { if (it < 0 || isNull(it)) null else getLong(it) }

private fun Cursor.int(column: String): Int? = long(column)?.toInt()

/** Emits each time content below [uri] changed. */
private fun ContentResolver.changes(uri: Uri): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            trySend(Unit)
        }
    }
    registerContentObserver(uri, true, observer)
    awaitClose { unregisterContentObserver(observer) }
}

/** Calendar provider (CalendarContract). */
class AndroidCalendarHost(private val context: Context) : CalendarHost {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun calendars(): List<CalendarInfo> = guarded("calendars") {
        val projection = arrayOf(
            CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.VISIBLE,
        )
        resolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { cur ->
            buildList {
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    add(
                        CalendarInfo(
                            uri = ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id).toString(),
                            name = cur.string(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME) ?: "Calendar $id",
                            accountName = cur.string(CalendarContract.Calendars.ACCOUNT_NAME),
                            color = cur.int(CalendarContract.Calendars.CALENDAR_COLOR),
                            writable = (cur.int(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL) ?: 0) >=
                                CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
                            visible = (cur.int(CalendarContract.Calendars.VISIBLE) ?: 1) != 0,
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    private fun calendarId(uri: String): Long =
        Uri.parse(uri).lastPathSegment?.toLongOrNull() ?: throw BlockFailure("Not a calendar URI: $uri", "IllegalArgumentException")

    override fun addEvent(event: NewCalendarEvent): String = guarded("the calendar") {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId(event.calendarUri))
            put(CalendarContract.Events.DTSTART, event.beginMillis)
            put(CalendarContract.Events.DTEND, event.endMillis)
            put(CalendarContract.Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, event.timeZone)
            event.title?.let { put(CalendarContract.Events.TITLE, it) }
            event.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
            event.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            event.color?.let { put(CalendarContract.Events.EVENT_COLOR, it) }
            event.availability?.let { put(CalendarContract.Events.AVAILABILITY, it) }
            event.privacy?.let { put(CalendarContract.Events.ACCESS_LEVEL, it) }
            put(CalendarContract.Events.HAS_ATTENDEE_DATA, if (event.attendees.isEmpty()) 0 else 1)
        }
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw BlockFailure("The calendar refused the event", "IllegalStateException")
        val id = ContentUris.parseId(uri)
        for (email in event.attendees) {
            resolver.insert(
                CalendarContract.Attendees.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.Attendees.EVENT_ID, id)
                    put(CalendarContract.Attendees.ATTENDEE_EMAIL, email)
                    put(CalendarContract.Attendees.ATTENDEE_TYPE, CalendarContract.Attendees.TYPE_REQUIRED)
                    put(CalendarContract.Attendees.ATTENDEE_RELATIONSHIP, CalendarContract.Attendees.RELATIONSHIP_ATTENDEE)
                    put(CalendarContract.Attendees.ATTENDEE_STATUS, CalendarContract.Attendees.ATTENDEE_STATUS_INVITED)
                },
            )
        }
        event.reminderMethod?.let { method ->
            resolver.insert(
                CalendarContract.Reminders.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, id)
                    put(CalendarContract.Reminders.METHOD, method)
                    put(CalendarContract.Reminders.MINUTES, event.reminderMinutes)
                },
            )
        }
        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id).toString()
    }

    override fun event(uri: String): CalendarEvent? = guarded(uri) {
        val projection = arrayOf(
            CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID, CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND, CalendarContract.Events.DURATION, CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_TIMEZONE, CalendarContract.Events.TITLE, CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.DISPLAY_COLOR,
            CalendarContract.Events.AVAILABILITY, CalendarContract.Events.ACCESS_LEVEL,
        )
        resolver.query(Uri.parse(uri), projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val id = c.getLong(0)
            val begin = c.long(CalendarContract.Events.DTSTART) ?: 0L
            val end = c.long(CalendarContract.Events.DTEND)
                ?: (begin + (c.string(CalendarContract.Events.DURATION)?.let(::durationMillis) ?: 0L))
            CalendarEvent(
                uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id).toString(),
                calendarUri = ContentUris.withAppendedId(
                    CalendarContract.Calendars.CONTENT_URI, c.long(CalendarContract.Events.CALENDAR_ID) ?: 0L,
                ).toString(),
                beginMillis = begin,
                endMillis = end,
                allDay = c.int(CalendarContract.Events.ALL_DAY) == 1,
                timeZone = c.string(CalendarContract.Events.EVENT_TIMEZONE),
                title = c.string(CalendarContract.Events.TITLE),
                description = c.string(CalendarContract.Events.DESCRIPTION),
                location = c.string(CalendarContract.Events.EVENT_LOCATION),
                color = c.int(CalendarContract.Events.DISPLAY_COLOR),
                attendees = attendees(listOf(id))[id].orEmpty(),
                availability = c.int(CalendarContract.Events.AVAILABILITY),
                privacy = c.int(CalendarContract.Events.ACCESS_LEVEL),
            )
        }
    }

    /** E-mail addresses of the attendees of the events [ids]. */
    private fun attendees(ids: Collection<Long>): Map<Long, List<String>> {
        if (ids.isEmpty()) return emptyMap()
        val result = HashMap<Long, MutableList<String>>()
        ids.chunked(500).forEach { chunk ->
            val where = "${CalendarContract.Attendees.EVENT_ID} IN (${chunk.joinToString(",")})"
            resolver.query(
                CalendarContract.Attendees.CONTENT_URI,
                arrayOf(CalendarContract.Attendees.EVENT_ID, CalendarContract.Attendees.ATTENDEE_EMAIL),
                where, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val email = c.string(CalendarContract.Attendees.ATTENDEE_EMAIL) ?: continue
                    result.getOrPut(c.getLong(0)) { ArrayList() } += email
                }
            }
        }
        return result
    }

    override fun instances(calendarUri: String?, fromMillis: Long, toMillis: Long): List<EventInstance> = guarded("calendar events") {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(fromMillis.toString()).appendPath(toMillis.coerceAtLeast(fromMillis).toString()).build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.TITLE, CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.AVAILABILITY,
        )
        val (where, args) = if (calendarUri != null) {
            "${CalendarContract.Instances.CALENDAR_ID} = ?" to arrayOf(calendarId(calendarUri).toString())
        } else {
            "${CalendarContract.Instances.VISIBLE} = 1" to null
        }
        val zone = ZoneId.systemDefault()
        val rows = resolver.query(uri, projection, where, args, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val allDay = c.int(CalendarContract.Instances.ALL_DAY) == 1
                    var begin = c.long(CalendarContract.Instances.BEGIN) ?: continue
                    var end = c.long(CalendarContract.Instances.END) ?: begin
                    if (allDay) {
                        // stored as UTC midnights; the day is meant in the local time zone
                        begin = localMidnight(begin, zone)
                        end = localMidnight(end, zone)
                    }
                    add(
                        EventInstance(
                            eventUri = c.getLong(0).toString(),
                            beginMillis = begin,
                            endMillis = end,
                            allDay = allDay,
                            title = c.string(CalendarContract.Instances.TITLE),
                            description = c.string(CalendarContract.Instances.DESCRIPTION),
                            location = c.string(CalendarContract.Instances.EVENT_LOCATION),
                            availability = c.int(CalendarContract.Instances.AVAILABILITY),
                            attendees = emptyList(),
                        ),
                    )
                }
            }
        }.orEmpty()
        // eventUri holds the bare event id until the attendees are known
        val attendees = attendees(rows.mapTo(HashSet()) { it.eventUri.toLong() })
        rows.map { row ->
            val id = row.eventUri.toLong()
            row.copy(
                eventUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id).toString(),
                attendees = attendees[id].orEmpty(),
            )
        }
    }

    override fun changes(): Flow<Unit> = resolver.changes(CalendarContract.CONTENT_URI)

    private fun localMidnight(utcMidnight: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(utcMidnight).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /** Milliseconds of an RFC 5545 duration such as P1D, PT1H30M or P3600S (the provider's DURATION). */
    private fun durationMillis(text: String): Long? {
        val m = Regex("""([+-])?P(?:(\d+)W)?(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").matchEntire(text.trim()) ?: return null
        fun g(i: Int) = m.groupValues[i].toLongOrNull() ?: 0L
        val seconds = g(2) * 604_800 + g(3) * 86_400 + g(4) * 3_600 + g(5) * 60 + g(6)
        return (if (m.groupValues[1] == "-") -seconds else seconds) * 1000
    }
}

/** Contacts provider (ContactsContract). */
class AndroidContactHost(private val context: Context) : ContactHost {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun find(value: String, type: ContactValueType): ContactDetails? = guarded("contacts") {
        val id = when (type) {
            ContactValueType.PHONE -> {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(value))
                firstLong(uri, ContactsContract.PhoneLookup._ID, null, null)
            }
            ContactValueType.EMAIL -> firstLong(
                ContactsContract.Data.CONTENT_URI, ContactsContract.Data.CONTACT_ID,
                "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.CommonDataKinds.Email.ADDRESS} = ? COLLATE NOCASE",
                arrayOf(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, value),
            )
            ContactValueType.NAME -> firstLong(
                ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID,
                "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ? ESCAPE '\\'", arrayOf(like(value)),
            )
            ContactValueType.NICKNAME -> firstLong(
                ContactsContract.Data.CONTENT_URI, ContactsContract.Data.CONTACT_ID,
                "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.CommonDataKinds.Nickname.NAME} LIKE ? ESCAPE '\\'",
                arrayOf(ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE, like(value)),
            )
            ContactValueType.URI -> {
                val uri = Uri.parse(value)
                val contact = ContactsContract.Contacts.lookupContact(resolver, uri) ?: uri
                firstLong(contact, ContactsContract.Contacts._ID, null, null)
            }
        } ?: return@guarded null
        details(id)
    }

    /** A glob pattern (`*`, `?`) as LIKE pattern with `\` as escape. */
    private fun like(glob: String) = buildString {
        for (ch in glob) when (ch) {
            '*' -> append('%')
            '?' -> append('_')
            '%', '_', '\\' -> append('\\').append(ch)
            else -> append(ch)
        }
    }

    private fun firstLong(uri: Uri, column: String, where: String?, args: Array<String>?): Long? =
        resolver.query(uri, arrayOf(column), where, args, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun details(id: Long): ContactDetails? {
        val (name, lookup) = resolver.query(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id),
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Contacts.LOOKUP_KEY), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.string(ContactsContract.Contacts.DISPLAY_NAME) to c.string(ContactsContract.Contacts.LOOKUP_KEY) else null }
            ?: return null
        // data rows of each kind, primary ones first
        val data = HashMap<String, MutableList<Pair<Int, String>>>()
        val groups = ArrayList<Long>()
        resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.IS_PRIMARY,
                ContactsContract.Data.IS_SUPER_PRIMARY,
            ),
            "${ContactsContract.Data.CONTACT_ID} = ?", arrayOf(id.toString()), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(0) ?: continue
                val value = c.getString(1) ?: continue
                if (mime == ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) {
                    value.toLongOrNull()?.let { groups += it }
                    continue
                }
                val rank = if (c.getInt(3) != 0) 2 else if (c.getInt(2) != 0) 1 else 0
                data.getOrPut(mime) { ArrayList() } += rank to value
            }
        }
        fun primary(mime: String) = data[mime]?.maxByOrNull { it.first }?.second
        return ContactDetails(
            uri = ContactsContract.Contacts.getLookupUri(id, lookup).toString(),
            displayName = name,
            nickname = primary(ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE),
            company = primary(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE),
            phone = primary(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE),
            email = primary(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE),
            postalAddress = primary(ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE),
            groups = groupTitles(groups),
        )
    }

    private fun groupTitles(ids: List<Long>): List<String> {
        if (ids.isEmpty()) return emptyList()
        return resolver.query(
            ContactsContract.Groups.CONTENT_URI, arrayOf(ContactsContract.Groups.TITLE),
            "${ContactsContract.Groups._ID} IN (${ids.joinToString(",")})", null, null,
        )?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let(::add) } }.orEmpty()
    }
}

/** Content provider writes and calls through the ContentResolver. */
class AndroidProviderHost(private val context: Context) : ProviderHost {
    private val resolver: ContentResolver get() = context.contentResolver

    private fun values(map: Map<String, Any?>) = ContentValues().apply {
        for ((key, value) in map) when (value) {
            null -> putNull(key)
            is Long -> put(key, value)
            is Double -> put(key, value)
            else -> put(key, value.toString())
        }
    }

    override fun insert(uri: String, values: Map<String, Any?>): String? = guarded(uri) {
        resolver.insert(Uri.parse(uri), values(values))?.toString()
    }

    override fun update(uri: String, values: Map<String, Any?>, where: String?, whereArgs: List<String>): Int = guarded(uri) {
        resolver.update(Uri.parse(uri), values(values), where, whereArgs.toTypedArray().ifEmpty { null })
    }

    override fun delete(uri: String, where: String?, whereArgs: List<String>): Int = guarded(uri) {
        resolver.delete(Uri.parse(uri), where, whereArgs.toTypedArray().ifEmpty { null })
    }

    override fun call(authority: String, method: String, arg: String?, extras: Value.Dict?): Value = guarded(authority) {
        val bundle = extras?.let { AndroidIntents.bundle(context, ExtrasCodec.encode(it)) }
        val result: Bundle? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.call(authority, method, arg, bundle)
        } else {
            resolver.call(Uri.parse("content://$authority"), method, arg, bundle)
        }
        result?.let { AndroidIntents.value(it) } ?: Value.Dict()
    }
}

/** SQLite database files with typed statement arguments. */
class AndroidDatabaseHost : DatabaseHost {
    private fun SQLiteProgram.bind(args: List<Any?>) = args.forEachIndexed { i, value ->
        when (value) {
            null -> bindNull(i + 1)
            is Long -> bindLong(i + 1, value)
            is Double -> bindDouble(i + 1, value)
            else -> bindString(i + 1, value.toString())
        }
    }

    override fun query(file: File, statement: String?, args: List<Any?>, maxRows: Int): QueryResult = guarded(file.name) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            if (statement == null) return@use QueryResult(emptyList(), emptyList())
            val factory = SQLiteDatabase.CursorFactory { _, driver, table, query ->
                query.bind(args)
                SQLiteCursor(driver, table, query)
            }
            db.rawQueryWithFactory(factory, statement, null, "").use { c ->
                val blobs = HashSet<Int>()
                val rows = ArrayList<List<Any?>>()
                while (rows.size < maxRows && c.moveToNext()) {
                    rows += (0 until c.columnCount).map { i ->
                        when (c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            Cursor.FIELD_TYPE_BLOB -> null.also { blobs += i }
                            else -> c.getString(i)
                        }
                    }
                }
                val keep = (0 until c.columnCount).filter { it !in blobs }
                QueryResult(keep.map { c.getColumnName(it) }, rows.map { row -> keep.map { row[it] } })
            }
        }
    }

    override fun modify(file: File, statement: String?, args: List<Any?>, lastInsertId: Boolean): Long = guarded(file.name) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            if (statement == null) return@use 0L
            db.compileStatement(statement).use { s ->
                s.bind(args)
                if (lastInsertId) s.executeInsert() else s.executeUpdateDelete().toLong()
            }
        }
    }
}

/** The system's next alarm clock and the Clock app's alarm and timer intents. */
class AndroidClockHost(private val context: Context) : ClockHost {
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    override fun nextAlarmMillis(): Long? = alarms.nextAlarmClock?.triggerTime

    override fun nextAlarmChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun start(intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            throw BlockFailure("No Clock app supports this", "ActivityNotFoundException", e)
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "The Clock app refused the request", "SecurityException", e)
        }
    }

    override fun addAlarm(alarm: AlarmSpec) = start(
        Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, alarm.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, alarm.minutes)
            alarm.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            if (alarm.days.isNotEmpty()) putExtra(AlarmClock.EXTRA_DAYS, ArrayList(alarm.days))
            alarm.ringtone?.let { putExtra(AlarmClock.EXTRA_RINGTONE, it) }
            alarm.vibrate?.let { putExtra(AlarmClock.EXTRA_VIBRATE, it) }
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        },
    )

    override fun addTimer(seconds: Int, label: String?) = start(
        Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        },
    )
}

/** Account data sync through the sync manager (ContentResolver's static sync API). */
class AndroidSyncHost(private val context: Context) : SyncHost {
    /** Accessible accounts and their sync authorities matching [target]. */
    private fun pairs(target: SyncTarget, accounts: List<Account>): List<Pair<Account, String>> {
        val adapters = ContentResolver.getSyncAdapterTypes()
        return accounts.filter { a ->
            (target.accountName == null || a.name == target.accountName) && (target.accountType == null || a.type == target.accountType)
        }.flatMap { account ->
            val authorities = adapters.filter { it.accountType == account.type && it.isUserVisible }.map { it.authority }
                .filter { target.authority == null || it == target.authority }
                .ifEmpty { listOfNotNull(target.authority) }
            authorities.distinct().map { account to it }
        }
    }

    /** Accounts visible to FlowPilot (Android 8+: only those the user made accessible). */
    private fun accountSource(): List<Account> = AccountManager.get(context).accounts.toList()

    private fun matching(target: SyncTarget): List<Pair<Account, String>> {
        val list = pairs(target, accountSource())
        if (list.isEmpty()) throw BlockFailure("No accessible account matches", "IllegalArgumentException")
        return list
    }

    override fun request(target: SyncTarget) = guarded("account sync") {
        val extras = Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        }
        // the master target syncs every accessible account
        val list = if (target.master) pairs(target, accountSource()) else matching(target)
        list.forEach { (account, authority) -> ContentResolver.requestSync(account, authority, extras) }
    }

    override fun enabled(target: SyncTarget): Boolean = guarded("account sync") {
        if (target.master) {
            ContentResolver.getMasterSyncAutomatically()
        } else {
            val list = pairs(target, accountSource())
            list.isNotEmpty() && list.all { (account, authority) -> ContentResolver.getSyncAutomatically(account, authority) }
        }
    }

    override fun setEnabled(target: SyncTarget, enabled: Boolean) = guarded("account sync") {
        if (target.master) {
            ContentResolver.setMasterSyncAutomatically(enabled)
        } else {
            matching(target).forEach { (account, authority) -> ContentResolver.setSyncAutomatically(account, authority, enabled) }
        }
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        val handle = ContentResolver.addStatusChangeListener(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS) { trySend(Unit) }
        awaitClose { ContentResolver.removeStatusChangeListener(handle) }
    }
}

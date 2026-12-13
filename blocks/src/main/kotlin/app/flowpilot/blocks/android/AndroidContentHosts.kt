package app.flowpilot.blocks.android

import android.Manifest
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.flowpilot.blocks.FileAlteration
import app.flowpilot.blocks.ContentHost
import app.flowpilot.blocks.ContentInfo
import app.flowpilot.blocks.QueryResult
import app.flowpilot.blocks.RingerMode
import app.flowpilot.blocks.SettingCategory
import app.flowpilot.blocks.SettingsHost
import app.flowpilot.blocks.StorageHost
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/** Shared storage through java.io with the "access all files" privilege (RESEARCH §16.2). */
class AndroidStorageHost(context: Context) : StorageHost {
    private val context = context.applicationContext

    @Suppress("DEPRECATION")
    override val root: File get() = Environment.getExternalStorageDirectory()

    override fun checkAccess() {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (!granted) throw BlockFailure("Missing privilege \"access all files\"", "SecurityException")
    }

    override suspend fun awaitChange(file: File) {
        val parent = file.parentFile ?: return
        val done = CompletableDeferred<Unit>()
        val mask = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO or
            FileObserver.CLOSE_WRITE or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
        val observer = observer(parent, mask) { _, path -> if (path == null || path == file.name) done.complete(Unit) }
        observer.startWatching()
        try {
            done.await()
        } finally {
            observer.stopWatching()
        }
    }

    override suspend fun awaitAlteration(path: File, events: Int): FileAlteration {
        val done = CompletableDeferred<FileAlteration>()
        val observer = observer(path, events and FileObserver.ALL_EVENTS) { event, name ->
            val bit = event and FileObserver.ALL_EVENTS
            if (bit and events != 0) {
                done.complete(FileAlteration(if (name.isNullOrEmpty()) path.path else File(path, name).path, bit))
            }
        }
        observer.startWatching()
        try {
            return done.await()
        } finally {
            observer.stopWatching()
        }
    }

    override fun volumes(): List<app.flowpilot.blocks.StorageVolume> {
        val manager = context.getSystemService(StorageManager::class.java) ?: return super.volumes()
        val primary = root.path
        return manager.storageVolumes.mapNotNull { volume ->
            val dir = volumePath(volume) ?: return@mapNotNull null
            val state = volume.state
            app.flowpilot.blocks.StorageVolume(
                dir,
                mounted = state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY,
                writable = state == Environment.MEDIA_MOUNTED,
            )
        }.sortedBy { if (it.path == primary) 0 else 1 }.ifEmpty { super.volumes() }
    }

    private fun volumePath(volume: android.os.storage.StorageVolume): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            volume.directory?.path
        } else {
            // hidden before Android 11 (App decision ⚠)
            runCatching { volume.javaClass.getMethod("getPath").invoke(volume) as? String }.getOrNull()
        }

    override suspend fun awaitVolumeChange() {
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                done.complete(Unit)
            }
        }
        val filter = IntentFilter().apply {
            listOf(
                Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED,
                Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_EJECT,
            ).forEach(::addAction)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            done.await()
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}

private fun observer(dir: File, mask: Int, onEvent: (Int, String?) -> Unit): FileObserver =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        object : FileObserver(dir, mask) {
            override fun onEvent(event: Int, path: String?) = onEvent(event, path)
        }
    } else {
        @Suppress("DEPRECATION")
        object : FileObserver(dir.path, mask) {
            override fun onEvent(event: Int, path: String?) = onEvent(event, path)
        }
    }

/** Content providers through the ContentResolver. */
class AndroidContentHost(context: Context) : ContentHost {
    private val context = context.applicationContext
    private val resolver: ContentResolver get() = context.contentResolver
    private val main = Handler(Looper.getMainLooper())

    private fun <T> provider(uri: String, block: () -> T): T = try {
        block()
    } catch (e: FileNotFoundException) {
        throw BlockFailure(e.message ?: "No content at $uri", "FileNotFoundException", e)
    } catch (e: SecurityException) {
        throw BlockFailure(e.message ?: "No permission to access $uri", "SecurityException", e)
    } catch (e: IllegalArgumentException) {
        throw BlockFailure(e.message ?: "Unknown content URI $uri", "IllegalArgumentException", e)
    } catch (e: UnsupportedOperationException) {
        throw BlockFailure(e.message ?: "Not supported by $uri", "UnsupportedOperationException", e)
    }

    override fun open(uri: String): InputStream = provider(uri) {
        resolver.openInputStream(Uri.parse(uri)) ?: throw BlockFailure("No content at $uri", "FileNotFoundException")
    }

    override fun info(uri: String): ContentInfo = provider(uri) {
        val parsed = Uri.parse(uri)
        val name = if (parsed.scheme == ContentResolver.SCHEME_CONTENT) {
            runCatching {
                resolver.query(parsed, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                }
            }.getOrNull()
        } else {
            null
        } ?: parsed.lastPathSegment
        ContentInfo(name, resolver.getType(parsed))
    }

    override fun openOutput(uri: String, mode: String): OutputStream = provider(uri) {
        resolver.openOutputStream(Uri.parse(uri), mode) ?: throw BlockFailure("Can't write to $uri", "IOException")
    }

    override fun query(
        uri: String,
        columns: List<String>?,
        where: String?,
        whereArgs: List<String>,
        orderBy: String?,
        offset: Int,
        limit: Int,
    ): QueryResult = provider(uri) {
        val args = Bundle().apply {
            where?.let { putString(ContentResolver.QUERY_ARG_SQL_SELECTION, it) }
            if (whereArgs.isNotEmpty()) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, whereArgs.toTypedArray())
            orderBy?.let { putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, it) }
            putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        val cursor = resolver.query(Uri.parse(uri), columns?.toTypedArray(), args, null)
            ?: throw BlockFailure("No content provider for $uri", "IllegalArgumentException")
        cursor.use { c -> read(c, offset, limit) }
    }

    /** Rows of [c] without blob columns; applies offset and limit itself if the provider ignored them. */
    private fun read(c: Cursor, offset: Int, limit: Int): QueryResult {
        val honored = c.extras?.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty()
        val skip = if (ContentResolver.QUERY_ARG_OFFSET in honored) 0 else offset
        val blobs = HashSet<Int>()
        val rows = ArrayList<List<Any?>>()
        if (skip == 0 || c.moveToPosition(skip - 1)) {
            while (rows.size < limit && c.moveToNext()) {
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
        }
        val keep = (0 until c.columnCount).filter { it !in blobs }
        return QueryResult(keep.map { c.getColumnName(it) }, rows.map { row -> keep.map { row[it] } })
    }

    override fun view(uri: String, mimeType: String?, packageName: String?, chooser: Boolean) {
        val isPath = uri.startsWith("/")
        val target = if (isPath) {
            val file = File(uri)
            if (!file.exists()) throw BlockFailure("No such file or directory: $uri", "FileNotFoundException")
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } else {
            Uri.parse(uri)
        }
        val type = mimeType ?: if (isPath) mimeTypeOf(uri) else resolver.getType(target) ?: mimeTypeOf(uri.substringBefore('?'))
        var intent = Intent(Intent.ACTION_VIEW).apply {
            if (type != null) setDataAndType(target, type) else data = target
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            packageName?.let(::setPackage)
        }
        if (packageName == null && chooser) intent = Intent.createChooser(intent, null)
        context.startFromFlow(intent, "view $uri")
    }

    override suspend fun awaitChange(uri: String, descendants: Boolean): String {
        val done = CompletableDeferred<String>()
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, changed: Uri?) {
                done.complete(changed?.toString() ?: uri)
            }
        }
        provider(uri) { resolver.registerContentObserver(Uri.parse(uri), descendants, observer) }
        try {
            return done.await()
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    override fun mimeTypeOf(fileName: String): String? =
        fileName.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
        }
}

/** Settings.System/Secure/Global and the AudioManager ringer mode. */
class AndroidSettingsHost(context: Context) : SettingsHost {
    private val context = context.applicationContext
    private val resolver get() = context.contentResolver
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    override fun get(category: SettingCategory, name: String): String? = try {
        when (category) {
            SettingCategory.SYSTEM -> Settings.System.getString(resolver, name)
            SettingCategory.SECURE -> Settings.Secure.getString(resolver, name)
            SettingCategory.GLOBAL -> Settings.Global.getString(resolver, name)
        }
    } catch (e: SecurityException) {
        throw BlockFailure(e.message ?: "Setting $name isn't readable by apps", "SecurityException", e)
    }

    override fun put(category: SettingCategory, name: String, value: String?) {
        if (category == SettingCategory.SYSTEM && !Settings.System.canWrite(context)) {
            throw BlockFailure("Missing privilege \"modify system settings\"", "SecurityException")
        }
        if (category != SettingCategory.SYSTEM && !context.hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)) {
            throw BlockFailure("Missing privilege \"modify secure settings\" (grant it over ADB, see Settings → Privileges)", "SecurityException")
        }
        val ok = try {
            when (category) {
                SettingCategory.SYSTEM -> Settings.System.putString(resolver, name, value)
                SettingCategory.SECURE -> Settings.Secure.putString(resolver, name, value)
                SettingCategory.GLOBAL -> Settings.Global.putString(resolver, name, value)
            }
        } catch (e: IllegalArgumentException) {
            throw BlockFailure(e.message ?: "Setting $name can't be changed by apps", "IllegalArgumentException", e)
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Setting $name can't be changed by apps", "SecurityException", e)
        }
        if (!ok) throw BlockFailure("Setting $name wasn't changed", "IOException")
    }

    override fun changes(category: SettingCategory, name: String): Flow<Unit> = callbackFlow {
        val uri = when (category) {
            SettingCategory.SYSTEM -> Settings.System.getUriFor(name)
            SettingCategory.SECURE -> Settings.Secure.getUriFor(name)
            SettingCategory.GLOBAL -> Settings.Global.getUriFor(name)
        }
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(uri, false, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    override fun ringerMode(): RingerMode = when (audio.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> RingerMode.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> RingerMode.VIBRATE
        else -> RingerMode.NORMAL
    }

    override fun setRingerMode(mode: RingerMode) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val touchesSilent = mode == RingerMode.SILENT || ringerMode() == RingerMode.SILENT
        if (touchesSilent && !notifications.isNotificationPolicyAccessGranted) {
            throw BlockFailure("Missing privilege \"access Do Not Disturb\"", "SecurityException")
        }
        try {
            audio.ringerMode = mode.value
        } catch (e: SecurityException) {
            throw BlockFailure(e.message ?: "Ringer mode can't be changed", "SecurityException", e)
        }
    }

    override fun ringerModeChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        awaitClose { context.unregisterReceiver(receiver) }
    }
}

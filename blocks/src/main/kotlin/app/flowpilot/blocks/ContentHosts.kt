package app.flowpilot.blocks

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** File system access of the File & storage blocks. Paths are resolved by the blocks against [root]. */
interface StorageHost {
    /** Primary external storage; relative paths start here (RESEARCH §16.3). */
    val root: File

    /**
     * Fails with a [app.flowpilot.engine.BlockFailure] if FlowPilot may not access shared storage
     * ("access all files" privilege on Android 11+).
     */
    fun checkAccess()

    /** Suspends until [file] was created, deleted or changed. Its parent directory must exist. */
    suspend fun awaitChange(file: File)
}

/** Display name and MIME type of some content, as far as the providing app tells. */
data class ContentInfo(val displayName: String?, val mimeType: String?)

/** Columns and rows of Content query; cells are Long, Double, String or null. */
data class QueryResult(val columns: List<String>, val rows: List<List<Any?>>)

/** Content of other apps (content providers) for the Content blocks. */
interface ContentHost {
    /** Opens `android.resource:`, `content:` and `file:` URIs (`data:` is decoded by the blocks). */
    fun open(uri: String): InputStream

    fun info(uri: String): ContentInfo

    /** Opens a content URI for writing; [mode] as ContentResolver.openOutputStream ("w", "wa", …). */
    fun openOutput(uri: String, mode: String): OutputStream

    fun query(
        uri: String,
        columns: List<String>?,
        where: String?,
        whereArgs: List<String>,
        orderBy: String?,
        offset: Int,
        limit: Int,
    ): QueryResult

    /** Opens [uri] (a URI or a file path) for viewing in another app. */
    fun view(uri: String, mimeType: String?, packageName: String?, chooser: Boolean)

    /** Suspends until content at [uri] changed; returns the URI of the changed content. */
    suspend fun awaitChange(uri: String, descendants: Boolean): String

    /** MIME type guessed from a file name, or null. */
    fun mimeTypeOf(fileName: String): String?
}

/** Categories of Android system settings. */
enum class SettingCategory(val id: String, val label: String) {
    SYSTEM("system", "System"),
    SECURE("secure", "Secure"),
    GLOBAL("global", "Global"),
}

/** Phone ringer mode; [value] is the Android AudioManager constant. */
enum class RingerMode(val id: String, val label: String, val value: Int) {
    SILENT("silent", "Silent", 0),
    VIBRATE("vibrate", "Vibrate", 1),
    NORMAL("normal", "Normal", 2),
}

/** Android system settings and the ringer, for the Settings blocks. */
interface SettingsHost {
    /** Text value of a setting, null if unset; fails with a BlockFailure if not readable. */
    fun get(category: SettingCategory, name: String): String?

    /** Sets a setting; fails with a BlockFailure if the privilege is missing or the setting is private. */
    fun put(category: SettingCategory, name: String, value: String?)

    /** Emits each time the setting changes. */
    fun changes(category: SettingCategory, name: String): Flow<Unit>

    fun ringerMode(): RingerMode

    /** Changing to or from Silent needs the "Do Not Disturb access" privilege. */
    fun setRingerMode(mode: RingerMode)

    fun ringerModeChanges(): Flow<Unit>
}

/** A file or folder on Google Drive. */
data class DriveItem(
    val id: String,
    val name: String,
    val folder: Boolean,
    val size: Long,
    val modifiedMillis: Long,
)

/** Google Drive REST calls of one account; paths are resolved by [DriveSync]. */
interface DriveApi {
    /** Not trashed children of folder [folderId] ("root" = My Drive). */
    suspend fun children(folderId: String): List<DriveItem>

    suspend fun createFolder(parentId: String, name: String): DriveItem

    /** Uploads [file] as a new file in [parentId], or as new content of [existingId]. */
    suspend fun upload(parentId: String, name: String, file: File, existingId: String?): DriveItem

    suspend fun download(item: DriveItem, target: File)

    suspend fun delete(id: String, trash: Boolean)
}

/** Google accounts connected in Settings → Accounts. */
interface DriveHost {
    /**
     * Drive of [account] (e-mail address); null = the only connected account. Fails with a
     * BlockFailure if the account isn't connected.
     */
    suspend fun api(account: String?): DriveApi
}

/** Everything the blocks of package 4 "Content, File & Settings" need from the platform. */
data class ContentHosts(
    val storage: StorageHost,
    val content: ContentHost,
    val settings: SettingsHost,
    val drive: DriveHost,
    /** Generic credentials accounts (Account generic add, E-mail send). */
    val credentials: CredentialHost,
    /** Where blocking file and content I/O runs (tests use the engine's dispatcher). */
    val io: CoroutineDispatcher = Dispatchers.IO,
)

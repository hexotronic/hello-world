package app.flowpilot.assistant

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** A model being downloaded; [error] is set once it failed. */
data class ModelDownload(val fileName: String, val doneBytes: Long, val totalBytes: Long, val note: String = "", val error: String? = null)

/**
 * Model downloads through Android's download service (RESEARCH §62): it goes on while FlowPilot is
 * closed, resumes after a lost connection and shows a notification. A file only becomes a model
 * after its size and checksum were right.
 */
@Singleton
class ModelDownloads @Inject constructor(@param:ApplicationContext private val context: Context, private val settings: AssistantSettings, private val voices: VoiceSettings) {
    private val manager = context.getSystemService(DownloadManager::class.java)

    /** file name → "download id|size|sha256|folder"; without folder it's a language model */
    private val prefs = context.getSharedPreferences("model_downloads", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _state = MutableStateFlow<Map<String, ModelDownload>>(emptyMap())
    val state: StateFlow<Map<String, ModelDownload>> = _state.asStateFlow()

    val active: Boolean get() = prefs.all.isNotEmpty()

    suspend fun start(fileName: String, file: HubFile, url: String, wifiOnly: Boolean, voice: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (prefs.contains(fileName) || (if (voice) voices.file(fileName) else settings.file(fileName)) != null) return@withLock
            val folder = if (voice) VoiceSettings.DIR else AssistantSettings.DOWNLOAD_DIR
            val dir = context.getExternalFilesDir(folder) ?: throw IOException("The phone's storage isn't available")
            if (file.bytes > dir.usableSpace) throw IOException("Not enough free storage: the model needs ${ModelText.size(file.bytes)}")
            val part = fileName + AssistantSettings.PARTIAL
            File(dir, part).delete()
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(fileName.substringAfterLast('~'))
                .setDestinationInExternalFilesDir(context, folder, part)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setAllowedOverMetered(!wifiOnly)
                .setAllowedOverRoaming(false)
            val id = manager.enqueue(request)
            prefs.edit().putString(fileName, "$id|${file.bytes}|${file.sha256}|$folder").apply()
            _state.value += fileName to ModelDownload(fileName, 0, file.bytes)
        }
        refresh()
    }

    suspend fun cancel(fileName: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            forget(fileName)
            _state.value -= fileName
        }
    }

    /** Looks how far the downloads are, and turns finished ones into models. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            for ((name, entry) in prefs.all) {
                val (id, bytes, sha) = (entry as String).split('|')
                val total = bytes.toLong()
                val now = manager.query(DownloadManager.Query().setFilterById(id.toLong()))?.use { c ->
                    if (!c.moveToFirst()) return@use null
                    Triple(
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    )
                }
                when (now?.first) {
                    null -> fail(name, total, "The download was cancelled")
                    DownloadManager.STATUS_FAILED -> fail(name, total, failure(now.second))
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        _state.value += name to ModelDownload(name, total, total, "Checking …")
                        finish(name, total, sha)
                    }
                    else -> _state.value += name to ModelDownload(name, now.third.coerceAtLeast(0), total, note(now.first, now.second))
                }
            }
        }
    }

    /** The folder in the app's storage the download [name] goes to. */
    private fun folder(name: String) = prefs.getString(name, null)?.split('|')?.getOrNull(3) ?: AssistantSettings.DOWNLOAD_DIR

    private fun finish(name: String, bytes: Long, sha: String) {
        val folder = folder(name)
        val dir = context.getExternalFilesDir(folder) ?: return
        val part = File(dir, name + AssistantSettings.PARTIAL)
        when {
            !part.isFile -> fail(name, bytes, "The downloaded file is gone")
            bytes > 0 && part.length() != bytes -> fail(name, bytes, "The download is incomplete")
            sha.isNotEmpty() && sha256(part) != sha -> fail(name, bytes, "The downloaded file is damaged")
            !part.renameTo(File(dir, name)) -> fail(name, bytes, "The model can't be saved")
            else -> {
                forget(name)
                _state.value -= name
                // the first model is used at once, later ones on request
                if (folder == VoiceSettings.DIR) voices.reload() else if (settings.state.value.ready) settings.reload() else settings.useModel(name)
            }
        }
    }

    private fun fail(name: String, bytes: Long, message: String) {
        forget(name)
        _state.value += name to ModelDownload(name, 0, bytes, error = message)
    }

    /** Ends the service's record of the download, which also deletes the unfinished file. */
    private fun forget(name: String) {
        val folder = folder(name)
        prefs.getString(name, null)?.let { manager.remove(it.substringBefore('|').toLong()) }
        prefs.edit().remove(name).apply()
        context.getExternalFilesDir(folder)?.let { File(it, name + AssistantSettings.PARTIAL).delete() }
    }

    private fun note(status: Int, reason: Int) = when {
        status == DownloadManager.STATUS_PENDING -> "Starting …"
        status != DownloadManager.STATUS_PAUSED -> ""
        reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi"
        reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for a connection"
        else -> "Trying again soon"
    }

    private fun failure(reason: Int) = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough free storage"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "The phone's storage isn't available"
        DownloadManager.ERROR_CANNOT_RESUME, DownloadManager.ERROR_HTTP_DATA_ERROR -> "The connection was lost, try again"
        403, 429 -> "Hugging Face refused the download (HTTP $reason), try again later"
        in 400..599 -> "The download failed (HTTP $reason)"
        else -> "The download failed"
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** The user's Hugging Face access token, encrypted with an AndroidKeyStore key like the weather key (E23). */
@Singleton
class HubToken @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("model_hub", Context.MODE_PRIVATE)

    val saved: Boolean get() = prefs.contains(KEY)

    fun get(): String? = prefs.getString(KEY, null)?.let { data ->
        runCatching {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE)) }
            String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
        }.getOrNull()
    }

    /** Saves [token]; blank removes it. */
    fun set(token: String) {
        if (token.isBlank()) {
            prefs.edit().remove(KEY).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        prefs.edit().putString(KEY, Base64.encodeToString(cipher.iv + cipher.doFinal(token.trim().toByteArray()), Base64.NO_WRAP)).apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY = "token"
        const val ALIAS = "flowpilot_model_hub"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

/** Sizes and counts as text. */
internal object ModelText {
    fun size(bytes: Long): String =
        if (bytes >= 1_000_000_000) "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9) else "${bytes / 1_000_000} MB"

    fun count(n: Long): String = when {
        n >= 1_000_000 -> "%.1f M".format(java.util.Locale.ROOT, n / 1e6)
        n >= 1_000 -> "${n / 1_000} k"
        else -> "$n"
    }

    /** ⚠ Rule of thumb: the weights should fit into half of the memory, Android and apps need the rest. */
    fun tooBig(modelBytes: Long, memoryBytes: Long) = memoryBytes > 0 && modelBytes > memoryBytes / 2
}

package app.flowpilot.assistant

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A model file on this phone. */
data class LocalModel(val fileName: String, val bytes: Long) {
    /** Downloads are called owner~repository~file, see [ModelIds.fileName]. */
    val title: String get() = fileName.substringAfterLast('~')
    val origin: String get() = if ('~' in fileName) fileName.substringBeforeLast('~').replace('~', '/') else ""
}

/** How a model is named outside the assistant (field Model of the AI blocks): a file name, or server:name. */
object ModelIds {
    private const val SERVER = "server:"

    fun ofServer(model: String) = SERVER + model

    fun serverModel(id: String): String? = if (id.startsWith(SERVER)) id.removePrefix(SERVER) else null

    /** A name that no other repository's file gets, and that is safe as a file name. */
    fun fileName(repository: String, path: String) =
        "${repository.replace('/', '~')}~${path.replace('/', '-')}".replace(Regex("[^A-Za-z0-9._~-]"), "_").trimStart('.')
}

/** What the assistant shows: the model and the blocks it may run. */
data class AssistantSettingsState(
    val modelName: String?,
    val allowed: Set<String>,
    val gpu: Boolean,
    /** null = the model on this phone; otherwise an OpenAI-compatible server (Ollama, LM Studio …). */
    val serverUrl: String? = null,
    val serverModel: String = "",
    /** The server's address, kept while the phone's model is in use. */
    val savedServerUrl: String = "",
    val models: List<LocalModel> = emptyList(),
    /** How long an unused model stays in memory. */
    val keepMillis: Long = 60_000,
) {
    val ready: Boolean get() = serverUrl != null || modelName != null
}

/**
 * The assistant's settings (RESEARCH §56, §62): the chosen model, a file in the app's storage (as
 * the engine needs a file path) or on a server, and the type ids of the blocks the user allowed.
 */
@Singleton
class AssistantSettings @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AssistantSettingsState> = _state.asStateFlow()

    private fun load(): AssistantSettingsState {
        val models = modelDirs().flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isFile && !it.name.endsWith(PARTIAL) }
            .map { LocalModel(it.name, it.length()) }
            .distinctBy { it.fileName }.sortedBy { it.title.lowercase() }
        val server = prefs.getString(KEY_SERVER, null).orEmpty()
        return AssistantSettingsState(
            modelName = prefs.getString(KEY_MODEL, null)?.takeIf { name -> models.any { it.fileName == name } },
            allowed = prefs.getStringSet(KEY_ALLOWED, emptySet()).orEmpty().toSet(),
            gpu = prefs.getBoolean(KEY_GPU, false),
            serverUrl = server.takeIf { it.isNotBlank() && prefs.getBoolean(KEY_SERVER_ON, true) },
            serverModel = prefs.getString(KEY_SERVER_MODEL, "").orEmpty(),
            savedServerUrl = server,
            models = models,
            keepMillis = prefs.getLong(KEY_KEEP, 60_000),
        )
    }

    /** Reads the settings and the model files again. */
    fun reload() {
        _state.value = load()
    }

    /** Uses [model] of a server instead of the phone's model. */
    fun useServer(url: String, model: String) {
        prefs.edit().putString(KEY_SERVER, url.trim().trimEnd('/')).putString(KEY_SERVER_MODEL, model.trim()).putBoolean(KEY_SERVER_ON, true).apply()
        reload()
    }

    /** Uses the model [fileName] on this phone; the server's address stays saved. */
    fun useModel(fileName: String) {
        prefs.edit().putString(KEY_MODEL, fileName).putBoolean(KEY_SERVER_ON, false).apply()
        reload()
    }

    /** Imported models are in the internal storage; Android's download service can only write to the external one. */
    private fun importDir() = File(context.filesDir, "models").apply { mkdirs() }

    internal fun downloadDir(): File? = context.getExternalFilesDir(DOWNLOAD_DIR)

    private fun modelDirs() = listOfNotNull(importDir(), downloadDir())

    fun file(name: String): File? = if ('/' in name) null else modelDirs().map { File(it, name) }.firstOrNull { it.isFile }

    fun modelFile(): File? = _state.value.modelName?.let(::file)

    fun setAllowed(types: Set<String>) {
        prefs.edit().putStringSet(KEY_ALLOWED, types).apply()
        reload()
    }

    fun setGpu(on: Boolean) {
        prefs.edit().putBoolean(KEY_GPU, on).apply()
        reload()
    }

    fun setKeepMillis(millis: Long) {
        prefs.edit().putLong(KEY_KEEP, millis).apply()
        reload()
    }

    /** Where the runtime keeps prepared data of the model [fileName] so that it loads faster; Android may clear it. */
    fun cacheFor(fileName: String): File = File(context.cacheDir, "models/$fileName").apply { mkdirs() }

    /** Prepared data can be as large as the model itself. */
    fun clearCache(fileName: String) {
        if (fileName.isEmpty() || '/' in fileName) return
        File(context.cacheDir, "models/$fileName").deleteRecursively()
        // up to 0.53.0 it was next to other temporary files
        context.cacheDir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(fileName) }.forEach { it.delete() }
    }

    /** Copies a picked model file (.litertlm / .task) into the app and uses it; [progress] gets 0..1. */
    suspend fun importModel(uri: Uri, progress: (Float) -> Unit): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.litertlm"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it.replace('/', '_') }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size > importDir().usableSpace) throw IOException("Not enough free storage for this model")
        val part = File(importDir(), name + PARTIAL)
        try {
            (resolver.openInputStream(uri) ?: throw IOException("The file can't be opened")).use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var copied = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        if (size > 0) progress(copied.toFloat() / size)
                    }
                }
            }
            if (!part.renameTo(File(importDir(), name))) throw IOException("The model can't be saved")
        } finally {
            part.delete()
        }
        useModel(name)
        name
    }

    fun removeModel(fileName: String) {
        if ('/' !in fileName) modelDirs().forEach { File(it, fileName).delete() }
        clearCache(fileName)
        reload()
    }

    internal companion object {
        /** Ending of files that aren't complete yet. */
        const val PARTIAL = ".part"
        const val DOWNLOAD_DIR = "models"
        private const val KEY_MODEL = "model"
        private const val KEY_ALLOWED = "allowed"
        private const val KEY_KEEP = "keep_millis"
        private const val KEY_GPU = "gpu"
        private const val KEY_SERVER = "server"
        private const val KEY_SERVER_ON = "server_on"
        private const val KEY_SERVER_MODEL = "server_model"
    }
}

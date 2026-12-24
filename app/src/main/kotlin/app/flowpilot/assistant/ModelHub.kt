package app.flowpilot.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/** A model repository on Hugging Face. */
data class HubModel(
    /** owner/name */
    val id: String,
    val downloads: Long = 0,
    val license: String = "",
    /** Its files need an account that accepted the license. */
    val gated: Boolean = false,
) {
    val name: String get() = id.substringAfter('/')
    val owner: String get() = id.substringBefore('/')
    val page: String get() = "https://huggingface.co/$id"
}

/** A model file; [sha256] is empty if the site doesn't tell it. */
data class HubFile(val path: String, val bytes: Long, val sha256: String = "")

enum class HubSort(val key: String) { POPULAR("downloads"), TRENDING("trendingScore"), NEWEST("lastModified") }

/** The file needs an account: no access token yet, or the license isn't accepted. */
class HubAccessException(message: String) : IOException(message)

/** Searches Hugging Face for language models in the LiteRT-LM format, the only one that runs on the phone. */
interface ModelHub {
    suspend fun search(query: String, sort: HubSort): List<HubModel>

    suspend fun files(model: HubModel): List<HubFile>

    /** The address to download [file] from; for gated models a short-lived one that works without the token. */
    suspend fun downloadUrl(model: HubModel, file: HubFile, token: String?): String
}

@Singleton
class HuggingFaceHub @Inject constructor() : ModelHub {
    override suspend fun search(query: String, sort: HubSort): List<HubModel> {
        val words = if (query.isBlank()) "" else "&search=" + encode(query.trim())
        val fields = listOf("gated", "downloads", "siblings", "pipeline_tag", "tags").joinToString("") { "&expand%5B%5D=$it" }
        return HubJson.models(get("$SITE/api/models?filter=litert-lm&sort=${sort.key}&direction=-1&limit=100$words$fields"))
    }

    override suspend fun files(model: HubModel): List<HubFile> =
        HubJson.files(get("$SITE/api/models/${path(model.id)}/tree/main?recursive=true"))

    override suspend fun downloadUrl(model: HubModel, file: HubFile, token: String?): String = withContext(Dispatchers.IO) {
        val url = "$SITE/${path(model.id)}/resolve/main/${path(file.path)}"
        // a plain address can be resumed at any time, a signed one expires
        if (!model.gated) return@withContext url
        if (token == null) throw HubAccessException("This model needs a Hugging Face access token")
        var current = URL(url)
        repeat(5) {
            // the token must only ever go to Hugging Face itself, not to where it redirects
            if (current.protocol != "https" || current.host != HOST) return@withContext current.toString()
            val connection = current.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = TIMEOUT
                connection.readTimeout = TIMEOUT
                connection.requestMethod = "HEAD"
                connection.setRequestProperty("Authorization", "Bearer $token")
                when (val code = connection.responseCode) {
                    401, 403 -> throw HubAccessException("No access: accept the license on the model's page and check the access token")
                    in 300..399 -> current = URL(current, connection.getHeaderField("Location") ?: throw IOException("Redirect without address"))
                    else -> throw IOException("Hugging Face answered HTTP $code")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            when (val code = connection.responseCode) {
                in 200..299 -> connection.inputStream.use { String(it.readBytes()) }
                429 -> throw IOException("Too many requests to Hugging Face, try again in some minutes")
                else -> throw IOException("Hugging Face answered HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private fun path(text: String) = text.split('/').joinToString("/", transform = ::encode)

    private companion object {
        const val HOST = "huggingface.co"
        const val SITE = "https://$HOST"
        const val TIMEOUT = 20_000
    }
}

/** Reads the answers of the Hugging Face API and of model servers. */
internal object HubJson {
    private const val EXTENSION = ".litertlm"

    /** Models for speech or embeddings have the same format but can't chat. */
    private val NO_CHAT = setOf("automatic-speech-recognition", "text-to-speech", "text-to-audio", "feature-extraction", "sentence-similarity")

    /** Files compiled for one chip only, or for browsers. */
    private val OTHER_DEVICE = Regex("""google_tensor|mediatek|(?<![a-z])mt\d{4}|qualcomm|snapdragon|(?<![a-z])sm\d{4}|exynos|intel|(?<![a-z])npu(?![a-z])|core_?ai|[-_.]web\b""", RegexOption.IGNORE_CASE)

    fun models(json: String): List<HubModel> = (Json.parseToJsonElement(json) as JsonArray).filterIsInstance<JsonObject>().mapNotNull { model ->
        val id = model.text("id") ?: return@mapNotNull null
        if (model.text("pipeline_tag") in NO_CHAT || id.contains("embed", ignoreCase = true)) return@mapNotNull null
        val files = (model["siblings"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("rfilename") }
        if (files.none(::usable)) return@mapNotNull null
        HubModel(
            id = id,
            downloads = (model["downloads"] as? JsonPrimitive)?.longOrNull ?: 0,
            license = (model["tags"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .firstOrNull { it.startsWith("license:") }?.removePrefix("license:").orEmpty(),
            // false, "auto" or "manual"
            gated = model.text("gated").let { it != null && it != "false" },
        )
    }

    fun files(json: String): List<HubFile> = (Json.parseToJsonElement(json) as JsonArray).filterIsInstance<JsonObject>().mapNotNull { file ->
        val path = file.text("path")?.takeIf(::usable) ?: return@mapNotNull null
        val sha = (file["lfs"] as? JsonObject)?.text("oid").orEmpty()
        HubFile(path, (file["size"] as? JsonPrimitive)?.longOrNull ?: 0, sha.takeIf { SHA256.matches(it) }.orEmpty())
    }.sortedBy { it.bytes }

    /** Model names in the answer of an OpenAI-compatible server to GET /v1/models. */
    fun serverModels(json: String): List<String> =
        ((Json.parseToJsonElement(json) as? JsonObject)?.get("data") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("id") }.sorted()

    private fun usable(path: String) = path.endsWith(EXTENSION) && !OTHER_DEVICE.containsMatchIn(path)

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonElement as? JsonPrimitive)?.contentOrNull

    private val SHA256 = Regex("[0-9a-f]{64}")
}

/** The models a server offers (Ollama, LM Studio …). */
internal suspend fun serverModels(baseUrl: String): List<String> = withContext(Dispatchers.IO) {
    val base = baseUrl.trim().trimEnd('/')
    val connection = URL(if (base.endsWith("/v1")) "$base/models" else "$base/v1/models").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        val code = connection.responseCode
        if (code !in 200..299) throw IOException("Server answered HTTP $code")
        HubJson.serverModels(connection.inputStream.use { String(it.readBytes()) })
    } finally {
        connection.disconnect()
    }
}

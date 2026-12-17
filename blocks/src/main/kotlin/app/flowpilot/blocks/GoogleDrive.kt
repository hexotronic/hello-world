package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

/** Minimal HTTPS client for the Google APIs (no extra library, decision E23). */
internal object GoogleHttp {
    class Response(val code: Int, val body: String, val headers: Map<String, List<String>>)

    fun request(
        method: String,
        url: String,
        token: String? = null,
        contentType: String? = null,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        file: File? = null,
        download: File? = null,
    ): Response {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            if (method == "PATCH") {
                connection.requestMethod = "POST"
                connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                connection.requestMethod = method
            }
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            contentType?.let { connection.setRequestProperty("Content-Type", it) }
            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            when {
                file != null -> {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(file.length())
                    file.inputStream().use { input -> connection.outputStream.use { input.copyTo(it) } }
                }
                body != null -> {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                method == "POST" || method == "PUT" -> {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(0)
                    connection.outputStream.close()
                }
            }
            val code = connection.responseCode
            if (code in 200..299 && download != null) {
                connection.inputStream.use { input -> download.outputStream().use { input.copyTo(it) } }
                return Response(code, "", connection.headerFields.filterKeys { it != null })
            }
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            return Response(code, text, connection.headerFields.filterKeys { it != null })
        } finally {
            connection.disconnect()
        }
    }

    /** The "message" of a Google error response, or the HTTP code. */
    fun errorMessage(response: Response): String = runCatching {
        val error = Json.parseToJsonElement(response.body).jsonObject["error"]
        when {
            error == null -> null
            error is JsonObject -> error["message"]?.jsonPrimitive?.content
            else -> Json.parseToJsonElement(response.body).jsonObject["error_description"]?.jsonPrimitive?.content
                ?: error.jsonPrimitive.content
        }
    }.getOrNull() ?: "HTTP ${response.code}"

    fun form(vararg fields: Pair<String, String>): ByteArray =
        fields.joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }.toByteArray()

    fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")
}

/** Tokens of an OAuth sign-in. */
data class OAuthTokens(val accessToken: String, val expiresAtMillis: Long, val refreshToken: String?)

/** Thrown when the refresh token was revoked or expired; the account must be connected again. */
class OAuthRevokedException(message: String) : IOException(message)

/**
 * Google sign-in for a "Desktop app" OAuth client with the loopback redirect and PKCE (RFC 8252),
 * the way that works without Play Services (RESEARCH §16.2). The client id and secret come from
 * the user's own Google Cloud project.
 */
object GoogleOAuth {
    private const val AUTH = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN = "https://oauth2.googleapis.com/token"
    const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"

    private val random = SecureRandom()

    /** Random URL-safe text for the PKCE verifier and the state. */
    fun randomText(bytes: Int = 32): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

    fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun authorizationUrl(clientId: String, redirectUri: String, verifier: String, state: String): String =
        AUTH + "?" + listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to DRIVE_SCOPE,
            "code_challenge" to challenge(verifier),
            "code_challenge_method" to "S256",
            "state" to state,
            "access_type" to "offline",
            "prompt" to "consent",
        ).joinToString("&") { (k, v) -> "$k=${GoogleHttp.encode(v)}" }

    suspend fun exchange(clientId: String, secret: String, code: String, verifier: String, redirectUri: String): OAuthTokens =
        token(
            "client_id" to clientId, "client_secret" to secret, "code" to code, "code_verifier" to verifier,
            "redirect_uri" to redirectUri, "grant_type" to "authorization_code",
        )

    suspend fun refresh(clientId: String, secret: String, refreshToken: String): OAuthTokens =
        token("client_id" to clientId, "client_secret" to secret, "refresh_token" to refreshToken, "grant_type" to "refresh_token")
            .let { if (it.refreshToken == null) it.copy(refreshToken = refreshToken) else it }

    /** E-mail address of the signed-in account (Drive "about"). */
    suspend fun email(accessToken: String): String = withContext(Dispatchers.IO) {
        val response = GoogleHttp.request("GET", "https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)", accessToken)
        if (response.code != 200) throw IOException("Google Drive: ${GoogleHttp.errorMessage(response)}")
        Json.parseToJsonElement(response.body).jsonObject["user"]!!.jsonObject["emailAddress"]!!.jsonPrimitive.content
    }

    private suspend fun token(vararg fields: Pair<String, String>): OAuthTokens = withContext(Dispatchers.IO) {
        val response = GoogleHttp.request("POST", TOKEN, contentType = "application/x-www-form-urlencoded", body = GoogleHttp.form(*fields))
        val json = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        if (response.code != 200 || json == null) {
            val error = json?.get("error")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            if (error == "invalid_grant") throw OAuthRevokedException("Google sign-in expired or was revoked")
            throw IOException("Google sign-in failed: ${GoogleHttp.errorMessage(response)}")
        }
        OAuthTokens(
            accessToken = json["access_token"]!!.jsonPrimitive.content,
            expiresAtMillis = System.currentTimeMillis() + (json["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600) * 1000,
            refreshToken = json["refresh_token"]?.jsonPrimitive?.content,
        )
    }
}

/** Google Drive API v3 over HTTPS; [token] supplies a valid access token. */
class HttpDriveApi(private val token: suspend () -> String) : DriveApi {
    private val base = "https://www.googleapis.com/drive/v3/files"
    private val upload = "https://www.googleapis.com/upload/drive/v3/files"
    private val fields = "id,name,mimeType,size,modifiedTime"

    private suspend fun call(
        method: String,
        url: String,
        json: JsonObject? = null,
        headers: Map<String, String> = emptyMap(),
        file: File? = null,
        download: File? = null,
    ): GoogleHttp.Response {
        val access = token()
        val response = withContext(Dispatchers.IO) {
            try {
                GoogleHttp.request(
                    method, url, access,
                    contentType = if (json != null) "application/json; charset=UTF-8" else null,
                    body = json?.toString()?.toByteArray(), headers = headers, file = file, download = download,
                )
            } catch (e: IOException) {
                throw BlockFailure("Google Drive: ${e.message ?: e.toString()}", "IOException", e)
            }
        }
        if (response.code !in 200..299) throw BlockFailure("Google Drive: ${GoogleHttp.errorMessage(response)}", "IOException")
        return response
    }

    private fun item(json: JsonObject) = DriveItem(
        id = json["id"]!!.jsonPrimitive.content,
        name = json["name"]?.jsonPrimitive?.content.orEmpty(),
        folder = json["mimeType"]?.jsonPrimitive?.content == FOLDER,
        size = json["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0,
        modifiedMillis = json["modifiedTime"]?.jsonPrimitive?.content?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0,
    )

    override suspend fun children(folderId: String): List<DriveItem> {
        val items = ArrayList<DriveItem>()
        var page: String? = null
        do {
            val q = GoogleHttp.encode("'$folderId' in parents and trashed = false")
            val url = "$base?q=$q&pageSize=1000&fields=${GoogleHttp.encode("nextPageToken,files($fields)")}" +
                (page?.let { "&pageToken=${GoogleHttp.encode(it)}" } ?: "")
            val json = Json.parseToJsonElement(call("GET", url).body).jsonObject
            json["files"]?.jsonArray?.forEach { items += item(it.jsonObject) }
            page = json["nextPageToken"]?.jsonPrimitive?.content
        } while (page != null)
        return items
    }

    override suspend fun createFolder(parentId: String, name: String): DriveItem {
        val body = buildJsonObject {
            put("name", name)
            put("mimeType", FOLDER)
            put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(parentId)) })
        }
        return item(Json.parseToJsonElement(call("POST", "$base?fields=$fields", body).body).jsonObject)
    }

    /** Resumable upload: one request for the metadata, one for the content (works for any size). */
    override suspend fun upload(parentId: String, name: String, file: File, existingId: String?): DriveItem {
        val modified = Instant.ofEpochMilli(file.lastModified()).toString()
        val metadata = buildJsonObject {
            put("name", name)
            put("modifiedTime", modified)
            if (existingId == null) put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(parentId)) })
        }
        val start = if (existingId == null) {
            call("POST", "$upload?uploadType=resumable&fields=$fields", metadata)
        } else {
            call("PATCH", "$upload/$existingId?uploadType=resumable&fields=$fields", metadata)
        }
        val location = start.headers.entries.firstOrNull { it.key.equals("Location", ignoreCase = true) }?.value?.firstOrNull()
            ?: throw BlockFailure("Google Drive: no upload location", "IOException")
        val done = call("PUT", location, headers = mapOf("Content-Type" to "application/octet-stream"), file = file)
        return item(Json.parseToJsonElement(done.body).jsonObject)
    }

    override suspend fun download(item: DriveItem, target: File) {
        val tmp = File(target.parentFile, ".${target.name}.part")
        try {
            call("GET", "$base/${item.id}?alt=media", download = tmp)
            if (target.exists() && !target.delete()) throw BlockFailure("Can't replace ${target.path}", "IOException")
            if (!tmp.renameTo(target)) throw BlockFailure("Can't write ${target.path}", "IOException")
        } finally {
            tmp.delete()
        }
    }

    override suspend fun delete(id: String, trash: Boolean) {
        if (trash) call("PATCH", "$base/$id", buildJsonObject { put("trashed", true) }) else call("DELETE", "$base/$id")
    }

    override suspend fun share(id: String): String {
        call("POST", "$base/$id/permissions", buildJsonObject {
            put("role", "reader")
            put("type", "anyone")
        })
        val json = Json.parseToJsonElement(call("GET", "$base/$id?fields=webContentLink").body).jsonObject
        return json["webContentLink"]?.jsonPrimitive?.content ?: "https://drive.google.com/uc?export=download&id=$id"
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
    }
}

package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant

/**
 * A cloud sign-in with the loopback redirect and PKCE (RFC 8252), for Settings → Accounts
 * (RESEARCH §16.2, §51). The client comes from the user's own developer project.
 */
interface OAuthProvider {
    /** Name in messages, e.g. "Google". */
    val label: String

    /** Whether the client has a secret (Google "Desktop app") or is public (Microsoft). */
    val needsSecret: Boolean

    /** Host of the redirect URI the provider accepts for loopback sign-ins. */
    val redirectHost: String

    fun authorizationUrl(clientId: String, redirectUri: String, verifier: String, state: String): String

    suspend fun exchange(clientId: String, secret: String?, code: String, verifier: String, redirectUri: String): OAuthTokens

    suspend fun refresh(clientId: String, secret: String?, refreshToken: String): OAuthTokens

    /** E-mail address (or user name) of the signed-in account. */
    suspend fun email(accessToken: String): String

    /** The drive of an account; [token] supplies a valid access token. */
    fun api(token: suspend () -> String): DriveApi
}

/** Google: "Desktop app" client with secret, Drive API v3. */
object GoogleProvider : OAuthProvider {
    override val label = "Google"
    override val needsSecret = true
    override val redirectHost = "127.0.0.1"

    override fun authorizationUrl(clientId: String, redirectUri: String, verifier: String, state: String) =
        GoogleOAuth.authorizationUrl(clientId, redirectUri, verifier, state)

    override suspend fun exchange(clientId: String, secret: String?, code: String, verifier: String, redirectUri: String) =
        GoogleOAuth.exchange(clientId, secret.orEmpty(), code, verifier, redirectUri)

    override suspend fun refresh(clientId: String, secret: String?, refreshToken: String) =
        GoogleOAuth.refresh(clientId, secret.orEmpty(), refreshToken)

    override suspend fun email(accessToken: String) = GoogleOAuth.email(accessToken)

    override fun api(token: suspend () -> String): DriveApi = HttpDriveApi(token)
}

/**
 * Microsoft identity platform: a public "Mobile and desktop" client with the redirect URI
 * http://localhost (any port), PKCE, no secret; Microsoft Graph for OneDrive (RESEARCH §51).
 */
object MicrosoftProvider : OAuthProvider {
    private const val AUTH = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
    private const val TOKEN = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
    const val SCOPE = "Files.ReadWrite User.Read offline_access"

    override val label = "Microsoft"
    override val needsSecret = false
    override val redirectHost = "localhost"

    override fun authorizationUrl(clientId: String, redirectUri: String, verifier: String, state: String): String =
        AUTH + "?" + listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "response_mode" to "query",
            "scope" to SCOPE,
            "code_challenge" to GoogleOAuth.challenge(verifier),
            "code_challenge_method" to "S256",
            "state" to state,
            "prompt" to "select_account",
        ).joinToString("&") { (k, v) -> "$k=${GoogleHttp.encode(v)}" }

    override suspend fun exchange(clientId: String, secret: String?, code: String, verifier: String, redirectUri: String) =
        token(
            "client_id" to clientId, "code" to code, "code_verifier" to verifier, "redirect_uri" to redirectUri,
            "grant_type" to "authorization_code", "scope" to SCOPE,
        )

    override suspend fun refresh(clientId: String, secret: String?, refreshToken: String) =
        token("client_id" to clientId, "refresh_token" to refreshToken, "grant_type" to "refresh_token", "scope" to SCOPE)
            .let { if (it.refreshToken == null) it.copy(refreshToken = refreshToken) else it }

    override suspend fun email(accessToken: String): String = withContext(Dispatchers.IO) {
        val response = GoogleHttp.request("GET", "https://graph.microsoft.com/v1.0/me?\$select=mail,userPrincipalName", accessToken)
        if (response.code != 200) throw IOException("Microsoft: ${GraphDriveApi.errorMessage(response)}")
        val json = Json.parseToJsonElement(response.body).jsonObject
        json["mail"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content
            ?: json["userPrincipalName"]!!.jsonPrimitive.content
    }

    override fun api(token: suspend () -> String): DriveApi = GraphDriveApi(token)

    private suspend fun token(vararg fields: Pair<String, String>): OAuthTokens = withContext(Dispatchers.IO) {
        val response = GoogleHttp.request("POST", TOKEN, contentType = "application/x-www-form-urlencoded", body = GoogleHttp.form(*fields))
        val json = runCatching { Json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        if (response.code != 200 || json == null) {
            val error = json?.get("error")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            if (error == "invalid_grant" || error == "interaction_required") throw OAuthRevokedException("Microsoft sign-in expired or was revoked")
            val description = json?.get("error_description")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            throw IOException("Microsoft sign-in failed: ${description?.lineSequence()?.firstOrNull() ?: "HTTP ${response.code}"}")
        }
        OAuthTokens(
            accessToken = json["access_token"]!!.jsonPrimitive.content,
            expiresAtMillis = System.currentTimeMillis() + (json["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600) * 1000,
            refreshToken = json["refresh_token"]?.jsonPrimitive?.content,
        )
    }
}

/** OneDrive through Microsoft Graph v1.0; item ids as Graph gives them, "root" for the root folder. */
class GraphDriveApi(private val token: suspend () -> String) : DriveApi {
    private val base = "https://graph.microsoft.com/v1.0/me/drive"
    private val select = "id,name,size,folder,file,lastModifiedDateTime,fileSystemInfo"

    private suspend fun call(
        method: String,
        url: String,
        json: JsonObject? = null,
        file: File? = null,
        download: File? = null,
        authorized: Boolean = true,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
    ): GoogleHttp.Response {
        val access = if (authorized) token() else null
        val response = withContext(Dispatchers.IO) {
            try {
                GoogleHttp.request(
                    method, url, access,
                    contentType = when {
                        json != null -> "application/json; charset=UTF-8"
                        file != null || body != null -> "application/octet-stream"
                        else -> null
                    },
                    body = json?.toString()?.toByteArray() ?: body, headers = headers, file = file, download = download,
                )
            } catch (e: IOException) {
                throw BlockFailure("OneDrive: ${e.message ?: e.toString()}", "IOException", e)
            }
        }
        if (response.code !in 200..299) {
            val type = if (response.code == 404) "FileNotFoundException" else "IOException"
            throw BlockFailure("OneDrive: ${errorMessage(response)}", type)
        }
        return response
    }

    private fun item(json: JsonObject) = DriveItem(
        id = json["id"]!!.jsonPrimitive.content,
        name = json["name"]?.jsonPrimitive?.content.orEmpty(),
        folder = json["folder"] != null,
        size = json["size"]?.jsonPrimitive?.longOrNull ?: 0,
        modifiedMillis = (json["fileSystemInfo"] as? JsonObject)?.get("lastModifiedDateTime")?.jsonPrimitive?.content?.let(::millis)
            ?: json["lastModifiedDateTime"]?.jsonPrimitive?.content?.let(::millis) ?: 0,
    )

    private fun millis(text: String) = runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()

    private fun path(name: String) = GoogleHttp.encode(name).replace("+", "%20")

    override suspend fun children(folderId: String): List<DriveItem> {
        val items = ArrayList<DriveItem>()
        var url: String? = "$base/items/$folderId/children?\$top=999&\$select=$select"
        while (url != null) {
            val json = Json.parseToJsonElement(call("GET", url).body).jsonObject
            json["value"]?.jsonArray?.forEach { items += item(it.jsonObject) }
            url = json["@odata.nextLink"]?.jsonPrimitive?.content
        }
        return items
    }

    override suspend fun createFolder(parentId: String, name: String): DriveItem {
        val body = buildJsonObject {
            put("name", name)
            putJsonObject("folder") {}
            put("@microsoft.graph.conflictBehavior", "fail")
        }
        return item(Json.parseToJsonElement(call("POST", "$base/items/$parentId/children", body).body).jsonObject)
    }

    /**
     * Small files (up to 4 MiB) in one PUT, larger ones through an upload session in 3.75 MiB
     * chunks; then the modification time is set to the local file's.
     */
    override suspend fun upload(parentId: String, name: String, file: File, existingId: String?): DriveItem {
        val target = if (existingId != null) "$base/items/$existingId" else "$base/items/$parentId:/${path(name)}:"
        val uploaded = if (file.length() <= SIMPLE_LIMIT) {
            item(Json.parseToJsonElement(call("PUT", "$target/content", file = file).body).jsonObject)
        } else {
            val session = buildJsonObject {
                putJsonObject("item") { put("@microsoft.graph.conflictBehavior", "replace") }
            }
            val uploadUrl = Json.parseToJsonElement(call("POST", "$target/createUploadSession", session).body)
                .jsonObject["uploadUrl"]!!.jsonPrimitive.content
            var result: GoogleHttp.Response? = null
            RandomAccessFile(file, "r").use { raf ->
                val total = raf.length()
                var offset = 0L
                val buffer = ByteArray(CHUNK)
                while (offset < total) {
                    val size = minOf(CHUNK.toLong(), total - offset).toInt()
                    raf.seek(offset)
                    raf.readFully(buffer, 0, size)
                    result = call(
                        "PUT", uploadUrl, authorized = false, body = buffer.copyOf(size),
                        headers = mapOf("Content-Range" to "bytes $offset-${offset + size - 1}/$total"),
                    )
                    offset += size
                }
            }
            item(Json.parseToJsonElement(result!!.body).jsonObject)
        }
        val patch = buildJsonObject {
            putJsonObject("fileSystemInfo") { put("lastModifiedDateTime", Instant.ofEpochMilli(file.lastModified()).toString()) }
        }
        return runCatching { item(Json.parseToJsonElement(call("PATCH", "$base/items/${uploaded.id}", patch).body).jsonObject) }
            .getOrDefault(uploaded)
    }

    override suspend fun download(item: DriveItem, target: File) {
        val tmp = File(target.parentFile, ".${target.name}.part")
        try {
            // Graph answers with a redirect to a pre-authenticated download URL
            call("GET", "$base/items/${item.id}/content", download = tmp)
            if (target.exists() && !target.delete()) throw BlockFailure("Can't replace ${target.path}", "IOException")
            if (!tmp.renameTo(target)) throw BlockFailure("Can't write ${target.path}", "IOException")
            if (item.modifiedMillis > 0) target.setLastModified(item.modifiedMillis)
        } finally {
            tmp.delete()
        }
    }

    /** To the recycle bin, or permanently (only OneDrive for work or school allows that). */
    override suspend fun delete(id: String, trash: Boolean) {
        if (trash) call("DELETE", "$base/items/$id") else call("POST", "$base/items/$id/permanentDelete")
    }

    companion object {
        private const val SIMPLE_LIMIT = 4L * 1024 * 1024
        private const val CHUNK = 12 * 320 * 1024

        internal fun errorMessage(response: GoogleHttp.Response): String = runCatching {
            val error = Json.parseToJsonElement(response.body).jsonObject["error"]
            when (error) {
                is JsonObject -> error["message"]?.jsonPrimitive?.content
                null -> null
                else -> error.jsonPrimitive.content
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}"
    }
}

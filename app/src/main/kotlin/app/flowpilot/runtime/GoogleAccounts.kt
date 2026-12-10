package app.flowpilot.runtime

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.flowpilot.blocks.DriveApi
import app.flowpilot.blocks.DriveHost
import app.flowpilot.blocks.GoogleOAuth
import app.flowpilot.blocks.HttpDriveApi
import app.flowpilot.blocks.OAuthRevokedException
import app.flowpilot.blocks.OAuthTokens
import app.flowpilot.engine.BlockFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** What Settings → Accounts shows. */
data class AccountsState(val clientId: String, val hasSecret: Boolean, val accounts: List<String>)

/**
 * Google accounts for the Google Drive blocks (decision E23). Like Automate, a flow only names the
 * account; the tokens stay here, encrypted with a key of the Android key store. Sign-in uses the
 * user's own "Desktop app" OAuth client and the loopback redirect (RESEARCH §16.2).
 */
@Singleton
class GoogleAccounts @Inject constructor(@param:ApplicationContext context: Context) : DriveHost {
    private val prefs = context.getSharedPreferences("google_accounts", Context.MODE_PRIVATE)
    private val tokens = HashMap<String, OAuthTokens>()
    private val mutex = Mutex()
    private val _state = MutableStateFlow(load())

    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private fun load() = AccountsState(
        clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty(),
        hasSecret = prefs.contains(KEY_CLIENT_SECRET),
        accounts = prefs.getStringSet(KEY_ACCOUNTS, emptySet()).orEmpty().sorted(),
    )

    /** Saves the OAuth client; a blank [secret] keeps the stored one. */
    fun setClient(clientId: String, secret: String) {
        prefs.edit().apply {
            putString(KEY_CLIENT_ID, clientId.trim())
            if (secret.isNotBlank()) putString(KEY_CLIENT_SECRET, encrypt(secret.trim()))
        }.apply()
        _state.value = load()
    }

    fun remove(email: String) {
        synchronized(tokens) { tokens.remove(email) }
        prefs.edit()
            .putStringSet(KEY_ACCOUNTS, prefs.getStringSet(KEY_ACCOUNTS, emptySet()).orEmpty() - email)
            .remove(KEY_REFRESH + email)
            .apply()
        _state.value = load()
    }

    /**
     * Signs in a Google account: [openBrowser] shows Google's consent page, the answer comes back to
     * a server on 127.0.0.1. Returns the account's e-mail address. Gives up after 5 minutes.
     */
    suspend fun connect(openBrowser: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val (clientId, secret) = client() ?: throw IOException("Enter the OAuth client ID and secret first")
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 500
            val redirect = "http://127.0.0.1:${server.localPort}"
            val verifier = GoogleOAuth.randomText()
            val expected = GoogleOAuth.randomText(16)
            withContext(Dispatchers.Main) { openBrowser(GoogleOAuth.authorizationUrl(clientId, redirect, verifier, expected)) }
            val code = withTimeout(5 * 60_000L) { awaitCode(server, expected) }
            val signedIn = GoogleOAuth.exchange(clientId, secret, code, verifier, redirect)
            val refresh = signedIn.refreshToken ?: throw IOException("Google didn't return a refresh token")
            val email = GoogleOAuth.email(signedIn.accessToken)
            synchronized(tokens) { tokens[email] = signedIn }
            prefs.edit()
                .putStringSet(KEY_ACCOUNTS, prefs.getStringSet(KEY_ACCOUNTS, emptySet()).orEmpty() + email)
                .putString(KEY_REFRESH + email, encrypt(refresh))
                .apply()
            _state.value = load()
            email
        }
    }

    /** Waits for Google's redirect with the authorization code (or an error). */
    private suspend fun awaitCode(server: ServerSocket, expectedState: String): String {
        while (true) {
            currentCoroutineContext().ensureActive()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            }
            socket.use { s ->
                val line = s.getInputStream().bufferedReader().readLine().orEmpty()
                val query = line.split(' ').getOrNull(1)?.substringAfter('?', "").orEmpty()
                val params = query.split('&').filter { '=' in it }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                val code = params["code"]
                val error = params["error"]
                val ok = code != null && params["state"] == expectedState
                val page = when {
                    ok -> "Google account connected to FlowPilot. You can close this tab."
                    error != null -> "Sign-in failed: $error. You can close this tab."
                    else -> null
                }
                val status = if (page != null) "200 OK" else "404 Not Found"
                val body = "<!DOCTYPE html><html><body style=\"font-family:sans-serif\"><p>${page ?: "Not found"}</p></body></html>"
                s.getOutputStream().write(
                    ("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n" +
                        "Content-Length: ${body.toByteArray().size}\r\n\r\n$body").toByteArray(),
                )
                if (ok) return code!!
                if (error != null) throw IOException("Google sign-in failed: $error")
            }
        }
    }

    override suspend fun api(account: String?): DriveApi {
        val accounts = _state.value.accounts
        val email = when {
            account != null -> accounts.firstOrNull { it.equals(account, ignoreCase = true) }
                ?: throw BlockFailure("Google account $account isn't connected, see Settings → Accounts", "AccountNotFound")
            accounts.size == 1 -> accounts.single()
            accounts.isEmpty() -> throw BlockFailure("No Google account connected, see Settings → Accounts", "AccountNotFound")
            else -> throw BlockFailure("Several Google accounts are connected, set the Google account argument", "IllegalArgument")
        }
        return HttpDriveApi { accessToken(email) }
    }

    private suspend fun accessToken(email: String): String = mutex.withLock {
        synchronized(tokens) { tokens[email] }?.takeIf { it.expiresAtMillis > System.currentTimeMillis() + 60_000 }?.let {
            return it.accessToken
        }
        val (clientId, secret) = client() ?: throw BlockFailure("OAuth client missing, see Settings → Accounts", "AccountNotFound")
        val refresh = prefs.getString(KEY_REFRESH + email, null)?.let(::decrypt)
            ?: throw BlockFailure("Google account $email must be connected again, see Settings → Accounts", "AccountNotFound")
        val fresh = try {
            GoogleOAuth.refresh(clientId, secret, refresh)
        } catch (_: OAuthRevokedException) {
            throw BlockFailure("Google account $email must be connected again, see Settings → Accounts", "AuthenticatorException")
        } catch (e: IOException) {
            throw BlockFailure(e.message ?: "Google sign-in failed", "IOException", e)
        }
        synchronized(tokens) { tokens[email] = fresh }
        fresh.accessToken
    }

    private fun client(): Pair<String, String>? {
        val id = prefs.getString(KEY_CLIENT_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val secret = prefs.getString(KEY_CLIENT_SECRET, null)?.let(::decrypt) ?: return null
        return id to secret
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(data: String): String? = runCatching {
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        }
        String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }.getOrNull()

    private companion object {
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_CLIENT_SECRET = "client_secret"
        const val KEY_ACCOUNTS = "accounts"
        const val KEY_REFRESH = "refresh:"
        const val KEY_ALIAS = "flowpilot_accounts"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

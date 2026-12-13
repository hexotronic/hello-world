package app.flowpilot.blocks.android

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import app.flowpilot.blocks.CredentialHost
import app.flowpilot.blocks.Credentials
import app.flowpilot.blocks.R
import app.flowpilot.engine.BlockFailure

/**
 * Generic credentials accounts as Android accounts of FlowPilot's own type (RESEARCH §44). The
 * system keeps the password; only FlowPilot, which owns the type, can read it. The accounts
 * appear in Account pick? and in Android's account settings.
 */
class AndroidCredentialHost(context: Context) : CredentialHost {
    private val context = context.applicationContext
    private val manager = AccountManager.get(this.context)
    private val type get() = accountType(context)

    override fun put(name: String, username: String, password: String) {
        val account = Account(name, type)
        val exists = manager.getAccountsByType(type).any { it.name == name }
        if (exists) {
            manager.setPassword(account, password)
            manager.setUserData(account, KEY_USERNAME, username)
        } else if (!manager.addAccountExplicitly(account, password, Bundle().apply { putString(KEY_USERNAME, username) })) {
            throw BlockFailure("Can't add the account '$name'", "IllegalStateException")
        }
    }

    override fun get(name: String): Credentials? {
        val account = manager.getAccountsByType(type).firstOrNull { it.name == name } ?: return null
        return Credentials(manager.getUserData(account, KEY_USERNAME).orEmpty(), manager.getPassword(account).orEmpty())
    }

    companion object {
        private const val KEY_USERNAME = "username"

        /** The account type; differs per build so debug and release builds don't clash. */
        fun accountType(context: Context): String = context.getString(R.string.flowpilot_generic_account_type)
    }
}

/** Authenticator of the generic accounts: they are only added by flows (Account generic add). */
class GenericAccountAuthenticator(private val context: Context) : AbstractAccountAuthenticator(context) {
    private fun unsupported() = Bundle().apply {
        putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
        putString(AccountManager.KEY_ERROR_MESSAGE, context.getString(R.string.flowpilot_generic_account_add_hint))
    }

    override fun editProperties(response: AccountAuthenticatorResponse?, accountType: String?): Bundle = unsupported()

    override fun addAccount(
        response: AccountAuthenticatorResponse?,
        accountType: String?,
        authTokenType: String?,
        requiredFeatures: Array<out String>?,
        options: Bundle?,
    ): Bundle = unsupported()

    override fun confirmCredentials(response: AccountAuthenticatorResponse?, account: Account?, options: Bundle?): Bundle = unsupported()

    override fun getAuthToken(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle =
        unsupported()

    override fun getAuthTokenLabel(authTokenType: String?): String? = null

    override fun updateCredentials(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle =
        unsupported()

    override fun hasFeatures(response: AccountAuthenticatorResponse?, account: Account?, features: Array<out String>?): Bundle =
        Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, features.isNullOrEmpty()) }
}

/** Binds [GenericAccountAuthenticator] for the system. */
class GenericAccountService : Service() {
    private lateinit var authenticator: GenericAccountAuthenticator

    override fun onCreate() {
        super.onCreate()
        authenticator = GenericAccountAuthenticator(this)
    }

    override fun onBind(intent: Intent?): IBinder? = authenticator.iBinder
}

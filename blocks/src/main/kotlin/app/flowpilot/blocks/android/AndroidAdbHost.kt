package app.flowpilot.blocks.android

import android.content.Context
import android.security.KeyChain
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.flowpilot.blocks.AdbHost
import app.flowpilot.blocks.AdbKey
import app.flowpilot.engine.BlockFailure
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAKeyGenParameterSpec

/**
 * ADB keys (RESEARCH §54): FlowPilot's own 2048-bit RSA key in the Android key store (created on
 * first use, never leaves the device), or a key the user chose from the system keychain.
 */
class AndroidAdbHost(context: Context) : AdbHost {
    private val context = context.applicationContext

    override fun key(alias: String?): AdbKey = if (alias == null) ownKey() else keychainKey(alias)

    private fun ownKey(): AdbKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
                        .setDigests(KeyProperties.DIGEST_NONE)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .build(),
                )
            }.generateKeyPair()
        }
        val entry = store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        return SignerKey(entry.privateKey, entry.certificate.publicKey as RSAPublicKey)
    }

    private fun keychainKey(alias: String): AdbKey {
        val key = runCatching { KeyChain.getPrivateKey(context, alias) }.getOrNull()
            ?: throw BlockFailure("No access to the keychain key $alias; choose it with Keychain credentials pick?", "KeyChainException")
        val public = KeyChain.getCertificateChain(context, alias)?.firstOrNull()?.publicKey as? RSAPublicKey
            ?: throw BlockFailure("The keychain key $alias isn't an RSA key with a certificate", "KeyChainException")
        if (public.modulus.bitLength() != 2048) throw BlockFailure("ADB needs a 2048-bit RSA key", "KeyChainException")
        return SignerKey(key, public)
    }

    private class SignerKey(private val key: PrivateKey, override val publicKey: RSAPublicKey) : AdbKey {
        override fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
            initSign(key)
            update(AdbKey.SHA1_PREFIX + token)
            sign()
        }
    }

    private companion object {
        const val ALIAS = "flowpilot_adb"
    }
}

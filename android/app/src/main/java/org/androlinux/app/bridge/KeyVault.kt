package org.androlinux.app.bridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets encrypted with an AES-256-GCM key that lives in the Android Keystore
 * (hardware-backed on most phones, never leaves it). Ciphertexts are kept in
 * app-private SharedPreferences, which Linux inside proot cannot read.
 */
class KeyVault(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences("androlinux-vault", Context.MODE_PRIVATE)

    private val key: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }.generateKey()
    }

    override fun get(name: String): String? {
        val stored = prefs.getString(SECRET_PREFIX + name, null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_LEN))
        return String(cipher.doFinal(bytes, IV_LEN, bytes.size - IV_LEN), Charsets.UTF_8)
    }

    override fun set(name: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val out = cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(SECRET_PREFIX + name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    override fun remove(name: String): Boolean {
        if (!prefs.contains(SECRET_PREFIX + name)) return false
        prefs.edit().remove(SECRET_PREFIX + name).apply()
        return true
    }

    override fun names(): List<String> =
        prefs.all.keys.filter { it.startsWith(SECRET_PREFIX) }.map { it.removePrefix(SECRET_PREFIX) }

    override var pinHash: String?
        get() = prefs.getString(PIN_KEY, null)
        set(value) {
            prefs.edit().apply { if (value == null) remove(PIN_KEY) else putString(PIN_KEY, value) }.apply()
        }

    private companion object {
        const val ALIAS = "androlinux-vault"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_LEN = 12
        const val SECRET_PREFIX = "s:"
        const val PIN_KEY = "pin_hash"
    }
}

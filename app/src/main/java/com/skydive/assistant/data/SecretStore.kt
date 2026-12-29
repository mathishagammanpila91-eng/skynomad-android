package com.skydive.assistant.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts with a key that lives in Android Keystore and cannot be copied off the phone. */
interface Cryptor {
    fun encrypt(plain: String): String
    fun decrypt(stored: String): String
}

object KeystoreCryptor : Cryptor {
    private const val ALIAS = "skynomad_api_key"
    private const val STORE = "AndroidKeyStore"
    private const val MODE = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val keys = KeyStore.getInstance(STORE).apply { load(null) }
        (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    override fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }
}

/** The API key on disk: encrypted only. */
class ApiKeyStore(private val prefs: SharedPreferences, private val cryptor: Cryptor = KeystoreCryptor) {

    /** Reads the key, first moving a plain one from 1.6.0 and earlier across. */
    fun read(): String {
        val plain = prefs.getString(PLAIN, null)
        if (plain != null) {
            // The plain copy goes only once the encrypted one has been read back correctly.
            if (plain.isEmpty()) prefs.edit().remove(PLAIN).commit() else write(plain)
            return plain
        }
        val stored = prefs.getString(ENCRYPTED, null) ?: return ""
        return runCatching { cryptor.decrypt(stored) }.getOrDefault("")
    }

    fun write(key: String) {
        if (key.isEmpty()) {
            prefs.edit().remove(ENCRYPTED).remove(PLAIN).commit()
            return
        }
        val stored = runCatching { cryptor.encrypt(key).also { check(cryptor.decrypt(it) == key) } }.getOrNull() ?: return
        if (prefs.edit().putString(ENCRYPTED, stored).commit()) prefs.edit().remove(PLAIN).commit()
    }

    companion object {
        const val PLAIN = "api_key"
        const val ENCRYPTED = "api_key_encrypted"
    }
}

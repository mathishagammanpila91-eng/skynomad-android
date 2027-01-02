package com.skydive.assistant.data

import android.content.Context

/** Values saved encrypted with the phone's keystore. */
class Secrets(context: Context, name: String) {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun get(key: String): String? = prefs.getString(key, null)?.let { runCatching { KeystoreCryptor.decrypt(it) }.getOrNull() }

    /** null or blank removes the value. */
    fun put(key: String, value: String?) {
        val edit = prefs.edit()
        if (value.isNullOrBlank()) edit.remove(key) else edit.putString(key, KeystoreCryptor.encrypt(value))
        edit.commit() // a rotated refresh token must not be lost
    }
}

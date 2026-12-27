package com.skydive.assistant.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.skydive.assistant.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Asks GitHub for the newest release number, at most once a day. Sends nothing about the user. */
object UpdateChecker {
    private const val REPO = "mathishagammanpila91-eng/skynomad-android"
    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    fun latest(): String? = runCatching {
        http.newCall(Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest").build()).execute().use {
            if (it.isSuccessful) JSONObject(it.body!!.string()).getString("tag_name").removePrefix("v") else null
        }
    }.getOrNull()

    fun isNewer(version: String, than: String = BuildConfig.VERSION_NAME): Boolean {
        fun parts(v: String) = v.split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        return parts(version).zip(parts(than)).firstOrNull { it.first != it.second }?.let { it.first > it.second } ?: false
    }

    fun page() = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$REPO/releases/latest"))

    /** Shows a notification once per new version. Call off the main thread. */
    fun daily(context: Context) {
        val prefs = context.getSharedPreferences("skynomad_updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("checked", 0L) < TimeUnit.HOURS.toMillis(24)) return
        val latest = latest() ?: return
        prefs.edit().putLong("checked", now).apply()
        if (isNewer(latest) && prefs.getString("told", "") != latest) {
            Reminders.notify(context, 4301, "Skynomad $latest is out", "Tap to open the download page.", page())
            prefs.edit().putString("told", latest).apply()
        }
    }
}

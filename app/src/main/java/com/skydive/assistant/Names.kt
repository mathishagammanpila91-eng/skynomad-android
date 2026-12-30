package com.skydive.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat

/** Contact names and app names, read when the app starts so a command doesn't wait for them. */
object Names {
    data class App(val label: String, val packageName: String)

    @Volatile private var contacts: List<String>? = null
    @Volatile private var apps: List<App>? = null

    fun load(context: Context) {
        val app = context.applicationContext
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { apps = null }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        Thread {
            runCatching { apps(app) }
            runCatching { contacts(app) }
        }.start()
    }

    private var watching = false

    /** Names of people with a phone number. Empty without permission; read again after any change. */
    fun contacts(context: Context): List<String> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            contacts = null
            return emptyList()
        }
        synchronized(this) {
            if (!watching) {
                context.applicationContext.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) { contacts = null }
                    })
                watching = true
            }
        }
        contacts?.let { return it }
        val out = LinkedHashSet<String>()
        context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) c.getString(0)?.let(out::add)
        }
        return out.toList().also { contacts = it }
    }

    /** Apps with an icon, with the names they are shown under. */
    fun apps(context: Context): List<App> = apps ?: run {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val found = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
        found.also { apps = it }
    }
}

package com.skydive.assistant.safety

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager

enum class AppRule(val label: String) { ALLOW("Always allow"), ASK("Ask every time"), BLOCK("Don't allow") }

/** The user's choice for each app. Apps nobody chose are asked about, except banks, wallets and password apps. */
class AppRules(private val context: Context) {
    data class Info(val packageName: String, val label: String, val kind: AppClassifier.Kind?, val rule: AppRule)

    private val prefs = context.getSharedPreferences("skynomad_apps_v1", Context.MODE_PRIVATE)
    private val pm = context.packageManager
    private val defaultCache = HashMap<String, Pair<AppClassifier.Kind?, String>>()

    /** The user has looked at the list of blocked apps. */
    var reviewed: Boolean
        get() = prefs.getBoolean(REVIEWED, false)
        set(value) = prefs.edit().putBoolean(REVIEWED, value).apply()

    private fun known(packageName: String): Pair<AppClassifier.Kind?, String> = synchronized(defaultCache) {
        defaultCache[packageName] ?: run {
            val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
            val label = info?.let { pm.getApplicationLabel(it).toString() } ?: packageName
            val category = if (info != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) info.category else -1
            val result = AppClassifier.classify(packageName, if (info == null) "" else label, category) to label
            if (info != null) defaultCache[packageName] = result
            result
        }
    }

    fun label(packageName: String): String = known(packageName).second

    fun rule(packageName: String): AppRule {
        if (packageName.isEmpty() || packageName == context.packageName) return AppRule.ALLOW
        prefs.getString(packageName, null)?.let { saved -> runCatching { AppRule.valueOf(saved) }.getOrNull()?.let { return it } }
        return if (known(packageName).first != null) AppRule.BLOCK else AppRule.ASK
    }

    fun set(packageName: String, rule: AppRule) = prefs.edit().putString(packageName, rule.name).apply()

    fun isBlocked(packageName: String) = rule(packageName) == AppRule.BLOCK

    private fun launchable(): List<String> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(main, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.distinct().filter { it != context.packageName }
    }

    /** Every app with an icon, blocked ones first. */
    fun installed(): List<Info> = launchable()
        .map { Info(it, label(it), known(it).first, rule(it)) }
        .sortedWith(compareBy({ it.rule != AppRule.BLOCK }, { it.label.lowercase() }))

    fun scopeApps(): List<TaskScope.App> = launchable().map { TaskScope.App(it, label(it)) }

    /** Names of blocked apps, so their icons are never pressed. */
    fun blockedLabels(): Set<String> = launchable().filter(::isBlocked).map { label(it).lowercase() }.toSet()

    private fun handler(intent: Intent): String = runCatching {
        @Suppress("DEPRECATION")
        pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it != "android" }.orEmpty()

    fun defaults(): TaskScope.Defaults {
        val installed = launchable().toSet()
        fun first(vararg names: String) = names.firstOrNull { it in installed }.orEmpty()
        return TaskScope.Defaults(
            whatsapp = first("com.whatsapp", "com.whatsapp.w4b"),
            sms = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull().orEmpty(),
            email = handler(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))).ifEmpty { first("com.google.android.gm") },
            dialer = runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull().orEmpty(),
            browser = handler(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))).ifEmpty { first("com.android.chrome") },
            settings = handler(Intent(Settings.ACTION_SETTINGS)).ifEmpty { "com.android.settings" },
            maps = handler(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=x"))),
            clock = handler(Intent(AlarmClock.ACTION_SHOW_ALARMS)),
            calendar = handler(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/0"))),
            youtube = first("com.google.android.youtube")
        )
    }

    /** Home screen, system panels, share sheet, file picker and keyboards: part of the phone, not an app to ask about. */
    fun isSystemScreen(packageName: String): Boolean {
        if (packageName.isEmpty() || packageName == context.packageName) return true
        if (packageName in SYSTEM) return true
        if (packageName == handler(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))) return true
        val keyboards = runCatching { context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.map { it.packageName } }.getOrNull()
        return keyboards?.contains(packageName) == true
    }

    /** Home screens and share sheets, where pressing an icon opens an app. */
    fun opensApps(packageName: String) =
        packageName == "android" || packageName == "com.android.systemui" || "intentresolver" in packageName ||
            packageName == handler(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    private companion object {
        const val REVIEWED = "__reviewed"
        val SYSTEM = setOf(
            "android", "com.android.systemui", "com.android.intentresolver", "com.google.android.intentresolver",
            "com.android.documentsui", "com.google.android.documentsui", "com.google.android.providers.media.module"
        )
    }
}

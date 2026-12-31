package com.skydive.assistant.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.safety.SensitiveText

/** Reads and answers notifications, only when the user asks. Nothing is stored. */
class NotificationReader : NotificationListenerService() {
    class Item(val packageName: String, val app: String, val title: String, val text: String, private val reply: Notification.Action?) {
        val canReply get() = reply != null

        fun reply(service: NotificationListenerService, answer: String) {
            val action = reply ?: return
            val results = Bundle()
            val inputs = action.remoteInputs
            inputs.filter { it.allowFreeFormInput }.forEach { results.putCharSequence(it.resultKey, answer) }
            val intent = Intent()
            RemoteInput.addResultsToIntent(inputs, intent, results)
            action.actionIntent.send(service, 0, intent)
        }
    }

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    /** From a "Don't allow" app, or a bank alert or one-time code from anywhere. */
    private fun isPrivate(sbn: StatusBarNotification): Boolean {
        if (SkydiveApp.instance.appRules.isBlocked(sbn.packageName)) return true
        val x = sbn.notification.extras
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = listOf(Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).mapNotNull { x.getCharSequence(it)?.toString() } +
            x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() }.orEmpty()
        return SensitiveText.looksSensitive("$title ${body.joinToString(" ")}", sender = title)
    }

    fun hasPrivate(): Boolean = runCatching { activeNotifications.orEmpty().any { it.packageName != packageName && isPrivate(it) } }.getOrDefault(true)

    /** Newest first; players, ongoing jobs and group headers are left out. */
    fun items(): List<Item> = activeNotifications.orEmpty()
        .filter { it.isClearable && it.packageName != packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 && !isPrivate(it) }
        .sortedByDescending { it.postTime }
        .mapNotNull(::item)

    private fun item(sbn: StatusBarNotification): Item? {
        val x = sbn.notification.extras
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (x.getCharSequence(Notification.EXTRA_TEXT) ?: x.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return null
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault("")
        return Item(sbn.packageName, app, title, text, sbn.notification.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true })
    }

    private var lastAnnounced = ""

    /** Reads a new message aloud, when switched on. Only ones that can be answered, and never on a locked phone. */
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = SkydiveApp.instance
        if (!app.settingsRepository.settings.value.announce || sbn.packageName == packageName) return
        if (!sbn.isClearable || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 || isPrivate(sbn)) return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        val item = item(sbn)?.takeIf { it.canReply && it.text.isNotEmpty() } ?: return
        val key = "${item.packageName}|${item.title}|${item.text}"
        if (key == lastAnnounced) return
        lastAnnounced = key
        app.agentEngine.announce(item.title, item.app, item.text)
    }

    companion object {
        @Volatile
        var instance: NotificationReader? = null
            private set
    }
}

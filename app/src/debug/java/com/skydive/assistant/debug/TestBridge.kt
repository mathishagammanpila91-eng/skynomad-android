package com.skydive.assistant.debug

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Base64
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.safety.AppRule
import com.skydive.assistant.service.NotificationReader
import com.skydive.assistant.service.SkydiveAccessibilityService
import com.skydive.assistant.service.TaskNotifier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Lets the emulator tests drive Skynomad. Debug builds only. */
class TestBridge : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = SkydiveApp.instance
        val arg = intent.getStringExtra("arg")?.let { String(Base64.decode(it, Base64.DEFAULT)) }.orEmpty()
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun task() = notifications.activeNotifications.firstOrNull { it.id == TaskNotifier.ID }?.notification
        when (intent.getStringExtra("cmd")) {
            "configure" -> app.settingsRepository.update {
                it.copy(provider = AiProvider.LOCAL_OLLAMA, baseUrl = arg, apiKey = "sk-test-emulator-123", modelName = "fake", speakReplies = false)
            }
            "prompt" -> app.agentEngine.submitPrompt(arg)
            "approve" -> app.agentEngine.approveSafetyPrompt()
            "deny" -> app.agentEngine.cancelSafetyPrompt()
            "resume" -> app.agentEngine.resumeAfterTakeover()
            "stop" -> app.agentEngine.stopCurrentTask(userInitiated = true)
            "press_stop" -> task()?.actions?.firstOrNull { it.title == "Stop" }?.actionIntent?.send()
            "rule" -> arg.split(' ').let { (pkg, rule) -> app.appRules.set(pkg, AppRule.valueOf(rule)) }
            "reject" -> SkydiveAccessibilityService.refuseForTest = if (arg == "on") ({ true }) else null
            "clear" -> app.sessionManager.clearActivities()
        }
        val state = app.sessionManager.state.value
        val a11y = SkydiveAccessibilityService.instance
        val note = task()
        val json = JSONObject()
            .put("status", state.status.name)
            .put("detail", state.statusDetail)
            .put("reply", state.latestReply)
            .put("prompt", state.pendingSafetyPrompt?.let { "${it.title} | ${it.reason} | ${it.actionSummary}" }.orEmpty())
            .put("log", JSONArray(state.activities.map { "${it.role}: ${it.text}" }))
            .put("connected", a11y != null)
            .put("front", a11y?.getActivePackageName().orEmpty())
            .put("apps", JSONArray(app.appRules.installed().map { "${it.packageName} ${it.rule}" }))
            .put("keyMatches", app.settingsRepository.settings.value.apiKey == "sk-test-emulator-123")
            .put("notification", note?.extras?.let { "${it.getCharSequence("android.title")} | ${it.getCharSequence("android.text")}" }.orEmpty())
            .put("promotable", // Android 16 method, newer than the SDK this compiles against.
                if (Build.VERSION.SDK_INT >= 36 && note != null) Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(note) as Boolean else false)
        if (intent.getStringExtra("cmd") == "look") {
            json.put("seen", JSONArray(a11y?.snapshotScreenNodes()?.map { it.label }.orEmpty()))
                .put("text", JSONArray(a11y?.readText().orEmpty()))
                .put("mayCapture", a11y?.mayCapture() == true)
                .put("notifications", JSONArray(NotificationReader.instance?.items()?.map { "${it.title} ${it.text}" }.orEmpty()))
        }
        File(context.filesDir, "test_state.json").writeText(json.toString())
    }
}

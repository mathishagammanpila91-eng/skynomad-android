package com.skydive.assistant.service

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.RemoteViews
import com.skydive.assistant.R
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.ui.MainActivity

/**
 * Opens the microphone and gets out of the way. Used by the widget, the Quick Settings tile and a
 * headset's voice button. It only starts listening: what is said next goes through every usual check.
 */
class TalkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java))
        } else {
            SkydiveOverlayService.start(this)
            val app = SkydiveApp.instance
            if (!app.voiceController.isConversationActive()) {
                app.voiceController.startConversation { app.agentEngine.submitPrompt(it, fromVoice = true) }
            }
        }
        finish()
    }

    companion object {
        fun pending(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

/** A one-button home screen widget. */
class TalkWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget_talk)
        views.setOnClickPendingIntent(R.id.talk, TalkActivity.pending(context))
        ids.forEach { manager.updateAppWidget(it, views) }
    }
}

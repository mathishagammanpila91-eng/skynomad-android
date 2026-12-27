package com.skydive.assistant.service

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.skydive.assistant.R
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.Reminder
import com.skydive.assistant.ui.MainActivity

/** Reminders as ordinary alarms and notifications, so they work while Skynomad is closed. */
object Reminders {
    const val CHANNEL = "skynomad_reminders"

    fun add(context: Context, text: String, at: Long): Reminder {
        val r = Reminder((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), at, text)
        SkydiveApp.instance.library.update { it.copy(reminders = (it.reminders + r).sortedBy { x -> x.at }) }
        schedule(context, r)
        return r
    }

    fun remove(context: Context, id: Int) {
        SkydiveApp.instance.library.update { it.copy(reminders = it.reminders.filterNot { r -> r.id == id }) }
        alarms(context).cancel(pending(context, id, ""))
    }

    /** After a restart, an update or a restored backup. Ones missed while the phone was off ring now. */
    fun scheduleAll(context: Context) = SkydiveApp.instance.library.data.value.reminders.forEach { schedule(context, it) }

    private fun schedule(context: Context, r: Reminder) {
        val alarms = alarms(context)
        val intent = pending(context, r.id, r.text)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, intent) // may be a few minutes late
        }
    }

    private fun alarms(context: Context) = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pending(context: Context, id: Int, text: String) = PendingIntent.getBroadcast(
        context, id,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra("id", id).putExtra("text", text),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun notify(context: Context, id: Int, title: String, text: String, open: Intent = Intent(context, MainActivity::class.java)) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders and updates", NotificationManager.IMPORTANCE_HIGH))
        mgr.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_tile_skydive)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
        )
    }

    const val ACTION_FIRE = "com.skydive.assistant.REMIND"
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Reminders.ACTION_FIRE) return Reminders.scheduleAll(context) // restart or update
        val text = intent.getStringExtra("text").orEmpty()
        val id = intent.getIntExtra("id", 0)
        SkydiveApp.instance.library.update { it.copy(reminders = it.reminders.filterNot { r -> r.id == id }) }
        Reminders.notify(context, id, "Reminder", text)
        if (SkydiveApp.instance.sessionManager.state.value.isOverlayActive) SkydiveApp.instance.voiceController.speak("Reminder: $text")
    }
}

package com.skydive.assistant.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.skydive.assistant.R
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SessionUiState
import com.skydive.assistant.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The running task in the notification shade and, where the phone supports Android's live updates,
 * as a chip at the top of the screen. The words are fixed ones: nothing from the screen or a
 * message ever appears here, so there is nothing private to show on the lock screen.
 */
class TaskNotifier(private val context: Context) {
    data class Progress(val title: String, val step: String, val chip: String, val needsYou: Boolean)

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun follow(scope: CoroutineScope, state: StateFlow<SessionUiState>) {
        scope.launch { state.map(::progressOf).distinctUntilChanged().collect(::show) }
    }

    private fun show(progress: Progress?) {
        if (progress == null) return manager.cancel(ID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Task progress", NotificationManager.IMPORTANCE_LOW))
        }
        manager.notify(ID, build(progress))
    }

    fun build(progress: Progress): Notification {
        val open = PendingIntent.getActivity(context, 10, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getBroadcast(context, 11, Intent(context, StopTaskReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile_skydive)
            .setContentTitle(progress.title)
            .setContentText(progress.step)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setProgress(0, 0, !progress.needsYou)
            .addAction(0, "Stop", stop)
        // Android 16's live update chip. Older phones ignore these and show an ordinary ongoing notification.
        builder.extras.putBoolean("android.requestPromotedOngoing", true)
        builder.extras.putString("android.shortCriticalText", progress.chip)
        return builder.build()
    }

    companion object {
        const val CHANNEL = "skynomad_task"
        const val ID = 4202

        /** What to show for the current state, or null when no task is running. */
        fun progressOf(s: SessionUiState): Progress? {
            val needsYou = s.status == AgentStatus.CONFIRMING || s.status == AgentStatus.PAUSED_BY_USER
            val working = s.status == AgentStatus.THINKING || s.status == AgentStatus.ACTING || s.status == AgentStatus.GUIDING
            if (!needsYou && !working) return null
            if (needsYou) return Progress("Needs you", "Open Skynomad or look at the screen.", "Needs you", true)
            val number = Regex("^Step (\\d+)").find(s.statusDetail)?.groupValues?.get(1)
            val doing = when {
                s.status == AgentStatus.THINKING -> "Thinking"
                s.status == AgentStatus.GUIDING -> "Showing you"
                s.statusDetail.startsWith("Typing") -> "Typing"
                s.statusDetail.startsWith("Scrolling") -> "Scrolling"
                s.statusDetail.startsWith("Opening") -> "Opening an app"
                s.statusDetail.startsWith("Searching") -> "Searching"
                s.statusDetail.startsWith("Sending") -> "Sending"
                s.statusDetail.startsWith("Reading") -> "Reading the screen"
                else -> "Working on the screen"
            }
            val step = if (s.stepsExecuted > 0) "$doing · ${s.stepsExecuted} done" else doing
            return Progress("Skynomad is working", if (number != null) "Step $number · $doing" else step, doing.substringBefore(' ').take(7), false)
        }
    }
}

/** The Stop button on the progress notification: ends the task at once, and leaves the floating bar open. */
class StopTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SkydiveApp.instance.agentEngine.stopCurrentTask(userInitiated = true)
    }
}

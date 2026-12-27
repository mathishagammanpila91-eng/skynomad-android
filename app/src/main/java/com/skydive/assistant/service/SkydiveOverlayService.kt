package com.skydive.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.skydive.assistant.R
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.ui.MainActivity

class SkydiveOverlayService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                SkydiveApp.instance.agentEngine.stopCurrentTask(userInitiated = true)
                SkydiveApp.instance.overlayController.detach()
                SkydiveApp.instance.screenCaptureManager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CLEAR -> {
                SkydiveApp.instance.sessionManager.clearAnnotations()
                return START_STICKY
            }
            ACTION_SET_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                @Suppress("DEPRECATION")
                val dataIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startAsForeground(includeMediaProjection = true)
                if (dataIntent != null) {
                    SkydiveApp.instance.screenCaptureManager.start(resultCode, dataIntent)
                }
                ensureOverlayAttached()
                return START_STICKY
            }
            else -> {
                startAsForeground(includeMediaProjection = SkydiveApp.instance.screenCaptureManager.isReady())
                ensureOverlayAttached()
                return START_STICKY
            }
        }
    }

    private fun ensureOverlayAttached() {
        val a11y = SkydiveAccessibilityService.instance
        if (a11y != null) {
            a11y.attachOverlayHere()
        } else if (Settings.canDrawOverlays(this)) {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            SkydiveApp.instance.overlayController.attach(wm, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            SkydiveApp.instance.sessionManager.log(
                "agent",
                "Grant 'Display over other apps' permission to show the Skynomad overlay and AI cursor."
            )
        }
    }

    private fun startAsForeground(includeMediaProjection: Boolean) {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else 0
            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (hasMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (includeMediaProjection) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            runCatching {
                if (type != 0) startForeground(NOTIFICATION_ID, notification, type)
                else startForeground(NOTIFICATION_ID, notification)
            }.onFailure {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SkydiveOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val clearIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, SkydiveOverlayService::class.java).apply { action = ACTION_CLEAR },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_skydive)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.action_clear), clearIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        SkydiveApp.instance.overlayController.detach()
    }

    companion object {
        const val CHANNEL_ID = "skydive_session_channel"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.skydive.assistant.START"
        const val ACTION_STOP = "com.skydive.assistant.STOP"
        const val ACTION_CLEAR = "com.skydive.assistant.CLEAR"
        const val ACTION_SET_PROJECTION = "com.skydive.assistant.SET_PROJECTION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun start(context: Context) {
            val intent = Intent(context, SkydiveOverlayService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, SkydiveOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun attachProjection(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, SkydiveOverlayService::class.java).apply {
                action = ACTION_SET_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

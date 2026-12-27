package com.skydive.assistant.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.skydive.assistant.service.SkydiveAccessibilityService

data class PermissionSnapshot(
    val overlayGranted: Boolean,
    val accessibilityGranted: Boolean,
    val micGranted: Boolean,
    val notificationGranted: Boolean,
    val writeSettingsGranted: Boolean = false,
    val notificationReadingGranted: Boolean = false,
    val filesGranted: Boolean = false,
    val dndGranted: Boolean = false,
    val contactsGranted: Boolean = false,
    val callsGranted: Boolean = false,
    val smsGranted: Boolean = false,
    val photosGranted: Boolean = false
)

object PermissionHelper {
    fun snapshot(context: Context): PermissionSnapshot {
        val overlay = Settings.canDrawOverlays(context)
        val a11y = SkydiveAccessibilityService.instance != null || isAccessibilityEnabledInSettings(context)
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        return PermissionSnapshot(
            overlay, a11y, mic, notif, Settings.System.canWrite(context),
            notificationReadingGranted = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
            filesGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else has(Manifest.permission.WRITE_EXTERNAL_STORAGE),
            dndGranted = (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted,
            contactsGranted = has(Manifest.permission.READ_CONTACTS),
            callsGranted = has(Manifest.permission.CALL_PHONE),
            smsGranted = has(Manifest.permission.SEND_SMS),
            photosGranted = has(photos)
        )
    }

    val photos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    /** Names of everything that is still off, as shown in the setup list. */
    fun missing(context: Context): List<String> = snapshot(context).let { s ->
        listOf(
            "Screen control" to s.accessibilityGranted, "Display over other apps" to s.overlayGranted, "Microphone" to s.micGranted,
            "Notifications" to s.notificationGranted, "Reading notifications" to s.notificationReadingGranted, "Contacts" to s.contactsGranted,
            "Phone calls" to s.callsGranted, "Texts" to s.smsGranted, "Photos" to s.photosGranted, "Files" to s.filesGranted,
            "Do Not Disturb" to s.dndGranted, "Brightness" to s.writeSettingsGranted
        ).filterNot { it.second }.map { it.first }
    }

    fun allFilesIntent(context: Context) = Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", Uri.parse("package:${context.packageName}"))

    private fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        val expected = "${context.packageName}/${SkydiveAccessibilityService::class.java.canonicalName}"
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun openOverlaySettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun openWriteSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

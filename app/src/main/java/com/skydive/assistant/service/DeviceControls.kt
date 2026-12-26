package com.skydive.assistant.service

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.LevelTarget
import kotlin.math.pow
import kotlin.math.roundToInt

/** Sets brightness and volumes directly, without touching the screen. */
class DeviceControls(private val context: Context) {
    data class Outcome(val ok: Boolean, val message: String, val openSettings: Intent? = null)

    fun apply(target: LevelTarget, change: LevelChange): Outcome =
        if (target == LevelTarget.BRIGHTNESS) setBrightness(change) else setVolume(target, change)

    private fun setBrightness(change: LevelChange): Outcome {
        if (!Settings.System.canWrite(context)) {
            return Outcome(
                false,
                "I need permission to change brightness. Turn on \"Modify system settings\" for Skynomad, then ask again.",
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        }
        val resolver = context.contentResolver
        val max = maxRawBrightness()
        val raw = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, max / 2)
        // ponytail: 2.2 approximates the slider's curve; tune GAMMA if a phone's slider disagrees.
        val current = ((raw.toFloat() / max).coerceIn(0f, 1f).pow(1 / GAMMA) * 100).roundToInt()
        // 5% floor: "zero" must not leave an unreadable screen.
        val next = CommandParser.nextLevel(current, 5, 100, change)
        // Automatic brightness would immediately undo the change.
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val ok = Settings.System.putInt(
            resolver, Settings.System.SCREEN_BRIGHTNESS,
            ((next / 100f).pow(GAMMA) * max).roundToInt().coerceIn(1, max)
        )
        return if (ok) Outcome(true, "Brightness is now $next percent.") else Outcome(false, "This phone didn't let me change the brightness.")
    }

    /** Most phones use 0..255, some makers use 0..2047 or more. */
    private fun maxRawBrightness(): Int = runCatching {
        val res = Resources.getSystem()
        res.getInteger(res.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android"))
    }.getOrNull()?.takeIf { it > 1 } ?: 255

    private fun setVolume(target: LevelTarget, change: LevelChange): Outcome {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = when (target) {
            LevelTarget.RINGTONE -> AudioManager.STREAM_RING
            LevelTarget.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
            LevelTarget.ALARM -> AudioManager.STREAM_ALARM
            LevelTarget.CALL -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = audio.getStreamMaxVolume(stream)
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audio.getStreamMinVolume(stream) else 0
        val next = CommandParser.nextLevel(audio.getStreamVolume(stream), min, max, change)
        val blockedByDnd = Outcome(
            false,
            "Android blocks that until you allow Do Not Disturb access for Skynomad. Turn it on, then ask again.",
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        )
        try {
            audio.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
        } catch (e: SecurityException) {
            return blockedByDnd
        }
        val actual = audio.getStreamVolume(stream)
        if (actual != next) {
            val policy = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            return if (!policy.isNotificationPolicyAccessGranted && stream != AudioManager.STREAM_MUSIC) blockedByDnd
            else Outcome(false, "This phone didn't let me change the ${target.label.lowercase()}.")
        }
        return Outcome(true, if (actual == 0) "${target.label} is off." else "${target.label} is now $actual of $max.")
    }

    private companion object {
        const val GAMMA = 2.2f
    }
}

package com.skydive.assistant.voice

import java.util.Locale

/** Speech is always heard as English; this only picks the accent. */
object Accent {
    val choices = listOf("American" to "en-US", "British" to "en-GB")

    fun tag(chosen: String, phone: Locale = Locale.getDefault()): String =
        choices.firstOrNull { it.second == chosen }?.second ?: when (phone.country) {
            // Sri Lankan English follows British spelling and is nearer to it.
            "GB", "LK", "IN" -> "en-GB"
            else -> "en-US"
        }
}

package com.skydive.assistant.voice

/** Speech is always heard as English; this only picks the accent. */
object Accent {
    val choices = listOf("American" to "en-US", "British" to "en-GB")

    /** British unless American was chosen. */
    fun tag(chosen: String): String = choices.firstOrNull { it.second == chosen }?.second ?: "en-GB"
}

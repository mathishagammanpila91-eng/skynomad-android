package com.skydive.assistant.voice

object VoiceMatch {
    private val madeUp = setOf("you", "thank you", "thanks for watching", "thank you for watching", "bye", "subtitles by the amara.org community")

    /** The first guess that mentions a contact or app on this phone, else the recognizer's own first guess. */
    fun best(guesses: List<String>, names: Collection<String>): String {
        val known = names.map { it.lowercase().trim() }.filter { it.length >= 3 }
        return guesses.firstOrNull { guess ->
            val said = " ${guess.lowercase()} "
            known.any { " $it " in said }
        }?.trim() ?: guesses.firstOrNull()?.trim().orEmpty()
    }

    /** Whisper writes sentences ("Tap 7.") and labels noise ("[Music]"): neither is wanted in a command. */
    fun tidy(text: String): String {
        val t = text.trim()
        if (t.matches(Regex("""^[\[(].*[\])]$"""))) return ""
        val words = t.trimEnd('.', '!', '?', ',', ' ')
        // Speech models make these up out of silence and noise.
        return if (words.lowercase() in madeUp) "" else words
    }
}

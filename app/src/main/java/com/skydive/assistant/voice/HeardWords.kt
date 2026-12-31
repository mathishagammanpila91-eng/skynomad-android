package com.skydive.assistant.voice

import android.content.SharedPreferences
import com.skydive.assistant.agent.CommandParser

/** Makes sense of words the recognizer got slightly wrong, without any AI. */
object HeardWords {
    fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** What can surround an app's name when all that was meant is "open it". */
    private val openers = setOf("open", "upon", "opn", "up", "a", "pen", "oh", "ok", "okay", "the", "my", "app", "please", "hey", "launch")
    private val questions = setOf("what", "whats", "when", "where", "who", "why", "how", "is", "are", "can", "do", "does", "yes", "no")

    private fun words(s: String) = norm(s).split(' ').filter { it.isNotEmpty() }

    /** "open X" when [said] is an app's name with nothing but a muddled "open" around it, else null. */
    fun openIntent(said: String, apps: List<String>): String? {
        val words = words(said)
        if (words.isEmpty() || words.size > 6) return null
        for (app in apps.sortedByDescending { it.length }) {
            val key = CommandParser.soundKey(app)
            if (key.length < 3) continue
            for (n in minOf(3, words.size) downTo 1) for (from in 0..words.size - n) {
                if (CommandParser.soundKey(words.subList(from, from + n).joinToString(" ")) != key) continue
                val rest = words.subList(0, from) + words.subList(from + n, words.size)
                if (rest.all { it in openers } && rest != listOf("open")) return "open $app"
            }
        }
        return null
    }

    /** The app a short, unclear sentence sounds like it names, to be asked about, or null. */
    fun guess(said: String, apps: List<String>): String? {
        val words = words(said)
        if (words.isEmpty() || words.size > 4 || words.first() in questions || CommandParser.looksLikeCommand(said)) return null
        var best: Pair<Float, String>? = null
        for (app in apps) {
            val key = CommandParser.soundKey(app)
            if (key.length < 4) continue
            for (n in 1..minOf(2, words.size)) for (from in 0..words.size - n) {
                val score = CommandParser.likeness(CommandParser.soundKey(words.subList(from, from + n).joinToString(" ")), key)
                if (score >= 0.65f && score > (best?.first ?: 0f)) best = score to app
            }
        }
        return best?.second
    }

    /** What the user taught: "when you hear this, I meant that". Stays on the phone. */
    class Memory(private val prefs: SharedPreferences) {
        val size get() = prefs.all.size

        fun apply(said: String): String = prefs.getString(norm(said), null) ?: said

        /** False when there is nothing safe to learn from this mishearing. */
        fun learn(heard: String, meant: String, apps: List<String>): Boolean {
            val h = norm(heard)
            val m = " ${norm(meant)} "
            if (h.length < 4 || " $h " == m) return false
            if (CommandParser.yesNo(h) != null || CommandParser.isStop(h) || CommandParser.isResume(h)) return false
            // "Open Spotify" must never be turned into something else.
            if (apps.any { val a = norm(it); a.length >= 3 && " $a " in " $h " && " $a " !in m }) return false
            prefs.edit().putString(h, meant.trim()).apply()
            return true
        }

        fun forget() = prefs.edit().clear().apply()
    }
}

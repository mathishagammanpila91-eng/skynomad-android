package com.skydive.assistant.agent

import com.skydive.assistant.data.Lesson

/** What got a task done after something failed, kept for the next time a similar one is asked. */
object Lessons {
    private const val KEEP = 50

    /** The steps that worked after the last thing that didn't, or null when there is nothing to learn. */
    fun worked(history: List<String>): String? {
        val lastFailure = history.indexOfLast { it.startsWith("FAILED") || it.startsWith("->") && "NOT" in it || it.startsWith("This was already") }
        if (lastFailure < 0) return null
        // Typed text is left out: it can be a message or something private.
        return history.drop(lastFailure + 1)
            .filter { it.startsWith("Tapped ") || it.startsWith("Opened ") || it.startsWith("Navigated: ") }
            .takeLast(6)
            .joinToString(", then ") { it.replace('\n', ' ').take(60) }
            .ifEmpty { null }
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length > 2 }.toSet()

    // ponytail: word overlap, so "turn on wifi" and "turn off wifi" count as alike; the steps are only a hint.
    private fun alike(a: Set<String>, b: Set<String>) = a.isNotEmpty() && a.intersect(b).size * 3 >= a.union(b).size * 2

    fun add(all: List<Lesson>, goal: String, steps: String): List<Lesson> =
        (listOf(Lesson(goal, steps)) + all.filterNot { words(it.goal) == words(goal) }).take(KEEP)

    fun find(all: List<Lesson>, goal: String): String? = words(goal).let { asked -> all.firstOrNull { alike(words(it.goal), asked) }?.steps }
}

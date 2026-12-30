package com.skydive.assistant.agent

/** Keeps answers to quick look-ups, such as the weather, for a few minutes. In memory only. */
class RecentAnswers(private val now: () -> Long = System::currentTimeMillis) {
    private val answers = HashMap<String, Pair<Long, String>>()

    fun get(phrase: String): String? = answers[phrase]?.takeIf { now() - it.first < KEEP_MS }?.second

    fun put(phrase: String, answer: String) {
        if (isLookUp(phrase)) answers[phrase] = now() to answer
    }

    companion object {
        const val KEEP_MS = 5 * 60_000L
        private val QUESTION = Regex("^(what|whats|what's|how|will|is|check|tell me)\\b")
        private val TOPIC = Regex("\\b(weather|forecast|temperature|rain|news|headlines|score|exchange rate|traffic)\\b")
        // These point at something on screen or in the conversation, so the answer isn't the same next time.
        private val MOVING = Regex("\\b(that|this|these|them|there|here|again|screen|my|message|email)\\b")

        fun isLookUp(phrase: String) = QUESTION.containsMatchIn(phrase) && TOPIC.containsMatchIn(phrase) && !MOVING.containsMatchIn(phrase)
    }
}

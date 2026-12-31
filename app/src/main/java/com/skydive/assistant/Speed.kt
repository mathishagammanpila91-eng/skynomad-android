package com.skydive.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How long each step of the last commands took. In memory only. */
object Speed {
    /** [hearMs] is from the end of speech to the words, or null when typed. [aiMs] is waiting for the AI. */
    data class Timing(val command: String, val hearMs: Long?, val engine: String, val aiMs: Long, val actMs: Long) {
        val totalMs get() = (hearMs ?: 0) + aiMs + actMs
    }

    private val flow = MutableStateFlow(emptyList<Timing>())
    val state: StateFlow<List<Timing>> = flow

    private var heard: Pair<Long, String>? = null
    private var heardAt = 0L
    private var ai = 0L

    @Synchronized
    fun heard(ms: Long, engine: String, now: Long = System.currentTimeMillis()) {
        heard = ms to engine
        heardAt = now
    }

    @Synchronized
    fun thought(ms: Long) { ai += ms }

    /** A command has ended after [ms] in all, waiting for the user left out. */
    @Synchronized
    fun finish(command: String, ms: Long, now: Long = System.currentTimeMillis()) {
        // Words heard long before this command belong to something else.
        val words = heard?.takeIf { now - heardAt <= ms + 5_000L }
        flow.value = (listOf(Timing(command.take(80), words?.first, words?.second.orEmpty(), ai.coerceAtMost(ms), (ms - ai).coerceAtLeast(0))) + flow.value).take(30)
        heard = null
        ai = 0
    }
}

package com.skydive.assistant

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Gives a loaded model's memory back once nothing has used it for a while. It loads again when needed. */
class IdleRelease(private val after: Long = 5 * 60_000L, private val release: () -> Unit) {
    private var due: ScheduledFuture<*>? = null

    /** Call each time the model is used. */
    @Synchronized
    fun used() {
        due?.cancel(false)
        due = timer.schedule({ runCatching(release) }, after, TimeUnit.MILLISECONDS)
    }

    private companion object {
        val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "idle-release").apply { isDaemon = true } }
    }
}

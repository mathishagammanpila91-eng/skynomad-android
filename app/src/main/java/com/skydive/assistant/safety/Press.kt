package com.skydive.assistant.safety

/**
 * Presses once, and a second time only when [mayRetry] says repeating is harmless.
 * Returns false when the press never landed: the caller must report that, not "Done".
 */
suspend fun pressChecked(attempt: suspend () -> Boolean, mayRetry: suspend () -> Boolean): Boolean =
    attempt() || (mayRetry() && attempt())

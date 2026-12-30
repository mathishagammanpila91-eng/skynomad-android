package com.skydive.assistant

import android.content.Context
import com.skydive.assistant.data.Library
import java.io.File

/** Once a week: old history and leftover temporary files go. Daily usage totals stay. */
object Housekeeping {
    private const val DAY = 24 * 60 * 60_000L

    fun weekly(context: Context, library: Library, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences("skynomad_housekeeping", Context.MODE_PRIVATE)
        if (now - prefs.getLong("last", 0L) < 7 * DAY) return
        library.update { it.copy(history = it.history.filter { item -> now - item.at < 30 * DAY }) }
        Usage.dropCommandsBefore(now - 30 * DAY)
        removeOld(File(context.cacheDir, "voice"), now - 7 * DAY) { true }
        // Only downloads that stopped part way, and only once nothing can still be writing them.
        for (folder in listOf(context.filesDir, File(context.filesDir, "whisper"), File(context.filesDir, "speaker"))) {
            removeOld(folder, now - DAY) { it.name.endsWith(".tmp") }
        }
        prefs.edit().putLong("last", now).apply()
    }

    fun removeOld(folder: File, before: Long, which: (File) -> Boolean) {
        folder.listFiles().orEmpty().filter { it.isFile && which(it) && it.lastModified() < before }.forEach { it.delete() }
    }
}

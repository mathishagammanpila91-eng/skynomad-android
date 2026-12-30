package com.skydive.assistant.agent

import kotlinx.coroutines.runBlocking
import com.skydive.assistant.IdleRelease
import android.content.Context
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** A small Gemma model that runs on the phone, from a .litertlm file the user picks in Settings. */
class LocalModel(private val context: Context) {
    private val file = File(context.filesDir, "local-model.litertlm")
    private val lock = Mutex()
    private var engine: Engine? = null
    private val idle = IdleRelease { runBlocking { lock.withLock { close() } } }

    fun available(): Boolean = file.exists()

    fun sizeMb(): Long = file.length() / 1_000_000

    /** Null when there is no model or it could not answer: the caller then moves on to the online AI. */
    suspend fun ask(prompt: String): String? = withContext(Dispatchers.Default) {
        if (!available()) return@withContext null
        lock.withLock {
            runCatching {
                val loaded = engine ?: Engine(EngineConfig(modelPath = file.path, backend = Backend.CPU(), cacheDir = context.cacheDir.path))
                    .also { it.initialize(); engine = it }
                loaded.createConversation().use { it.sendMessage(prompt).toString() }.also { idle.used() }
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }

    /** Copies the picked file into the app. Returns false and keeps the old model when it isn't usable. */
    suspend fun import(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val temp = File(context.filesDir, "local-model.tmp")
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }
            // Every .litertlm file starts with this word.
            temp.inputStream().use { s -> ByteArray(8).also { s.read(it) }.decodeToString() == "LITERTLM" }
        }.getOrDefault(false)
        lock.withLock {
            if (!copied) temp.delete() else {
                close()
                temp.renameTo(file)
            }
        }
        copied
    }

    suspend fun remove() = lock.withLock {
        close()
        file.delete()
        Unit
    }

    private fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}

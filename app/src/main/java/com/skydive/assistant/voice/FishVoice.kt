package com.skydive.assistant.voice

import com.skydive.assistant.Usage
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import com.skydive.assistant.Net
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speaks with Fish Audio's free model through OpenRouter, playing the sound while it is still
 * arriving. One queue, so sentences never talk over each other. Short replies are kept on the
 * phone and replayed. Any failure hands the sentence to the phone's own voice.
 */
class FishVoice(private val context: Context, private val phone: (text: String, stillWanted: () -> Boolean) -> Unit) {
    @Volatile var url = URL
    /** How the last sentence was spoken, for tests: "fish", "saved" or "phone". */
    @Volatile var last = ""

    private val http = Net.base.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        // The key must not follow a redirect anywhere else.
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
    private val worker = Executors.newSingleThreadExecutor()
    private val downloads = Executors.newFixedThreadPool(2)
    private val queued = AtomicInteger()

    @Volatile private var turn = 0
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var finished: CountDownLatch? = null
    private val restingUntil = java.util.concurrent.ConcurrentHashMap<Voice, Long>()

    private fun rested(voice: Voice) = System.currentTimeMillis() >= (restingUntil[voice] ?: 0L)

    val busy get() = queued.get() > 0

    /** The free online voices, in the order they are tried. */
    enum class Voice(val model: String, val speaker: String? = null) {
        FISH("fish-audio/s3-pro:free"),
        HEYGEN("heygen/heygen-voice-1-turbo:free", "nadine")
    }

    /** A sentence on its way: from the saved copy, or downloading already. */
    private class Clip(val voice: Voice, val key: String, val saved: File, val sound: Arriving?, val call: Call?)

    private val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())
    private val media by lazy { MediaPlayer() }

    /** [key] null means this sentence must stay on the phone. [done] runs when the queue is empty. */
    fun say(text: String, key: String?, done: () -> Unit) {
        val mine = turn
        queued.incrementAndGet()
        // Asked for now, so a second sentence downloads while the first is playing.
        val clip = key?.let { fetch(text, it, mine) }
        worker.execute {
            if (mine != turn) return@execute
            runCatching { speakOne(text, clip, mine) }
            if (mine == turn && queued.decrementAndGet() == 0) done()
        }
    }

    fun cancel() {
        turn++
        queued.set(0)
        synchronized(calls) { calls.forEach { it.cancel() }; calls.clear() }
        finished?.countDown()
        runCatching { player?.stop() }
    }

    /** A saved copy, or a fresh download from the first voice that hasn't just failed. */
    private fun fetch(text: String, key: String, mine: Int, after: Voice? = null): Clip? {
        val voices = Voice.entries.filter { after == null || it.ordinal > after.ordinal }
        for (voice in voices) {
            val saved = File(context.cacheDir, "voice/${hash(voice.model + text)}.mp3")
            if (saved.isFile) return Clip(voice, key, saved, null, null)
            if (rested(voice)) return download(voice, saved, text, key, mine)
        }
        return null
    }

    private fun download(voice: Voice, saved: File, text: String, key: String, mine: Int): Clip {
        val json = JSONObject().put("model", voice.model).put("input", text).put("response_format", "mp3")
        voice.speaker?.let { json.put("voice", it) }
        // Speech doesn't need more than this.
        if (voice == Voice.FISH) json.put("provider", JSONObject().put("options", JSONObject().put("fish-audio", JSONObject().put("mp3_bitrate", 64))))
        val body = json.toString()
        val call = http.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer ${key.trim()}")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
        )
        calls.add(call)
        Usage.spoke()
        val sound = Arriving()
        downloads.execute {
            runCatching {
                call.execute().use { response ->
                    check(response.isSuccessful && response.body!!.contentType()?.type == "audio")
                    val source = response.body!!.byteStream()
                    val chunk = ByteArray(8192)
                    while (mine == turn) {
                        val n = source.read(chunk)
                        if (n < 0) break
                        sound.add(chunk, n)
                    }
                }
                if (mine == turn && worthKeeping(text)) keep(saved, sound.all())
                sound.end()
            }.onFailure { sound.fail() }
            calls.remove(call)
        }
        return Clip(voice, key, saved, sound, call)
    }

    private fun speakOne(text: String, first: Clip?, mine: Int) {
        var clip = first
        while (clip != null && mine == turn) {
            val sound = clip.sound
            val saved = clip.saved
            val spoken = if (sound == null) play({ it.setDataSource(saved.path) }, text, mine)
                else sound.waitForStart(START_MS) && play({ it.setDataSource(sound) }, text, mine)
            if (spoken) {
                last = if (sound == null) "saved" else clip.voice.name.lowercase()
                return
            }
            clip.call?.cancel()
            if (mine != turn) return
            // Offline or out of free requests: leave it alone for a while, and try the next voice.
            if (sound != null) restingUntil[clip.voice] = System.currentTimeMillis() + REST_MS else saved.delete()
            clip = fetch(text, clip.key, mine, after = clip.voice)
        }
        // Nothing arrived at all: the phone's voice says it instead.
        if (mine != turn) return
        last = "phone"
        phone(text) { mine == turn }
    }

    private fun play(source: (MediaPlayer) -> Unit, text: String, mine: Int): Boolean {
        val latch = CountDownLatch(1)
        finished = latch
        val p = media
        player = p
        return try {
            p.reset()
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setOnCompletionListener { latch.countDown() }
            p.setOnErrorListener { _, _, _ -> latch.countDown(); true }
            source(p)
            p.prepare()
            if (mine != turn) return true
            p.start()
            latch.await(5_000L + text.length * 120L, TimeUnit.MILLISECONDS)
            true
        } catch (_: Exception) {
            false
        } finally {
            player = null
            runCatching { p.reset() }
        }
    }

    private fun keep(file: File, bytes: ByteArray) {
        val folder = file.parentFile!!.apply { mkdirs() }
        folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(KEPT - 1).forEach { it.delete() }
        file.writeBytes(bytes)
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The sound so far; reading waits for more. */
    private class Arriving : MediaDataSource() {
        private val bytes = ByteArrayOutputStream()
        private var copy = ByteArray(0)
        private var done = false
        private var failed = false

        @Synchronized fun add(chunk: ByteArray, n: Int) { bytes.write(chunk, 0, n); (this as Object).notifyAll() }
        @Synchronized fun end() { done = true; (this as Object).notifyAll() }
        @Synchronized fun fail() { failed = true; done = true; (this as Object).notifyAll() }
        @Synchronized fun all(): ByteArray = bytes.toByteArray()

        @Synchronized fun waitForStart(limit: Long): Boolean {
            val end = System.currentTimeMillis() + limit
            while (bytes.size() == 0 && !done && System.currentTimeMillis() < end) (this as Object).wait(100)
            return bytes.size() > 0 && !(failed && bytes.size() < 1024)
        }

        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            while (position >= bytes.size() && !done) (this as Object).wait(200)
            if (position >= bytes.size()) return -1
            if (copy.size < position + size && copy.size < bytes.size()) copy = bytes.toByteArray()
            val n = minOf(size.toLong(), copy.size - position).toInt()
            System.arraycopy(copy, position.toInt(), buffer, offset, n)
            return n
        }

        @Synchronized override fun getSize(): Long = if (done) bytes.size().toLong() else -1L
        override fun close() {}
    }

    companion object {
        const val URL = "https://openrouter.ai/api/v1/audio/speech"
        private const val REST_MS = 120_000L
        /** No sound by now: the phone's voice says it instead. */
        private const val START_MS = 4_000L
        private const val KEPT = 40

        private val longNumber = Regex("\\d[\\d -]{2,}\\d")

        /** Codes, card and phone numbers are never sent away to be read out. */
        fun maySend(text: String) = text.length <= 1500 && !longNumber.containsMatchIn(text)

        /** Short, number-free replies come round again ("Done.", "Calling Amma."). */
        fun worthKeeping(text: String) = text.length <= 60 && text.none { it.isDigit() }
    }
}

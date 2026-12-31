package com.skydive.assistant.voice

import java.util.Base64
import java.nio.ByteOrder
import java.nio.ByteBuffer
import org.json.JSONArray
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
    @Volatile var googleUrl = Google.SPEAK
    /** How the last sentence was spoken, for tests: "fish", "saved" or "phone". */
    @Volatile var last = ""

    private val http = Net.base.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        // The key must not follow a redirect anywhere else.
        .followRedirects(false)
        // Retries stay on: a connection kept from last time may have been closed, and that must not change the voice.
        .build()
    private val worker = Executors.newSingleThreadExecutor()
    private val downloads = Executors.newFixedThreadPool(2)
    private val queued = AtomicInteger()

    @Volatile private var turn = 0
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var finished: CountDownLatch? = null
    private val restingUntil = java.util.concurrent.ConcurrentHashMap<Voice, Long>()

    private fun rested(voice: Voice) = System.currentTimeMillis() >= (restingUntil[voice] ?: 0L) && !(voice == Voice.FISH && refusesReference)

    val busy get() = queued.get() > 0

    /** The free online voices, in the order they are tried. */
    enum class Voice(val model: String, val speaker: String? = null, val format: String = "mp3") {
        AZURE("azure", "en-US-JennyNeural"),
        GOOGLE("google", Google.VOICE),
        FISH("fish-audio/s3-pro:free"),
        HEYGEN("heygen/heygen-voice-1-turbo:free", "nadine", "pcm")
    }

    /** Where a sentence may be sent: which voices, in order, with which key. */
    class Route(val voices: List<Voice>, val key: String, val region: String = "")

    /** A sentence on its way: from the saved copy, or downloading already. */
    private class Clip(val voice: Voice, val route: Route, val saved: File, val sound: Arriving?)

    private val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())
    private val media by lazy { MediaPlayer() }

    /** [route] null means this sentence must stay on the phone. [done] runs when the queue is empty. */
    fun say(text: String, route: Route?, done: () -> Unit) {
        val mine = turn
        queued.incrementAndGet()
        // Asked for now, so a second sentence downloads while the first is playing.
        val clip = route?.let { fetch(text, it, mine) }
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
    private fun fetch(text: String, route: Route, mine: Int, after: Voice? = null): Clip? {
        for (voice in route.voices.drop(if (after == null) 0 else route.voices.indexOf(after) + 1)) {
            val saved = savedCopy(voice, text)
            if (saved.isFile && (voice != Voice.FISH || reference.isFile)) return Clip(voice, route, saved, null)
            if (rested(voice)) return download(voice, saved, text, route, mine)
        }
        return null
    }

    private fun azure(text: String, route: Route): Call {
        val call = http.newCall(
            Request.Builder().url(Azure.speechUrl(Azure.region(route.region)!!))
                .header("Ocp-Apim-Subscription-Key", route.key.trim())
                .header("X-Microsoft-OutputFormat", "audio-24khz-48kbitrate-mono-mp3")
                .header("User-Agent", "Skynomad")
                .post(Azure.ssml(text).toRequestBody("application/ssml+xml".toMediaType()))
                .build()
        )
        calls.add(call)
        return call
    }

    private fun google(text: String, key: String): Call {
        val call = http.newCall(
            Request.Builder().url(googleUrl)
                .header("X-Goog-Api-Key", key.trim())
                .post(Google.speechBody(text).toString().toRequestBody("application/json".toMediaType()))
                .build()
        )
        calls.add(call)
        return call
    }

    private fun speech(voice: Voice, text: String, key: String): Call {
        val json = JSONObject().put("model", voice.model).put("input", text).put("response_format", voice.format)
        // Fish picks a new voice for every request unless it is given one to copy.
        if (voice == Voice.FISH) json.put("input_references", JSONArray()
            .put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject()
                .put("data", "data:audio/wav;base64," + Base64.getEncoder().encodeToString(reference.readBytes()))))
            .put(JSONObject().put("type", "text").put("text", SAMPLE)))
        voice.speaker?.let { json.put("voice", it) }
        // Speech doesn't need more than this.
        if (voice == Voice.FISH) json.put("provider", JSONObject().put("options", JSONObject().put("fish-audio", JSONObject().put("mp3_bitrate", 64))))
        val call = http.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer ${key.trim()}")
                .post(json.toString().toRequestBody("application/json".toMediaType()))
                .build()
        )
        calls.add(call)
        Usage.spoke()
        return call
    }

    /** One sentence in HeyGen's woman's voice, made once, for Fish to copy from then on. */
    @Synchronized
    private fun sample(key: String) {
        if (reference.isFile) return
        val call = speech(Voice.HEYGEN, SAMPLE, key)
        try {
            call.execute().use { response ->
                check(response.isSuccessful && response.body!!.contentType()?.type == "audio")
                reference.writeBytes(wav(response.body!!.bytes()))
            }
        } finally {
            calls.remove(call)
        }
        File(context.filesDir, "voice_to_copy.mp3").delete()
        File(context.filesDir, "voice_to_copy.txt").delete()
    }

    private fun download(voice: Voice, saved: File, text: String, route: Route, mine: Int): Clip {
        val sound = Arriving()
        downloads.execute {
            var call: Call? = null
            runCatching {
                if (voice == Voice.FISH) sample(route.key)
                check(mine == turn)
                call = when (voice) {
                    Voice.AZURE -> azure(text, route)
                    Voice.GOOGLE -> google(text, route.key)
                    else -> speech(voice, text, route.key)
                }
                call!!.execute().use { response ->
                    // Google wraps the sound in JSON.
                    if (voice == Voice.GOOGLE) {
                        check(response.isSuccessful)
                        Google.audio(JSONObject(response.body!!.string())).let { sound.add(it, it.size) }
                        return@use
                    }
                    // It won't copy the voice after all: its own would be a random one, so it isn't used.
                    if (voice == Voice.FISH && response.code == 400) refusesReference = true
                    check(response.isSuccessful && response.body!!.contentType()?.type == "audio")
                    val source = response.body!!.byteStream()
                    val chunk = ByteArray(8192)
                    val raw = if (voice.format == "pcm") ByteArrayOutputStream() else null
                    while (mine == turn) {
                        val n = source.read(chunk)
                        if (n < 0) break
                        if (raw != null) raw.write(chunk, 0, n) else sound.add(chunk, n)
                    }
                    // Bare samples can't be played until they are labelled, so these wait for the whole clip.
                    if (raw != null && mine == turn) wav(raw.toByteArray()).let { sound.add(it, it.size) }
                }
                if (mine == turn) {
                    if (worthKeeping(text)) keep(savedCopy(voice, text), sound.all())
                }
                sound.end()
            }.onFailure {
                android.util.Log.w("FishVoice", "${voice.name} download failed: $it")
                sound.fail()
            }
            call?.let { calls.remove(it) }
        }
        return Clip(voice, route, saved, sound)
    }

    private val reference get() = File(context.filesDir, "female_voice.wav")
    @Volatile private var refusesReference = false

    private fun savedCopy(voice: Voice, text: String): File {
        val who = if (voice == Voice.FISH && reference.isFile) reference.length().toString() else voice.speaker.orEmpty()
        return File(context.cacheDir, "voice/${hash(voice.model + who + text)}.mp3")
    }

    private fun speakOne(text: String, first: Clip?, mine: Int) {
        var clip = first
        while (clip != null && mine == turn) {
            val sound = clip.sound
            val saved = clip.saved
            val spoken = if (sound == null) play({ it.setDataSource(saved.path) }, text, mine)
                else sound.waitForStart(if (clip.voice.format == "pcm") START_MS * 2 else START_MS) && play({ it.setDataSource(sound) }, text, mine)
            if (spoken) {
                last = if (sound == null) "saved" else clip.voice.name.lowercase()
                return
            }
            if (mine != turn) return
            // Offline or out of free requests: leave it alone for a while, and try the next voice.
            if (sound != null) restingUntil[clip.voice] = System.currentTimeMillis() + REST_MS else saved.delete()
            clip = fetch(text, clip.route, mine, after = clip.voice)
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
        } catch (e: Exception) {
            android.util.Log.w("FishVoice", "could not play: $e")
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
        const val SAMPLE = "Hello, I am Skynomad. Tell me what you would like me to do on your phone."
        private const val REST_MS = 120_000L
        /** No sound by now: the phone's voice says it instead. */
        private const val START_MS = 4_000L
        private const val KEPT = 40

        private val longNumber = Regex("\\d[\\d -]{2,}\\d")

        /** HeyGen sends 44.1 kHz, one channel, 16 bits, with nothing to say so. */
        fun wav(samples: ByteArray, rate: Int = 44_100): ByteArray =
            ByteBuffer.allocate(44 + samples.size).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + samples.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(samples.size).put(samples).array()

        /** Codes, card and phone numbers are never sent away to be read out. */
        fun maySend(text: String) = text.length <= 1500 && !longNumber.containsMatchIn(text)

        /** Short, number-free replies come round again ("Done.", "Calling Amma."). */
        fun worthKeeping(text: String) = text.length <= 60 && text.none { it.isDigit() }
    }
}

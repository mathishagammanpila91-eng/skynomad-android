package com.skydive.assistant.voice

import com.skydive.assistant.IdleRelease
import com.skydive.assistant.agent.CommandParser
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import kotlin.math.sqrt

/** Speech recognition with Whisper small, on the phone. The model is downloaded once from Settings. */
class WhisperEar(context: Context) {
    private val dir = File(context.filesDir, "whisper")

    // Exact sizes, so a half-finished download is never used.
    private val files = mapOf(
        "small-encoder.int8.onnx" to 112_442_483L,
        "small-decoder.int8.onnx" to 262_226_114L,
        "small-tokens.txt" to 816_730L
    )
    private var recognizer: OfflineRecognizer? = null
    private var recognizerLanguage = ""
    private val idle = IdleRelease { synchronized(this) { recognizer?.release(); recognizer = null } }

    /** Raised by [stop]: a listener from an earlier turn then drops out without answering. */
    @Volatile private var turn = 0

    fun ready(): Boolean = files.all { (name, size) -> File(dir, name).length() == size }

    suspend fun download(progress: (Int) -> Unit): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            val total = files.values.sum()
            var done = 0L
            var shown = -1
            val http = OkHttpClient()
            for ((name, size) in files) {
                val target = File(dir, name)
                if (target.length() == size) { done += size; continue }
                val temp = File(dir, "$name.tmp")
                val url = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/$name"
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    resp.body!!.byteStream().use { input ->
                        temp.outputStream().use { out ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                val percent = (done * 100 / total).toInt()
                                if (percent != shown) { shown = percent; progress(percent) }
                            }
                        }
                    }
                }
                check(temp.length() == size && temp.renameTo(target)) { "Incomplete download" }
            }
        }.isSuccess && ready()
    }

    fun remove() {
        stop()
        synchronized(this) {
            recognizer?.release()
            recognizer = null
        }
        dir.deleteRecursively()
    }

    fun stop() { turn++ }

    /**
     * Records one phrase on its own thread and writes it out. [onText] gets "" when nothing was said
     * and null when Whisper itself failed. Nothing is called after [stop].
     */
    @SuppressLint("MissingPermission")
    fun listen(
        language: String,
        onSpeech: () -> Unit,
        onLevel: (Float) -> Unit,
        onThinking: () -> Unit,
        online: ((FloatArray) -> String?)? = null,
        /** When set, speech it rejects is never sent anywhere, and only "stop" is taken from it. */
        isUser: ((FloatArray) -> Boolean)? = null,
        onRejected: () -> Unit = {},
        /** A short answer such as "yes" is expected, maybe straight away. */
        answering: Boolean = false,
        onText: (String?) -> Unit
    ) {
        val mine = ++turn
        Thread {
            val result = runCatching {
                val samples = record(mine, onSpeech, onLevel, answering)
                if (mine != turn) return@Thread
                if (samples.isEmpty()) "" else {
                    onThinking()
                    if (isUser != null && !isUser(samples)) {
                        // Anyone may stop a task.
                        val said = if (ready()) transcribe(samples, language) else null
                        if (said == null || !CommandParser.isStop(said)) {
                            if (mine == turn) onRejected()
                            return@Thread
                        }
                        return@runCatching said
                    }
                    // Online first when asked for; the phone's Whisper is the fallback.
                    online?.invoke(samples) ?: if (ready()) transcribe(samples, language) else return@runCatching null
                }
            }.getOrNull()
            if (mine == turn) onText(result)
        }.start()
    }

    // ponytail: loudness decides where speech starts and ends; use a voice-activity model if noisy rooms defeat it.
    @SuppressLint("MissingPermission")
    private fun record(mine: Int, onSpeech: () -> Unit, onLevel: (Float) -> Unit, answering: Boolean): FloatArray {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            mic.startRecording()
            val chunk = ShortArray(RATE / 10)
            val kept = ArrayList<ShortArray>()
            var floor = Float.MAX_VALUE
            var speaking = false
            var quiet = 0
            var count = 0
            while (mine == turn && count < 200) { // 20 seconds at most
                val n = mic.read(chunk, 0, chunk.size)
                check(n > 0)
                count++
                val level = sqrt(chunk.take(n).sumOf { it.toDouble() * it } / n).toFloat()
                floor = quietLevel(floor, level, answering)
                val loud = level > maxOf(floor * 3f, 500f)
                onLevel((level / 4000f).coerceIn(0f, 1f))
                kept.add(chunk.copyOf(n))
                if (loud) {
                    if (!speaking) { speaking = true; onSpeech() }
                    quiet = 0
                } else if (speaking) {
                    if (++quiet >= 9) break
                } else {
                    if (kept.size > 4) kept.removeAt(0) // a little lead-in so the first sound isn't cut
                    if (count >= 80) break
                }
            }
            if (!speaking) return FloatArray(0)
            val out = FloatArray(kept.sumOf { it.size })
            var i = 0
            for (part in kept) for (s in part) out[i++] = s / 32768f
            return out
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
    }

    private fun transcribe(samples: FloatArray, language: String): String = synchronized(this) {
        idle.used()
        if (recognizer == null || recognizerLanguage != language) {
            recognizer?.release()
            recognizer = null
            val whisper = OfflineWhisperModelConfig(
                encoder = File(dir, "small-encoder.int8.onnx").path,
                decoder = File(dir, "small-decoder.int8.onnx").path,
                language = language,
                task = "transcribe"
            )
            val model = OfflineModelConfig(whisper = whisper, tokens = File(dir, "small-tokens.txt").path, numThreads = 4)
            recognizer = OfflineRecognizer(assetManager = null, config = OfflineRecognizerConfig(modelConfig = model))
            recognizerLanguage = language
        }
        val engine = recognizer!!
        val stream = engine.createStream()
        try {
            stream.acceptWaveform(samples, RATE)
            engine.decode(stream)
            VoiceMatch.tidy(engine.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    private companion object { const val RATE = 16_000 }
}

/**
 * The background noise so far. Someone answering at once would otherwise set it to the level of
 * their own voice, and a one-word answer would never count as speech.
 */
internal fun quietLevel(before: Float, now: Float, answering: Boolean): Float =
    minOf(before, now.coerceIn(50f, if (answering) 300f else Float.MAX_VALUE))

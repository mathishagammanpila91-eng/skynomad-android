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
import com.k2fsa.sherpa.onnx.Vad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.FutureTask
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

    /** Set only by the debug build's tests: recorded sound that stands in for the microphone. */
    @Volatile internal var testSound: ((ShortArray) -> Int)? = null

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
        /** Noise cancelling; null records and sends the sound untouched. */
        filter: NoiseFilter? = null,
        /** Each piece of sound as it is recorded, for showing words live. */
        onChunk: ((FloatArray) -> Unit)? = null,
        onText: (String?) -> Unit
    ) {
        val mine = ++turn
        Thread {
            /** One stretch of speech written out, or [Written.Stranger] when it isn't the owner's voice. */
            fun write(samples: FloatArray): Written {
                if (isUser != null && !isUser(samples)) {
                    // Anyone may stop a task.
                    val said = if (ready()) transcribe(samples, language) else null
                    return if (said != null && CommandParser.isStop(said)) Written.Words(said) else Written.Stranger
                }
                // Online first when asked for; the phone's Whisper is the fallback.
                val heard = filter?.clean(samples) ?: samples
                return Written.Words(online?.invoke(heard) ?: if (ready()) transcribe(heard, language) else null)
            }

            val result = runCatching {
                val samples = record(mine, onSpeech, onLevel, filter?.detector(), onChunk)
                if (mine != turn) return@Thread
                if (samples.isEmpty()) "" else {
                    onThinking()
                    val pieces = keepListening(samples, ::write) { written ->
                        if (mine != turn) FloatArray(0) else record(mine, onSpeech, onLevel, filter?.detector(), onChunk, written)
                    }
                    if (mine != turn) return@Thread
                    if (pieces.first() == Written.Stranger) {
                        onRejected()
                        return@Thread
                    }
                    // Half a command is worse than none: if any part failed, say it failed.
                    val words = pieces.filterIsInstance<Written.Words>().map { it.text }
                    if (words.any { it == null }) null else words.filterNotNull().filter { it.isNotBlank() }.joinToString(" ")
                }
            }.getOrNull()
            if (mine == turn) onText(result)
        }.start()
    }

    // ponytail: loudness decides where speech starts and ends; use a voice-activity model if noisy rooms defeat it.
    @SuppressLint("MissingPermission")
    private fun record(
        mine: Int, onSpeech: () -> Unit, onLevel: (Float) -> Unit, detector: Vad?, onChunk: ((FloatArray) -> Unit)? = null,
        /** While waiting for more speech: stops the wait once this is true. */
        enough: () -> Boolean = { false }
    ): FloatArray {
        val test = testSound
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = if (test != null) null else
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 4))
        try {
            if (mic != null) {
                check(mic.state == AudioRecord.STATE_INITIALIZED)
                mic.startRecording()
            }
            val chunk = ShortArray(RATE / 10)
            val kept = ArrayList<ShortArray>()
            var floor = Float.MAX_VALUE
            var speaking = false
            var quiet = 0
            var count = 0
            while (mine == turn && count < 300) { // 30 seconds at most
                val n = test?.invoke(chunk) ?: mic!!.read(chunk, 0, chunk.size)
                check(n > 0)
                count++
                val level = sqrt(chunk.take(n).sumOf { it.toDouble() * it } / n).toFloat()
                floor = minOf(floor, level.coerceAtLeast(50f))
                // The speech detector ignores fans, traffic and knocks that loudness alone would take for talking.
                val loud = if (detector == null) level > speechThreshold(floor, count) else {
                    detector.acceptWaveform(FloatArray(n) { chunk[it] / 32768f })
                    detector.isSpeechDetected()
                }
                onLevel((level / 4000f).coerceIn(0f, 1f))
                kept.add(chunk.copyOf(n))
                onChunk?.invoke(FloatArray(n) { chunk[it] / 32768f })
                if (loud) {
                    if (!speaking) { speaking = true; onSpeech() }
                    quiet = 0
                } else if (speaking) {
                    // People pause in the middle of a sentence ("go to YouTube… and search for…").
                    // The speech detector is sure sooner than loudness is that they have stopped.
                    if (++quiet >= if (detector == null) QUIET_BY_LOUDNESS else QUIET_BY_DETECTOR) break
                } else {
                    if (kept.size > 4) kept.removeAt(0) // a little lead-in so the first sound isn't cut
                    if (count >= 80 || enough()) break
                }
            }
            if (!speaking) return FloatArray(0)
            val out = FloatArray(kept.sumOf { it.size })
            var i = 0
            for (part in kept) for (s in part) out[i++] = s / 32768f
            return out
        } finally {
            runCatching { mic?.stop() }
            mic?.release()
        }
    }

    internal fun transcribe(samples: FloatArray, language: String): String = synchronized(this) {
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

    private companion object {
        const val RATE = 16_000

        /** Tenths of a second of quiet that end a recording. */
        const val QUIET_BY_DETECTOR = 14
        const val QUIET_BY_LOUDNESS = 16
    }
}

/**
 * How loud counts as talking, [tenths] of a second into listening. Someone who speaks at once would
 * otherwise set the background level with their own voice, so early on that level is held down.
 */
internal fun speechThreshold(floor: Float, tenths: Int): Float =
    maxOf((if (tenths <= 30) minOf(floor, 300f) else floor) * 3f, 400f)

/** What one stretch of speech came to. A null [Words.text] means writing it out failed. */
internal sealed interface Written {
    data class Words(val text: String?) : Written
    data object Stranger : Written
}

/**
 * Writing out takes a moment, and people often carry on talking in it. So the microphone stays open
 * until the words are back, and whatever else was said is written out too, in order.
 * [listenMore] records until speech ends, or gives nothing once its argument is true.
 */
internal fun <T> keepListening(first: FloatArray, write: (FloatArray) -> T, listenMore: (written: () -> Boolean) -> FloatArray): List<T> {
    val tasks = ArrayList<FutureTask<T>>()
    var samples = first
    while (samples.isNotEmpty()) {
        val piece = samples
        val task = FutureTask { write(piece) }
        Thread(task).start()
        tasks.add(task)
        // A television in the room must not keep this going for ever.
        if (tasks.size > 2) break
        samples = listenMore { task.isDone }
    }
    return tasks.map { it.get() }
}

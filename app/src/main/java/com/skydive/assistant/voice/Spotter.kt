package com.skydive.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.skydive.assistant.IdleRelease

/**
 * Listens for "Hey Skynomad" and "stop" on the phone, with a model small enough to leave running.
 * Nothing it hears is kept or sent anywhere.
 */
class Spotter(private val context: Context) {
    private var spotter: KeywordSpotter? = null
    private var thread: Thread? = null
    @Volatile private var turn = 0
    private val idle = IdleRelease { synchronized(this) { if (thread?.isAlive != true) { spotter?.release(); spotter = null } } }

    @Synchronized
    private fun engine(): KeywordSpotter = spotter ?: KeywordSpotter(
        context.assets,
        KeywordSpotterConfig().apply {
            featConfig = FeatureConfig()
            modelConfig = OnlineModelConfig().apply {
                transducer = OnlineTransducerModelConfig().apply {
                    encoder = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                    decoder = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
                    joiner = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                }
                tokens = "kws/tokens.txt"
                numThreads = 1
            }
            keywordsFile = "wake_words.txt"
            keywordsScore = 2.0f
            keywordsThreshold = 0.05f
        }
    ).also { spotter = it }

    /** What the model finds in a recording: "wake", "stop" or null. */
    fun find(samples: FloatArray): String? {
        val kws = engine()
        val stream = kws.createStream("")
        try {
            stream.acceptWaveform(FloatArray(RATE), RATE)
            stream.acceptWaveform(samples, RATE)
            stream.acceptWaveform(FloatArray(RATE), RATE)
            while (kws.isReady(stream)) {
                kws.decode(stream)
                val word = kws.getResult(stream).keyword
                if (word.isNotEmpty()) return word
            }
            return null
        } finally {
            stream.release()
        }
    }

    /**
     * Records until [stop] or a keyword. [talkingOver] = the phone is speaking, so its own sound is
     * taken out of the microphone. [onFailed] = the microphone or model can't be used.
     */
    @SuppressLint("MissingPermission")
    fun start(talkingOver: Boolean, onWord: (String) -> Unit, onFailed: () -> Unit) {
        stop()
        val mine = ++turn
        thread = Thread {
            var mic: AudioRecord? = null
            var echo: AcousticEchoCanceler? = null
            var noise: NoiseSuppressor? = null
            runCatching {
                val kws = engine()
                val source = if (talkingOver) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
                val record = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE * 4)
                mic = record
                check(record.state == AudioRecord.STATE_INITIALIZED)
                if (talkingOver && AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
                record.startRecording()
                val stream = kws.createStream("")
                try {
                    val chunk = ShortArray(RATE / 10)
                    while (mine == turn) {
                        idle.used()
                        val n = record.read(chunk, 0, chunk.size)
                        check(n > 0)
                        stream.acceptWaveform(FloatArray(n) { chunk[it] / 32768f }, RATE)
                        while (mine == turn && kws.isReady(stream)) {
                            kws.decode(stream)
                            val word = kws.getResult(stream).keyword
                            if (word.isNotEmpty()) {
                                kws.reset(stream)
                                if (mine == turn) onWord(word)
                            }
                        }
                    }
                } finally {
                    stream.release()
                }
            }.onFailure {
                android.util.Log.w("Spotter", "could not listen: $it")
                if (mine == turn) onFailed()
            }
            echo?.release()
            noise?.release()
            runCatching { mic?.stop() }
            mic?.release()
        }.also { it.start() }
    }

    /** Returns once the microphone is free again. */
    fun stop() {
        turn++
        thread?.let { if (it !== Thread.currentThread()) runCatching { it.join(400L) } }
        thread = null
    }

    private companion object { const val RATE = 16_000 }
}

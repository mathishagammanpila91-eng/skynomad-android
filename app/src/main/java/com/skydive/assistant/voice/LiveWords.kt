package com.skydive.assistant.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.skydive.assistant.IdleRelease

/**
 * A rough copy of the words as they are spoken, only for showing. The command itself still comes
 * from the engine chosen in Settings.
 */
class LiveWords(private val context: Context) {
    private var recognizer: OnlineRecognizer? = null
    private var stream: OnlineStream? = null
    private val idle = IdleRelease { synchronized(this) { end(); recognizer?.release(); recognizer = null } }

    private fun engine(): OnlineRecognizer = recognizer ?: OnlineRecognizer(
        context.assets,
        OnlineRecognizerConfig().apply {
            featConfig = FeatureConfig()
            modelConfig = OnlineModelConfig().apply {
                transducer = OnlineTransducerModelConfig().apply {
                    encoder = "live/encoder-epoch-99-avg-1.int8.onnx"
                    decoder = "live/decoder-epoch-99-avg-1.onnx"
                    joiner = "live/joiner-epoch-99-avg-1.int8.onnx"
                }
                tokens = "live/tokens.txt"
                numThreads = 1
            }
        }
    ).also { recognizer = it }

    /** The next piece of a recording; returns everything heard of it so far. */
    @Synchronized
    fun add(samples: FloatArray): String = runCatching {
        idle.used()
        val model = engine()
        val s = stream ?: model.createStream("").also { stream = it }
        s.acceptWaveform(samples, 16_000)
        while (model.isReady(s)) model.decode(s)
        readable(model.getResult(s).text)
    }.getOrDefault("")

    @Synchronized
    fun end() {
        stream?.release()
        stream = null
    }

    companion object {
        /** The model writes in capitals. */
        fun readable(text: String) = text.trim().lowercase().replaceFirstChar { it.uppercase() }
    }
}

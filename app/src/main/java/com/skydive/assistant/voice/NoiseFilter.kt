package com.skydive.assistant.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Noise cancelling, on the phone. One small model tells speech from other sounds, another takes
 * the noise out of what was recorded. Both come inside the app. If either fails to load, the
 * recording is used as it is.
 */
class NoiseFilter(private val context: Context) {
    private var vad: Vad? = null
    private var denoiser: OfflineSpeechDenoiser? = null

    /** A speech detector with nothing left over from the last recording. */
    @Synchronized
    fun detector(): Vad? = runCatching {
        val d = vad ?: Vad(
            context.assets,
            VadModelConfig().apply {
                sileroVadModelConfig = SileroVadModelConfig().apply {
                    model = "silero_vad.onnx"
                    threshold = 0.5f
                    minSilenceDuration = 0.3f
                    minSpeechDuration = 0.15f
                    windowSize = 512
                }
                sampleRate = 16_000
                numThreads = 1
            }
        ).also { vad = it }
        d.reset()
        d.clear()
        d
    }.getOrNull()

    @Synchronized
    fun clean(samples: FloatArray): FloatArray = runCatching {
        val d = denoiser ?: OfflineSpeechDenoiser(
            context.assets,
            OfflineSpeechDenoiserConfig(OfflineSpeechDenoiserModelConfig().apply { gtcrn = OfflineSpeechDenoiserGtcrnModelConfig("gtcrn.onnx") })
        ).also { denoiser = it }
        val out = d.run(samples, 16_000)
        if (out.sampleRate == 16_000 && out.samples.isNotEmpty()) out.samples else samples
    }.getOrDefault(samples)
}

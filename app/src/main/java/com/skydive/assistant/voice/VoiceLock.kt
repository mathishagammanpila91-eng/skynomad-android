package com.skydive.assistant.voice

import com.skydive.assistant.IdleRelease
import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import kotlin.math.sqrt

/**
 * "Only respond to my voice". A small model turns speech into a voice print, on the phone.
 * It keeps out other people nearby. It is not security: a recording of the owner would pass.
 */
class VoiceLock(context: Context) {
    private val model = File(context.filesDir, "speaker/model.onnx")
    // Never backed up or copied to another phone.
    private val print = File(context.noBackupFilesDir, "voiceprint")
    private var extractor: SpeakerEmbeddingExtractor? = null
    private val idle = IdleRelease { synchronized(this) { extractor?.release(); extractor = null } }

    fun downloaded() = model.length() == SIZE
    fun enrolled() = print.exists()
    fun ready() = downloaded() && enrolled()

    suspend fun download(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            model.parentFile!!.mkdirs()
            val temp = File(model.path + ".tmp")
            OkHttpClient().newCall(Request.Builder().url(URL).build()).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                resp.body!!.byteStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
            }
            check(temp.length() == SIZE && temp.renameTo(model)) { "Incomplete download" }
        }.isSuccess && downloaded()
    }

    /** Averages the samples of the owner's voice. False when any was too short to use. */
    fun enroll(recordings: List<FloatArray>): Boolean = runCatching {
        val prints = recordings.map { embed(it)!! }
        val mean = FloatArray(prints[0].size) { i -> prints.sumOf { it[i].toDouble() }.toFloat() / prints.size }
        print.writeText(mean.joinToString(","))
    }.isSuccess

    /** Fails closed: no print, no model or too little speech all mean "not you". */
    fun isOwner(samples: FloatArray): Boolean = runCatching {
        val mine = print.readText().split(',').map { it.toFloat() }.toFloatArray()
        similarity(mine, embed(samples)!!) >= THRESHOLD
    }.getOrDefault(false)

    fun forget() {
        print.delete()
    }

    @Synchronized
    private fun embed(samples: FloatArray): FloatArray? {
        if (!downloaded() || samples.size < MIN_SAMPLES) return null
        idle.used()
        val engine = extractor ?: SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(model.path, 2, false, "cpu")).also { extractor = it }
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            stream.inputFinished()
            if (engine.isReady(stream)) engine.compute(stream) else null
        } finally {
            stream.release()
        }
    }

    companion object {
        private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
        private const val SIZE = 29_596_979L
        private const val MIN_SAMPLES = 12_800 // 0.8 seconds
        // ponytail: one fixed cut-off; make it a slider if it turns away the owner too often.
        private const val THRESHOLD = 0.5f

        fun similarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size) return 0f
            var dot = 0f; var x = 0f; var y = 0f
            for (i in a.indices) { dot += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i] }
            return if (x == 0f || y == 0f) 0f else dot / sqrt(x * y)
        }
    }
}

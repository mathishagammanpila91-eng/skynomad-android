package com.skydive.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig

/** A woman's voice that runs entirely on the phone. It comes inside the app and reads English. */
class PiperVoice(private val context: Context) {
    private var tts: OfflineTts? = null

    /** Speaks a sentence at a time. False if it couldn't, so the phone's own voice can. */
    fun say(text: String, stillWanted: () -> Boolean): Boolean {
        if (!canRead(text)) return false
        var spoke = false
        return runCatching {
            val sentences = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
            // The next sentence is made while this one plays, so there is no gap between them.
            var next = if (sentences.isEmpty()) null else ahead.submit<Pair<FloatArray, Int>> { sound(sentences[0]) }
            for (i in sentences.indices) {
                if (!stillWanted()) return true
                val (samples, rate) = next!!.get()
                next = sentences.getOrNull(i + 1)?.let { s -> ahead.submit<Pair<FloatArray, Int>> { sound(s) } }
                check(samples.isNotEmpty())
                play(samples, rate, stillWanted)
                spoke = true
            }
            true
        }.getOrElse {
            android.util.Log.w("PiperVoice", "could not speak: $it")
            spoke
        }
    }

    private val ahead = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Short lines are kept once made, in memory only, so they start at once the next time. */
    private val ready = object : LinkedHashMap<String, Pair<FloatArray, Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<FloatArray, Int>>?) = size > 40
    }

    private fun sound(sentence: String): Pair<FloatArray, Int> {
        synchronized(ready) { ready[sentence] }?.let { return it }
        val audio = make(sentence)
        val made = audio.samples to audio.sampleRate
        if (sentence.length <= 60 && audio.samples.isNotEmpty()) synchronized(ready) { ready[sentence] = made }
        return made
    }

    /** Makes the lines said most often before they are needed. */
    fun prepare() {
        if (synchronized(ready) { STOCK.all { it in ready } }) return
        ahead.execute { runCatching { STOCK.forEach { sound(it) } } }
    }

    /** True when this line can start with no wait. */
    fun isReady(sentence: String) = synchronized(ready) { sentence in ready }

    /** The sound itself, without playing it. */
    fun generate(text: String): FloatArray = make(text).samples

    /** This version of the speech library can't work out how words sound, so it is told. */
    private fun make(sentence: String) = engine().generateWithConfig(
        "",
        GenerationConfig().apply { phonemeCodepoints = arrayOf(words.sounds(sentence)) }
    )

    private val words by lazy {
        context.assets.open("piper_words.txt").bufferedReader().useLines { lines ->
            PiperWords(lines.associate { it.substringBefore('\t') to it.substringAfter('\t') })
        }
    }

    @Synchronized
    private fun engine(): OfflineTts = tts ?: OfflineTts(
        context.assets,
        OfflineTtsConfig().apply {
            model = OfflineTtsModelConfig().apply {
                vits = OfflineTtsVitsModelConfig().apply {
                    model = "piper/en_US-ljspeech-medium.onnx"
                    tokens = "piper/tokens.txt"
                }
                numThreads = 2
            }
        }
    ).also { tts = it }

    private fun play(samples: FloatArray, rate: Int, stillWanted: () -> Boolean) {
        val pcm = ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val end = System.currentTimeMillis() + pcm.size * 1000L / rate + 500
            while (stillWanted() && track.playbackHeadPosition < pcm.size && System.currentTimeMillis() < end) Thread.sleep(40)
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    companion object {
        val STOCK = listOf("Stopped.", "Done.", "Paused voice.", "Okay.", "Cancelled.", "Sorry, I didn't catch that.")

        /** Sinhala, Tamil and other scripts are left to the phone's voice. */
        fun canRead(text: String) = text.none { it.isLetter() && it.code > 0x24F }
    }
}

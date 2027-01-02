package com.skydive.assistant.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt

/** A recording the user runs by hand: record, pause, stop. The sound stays in memory. */
class VoiceRecorder {
    @Volatile var paused = false
    @Volatile private var running = false
    private var thread: Thread? = null
    private val kept = ArrayList<FloatArray>()

    /** [onTick] gets the tenths of a second recorded so far; [onEnd] runs if the mic fails or the minute is up. */
    @SuppressLint("MissingPermission")
    fun start(onTick: (Int) -> Unit, onEnd: () -> Unit) {
        stop()
        kept.clear()
        paused = false
        running = true
        thread = Thread {
            runCatching {
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE * 4)
                try {
                    mic.startRecording()
                    val chunk = ShortArray(RATE / 10)
                    while (running && kept.size < 600) {
                        val n = mic.read(chunk, 0, chunk.size)
                        check(n > 0)
                        if (paused) continue
                        kept.add(FloatArray(n) { chunk[it] / 32768f })
                        onTick(kept.size)
                    }
                } finally {
                    runCatching { mic.stop() }
                    mic.release()
                }
            }
            if (running) onEnd()
        }.also { it.start() }
    }

    /** Ends the recording and gives back the parts with someone talking in them. */
    fun stop(): FloatArray {
        running = false
        thread?.join(1_000)
        thread = null
        return voiced(kept)
    }

    companion object {
        private const val RATE = 16_000

        // ponytail: one fixed loudness marks talking; use a voice-activity model if noisy rooms defeat it.
        fun voiced(chunks: List<FloatArray>): FloatArray {
            val talking = chunks.filter { c -> c.isNotEmpty() && sqrt(c.sumOf { it.toDouble() * it } / c.size) > 300 / 32768.0 }
            val out = FloatArray(talking.sumOf { it.size })
            var i = 0
            for (c in talking) for (s in c) out[i++] = s
            return out
        }
    }
}

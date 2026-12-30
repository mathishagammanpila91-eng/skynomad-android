package com.skydive.assistant.voice

import com.skydive.assistant.Usage
import com.skydive.assistant.Net
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Speech to text with Fish Audio's free model through OpenRouter. The recording leaves the phone,
 * so the caller only uses it when the user switched it on. Any failure returns null and the
 * phrase is written out on the phone instead.
 */
class FishEar(private val url: String = URL) {
    private val http = Net.base.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        // A slow network: Whisper is quicker than waiting longer.
        .callTimeout(6, TimeUnit.SECONDS)
        // The key must not follow a redirect anywhere else.
        .followRedirects(false)
        .build()

    /** After a failure (offline, out of free requests) it is left alone for a while. */
    @Volatile private var restingUntil = 0L

    fun resting(now: Long = System.currentTimeMillis()) = now < restingUntil

    /** Set once the service refuses compressed sound: plain WAV from then on. */
    @Volatile private var plainOnly = false

    /** The format of the last upload, for tests. */
    @Volatile var sentAs = ""

    /** The last attempt never reached the service, so the same recording is worth sending again. */
    @Volatile var lostConnection = false
        private set

    fun transcribe(samples: FloatArray, key: String): String? = runCatching {
        lostConnection = false
        val speech = trim(samples)
        val small = if (plainOnly) null else runCatching { AacEncoder.encode(speech, RATE) }.getOrNull()
        var reply = post(small ?: wav(speech), if (small != null) "aac" else "wav", key)
        if (small != null && reply.first == 400) {
            plainOnly = true
            reply = post(wav(speech), "wav", key)
        }
        check(reply.first in 200..299)
        VoiceMatch.tidy(JSONObject(reply.second).getString("text"))
    }.getOrElse {
        lostConnection = it is java.io.IOException
        restingUntil = System.currentTimeMillis() + REST_MS
        null
    }

    private fun post(sound: ByteArray, format: String, key: String): Pair<Int, String> {
        sentAs = format
        Usage.listened()
        val audio = JSONObject().put("data", Base64.getEncoder().encodeToString(sound)).put("format", format)
        val body = JSONObject().put("model", MODEL).put("input_audio", audio).toString()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${key.trim()}")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(request).execute().use { it.code to it.body!!.string() }
    }

    companion object {
        const val URL = "https://openrouter.ai/api/v1/audio/transcriptions"
        const val MODEL = "fish-audio/transcribe-2-pro:free"
        private const val REST_MS = 120_000L
        private const val RATE = 16_000

        /** Cuts the quiet before and after the words, leaving a tenth of a second each side. */
        fun trim(samples: FloatArray): FloatArray {
            val window = RATE / 50
            val levels = (0 until samples.size / window).map { w -> (w * window until (w + 1) * window).maxOf { abs(samples[it]) } }
            val loud = maxOf(0.01f, (levels.maxOrNull() ?: 0f) * 0.08f)
            val first = levels.indexOfFirst { it > loud }
            if (first < 0) return samples
            val last = levels.indexOfLast { it > loud }
            return samples.copyOfRange(maxOf(0, (first - 5) * window), minOf(samples.size, (last + 6) * window))
        }

        /** 16 kHz mono 16-bit WAV. */
        fun wav(samples: FloatArray): ByteArray {
            val data = samples.size * 2
            val out = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
            out.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            out.put("data".toByteArray()).putInt(data)
            for (s in samples) out.putShort((s * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            return out.array()
        }
    }
}

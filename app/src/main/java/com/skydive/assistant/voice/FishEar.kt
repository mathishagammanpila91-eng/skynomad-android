package com.skydive.assistant.voice

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Speech to text with Fish Audio's free model through OpenRouter. The recording leaves the phone,
 * so the caller only uses it when the user switched it on. Any failure returns null and the
 * phrase is written out on the phone instead.
 */
class FishEar(private val url: String = URL) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        // The key must not follow a redirect anywhere else.
        .followRedirects(false)
        .build()

    /** After a failure (offline, out of free requests) it is left alone for a while. */
    @Volatile private var restingUntil = 0L

    fun resting(now: Long = System.currentTimeMillis()) = now < restingUntil

    fun transcribe(samples: FloatArray, key: String): String? = runCatching {
        val audio = JSONObject().put("data", Base64.getEncoder().encodeToString(wav(samples))).put("format", "wav")
        val body = JSONObject().put("model", MODEL).put("input_audio", audio).toString()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${key.trim()}")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            VoiceMatch.tidy(JSONObject(response.body!!.string()).getString("text"))
        }
    }.getOrElse {
        restingUntil = System.currentTimeMillis() + REST_MS
        null
    }

    companion object {
        const val URL = "https://openrouter.ai/api/v1/audio/transcriptions"
        const val MODEL = "fish-audio/transcribe-2-pro:free"
        private const val REST_MS = 120_000L
        private const val RATE = 16_000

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

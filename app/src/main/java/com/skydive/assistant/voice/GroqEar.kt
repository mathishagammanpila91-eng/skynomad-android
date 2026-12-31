package com.skydive.assistant.voice

import com.skydive.assistant.Net
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Speech to text with Whisper on Groq's free plan, with the user's own Groq key. Unlike the other
 * online engine it can be told which names to expect. Any failure returns null.
 */
class GroqEar(private val url: String = URL) {
    private val http = Net.base.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    @Volatile private var restingUntil = 0L

    fun resting(now: Long = System.currentTimeMillis()) = now < restingUntil

    fun transcribe(samples: FloatArray, key: String, language: String, names: List<String>): String? = runCatching {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", MODEL)
            .addFormDataPart("language", language)
            .addFormDataPart("prompt", hint(names))
            .addFormDataPart("file", "speech.wav", FishEar.wav(FishEar.trim(samples)).toRequestBody("audio/wav".toMediaType()))
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${key.trim()}").post(body).build()
        http.newCall(request).execute().use {
            check(it.isSuccessful)
            VoiceMatch.tidy(JSONObject(it.body!!.string()).getString("text"))
        }
    }.getOrElse {
        restingUntil = System.currentTimeMillis() + 120_000L
        null
    }

    companion object {
        const val URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val MODEL = "whisper-large-v3-turbo"

        /** The service reads only a short hint, so names are added until it is full. */
        fun hint(names: List<String>): String {
            val out = StringBuilder("Phone commands. Apps:")
            for (name in names) {
                if (out.length + name.length > 600) break
                out.append(' ').append(name).append(',')
            }
            return out.toString().trimEnd(',')
        }
    }
}

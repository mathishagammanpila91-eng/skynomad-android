package com.skydive.assistant.voice

import com.skydive.assistant.Net
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Google Cloud speech, with the user's own API key. The key goes in a header, never in the address. */
object Google {
    const val LISTEN = "https://speech.googleapis.com/v1/speech:recognize"
    const val SPEAK = "https://texttospeech.googleapis.com/v1/text:synthesize"
    const val VOICE = "en-US-Neural2-F"

    /** App names are given as hints, so "open WhatsApp" is heard as that. */
    fun listenBody(wav: ByteArray, language: String, hints: List<String>): JSONObject {
        val tag = Azure.language(language)
        val config = JSONObject().put("encoding", "LINEAR16").put("sampleRateHertz", 16000).put("languageCode", tag)
        // The model for short commands isn't offered for every language.
        if (tag.startsWith("en")) config.put("model", "latest_short")
        val phrases = (listOf("Skynomad") + hints).filter { it.length in 1..100 }.take(500)
        config.put("speechContexts", JSONArray().put(JSONObject().put("phrases", JSONArray(phrases))))
        return JSONObject().put("config", config)
            .put("audio", JSONObject().put("content", Base64.getEncoder().encodeToString(wav)))
    }

    /** No results means nothing was said, which is an answer and not a failure. */
    fun text(json: JSONObject): String {
        val results = json.optJSONArray("results") ?: return ""
        val said = (0 until results.length()).mapNotNull {
            results.getJSONObject(it).optJSONArray("alternatives")?.optJSONObject(0)?.optString("transcript")?.trim()
        }.filter { it.isNotEmpty() }.joinToString(" ")
        return VoiceMatch.tidy(said)
    }

    /** The voice reads English; other scripts are left to the phone's voice. */
    fun canRead(text: String) = PiperVoice.canRead(text)

    fun speechBody(text: String): JSONObject = JSONObject()
        .put("input", JSONObject().put("text", text))
        .put("voice", JSONObject().put("languageCode", "en-US").put("name", VOICE))
        .put("audioConfig", JSONObject().put("audioEncoding", "MP3"))

    fun audio(json: JSONObject): ByteArray = Base64.getDecoder().decode(json.getString("audioContent"))
}

/** Speech to text with Google Cloud. Any failure returns null. */
class GoogleEar(private val url: String = Google.LISTEN) {
    private val http = Net.base.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    @Volatile private var restingUntil = 0L

    fun resting(now: Long = System.currentTimeMillis()) = now < restingUntil

    fun transcribe(samples: FloatArray, key: String, language: String, hints: List<String>): String? = runCatching {
        val body = Google.listenBody(FishEar.wav(FishEar.trim(samples)), language, hints)
        val request = Request.Builder().url(url)
            .header("X-Goog-Api-Key", key.trim())
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use {
            check(it.isSuccessful)
            Google.text(JSONObject(it.body!!.string()))
        }
    }.getOrElse {
        restingUntil = System.currentTimeMillis() + 120_000L
        null
    }
}

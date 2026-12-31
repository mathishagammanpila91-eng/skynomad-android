package com.skydive.assistant.voice

import com.skydive.assistant.Net
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Microsoft's speech service, with the user's own key and region. */
object Azure {
    /** "Southeast Asia" is written southeastasia. Anything else is refused, so the key only ever goes to Microsoft. */
    fun region(typed: String): String? = typed.lowercase().replace(" ", "").takeIf { it.matches(Regex("[a-z0-9]{3,30}")) }

    fun speechUrl(region: String) = "https://$region.tts.speech.microsoft.com/cognitiveservices/v1"

    fun listenUrl(region: String, language: String) =
        "https://$region.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=$language&format=detailed"

    private val english = setOf("AU", "CA", "GB", "GH", "HK", "IE", "IN", "KE", "NG", "NZ", "PH", "SG", "TZ", "US", "ZA")

    /** Azure wants a language and country it knows; Sri Lankan English is closest to Indian. */
    fun language(tag: String): String {
        val parts = tag.replace('_', '-').split('-')
        val country = parts.drop(1).lastOrNull { it.length == 2 }?.uppercase()
        return when (parts[0].lowercase()) {
            "si" -> "si-LK"
            "ta" -> if (country == "LK") "ta-LK" else "ta-IN"
            "en" -> "en-" + if (country == "LK") "IN" else country?.takeIf { it in english } ?: "US"
            else -> if (country == null) tag else "${parts[0]}-$country"
        }
    }

    fun ssml(text: String): String {
        val sinhala = text.any { it.code in 0xD80..0xDFF }
        val tamil = text.any { it.code in 0xB80..0xBFF }
        val (language, voice) = when {
            sinhala -> "si-LK" to "si-LK-ThiliniNeural"
            tamil -> "ta-LK" to "ta-LK-SaranyaNeural"
            else -> "en-US" to "en-US-JennyNeural"
        }
        val safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return "<speak version='1.0' xml:lang='$language'><voice name='$voice'>$safe</voice></speak>"
    }
}

/** Speech to text with Azure. Any failure returns null. */
class AzureEar(private val url: (String, String) -> String = Azure::listenUrl) {
    private val http = Net.base.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    @Volatile private var restingUntil = 0L

    fun resting(now: Long = System.currentTimeMillis()) = now < restingUntil

    fun transcribe(samples: FloatArray, key: String, region: String, language: String): String? = runCatching {
        val request = Request.Builder()
            .url(url(Azure.region(region)!!, Azure.language(language)))
            .header("Ocp-Apim-Subscription-Key", key.trim())
            .header("Accept", "application/json")
            .post(FishEar.wav(FishEar.trim(samples)).toRequestBody("audio/wav; codecs=audio/pcm; samplerate=16000".toMediaType()))
            .build()
        http.newCall(request).execute().use {
            check(it.isSuccessful)
            text(JSONObject(it.body!!.string()))
        }
    }.getOrElse {
        restingUntil = System.currentTimeMillis() + 120_000L
        null
    }

    companion object {
        /** Silence and noise are an answer ("nothing was said"), not a failure. */
        fun text(json: JSONObject): String = when (val status = json.getString("RecognitionStatus")) {
            "Success" -> VoiceMatch.tidy(json.getJSONArray("NBest").getJSONObject(0).getString("Display"))
            "NoMatch", "InitialSilenceTimeout", "BabbleTimeout" -> ""
            else -> error(status)
        }
    }
}

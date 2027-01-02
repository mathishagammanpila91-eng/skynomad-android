package com.skydive.assistant.agent

import com.skydive.assistant.data.AiProvider
import org.json.JSONArray
import org.json.JSONObject

/** The request and reply shapes of the services Skynomad talks to. No network here. */
object AiWire {
    /** The instructions, the words and the screenshot of an OpenAI-style request. */
    fun parts(messages: JSONArray): Triple<String, String, String?> {
        val system = messages.getJSONObject(0).getString("content")
        val user = messages.getJSONObject(1).get("content") as? JSONArray
            ?: return Triple(system, messages.getJSONObject(1).getString("content"), null)
        val items = (0 until user.length()).map { user.getJSONObject(it) }
        return Triple(
            system,
            items.filter { it.optString("type") == "text" }.joinToString("\n") { it.getString("text") },
            items.firstOrNull { it.optString("type") == "image_url" }?.getJSONObject("image_url")?.getString("url")?.substringAfter("base64,")
        )
    }

    /** Claude's own Messages API. */
    fun claude(model: String, system: String, text: String, jpeg: String?): JSONObject {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
        if (jpeg != null) {
            content.put(
                JSONObject().put("type", "image")
                    .put("source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", jpeg))
            )
        }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 16000) // thinking is part of this
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("stream", true)
        // Low effort keeps each step quick. Older models reject the setting.
        if ("4-5" !in model) body.put("output_config", JSONObject().put("effort", "low"))
        if (claudeHasFallback(model)) body.put("fallbacks", "default")
        return body
    }

    /** If a safety check declines a request, the service may answer with another Claude model. */
    fun claudeHasFallback(model: String) = listOf("claude-opus-5", "claude-sonnet-5-", "claude-fable-5-").any { model.startsWith(it) }

    /** OpenAI Responses API, the only one a ChatGPT plan can use: streamed, not stored, no sampling settings. */
    fun responses(model: String, system: String, text: String, jpeg: String?): JSONObject {
        val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", text))
        if (jpeg != null) content.put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,$jpeg"))
        return JSONObject()
            .put("model", model)
            .put("instructions", system)
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .put("store", false)
            .put("stream", true)
    }

    /** The text one streamed event adds. Throws when the event says the request failed. */
    fun delta(provider: AiProvider, event: JSONObject): String = when (provider) {
        AiProvider.CLAUDE -> {
            if (event.optString("type") == "error") error("HTTP 529: ${event.optJSONObject("error")?.optString("message")}")
            val delta = event.optJSONObject("delta")
            // 200 = the service answered, so asking the same thing again is pointless.
            if (delta?.optString("stop_reason") == "refusal") error("HTTP 200: Claude declined this request.")
            if (delta?.optString("type") == "text_delta") delta.optString("text") else ""
        }
        AiProvider.CHATGPT -> when (event.optString("type")) {
            "response.output_text.delta" -> event.optString("delta")
            "response.failed", "error" -> error(
                "HTTP 200: " + (event.optJSONObject("response")?.optJSONObject("error")?.optString("message") ?: event.optString("message"))
            )
            else -> ""
        }
        else -> {
            val delta = event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
            if (delta == null || delta.isNull("content")) "" else delta.optString("content")
        }
    }
}

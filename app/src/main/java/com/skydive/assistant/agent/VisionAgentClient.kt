package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStepPlan
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.data.SkydiveSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * BYOK multimodal computer-use client compatible with OpenAI, Google Gemini
 * (OpenAI-compatible endpoint), OpenRouter, and local Ollama Vision models.
 */
class VisionAgentClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun planNextStep(
        settings: SkydiveSettings,
        userGoal: String,
        nodes: List<ScreenNode>,
        screenshotBase64: String?,
        screenW: Int,
        screenH: Int,
        history: List<String>
    ): Result<AgentStepPlan> = withContext(Dispatchers.IO) {
        if (settings.apiKey.isBlank() && !settings.baseUrl.contains("127.0.0.1") && !settings.baseUrl.contains("10.0.2.2") && !settings.baseUrl.contains("localhost")) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured. Add a key in Settings or use built-in local commands & Playground demos.")
            )
        }

        runCatching {
            val endpoint = settings.baseUrl.trimEnd('/') + "/chat/completions"
            val treeSummary = buildTreeSummary(nodes, screenW, screenH)
            val modeRule = when (settings.executionMode) {
                ExecutionMode.DO_IT -> "Execute the task directly with tap/swipe/type/open_app actions."
                ExecutionMode.GUIDE_ME -> "GUIDE MODE: Do NOT click/tap apps. Only use annotate_circle, annotate_box, annotate_arrow, annotate_note to show the user where to tap."
                ExecutionMode.HYBRID -> "Use annotations when teaching or clarifying; act directly when the user's command is unambiguous."
            }

            val systemPrompt = """
                You are Skydive, a real-time Android computer-use assistant with an animated on-screen mouse cursor and annotation overlay.
                Screen size: ${screenW}x${screenH} pixels.
                Mode: $modeRule
                Custom user instructions: ${settings.customInstructions.ifBlank { "None" }}

                Respond ONLY with a single valid JSON object (no markdown fences) matching:
                {
                  "thought": "brief reasoning",
                  "reply": "short friendly on-screen reply for the user (<= 18 words)",
                  "is_sensitive": false,
                  "sensitive_reason": "",
                  "finished": false,
                  "actions": [ ... ]
                }

                Supported action objects:
                - {"type":"tap","x":540,"y":960,"label":"Button Name"}
                - {"type":"long_press","x":540,"y":960,"label":"Item"}
                - {"type":"swipe","x1":540,"y1":1400,"x2":540,"y2":500,"label":"scroll down"}
                - {"type":"type","text":"hello","x":-1,"y":-1,"submit":false}
                - {"type":"global","kind":"back|home|recents|notifications"}
                - {"type":"open_app","query":"Chrome"}
                - {"type":"annotate_circle","x":540,"y":960,"radius":90,"note":"Optional short label"}
                - {"type":"annotate_box","left":100,"top":300,"right":980,"bottom":500,"note":"Optional label"}
                - {"type":"annotate_arrow","x1":200,"y1":600,"x2":520,"y2":920,"note":"Tap here"}
                - {"type":"clear_annotations"}
                - {"type":"wait","ms":500}
                - {"type":"done","summary":"Task completed"}

                Set "is_sensitive": true before sending messages, deleting files, paying, purchasing, uninstalling, or irreversible actions.
            """.trimIndent()

            val userContent = JSONArray()
            val textPrompt = buildString {
                appendLine("Goal: $userGoal")
                if (history.isNotEmpty()) {
                    appendLine("Recent actions taken:")
                    history.takeLast(6).forEach { appendLine("- $it") }
                }
                appendLine("Visible UI Accessibility Elements:")
                appendLine(treeSummary.ifBlank { "(none reported — rely on screenshot if provided)" })
            }
            userContent.put(JSONObject().put("type", "text").put("text", textPrompt))

            if (screenshotBase64 != null && settings.useVisionWhenAvailable) {
                userContent.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject().put("url", "data:image/jpeg;base64,$screenshotBase64")
                        )
                )
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userContent))

            val payload = JSONObject()
                .put("model", settings.modelName.ifBlank { settings.provider.defaultModel })
                .put("messages", messages)
                .put("temperature", 0.2)
                .put("max_tokens", 500)

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(jsonMedia))
                .addHeader("Content-Type", "application/json")

            if (settings.apiKey.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer ${settings.apiKey.trim()}")
            }

            http.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code}: ${body.take(200)}")
                }
                val root = JSONObject(body)
                val rawContent = root.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                parsePlan(rawContent)
            }
        }
    }

    private fun buildTreeSummary(nodes: List<ScreenNode>, w: Int, h: Int): String {
        return nodes.take(60).joinToString("\n") { n ->
            val lbl = n.label.ifBlank { n.viewId }.replace('\n', ' ').take(48)
            "[${n.id}] ${n.shortType()} \"$lbl\" @ (${n.centerX.toInt()},${n.centerY.toInt()}) box=${n.bounds.left},${n.bounds.top},${n.bounds.right},${n.bounds.bottom}"
        }
    }

    private fun parsePlan(raw: String): AgentStepPlan {
        val cleaned = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()
        val jsonStart = cleaned.indexOf('{')
        val jsonEnd = cleaned.lastIndexOf('}')
        val slice = if (jsonStart >= 0 && jsonEnd > jsonStart) cleaned.substring(jsonStart, jsonEnd + 1) else cleaned
        val obj = JSONObject(slice)

        val arr = obj.optJSONArray("actions") ?: JSONArray()
        val actions = ArrayList<AgentAction>(arr.length())
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            when (a.optString("type").lowercase()) {
                "tap" -> actions.add(
                    AgentAction.Tap(
                        a.optDouble("x", 0.0).toFloat(),
                        a.optDouble("y", 0.0).toFloat(),
                        a.optString("label")
                    )
                )
                "long_press" -> actions.add(
                    AgentAction.LongPress(
                        a.optDouble("x", 0.0).toFloat(),
                        a.optDouble("y", 0.0).toFloat(),
                        a.optString("label")
                    )
                )
                "swipe" -> actions.add(
                    AgentAction.Swipe(
                        a.optDouble("x1", 540.0).toFloat(),
                        a.optDouble("y1", 1200.0).toFloat(),
                        a.optDouble("x2", 540.0).toFloat(),
                        a.optDouble("y2", 500.0).toFloat(),
                        a.optString("label")
                    )
                )
                "type" -> actions.add(
                    AgentAction.TypeText(
                        a.optString("text"),
                        a.optDouble("x", -1.0).toFloat(),
                        a.optDouble("y", -1.0).toFloat(),
                        a.optBoolean("submit", false)
                    )
                )
                "global" -> actions.add(AgentAction.GlobalNav(a.optString("kind")))
                "open_app" -> actions.add(AgentAction.OpenApp(a.optString("query")))
                "annotate_circle" -> actions.add(
                    AgentAction.AnnotateCircle(
                        a.optDouble("x", 540.0).toFloat(),
                        a.optDouble("y", 960.0).toFloat(),
                        a.optDouble("radius", 90.0).toFloat(),
                        a.optString("note").takeIf { it.isNotBlank() }
                    )
                )
                "annotate_box" -> actions.add(
                    AgentAction.AnnotateBox(
                        a.optDouble("left", 100.0).toFloat(),
                        a.optDouble("top", 200.0).toFloat(),
                        a.optDouble("right", 600.0).toFloat(),
                        a.optDouble("bottom", 400.0).toFloat(),
                        a.optString("note").takeIf { it.isNotBlank() }
                    )
                )
                "annotate_arrow" -> actions.add(
                    AgentAction.AnnotateArrow(
                        a.optDouble("x1", 200.0).toFloat(),
                        a.optDouble("y1", 500.0).toFloat(),
                        a.optDouble("x2", 500.0).toFloat(),
                        a.optDouble("y2", 900.0).toFloat(),
                        a.optString("note").takeIf { it.isNotBlank() }
                    )
                )
                "clear_annotations" -> actions.add(AgentAction.ClearAnnotations)
                "wait" -> actions.add(AgentAction.Wait(a.optLong("ms", 400L)))
                "done" -> actions.add(AgentAction.Done(a.optString("summary", "Done")))
            }
        }

        return AgentStepPlan(
            thought = obj.optString("thought"),
            reply = obj.optString("reply").takeIf { it.isNotBlank() },
            actions = actions,
            isSensitive = obj.optBoolean("is_sensitive", false),
            sensitiveReason = obj.optString("sensitive_reason"),
            finished = obj.optBoolean("finished", false) || actions.any { it is AgentAction.Done }
        )
    }
}

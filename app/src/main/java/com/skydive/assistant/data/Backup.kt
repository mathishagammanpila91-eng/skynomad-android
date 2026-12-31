package com.skydive.assistant.data

import org.json.JSONObject

/** Settings, notes, reminders, shortcuts and nicknames as one file. Never the API key, never the history. */
object Backup {
    fun export(s: SkydiveSettings, d: LibraryData): String = JSONObject().apply {
        put("skynomadBackup", 1)
        put("settings", JSONObject().apply {
            put("actionSpeed", s.actionSpeed.name)
            put("executionMode", s.executionMode.name)
            put("confirmSensitive", s.confirmSensitive)
            put("speakReplies", s.speakReplies)
            put("useVision", s.useVisionWhenAvailable)
            put("customInstructions", s.customInstructions)
            put("overlayBgColor", s.overlayBgColor)
            put("overlayTextColor", s.overlayTextColor)
            put("cursorColor", s.cursorColor)
            put("cursorScale", s.cursorScale.toDouble())
            put("alwaysShowCursor", s.alwaysShowCursor)
            put("provider", s.provider.name)
            put("baseUrl", s.baseUrl)
            put("modelName", s.modelName)
            put("keepTranscript", s.keepLocalTranscript)
            put("voiceLanguage", s.voiceLanguage)
            put("wakeWord", s.wakeWord)
            put("builtInWake", s.builtInWake)
            put("interrupt", s.interrupt)
            put("liveWords", s.liveWords)
            put("announce", s.announce)
            put("strength", s.strength)
        })
        put("library", Library.toJson(d, everything = false))
    }.toString(2)

    /** Throws when the text isn't a Skynomad backup; nothing is changed until everything has been read. */
    fun read(text: String, now: SkydiveSettings): Pair<SkydiveSettings, LibraryData> {
        val root = JSONObject(text)
        require(root.optInt("skynomadBackup") == 1) { "Not a Skynomad backup" }
        val o = root.getJSONObject("settings")
        val url = o.optString("baseUrl", now.baseUrl)
        val settings = now.copy(
            actionSpeed = ActionSpeed.valueOf(o.optString("actionSpeed", now.actionSpeed.name)),
            executionMode = ExecutionMode.valueOf(o.optString("executionMode", now.executionMode.name)),
            confirmSensitive = o.optBoolean("confirmSensitive", now.confirmSensitive),
            speakReplies = o.optBoolean("speakReplies", now.speakReplies),
            useVisionWhenAvailable = o.optBoolean("useVision", now.useVisionWhenAvailable),
            customInstructions = o.optString("customInstructions", now.customInstructions),
            overlayBgColor = o.optInt("overlayBgColor", now.overlayBgColor),
            overlayTextColor = o.optInt("overlayTextColor", now.overlayTextColor),
            cursorColor = o.optInt("cursorColor", now.cursorColor),
            cursorScale = o.optDouble("cursorScale", now.cursorScale.toDouble()).toFloat().coerceIn(0.7f, 1.6f),
            alwaysShowCursor = o.optBoolean("alwaysShowCursor", now.alwaysShowCursor),
            provider = AiProvider.valueOf(o.optString("provider", now.provider.name)),
            baseUrl = url,
            // A key typed for one AI service must never be sent to the address in someone else's file.
            apiKey = if (url.trimEnd('/') == now.baseUrl.trimEnd('/')) now.apiKey else "",
            modelName = o.optString("modelName", now.modelName),
            keepLocalTranscript = o.optBoolean("keepTranscript", now.keepLocalTranscript),
            voiceLanguage = o.optString("voiceLanguage", now.voiceLanguage),
            wakeWord = o.optBoolean("wakeWord", now.wakeWord),
            builtInWake = o.optBoolean("builtInWake", now.builtInWake),
            interrupt = o.optBoolean("interrupt", now.interrupt),
            liveWords = o.optBoolean("liveWords", now.liveWords),
            announce = o.optBoolean("announce", now.announce),
            strength = o.optString("strength", now.strength)
        )
        return settings to Library.fromJson(root.optJSONObject("library") ?: JSONObject())
    }
}

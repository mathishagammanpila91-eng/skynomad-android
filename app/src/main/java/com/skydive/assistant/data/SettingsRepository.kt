package com.skydive.assistant.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context, private val chatGptSignedIn: () -> Boolean) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("skydive_settings_v1", Context.MODE_PRIVATE)

    private val keys = ApiKeyStore(prefs)
    /** Claude's key is kept apart, so adding it never replaces the key already saved. */
    private val claudeKeys = ApiKeyStore(prefs, plain = "claude_key", encrypted = "claude_key_encrypted")
    private fun keysFor(p: AiProvider) = if (p == AiProvider.CLAUDE) claudeKeys else keys
    private val groqKeys = ApiKeyStore(prefs, plain = "groq_key", encrypted = "groq_key_encrypted")
    private val azureKeys = ApiKeyStore(prefs, plain = "azure_key", encrypted = "azure_key_encrypted")
    private val googleKeys = ApiKeyStore(prefs, plain = "google_key", encrypted = "google_key_encrypted")
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<SkydiveSettings> = _settings.asStateFlow()

    private fun load(): SkydiveSettings {
        val speedName = prefs.getString("action_speed", ActionSpeed.BALANCED.name)
        val modeName = prefs.getString("execution_mode", ExecutionMode.DO_IT.name)
        val providerName = prefs.getString("provider", AiProvider.OPENAI.name)
        val provider = runCatching { AiProvider.valueOf(providerName!!) }.getOrDefault(AiProvider.OPENAI)

        return SkydiveSettings(
            actionSpeed = runCatching { ActionSpeed.valueOf(speedName!!) }.getOrDefault(ActionSpeed.BALANCED),
            executionMode = runCatching { ExecutionMode.valueOf(modeName!!) }.getOrDefault(ExecutionMode.DO_IT),
            confirmSensitive = prefs.getBoolean("confirm_sensitive", true),
            speakReplies = prefs.getBoolean("speak_replies", true),
            useVisionWhenAvailable = prefs.getBoolean("use_vision", true),
            continuousListening = prefs.getBoolean("continuous_listening", true),
            customInstructions = prefs.getString(
                "custom_instructions",
                "Ask before sending messages or deleting files. Keep replies short and clear."
            ) ?: "",
            overlayBgColor = prefs.getInt("overlay_bg_color", 0xEB0F172A.toInt()),
            overlayTextColor = prefs.getInt("overlay_text_color", 0xFFF8FAFC.toInt()),
            cursorColor = prefs.getInt("cursor_color", 0xFF38BDF8.toInt()),
            cursorScale = prefs.getFloat("cursor_scale", 1.0f).coerceIn(0.7f, 1.6f),
            alwaysShowCursor = prefs.getBoolean("always_show_cursor", true),
            provider = provider,
            apiKey = keysFor(provider).read(),
            chatGptSignedIn = chatGptSignedIn(),
            groqKey = groqKeys.read(),
            azureKey = azureKeys.read(),
            azureRegion = prefs.getString("azure_region", "").orEmpty(),
            azure = prefs.getBoolean("azure", false),
            azureSpeak = prefs.getBoolean("azure_speak", false),
            googleKey = googleKeys.read(),
            google = prefs.getBoolean("google", false),
            googleSpeak = prefs.getBoolean("google_speak", false),
            piperSpeak = prefs.getBoolean("piper_speak", false),
            groq = prefs.getBoolean("groq", false),
            noiseCancel = prefs.getBoolean("noise_cancel", true),
            baseUrl = prefs.getString("base_url", provider.defaultBaseUrl) ?: provider.defaultBaseUrl,
            modelName = prefs.getString("model_name", provider.defaultModel) ?: provider.defaultModel,
            keepLocalTranscript = prefs.getBoolean("keep_transcript", true),
            voiceLanguage = prefs.getString("voice_language", "") ?: "",
            wakeWord = prefs.getBoolean("wake_word", false),
            turbo = prefs.getBoolean("turbo", false),
            strength = prefs.getString("strength", "AUTO") ?: "AUTO",
            whisper = prefs.getBoolean("whisper", false),
            fishVoice = prefs.getBoolean("fish_voice", true),
            fishSpeak = prefs.getBoolean("fish_speak", true),
            fingerprintSend = prefs.getBoolean("fingerprint_send", false),
            teachOnce = prefs.getBoolean("teach_once", false),
            builtInWake = prefs.getBoolean("built_in_wake", false),
            interrupt = prefs.getBoolean("interrupt", true),
            liveWords = prefs.getBoolean("live_words", true),
            announce = prefs.getBoolean("announce", false),
            voiceLock = prefs.getBoolean("voice_lock", false)
        )
    }

    fun update(transform: (SkydiveSettings) -> SkydiveSettings) {
        val before = _settings.value
        val asked = transform(before)
        val next = switched(before, asked, { keysFor(it).read() }) { p ->
            prefs.getString("url_${p.name}", null)?.let { url -> url to prefs.getString("model_${p.name}", p.defaultModel).orEmpty() }
        }
        _settings.value = next
        if (next.provider != before.provider) {
            prefs.edit().putString("url_${before.provider.name}", before.baseUrl)
                .putString("model_${before.provider.name}", before.modelName).apply()
        }
        prefs.edit()
            .putString("action_speed", next.actionSpeed.name)
            .putString("execution_mode", next.executionMode.name)
            .putBoolean("confirm_sensitive", next.confirmSensitive)
            .putBoolean("speak_replies", next.speakReplies)
            .putBoolean("use_vision", next.useVisionWhenAvailable)
            .putBoolean("continuous_listening", next.continuousListening)
            .putString("custom_instructions", next.customInstructions)
            .putInt("overlay_bg_color", next.overlayBgColor)
            .putInt("overlay_text_color", next.overlayTextColor)
            .putInt("cursor_color", next.cursorColor)
            .putFloat("cursor_scale", next.cursorScale)
            .putBoolean("always_show_cursor", next.alwaysShowCursor)
            .putString("provider", next.provider.name)
            .putString("base_url", next.baseUrl)
            .putString("model_name", next.modelName)
            .putBoolean("keep_transcript", next.keepLocalTranscript)
            .putString("voice_language", next.voiceLanguage)
            .putBoolean("wake_word", next.wakeWord)
            .putBoolean("turbo", next.turbo)
            .putString("strength", next.strength)
            .putBoolean("whisper", next.whisper)
            .putBoolean("fish_voice", next.fishVoice)
            .putBoolean("fish_speak", next.fishSpeak)
            .putBoolean("fingerprint_send", next.fingerprintSend)
            .putBoolean("teach_once", next.teachOnce)
            .putBoolean("built_in_wake", next.builtInWake)
            .putBoolean("interrupt", next.interrupt)
            .putBoolean("live_words", next.liveWords)
            .putBoolean("announce", next.announce)
            .putBoolean("voice_lock", next.voiceLock)
            .putBoolean("groq", next.groq)
            .putString("azure_region", next.azureRegion)
            .putBoolean("azure", next.azure)
            .putBoolean("azure_speak", next.azureSpeak)
            .putBoolean("google", next.google)
            .putBoolean("google_speak", next.googleSpeak)
            .putBoolean("piper_speak", next.piperSpeak)
            .putBoolean("noise_cancel", next.noiseCancel)
            .apply()
        // Changing between Claude and another service only reads keys, so neither can be lost.
        if (!changesKey(before.provider, next.provider) && next.apiKey != before.apiKey) keysFor(next.provider).write(next.apiKey)
        if (next.groqKey != before.groqKey) groqKeys.write(next.groqKey)
        if (next.azureKey != before.azureKey) azureKeys.write(next.azureKey)
        if (next.googleKey != before.googleKey) googleKeys.write(next.googleKey)
    }

    companion object {
        private fun changesKey(a: AiProvider, b: AiProvider) = (a == AiProvider.CLAUDE) != (b == AiProvider.CLAUDE)

        /**
         * What a change of service to or from Claude or ChatGPT brings with it: the address and model last
         * used there, and the right key. Changes between the other services behave as they always have.
         */
        fun switched(
            before: SkydiveSettings, asked: SkydiveSettings,
            key: (AiProvider) -> String, used: (AiProvider) -> Pair<String, String>?
        ): SkydiveSettings {
            fun added(p: AiProvider) = p == AiProvider.CLAUDE || p == AiProvider.CHATGPT
            if (asked.provider == before.provider || !(added(before.provider) || added(asked.provider))) return asked
            var next = asked
            // A service button picks the defaults; a restored backup brings its own values, which stay.
            if (asked.baseUrl == asked.provider.defaultBaseUrl && asked.modelName == asked.provider.defaultModel) {
                used(asked.provider)?.let { (url, model) -> next = next.copy(baseUrl = url, modelName = model) }
            }
            if (changesKey(before.provider, next.provider)) {
                // A saved key is only given to the service's own address.
                next = next.copy(apiKey = if (asked.baseUrl == asked.provider.defaultBaseUrl) key(next.provider) else "")
            }
            return next
        }
    }

    fun resetMemory() {
        prefs.edit().remove("custom_instructions").apply()
        _settings.value = _settings.value.copy(
            customInstructions = "Ask before sending messages or deleting files. Keep replies short and clear."
        )
    }
}

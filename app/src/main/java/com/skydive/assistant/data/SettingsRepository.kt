package com.skydive.assistant.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("skydive_settings_v1", Context.MODE_PRIVATE)

    private val keys = ApiKeyStore(prefs)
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
            apiKey = keys.read(),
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
        val next = transform(before)
        _settings.value = next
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
        if (next.apiKey != before.apiKey) keys.write(next.apiKey)
        if (next.groqKey != before.groqKey) groqKeys.write(next.groqKey)
        if (next.azureKey != before.azureKey) azureKeys.write(next.azureKey)
        if (next.googleKey != before.googleKey) googleKeys.write(next.googleKey)
    }

    fun resetMemory() {
        prefs.edit().remove("custom_instructions").apply()
        _settings.value = _settings.value.copy(
            customInstructions = "Ask before sending messages or deleting files. Keep replies short and clear."
        )
    }
}

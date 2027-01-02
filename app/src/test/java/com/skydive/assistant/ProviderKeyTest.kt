package com.skydive.assistant

import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.data.SettingsRepository.Companion.switched
import com.skydive.assistant.data.SkydiveSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderKeyTest {
    private val openRouter = SkydiveSettings(
        provider = AiProvider.ANTHROPIC_COMPAT, baseUrl = "https://openrouter.ai/api/v1", modelName = "my/model", apiKey = "router-key"
    )

    private fun SkydiveSettings.tap(p: AiProvider) = copy(provider = p, baseUrl = p.defaultBaseUrl, modelName = p.defaultModel)

    @Test
    fun claudeGetsItsOwnKeyAndComingBackRestoresYourModel() {
        val claude = switched(openRouter, openRouter.tap(AiProvider.CLAUDE), { "claude-key" }) { null }
        assertEquals("claude-key", claude.apiKey)
        val back = switched(claude, claude.tap(AiProvider.ANTHROPIC_COMPAT), { "router-key" }) { "https://openrouter.ai/api/v1" to "my/model" }
        assertEquals("my/model", back.modelName)
        assertEquals("router-key", back.apiKey)
    }

    @Test
    fun otherServicesChangeAsBefore() {
        val asked = openRouter.tap(AiProvider.GEMINI)
        assertEquals(asked, switched(openRouter, asked, { "x" }) { "u" to "m" })
    }

    @Test
    fun aForeignAddressGetsNoSavedKey() {
        val asked = openRouter.tap(AiProvider.CLAUDE).copy(baseUrl = "https://elsewhere.example", apiKey = "")
        assertEquals("", switched(openRouter, asked, { "claude-key" }) { null }.apiKey)
    }
}

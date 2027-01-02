package com.skydive.assistant

import com.skydive.assistant.agent.AiWire
import com.skydive.assistant.agent.ChatGptAuth
import com.skydive.assistant.data.AiProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiWireTest {
    @Test
    fun pkceChallengeMatchesTheSpecExample() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", ChatGptAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun claudeRequestHasNoSamplingSettings() {
        val body = AiWire.claude("claude-opus-5-6", "rules", "goal", "abc")
        assertFalse(body.has("temperature"))
        assertEquals("rules", body.getString("system"))
        assertEquals("default", body.getString("fallbacks"))
        assertEquals("image", body.getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(1).getString("type"))
        assertFalse(AiWire.claude("claude-haiku-5-5", "r", "g", null).has("fallbacks"))
    }

    @Test
    fun chatGptRequestIsStreamedAndNotStored() {
        val body = AiWire.responses("some-model", "rules", "goal", null)
        assertFalse(body.getBoolean("store"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("rules", body.getString("instructions"))
        assertFalse(body.has("max_output_tokens"))
    }

    @Test
    fun streamedTextIsReadFromEachService() {
        fun delta(p: AiProvider, json: String) = AiWire.delta(p, JSONObject(json))
        assertEquals("tap 1", delta(AiProvider.CLAUDE, """{"type":"content_block_delta","delta":{"type":"text_delta","text":"tap 1"}}"""))
        assertEquals("", delta(AiProvider.CLAUDE, """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hm"}}"""))
        assertEquals("tap 2", delta(AiProvider.CHATGPT, """{"type":"response.output_text.delta","delta":"tap 2"}"""))
        assertEquals("tap 3", delta(AiProvider.OPENAI, """{"choices":[{"delta":{"content":"tap 3"}}]}"""))
    }

    @Test(expected = IllegalStateException::class)
    fun aRefusalIsAnError() {
        AiWire.delta(AiProvider.CLAUDE, JSONObject("""{"type":"message_delta","delta":{"stop_reason":"refusal"}}"""))
    }
}

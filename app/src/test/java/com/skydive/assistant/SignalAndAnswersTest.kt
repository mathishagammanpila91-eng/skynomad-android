package com.skydive.assistant

import com.skydive.assistant.agent.RecentAnswers
import com.skydive.assistant.voice.isWeak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAndAnswersTest {
    @Test fun `weak means unconfirmed or a very slow upload`() {
        assertTrue(isWeak(validated = false, upKbps = 5000))
        assertTrue(isWeak(validated = true, upKbps = 100))
        assertFalse(isWeak(validated = true, upKbps = 5000))
        assertFalse(isWeak(validated = true, upKbps = 0))
    }

    @Test fun `a weather answer is kept for five minutes`() {
        var time = 0L
        val recent = RecentAnswers { time }
        recent.put("what's the weather in kandy", "Sunny.")
        assertEquals("Sunny.", recent.get("what's the weather in kandy"))
        time = RecentAnswers.KEEP_MS
        assertNull(recent.get("what's the weather in kandy"))
    }

    @Test fun `anything about the screen or an action is not kept`() {
        assertFalse(RecentAnswers.isLookUp("what is this weather warning"))
        assertFalse(RecentAnswers.isLookUp("check my messages about traffic"))
        assertFalse(RecentAnswers.isLookUp("send mum the weather"))
        assertTrue(RecentAnswers.isLookUp("will it rain tomorrow"))
    }
}

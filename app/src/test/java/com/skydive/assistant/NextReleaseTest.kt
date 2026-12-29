package com.skydive.assistant

import com.skydive.assistant.agent.ModelPicker
import com.skydive.assistant.agent.Strength
import com.skydive.assistant.voice.VoiceMatch
import org.junit.Assert.assertEquals
import org.junit.Test

class NextReleaseTest {
    @Test fun picksStrengthByTask() {
        assertEquals(Strength.LIGHT, ModelPicker.pick("open the clock", false))
        assertEquals(Strength.EVERYDAY, ModelPicker.pick("open settings and turn on battery saver", false))
        assertEquals(Strength.STRONG, ModelPicker.pick("reply to Kasun", false))
        assertEquals(Strength.STRONG, ModelPicker.pick("open the clock", true))
    }

    @Test fun prefersTheGuessThatNamesSomeone() {
        assertEquals("call Nimal", VoiceMatch.best(listOf("call normal", "call Nimal"), listOf("Nimal")))
        assertEquals("go home", VoiceMatch.best(listOf("go home", "go Rome"), listOf("Nimal")))
        assertEquals("Tap 7", VoiceMatch.tidy(" Tap 7. "))
        assertEquals("", VoiceMatch.tidy("[Music]"))
    }
}

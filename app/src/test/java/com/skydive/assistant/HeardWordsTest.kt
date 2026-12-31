package com.skydive.assistant

import com.skydive.assistant.voice.GroqEar
import com.skydive.assistant.voice.HeardWords
import com.skydive.assistant.voice.VoiceMatch
import com.skydive.assistant.voice.isFemaleVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeardWordsTest {
    private val apps = listOf("WhatsApp", "Spotify", "Calculator", "Maps")

    @Test fun `a muddled open still opens the app`() {
        for (said in listOf("WhatsApp", "what's app", "upon WhatsApp", "oh pen whatsapp"))
            assertEquals(said, "open WhatsApp", HeardWords.openIntent(said, apps))
    }

    @Test fun `other commands about an app are left alone`() {
        for (said in listOf("open WhatsApp", "delete WhatsApp", "message Kasun on WhatsApp", "is WhatsApp working"))
            assertNull(said, HeardWords.openIntent(said, apps))
    }

    @Test fun `something close is asked about`() {
        assertEquals("Spotify", HeardWords.guess("spotty fly", apps))
        assertNull(HeardWords.guess("what is the weather", apps))
        assertNull(HeardWords.guess("banana", apps))
    }

    @Test fun `noise words are dropped`() {
        assertEquals("", VoiceMatch.tidy("Thank you."))
        assertEquals("open maps", VoiceMatch.tidy("open maps."))
    }

    @Test fun `only women's voices are picked`() {
        assertTrue(isFemaleVoice("en-us-x-sfg-local"))
        assertTrue(isFemaleVoice("en-US-SMTf00"))
        assertFalse(isFemaleVoice("en-us-x-iom-local"))
        assertFalse(isFemaleVoice("en-US-SMTm00"))
    }

    @Test fun `the hint to Groq stays short`() {
        assertTrue(GroqEar.hint(List(500) { "Application $it" }).length <= 620)
    }
}

package com.skydive.assistant

import com.skydive.assistant.agent.firstSentence
import com.skydive.assistant.voice.FishVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FishVoiceTest {
    @Test fun `codes and numbers stay on the phone`() {
        for (text in listOf("Your code is 482913.", "Card 4111 1111 1111 1111", "Call 077-123-4567")) assertFalse(text, FishVoice.maySend(text))
        for (text in listOf("Done.", "It's 2:30 PM.", "Battery is at 100 percent.")) assertTrue(text, FishVoice.maySend(text))
    }

    @Test fun `only short number-free replies are saved`() {
        assertTrue(FishVoice.worthKeeping("Calling Amma."))
        assertFalse(FishVoice.worthKeeping("It's 2:30 PM."))
        assertFalse(FishVoice.worthKeeping("x".repeat(61)))
    }

    @Test fun `the first sentence is found once more follows`() {
        assertNull(firstSentence("Kasun wants to meet on"))
        assertEquals("Kasun wants to meet on Friday.", firstSentence("Kasun wants to meet on Friday. He"))
    }
}

class SmallerUploadTest {
    @Test fun `silence either side is cut`() {
        val speech = FloatArray(16_000 * 3)
        for (i in 16_000 until 24_000) speech[i] = 0.5f
        val trimmed = com.skydive.assistant.voice.FishEar.trim(speech)
        assertTrue(trimmed.size in 8_000..12_000)
        assertEquals(100, com.skydive.assistant.voice.FishEar.trim(FloatArray(100)).size)
    }

    @Test fun `each sound frame says how long it is`() {
        val h = com.skydive.assistant.voice.AacEncoder.header(100, 16_000)
        assertEquals(7, h.size)
        assertEquals(107, ((h[3].toInt() and 3) shl 11) or ((h[4].toInt() and 255) shl 3) or ((h[5].toInt() and 255) shr 5))
    }
}

class LostConnectionTest {
    @Test fun `a connection that never got there is told apart`() {
        val ear = com.skydive.assistant.voice.FishEar("http://127.0.0.1:1/audio/transcriptions")
        assertNull(ear.transcribe(FloatArray(1600), "key"))
        assertTrue(ear.lostConnection)
    }
}

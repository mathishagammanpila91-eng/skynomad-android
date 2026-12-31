package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.voice.FishVoice
import com.skydive.assistant.voice.speechThreshold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerTest {
    @Test fun `the usual ways of saying yes are understood`() {
        for (said in listOf("Yes.", "Yeah, sure.", "Yes, approve it", "Allow it", "Go for it", "Yes, send the message", "Ok do that", "Yes, you can"))
            assertEquals(said, true, CommandParser.yesNo(said))
    }

    @Test fun `anything else is still not an approval`() {
        for (said in listOf("yes but change it", "okay so what happened", "send mum a text", "that is correct to say", "it"))
            assertNull(said, CommandParser.yesNo(said))
        assertEquals(false, CommandParser.yesNo("no, don't send it"))
    }

    @Test fun `talking at once still counts as speech`() {
        assertTrue(3000f > speechThreshold(floor = 3000f, tenths = 1))
    }

    @Test fun `a steady noisy room stops counting after three seconds`() {
        assertTrue(1500f < speechThreshold(floor = 1500f, tenths = 31))
    }

    @Test fun `bare samples are labelled for the player`() {
        val file = FishVoice.wav(ByteArray(100))
        assertEquals(144, file.size)
        assertEquals("RIFF", String(file, 0, 4))
    }
}

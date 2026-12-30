package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.voice.FishVoice
import com.skydive.assistant.voice.quietLevel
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

    @Test fun `an immediate answer still counts as speech`() {
        val floor = quietLevel(Float.MAX_VALUE, 3000f, answering = true)
        assertTrue(3000f > maxOf(floor * 3f, 500f))
    }

    @Test fun `bare samples are labelled for the player`() {
        val file = FishVoice.wav(ByteArray(100))
        assertEquals(144, file.size)
        assertEquals("RIFF", String(file, 0, 4))
    }
}

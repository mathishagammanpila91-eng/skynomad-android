package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.voice.Accent
import org.junit.Assert.assertEquals
import org.junit.Test

class AccentTest {
    @Test fun britishUnlessAmericanWasChosen() {
        assertEquals("en-GB", Accent.tag(""))
        assertEquals("en-GB", Accent.tag("si-LK"))
        assertEquals("en-US", Accent.tag("en-US"))
    }

    @Test fun aLongSpokenCommandIsUnderstood() {
        val heard = "go to YouTube and search for Rihanna's video Umbrella"
        assertEquals(AgentAction.YouTube("Rihanna's video Umbrella", false), CommandParser.parse(heard))
    }
}

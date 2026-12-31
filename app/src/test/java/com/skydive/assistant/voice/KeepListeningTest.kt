package com.skydive.assistant.voice

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.data.AgentAction
import org.junit.Assert.assertEquals
import org.junit.Test

class KeepListeningTest {
    private fun sound(n: Int) = FloatArray(n)

    @Test fun whatIsSaidWhileWritingIsNotLost() {
        val more = ArrayDeque(listOf(sound(2)))
        val written = keepListening(sound(1), { it.size }) { more.removeFirstOrNull() ?: sound(0) }
        assertEquals(listOf(1, 2), written)
    }

    @Test fun silenceWhileWritingAddsNothing() {
        assertEquals(listOf(1), keepListening(sound(1), { it.size }) { sound(0) })
    }

    @Test fun aNoisyRoomDoesNotKeepItGoingForEver() {
        assertEquals(3, keepListening(sound(1), { it.size }) { sound(1) }.size)
    }

    @Test fun questionsAboutTheScreen() {
        assertEquals(AgentAction.AskScreen(""), CommandParser.parse("ask about this screen"))
        assertEquals(AgentAction.AskScreen("is this a good price"), CommandParser.parse("about this screen, is this a good price"))
        assertEquals(AgentAction.AskScreen("how should I reply to this"), CommandParser.parse("how should I reply to this"))
        assertEquals(AgentAction.AskScreen("what does this message mean"), CommandParser.parse("what does this message mean"))
    }

    @Test fun otherCommandsAreLeftAlone() {
        listOf("explain how to make tea", "what should I say to Amma on WhatsApp tomorrow", "reply to Kasun saying ok", "on this screen tap send")
            .forEach { assert(CommandParser.parse(it) !is AgentAction.AskScreen) { it } }
    }
}

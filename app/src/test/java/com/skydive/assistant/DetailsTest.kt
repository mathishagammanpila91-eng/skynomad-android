package com.skydive.assistant

import com.skydive.assistant.agent.LineCommands
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.Details
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsTest {
    @Test
    fun savedValuesAreRemovedFromOutgoingText() {
        val saved = mapOf("email" to "sam@example.com", "name" to "Sam")
        assertEquals("[my name]: [my email]", Details.hide("SAM: sam@example.com", saved))
        assertEquals("Samsung Notes", Details.hide("Samsung Notes", saved))
    }

    @Test
    fun fillOnlyAcceptsKnownDetails() {
        val screen = LineCommands.Screen(1000, 2000, element = { Triple(10f, 20f, "Email") }, nearButton = { _, _ -> true })
        assertEquals(AgentAction.Fill(10f, 20f, "email"), (LineCommands.parse("fill 3 email", screen) as LineCommands.Line.Act).action)
        assertTrue(LineCommands.parse("fill 3 password", screen) == null)
    }
}

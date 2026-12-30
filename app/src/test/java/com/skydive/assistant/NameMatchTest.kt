package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.Library
import com.skydive.assistant.data.LibraryData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMatchTest {
    private val contacts = listOf("Radhika Perera", "Kasun Silva", "Nimal Fernando", "Dhinesh", "Amma")

    @Test fun `a misheard name finds the contact`() {
        for (heard in listOf("Radika", "Radhica", "Rathika", "Raadhika", "radika perera")) {
            assertEquals(heard, "Radhika Perera", CommandParser.closeNames(contacts, heard).first())
        }
        assertEquals("Dhinesh", CommandParser.closeNames(contacts, "Dinesh").first())
    }

    @Test fun `an unrelated name is not guessed`() {
        for (heard in listOf("Bob", "Slack", "Mum", "Jo")) assertTrue(heard, CommandParser.closeNames(contacts, heard).isEmpty())
    }

    @Test fun `everyday phrases are handled on the phone`() {
        assertEquals(AgentAction.Call("Radhika"), CommandParser.parse("give Radhika a call"))
        for (p in listOf("mute", "unmute", "make the screen brighter", "screen dimmer")) assertTrue(p, CommandParser.parse(p) is AgentAction.SetLevel)
    }

    @Test fun `corrections survive saving`() {
        val data = LibraryData(heard = mapOf("radika" to "Radhika Perera"))
        assertEquals(data.heard, Library.fromJson(Library.toJson(data, everything = false)).heard)
    }
}

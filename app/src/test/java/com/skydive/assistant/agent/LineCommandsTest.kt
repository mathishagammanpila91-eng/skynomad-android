package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.LevelTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineCommandsTest {
    private val screen = LineCommands.Screen(1000, 2000, { if (it == 12) Triple(100f, 200f, "Send") else null }, { x, _ -> x < 500f })

    private fun parse(s: String) = LineCommands.parse(s, screen)
    private fun action(s: String) = (parse(s) as LineCommands.Line.Act).action

    @Test
    fun readsOneCommandPerLine() {
        assertEquals(AgentAction.Tap(100f, 200f, "Send"), action("tap 12"))
        assertEquals(AgentAction.TapLabel("Dark mode"), action("tap Dark mode"))
        assertEquals(AgentAction.TypeText("hi there", submit = true), action("enter hi there"))
        assertEquals(AgentAction.GlobalNav("back"), action("back"))
        assertEquals(AgentAction.SetLevel(LevelTarget.MEDIA, LevelChange.By(-10)), action("level media -10"))
        assertEquals(AgentAction.SendMessage("Kasun", "running late"), action("whatsapp Kasun | running late"))
        assertEquals("Opened Chrome", (parse("done Opened Chrome") as LineCommands.Line.Done).summary)
        assertTrue(parse("confirm this sends a message") is LineCommands.Line.Confirm)
        assertEquals(LineCommands.Line.More, parse("more"))
        assertEquals(LineCommands.Line.Pass, parse("pass"))
    }

    @Test
    fun guardsTapsAndIgnoresChatter() {
        assertEquals(AgentAction.Tap(100f, 200f), action("tapxy 100 100"))
        assertTrue(parse("tapxy 900 100") is LineCommands.Line.Reject)
        assertTrue(parse("tap 99") is LineCommands.Line.Reject)
        assertNull(parse("Sure, here is what I will do:"))
        assertNull(parse("```"))
    }

    @Test
    fun newSkillsAreUnderstood() {
        assertEquals(AgentAction.ShowNumbers(true), CommandParser.parse("show numbers"))
        assertEquals(AgentAction.Turbo(false), CommandParser.parse("turn off turbo"))
        assertEquals(AgentAction.WebLookup("Sigiriya"), CommandParser.parse("look up Sigiriya"))
        assertEquals(AgentAction.CodeTemplate("python", "report"), CommandParser.parse("create a python script called report"))
        assertEquals(AgentAction.Sketch("", listOf("wake up", "eat", "work")), CommandParser.parse("sketch a flowchart of wake up, eat, then work"))
        assertEquals(AgentAction.WriteFile("shopping", "milk and eggs"), CommandParser.parse("create a file called shopping with milk and eggs"))
        assertEquals(AgentAction.ReadFile("shopping"), CommandParser.parse("read the file shopping"))
    }
}

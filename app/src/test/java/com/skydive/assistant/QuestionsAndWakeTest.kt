package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.agent.SafetyGuard
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class QuestionsAndWakeTest {
    @Test fun `near spellings of the wake word count`() {
        assertEquals("open maps", CommandParser.afterWakeWord("Hey sky nomads open maps"))
        assertEquals("open maps", CommandParser.afterWakeWord("hey sky no mat open maps"))
        assertEquals("open maps", CommandParser.afterWakeWord("Skynomad, open maps"))
    }

    @Test fun `other talk does not wake it`() {
        assertNull(CommandParser.afterWakeWord("hey sam open maps"))
        assertNull(CommandParser.afterWakeWord("hey sky mode on"))
        assertNull(CommandParser.afterWakeWord("the sky is blue"))
    }

    @Test fun `a slightly wrong app name is still found`() {
        val apps = listOf("WhatsApp", "Spotify", "Calculator", "Maps")
        assertEquals("Spotify", CommandParser.closeApp(apps, "spotifi"))
        assertEquals("Calculator", CommandParser.closeApp(apps, "calculater"))
        assertNull(CommandParser.closeApp(apps, "banana"))
    }

    @Test fun `the model's flag only counts for pay, delete and send`() {
        assertTrue(SafetyGuard.paysDeletesOrSends("This deletes the chat"))
        assertFalse(SafetyGuard.paysDeletesOrSends("This signs you out"))
    }
}

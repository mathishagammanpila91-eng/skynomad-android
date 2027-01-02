package com.skydive.assistant

import com.skydive.assistant.agent.Lessons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LessonsTest {
    @Test
    fun keepsOnlyWhatWorkedAfterTheFailure() {
        val history = listOf("Tapped Menu", "-> the screen did NOT change", "Tapped Settings", "-> the screen changed", "Typed secret")
        assertEquals("Tapped Settings", Lessons.worked(history))
        assertNull(Lessons.worked(listOf("Tapped Menu", "-> the screen changed")))
    }

    @Test
    fun findsASimilarTaskOnly() {
        val all = Lessons.add(emptyList(), "turn on dark mode in Maps", "Tapped Settings")
        assertEquals("Tapped Settings", Lessons.find(all, "turn on the dark mode in maps"))
        assertNull(Lessons.find(all, "call mum"))
    }
}

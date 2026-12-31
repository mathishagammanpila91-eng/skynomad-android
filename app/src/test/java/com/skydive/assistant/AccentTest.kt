package com.skydive.assistant

import com.skydive.assistant.voice.Accent
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AccentTest {
    @Test fun alwaysEnglish() {
        assertEquals("en-GB", Accent.tag("en-GB", Locale("si", "LK")))
        assertEquals("en-GB", Accent.tag("", Locale("si", "LK")))
        assertEquals("en-GB", Accent.tag("", Locale("en", "LK")))
        assertEquals("en-US", Accent.tag("si-LK", Locale("fr", "FR")))
        assertEquals("en-GB", Accent.tag("", Locale.UK))
    }
}

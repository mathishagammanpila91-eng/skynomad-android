package com.skydive.assistant

import com.skydive.assistant.voice.Google
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Base64

class GoogleTest {
    @Test fun appNamesAreSentAsHints() {
        val config = Google.listenBody(byteArrayOf(1, 2), "en-LK", listOf("WhatsApp")).getJSONObject("config")
        assertEquals("en-IN", config.getString("languageCode"))
        assertEquals("latest_short", config.getString("model"))
        assertEquals("WhatsApp", config.getJSONArray("speechContexts").getJSONObject(0).getJSONArray("phrases").getString(1))
        assertFalse(Google.listenBody(byteArrayOf(1), "si", emptyList()).getJSONObject("config").has("model"))
    }

    @Test fun silenceIsAnAnswer() {
        assertEquals("", Google.text(JSONObject("{}")))
        val heard = JSONObject("""{"results":[{"alternatives":[{"transcript":"open WhatsApp"}]}]}""")
        assertEquals("open WhatsApp", Google.text(heard))
    }

    @Test fun soundComesBackInsideJson() {
        val json = JSONObject().put("audioContent", Base64.getEncoder().encodeToString(byteArrayOf(9, 8, 7)))
        assertArrayEquals(byteArrayOf(9, 8, 7), Google.audio(json))
    }
}

package com.skydive.assistant

import com.skydive.assistant.voice.Azure
import com.skydive.assistant.voice.AzureEar
import com.skydive.assistant.voice.PiperVoice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AzureTest {
    @Test fun `the key can only go to Microsoft`() {
        assertEquals("southeastasia", Azure.region("Southeast Asia"))
        for (bad in listOf("", "evil.com/", "a@b", "eastus.evil.com")) assertNull(bad, Azure.region(bad))
    }

    @Test fun `Sri Lankan settings become languages Azure knows`() {
        assertEquals("en-IN", Azure.language("en-LK"))
        assertEquals("si-LK", Azure.language("si"))
        assertEquals("en-GB", Azure.language("en-GB"))
        assertEquals("en-US", Azure.language("en"))
    }

    @Test fun `replies are escaped and Sinhala gets a Sinhala voice`() {
        assertTrue("Tom &amp; &lt;x>" !in Azure.ssml("x"))
        assertTrue(Azure.ssml("Tom & <x>").contains("Tom &amp; &lt;x&gt;"))
        assertTrue(Azure.ssml("\u0d86\u0dba").contains("si-LK-ThiliniNeural"))
    }

    @Test fun `silence is not a failure`() {
        assertEquals("", AzureEar.text(JSONObject("""{"RecognitionStatus":"NoMatch"}""")))
        assertEquals("Open maps", AzureEar.text(JSONObject("""{"RecognitionStatus":"Success","NBest":[{"Display":"Open maps."}]}""")))
    }

    @Test fun `the built-in voice leaves other scripts to the phone`() {
        assertTrue(PiperVoice.canRead("Opening WhatsApp, 2 messages."))
        assertFalse(PiperVoice.canRead("\u0d86\u0dba"))
    }
}

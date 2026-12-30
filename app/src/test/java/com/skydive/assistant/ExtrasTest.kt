package com.skydive.assistant

import com.skydive.assistant.data.Library
import com.skydive.assistant.data.LibraryData
import com.skydive.assistant.data.TaughtStep
import com.skydive.assistant.safety.Fingerprint
import com.skydive.assistant.voice.VoiceLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtrasTest {
    @Test fun `send and call buttons need a fingerprint, others don't`() {
        listOf("Send", "Call", "Voice call", "Video call", "Start voice call", "Reply", "Send now", "Forward").forEach { assertTrue(it, Fingerprint.isSendOrCall(it)) }
        listOf("Calls", "Sender settings", "Search", "Refresh", "Callum", "Recall").forEach { assertFalse(it, Fingerprint.isSendOrCall(it)) }
    }

    @Test fun `voice prints compare by direction, not loudness`() {
        assertEquals(1f, VoiceLock.similarity(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 0.001f)
        assertEquals(0f, VoiceLock.similarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0.001f)
        assertEquals(0f, VoiceLock.similarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 1f)), 0.001f)
        assertEquals(0f, VoiceLock.similarity(floatArrayOf(1f), floatArrayOf(1f, 1f)), 0.001f)
    }

    @Test fun `a taught routine survives saving`() {
        val data = LibraryData(routines = mapOf("work mode" to listOf(TaughtStep("com.a", "Refresh"), TaughtStep("com.a", "Buy"))))
        assertEquals(data.routines, Library.fromJson(Library.toJson(data, everything = true)).routines)
    }
}

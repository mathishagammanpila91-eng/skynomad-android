package com.skydive.assistant

import com.skydive.assistant.voice.VoiceRecorder
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceRecorderTest {
    @Test
    fun keepsOnlyTheTalking() {
        val quiet = FloatArray(1_600)
        val talk = FloatArray(1_600) { if (it % 2 == 0) 0.1f else -0.1f }
        assertEquals(3_200, VoiceRecorder.voiced(listOf(quiet, talk, quiet, talk)).size)
        assertEquals(0, VoiceRecorder.voiced(listOf(quiet, quiet)).size)
    }
}

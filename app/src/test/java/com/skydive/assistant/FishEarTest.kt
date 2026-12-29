package com.skydive.assistant

import com.skydive.assistant.voice.FishEar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class FishEarTest {
    /** Answers one request, then closes. */
    private fun server(code: Int, reply: String, seen: MutableList<String> = mutableListOf()): ServerSocket {
        val server = ServerSocket(0)
        thread {
            server.accept().use { socket ->
                val input = socket.getInputStream()
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                val length = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                seen.add(head.toString() + String(input.readNBytes(length)))
                socket.getOutputStream().write(
                    "HTTP/1.1 $code X\r\nContent-Length: ${reply.length}\r\nConnection: close\r\n\r\n$reply".toByteArray()
                )
            }
        }
        return server
    }

    @Test fun writesAWavFile() {
        val wav = FishEar.wav(floatArrayOf(0f, 1f, -1f))
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(50, wav.size)
    }

    @Test fun sendsTheRecordingAndReadsTheWords() {
        val seen = mutableListOf<String>()
        val server = server(200, """{"text":"Open WhatsApp."}""", seen)
        val ear = FishEar("http://127.0.0.1:${server.localPort}/")
        assertEquals("Open WhatsApp", ear.transcribe(FloatArray(160), "key-123"))
        server.close()
        assertTrue("Authorization: Bearer key-123" in seen.single())
        assertTrue(FishEar.MODEL.replace("/", "\\/") in seen.single() || FishEar.MODEL in seen.single())
        assertTrue("\"format\":\"wav\"" in seen.single())
    }

    @Test fun outOfFreeRequestsFallsBackAndRests() {
        val server = server(429, """{"error":"rate limit"}""")
        val ear = FishEar("http://127.0.0.1:${server.localPort}/")
        assertNull(ear.transcribe(FloatArray(160), "key-123"))
        assertTrue(ear.resting())
        server.close()
    }
}

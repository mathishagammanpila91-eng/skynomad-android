package com.skydive.assistant

import com.skydive.assistant.voice.Numbers
import com.skydive.assistant.voice.PiperWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PiperWordsTest {
    private val known = File("src/main/assets/piper_words.txt").readLines().associate { it.substringBefore('\t') to it.substringAfter('\t') }
    private val words = PiperWords(known)
    private fun said(text: String) = String(words.sounds(text), 0, words.sounds(text).size)

    @Test fun listedWordsAreUsedWithTheirPunctuation() {
        assertEquals("${known["opening"]} ${known["whatsapp"]}.", said("Opening WhatsApp."))
    }

    @Test fun namesNobodyListedAreSoundedOut() {
        assertEquals("sˈɑnʊdʒɑ", words.sound("sanuja"))
        assertTrue(said("Message Thilini").length > said("Message").length + 4)
    }

    @Test fun numbersAreWrittenOut() {
        assertEquals("three forty five", Numbers.words("3:45").joinToString(" "))
        assertEquals("seven oh five", Numbers.words("7:05").joinToString(" "))
        assertEquals("one thousand two hundred fifty", Numbers.words("1,250").joinToString(" "))
        assertEquals("two point five", Numbers.words("2.5").joinToString(" "))
        assertEquals("zero seven seven", Numbers.words("077").joinToString(" "))
    }

    /** A sound the voice has never heard would be dropped without a word. */
    @Test fun everySoundIsOneTheVoiceKnows() {
        val tokens = File("src/test/resources/piper_tokens.txt").readLines().map { it.substringBeforeLast(' ') }.toSet()
        val text = "Sanuja, Thilini and Xavier: 12 unread, at 3:45! Café?"
        val unknown = words.sounds(text).map { String(Character.toChars(it)) }.filter { it !in tokens }
        assertEquals(emptyList<String>(), unknown)
    }
}

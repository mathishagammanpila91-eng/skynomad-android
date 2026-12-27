package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction.SendMessage
import com.skydive.assistant.data.AgentAction.SetLevel
import com.skydive.assistant.data.AgentAction.YouTube
import com.skydive.assistant.data.LevelChange.By
import com.skydive.assistant.data.LevelChange.To
import com.skydive.assistant.data.LevelTarget.*
import org.junit.Assert.*
import org.junit.Test

class CommandParserTest {
    private fun check(vararg cases: Pair<String, Any?>) =
        cases.forEach { (said, want) -> assertEquals(said, want, CommandParser.parse(said)) }

    @Test fun whatsappMessages() = check(
        "Go to WhatsApp and open the chat of Kasun Perera and send him a message saying \"hi\"" to SendMessage("Kasun Perera", "hi"),
        "open WhatsApp and open Kasun's chat and send hi" to SendMessage("Kasun", "hi"),
        "open whatsapp, find Amma and then tell her that says I'm late" to SendMessage("Amma", "I'm late"),
        "send hi to Kasun on WhatsApp" to SendMessage("Kasun", "hi"),
        "send a WhatsApp message to Kasun saying thank you" to SendMessage("Kasun", "thank you"),
        "send a message to Kasun on whatsapp saying see you at the station" to SendMessage("Kasun", "see you at the station"),
        "send Kasun a whatsapp message saying hello" to SendMessage("Kasun", "hello"),
        "text Kasun on what's app saying the meeting moved" to SendMessage("Kasun", "the meeting moved"),
        // Not fully understood: must go to the AI
        "send the file to Kasun on WhatsApp" to null,
        "send a message to Kasun on WhatsApp" to com.skydive.assistant.data.AgentAction.SendMessage("Kasun", ""),
        "send him a whatsapp message saying hi" to com.skydive.assistant.data.AgentAction.SendMessage("", "hi"),
        "open whatsapp and open Kasun's chat and send hi and then open YouTube" to null,
        "send hi to Kasun" to null,
    )

    @Test fun youtube() = check(
        "Go to YouTube and search for Shape of You" to YouTube("Shape of You", false),
        "open youtube and play the song called Manike" to YouTube("Manike", true),
        "play Shape of You on YouTube" to YouTube("Shape of You", true),
        "go to YouTube and search for Manike and play the first one" to YouTube("Manike", true),
        "search youtube for lo-fi beats" to YouTube("lo-fi beats", false),
        "go to YouTube and search a video from Rihanna called Umbrella" to YouTube("Umbrella Rihanna", false),
        "go and go into YouTube and search for a particular video by Rihanna called Diamonds" to YouTube("Diamonds Rihanna", false),
        "open up YouTube and play a song by Rihanna" to YouTube("Rihanna", true),
        "go to YouTube and search for a video called Umbrella by Rihanna please" to YouTube("Umbrella by Rihanna", false),
        "on YouTube play Umbrella" to YouTube("Umbrella", true),
        "go into YouTube and search for a particular video" to null,
        "go to YouTube and search for this song" to null,
        "open youtube and play Manike and reduce the volume" to null,
    )

    @Test fun levels() = check(
        "reduce brightness" to SetLevel(BRIGHTNESS, By(-20)),
        "turn the brightness down a bit" to SetLevel(BRIGHTNESS, By(-20)),
        "set the brightness to 30%" to SetLevel(BRIGHTNESS, To(30)),
        "Reduce the ringtone volume" to SetLevel(RINGTONE, By(-20)),
        "increase alarm volume by 10 percent" to SetLevel(ALARM, By(10)),
        "mute the phone volume" to SetLevel(MEDIA, To(0)),
        "volume up" to SetLevel(MEDIA, By(20)),
        "reduce brightness and open YouTube" to null,
        "open brightness settings" to null,
        "reduce the brightness of this photo" to null,
        "what is the volume of a sphere" to null,
    )

    @Test fun replies() {
        listOf("yes", "Yes, send it.", "okay go ahead").forEach { assertEquals(it, true, CommandParser.yesNo(it)) }
        listOf("no", "No, send it to Nimal", "don't send it", "cancel").forEach { assertEquals(it, false, CommandParser.yesNo(it)) }
        listOf("yes but change it to hello", "send it to Nimal", "what", "yesterday").forEach { assertNull(it, CommandParser.yesNo(it)) }
        assertTrue(CommandParser.isStop("Stop!")); assertTrue(CommandParser.isStop("please cancel that"))
        assertFalse(CommandParser.isStop("stop the alarm at 7"))
        assertTrue(CommandParser.isCorrection("actually send it to Nimal")); assertFalse(CommandParser.isCorrection("nothing"))
        assertTrue(CommandParser.isResume("continue please"))
        assertFalse(CommandParser.looksLikeCommand("he said it was fine"))
    }

    @Test fun pauses() {
        // One command, spoken with pauses, must survive as one command
        var heard = ""
        val waits = listOf("go to YouTube", "and search a video from Rihanna", "called", "Umbrella").map {
            heard = CommandParser.joinSpeech(heard, it)
            CommandParser.pauseAllowanceMs(heard)
        }
        assertEquals(listOf(2_500L, 1_200L, 4_000L, 1_200L), waits)
        assertEquals(YouTube("Umbrella Rihanna", false), CommandParser.parse(heard))
        assertEquals(1_200L, CommandParser.pauseAllowanceMs("scroll down"))
        assertEquals(4_000L, CommandParser.pauseAllowanceMs("Go to YouTube and search for a video."))
    }

    @Test fun contacts() {
        val names = listOf("Kasun Perera", "Kasun Silva", "Nimal", "Nimali", "nimal")
        assertEquals(listOf("Nimal"), CommandParser.pickContact(names, "nimal"))
        assertEquals(listOf("Kasun Silva"), CommandParser.pickContact(names, "kasun silva"))
        assertEquals(2, CommandParser.pickContact(names, "Kasun").size)
        assertTrue(CommandParser.pickContact(names, "Kas").isEmpty())
    }

    @Test fun levelMaths() {
        assertEquals(4, CommandParser.nextLevel(5, 0, 7, By(-20)))
        assertEquals(1, CommandParser.nextLevel(1, 0, 7, By(-20))) // "reduce" never silences
        assertEquals(0, CommandParser.nextLevel(0, 0, 7, By(-20))) // and never gets louder
        assertEquals(7, CommandParser.nextLevel(7, 0, 7, By(20)))
        assertEquals(0, CommandParser.nextLevel(5, 0, 7, To(0)))
        assertEquals(1, CommandParser.nextLevel(5, 0, 7, To(1)))
    }

    @Test fun recovery() {
        assertEquals(400L, CommandParser.micRetryDelayMs(0)); assertEquals(10_000L, CommandParser.micRetryDelayMs(99))
        assertFalse(CommandParser.isRetryable("HTTP 401: bad key")); assertTrue(CommandParser.isRetryable("HTTP 429: slow"))
        assertTrue(CommandParser.isRetryable("timeout"))
        val s = StuckDetector()
        assertEquals(listOf(0, 1, 2, 0), listOf(s.repeats(1, "a"), s.repeats(1, "a"), s.repeats(1, "a"), s.repeats(2, "a")))
    }

    @Test fun safetyGuard() {
        fun review(a: com.skydive.assistant.data.AgentAction) = SafetyGuard.inspect(a, emptyList()).needsReview
        assertTrue(review(com.skydive.assistant.data.AgentAction.Tap(1f, 1f, "Send")))
        assertFalse(review(com.skydive.assistant.data.AgentAction.Tap(1f, 1f, "Wireless")))
        assertTrue(review(com.skydive.assistant.data.AgentAction.TypeText("hi", submit = true)))
        assertFalse(review(com.skydive.assistant.data.AgentAction.TypeText("hi")))
        assertTrue(review(com.skydive.assistant.data.AgentAction.TapLabel("send")))
    }
}

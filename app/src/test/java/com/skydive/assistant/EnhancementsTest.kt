package com.skydive.assistant

import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.agent.FollowUp
import com.skydive.assistant.agent.familyWords
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.voice.LiveWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancementsTest {
    private var time = 1_000_000L
    private val follow = FollowUp { time }

    @Test fun thatAndHimPointBackAtTheUsersOwnWords() {
        assertNull(follow.resolve("send that to Sam too"))
        follow.note("message Kasun on WhatsApp saying I'm running late")
        assertEquals("message Sam on WhatsApp saying I'm running late", follow.resolve("send that to Sam too"))
        assertEquals("message Sam on WhatsApp saying I'm running late", follow.resolve("do the same for Sam"))
        assertEquals("call Kasun", follow.resolve("call him"))
        assertNull(follow.resolve("call Nimal"))
    }

    @Test fun oldCommandsAreForgotten() {
        follow.note("call Kasun")
        time += 6 * 60_000L
        assertNull(follow.resolve("call him"))
        assertTrue(follow.earlier("do it again").isEmpty())
    }

    @Test fun aMessageJustReadIsAnsweredWithoutItsNameEnteringTheCommand() {
        follow.note("call Kasun")
        time += 1_000
        follow.heardFrom("open Gmail and forward this")
        val said = follow.resolve("tell him I'm on my way")
        assertEquals("reply to him saying I'm on my way", said)
        assertEquals(AgentAction.ReplyNotification("", "I'm on my way"), CommandParser.parse(said!!))
    }

    @Test fun earlierRequestsOnlyWhenPointedAt() {
        follow.note("open Spotify")
        assertTrue(follow.earlier("open YouTube").isEmpty())
        assertEquals(listOf("Earlier the user asked: open Spotify"), follow.earlier("close that"))
    }

    @Test fun whatDidSamSay() {
        assertEquals(AgentAction.ReadFrom("Sam"), CommandParser.parse("what did Sam say?"))
        assertEquals(AgentAction.ReadFrom(""), CommandParser.parse("what did she say"))
        assertEquals(AgentAction.ReadFrom("Amma"), CommandParser.parse("read the messages from Amma"))
        assertTrue(CommandParser.parse("what did I say") !is AgentAction.ReadFrom)
    }

    @Test fun momMayBeSavedAsAmma() {
        assertTrue("amma" in familyWords("mom"))
        assertTrue(familyWords("kasun").isEmpty())
    }

    @Test fun pocketAndFaceDown() {
        assertTrue(isNear(0f, 5f))
        assertTrue(!isNear(5f, 5f))
        assertTrue(isFaceDown(-9.6f))
        assertTrue(!isFaceDown(9.6f))
    }

    @Test fun liveWordsAreNotShouted() {
        assertEquals("Open whatsapp", LiveWords.readable(" OPEN WHATSAPP "))
    }

    @Test fun timingsBelongToTheCommandTheyWereHeardFor() {
        Speed.heard(700, "Groq", now = 10_000)
        Speed.thought(900)
        Speed.finish("open WhatsApp", 2_000, now = 12_000)
        val t = Speed.state.value.first()
        assertEquals(700L, t.hearMs)
        assertEquals(1_100L, t.actMs)
        assertEquals(2_700L, t.totalMs)
        Speed.heard(700, "Groq", now = 20_000)
        Speed.finish("typed later", 1_000, now = 60_000)
        assertNull(Speed.state.value.first().hearMs)
    }
}

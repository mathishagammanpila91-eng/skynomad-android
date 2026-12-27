package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentAction.*
import com.skydive.assistant.data.FileQuery
import com.skydive.assistant.data.MediaKey
import com.skydive.assistant.data.OfficeEdit
import com.skydive.assistant.data.OfficeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class SkillsTest {
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0) // a Monday
    private val problems = ArrayList<String>()

    private fun check(vararg cases: Pair<String, AgentAction?>) {
        for ((said, want) in cases) {
            val got = CommandParser.parse(said, now)
            if (got != want) problems.add("\"$said\"\n   want $want\n   got  $got")
        }
    }

    private fun done() = assertTrue("${problems.size} wrong:\n" + problems.joinToString("\n"), problems.isEmpty())
    private fun at(day: Int, h: Int, m: Int = 0, month: Int = 12, year: Int = 2026) = LocalDateTime.of(year, month, day, h, m)

    @Test
    fun naturalWhatsApp() {
        val late = "I'll be late to the meeting"
        check(
            "go to WhatsApp, search for Kasun's chat, and tell him, hi, $late" to SendMessage("Kasun", "hi, $late"),
            "go to WhatsApp search for Kasun's chat and tell him hi $late" to SendMessage("Kasun", "hi $late"),
            "go to WhatsApp and search for Kasun and tell him hi $late" to SendMessage("Kasun", "hi $late"),
            "open WhatsApp, find Kasun Perera and say $late" to SendMessage("Kasun Perera", late),
            "open WhatsApp and go to Amma's chat and send I am coming home" to SendMessage("Amma", "I am coming home"),
            "go to WhatsApp and open the chat with Nimal and type hello how are you" to SendMessage("Nimal", "hello how are you"),
            "tell Kasun on WhatsApp that $late" to SendMessage("Kasun", late),
            "tell Kasun $late" to SendMessage("Kasun", late),
            "tell Amma to call me" to SendMessage("Amma", "call me"),
            "let Kasun know $late" to SendMessage("Kasun", late),
            "let Kasun know that $late" to SendMessage("Kasun", late),
            "message Kasun Perera saying $late" to SendMessage("Kasun Perera", late),
            "WhatsApp Kasun and say $late" to SendMessage("Kasun", late),
            "send Kasun a WhatsApp message saying $late" to SendMessage("Kasun", late),
            "send a message to Kasun on WhatsApp saying $late" to SendMessage("Kasun", late),
            "send hello to Kasun on WhatsApp" to SendMessage("Kasun", "hello"),
            "text Kasun on WhatsApp $late" to SendMessage("Kasun", late),
            "tell my boss I'm running 10 minutes late" to SendMessage("my boss", "I'm running 10 minutes late"),
            // No name or no text: the app asks for it.
            "go to WhatsApp, search for this guy's chat, and tell him, hi, $late" to SendMessage("", "hi, $late"),
            "send a message to Kasun" to SendMessage("Kasun", ""),
            "send a WhatsApp message to Kasun Perera" to SendMessage("Kasun Perera", ""),
            "tell Kasun, Nimal and Amma that dinner is at 8" to MessageMany(listOf("Kasun", "Nimal", "Amma"), "dinner is at 8"),
            "send a message to Kasun and Nimal saying the meeting is cancelled" to MessageMany(listOf("Kasun", "Nimal"), "the meeting is cancelled"),
            "open Kasun's chat" to OpenChat("Kasun"),
            "open WhatsApp and go to Kasun's chat" to OpenChat("Kasun"),
            "open the chat with Kasun Perera" to OpenChat("Kasun Perera"),
            "go to WhatsApp and search for Kasun" to OpenChat("Kasun"),
            "video call Amma on WhatsApp" to WhatsAppCall("Amma", true),
            "WhatsApp call Kasun" to WhatsAppCall("Kasun", false),
            "call Kasun on WhatsApp" to WhatsAppCall("Kasun", false),
            "make a video call to Amma" to WhatsAppCall("Amma", true),
            "video call my wife" to WhatsAppCall("my wife", true),
            "send my last photo to Kasun" to SendPhoto("Kasun", false),
            "send the photo to Kasun on WhatsApp" to SendPhoto("Kasun", false),
            "send Kasun the latest screenshot" to SendPhoto("Kasun", true),
            "share the picture I just took with Amma" to SendPhoto("Amma", false),
            // Not messages
            "tell me a joke" to null,
            "go to WhatsApp" to null,
            "send the file to Kasun on WhatsApp" to null,
            "send hi to Kasun and open YouTube" to null,
        )
        done()
    }

    @Test
    fun callsTextsEmail() {
        check(
            "call Amma" to Call("Amma"), "call Kasun Perera please" to Call("Kasun Perera"), "call 077 123 4567" to Call("0771234567"),
            "call my boss" to Call("my boss"), "ring Nimal" to Call("Nimal"), "call him" to Call(""),
            "call Amma and open YouTube" to null, "call me at 5" to null,
            "text Nimal I'm on my way" to Sms("Nimal", "I'm on my way"),
            "send a text to Nimal saying I'm on my way" to Sms("Nimal", "I'm on my way"),
            "send an SMS to Nimal Silva saying hello" to Sms("Nimal Silva", "hello"),
            "send Nimal a text saying see you soon" to Sms("Nimal", "see you soon"),
            "text Amma" to Sms("Amma", ""),
            "email Kasun about the meeting saying I can't come" to Email("Kasun", "The meeting", "I can't come"),
            "send an email to Kasun saying the report is ready" to Email("Kasun", "", "the report is ready"),
            "send an email to kasun at gmail dot com about lunch" to Email("kasun@gmail.com", "Lunch", ""),
            "email Kasun" to Email("Kasun", "", ""),
            "open email" to null,
            "read my notifications" to ReadNotifications, "do I have any new messages" to ReadNotifications, "check my messages" to ReadNotifications,
            "reply to Kasun saying ok I'll come" to ReplyNotification("Kasun", "ok I'll come"),
            "reply I'll call you later" to ReplyNotification("", "I'll call you later"),
            "reply to that saying thanks" to ReplyNotification("", "thanks"),
        )
        done()
    }

    @Test
    fun time() {
        check(
            "wake me at 6:30" to SetAlarm(at(29, 6, 30)), "wake me up at 6 30 tomorrow" to SetAlarm(at(29, 6, 30)),
            "set an alarm for 6:30 am" to SetAlarm(at(29, 6, 30)), "set an alarm for 7 pm" to SetAlarm(at(28, 19)),
            "set alarm 5 a.m." to SetAlarm(at(29, 5)), "wake me up at half past five" to SetAlarm(at(29, 5, 30)),
            "set an alarm in 20 minutes" to SetAlarm(at(28, 10, 20)), "wake me at six thirty in the evening" to SetAlarm(at(28, 18, 30)),
            "set an alarm" to null, "set an alarm for 6 and open YouTube" to null,
            "set a timer for 10 minutes" to SetTimer(600), "start a 5 minute timer" to SetTimer(300),
            "set a timer for 1 hour and 30 minutes" to SetTimer(5400), "timer for half an hour" to SetTimer(1800), "set a timer for an hour and a half" to SetTimer(5400),
            "remind me to pay the bill at 5" to Remind("pay the bill", at(28, 17)),
            "remind me to call Amma tomorrow at 9 am" to Remind("call Amma", at(29, 9)),
            "remind me in 20 minutes to check the oven" to Remind("check the oven", at(28, 10, 20)),
            "remind me tomorrow evening to water the plants" to Remind("water the plants", at(29, 18)),
            "set a reminder for Friday at 3 to send the report" to Remind("send the report", LocalDateTime.of(2027, 1, 1, 15, 0)),
            "remind me on January 5th to renew the licence" to Remind("renew the licence", LocalDateTime.of(2027, 1, 5, 9, 0)),
            "remind me to buy milk" to Remind("buy milk", null),
            "add a meeting tomorrow at 3" to AddEvent("Meeting", at(29, 15), false),
            "add a meeting with Kasun on Friday at 10 am to my calendar" to AddEvent("Meeting with Kasun", LocalDateTime.of(2027, 1, 1, 10, 0), false),
            "schedule a dentist appointment for 5th January at 4 30 pm" to AddEvent("Dentist appointment", LocalDateTime.of(2027, 1, 5, 16, 30), false),
            "take me to Kandy" to Directions("Kandy"), "navigate to Galle Face Green" to Directions("Galle Face Green"),
            "how do I get to the airport" to Directions("the airport"), "directions to Kandy on Google Maps" to Directions("Kandy"),
            "navigate to youtube.com" to null,
        )
        assertEquals(at(28, 14), TimeParser.find("today at 2", now)!!.at)
        assertEquals(at(29, 0), TimeParser.find("at midnight", now)!!.at)
        assertEquals(at(28, 21), TimeParser.find("tonight at 9", now)!!.at)
        assertEquals(LocalDateTime.of(2027, 1, 4, 9, 0), TimeParser.find("next Monday", now)!!.at)
        assertNull(TimeParser.find("buy 3 apples", now))
        done()
    }

    @Test
    fun controlsAndSaved() {
        check(
            "pause the music" to Media(MediaKey.PAUSE), "pause" to Media(MediaKey.PAUSE), "next song" to Media(MediaKey.NEXT), "skip this song" to Media(MediaKey.NEXT),
            "previous track" to Media(MediaKey.PREVIOUS), "resume the music" to Media(MediaKey.PLAY), "play the next song" to Media(MediaKey.NEXT),
            "turn on the torch" to Torch(true), "flashlight off" to Torch(false), "turn the flashlight off" to Torch(false),
            "turn on do not disturb" to DoNotDisturb(true), "disable do not disturb" to DoNotDisturb(false),
            "take a screenshot" to Screenshot,
            "take a note buy milk and bread" to SaveNote("buy milk and bread"), "take a note: the wifi code is on the fridge" to SaveNote("the wifi code is on the fridge"),
            "note that Kasun owes me 500" to SaveNote("Kasun owes me 500"), "write down call the bank" to SaveNote("call the bank"), "take a note" to SaveNote(""),
            "read my notes" to ReadNotes, "show me my notes" to ReadNotes,
            "when I say work mode, turn on do not disturb and open Slack" to SaveShortcut("work mode", "turn on do not disturb and open Slack"),
            "when I say good night turn off the torch and set an alarm for 6 am" to SaveShortcut("good night", "turn off the torch and set an alarm for 6 am"),
            "create a shortcut called gym that opens Spotify" to null,
            "create a shortcut called gym time to open Spotify" to SaveShortcut("gym time", "open Spotify"),
            "list my shortcuts" to ListShortcuts, "what are my shortcuts" to ListShortcuts, "forget the shortcut work mode" to Forget("work mode"),
            "my boss is Nimal Perera" to SaveNickname("boss", "Nimal Perera"), "remember that my wife is Sanduni" to SaveNickname("wife", "Sanduni"),
            "when I say bro I mean Kasun Perera" to SaveNickname("bro", "Kasun Perera"),
            "do that again" to RepeatLast, "repeat" to RepeatLast, "what did you do today" to ReadHistory, "show me the history" to ReadHistory,
            "summarise this chat" to Summarise, "summarize the screen" to Summarise, "summarise" to Summarise,
            "translate this to Sinhala" to Translate("Sinhala"), "translate this" to Translate("English"), "translate the screen into Tamil" to Translate("Tamil"),
            "translate good morning to French" to Translate("French", "good morning"),
            "check for updates" to CheckUpdate, "is there a new version" to CheckUpdate, "check my setup" to CheckSetup, "check permissions" to CheckSetup,
            "speak in Sinhala" to VoiceLanguage("si-LK"), "switch to English" to VoiceLanguage(""),
            "turn on hey skynomad" to WakeWord(true), "turn off hands free" to WakeWord(false),
        )
        done()
    }

    @Test
    fun filesAndOffice() {
        val pdf = listOf("pdf")
        check(
            "open the PDF I downloaded yesterday" to FindFile(FileQuery(pdf, emptyList(), LocalDate.of(2026, 12, 27))),
            "open the last PDF" to FindFile(FileQuery(pdf)), "find the invoice PDF" to FindFile(FileQuery(pdf, listOf("invoice"))),
            "open the file called budget" to FindFile(FileQuery(emptyList(), listOf("budget"))),
            "open Excel" to null, "open PowerPoint" to null, "open file manager" to null,
            "create an Excel sheet for my monthly expenses" to CreateOffice(OfficeKind.EXCEL, "my monthly expenses"),
            "make a PowerPoint about climate change" to CreateOffice(OfficeKind.POWERPOINT, "climate change"),
            "create a new spreadsheet" to CreateOffice(OfficeKind.EXCEL, ""), "make a sales presentation" to CreateOffice(OfficeKind.POWERPOINT, "sales"),
            "create a 5 slide presentation on solar power" to CreateOffice(OfficeKind.POWERPOINT, "solar power, 5 slides"),
            "put 500 in B4" to EditOffice(OfficeEdit.SetCell("B4", "500")), "put 500 in before" to EditOffice(OfficeEdit.SetCell("B4", "500")),
            "write total sales in cell a 10" to EditOffice(OfficeEdit.SetCell("A10", "total sales")), "change C3 to 1,250" to EditOffice(OfficeEdit.SetCell("C3", "1,250")),
            "add a total under this column" to EditOffice(OfficeEdit.Total(null)), "add a total for column C" to EditOffice(OfficeEdit.Total("C")),
            "add a row with rent, 45000 and paid" to EditOffice(OfficeEdit.AddRow(listOf("rent", "45000", "paid"))),
            "change this slide's title to Our Plan" to EditOffice(OfficeEdit.SlideTitle(null, "Our Plan")),
            "change this slides title to Our Plan" to EditOffice(OfficeEdit.SlideTitle(null, "Our Plan")),
            "change the title of slide 2 to Our Plan" to EditOffice(OfficeEdit.SlideTitle(2, "Our Plan")),
            "change the title of the last slide to Thank You" to EditOffice(OfficeEdit.SlideTitle(-1, "Thank You")),
            "add a slide about pricing" to EditOffice(OfficeEdit.AddSlide("pricing")), "undo" to UndoOffice, "undo that" to UndoOffice,
        )
        assertTrue(SkillParser.matches(FileQuery(pdf, listOf("invoice")), "Invoice_March.PDF", LocalDate.now()))
        assertTrue(!SkillParser.matches(FileQuery(pdf, listOf("invoice")), "Invoice.docx", LocalDate.now()))
        assertEquals(2, SkillParser.slideAnswer("slide two")); assertEquals(3, SkillParser.slideAnswer("the third one")); assertEquals(-1, SkillParser.slideAnswer("the last one"))
        done()
    }

    /** Things that must still reach the older rules or the AI. */
    @Test
    fun leftAlone() {
        for (s in listOf("open settings", "scroll down", "go back", "open YouTube", "search for pizza", "turn on wifi", "Open Settings, go to Battery, turn on battery saver",
            "add milk to my shopping list in Keep", "book a table for two", "what's the weather", "open the camera", "type hello", "play", "make it brighter please and then open maps")) {
            val got = CommandParser.parse(s, now)
            if (got != null && got !is SetLevel && s != "play") problems.add("$s -> $got")
        }
        done()
    }

    @Test
    fun corrections() {
        val msg = "I'll be 5 minutes late"
        fun e(s: String) = CommandParser.editMessage(msg, s)
        assertEquals("10 minutes late", e("change it to 10 minutes late"))
        assertEquals("I'll be 10 minutes late", e("no, change it to I'll be 10 minutes late"))
        assertEquals("I'll be 10 minutes late", e("change 5 to 10"))
        assertEquals("$msg sorry", e("add sorry"))
        assertEquals("I can't come", e("say I can't come instead"))
        for (s in listOf("yes", "no", "cancel", "go ahead")) assertNull(e(s))
    }

    @Test
    fun latePhrases() {
        fun c(last: String, said: String) = CommandParser.continueCommand(last, said)
        assertEquals("open Amma's chat and tell her I'm late", c("open Amma's chat", "and tell her I'm late"))
        assertEquals(SendMessage("Amma", "I'm late"), CommandParser.parse("go to WhatsApp and search for Amma's chat and tell her I'm late", now))
        assertEquals("open YouTube", c("tell Amma hello", "and open YouTube")) // "hello" must not be sent twice
        assertEquals("open YouTube", c("call Amma", "then open YouTube"))
        assertNull(c("open Amma's chat", "open YouTube")); assertNull(c("", "and open YouTube"))
        assertEquals(3_000L, CommandParser.pauseAllowanceMs("go to WhatsApp and search for Amma's chat"))
    }

    @Test
    fun wakeWordAndSinhala() {
        assertEquals("open YouTube", CommandParser.afterWakeWord("hey Sky Nomad open YouTube"))
        assertEquals("", CommandParser.afterWakeWord("Hey Skynomad"))
        assertEquals("call Amma", CommandParser.afterWakeWord("ok so hey sky no mad, call Amma"))
        assertNull(CommandParser.afterWakeWord("the sky is blue")); assertNull(CommandParser.afterWakeWord("open YouTube"))
        assertEquals("turn on the torch", SinhalaCommands.toEnglish("ටෝච් එක දාන්න")); assertEquals("open WhatsApp", SinhalaCommands.toEnglish("වට්ස්ඇප් එක අරින්න"))
        assertEquals(true, CommandParser.yesNo("ඔව්")); assertEquals(false, CommandParser.yesNo("එපා"))
        assertTrue(CommandParser.isStop("නවත්වන්න")); assertNull(SinhalaCommands.toEnglish("කසුන්ට මැසේජ් එකක් යවන්න"))
    }
}

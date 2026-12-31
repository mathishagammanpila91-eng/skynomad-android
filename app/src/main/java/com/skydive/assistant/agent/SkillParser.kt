package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.FileQuery
import com.skydive.assistant.data.MediaKey
import com.skydive.assistant.data.OfficeEdit
import com.skydive.assistant.data.OfficeKind
import java.time.LocalDate
import java.time.LocalDateTime

/** Phone skills other than WhatsApp, YouTube and levels. Same rule as [CommandParser]: null when unsure. */
object SkillParser {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private fun String.clean() = trim(' ', ',', '.', '"', '\'')

    /** These hold other commands or free text, so they are looked at before anything else. */
    fun parseFirst(raw: String, now: LocalDateTime): AgentAction? =
        shortcut(raw) ?: note(raw) ?: reminder(raw, now)

    fun parse(raw: String, now: LocalDateTime): AgentAction? =
        media(raw) ?: controls(raw) ?: alarm(raw, now) ?: event(raw, now) ?: notifications(raw) ?: call(raw) ?: sms(raw) ?: email(raw) ?:
        nickname(raw) ?: about(raw) ?: extras(raw) ?: ai(raw) ?: createOffice(raw) ?: editOffice(raw) ?: file(raw, now) ?: directions(raw)

    // ---- Numbers, turbo, files, code, sketches, web ----

    private val numberLabels = rx("""^(show|hide|clear|remove)\s+(?:(?:me\s+)?(?:the\s+)?)?numbers$""")
    private val turbo = rx("""^(?:(?:turn|switch)\s+(on|off)\s+turbo(?:\s+mode)?|turbo(?:\s+mode)?\s+(on|off))$""")
    private val lookUp = rx("""^(?:look\s+up|search\s+(?:the\s+web|online|wikipedia)\s+for)\s+(.+)$""")
    private val code = rx("""^(?:create|make|write|new)\s+(?:me\s+)?(?:a\s+|an\s+)?(python|kotlin|java|javascript|html|shell|bash)\s+(?:code\s+)?(?:template|script|file|page|program)(?:\s+(?:called|named)\s+(.+))?$""")
    private val sketch = rx("""^(?:sketch|draw)\s+(?:me\s+)?(?:a\s+|an\s+)?(?:(?:flow\s?chart|diagram|sketch)\s+)?(?:(?:called|titled)\s+(.+?)\s+)?(?:of|with|for|showing)\s*:?\s+(.+)$""")
    private val writeFile = rx("""^(?:create|make|write|save)\s+(?:a\s+)?(?:new\s+)?(?:text\s+)?file\s+(?:called|named)\s+(.+?)\s+(?:with|saying|containing)\s+(.+)$""")
    private val readFile = rx("""^read\s+(?:me\s+)?(?:out\s+)?(?:the\s+|my\s+)?(?:text\s+)?file\s+(?:(?:called|named)\s+)?(.+)$""")

    private fun extras(raw: String): AgentAction? {
        numberLabels.find(raw)?.let { return AgentAction.ShowNumbers(it.groupValues[1].equals("show", true)) }
        turbo.find(raw)?.let { m -> return AgentAction.Turbo((m.groupValues[1] + m.groupValues[2]).equals("on", true)) }
        writeFile.find(raw)?.let { return AgentAction.WriteFile(it.groupValues[1].clean(), it.groupValues[2].trim()) }
        readFile.find(raw)?.let { return AgentAction.ReadFile(it.groupValues[1].clean()) }
        code.find(raw)?.let { return AgentAction.CodeTemplate(it.groupValues[1].lowercase(), it.groupValues[2].clean()) }
        sketch.find(raw)?.let { m ->
            val steps = m.groupValues[2].split(rx("""\s*(?:,|;|->|\bthen\b)\s*""")).map { it.clean().removePrefix("and ").trim() }.filter { it.isNotEmpty() }
            if (steps.size >= 2) return AgentAction.Sketch(m.groupValues[1].clean(), steps.take(12))
        }
        lookUp.find(raw)?.let { return AgentAction.WebLookup(it.groupValues[1].clean()) }
        return null
    }

    // ---- Shortcuts, nicknames, notes, history ----

    private val sayDo = rx("""^(?:when(?:ever)?|if)\s+i\s+say\s+(.+)$""")
    private val newShortcut = rx("""^(?:create|make|add|save)\s+(?:a\s+|an\s+)?(?:new\s+)?shortcut\s+(?:called|named|for|with\s+the\s+name)\s+(.+)$""")
    private val listShortcuts = rx("""^(?:what\s+(?:are|shortcuts)|list|show|read|tell\s+me)\s+(?:me\s+)?(?:my\s+|all\s+my\s+|do\s+i\s+have|the\s+)?\s*(?:shortcuts)?(?:\s+do\s+i\s+have)?$""")
    private val forget = rx("""^(?:forget|delete|remove)\s+(?:the\s+|my\s+)?(?:shortcut|nickname)\s+(?:called\s+|named\s+|for\s+)?(.+)$""")

    private fun shortcut(raw: String): AgentAction? {
        if (raw.contains("shortcut", true) && listShortcuts.matches(raw)) return AgentAction.ListShortcuts
        forget.find(raw)?.let { return AgentAction.Forget(it.groupValues[1].clean()) }
        val body = (sayDo.find(raw) ?: newShortcut.find(raw))?.groupValues?.get(1) ?: return null
        // Speech has no commas: the name ends where the first command starts.
        val words = body.split(Regex("\\s+"))
        for (n in 1..minOf(5, words.size - 1)) {
            val steps = words.drop(n).joinToString(" ").replace(rx("""^(?:(?:that|to|which|you\s+should|you|please|i\s+want\s+you\s+to|do|it\s+should|and|then)\s+)+"""), "")
            if (CommandParser.looksLikeCommand(steps)) {
                return AgentAction.SaveShortcut(words.take(n).joinToString(" ").trim(' ', ',', ':', '"', '\'').lowercase(), steps.clean())
            }
        }
        return null
    }

    private const val RELATION = """boss|manager|wife|husband|mother|mom|mum|father|dad|brother|sister|son|daughter|friend|best\s+friend|girlfriend|boyfriend|partner|teacher|doctor|driver|uncle|aunt|cousin|neighbou?r|landlord|assistant|lawyer|accountant"""
    private val nickKnown = rx("""^(?:remember\s+(?:that\s+)?)?my\s+($RELATION)(?:'s\s+name)?\s+is\s+(?:called\s+|named\s+)?(.+)$""")
    private val nickAny = rx("""^(?:remember\s+(?:that\s+)?(?:my\s+)?(.{2,30}?)\s+is|(?:my\s+)?(.{2,30}?)\s+means|when\s+i\s+say\s+(?:my\s+)?(.{2,30}?)\s*,?\s+i\s+mean)\s+(.+)$""")

    private fun nickname(raw: String): AgentAction? {
        val known = nickKnown.find(raw)?.groupValues
        val g = nickAny.find(raw)?.groupValues
        val nick = known?.get(1) ?: g?.let { it[1] + it[2] + it[3] } ?: return null
        val name = (known?.get(2) ?: g!![4]).clean()
        if (name.split(' ').size > 4 || nick.split(' ').size > 3 || name.isBlank() || rx("""(?:what|this|that|it|which)\b.*""").matches(nick)) return null
        return AgentAction.SaveNickname(nick.clean().lowercase(), name)
    }

    private val noteText = rx("""^(?:(?:take|make|write|add|save|create)\s+(?:down\s+)?(?:a|an|this)?\s*(?:new\s+|quick\s+|voice\s+)?note|note(?:\s+down)?|write\s+down)\b\s*(?:(?:that\s+says|saying|that|to\s+self|of|:)\s*)?[,:]?\s*(.*)$""")
    private val readNotes = rx("""^(?:read|show|open|what\s+are|tell\s+me)\s+(?:me\s+)?(?:out\s+)?my\s+notes$""")

    private fun note(raw: String): AgentAction? {
        if (readNotes.matches(raw)) return AgentAction.ReadNotes
        val text = noteText.find(raw)?.groupValues?.get(1)?.clean() ?: return null
        return if (anotherTask.containsMatchIn(text)) null else AgentAction.SaveNote(text)
    }

    /** Free text often holds "and call Amma": only a clear new phone task ends it. */
    private val anotherTask = rx("""\b(?:and\s+then|then)\s+(?:open|go\s+to|play|search|send|call|turn|set|close)\b|\band\s+(?:open|go\s+to|turn)\b""")

    private val history = rx("""^(?:what\s+(?:have|did)\s+(?:you|skynomad)\s+(?:do|done|been\s+doing)(?:\s+(?:today|so\s+far|for\s+me|recently))*|(?:show|read|open|tell)\s+(?:me\s+)?(?:your|my|the)\s+history)$""")
    private val repeat = rx("""^(?:(?:do|say|run|try|play)\s+(?:that|it|this)\s+again|repeat(?:\s+(?:that|it|the\s+last\s+(?:one|command|thing|task)))?|once\s+more|one\s+more\s+time|(?:do|run)\s+the\s+last\s+(?:one|command|thing)\s+again)$""")
    private val update = rx("""^(?:(?:check|look)\s+for\s+(?:an?\s+|any\s+)?(?:new\s+|skynomad\s+)*(?:updates?|versions?)|(?:is\s+there|do\s+you\s+have)\s+(?:an?\s+|any\s+)?(?:new\s+)?(?:updates?|version)(?:\s+(?:available|of\s+skynomad))?|update\s+(?:skynomad|yourself))$""")
    private val setup = rx("""^(?:check|test|show|fix)\s+(?:me\s+)?(?:my\s+|the\s+|your\s+|skynomad(?:'s)?\s+)?(?:set\s?up|permissions?)$|^(?:what|which)\s+permissions?\s+(?:are|is|do\s+you)\s+(?:missing|need)$|^what(?:'s|\s+is)\s+missing$""")
    private val language = rx("""^(?:(?:speak|listen|talk)(?:\s+to\s+me)?\s+in|(?:switch|change|set)(?:\s+(?:the\s+|my\s+|your\s+)?(?:voice\s+)?(?:language|voice))?\s+to)\s+(english)$""")
    private val wake = rx("""^(?:turn|switch)\s+(on|off)\s+(?:the\s+)?(?:hey\s+sky\s?nomad|hands[- ]?free|wake\s+word)(?:\s+mode)?$""")

    private fun about(raw: String): AgentAction? {
        wake.find(raw)?.let { return AgentAction.WakeWord(it.groupValues[1].equals("on", true)) }
        language.find(raw)?.let { return AgentAction.VoiceLanguage("") }
        return when {
            history.matches(raw) -> AgentAction.ReadHistory
            repeat.matches(raw) -> AgentAction.RepeatLast
            update.matches(raw) -> AgentAction.CheckUpdate
            setup.matches(raw) -> AgentAction.CheckSetup
            else -> null
        }
    }

    // ---- Time ----

    private val remind = rx("""^(?:remind\s+me|(?:set|add|create|make)\s+(?:a\s+|an\s+)?reminder(?:\s+for\s+me)?)\b\s*(.*)$""")
    private val leadIn = rx("""^(?:(?:to|about|that|for|of|saying|and)\s+)+""")

    private fun reminder(raw: String, now: LocalDateTime): AgentAction? {
        val body = remind.find(raw)?.groupValues?.get(1) ?: return null
        if (anotherTask.containsMatchIn(body)) return null
        val time = TimeParser.find(body, now)
        val text = (time?.rest ?: body).replace(leadIn, "").replace(rx("""\s+(?:at|on|for|by)$"""), "").clean()
        return AgentAction.Remind(text, time?.at)
    }

    private val alarmRx = rx("""^(?:wake\s+me(?:\s+up)?|(?:set|add|create|make|put)\s+(?:an?\s+|my\s+|the\s+)?(?:new\s+)?alarm(?:\s+clock)?|alarm)\b\s*(.*)$""")
    private val timerRx = rx("""^(?:set|start|create|make|put|run)?\s*(?:a\s+|an\s+|the\s+)?(.*?)\s*\btimer\b\s*(.*)$""")

    private fun alarm(raw: String, now: LocalDateTime): AgentAction? {
        alarmRx.find(raw)?.groupValues?.get(1)?.let { body ->
            val t = TimeParser.find(if (body.firstOrNull()?.isDigit() == true) "at $body" else body, now, alarm = true) ?: return null
            // Extra words ("and open YouTube") mean there is more to do.
            return if (t.hasTime && t.rest.replace(rx("""\b(?:up|please|for|at|me|on)\b"""), "").isBlank()) AgentAction.SetAlarm(t.at) else null
        }
        val m = timerRx.find(raw)?.groupValues ?: return null
        val span = "${m[1]} ${m[2]}".replace(rx("""\b(?:for|of|please|a\s+timer)\b"""), " ").trim()
        val seconds = TimeParser.seconds(span) ?: return null
        return if (span.split(Regex("\\s+")).size <= 8 && seconds <= 86_400 && !anotherTask.containsMatchIn(span)) AgentAction.SetTimer(seconds.toInt()) else null
    }

    private val eventRx = rx("""^(?:add|create|schedule|make|book|set\s+up|put)\s+(?:an?\s+|the\s+|my\s+)?(.+)$""")
    private val calendarWords = rx("""\b(?:calendar|meeting|event|appointment|schedule)\b""")

    private fun event(raw: String, now: LocalDateTime): AgentAction? {
        val body = eventRx.find(raw)?.groupValues?.get(1) ?: return null
        if (!(calendarWords.containsMatchIn(raw)) || CommandParser.hasNextTask(body)) return null
        val t = TimeParser.find(body, now) ?: return null
        val title = t.rest.replace(rx("""\s*\b(?:to|in|into|on)\s+(?:my|the)\s+calendar\b"""), "")
            .replace(rx("""^(?:new\s+)?(?:calendar\s+)?(?:event|calendar)\s*(?:called|named|for|titled)?\s*"""), "")
            .replace(rx("""\s+(?:at|on|for|from)$"""), "").replace(rx("""\b(meeting|appointment)\s+(?:called|named|titled)\s+"""), "").clean()
        return AgentAction.AddEvent(title.ifBlank { "Event" }.replaceFirstChar { it.uppercase() }, t.at, allDay = !t.hasTime)
    }

    private val directionsRx = rx("""^(?:take\s+me\s+to|navigate\s+(?:me\s+)?to|(?:(?:get|give|show)\s+(?:me\s+)?)?(?:the\s+)?(?:directions|route|way)\s+to|how\s+(?:do|can)\s+i\s+get\s+to|drive\s+(?:me\s+)?to|take\s+me(?=\s+home$))\s+(.+)$""")

    private fun directions(raw: String): AgentAction? {
        val place = directionsRx.find(raw)?.groupValues?.get(1)?.replace(rx("""\s+(?:on|in|using|with)\s+(?:google\s+)?maps$|\s+please$"""), "")?.clean() ?: return null
        if (place.isBlank() || CommandParser.hasNextTask(place) || Regex("""\S+\.[a-z]{2,}(/\S*)?""").matches(place)) return null
        return AgentAction.Directions(place)
    }

    // ---- Calls, texts, email, notifications ----

    private val callRx = rx("""^(?:call|ring|phone|dial|give\s+a\s+call\s+to|make\s+a\s+(?:phone\s+)?call\s+to)\s+(.+?)(?:\s+(?:please|now|on\s+(?:the\s+|his\s+|her\s+|their\s+)?(?:phone|mobile)))*$""")

    private fun call(raw: String): AgentAction? {
        val who = callRx.find(raw)?.groupValues?.get(1)?.clean() ?: return null
        if (CommandParser.hasNextTask(who) || rx("""(?:me|it|this|that|off|back|volume)\b.*""").matches(who) || rx(""".*what'?s\s?app.*""").matches(who)) return null
        if (who.count { it.isDigit() } >= 3 && who.all { it.isDigit() || it in " +-()*#" }) return AgentAction.Call(who.filter { it.isDigit() || it in "+*#" })
        return if (who.split(' ').size <= 5) AgentAction.Call(CommandParser.contactOrAsk(who)) else null
    }

    private val smsRxs = listOf(
        rx("""^(?:send|write)\s+(?:an?\s+)?(?:sms|text)(?:\s+message)?\s+to\s+(.+)$"""),
        rx("""^(?:text|sms)\s+(.+)$"""),
    )
    private val smsMiddle = rx("""^(?:send|write)\s+(.+?)\s+an?\s+(?:sms|text)(?:\s+message)?\s+(.+)$""")

    private fun sms(raw: String): AgentAction? {
        smsMiddle.find(raw)?.groupValues?.let { g -> return sms(g[1], CommandParser.dropSaying(g[2])) }
        val body = smsRxs.firstNotNullOfOrNull { it.find(raw)?.groupValues?.get(1) } ?: return null
        val (who, text) = CommandParser.splitContactText(body) ?: return null
        return sms(who, text)
    }

    private fun sms(who: String, text: String) =
        if (CommandParser.hasNextTask(text) || who.split(' ').size > 5) null else AgentAction.Sms(CommandParser.contactOrAsk(who), text.clean())

    private val emailRx = rx("""^(?:(?:send|write|compose|draft)\s+(?:an?\s+)?)?e-?mail\s+(?:to\s+)?(.+)$""")
    private val emailBody = rx("""\s*,?\s+(?:and\s+)?(?:saying|that\s+says|say|telling\s+(?:him|her|them)|with\s+the\s+(?:message|body|text))\s+(?:that\s+)?(.+)$""")
    private val emailSubject = rx("""\s+(?:about|regarding|with\s+(?:the\s+)?subject|subject)\s+(.+)$""")

    private fun email(raw: String): AgentAction? {
        var rest = emailRx.find(raw)?.groupValues?.get(1) ?: return null
        if (CommandParser.hasNextTask(rest) || rx("""(?:app|address|settings)\b.*""").matches(rest)) return null
        val body = emailBody.find(rest)?.also { rest = rest.removeRange(it.range) }?.groupValues?.get(1)?.clean().orEmpty()
        val subject = emailSubject.find(rest)?.also { rest = rest.removeRange(it.range) }?.groupValues?.get(1)?.clean().orEmpty()
        var to = rest.clean()
        if (rx(""".*\s(?:at|@)\s.*\s(?:dot|\.)\s.*""").matches(to)) {
            to = to.replace(rx("""\s+(?:at|@)\s+"""), "@").replace(rx("""\s+(?:dot|\.)\s+"""), ".").replace(" ", "").lowercase()
        }
        if (to.isBlank() || to.split(' ').size > 5) return null
        return AgentAction.Email(if ('@' in to) to else CommandParser.contactOrAsk(to), subject.replaceFirstChar { it.uppercase() }, body)
    }

    private val readNotifications = rx("""^(?:(?:read|check|tell\s+me|what\s+are)\s+(?:me\s+)?(?:out\s+)?(?:all\s+)?(?:my\s+|the\s+)?(?:new\s+|latest\s+|unread\s+|recent\s+)*(?:notifications?|messages)(?:\s+(?:to\s+me|out|aloud|out\s+loud))*|(?:do\s+i\s+have\s+|are\s+there\s+|have\s+i\s+got\s+)?any\s+(?:new\s+|unread\s+)?(?:notifications?|messages))$""")
    private val saidBy = rx("""^(?:what\s+did|what\s+has)\s+(.+?)\s+(?:say|said|send|sent|text|texted|message|messaged|write|wrote)(?:\s+(?:to\s+)?me)?$""")
    private val readFrom = rx("""^(?:read|check|show)(?:\s+me)?\s+(?:the\s+|my\s+)?(?:last\s+|new\s+|latest\s+)?(?:messages?|texts?)\s+from\s+(.+)$""")
    private val replyRx = rx("""^reply(?:\s+(?:to\s+)(.+))?$""")
    private val replyBare = rx("""^reply\s+(?!to\b)(.+)$""")

    private fun notifications(raw: String): AgentAction? {
        if (readNotifications.matches(raw)) return AgentAction.ReadNotifications
        (saidBy.find(raw) ?: readFrom.find(raw))?.let {
            val who = it.groupValues[1].trim()
            val words = who.lowercase().split(' ')
            if (words.size <= 3 && words.first() !in setOf("i", "you", "we", "it", "that", "this", "the", "a", "an")) {
                return AgentAction.ReadFrom(if (who.lowercase() in setOf("he", "she", "they", "him", "her", "them")) "" else who)
            }
        }
        replyBare.find(raw)?.let {
            val text = CommandParser.dropSaying(it.groupValues[1]).clean()
            return if (CommandParser.hasNextTask(text)) null else AgentAction.ReplyNotification("", text)
        }
        val body = replyRx.find(raw)?.groupValues?.get(1) ?: return null
        if (body.isBlank()) return AgentAction.ReplyNotification("", "")
        val (who, text) = CommandParser.splitContactText(body) ?: return null
        if (CommandParser.hasNextTask(text)) return null
        val vague = rx("""(?:it|that|this|him|her|them|(?:the\s+|that\s+)?(?:last\s+)?(?:message|notification))""").matches(who)
        return AgentAction.ReplyNotification(if (vague) "" else who, text)
    }

    // ---- Quick controls ----

    private const val SONG = """(?:song|track|tune|music|one)"""
    private fun media(raw: String): AgentAction? {
        val key = when {
            rx("""(?:pause|stop)\s+(?:the\s+|this\s+|my\s+)?(?:music|song|audio|playback|video|podcast|track)|pause(?:\s+it)?""").matches(raw) -> MediaKey.PAUSE
            rx("""(?:play|resume|continue|unpause|start)\s+(?:the\s+|my\s+)?(?:music|song|audio|playback|podcast)(?:\s+again)?|play|unpause""").matches(raw) -> MediaKey.PLAY
            rx("""(?:play\s+|go\s+to\s+)?(?:the\s+)?next\s+$SONG|skip(?:\s+(?:this|the|to\s+the\s+next))*(?:\s+$SONG)?""").matches(raw) -> MediaKey.NEXT
            rx("""(?:play\s+|go\s+(?:back\s+)?to\s+)?(?:the\s+)?(?:previous|last)\s+$SONG|go\s+back\s+(?:one|a)\s+(?:song|track)""").matches(raw) -> MediaKey.PREVIOUS
            else -> return null
        }
        return AgentAction.Media(key)
    }

    private val onOff = rx("""^(?:(?:turn|switch|put)\s+(on|off)\s+(?:the\s+|my\s+)?(.+)|(?:(?:turn|switch|put)\s+)?(?:the\s+|my\s+)?(.+?)\s+(on|off)|(enable|disable|activate|deactivate)\s+(?:the\s+|my\s+)?(.+))$""")
    private val shot = rx("""^(?:(?:take|capture|grab|get)\s+(?:an?\s+|the\s+)?(?:screen\s?shot|screen)(?:\s+of\s+(?:this|the\s+screen|my\s+screen))?|screen\s?shot(?:\s+this)?)$""")

    private fun controls(raw: String): AgentAction? {
        if (shot.matches(raw)) return AgentAction.Screenshot
        val g = onOff.find(raw)?.groupValues ?: return null
        val on = (g[1] + g[4]).equals("on", true) || g[5].equals("enable", true) || g[5].equals("activate", true)
        val what = (g[2] + g[3] + g[6]).lowercase().trim()
        return when {
            rx("""(?:torch|flash\s?light|flash)(?:\s+light)?""").matches(what) -> AgentAction.Torch(on)
            rx("""(?:do\s+not\s+disturb|don't\s+disturb|dnd)(?:\s+mode)?""").matches(what) -> AgentAction.DoNotDisturb(on)
            else -> null
        }
    }

    // ---- Screen text ----

    private const val SCREEN = """(?:(?:this|the|my|that)\s+)?(?:(?:whole|entire|long|open|current)\s+)*(?:screen|page|chat|conversation|article|message|messages|text|email|post|document|it|this|that)?(?:\s+(?:on\s+(?:the|my)\s+screen|for\s+me|please))*"""
    private val summarise = rx("""^(?:summari[sz]e|sum\s+up|give\s+me\s+(?:a|the)\s+summary\s+of|what\s+does)\s*($SCREEN)(?:\s+say)?$""")
    private const val LANG = """(english|tamil|hindi|french|german|spanish|italian|portuguese|russian|chinese|japanese|korean|arabic|urdu|bengali|dutch|malay|thai|turkish)"""
    private val translate = rx("""^translate\s+(.*?)\s*(?:\b(?:in)?to\s+$LANG)?$""")
    private val screenRx = rx(SCREEN)
    private val askAbout = rx("""^(?:ask\s+(?:me\s+)?)?about\s+(?:this|the)\s+(?:screen|page)(?:\s*[:,.]?\s+(.+))?$""")
    // Questions that only make sense with something to look at; the whole sentence is the question.
    private val aboutScreen = rx("""^(?:(?:how|what)\s+(?:should|would|can|do)\s+i\s+(?:reply|respond|answer|say\s+back)(?:\s+to\s+(?:this|that|him|her|them)(?:\s+(?:message|email|one))?)?|what\s+does\s+(?:this|that)(?:\s+(?:screen|page|message|email))?\s+mean|explain\s+(?:this|that)(?:\s+(?:screen|page|message|email))?(?:\s+to\s+me)?)\??$""")

    private fun ai(raw: String): AgentAction? {
        askAbout.find(raw)?.let { return AgentAction.AskScreen(it.groupValues[1].clean()) }
        if (aboutScreen.matches(raw)) return AgentAction.AskScreen(raw)
        if (summarise.matches(raw)) return AgentAction.Summarise
        val g = translate.find("$raw ".trimEnd().let { if (it.equals("translate", true)) "translate this" else it })?.groupValues ?: return null
        val lang = g[2].ifBlank { "English" }.replaceFirstChar { it.uppercase() }
        return AgentAction.Translate(lang, if (screenRx.matches(g[1].trim())) "" else g[1].clean())
    }

    // ---- Files and Office ----

    private val fileTypes = listOf(
        rx("""\bpdfs?\b""") to listOf("pdf"),
        rx("""\b(?:excel(?:\s+(?:file|sheet|spreadsheet|workbook|document))?|spread\s?sheet|workbook)\b""") to listOf("xlsx", "xls", "csv"),
        rx("""\b(?:power\s?point(?:\s+(?:file|presentation|document))?|presentation|slide\s?show|slide\s+deck|deck)\b""") to listOf("pptx", "ppt"),
        rx("""\bword\s+(?:file|document|doc)\b""") to listOf("docx", "doc"),
        rx("""\b(?:photo|picture|image|screenshot)\b""") to listOf("jpg", "jpeg", "png", "webp", "heic"),
        rx("""\bdocument\b""") to listOf("pdf", "docx", "doc", "xlsx", "xls", "pptx", "ppt", "txt"),
        rx("""\bfile\b""") to emptyList()
    )
    private val fileLead = rx("""^(?:open|find|show(?:\s+me)?|look\s+for|search\s+for|get|bring\s+up)\s+(.+)$""")
    private val fileFiller = rx("""\b(?:the|my|a|an|that|which|i|we|was|got|downloaded|download|downloads|from|in|on|file|document|called|named|name|about|with|last|latest|newest|recent|recently|most|saved|took|taken|received|just|phone|for|me|please)\b""")
    private val fileHints = rx("""\b(?:the|my|called|named|downloaded|last|latest|newest|that\s+i|i\s+(?:just\s+)?(?:took|saved|downloaded))\b""")

    private fun file(raw: String, now: LocalDateTime): AgentAction? {
        val body = fileLead.find(raw)?.groupValues?.get(1) ?: return null
        val (typeRx, ext) = fileTypes.firstOrNull { it.first.containsMatchIn(body) } ?: return null
        if (CommandParser.hasNextTask(body) || rx("""\bfile\s+manager\b|\b(?:on|in)\s+(?:google|chrome|youtube|whatsapp)\b""").containsMatchIn(body)) return null
        var rest = body.replaceFirst(typeRx, " ")
        val dayWord = rx("""\b(today|yesterday)\b""").find(rest)?.value?.lowercase()
        rest = rest.replace(rx("""\b(?:today|yesterday)\b"""), " ")
        val words = rest.replace(fileFiller, " ").lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        // "open Excel" is the app, "open the photo" alone says nothing about which one.
        if (words.isEmpty() && dayWord == null && !fileHints.containsMatchIn(rest)) return null
        val day: LocalDate? = when (dayWord) { "today" -> now.toLocalDate(); "yesterday" -> now.toLocalDate().minusDays(1); else -> null }
        return AgentAction.FindFile(FileQuery(ext, words, day))
    }

    fun matches(q: FileQuery, fileName: String, added: LocalDate): Boolean {
        val name = fileName.lowercase()
        return (q.extensions.isEmpty() || name.substringAfterLast('.', "") in q.extensions) &&
            (q.day == null || q.day == added) && q.words.all { it in name }
    }

    private const val EXCEL = """(?:excel(?:\s+(?:file|sheet|spreadsheet|workbook|document))?|spread\s?sheet|workbook)"""
    private const val PPT = """(?:power\s?point(?:\s+(?:file|presentation|document|slides))?|(?:slide\s+)?presentation|slide\s?show|slide\s+deck|deck)"""
    private val create = rx("""^(?:create|make|generate|write|prepare|build|start|draft)\s+(?:me\s+)?(?:an?\s+)?(?:new\s+|short\s+|simple\s+|blank\s+|empty\s+)*(.*?)\b($EXCEL|$PPT)\b\s*(?:(?:about|on|for|of|with|called|named|titled|showing|to)\s+)?(.*)$""")

    private fun createOffice(raw: String): AgentAction? {
        val g = create.find(raw)?.groupValues ?: return null
        val before = g[1].clean()
        // "a 5 slide presentation on solar power"
        val slides = Regex("^\\d+$").matches(before)
        val topic = if (slides) "${g[3].clean()}, $before slides".trim(' ', ',') else listOf(before, g[3].clean()).filter { it.isNotBlank() }.joinToString(" ")
        if (CommandParser.hasNextTask(topic)) return null
        return AgentAction.CreateOffice(if (rx(EXCEL).matches(g[2])) OfficeKind.EXCEL else OfficeKind.POWERPOINT, topic)
    }

    private const val CELL = """(?:the\s+)?(?:cell\s+)?([a-z]\s?\d{1,4}|[a-z]{2}\d{1,4})"""
    private val putIn = rx("""^(?:put|write|enter|type|add|insert)\s+(.+?)\s+(?:in|into|to|at|on)\s+$CELL$""")
    private val putBefore = rx("""^(?:put|write|enter|type)\s+(.+?)\s+(?:in|into)\s+before$""") // how speech engines hear "B4"
    private val setTo = rx("""^(?:set|change|make|update)\s+$CELL\s+(?:to|as|equal\s+to|equals)\s+(.+)$""")
    private val totalRx = rx("""^(?:add|put|insert|calculate|give\s+me)\s+(?:a\s+|the\s+)?(?:total|sum)(?:\s+row)?(?:\s+(?:under|below|for|of|in|to|at\s+the\s+(?:bottom|end)(?:\s+of)?))?(?:\s+(?:this|the))?(?:\s+column(?:\s+([a-z]))?|\s+([a-z]))?$""")
    private val rowRx = rx("""^(?:add|insert)\s+(?:a\s+)?(?:new\s+)?row\s*(?:with|saying|of|:)?\s*(.+)$""")
    private const val ORDINAL = """first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last"""
    private const val SLIDE = """(?:(?:the\s+)?slide\s+(?:number\s+)?(\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten)|(?:the\s+)?($ORDINAL)\s+slide|(?:this|the|that|current)\s+slide)"""
    private val titleOf = rx("""^(?:change|set|make|rename|update)\s+(?:the\s+)?title\s+(?:of|on|for)\s+$SLIDE\s+to\s+(.+)$""")
    private val slideTitle = rx("""^(?:change|set|make|rename|update)\s+$SLIDE(?:'?s)?\s+(?:title\s+)?to\s+(.+)$""")
    private val addSlide = rx("""^(?:add|insert|create|make)\s+(?:a\s+|another\s+|one\s+more\s+)?(?:new\s+)?slide\s*(?:(?:about|on|titled|called|for|saying|with)\s+(.+))?$""")
    private val undo = rx("""^undo(?:\s+(?:that|it|this|the\s+last\s+(?:change|edit|one)|my\s+last\s+change))?$""")

    private fun editOffice(raw: String): AgentAction? {
        if (undo.matches(raw)) return AgentAction.UndoOffice
        val edit: OfficeEdit? =
            putIn.find(raw)?.groupValues?.let { OfficeEdit.SetCell(it[2].replace(" ", "").uppercase(), it[1].clean()) }
                ?: putBefore.find(raw)?.groupValues?.let { OfficeEdit.SetCell("B4", it[1].clean()) }
                ?: setTo.find(raw)?.groupValues?.let { OfficeEdit.SetCell(it[1].replace(" ", "").uppercase(), it[2].clean()) }
                ?: totalRx.find(raw)?.groupValues?.let { OfficeEdit.Total((it[1] + it[2]).uppercase().ifBlank { null }) }
                ?: rowRx.find(raw)?.groupValues?.let { g ->
                    OfficeEdit.AddRow(g[1].split(Regex("""\s*,\s*(?:and\s+)?|\s+and\s+""")).map { it.clean() }.filter { it.isNotBlank() })
                }
                ?: (titleOf.find(raw) ?: slideTitle.find(raw))?.groupValues?.let { OfficeEdit.SlideTitle(slideNumber(it[1], it[2]), it[3].clean()) }
                ?: addSlide.find(raw)?.groupValues?.let { OfficeEdit.AddSlide(it[1].clean()) }
        if (edit == null || CommandParser.hasNextTask(raw.substringAfter(' '))) return null
        return AgentAction.EditOffice(edit)
    }

    private val numbers = listOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private fun slideNumber(number: String, ordinal: String): Int? = when {
        number.isNotBlank() -> number.toIntOrNull() ?: numbers.indexOf(number.lowercase())
        ordinal.equals("last", true) -> -1
        ordinal.isNotBlank() -> ORDINAL.split("|").indexOf(ordinal.lowercase()) + 1
        else -> null
    }

    /** "2", "slide two", "the last one" as an answer to "Which slide?" */
    fun slideAnswer(s: String): Int? {
        val t = s.lowercase()
        fun word(w: String) = Regex("\\b$w\\b").containsMatchIn(t)
        return Regex("\\d+").find(t)?.value?.toInt() ?: if (word("last")) -1 else
            (ORDINAL.split("|").indexOfFirst { word(it) } + 1).takeIf { it > 0 } ?: numbers.indexOfFirst { it.isNotBlank() && word(it) }.takeIf { it > 0 }
    }
}

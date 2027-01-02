package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.LevelTarget
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure (Android-free, unit-tested) understanding of spoken commands.
 * Rule: return null whenever part of the command is not understood, so the AI gets all of it.
 */
object CommandParser {
    private const val WA = """what'?s\s?app"""
    private const val YT = """you\s?tube"""
    private const val OPEN = """(?:(?:go|come)\s+and\s+)?(?:go\s+(?:on\s+|in)?to|go\s+on|open(?:\s+up)?|launch|start|switch\s+to)\s+(?:the\s+|my\s+)?"""
    private const val JOIN = """\s*,?\s*(?:and\s+then\s+|then\s+|and\s+)?"""
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val nextTask = rx("""\bthen\b|\band\s+(?:also\s+)?(?:open|go|play|search|reduce|lower|increase|raise|set|turn|call|send|close|take|scroll|mute)\b""")

    private val ytOpenThen = rx("""^$OPEN$YT(?:\s+app)?$JOIN(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+)$""")
    private val ytSuffix = rx("""^(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+?)\s+(?:on|in)\s+$YT$""")
    private val ytLead = rx("""^(?:on|in)\s+$YT\s*,?\s+(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+)$""")
    private val ytThing = """(?:(?:the|this|an?|that)\s+)?(?:(?:particular|specific|music)\s+)?(?:song|video|music|track|clip)"""
    // "a video from Rihanna called Umbrella": search for the title and the artist, not the sentence
    private val ytByCalled = rx("""^$ytThing\s+(?:from|by|of)\s+(.+?)\s*,?\s+(?:called|named|titled)\s+(.+)$""")
    private val ytSearchFor = rx("""^(search)\s+$YT\s+for\s+(.+)$""")

    fun parse(input: String, now: LocalDateTime = LocalDateTime.now()): AgentAction? {
        val raw = input.replace(Regex("[“”]"), "\"").replace(Regex("[‘’]"), "'").trim().trimEnd('.', '!', '?').trim()
        return SkillParser.parseFirst(raw, now) ?: parseShort(raw) ?: parseLevel(raw) ?: parseWhatsApp(raw) ?: parseYouTube(raw) ?: SkillParser.parse(raw, now)
    }

    fun hasNextTask(s: String) = nextTask.containsMatchIn(s)

    // ---- WhatsApp ----

    private val openWa = rx("""^$OPEN$WA(?:\s+app)?$JOIN""")
    private val onWa = rx("""\s+(?:on|in|via|through|using|with)\s+$WA\b""")
    private const val THEM = """(?:him|her|them)"""
    private const val PHOTO = """(photo|picture|pic|image|screen\s?shot)"""
    private const val WHICH = """(?:(?:the|my|a|this|that)\s+)?(?:(?:last|latest|newest|most\s+recent|recent)\s+)?"""
    private const val TOOK = """(?:\s+(?:that\s+)?i\s+(?:just\s+)?took)?"""
    private const val FIND = """(?:open|go\s+(?:in)?to|find|look\s+for|search\s+for|search|select|tap\s+on|tap)"""

    private val waCall = rx("""^(?:(?:make|start|place)\s+an?\s+)?(?:(video|voice|audio)\s+)?(?:call|ring)(?:\s+to|\s+with)?\s+(.+)$""")
    private val waCallNoun = rx("""^(?:give|make)\s+(.+?)\s+a\s+(?:(video|voice|audio)\s+)?call$""")
    private val photoTo = rx("""^(?:send|share)\s+$WHICH$PHOTO$TOOK\s+(?:to|with)\s+(.+)$""")
    private val photoFor = rx("""^(?:send|share)\s+(.+?)\s+(?:the|my|a)\s+(?:(?:last|latest|newest|recent)\s+)?$PHOTO$TOOK$""")
    // "(open|find) Kasun('s chat) and (tell him|send|say|type) ..."
    private val chatThen = rx(
        """^$FIND\s+(?:the\s+|my\s+)?(?:(?:chat|conversation)\s+(?:of|with|for)\s+)?(.+?)(?:'s)?(?:\s+(?:chat|conversation))?""" +
            """\s*,?\s+(?:and\s+then\s+|then\s+|and\s+)?((?:send|write|type|text|message|tell|say|reply)\b|let\s+$THEM\s+know\b)(.*)$"""
    )
    private val justChat = rx("""^$FIND\s+(?:the\s+|my\s+)?(?:(?:chat|conversation)\s+(?:of|with|for)\s+(.+)|(.+?)(?:'s)?\s+(?:chat|conversation))$""")
    private val anyChat = rx("""^$FIND\s+(.+)$""")
    private val afterVerb = rx("""^(?:\s+to)?(?:\s+$THEM)?\s*,?\s*(?:(?:an?|the)\s+)?(?:(?:$WA\s+)?(?:message|text)\b\s*)?""")
    private val let = rx("""^let\s+(.+?)\s+know\b\s*,?\s*(.*)$""")
    private val sendTo = rx("""^(?:send|write|drop)\s+(?:an?\s+)?(?:$WA\s+)?(?:message|msg|$WA)\s+to\s+(.+)$""")
    private val sendNameMessage = rx("""^(?:send|write|drop)\s+(.+?)\s+an?\s+(?:$WA\s+)?(?:message|msg|text|$WA)\b\s*(.*)$""")
    private val tell = rx("""^(?:tell|message|$WA)\s+(.+)$""")
    private val textName = rx("""^text\s+(.+)$""")
    private val sendTextTo = rx("""^send\s+(.+)\s+to\s+(.+?)$""")
    private val saying = rx("""^(?:and\s+tell\s+$THEM(?:\s+that)?|saying\s+that|saying|that\s+says|which\s+says|says|that|and\s+say|to\s+say|say)\b\s*[:,]?\s*""")
    private val notPeople = rx("""^(?:me|it|us|myself|you)\b.*""")
    private val someone = rx("""^(?:him|her|them|someone|somebody|a\s+friend|(?:some|a|this|that|the)\s+(?:person|guy|man|woman|girl|boy|one|contact|chat))(?:'s)?$""")

    fun dropSaying(s: String) = s.trim().replace(saying, "").trim()

    /** "him" or "this guy" becomes an empty contact: the app then asks who is meant. */
    fun contactOrAsk(name: String): String = name.trim(' ', ',', '"', '\'').let { if (someone.matches(it)) "" else it }

    /** Words that start a sentence rather than continue a name. */
    private val sentenceStart = rx(
        """\s+(?=(?:and\s+(?:say|tell\s+$THEM)|saying|that|to\s+say|says|i|i'm|i'll|i've|i'd|we|we're|we'll|you|you're|he|she|they|it|it's|its|the|a|an|my|your|our|his|her|their|this|there|to|hi|hello|hey|please|don't|do|did|does|""" +
            """can|could|will|would|should|are|is|am|was|have|has|let|let's|meet|happy|good|great|see|call|come|bring|buy|get|give|send|where|what|when|why|how|who|which|thanks|thank|sorry|not|no|yes|ok|okay|sure|congratulations|on\s+my|at|in|about|if|be|just|dinner|lunch|if)\b)"""
    )

    /**
     * Splits "Kasun Perera I'll be late" into name and text. Speech has no punctuation, so the name ends at the first
     * word that starts a sentence; otherwise it is the run of capitalised words, or just the first word.
     */
    fun splitContactText(body: String): Pair<String, String>? {
        val s = body.trim()
        Regex("""^([^:,]{1,40})[:,]\s+(.+)$""").find(s)?.takeIf { it.groupValues[1].split(' ').size <= 4 && !it.groupValues[2].contains(rx("""\band\b""")) }
            ?.let { return it.groupValues[1].trim() to dropSaying(it.groupValues[2]) }
        val from = if (rx("""^(?:my|the|this|that|a)\s+(?!saying\b|says\b|to\b).*""").matches(s)) s.indexOf(' ') + 1 else 0
        sentenceStart.find(s, from)?.let { m ->
            val name = s.substring(0, m.range.first).trim()
            if (name.isNotEmpty() && name.split(' ').size <= 8) return name to s.substring(m.range.last + 1).let { t ->
                val said = dropSaying(t)
                // "tell Amma to call me" is sent as "call me"
                if (said == t.trim()) t.trim().replace(rx("""^to\s+(?=\S)"""), "") else said
            }
        }
        val words = s.split(Regex("\\s+"))
        val lead = if (from > 0) 2 else words.takeWhile { it.first().isUpperCase() }.size.coerceIn(1, 3)
        return words.take(lead).joinToString(" ") to words.drop(lead).joinToString(" ")
    }

    private fun parseWhatsApp(raw: String): AgentAction? {
        val named = rx(WA).containsMatchIn(raw)
        val rest = raw.replaceFirst(openWa, "").let { if (it != raw && it.isBlank()) return null else it }
        val opened = rest != raw
        val s = rest.replaceFirst(onWa, " ").replace(Regex("\\s+"), " ").trim()

        if (named) {
            val direct = s.replaceFirst(rx("""\b$WA\s+(?=(?:video\s+|voice\s+|audio\s+)?call\b)"""), "").replace(rx("""^$WA\s+(?=call)"""), "")
            waCall.find(direct)?.groupValues?.let { g -> return waCall(g[2], g[1]) }
            waCallNoun.find(direct)?.groupValues?.let { g -> return waCall(g[1], g[2]) }
        }
        if (s.startsWith("video call ", true) || s.startsWith("make a video call to ", true)) return waCall.find(s)?.groupValues?.let { waCall(it[2], "video") }

        photoTo.find(s)?.groupValues?.let { return photo(it[2], it[1]) }
        photoFor.find(s)?.groupValues?.let { return photo(it[1], it[2]) }

        if (opened || named || rx("""\b(?:chat|conversation)\b""").containsMatchIn(s)) {
            chatThen.find(s)?.groupValues?.let { g ->
                val tail = g[3].replaceFirst(afterVerb, "")
                val explicit = !rx("send|write|type").matches(g[2]) || saying.containsMatchIn(tail) || rx("""^(?:\s+to)?\s+$THEM\b.*""").matches(g[3])
                return message(g[1], dropSaying(tail), explicit)
            }
            justChat.find(s)?.groupValues?.let { g -> return chat(g[1] + g[2]) }
            if (opened) anyChat.find(s)?.groupValues?.get(1)?.let { return chat(it) }
        }

        let.find(s)?.groupValues?.let { return message(it[1], dropSaying(it[2]), true) }
        sendTo.find(s)?.groupValues?.get(1)?.let { body -> return split(body) }
        if (named || !rx("""\ba\s+text\b""").containsMatchIn(s)) {
            sendNameMessage.find(s)?.groupValues?.let { return message(it[1], dropSaying(it[2]), true) }
        }
        tell.find(s)?.groupValues?.get(1)?.let { body -> return if (notPeople.matches(body)) null else split(body) }
        if (named) {
            textName.find(s)?.groupValues?.get(1)?.let { body -> return split(body) }
            sendTextTo.find(s)?.groupValues?.let { return message(it[2], it[1], false) }
        }
        return null
    }

    private fun split(body: String): AgentAction? = splitContactText(body)?.let { (who, text) -> message(who, text, true) }

    private fun chat(name: String): AgentAction? {
        val who = contactOrAsk(name).removeSuffix("'s")
        return if (nextTask.containsMatchIn(name) || who.split(' ').size > 5 || rx("""(?:settings|status|updates|calls|communities|new\s+group|chats|my)""").matches(who)) null
        else AgentAction.OpenChat(who)
    }

    private fun waCall(name: String, kind: String): AgentAction? {
        val who = contactOrAsk(name)
        return if (nextTask.containsMatchIn(name) || who.split(' ').size > 5 || who.equals("volume", true)) null
        else AgentAction.WhatsAppCall(who, kind.equals("video", true))
    }

    private fun photo(name: String, what: String): AgentAction? {
        val who = contactOrAsk(name)
        return if (nextTask.containsMatchIn(name) || who.split(' ').size > 5) null else AgentAction.SendPhoto(who, what.startsWith("screen", true))
    }

    private fun message(contact: String, text: String, explicit: Boolean): AgentAction? {
        val name = contactOrAsk(contact)
        if (notPeople.matches(name)) return null
        val body = text.trim(' ', ',')
        val quoted = body.length > 2 && body.first() in "\"'" && body.last() == body.first()
        val clean = body.trim(' ', '"').let { if (quoted) it.trim('\'') else it }
        if (!quoted) {
            if (nextTask.containsMatchIn(clean)) return null
            // "send the file", "send my location": a thing, not words to type
            if (!explicit && rx("""^(?:an?|the|my|this|that|it|his|her|our|your|these|those)\b.*""").matches(clean)) return null
        }
        val people = name.split(rx("""\s*,\s*(?:and\s+)?|\s+and\s+""")).map { contactOrAsk(it) }
        if (people.any { it.split(' ').size > 5 }) return null
        return if (people.size > 1) AgentAction.MessageMany(people.filter { it.isNotEmpty() }, clean) else AgentAction.SendMessage(name, clean)
    }

    private val editWhole = rx("""^(?:no\s*,?\s*|actually\s*,?\s*|wait\s*,?\s*|sorry\s*,?\s*)*(?:change\s+(?:it|that|the\s+(?:message|text))\s+to|make\s+(?:it|that)\s+(?:say\s+)?|(?:it\s+should\s+)?say|write|i\s+meant|instead\s+say)\s+(.+?)(?:\s+instead)?$""")
    private val editPart = rx("""^(?:no\s*,?\s*|actually\s*,?\s*)*(?:change|replace)\s+(.+?)\s+(?:to|with)\s+(.+)$""")
    private val editAdd = rx("""^(?:also\s+)?add\s+(.+)$""")

    /** A spoken correction of a message that is waiting for "yes". Null = not a correction. */
    fun editMessage(current: String, said: String): String? {
        val s = said.trim().trimEnd('.', '!')
        editAdd.find(s)?.let { return "$current ${it.groupValues[1].trim()}" }
        editWhole.find(s)?.let { return dropSaying(it.groupValues[1]).trim(' ', '"') }
        editPart.find(s)?.let { val (old, new) = it.destructured
            if (current.contains(old, ignoreCase = true)) return current.replace(old, new.trim(), ignoreCase = true) }
        return null
    }

    private fun parseYouTube(raw: String): AgentAction.YouTube? {
        val g = (ytOpenThen.find(raw) ?: ytSuffix.find(raw) ?: ytLead.find(raw) ?: ytSearchFor.find(raw))?.groupValues ?: return null
        var play = rx("""play|put\s+on""").matches(g[1])
        var q = g[2].trim()
        val playSuffix = rx("""\s+and\s+(?:then\s+)?play(?:\s+(?:it|that|the\s+first\s+(?:one|video|result|song)))?$""")
        if (playSuffix.containsMatchIn(q)) {
            play = true
            q = q.replace(playSuffix, "")
        }
        val quoted = q.startsWith('"') && q.endsWith('"')
        q = q.replace(rx("""\s+(?:for\s+me|please)$"""), "")
        val byCalled = ytByCalled.find(q)?.groupValues
        q = if (byCalled != null) "${byCalled[2].trim(' ', '"')} ${byCalled[1]}"
        else q.replace(rx("""^(?:$ytThing\s+(?:called|named|titled|from|by)\s+|(?:the|this|an?)\s+(?:particular\s+)?(?:song|video|music)\s+)"""), "").trim(' ', '"')
        if (q.isEmpty() || (!quoted && nextTask.containsMatchIn(q))) return null
        if (rx("""(?:(?:this|that|the|a|some|it)\s*)?(?:particular\s+)?(?:song|video|music|it|this|that)?""").matches(q)) return null
        return AgentAction.YouTube(q, play)
    }

    private val levelTargets = listOf(
        LevelTarget.BRIGHTNESS to rx("""\b(?:screen\s+)?brightness\b"""),
        LevelTarget.RINGTONE to rx("""\b(?:ringtone|ringer|ring|ringing)\b(?:\s+(?:volume|sound))?"""),
        LevelTarget.NOTIFICATION to rx("""\bnotifications?\s+(?:volume|sound)\b"""),
        LevelTarget.ALARM to rx("""\balarm\s+(?:volume|sound)\b"""),
        LevelTarget.CALL to rx("""\bcall\s+volume\b"""),
        LevelTarget.MEDIA to rx("""\b(?:(?:media|music|video|phone)\s+)?(?:volume|sound)\b""")
    )
    private val percent = rx("""\b(to|by|at)?\s*(\d{1,3})\s*(?:%|percent\b)?""")
    private val levelDown = rx("""\b(?:reduce|decrease|lower|dim|down|less|quieter)\b""")
    private val levelUp = rx("""\b(?:increase|raise|boost|up|more|louder|brighten)\b""")
    private val levelFiller = rx("""\b(?:the|my|a|an|of|to|on|phone|phone's|screen|level|turn|bring|put|set|make|change|bit|little|please|it|slightly|some)\b|[,.%]""")

    /** Everyday phrases that needed the AI before, though the phone can do them itself. */
    private fun parseShort(raw: String): AgentAction? {
        val p = raw.lowercase()
        giveCall.matchEntire(p)?.let { return AgentAction.Call(raw.substring(it.groups[1]!!.range)) }
        return when {
            p == "mute" || p == "mute the phone" -> AgentAction.SetLevel(LevelTarget.MEDIA, LevelChange.To(0))
            p == "unmute" || p == "unmute the phone" -> AgentAction.SetLevel(LevelTarget.MEDIA, LevelChange.To(50))
            brighter.matches(p) -> AgentAction.SetLevel(LevelTarget.BRIGHTNESS, LevelChange.By(20))
            dimmer.matches(p) -> AgentAction.SetLevel(LevelTarget.BRIGHTNESS, LevelChange.By(-20))
            else -> null
        }
    }

    private val giveCall = rx("""give\s+(.+?)\s+a\s+(?:call|ring)""")
    private val brighter = rx("""(?:make\s+)?(?:the\s+|my\s+)?screen\s+brighter""")
    private val dimmer = rx("""(?:make\s+)?(?:the\s+|my\s+)?screen\s+(?:dimmer|darker)""")

    /** Spellings that sound alike get the same key: "Radika" and "Radhika", "Dinesh" and "Dhinesh". */
    fun soundKey(s: String): String = soundKeys.getOrPut(s) { makeSoundKey(s) }

    /** Worked out once per name, not on every search. */
    private val soundKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun makeSoundKey(s: String): String {
        var k = bare(s).replace("ph", "f").replace("ee", "i").replace("oo", "u").replace("ou", "u").replace("ck", "k")
        k = k.replace(Regex("(?<=[bcdgkpst])h"), "").replace('c', 'k').replace('q', 'k').replace('w', 'v').replace('z', 's').replace('y', 'i')
        return k.replace(Regex("(.)\\1+"), "$1").replace(" ", "")
    }

    /** Contacts that sound like [query] when none has that name, closest first. Never used without asking. */
    fun closeNames(names: List<String>, query: String): List<String> {
        val q = soundKey(query)
        if (q.length < 3) return emptyList()
        val oneWord = ' ' !in bare(query)
        return names.filter { it.isNotBlank() }.distinct()
            .map { name ->
                val keys = (if (oneWord) bare(name).split(' ') else emptyList()) + name
                name to keys.maxOf { likeness(q, soundKey(it)) }
            }
            .filter { it.second >= 0.7f }
            .sortedByDescending { it.second }
            .take(3)
            .map { it.first }
    }

    /** The one app name that [query] most sounds like, for words the recognizer got slightly wrong. */
    fun closeApp(labels: List<String>, query: String): String? =
        if (soundKey(query).length < 4) null else closeNames(labels, query).firstOrNull()

    /** 1 for the same, 0 for nothing in common (edit distance over the longer one). */
    internal fun likeness(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1).also { it[0] = i }
            for (j in 1..b.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return 1f - row[b.length].toFloat() / maxOf(a.length, b.length)
    }

    private fun parseLevel(raw: String): AgentAction.SetLevel? {
        val (target, targetRx) = levelTargets.firstOrNull { it.second.containsMatchIn(raw) } ?: return null
        var rest = raw.replaceFirst(targetRx, " ")
        fun take(r: Regex): MatchResult? = r.find(rest)?.also { rest = rest.replaceRange(it.range, " ") }

        val number = take(percent)
        val down = take(levelDown) != null
        val up = take(levelUp) != null
        val zero = take(rx("""\b(?:mute|silence|zero)\b""")) != null
        val max = take(rx("""\b(?:maximum|max|full|highest)\b""")) != null
        val min = take(rx("""\b(?:minimum|min|lowest)\b""")) != null
        val half = take(rx("""\bhalf(?:way)?\b""")) != null
        // Anything left over means the sentence is about more than this one level.
        if (rest.replace(levelFiller, " ").isNotBlank() || (down && up)) return null

        val change = when {
            zero -> LevelChange.To(0)
            max -> LevelChange.To(100)
            min -> LevelChange.To(1)
            half -> LevelChange.To(50)
            number != null -> {
                val n = number.groupValues[2].toInt().coerceIn(0, 100)
                val by = number.groupValues[1].equals("by", ignoreCase = true)
                when {
                    by && down -> LevelChange.By(-n)
                    by && up -> LevelChange.By(n)
                    by -> return null
                    else -> LevelChange.To(n)
                }
            }
            down -> LevelChange.By(-20)
            up -> LevelChange.By(20)
            else -> return null
        }
        return AgentAction.SetLevel(target, change)
    }

    // ---- Spoken replies while something is waiting or running ----

    private fun bare(s: String) = s.lowercase().replace('’', '\'').replace(Regex("[^\\p{L}\\p{M}\\p{N}\u200D' ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val yes = rx("""(?:yes|yeah|yea|yep|yup|sure|ok|okay|confirm|confirmed|approve|approved|allow|proceed|correct|absolutely|please do|please|go ahead|go for it|do it|send it|send)(?:\s+(?:yes|yeah|yep|sure|ok|okay|please|go ahead|go for it|do it|do that|do so|send it|send that|send the message|send|call|allow it|approve it|confirm it|it|that|thanks|thank you|of course|you can|skynomad))*""")
    private val no = rx("""(?:(?:no|nope|cancel|stop|don't|do not|never mind|nevermind|wait)\b).*""")
    private val stop = rx("""(?:(?:please|ok|okay|hey|skynomad)\s+)*(?:stop|cancel|abort|never mind|nevermind)(?:\s+(?:it|that|this|now|please|the task|everything|skynomad|stop))*""")
    private val resume = rx("""(?:resume|continue|carry on|keep going|go on)(?:\s+(?:please|it|the task|now))*""")
    private val correction = rx("""(?:no|actually|instead|wait|also|sorry|i mean|i meant|not)\b.+""")
    private val continuation = rx("""^(?:and\s+then|and|then)\s+(?=\S)""")

    /**
     * "…and tell her I'll be late", said after the pause was already taken as the end of [last].
     * Joined only when [last] did nothing that would be done twice; otherwise it is a command of its own.
     * Null when [said] doesn't continue anything.
     */
    fun continueCommand(last: String, said: String): String? {
        if (last.isBlank() || !continuation.containsMatchIn(said)) return null
        val before = parse(last)
        val joined = "$last $said"
        return if ((before == null || before is AgentAction.OpenChat) && parse(joined) != null) joined else said.replace(continuation, "")
    }

    private val wake = rx("""^.{0,25}?\b(?:hey|hi|ok|okay|a|hay)\s+(?:sky\s?(?:nomad|no\s?mad|nomads|nomat|normal|nomed)|scan\s?nomad|skynet\s?mad)\b[\s,.!]*(.*)$""")

    /** What follows "Hey Skynomad" (may be empty), or null when it wasn't said. Allows for common mishearings. */
    fun afterWakeWord(s: String): String? = wake.find(s.trim())?.groupValues?.get(1)?.trim() ?: soundsLikeWake(s.trim())

    /** The recognizer spells the name many ways, so whatever sounds close enough counts. */
    private fun soundsLikeWake(s: String): String? {
        val words = s.split(Regex("[\\s,.!]+")).filter { it.isNotEmpty() }
        val name = soundKey("skynomad")
        var best: Triple<Float, Int, Int>? = null // score, first word of the name, words in it
        for (from in 0..minOf(2, words.lastIndex)) {
            val greeted = from > 0 && words[from - 1].lowercase() in setOf("hey", "hi", "ok", "okay", "hay", "hello", "a")
            for (n in 1..3) {
                if (from + n > words.size) break
                val said = soundKey(words.subList(from, from + n).joinToString(" "))
                if (!said.startsWith("s")) continue
                val score = likeness(said, name)
                // Without a "hey" in front it has to be nearly exact, and at the very start.
                val enough = if (greeted) score >= 0.6f else from == 0 && score >= 0.85f
                if (enough && score > (best?.first ?: 0f)) best = Triple(score, from, n)
            }
        }
        val (_, from, n) = best ?: return null
        return words.drop(from + n).joinToString(" ")
    }

    private val command = rx("""(?:go|open|launch|start|switch|send|message|text|search|find|look|play|set|reduce|decrease|lower|increase|raise|turn|mute|dim|type|write|scroll|swipe|tap|click|press|take|close|call|show|read|clear|tell|let|remind|wake|create|make|add|put|write|text|email|navigate|pause|skip|summari[sz]e|translate|reply|share|video|note|undo|change|repeat|do|check|drive|give|get|start|resume|next|sketch|draw|hold|hide)\b.*""")

    /** true = approve, false = reject, null = unclear (never guess an approval). */
    fun yesNo(s: String): Boolean? = bare(s).let { if (no.matches(it)) false else if (yes.matches(it)) true else null }
    fun isStop(s: String) = stop.matches(bare(s))
    fun isResume(s: String) = resume.matches(bare(s))
    fun isCorrection(s: String) = correction.matches(bare(s))
    fun looksLikeCommand(s: String) = command.matches(bare(s))

    // ---- Pauses while speaking ----

    private val unfinished = rx("""(?:^|.*\s)(?:and|then|to|into|for|from|by|of|in|on|with|the|a|an|my|called|named|titled|saying|says|search|find|play|open|send|type|write|message|video|song)""")
    private val onlyOpens = rx("""^$OPEN\S+(?:\s+\S+)?$""")

    /** Commands that are never the start of a longer one. */
    private val short = rx("""(?:(?:tap|press)\s+\d+|scroll (?:up|down)|go (?:back|home)|again|a little more|show numbers)""")

    private val openedThenMore = rx("""^(?:please\s+|can\s+you\s+)?$OPEN(.{2,30}?)(?:\s+app)?\s*,?\s+(?:and|then)\b""")

    /** The app in "open YouTube and …" while the rest is still being said: safe to open right away. */
    fun earlyOpen(partial: String): String? = openedThenMore.find(partial.trim())?.groupValues?.get(1)?.trim()

    fun joinSpeech(before: String, next: String) = "${before.trim()} ${next.trim()}".trim()

    /** How long to wait for more speech: longest when the sentence clearly isn't finished. */
    fun pauseAllowanceMs(heard: String): Long = when {
        unfinished.matches(bare(heard)) -> 4_000L
        parse(heard) is AgentAction.OpenChat -> 3_000L // "…and tell her I'll be late" usually follows
        onlyOpens.matches(bare(heard)) -> 2_500L // "go to YouTube" is usually followed by "and search ..."
        short.matches(bare(heard)) -> 250L
        else -> 1_200L
    }

    // ---- Contact choice ----

    /** One entry = safe to open, several = ask the user, empty = not found. */
    fun pickContact(names: List<String>, query: String): List<String> {
        val q = bare(query)
        val unique = names.filter { it.isNotBlank() }.distinctBy { bare(it) }
        unique.filter { bare(it) == q }.let { if (it.isNotEmpty()) return it }
        val tokens = q.split(' ')
        return unique.filter { name -> bare(name).split(' ').let { words -> tokens.all { t -> t in words } } }
    }

    // ---- Levels ----

    /** Next slider index in min..max. A relative change always moves at least one notch and never silences. */
    fun nextLevel(current: Int, min: Int, max: Int, change: LevelChange): Int = when (change) {
        is LevelChange.To -> {
            val v = (max * change.percent / 100f).roundToInt()
            v.coerceIn(if (change.percent > 0) maxOf(min, 1) else min, max)
        }
        is LevelChange.By -> {
            val delta = (max * abs(change.percent) / 100f).roundToInt().coerceAtLeast(1)
            if (change.percent < 0) (current - delta).coerceAtLeast(minOf(current, maxOf(min, 1))) else (current + delta).coerceAtMost(max)
        }
    }

    fun micRetryDelayMs(failures: Int): Long = (400L shl failures.coerceIn(0, 5)).coerceAtMost(10_000L)

    /** Worth retrying: no HTTP code (network, bad JSON), timeouts, rate limits, server faults. */
    fun isRetryable(message: String?): Boolean {
        val code = Regex("""^HTTP (\d{3})""").find(message.orEmpty())?.groupValues?.get(1)?.toInt() ?: return true
        return code == 408 || code == 429 || code >= 500
    }
}

/** Counts how often the same actions are tried on the same unchanged screen. */
class StuckDetector {
    private var last: Any? = null
    private var count = 0
    fun repeats(screen: Int, actions: Any): Int {
        val key = screen to actions
        count = if (key == last) count + 1 else 0
        last = key
        return count
    }
}

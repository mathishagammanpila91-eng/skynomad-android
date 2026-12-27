package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.LevelTarget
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
    private const val SAYING = """(?:saying|that\s+says|which\s+says|says)\s*[:,]?\s*"""
    private const val ON_WA = """(?:\s+(?:on|in|via|through|using)\s+$WA)?"""
    private const val WA_LEAD = """^(?:$OPEN$WA(?:\s+app)?$JOIN)?"""

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val nextTask = rx("""\bthen\b|\band\s+(?:also\s+)?(?:open|go|play|search|reduce|lower|increase|raise|set|turn|call|send|close|take|scroll|mute)\b""")

    // Groups are always (contact, saying-marker?, text)
    private val chatThenSend = rx(
        """^$OPEN$WA(?:\s+app)?$JOIN(?:open|go\s+to|find|search\s+for|search|select|tap\s+on|tap)\s+(?:the\s+)?""" +
            """(?:(?:chat|conversation)\s+(?:of|with|for)\s+)?(.+?)(?:'s)?(?:\s+(?:chat|conversation))?""" +
            """\s*,?\s+(?:and\s+then|then|and)\s+(?:send|write|type|text|message|tell)(?:\s+(?:him|her|them))?\s+""" +
            """(?:(?:a|the)\s+)?(?:message\s+|text\s+)?($SAYING)?(.+)$"""
    )
    private val sendMessageTo = rx("""$WA_LEAD(?:send|write)\s+(?:an?\s+)?(?:$WA\s+)?(?:message|text)\s+to\s+(.+?)$ON_WA\s+($SAYING)(.+)$""")
    private val sendContactMessage = rx("""$WA_LEAD(?:send|write)\s+(.+?)\s+an?\s+(?:$WA\s+)?(?:message|text)$ON_WA\s+($SAYING)(.+)$""")
    private val messageContact = rx("""$WA_LEAD(?:message|text)\s+(.+?)$ON_WA\s+($SAYING)(.+)$""")
    private val sendTextTo = rx("""$WA_LEAD(?:send)\s+(.+)\s+to\s+(.+?)$ON_WA$""")

    private val ytOpenThen = rx("""^$OPEN$YT(?:\s+app)?$JOIN(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+)$""")
    private val ytSuffix = rx("""^(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+?)\s+(?:on|in)\s+$YT$""")
    private val ytLead = rx("""^(?:on|in)\s+$YT\s*,?\s+(search\s+for|search|find|look\s+up|play|put\s+on)\s+(.+)$""")
    private val ytThing = """(?:(?:the|this|an?|that)\s+)?(?:(?:particular|specific|music)\s+)?(?:song|video|music|track|clip)"""
    // "a video from Rihanna called Umbrella": search for the title and the artist, not the sentence
    private val ytByCalled = rx("""^$ytThing\s+(?:from|by|of)\s+(.+?)\s*,?\s+(?:called|named|titled)\s+(.+)$""")
    private val ytSearchFor = rx("""^(search)\s+$YT\s+for\s+(.+)$""")

    fun parse(input: String): AgentAction? {
        val raw = input.replace(Regex("[“”]"), "\"").replace(Regex("[‘’]"), "'").trim().trimEnd('.', '!', '?').trim()
        return parseLevel(raw) ?: parseMessage(raw) ?: parseYouTube(raw)
    }

    private fun parseMessage(raw: String): AgentAction.SendMessage? {
        if (!rx(WA).containsMatchIn(raw)) return null
        for (pattern in listOf(chatThenSend, sendMessageTo, sendContactMessage, messageContact)) {
            val g = pattern.find(raw)?.groupValues ?: continue
            return message(contact = g[1], text = g[3], explicit = g[2].isNotBlank())
        }
        val g = sendTextTo.find(raw)?.groupValues ?: return null
        return message(contact = g[2], text = g[1], explicit = false)
    }

    private fun message(contact: String, text: String, explicit: Boolean): AgentAction.SendMessage? {
        val name = contact.trim(' ', ',', '"', '\'')
        val body = text.replace(rx("""\s+(?:on|in|via)\s+$WA$"""), "").trim()
        val quoted = body.length > 2 && body.first() in "\"'" && body.last() == body.first()
        val clean = body.trim(' ', '"')
            .let { if (quoted) it.trim('\'') else it }
        if (name.isEmpty() || clean.isEmpty() || name.split(' ').size > 5) return null
        if (rx("""^(?:him|her|them|it|me|someone|somebody|(?:some|a|this|that|the)\s+(?:person|guy|one))$""").matches(name)) return null
        if (!quoted) {
            if (nextTask.containsMatchIn(clean)) return null
            // "send the photo", "send my location": a thing, not words to type
            if (!explicit && rx("""^(?:an?|the|my|this|that|it|his|her|our|your|these|those)\b.*""").matches(clean)) return null
        }
        return AgentAction.SendMessage(name, clean)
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

    private fun bare(s: String) = s.lowercase().replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val yes = rx("""(?:(?:yes|yeah|yep|yup|sure|ok|okay|confirm|approve|approved|please|go ahead|do it|send it|send|correct)\s*)+""")
    private val no = rx("""(?:no|nope|cancel|stop|don't|do not|never mind|nevermind|wait)\b.*""")
    private val stop = rx("""(?:(?:please|ok|okay|hey|skynomad)\s+)*(?:stop|cancel|abort|never mind|nevermind)(?:\s+(?:it|that|this|now|please|the task|everything|skynomad|stop))*""")
    private val resume = rx("""(?:resume|continue|carry on|keep going|go on)(?:\s+(?:please|it|the task|now))*""")
    private val correction = rx("""(?:no|actually|instead|wait|also|sorry|i mean|i meant|not)\b.+""")
    private val command = rx("""(?:go|open|launch|start|switch|send|message|text|search|find|look|play|set|reduce|decrease|lower|increase|raise|turn|mute|dim|type|write|scroll|swipe|tap|click|press|take|close|call|show|read|clear)\b.+""")

    /** true = approve, false = reject, null = unclear (never guess an approval). */
    fun yesNo(s: String): Boolean? = bare(s).let { if (no.matches(it)) false else if (yes.matches(it)) true else null }
    fun isStop(s: String) = stop.matches(bare(s))
    fun isResume(s: String) = resume.matches(bare(s))
    fun isCorrection(s: String) = correction.matches(bare(s))
    fun looksLikeCommand(s: String) = command.matches(bare(s))

    // ---- Pauses while speaking ----

    private val unfinished = rx("""(?:^|.*\s)(?:and|then|to|into|for|from|by|of|in|on|with|the|a|an|my|called|named|titled|saying|says|search|find|play|open|send|type|write|message|video|song)""")
    private val onlyOpens = rx("""^$OPEN\S+(?:\s+\S+)?$""")

    fun joinSpeech(before: String, next: String) = "${before.trim()} ${next.trim()}".trim()

    /** How long to wait for more speech: longest when the sentence clearly isn't finished. */
    fun pauseAllowanceMs(heard: String): Long = when {
        unfinished.matches(bare(heard)) -> 4_000L
        onlyOpens.matches(bare(heard)) -> 2_500L // "go to YouTube" is usually followed by "and search ..."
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

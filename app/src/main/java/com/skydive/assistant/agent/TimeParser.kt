package com.skydive.assistant.agent

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.temporal.TemporalAdjusters

/** Finds spoken times such as "tomorrow at 3", "in 20 minutes" or "Friday 10 30 am". Android-free and unit-tested. */
object TimeParser {
    /** [rest] = the sentence without the words that described the time. */
    data class Found(val at: LocalDateTime, val hasTime: Boolean, val rest: String)

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val words = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val more = mapOf("fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty five" to 45, "forty-five" to 45, "fifty" to 50, "sixty" to 60)
    private val num = """\d{1,3}|forty[ -]five|${(more.keys.filter { ' ' !in it && '-' !in it } + words.drop(1)).joinToString("|")}"""
    private fun value(s: String): Int = s.toIntOrNull() ?: words.indexOf(s.lowercase()).takeIf { it >= 0 } ?: more[s.lowercase()] ?: 1 // "a", "an"

    private val part = """(half\s+an?|(?:$num|an?)(?:\s+and\s+a\s+half)?)\s*-?\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?)(\s+and\s+a\s+half)?"""
    private val partRx = rx("""\b$part\b""")
    private val duration = """$part(?:\s*,?\s*(?:and\s+)?$part)*"""
    private val durationRx = rx("""\b$duration\b""")
    private val inDuration = rx("""\b(?:in|after)\s+$duration(?:\s+from\s+now|\s+time)?\b""")

    /** Seconds in "1 hour and 30 minutes", "half an hour", "90 seconds". */
    fun seconds(text: String): Long? {
        val span = durationRx.find(text)?.value ?: return null
        return partRx.findAll(span).sumOf { m ->
            val unit = when (m.groupValues[2].lowercase().take(1)) {
                "s" -> 1L; "m" -> 60L; "h" -> 3_600L; "d" -> 86_400L; else -> 604_800L
            }
            val n = m.groupValues[1].lowercase()
            val half = if (n.startsWith("half") || "half" in n || m.groupValues[3].isNotBlank()) unit / 2 else 0L
            (if (n.startsWith("half")) 0L else value(n.substringBefore(" and ")) * unit) + half
        }.takeIf { it > 0 }
    }

    private val days = DayOfWeek.entries.joinToString("|") { it.name }
    private val months = Month.entries.joinToString("|") { "${it.name}|${it.name.take(3)}" }
    private val partOfDay = """morning|afternoon|evening|night"""
    private val dayRx = rx("""\b(?:on\s+|for\s+|by\s+)?(?:(day\s+after\s+tomorrow|today|tomorrow|tonight)|this\s+($partOfDay)|(next\s+|this\s+|coming\s+)?($days))\b(?:\s+($partOfDay)\b)?""")
    private val dateRx = rx("""\b(?:on\s+|for\s+)?(?:the\s+)?(?:(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($months)|($months)\s+(\d{1,2})(?:st|nd|rd|th)?)\b""")
    private val suffix = """(?:\s*(?:in\s+the\s+(morning|afternoon|evening)|at\s+(night)))?"""
    private val clockAmPm = rx("""\b(?:at\s+|for\s+|by\s+|around\s+)?($num)(?:[:. ]\s?([0-5]\d))?\s*([ap])\.?\s?m\b\.?""")
    private val clock = rx("""\b(?:(?:at|for|by|around)\s+($num)(?:[:. ]\s?([0-5]\d)|\s+(thirty|fifteen|forty[ -]five))?|(\d{1,2}):([0-5]\d))(?:\s*o'?\s?clock)?$suffix(?!\s*(?:%|percent|minutes?|hours?|people|rupees))\b""")
    private val past = rx("""\b(?:at\s+|for\s+|by\s+)?(half\s+past|quarter\s+past|quarter\s+to)\s+($num)$suffix\b""")
    private val fixed = rx("""\b(?:at\s+|for\s+|by\s+)?(noon|midday|midnight)\b""")

    /** [alarm]: a bare "6:30" means the morning. */
    fun find(text: String, now: LocalDateTime = LocalDateTime.now(), alarm: Boolean = false): Found? {
        inDuration.find(text)?.let { m ->
            return Found(now.plusSeconds(seconds(m.value) ?: return null), true, cut(text, m.range))
        }
        var rest = text
        var date: LocalDate? = null
        var period = ""
        dayRx.find(rest)?.let { m ->
            val (named, thisPart, _, weekday, after) = m.destructured
            date = when (named.lowercase().replace(Regex("\\s+"), " ")) {
                "today", "tonight" -> now.toLocalDate()
                "tomorrow" -> now.toLocalDate().plusDays(1)
                "day after tomorrow" -> now.toLocalDate().plusDays(2)
                else -> if (weekday.isBlank()) now.toLocalDate()
                else now.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.valueOf(weekday.uppercase())))
            }
            period = if (named.equals("tonight", true)) "night" else (thisPart + after).lowercase()
            rest = cut(rest, m.range)
        } ?: dateRx.find(rest)?.let { m ->
            val day = (m.groupValues[1] + m.groupValues[4]).toInt()
            val month = Month.entries.first { it.name.startsWith((m.groupValues[2] + m.groupValues[3]).uppercase().take(3)) }
            val d = runCatching { LocalDate.of(now.year, month, day) }.getOrNull() ?: return null
            date = if (d.isBefore(now.toLocalDate())) d.plusYears(1) else d
            rest = cut(rest, m.range)
        }

        var hour = -1
        var minute = 0
        var ampm = ""
        clockAmPm.find(rest)?.let { m ->
            hour = value(m.groupValues[1]); minute = m.groupValues[2].toIntOrNull() ?: 0; ampm = m.groupValues[3].lowercase()
            rest = cut(rest, m.range)
        } ?: past.find(rest)?.let { m ->
            hour = value(m.groupValues[2])
            when (m.groupValues[1].lowercase().replace(Regex("\\s+"), " ")) {
                "half past" -> minute = 30
                "quarter past" -> minute = 15
                else -> { minute = 45; hour = if (hour == 1) 12 else hour - 1 }
            }
            period = (m.groupValues[3] + m.groupValues[4]).lowercase().ifBlank { period }
            rest = cut(rest, m.range)
        } ?: fixed.find(rest)?.let { m ->
            hour = if (m.groupValues[1].equals("midnight", true)) 0 else 12
            ampm = "24"
            rest = cut(rest, m.range)
        } ?: clock.find(rest)?.let { m ->
            val g = m.groupValues
            hour = value(g[1].ifBlank { g[4] })
            minute = g[2].toIntOrNull() ?: g[5].toIntOrNull() ?: g[3].takeIf { it.isNotBlank() }?.let { value(it.replace('-', ' ')) } ?: 0
            period = (g[6] + g[7]).lowercase().ifBlank { period }
            rest = cut(rest, m.range)
        }
        if (hour !in 0..23) {
            if (hour >= 0 || (date == null)) return null
            val h = when (period) { "morning" -> 9; "afternoon" -> 15; "evening" -> 18; "night" -> 20; else -> return Found(date!!.atTime(9, 0), false, rest) }
            return Found(date!!.atTime(h, 0), true, rest)
        }

        val day = date ?: now.toLocalDate()
        val h = when {
            ampm == "24" || hour > 12 || hour == 0 -> hour
            ampm == "a" || (ampm.isEmpty() && period == "morning") -> hour % 12
            ampm == "p" || period == "afternoon" || period == "evening" -> hour % 12 + 12
            period == "night" -> if (hour in 5..11) hour + 12 else hour % 12 // "12 at night", "2 at night"
            alarm -> hour % 12 + if (hour == 12) 12 else 0
            day == now.toLocalDate() -> {
                val early = day.atTime(LocalTime.of(hour % 12, minute))
                if (early.isAfter(now)) early.hour else if (early.plusHours(12).isAfter(now)) early.hour + 12 else hour % 12
            }
            else -> if (hour in 1..6 || hour == 12) hour % 12 + 12 else hour
        }
        var at = day.atTime(h, minute)
        // "12 at night" today is the coming midnight; a bare time that has passed means tomorrow.
        if (!at.isAfter(now) && (date == null || (period == "night" && h < 5))) at = at.plusDays(1)
        return Found(at, true, rest)
    }

    private fun cut(s: String, r: IntRange) = s.removeRange(r).replace(Regex("\\s+"), " ").trim(' ', ',')
}

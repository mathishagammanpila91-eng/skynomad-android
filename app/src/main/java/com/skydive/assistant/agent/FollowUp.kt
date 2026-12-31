package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction

/**
 * The last few things the user asked, so "send that to Sam too" and "call him" work. Built from the
 * user's own words; a sender's name from a notification is only ever used to pick which message to
 * answer, never put into a command. In memory only.
 */
class FollowUp(private val now: () -> Long = System::currentTimeMillis) {
    private val commands = ArrayList<Pair<String, Long>>()
    private var person = ""
    private var personAt = 0L
    private var from = ""
    private var fromAt = 0L

    /** Who the last message read or announced was from, or "" if that was a while ago. */
    val sender get() = if (now() - fromAt <= FRESH_MS) from else ""

    fun heardFrom(name: String) {
        from = name
        fromAt = now()
    }

    fun note(command: String) {
        commands.add(command to now())
        while (commands.size > 4) commands.removeAt(0)
        val named = when (val a = CommandParser.parse(command)) {
            is AgentAction.SendMessage -> a.contact
            is AgentAction.OpenChat -> a.contact
            is AgentAction.WhatsAppCall -> a.contact
            is AgentAction.SendPhoto -> a.contact
            is AgentAction.Sms -> a.contact
            is AgentAction.Call -> a.who
            else -> null
        }
        if (!named.isNullOrBlank() && !PRONOUN.matches(named)) {
            person = named
            personAt = now()
        }
    }

    /** [said] with "that" or "him" filled in, or null to leave it as it is. */
    fun resolve(said: String): String? {
        val s = said.trim(' ', '.', '!', '?')
        val who = if (now() - personAt <= FRESH_MS) person else ""
        (SAME.matchEntire(s))?.let { m ->
            val other = m.groupValues[1].trim()
            val before = commands.lastOrNull { who.isNotEmpty() && it.first.contains(who, ignoreCase = true) } ?: return null
            if (PRONOUN.matches(other)) return null
            return before.first.replaceFirst(who, other, ignoreCase = true)
        }
        TELL.matchEntire(s)?.let { m ->
            val (verb, _, rest) = m.destructured
            // Answering a message that just came in beats an older command's name.
            if (sender.isNotEmpty() && fromAt > personAt && verb.lowercase() in setOf("tell", "message", "text")) {
                val words = rest.trim().removePrefix("that ").trim()
                return if (words.isEmpty()) null else "reply to him saying $words"
            }
            if (who.isEmpty()) return null
            return "$verb $who$rest"
        }
        return null
    }

    /** Earlier requests, only when [goal] points back at one. */
    fun earlier(goal: String): List<String> =
        if (!REFERS.containsMatchIn(goal)) emptyList()
        else commands.filter { now() - it.second <= FRESH_MS && it.first != goal }.takeLast(3).map { "Earlier the user asked: ${it.first}" }

    private companion object {
        const val FRESH_MS = 5 * 60_000L
        val PRONOUN = Regex("him|her|them", RegexOption.IGNORE_CASE)
        val SAME = Regex(
            "(?:and )?(?:(?:send|forward) (?:that|it|the same(?: thing| message| one)?) to|(?:do )?(?:the )?same (?:thing )?(?:for|to|with)) (.+?)(?: too| as well)?",
            RegexOption.IGNORE_CASE
        )
        val TELL = Regex("(call|text|message|tell|email|whatsapp|video call) (him|her|them)\\b(.*)", RegexOption.IGNORE_CASE)
        val REFERS = Regex("\\b(it|that|this|them|there|him|her|again|too|also|same)\\b", RegexOption.IGNORE_CASE)
    }
}

private val FAMILY = listOf(
    listOf("mom", "mum", "mother", "mommy", "mummy", "amma", "ammi"),
    listOf("dad", "father", "daddy", "thaththa", "thathi", "appa"),
    listOf("wife"), listOf("husband"), listOf("brother", "aiya", "malli"), listOf("sister", "akka", "nangi")
)

/** The other words that mean the same person. */
internal fun familyWords(word: String): List<String> = FAMILY.firstOrNull { word in it }.orEmpty() - word

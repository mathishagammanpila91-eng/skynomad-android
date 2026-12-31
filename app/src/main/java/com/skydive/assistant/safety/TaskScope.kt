package com.skydive.assistant.safety

import com.skydive.assistant.agent.CommandParser

/**
 * Which apps a task may use, worked out from the user's own words by rules on the phone.
 * Screen text, messages, notifications and the AI never reach this.
 */
object TaskScope {
    data class App(val packageName: String, val label: String)

    /** The phone's usual apps for a kind of job; empty when it has none. */
    data class Defaults(
        val whatsapp: String = "",
        val sms: String = "",
        val email: String = "",
        val dialer: String = "",
        val browser: String = "",
        val settings: String = "",
        val maps: String = "",
        val clock: String = "",
        val calendar: String = "",
        val youtube: String = ""
    )

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    /** What is being said *to someone* is not an instruction about which app to use. */
    private val quoted = Regex("\"[^\"]*\"|“[^”]*”|\\b(?:saying|that says|which says)\\b.*", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun packagesFor(goal: String, apps: List<App>, defaults: Defaults, front: String = ""): Set<String> {
        val said = goal.replace(quoted, " ").lowercase()
        fun has(pattern: String) = rx("\\b(?:$pattern)\\b").containsMatchIn(said)
        val out = LinkedHashSet<String>()

        fun names(label: String): List<String> {
            val l = label.lowercase().trim()
            // "Google Maps" is asked for as "maps"; "WhatsApp Business" as itself.
            return listOfNotNull(l, l.removePrefix("google ").takeIf { it != l }, l.removePrefix("samsung ").takeIf { it != l }).filter { it.length >= 3 }
        }
        for (app in apps) if (names(app.label).any { has(Regex.escape(it)) }) out.add(app.packageName)
        if (out.isEmpty()) {
            val words = said.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            val heard = (1..3).flatMap { n -> words.windowed(n).map { CommandParser.soundKey(it.joinToString(" ")) } }.toSet()
            for (app in apps) if (names(app.label).any { CommandParser.soundKey(it).let { k -> k.length >= 4 && k in heard } }) out.add(app.packageName)
        }
        if (has("whats ?app") && defaults.whatsapp.isNotEmpty()) out.add(defaults.whatsapp)
        val named = out.isNotEmpty()

        fun add(p: String) { if (p.isNotEmpty()) out.add(p) }
        // A verb picks the usual app, unless the user named one.
        if (!named) {
            if (has("message|msg")) add(defaults.whatsapp)
            if (has("text|sms")) add(defaults.sms)
            if (has("e-?mail|mail")) add(defaults.email)
            if (has("call|dial|ring")) add(defaults.dialer)
            if (has("send .*(photo|picture|screenshot)")) add(defaults.whatsapp)
            if (has("search (?:the )?(?:web|online|internet)|google|look up|website|browse")) add(defaults.browser)
            if (has("directions|navigate|route to")) add(defaults.maps)
            if (has("alarm|timer")) add(defaults.clock)
            if (has("calendar|meeting|appointment|event")) add(defaults.calendar)
            if (has("video|song|music") && has("play|watch")) add(defaults.youtube)
        }
        if (has("settings?|wi-?fi|bluetooth|brightness|battery saver|airplane mode|flight mode|hotspot|dark mode|location|nfc")) add(defaults.settings)

        // "Scroll down", "tap send", "summarise this": about whatever is already in front.
        if (front.isNotEmpty() && (out.isEmpty() || has("this|here|the screen|current|that page"))) out.add(front)
        return out
    }
}

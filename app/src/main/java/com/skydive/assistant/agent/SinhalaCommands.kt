package com.skydive.assistant.agent

/** Everyday Sinhala commands, turned into the English ones Skynomad understands. Works without the AI. */
object SinhalaCommands {
    fun isSinhala(s: String) = s.any { it in '\u0D80'..'\u0DFF' }

    const val PROMPT = "Translate this Sinhala phone command into one short, natural English command, such as " +
        "\"Send a WhatsApp message to Kasun saying ...\", \"Call Amma\", \"Set an alarm for 6:30 am\", \"Open YouTube and play ...\". " +
        "Write people's names in English letters. Keep the text of a message to send in Sinhala exactly as spoken. " +
        "Answer with the English command only."

    private const val OPEN = "(?:අරින්න|ඇරින්න|විවෘත කරන්න|ඕපන් කරන්න|ඔන් කරන්න|යන්න)"
    private const val ON = "(?:දාන්න|ඔන් කරන්න|පත්තු කරන්න)"
    private const val OFF = "(?:නිවන්න|ඕෆ් කරන්න|අයින් කරන්න)"
    private val apps = mapOf(
        "වට්ස්ඇප්" to "WhatsApp", "වට්ස් ඇප්" to "WhatsApp", "වට්සැප්" to "WhatsApp", "යූටියුබ්" to "YouTube", "යූ ටියුබ්" to "YouTube",
        "ක්‍රෝම්" to "Chrome", "ක්රෝම්" to "Chrome", "සැකසුම්" to "Settings", "සෙටින්ග්ස්" to "Settings", "කැමරාව" to "Camera", "කැමරා" to "Camera",
        "ෆේස්බුක්" to "Facebook", "ජීමේල්" to "Gmail", "මැප්ස්" to "Maps"
    )
    private val fixed = listOf(
        "(?:ආපහු|ආපසු) යන්න" to "go back",
        "(?:මුල් තිරයට|හෝම් එකට|මුලට) යන්න" to "go home",
        "පහළට (?:යන්න|ස්ක්‍රෝල් කරන්න)" to "scroll down",
        "(?:උඩට|ඉහළට) (?:යන්න|ස්ක්‍රෝල් කරන්න)" to "scroll up",
        "(?:ටෝච් එක|ටෝච්) $ON" to "turn on the torch",
        "(?:ටෝච් එක|ටෝච්) $OFF" to "turn off the torch",
        "(?:සංගීතය|සින්දුව|සිංදුව) (?:නවත්වන්න|නතර කරන්න)" to "pause the music",
        "(?:ඊළඟ|ඊලඟ) (?:සින්දුව|සිංදුව)(?: දාන්න)?" to "next song",
        "(?:කලින්|පෙර) (?:සින්දුව|සිංදුව)(?: දාන්න)?" to "previous song",
        "(?:නොටිෆිකේෂන්|දැනුම්දීම්)(?: ටික)? කියවන්න" to "read my notifications",
        "(?:ස්ක්‍රීන්ෂොට්|ස්ක්‍රීන් ෂොට්)(?: එකක්)? ගන්න" to "take a screenshot",
        "(?:එළිය|බ්‍රයිට්නස්|දීප්තිය)(?: එක)? අඩු කරන්න" to "reduce brightness",
        "(?:එළිය|බ්‍රයිට්නස්|දීප්තිය)(?: එක)? වැඩි කරන්න" to "increase brightness",
        "(?:සද්දෙ|සද්දය|ශබ්දය|වොලියුම්)(?: එක)? අඩු කරන්න" to "reduce volume",
        "(?:සද්දෙ|සද්දය|ශබ්දය|වොලියුම්)(?: එක)? වැඩි කරන්න" to "increase volume",
        "ඉංග්‍රීසියෙන් කතා කරන්න" to "speak in English"
    ).map { (rx, en) -> Regex(rx) to en }

    fun toEnglish(spoken: String): String? {
        val s = spoken.trim(' ', '.', '!', '?').replace(Regex("\\s+"), " ")
        fixed.firstOrNull { it.first.matches(s) }?.let { return it.second }
        val app = Regex("(.+?)(?: එක| එකට|වලට)? $OPEN").matchEntire(s)?.groupValues?.get(1)?.trim() ?: return null
        return apps[app]?.let { "open $it" }
    }
}

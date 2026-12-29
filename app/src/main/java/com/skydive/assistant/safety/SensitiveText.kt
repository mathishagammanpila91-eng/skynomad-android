package com.skydive.assistant.safety

/** Bank alerts and one-time codes. Text like this is never read aloud or sent to any AI. */
object SensitiveText {
    const val HIDDEN = "[hidden]"

    private fun rx(s: String) = Regex(s, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private val codeWords = rx("\\b(otp|one[- ]?time|verification code|security code|auth(entication)? code|passcode|login code|confirmation code|your code|code is|pin is)\\b")
    private val digits = Regex("(?<![\\d.,])\\d{4,8}(?![.,]?\\d)|\\b\\d{3}[- ]\\d{3}\\b")
    private val isYourCode = rx("\\b\\d{4,8}\\b is (your|the) .{0,30}(code|otp|pin|password)")

    private val account = rx("\\b(a/c|acct|account|acc\\.? ?no|card)\\b")
    private val money = rx("(\\b(rs|lkr|usd|eur|gbp|inr)\\b\\.? ?[\\d,]+)|([\\d,]+\\.\\d{2} ?\\b(lkr|usd)\\b)|[$£€] ?[\\d,]+")
    private val movement = rx("\\b(debit(ed)?|credit(ed)?|withdraw(n|al)?|deposit(ed)?|purchase[d]?|paid|payment|transaction|transferred?|balance|spent)\\b")
    private val balance = rx("\\b(available|avl\\.?|account|a/c) ?(bal(ance)?)\\b")

    fun looksSensitive(text: String, sender: String = ""): Boolean {
        if (text.length < 4 && sender.isBlank()) return false
        if (isYourCode.containsMatchIn(text)) return true
        if (codeWords.containsMatchIn(text) && digits.containsMatchIn(text)) return true
        val hasMoney = money.containsMatchIn(text)
        if (balance.containsMatchIn(text) && (hasMoney || digits.containsMatchIn(text))) return true
        if (hasMoney && account.containsMatchIn(text) && movement.containsMatchIn(text)) return true
        // Anything about money from a sender that is named like a bank.
        return sender.isNotBlank() && AppClassifier.bankSender.containsMatchIn(sender) && (hasMoney || movement.containsMatchIn(text) || digits.containsMatchIn(text))
    }
}

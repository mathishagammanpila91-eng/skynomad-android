package com.skydive.assistant.safety

import com.skydive.assistant.data.ScreenNode

/** Sign-in, code, card and final payment screens belong to the user. */
object HandOver {
    enum class Kind(val tell: String) {
        PASSWORD("Type your password yourself"),
        CODE("Enter the PIN or code yourself"),
        CARD("Fill in the card details yourself"),
        SIGN_IN("Sign in yourself"),
        PAYMENT("Check the payment and press the Pay button yourself if you want it")
    }

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val passwordField = rx("\\b(password|passphrase)\\b|password|passwd")
    private val codeField = rx("\\b(pin|mpin|m-pin|passcode|otp|one[- ]?time (code|password|pin)|verification code|security code|auth(entication)? code|6[- ]digit code)\\b|otp_|_otp|_pin\\b|pin_")
    private val cardField = rx("\\b(card ?number|cvv|cvc|cvv2|expiry|expiration|mm ?/ ?yy|name on card)\\b|card_?number|cc_?num|cvv|cvc")
    private val identityField = rx("\\b(e-?mail|user ?name|user ?id|phone|mobile|nic|customer id|login id)\\b|email|username")
    private val signInButton = rx("^(sign ?in|log ?in|login|sign in securely)$")
    private val signInWords = rx("\\b(sign ?in|log ?in|login)\\b")
    private val askForCode = rx("\\b(enter|type) (the |your )?(\\d[- ]digit )?(otp|pin|passcode|verification code|security code|code we sent|password)\\b")

    private val finalPay = rx(
        "^(pay|pay now|pay securely|pay (rs|lkr|usd)\\.? ?[\\d,.]+|pay [$£€] ?[\\d,.]+|confirm (and )?pay(ment)?|place (your )?order|buy now|1-tap buy|" +
            "complete (purchase|payment|order)|make payment|confirm (purchase|order)|slide to pay|swipe to pay|subscribe and pay)$"
    )
    private val checkout = rx("\\b(order total|total|amount payable|amount due|payment method|order summary|checkout|card ending|paying with|pay with)\\b|•{2,}|\\*{4}")

    fun detect(nodes: List<ScreenNode>): Kind? {
        fun about(n: ScreenNode) = "${n.label} ${n.hint} ${n.viewId}"
        val fields = nodes.filter { it.editable }
        if (fields.any { it.password && codeField.containsMatchIn(about(it)) }) return Kind.CODE
        if (nodes.any { it.password }) return Kind.PASSWORD
        if (fields.any { cardField.containsMatchIn(about(it)) }) return Kind.CARD
        if (fields.any { codeField.containsMatchIn(about(it)) }) return Kind.CODE
        if (fields.any { passwordField.containsMatchIn(about(it)) }) return Kind.PASSWORD
        if (nodes.any { askForCode.containsMatchIn(it.label) } && (fields.isNotEmpty() || keypad(nodes))) return Kind.CODE
        if (fields.any { identityField.containsMatchIn(about(it)) } &&
            (nodes.any { it.clickable && signInButton.matches(it.label.trim()) } || nodes.any { !it.clickable && it.label.length <= 60 && signInWords.containsMatchIn(it.label) })
        ) return Kind.SIGN_IN
        if (nodes.any { (it.clickable || it.label.length <= 30) && finalPay.matches(it.label.trim()) } && nodes.any { checkout.containsMatchIn(it.label) && !finalPay.matches(it.label.trim()) }) return Kind.PAYMENT
        return null
    }

    private fun keypad(nodes: List<ScreenNode>) = nodes.count { it.clickable && it.label.length == 1 && it.label[0].isDigit() } >= 9

    /** A field whose contents must never be read, kept or filled in. */
    fun secret(password: Boolean, about: String): Boolean =
        password || passwordField.containsMatchIn(about) || codeField.containsMatchIn(about) || cardField.containsMatchIn(about)
}

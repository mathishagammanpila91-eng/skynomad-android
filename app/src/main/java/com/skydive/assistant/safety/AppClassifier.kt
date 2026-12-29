package com.skydive.assistant.safety

/**
 * Recognises bank, wallet and password apps from their package name and name. Android has no
 * "finance" app category, so the category is only used to leave games out.
 */
object AppClassifier {
    enum class Kind(val label: String) { BANK("Bank"), WALLET("Wallet or payments"), PASSWORDS("Passwords or codes") }

    private const val CATEGORY_GAME = 0 // ApplicationInfo.CATEGORY_GAME

    private fun rx(vararg parts: String) = Regex(parts.joinToString("|"), RegexOption.IGNORE_CASE)

    private val passwordPackage = rx(
        "password", "passkey", "authenticator", "onepassword", "agilebits", "bitwarden", "x8bit", "lastpass", "dashlane", "keepass",
        "samsungpass", "enpass", "proton\\.android\\.pass", "nordpass", "callpod\\.android_apps\\.keeper", "authy", "duosecurity"
    )
    private val passwordName = rx(
        "password", "authenticator", "\\b1password\\b", "bitwarden", "lastpass", "dashlane", "keepass", "samsung pass", "enpass",
        "proton pass", "nordpass", "\\bauthy\\b", "\\bkeeper\\b", "duo mobile"
    )

    private val walletPackage = rx(
        "wallet", "paypal", "payoneer", "skrill", "transferwise", "revolut", "com\\.samsung\\.android\\.spay", "walletnfcrel",
        "nbu\\.paisa", "phonepe", "paytm", "alipay", "venmo", "squareup\\.cash", "binance", "coinbase", "metamask", "frimi", "ezcash", "ez\\.cash",
        "mcash", "\\bgenie\\b", "dialog\\.genie", "lk\\.ipay", "\\.ipay\\b", "upay", "helapay", "lankaqr", "justpay", "lankapay", "qplus", "payhere", "mintpay", "koko"
    )
    private val walletName = rx(
        "wallet", "paypal", "payoneer", "\\bskrill\\b", "\\bwise\\b", "revolut", "samsung pay", "google pay", "\\bgpay\\b", "apple pay",
        "binance", "coinbase", "metamask", "\\bfrimi\\b", "ez ?cash", "\\bm ?cash\\b", "\\bgenie\\b", "\\bipay\\b", "\\bupay\\b", "helapay",
        "lankaqr", "justpay", "lankapay", "\\bq\\+", "payhere", "mintpay", "\\bkoko\\b"
    )

    private val bankPackage = rx(
        "bank", "combank", "commercialbk", "sampath", "\\.hnb", "hnb\\.", "peoplesbank", "peopleswave", "peoplespay", "\\.boc\\.", "boc\\.lk",
        "\\.ndb", "ndbneos", "\\.dfcc", "dfcc\\.", "seylan", "nationstrust", "\\.ntb\\.", "panasia", "unionb", "amana", "cargillsbank",
        "\\.nsb", "lolc", "hsbc", "standardchartered", "\\.scb\\.", "citimobile", "\\.citi\\."
    )
    private val bankName = rx(
        "\\bbank", "banking", "com ?bank", "commercial bank", "sampath", "vishwa", "\\bwepay\\b", "\\bhnb\\b", "people'?s ?(bank|wave|pay)",
        "bank of ceylon", "\\bboc\\b", "\\bndb\\b", "\\bneos\\b", "\\bdfcc\\b", "seylan", "nations ?trust", "\\bntb\\b", "pan ?asia",
        "union ?bank", "amana", "cargills bank", "\\bnsb\\b", "\\bhdfc\\b", "sanasa", "\\blolc\\b", "\\bhsbc\\b", "standard chartered",
        "\\bciti\\b", "\\bsolo\\b"
    )

    /** Bank names as SMS senders write them, for spotting bank alerts. */
    val bankSender = bankName

    fun classify(packageName: String, label: String, category: Int = -1): Kind? {
        if (category == CATEGORY_GAME) return null
        val name = label.replace('’', '\'')
        return when {
            passwordPackage.containsMatchIn(packageName) || passwordName.containsMatchIn(name) -> Kind.PASSWORDS
            walletPackage.containsMatchIn(packageName) || walletName.containsMatchIn(name) -> Kind.WALLET
            bankPackage.containsMatchIn(packageName) || bankName.containsMatchIn(name) -> Kind.BANK
            else -> null
        }
    }
}

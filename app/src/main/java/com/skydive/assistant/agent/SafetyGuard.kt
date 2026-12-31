package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.ScreenNode

object SafetyGuard {
    private val sensitiveKeywords = listOf(
        "send", "delete", "remove permanently", "erase", "uninstall", "factory reset",
        "pay now", "purchase", "buy now", "checkout", "confirm payment", "transfer",
        "wire", "submit order", "post publicly", "publish", "format"
    )
    // Whole words only: "wire" must not match "Wireless".
    private val sensitive = Regex(sensitiveKeywords.joinToString("|", "\\b(?:", ")\\b") { Regex.escape(it) })
    /**
     * Buttons that spend, send, publish, remove or call. They count only when the words lead a short
     * button label, so an article that mentions "call" or a "Posts" tab asks nothing.
     */
    private val button = Regex(
        "^(?:(?:tap to |slide to |swipe to )?(?:pay|buy|book|subscribe|remove|call|post|publish)\\b" +
            "|(?:voice|video) call\\b|order now|order\\b.{0,12}(?:rs|lkr|\\$)|share (?:now|post|publicly|to (?:story|feed|everyone))" +
            "|.*\\b(?:place (?:your |the )?order|clear (?:all )?data|clear all|clear storage|delete|pay now|buy now)\\b)"
    )
    private val harmless = Regex("^(?:call (?:log|logs|history|settings|details|recordings|forwarding)|book ?marks?|post(?:al)? code|confirm password)\\b")

    /** "Confirm" alone says nothing: it matters when the screen is about money, removing or sending. */
    private val confirmButton = Regex("^(?:(?:tap|slide|swipe) to )?confirm\\b")
    private val atStake = Regex("\\b(?:pay|payment|buy|order|total|amount|price|delete|remove|erase|send|transfer|rs|lkr)\\b|\\$")

    /** Whether the AI's own "this is sensitive" is about something that still gets a question. */
    fun paysDeletesOrSends(said: String): Boolean =
        said.isBlank() || Regex("\\b(?:pay\\w*|buy\\w*|purchas\\w*|order\\w*|money|book\\w*|subscri\\w*|delet\\w*|remov\\w*|eras\\w*|clear\\w*|uninstall\\w*|send\\w*|post\\w*|publish\\w*|shar\\w*|call\\w*|email\\w*|messag\\w*|transfer\\w*)\\b")
            .containsMatchIn(said.lowercase())

    /** Never pressed a second time, even when Android says the first press did not land. */
    private val neverRepeat = Regex("\\b(?:send|pay|buy|order|delete|confirm|book|call|post|publish|subscribe|transfer|remove|purchase)\\b")

    fun mayRepeat(label: String, nodes: List<ScreenNode>, x: Float, y: Float): Boolean =
        (candidates(nodes, x, y) + label).none { neverRepeat.containsMatchIn(it.lowercase()) } &&
            !inspect(AgentAction.Tap(x, y, label), nodes).needsReview

    /** Everything written on the button under the finger, not only the model's description of it. */
    fun candidates(nodes: List<ScreenNode>, x: Float, y: Float): List<String> {
        val under = nodes.filter { it.bounds.contains(x.toInt(), y.toInt()) }.sortedBy { it.bounds.width().toLong() * it.bounds.height() }
        val pressed = under.firstOrNull { it.clickable }
        val inside = if (pressed == null) emptyList() else nodes.filter { pressed.bounds.contains(it.bounds) }.flatMap { listOf(it.label, it.viewId.replace('_', ' ')) }
        return (inside + labelAt(nodes, x, y)).filter { it.isNotBlank() }.distinct()
    }

    /** The word that makes this button worth asking about, or null. [composing] = there is a box with text to publish. */
    private fun risky(label: String, composing: Boolean): String? {
        val text = label.lowercase().replace('_', ' ').trim()
        if (text.isEmpty()) return null
        sensitive.find(text)?.let { return it.value }
        if (text.length > 40 || harmless.containsMatchIn(text)) return null
        // A bare "Share" usually only opens a menu; under a box with text in it, it publishes.
        if (text == "share" && composing) return "share"
        return button.find(text)?.value?.take(30)
    }

    private val searchField = Regex("search|url|query|find|omnibox|address", RegexOption.IGNORE_CASE)

    data class SafetyResult(
        val needsReview: Boolean,
        val title: String = "",
        val reason: String = "",
        val summary: String = ""
    )

    fun inspect(
        action: AgentAction,
        nodes: List<ScreenNode>,
        modelFlagged: Boolean = false,
        modelReason: String = ""
    ): SafetyResult {
        if (modelFlagged) {
            return SafetyResult(
                needsReview = true,
                title = "Review sensitive step",
                reason = modelReason.ifBlank { "Skynomad flagged this action for your confirmation." },
                summary = summarize(action, nodes)
            )
        }

        val labels = when (action) {
            // The model's own label is not trusted alone: what is really under the finger counts too.
            is AgentAction.Tap -> candidates(nodes, action.x, action.y) + action.label
            is AgentAction.LongPress -> candidates(nodes, action.x, action.y) + action.label
            is AgentAction.TapLabel -> {
                val match = nodes.firstOrNull { it.label.equals(action.query, true) } ?: nodes.firstOrNull { it.label.contains(action.query, true) }
                (match?.let { candidates(nodes, it.centerX, it.centerY) + it.label }.orEmpty()) + action.query
            }
            is AgentAction.GoTo -> listOf(action.label)
            is AgentAction.TypeText -> {
                val field = nodes.firstOrNull { it.editable && it.bounds.contains(action.x.toInt(), action.y.toInt()) }
                    ?: nodes.singleOrNull { it.editable }
                if (action.submit && (field == null || !searchField.containsMatchIn("${field.viewId} ${field.label}"))) {
                    return SafetyResult(
                        needsReview = true,
                        title = "Confirm before sending",
                        reason = "Pressing Enter here may send this text.",
                        summary = "Type and submit \"${action.text}\""
                    )
                }
                emptyList()
            }
            else -> emptyList()
        }

        val composing = nodes.any { it.editable && !searchField.containsMatchIn("${it.viewId} ${it.label} ${it.hint}") }
        val hit = labels.firstNotNullOfOrNull { risky(it, composing) }
            ?: "confirm".takeIf { _ ->
                labels.any { confirmButton.containsMatchIn(it.lowercase().trim()) && !harmless.containsMatchIn(it.lowercase().trim()) } &&
                    nodes.any { atStake.containsMatchIn(it.label.lowercase()) }
            }
        if (hit != null) {
            return SafetyResult(
                needsReview = true,
                title = "Confirm before continuing",
                reason = "This looks like a sensitive action (\"$hit\").",
                summary = summarize(action, nodes)
            )
        }
        return SafetyResult(needsReview = false)
    }

    /** Label (or view id for icon-only buttons) of the smallest element under the point. */
    fun labelAt(nodes: List<ScreenNode>, x: Float, y: Float): String {
        return nodes.filter { it.bounds.contains(x.toInt(), y.toInt()) }
            .sortedBy { it.bounds.width().toLong() * it.bounds.height() }
            .firstNotNullOfOrNull { n -> n.label.ifBlank { n.viewId.replace('_', ' ') }.takeIf { it.isNotBlank() } }
            .orEmpty()
    }

    fun summarize(action: AgentAction, nodes: List<ScreenNode> = emptyList()): String = when (action) {
        is AgentAction.Tap -> "Tap \"${labelAt(nodes, action.x, action.y).ifBlank { action.label }.take(60)}\""
        is AgentAction.TapLabel -> "Tap \"${action.query}\""
        is AgentAction.SendMessage -> "Send \"${action.text}\" to ${action.contact}"
        is AgentAction.LongPress -> "Long press \"${action.label}\""
        is AgentAction.TypeText -> "Type \"${action.text}\"${if (action.submit) " and submit" else ""}"
        is AgentAction.Swipe -> "Swipe ${action.label}".trim()
        is AgentAction.GoTo -> "Open \"${action.label}\""
        is AgentAction.Toggle -> "Turn ${if (action.on) "on" else "off"} ${action.label.substringBefore('|')}"
        is AgentAction.OpenApp -> "Open app \"${action.query}\""
        else -> "Execute action"
    }
}

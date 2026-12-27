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

        val label = when (action) {
            // The model's own label is not trusted alone: what is really under the finger counts too.
            is AgentAction.Tap -> "${action.label} ${labelAt(nodes, action.x, action.y)}"
            is AgentAction.LongPress -> "${action.label} ${labelAt(nodes, action.x, action.y)}"
            is AgentAction.TapLabel -> action.query
            is AgentAction.GoTo -> action.label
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
                ""
            }
            else -> ""
        }.lowercase()

        if (label.isNotBlank()) {
            val hit = sensitive.find(label)?.value
            if (hit != null) {
                return SafetyResult(
                    needsReview = true,
                    title = "Confirm before continuing",
                    reason = "This looks like a sensitive action (\"$hit\").",
                    summary = summarize(action, nodes)
                )
            }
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

package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.ScreenNode

object SafetyGuard {
    private val sensitiveKeywords = listOf(
        "send", "delete", "remove permanently", "erase", "uninstall", "factory reset",
        "pay now", "purchase", "buy now", "checkout", "confirm payment", "transfer",
        "wire", "submit order", "post publicly", "publish", "format"
    )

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
                reason = modelReason.ifBlank { "Skydive flagged this action for your confirmation." },
                summary = summarize(action)
            )
        }

        val label = when (action) {
            is AgentAction.Tap -> {
                val explicit = action.label
                if (explicit.isNotBlank()) explicit
                else findNearestNodeLabel(nodes, action.x, action.y)
            }
            is AgentAction.LongPress -> action.label.ifBlank { findNearestNodeLabel(nodes, action.x, action.y) }
            else -> ""
        }.lowercase()

        if (label.isNotBlank()) {
            val hit = sensitiveKeywords.firstOrNull { label.contains(it) }
            if (hit != null) {
                return SafetyResult(
                    needsReview = true,
                    title = "Confirm before continuing",
                    reason = "This looks like a sensitive action (\"$hit\").",
                    summary = "Tap \"$label\""
                )
            }
        }
        return SafetyResult(needsReview = false)
    }

    private fun findNearestNodeLabel(nodes: List<ScreenNode>, x: Float, y: Float): String {
        return nodes.firstOrNull { it.bounds.contains(x.toInt(), y.toInt()) && it.label.isNotBlank() }?.label.orEmpty()
    }

    private fun summarize(action: AgentAction): String = when (action) {
        is AgentAction.Tap -> if (action.label.isNotBlank()) "Tap \"${action.label}\"" else "Tap (${action.x.toInt()}, ${action.y.toInt()})"
        is AgentAction.LongPress -> "Long press \"${action.label}\""
        is AgentAction.TypeText -> "Type \"${action.text.take(40)}\""
        is AgentAction.Swipe -> "Swipe ${action.label}".trim()
        is AgentAction.OpenApp -> "Open app \"${action.query}\""
        else -> "Execute action"
    }
}

package com.skydive.assistant.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStepPlan
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.ScreenNode
import kotlin.math.min

/**
 * Zero-latency deterministic command router inspired by Skydive / Freefall's instant path.
 * Handles common OS actions, app launches, UI element clicks, Teach/Guide circles & arrows,
 * annotation clearing, and interactive showcase demos without waiting on a cloud round-trip.
 */
class FastLocalRouter(private val context: Context) {

    fun route(
        prompt: String,
        nodes: List<ScreenNode>,
        screenW: Int,
        screenH: Int,
        mode: ExecutionMode
    ): AgentStepPlan? {
        val raw = prompt.trim()
        val p = raw.lowercase()
        val guideOnly = mode == ExecutionMode.GUIDE_ME ||
            p.startsWith("where ") ||
            p.startsWith("show me") ||
            p.startsWith("point to") ||
            p.startsWith("point at") ||
            p.startsWith("circle ") ||
            p.startsWith("highlight ") ||
            p.startsWith("teach me") ||
            p.startsWith("annotate ")

        // 1. Clear drawings/annotations
        if (p == "clear" || p.contains("clear drawing") || p.contains("clear annotation") ||
            p.contains("clear screen") || p.contains("remove circle") || p.contains("remove note")
        ) {
            return AgentStepPlan(
                thought = "Clearing all on-screen annotations",
                reply = "Cleared all annotations.",
                actions = listOf(AgentAction.ClearAnnotations, AgentAction.Done("Cleared annotations")),
                finished = true
            )
        }

        // 2. Demo mouse tour (instant showcase of cursor + ripple + annotation)
        if (p.contains("demo") || p.contains("cursor tour") || p.contains("test mouse") || p.contains("show cursor")) {
            val cx = screenW * 0.5f
            val cy = screenH * 0.5f
            val r = min(screenW, screenH) * 0.14f
            return AgentStepPlan(
                thought = "Running interactive Skydive cursor & overlay tour",
                reply = "Watch the AI cursor glide, circle, point, and tap!",
                actions = listOf(
                    AgentAction.ClearAnnotations,
                    AgentAction.AnnotateCircle(cx, cy - screenH * 0.10f, r, "Live Guide circle — tap ✕ to dismiss"),
                    AgentAction.AnnotateArrow(screenW * 0.22f, screenH * 0.26f, cx - r * 0.7f, cy - screenH * 0.12f, "Pointing arrow"),
                    AgentAction.Wait(700L),
                    AgentAction.Swipe(cx, screenH * 0.62f, cx, screenH * 0.36f, "smooth scroll demo"),
                    AgentAction.Done("Demo complete! Try typing or speaking any command.")
                ),
                finished = true
            )
        }

        // 3. Global navigation
        when {
            p == "go back" || p == "back" || p == "navigate back" -> {
                return AgentStepPlan(
                    thought = "Global back navigation",
                    reply = "Going back.",
                    actions = listOf(AgentAction.GlobalNav("back"), AgentAction.Done("Went back")),
                    finished = true
                )
            }
            p == "go home" || p == "home" || p == "home screen" -> {
                return AgentStepPlan(
                    thought = "Global home navigation",
                    reply = "Going to the home screen.",
                    actions = listOf(AgentAction.GlobalNav("home"), AgentAction.Done("Opened home screen")),
                    finished = true
                )
            }
            p.contains("recents") || p.contains("app switcher") || p.contains("recent apps") -> {
                return AgentStepPlan(
                    thought = "Opening recent apps",
                    reply = "Opening app switcher.",
                    actions = listOf(AgentAction.GlobalNav("recents"), AgentAction.Done("Opened recents")),
                    finished = true
                )
            }
            p.contains("notification") && (p.contains("open") || p.contains("show") || p.contains("pull")) -> {
                return AgentStepPlan(
                    thought = "Expanding notifications shade",
                    reply = "Opening notifications.",
                    actions = listOf(AgentAction.GlobalNav("notifications"), AgentAction.Done("Opened notifications")),
                    finished = true
                )
            }
            p.contains("quick settings") -> {
                return AgentStepPlan(
                    thought = "Opening quick settings panel",
                    reply = "Opening Quick Settings.",
                    actions = listOf(AgentAction.GlobalNav("quick_settings"), AgentAction.Done("Opened Quick Settings")),
                    finished = true
                )
            }
        }

        // 4. Scroll / swipe
        val cx = screenW * 0.5f
        when {
            p.contains("scroll down") || p.contains("swipe up") || p == "down" -> {
                return AgentStepPlan(
                    thought = "Scrolling screen down",
                    reply = "Scrolling down.",
                    actions = listOf(
                        AgentAction.Swipe(cx, screenH * 0.72f, cx, screenH * 0.28f, "down"),
                        AgentAction.Done("Scrolled down")
                    ),
                    finished = true
                )
            }
            p.contains("scroll up") || p.contains("swipe down") || p == "up" -> {
                return AgentStepPlan(
                    thought = "Scrolling screen up",
                    reply = "Scrolling up.",
                    actions = listOf(
                        AgentAction.Swipe(cx, screenH * 0.30f, cx, screenH * 0.74f, "up"),
                        AgentAction.Done("Scrolled up")
                    ),
                    finished = true
                )
            }
            p.contains("swipe left") || p.contains("next page") -> {
                return AgentStepPlan(
                    thought = "Swiping left",
                    reply = "Swiping left.",
                    actions = listOf(
                        AgentAction.Swipe(screenW * 0.82f, screenH * 0.5f, screenW * 0.18f, screenH * 0.5f, "left"),
                        AgentAction.Done("Swiped left")
                    ),
                    finished = true
                )
            }
            p.contains("swipe right") || p.contains("previous page") -> {
                return AgentStepPlan(
                    thought = "Swiping right",
                    reply = "Swiping right.",
                    actions = listOf(
                        AgentAction.Swipe(screenW * 0.18f, screenH * 0.5f, screenW * 0.82f, screenH * 0.5f, "right"),
                        AgentAction.Done("Swiped right")
                    ),
                    finished = true
                )
            }
        }

        // 5. Type text directly
        if (p.startsWith("type ")) {
            val text = raw.substring(5).trim()
            if (text.isNotEmpty()) {
                return AgentStepPlan(
                    thought = "Typing text into focused field",
                    reply = "Typing \"$text\"",
                    actions = listOf(AgentAction.TypeText(text, submit = false), AgentAction.Done("Typed text")),
                    finished = true
                )
            }
        }

        // 6. Match visible UI elements on screen (both Act and Guide mode!)
        val targetQuery = extractTargetQuery(p)
        if (targetQuery != null && nodes.isNotEmpty()) {
            val match = findBestNode(nodes, targetQuery)
            if (match != null) {
                val radius = (min(match.bounds.width(), match.bounds.height()) * 0.65f)
                    .coerceIn(48f, min(screenW, screenH) * 0.18f)
                return if (guideOnly) {
                    val arrowStartX = if (match.centerX > screenW * 0.5f) match.centerX - radius * 2.2f else match.centerX + radius * 2.2f
                    val arrowStartY = (match.centerY - radius * 1.4f).coerceAtLeast(screenH * 0.16f)
                    AgentStepPlan(
                        thought = "Guiding user to \"${match.label}\"",
                        reply = "Right here: \"${match.label}\". Tap ✕ on the note when done.",
                        actions = listOf(
                            AgentAction.AnnotateCircle(match.centerX, match.centerY, radius, null),
                            AgentAction.AnnotateArrow(
                                arrowStartX.coerceIn(40f, screenW - 40f),
                                arrowStartY,
                                match.centerX + if (match.centerX > screenW * 0.5f) -radius * 0.85f else radius * 0.85f,
                                match.centerY,
                                "Tap \"${match.label}\""
                            ),
                            AgentAction.Done("Pointed to ${match.label}")
                        ),
                        finished = true
                    )
                } else {
                    AgentStepPlan(
                        thought = "Tapping visible element \"${match.label}\"",
                        reply = "Tapping \"${match.label}\".",
                        actions = listOf(
                            AgentAction.Tap(match.centerX, match.centerY, match.label),
                            AgentAction.Done("Tapped ${match.label}")
                        ),
                        finished = true
                    )
                }
            }
        }

        // 7. System Settings shortcuts
        if (p.contains("wifi settings") || p.contains("wi-fi settings") || p == "open wifi") {
            return AgentStepPlan(
                thought = "Opening Wi-Fi settings",
                reply = "Opening Wi-Fi settings.",
                actions = listOf(AgentAction.OpenSettings(Settings.ACTION_WIFI_SETTINGS), AgentAction.Done("Opened Wi-Fi settings")),
                finished = true
            )
        }
        if (p.contains("bluetooth settings") || p == "open bluetooth") {
            return AgentStepPlan(
                thought = "Opening Bluetooth settings",
                reply = "Opening Bluetooth settings.",
                actions = listOf(AgentAction.OpenSettings(Settings.ACTION_BLUETOOTH_SETTINGS), AgentAction.Done("Opened Bluetooth settings")),
                finished = true
            )
        }
        if (p.contains("display settings") || p.contains("brightness settings")) {
            return AgentStepPlan(
                thought = "Opening Display settings",
                reply = "Opening Display settings.",
                actions = listOf(AgentAction.OpenSettings(Settings.ACTION_DISPLAY_SETTINGS), AgentAction.Done("Opened Display settings")),
                finished = true
            )
        }

        // 8. Open installed app
        if (p.startsWith("open ") || p.startsWith("launch ") || p.startsWith("start ")) {
            val query = raw.substringAfter(' ').trim()
            if (query.isNotEmpty() && hasMatchingApp(query)) {
                return AgentStepPlan(
                    thought = "Launching app matching \"$query\"",
                    reply = "Opening $query.",
                    actions = listOf(AgentAction.OpenApp(query), AgentAction.Done("Opened $query")),
                    finished = true
                )
            }
        }

        return null
    }

    private fun extractTargetQuery(lowerPrompt: String): String? {
        val prefixes = listOf(
            "where do i turn on ", "where is the ", "where is ", "show me where to ",
            "show me ", "point to ", "point at ", "circle the ", "circle ",
            "highlight the ", "highlight ", "annotate ", "tap the ", "tap on ",
            "tap ", "click the ", "click on ", "click ", "press the ", "press ",
            "turn on ", "turn off ", "toggle ", "switch to ", "select "
        )
        for (prefix in prefixes) {
            if (lowerPrompt.startsWith(prefix)) {
                val rest = lowerPrompt.removePrefix(prefix)
                    .trim(' ', '?', '.', '!', '"', '\'')
                if (rest.isNotBlank()) return rest
            }
        }
        return null
    }

    private fun findBestNode(nodes: List<ScreenNode>, query: String): ScreenNode? {
        val tokens = query.split(' ').filter { it.length >= 2 }
        var best: ScreenNode? = null
        var bestScore = 0

        for (n in nodes) {
            val lbl = n.label.lowercase()
            if (lbl.isBlank()) continue
            var score = 0
            if (lbl == query) score += 100
            else if (lbl.contains(query)) score += 70
            else {
                for (t in tokens) {
                    if (lbl.contains(t)) score += 22
                }
            }
            if (score > 0 && (n.clickable || n.checkable || n.editable)) score += 15
            if (score > bestScore) {
                bestScore = score
                best = n
            }
        }
        return if (bestScore >= 22) best else null
    }

    fun resolveLaunchIntent(query: String): Intent? {
        val q = query.lowercase().trim()
        if (q == "settings") return Intent(Settings.ACTION_SETTINGS)

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == q
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(q)
        } ?: return null
        return pm.getLaunchIntentForPackage(match.activityInfo.packageName)
    }

    private fun hasMatchingApp(query: String): Boolean = resolveLaunchIntent(query) != null
}

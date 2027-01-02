package com.skydive.assistant.agent

import com.skydive.assistant.Names
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStepPlan
import com.skydive.assistant.data.DrivesScreen
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.ScreenNode
import kotlin.math.min

/**
 * Natural-language, zero-latency local command router for Skynomad.
 * Handles multi-step commands ("open WhatsApp and search for John", "go to YouTube and search...",
 * "open Chrome and go to youtube.com", "take me back to the app") with cursor-driven execution
 * and no API key required.
 */
class FastLocalRouter(private val context: Context) {

    fun route(
        prompt: String,
        nodes: List<ScreenNode>,
        screenW: Int,
        screenH: Int,
        mode: ExecutionMode
    ): AgentStepPlan? {
        val raw = stripPolitePrefixes(prompt.trim())
        if (raw.isEmpty()) return null
        val p = raw.lowercase()

        // Messages, YouTube and level changes first: their text may contain words the rules below react to.
        routeParsed(raw, mode)?.let { return it }

        // Conversational replies & screen reading (short phrases only, so long commands are never hijacked)
        if (isShort(p)) when {
            p == "hi" || p == "hello" || p == "hey" || p.startsWith("hey skynomad") || p.startsWith("hi skynomad") -> {
                return AgentStepPlan(
                    thought = "Greeting user",
                    reply = "Hey! I'm listening. Tell me which app to open, what to search, or ask what's on your screen.",
                    actions = listOf(AgentAction.Done("Greeted user")),
                    finished = true
                )
            }
            p.contains("how are you") -> {
                return AgentStepPlan(
                    thought = "Conversational reply",
                    reply = "Doing great and ready to help! Where should we go?",
                    actions = listOf(AgentAction.Done("Replied")),
                    finished = true
                )
            }
            p.contains("thank") -> {
                return AgentStepPlan(
                    thought = "Acknowledging thanks",
                    reply = "You're welcome! Anything else?",
                    actions = listOf(AgentAction.Done("Acknowledged")),
                    finished = true
                )
            }
            p.contains("what can you do") || p == "help" -> {
                return AgentStepPlan(
                    thought = "Explaining capabilities",
                    reply = "I can message and call people, set alarms, reminders and events, play and control music, make and edit Excel and PowerPoint files, read notifications, summarise or translate the screen, and open and search any app.",
                    actions = listOf(AgentAction.Done("Explained capabilities")),
                    finished = true
                )
            }
            p.contains("what's on my screen") || p.contains("whats on my screen") || p.contains("read the screen") || p.contains("what is on screen") -> {
                val labels = nodes.map { it.label.trim() }.filter { it.length in 2..40 }.distinct().take(8)
                val summary = if (labels.isEmpty()) {
                    "I don't see readable text here yet. Make sure Accessibility Screen Control is enabled."
                } else {
                    "I see: ${labels.joinToString(", ")}."
                }
                return AgentStepPlan(
                    thought = "Reading visible screen elements",
                    reply = summary,
                    actions = listOf(AgentAction.Done("Read screen")),
                    finished = true
                )
            }
        }

        // Split compound instructions like "go to WhatsApp and search for Mom"
        val clauses = splitCompoundClauses(raw)
        if (clauses.size > 1) {
            val combinedActions = ArrayList<AgentAction>()
            val summaries = ArrayList<String>()
            for ((index, clause) in clauses.withIndex()) {
                // Later clauses run on a screen we cannot see yet, so they get no elements to match against.
                val visible = if (index == 0) nodes else emptyList()
                val sub = (if (index > 0) laterStep(clause, clauses[0], mode) else null)
                    ?: routeSingleClause(clause, visible, screenW, screenH, mode, allowFuzzyNodeFallback = false)
                    ?: (if (index > 0) switchPlan(clause, later = true, mode) else null)
                    ?: return null // one clause not understood: the AI gets the whole command
                sub.actions.filterNot { it is AgentAction.Done }.forEach { combinedActions.add(it) }
                sub.reply?.let { summaries.add(it) }
            }
            if (combinedActions.isNotEmpty()) {
                combinedActions.add(AgentAction.Done("Completed: $raw"))
                // "Open Settings and go to Battery" starts at the front page, not where Settings was left.
                (combinedActions.firstOrNull() as? AgentAction.OpenAppViaCursor)?.let { first ->
                    if (combinedActions.any { it is AgentAction.GoTo }) combinedActions[0] = AgentAction.OpenApp(first.query, fresh = true)
                }
                return AgentStepPlan(
                    thought = "Multi-step local execution (${clauses.size} steps)",
                    reply = summaries.joinToString(" → "),
                    actions = combinedActions,
                    finished = true
                )
            }
        }

        return routeSingleClause(raw, nodes, screenW, screenH, mode, allowFuzzyNodeFallback = true)
    }

    private fun isShort(p: String) = p.split(' ').size <= 6

    private fun routeParsed(raw: String, mode: ExecutionMode): AgentStepPlan? {
        val action = CommandParser.parse(raw) ?: return null
        if (mode == ExecutionMode.GUIDE_ME && (action is DrivesScreen || action is AgentAction.YouTube)) return null // guide, don't act
        return AgentStepPlan(thought = "Direct command", actions = listOf(action), finished = true)
    }

    /** Steps after the first run on a screen that isn't open yet, so they are looked up when their turn comes. */
    private fun laterStep(clause: String, first: String, mode: ExecutionMode): AgentStepPlan? {
        if (mode == ExecutionMode.GUIDE_ME) return null
        fun plan(a: AgentAction) = AgentStepPlan(thought = clause, actions = listOf(a), finished = true)
        val (verb, _, name) = Regex("""^(tap|click|press|select|go\s+(?:in)?to|open|choose|navigate\s+to)\s+(on\s+)?(.+)$""", RegexOption.IGNORE_CASE).find(clause)?.destructured
            ?: return null
        val label = name.trim().replace(Regex("""^(?:the|my)\s+|\s+(?:page|section|menu|tab|settings|option|button)$""", RegexOption.IGNORE_CASE), "")
        // "Open Chrome and open YouTube" means the app; inside Settings the same words name a page.
        val opens = verb.lowercase().let { it == "open" || it.startsWith("go") || it.startsWith("nav") }
        if (opens && !first.contains("settings", true) && hasMatchingApp(label)) return null
        return if (Regex("""\S+\.[a-z]{2,}(/\S*)?""").matches(label)) null else plan(AgentAction.GoTo(label))
    }

    private val switchRx = Regex("""^(?:(?:turn|switch)\s+(on|off)\s+(?:the\s+|my\s+)?(.+)|(?:turn|switch)\s+(?:the\s+|my\s+)?(.+?)\s+(on|off)|(enable|disable)\s+(?:the\s+|my\s+)?(.+))$""", RegexOption.IGNORE_CASE)

    /** "Turn on battery saver": the switch's own settings page, or [later] whatever page is open by then. */
    private fun switchPlan(clause: String, later: Boolean, mode: ExecutionMode): AgentStepPlan? {
        if (mode == ExecutionMode.GUIDE_ME) return null
        val g = switchRx.find(clause.trim(' ', '.', '!'))?.groupValues ?: return null
        val on = (g[1] + g[4]).equals("on", true) || g[5].equals("enable", true)
        val what = (g[2] + g[3] + g[6]).trim().lowercase()
        val known = SWITCHES.firstOrNull { (names, _) -> names.split('|').any { it == what.replace("-", "") } }
        if (known == null && !later) return null
        val actions = ArrayList<AgentAction>()
        if (known != null) actions.add(AgentAction.OpenSettings(known.second))
        actions.add(AgentAction.Toggle(known?.first ?: what, on))
        return AgentStepPlan(thought = "Switch $what", reply = "Turning ${if (on) "on" else "off"} $what.", actions = actions, finished = true)
    }

    fun stripPolitePrefixes(input: String): String {
        var out = input
        val prefixes = listOf(
            Regex("""^(?:hey|hi|ok|okay)\s+sky\s?nomad[,:\s]+""", RegexOption.IGNORE_CASE),
            Regex("""^(?:please\s+|can\s+you\s+|could\s+you\s+|would\s+you\s+|i\s+want\s+you\s+to\s+|just\s+)""", RegexOption.IGNORE_CASE)
        )
        var changed = true
        while (changed) {
            changed = false
            for (rx in prefixes) {
                val next = out.replaceFirst(rx, "").trim()
                if (next != out) {
                    out = next
                    changed = true
                }
            }
        }
        return out
    }

    private fun splitCompoundClauses(raw: String): List<String> {
        val normalized = raw
            // "Open Settings, go to Battery, turn on battery saver"
            .replace(Regex("\\s*,\\s*(?:and\\s+)?(?=(?:$VERBS)\\b)", RegexOption.IGNORE_CASE), " ||| ")
            .replace(Regex(",?\\s+and\\s+then\\s+", RegexOption.IGNORE_CASE), " ||| ")
            .replace(Regex(",?\\s+then\\s+", RegexOption.IGNORE_CASE), " ||| ")
            .replace(Regex("\\s+and\\s+(?=(?:$VERBS)\\b)", RegexOption.IGNORE_CASE), " ||| ")
        return normalized.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun routeSingleClause(
        raw: String,
        nodes: List<ScreenNode>,
        screenW: Int,
        screenH: Int,
        mode: ExecutionMode,
        allowFuzzyNodeFallback: Boolean
    ): AgentStepPlan? {
        val p = raw.lowercase().trim(' ', '.', '!', '?')
        val short = isShort(p)
        routeParsed(raw, mode)?.let { return it }
        switchPlan(raw, later = false, mode)?.let { return it }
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
        if (short && (p == "clear" || p.contains("clear drawing") || p.contains("clear annotation") ||
            p.contains("clear screen") || p.contains("remove circle") || p.contains("remove note"))
        ) {
            return AgentStepPlan(
                thought = "Clearing all on-screen annotations",
                reply = "Cleared annotations.",
                actions = listOf(AgentAction.ClearAnnotations, AgentAction.Done("Cleared annotations")),
                finished = true
            )
        }

        // 2. Demo mouse tour
        if (short && (Regex("\\bdemo\\b").containsMatchIn(p) || p.contains("cursor tour") || p.contains("test mouse") || p.contains("show cursor"))) {
            val cx = screenW * 0.5f
            val cy = screenH * 0.5f
            val r = min(screenW, screenH) * 0.14f
            return AgentStepPlan(
                thought = "Running interactive Skynomad cursor & overlay tour",
                reply = "Watch the cursor glide, circle, point, and scroll.",
                actions = listOf(
                    AgentAction.ClearAnnotations,
                    AgentAction.AnnotateCircle(cx, cy - screenH * 0.10f, r, "Guide circle — tap ✕ to dismiss"),
                    AgentAction.AnnotateArrow(screenW * 0.22f, screenH * 0.26f, cx - r * 0.7f, cy - screenH * 0.12f, "Pointing arrow"),
                    AgentAction.Wait(650L),
                    AgentAction.Swipe(cx, screenH * 0.62f, cx, screenH * 0.36f, "smooth scroll demo"),
                    AgentAction.Done("Demo complete.")
                ),
                finished = true
            )
        }

        // 3. Return to Skynomad or previous app / back navigation
        if (p.contains("back to skynomad") || p.contains("back to skyfall") || p.contains("back to skydive") ||
            p.contains("open skynomad") || p == "return to app" || p == "go back to the app" || p == "take me back to the app"
        ) {
            return AgentStepPlan(
                thought = "Returning to Skynomad or previous app",
                reply = "Taking you back.",
                actions = listOf(AgentAction.OpenAppViaCursor("Skynomad"), AgentAction.Done("Returned")),
                finished = true
            )
        }

        if (short) when {
            p == "go back" || p == "back" || p == "navigate back" || p == "take me back" -> {
                return AgentStepPlan(
                    thought = "Global back navigation",
                    reply = "Going back.",
                    actions = listOf(AgentAction.GlobalNav("back"), AgentAction.Done("Went back")),
                    finished = true
                )
            }
            p == "go home" || p == "home" || p == "home screen" || p == "go to home" -> {
                return AgentStepPlan(
                    thought = "Global home navigation",
                    reply = "Going home.",
                    actions = listOf(AgentAction.GlobalNav("home"), AgentAction.Done("Opened home screen")),
                    finished = true
                )
            }
            p.matches(Regex("(?:(?:open|start|toggle|turn on|enter|exit|close) )?split[ -]screen(?: mode)?")) -> {
                return AgentStepPlan(
                    thought = "Split screen",
                    reply = "Split screen.",
                    actions = listOf(AgentAction.GlobalNav("split_screen"), AgentAction.Done("Toggled split screen")),
                    finished = true
                )
            }
            p.contains("recents") || p.contains("app switcher") || p.contains("recent apps") || p.contains("previous app") -> {
                return AgentStepPlan(
                    thought = "Opening recent apps",
                    reply = "Opening recent apps.",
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
            p.contains("quick settings") || Regex("""\b(?:drop\s?down|control\s+(?:center|centre|panel)|status\s+bar)\b""").containsMatchIn(p) -> {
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
        if (short) when {
            p.contains("scroll down") || p.contains("swipe up") || p == "down" -> {
                return AgentStepPlan(
                    thought = "Scrolling down",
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
                    thought = "Scrolling up",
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

        // 5. Search inside current app or website ("search for X", "search X", "look up X", "find conversation X")
        // "search X in <app>" opens that app first; YouTube and WhatsApp messages were handled above
        val inApp = Regex("""^(?:search\s+for|search|find|look\s+up)\s+(.+)\s+(?:on|in)\s+(?:the\s+)?(.+?)(?:\s+app)?$""", RegexOption.IGNORE_CASE).find(raw)
        if (inApp != null && hasMatchingApp(inApp.groupValues[2])) {
            val (_, what, app) = inApp.groupValues
            return AgentStepPlan(
                thought = "Searching $app for \"$what\"",
                reply = "Searching $app for \"$what\"",
                actions = listOf(AgentAction.OpenAppViaCursor(app), AgentAction.SearchInApp(query = what, submit = true)),
                finished = true
            )
        }
        val searchQuery = extractSearchQuery(raw)
        if (searchQuery != null) {
            return AgentStepPlan(
                thought = "Searching in current app for \"$searchQuery\"",
                reply = "Searching for \"$searchQuery\"",
                actions = listOf(
                    AgentAction.SearchInApp(query = searchQuery, submit = true, openFirstMatch = false),
                    AgentAction.Done("Searched $searchQuery")
                ),
                finished = true
            )
        }

        // 6. Type text directly ("type hello", "write hello", "enter hello")
        val typePayload = extractTypePayload(raw)
        if (typePayload != null) {
            return AgentStepPlan(
                thought = "Typing text into focused field",
                reply = "Typing \"$typePayload\"",
                actions = listOf(
                    AgentAction.TypeText(typePayload, submit = p.contains("and press enter") || p.contains("and submit")),
                    AgentAction.Done("Typed text")
                ),
                finished = true
            )
        }

        // 7. Open URL / website in Chrome ("go to youtube.com", "open google.com")
        val urlMatch = Regex("""(?:go to|open|visit|navigate to)\s+([a-z0-9.-]+\.[a-z]{2,}(?:/\S*)?)""", RegexOption.IGNORE_CASE).find(raw)
        if (urlMatch != null) {
            val url = urlMatch.groupValues[1]
            return AgentStepPlan(
                thought = "Opening $url in browser",
                reply = "Opening $url in Chrome.",
                actions = listOf(
                    AgentAction.OpenAppViaCursor("Chrome"),
                    AgentAction.Wait(500L),
                    AgentAction.SearchInApp(query = url, submit = true, openFirstMatch = false),
                    AgentAction.Done("Opened $url")
                ),
                finished = true
            )
        }

        // 8. System Settings shortcuts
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

        // 9. Open / Go to installed app via cursor ("open YouTube", "go to WhatsApp", "launch Chrome")
        val appTarget = extractOpenAppTarget(raw)
        if (appTarget != null && hasMatchingApp(appTarget)) {
            return AgentStepPlan(
                thought = "Opening $appTarget via cursor",
                reply = "Moving cursor to open $appTarget.",
                actions = listOf(AgentAction.OpenAppViaCursor(appTarget), AgentAction.Done("Opened $appTarget")),
                finished = true
            )
        }

        // 10. Match visible UI elements on screen (both Act and Guide mode!)
        val targetQuery = extractTargetQuery(p) ?: if (allowFuzzyNodeFallback && short) p else null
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

        return null
    }

    private fun extractSearchQuery(raw: String): String? {
        val patterns = listOf(
            Regex("""^(?:search\s+for\s+the\s+conversation\s+|search\s+for\s+conversation\s+|search\s+for\s+|search\s+|find\s+|look\s+up\s+)(.+)$""", RegexOption.IGNORE_CASE)
        )
        for (rx in patterns) {
            val m = rx.find(raw.trim()) ?: continue
            val q = m.groupValues[1]
                .replace(Regex("""\s+(?:on|in)\s+(?:youtube|whatsapp|chrome|google|the\s+app)$""", RegexOption.IGNORE_CASE), "")
                .trim(' ', '.', '!', '?', '"', '\'')
            if (q.isNotBlank()) return q
        }
        return null
    }

    private fun extractTypePayload(raw: String): String? {
        val rx = Regex("""^(?:type|write|enter)\s+(.+)$""", RegexOption.IGNORE_CASE)
        val m = rx.find(raw.trim()) ?: return null
        return m.groupValues[1].trim(' ', '"', '\'').takeIf { it.isNotBlank() }
    }

    private fun extractOpenAppTarget(raw: String): String? {
        val rx = Regex("""^(?:open|launch|start|go\s+to|switch\s+to)\s+(?:the\s+)?(.+?)(?:\s+app)?$""", RegexOption.IGNORE_CASE)
        val m = rx.find(raw.trim()) ?: return null
        return m.groupValues[1].trim(' ', '.', '!', '?', '"', '\'').takeIf { it.isNotBlank() }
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
        // Whole words for short queries, word beginnings for longer ones: "no" must not find "Skynomad".
        fun inLabel(label: String, q: String) = Regex("\\b${Regex.escape(q)}" + if (q.length < 4) "\\b" else "").containsMatchIn(label)
        val tokens = query.split(' ').filter { it.length >= 2 }
        var best: ScreenNode? = null
        var bestScore = 0

        for (n in nodes) {
            val lbl = n.label.lowercase()
            if (lbl.isBlank()) continue
            var score = 0
            if (lbl == query) score += 100
            else if (inLabel(lbl, query)) score += 70
            else {
                // Every word must match: one shared word ("to", "the") used to be enough to tap a random button.
                if (tokens.isNotEmpty() && tokens.all { inLabel(lbl, it) }) score += 30
            }
            if (score > 0 && (n.clickable || n.checkable || n.editable)) score += 15
            if (score > bestScore) {
                bestScore = score
                best = n
            }
        }
        return if (bestScore >= 28) best else null
    }

    fun resolveLaunchIntent(query: String): Intent? {
        val q = query.lowercase().trim()
        if (q == "settings") return Intent(Settings.ACTION_SETTINGS)

        val match = findApp(q) ?: return null
        return context.packageManager.getLaunchIntentForPackage(match.packageName)
    }

    fun resolveAppDisplayName(query: String): String = findApp(query.lowercase().trim())?.label ?: query

    private fun findApp(said: String): Names.App? {
        val apps = Names.apps(context)
        fun squash(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val q = squash(said.removePrefix("the ").removeSuffix(" app").removeSuffix(" application"))
        if (q.isEmpty()) return null
        return apps.firstOrNull { squash(it.label) == q }
            ?: apps.firstOrNull { it.label.lowercase().contains(said) || squash(it.label).startsWith(q) }
            ?: CommandParser.closeApp(apps.map { it.label }, said.removeSuffix(" app"))?.let { name -> apps.first { it.label == name } }
    }

    private fun hasMatchingApp(query: String): Boolean = resolveLaunchIntent(query) != null

    private companion object {
        const val VERBS = "search|find|look|type|write|open|go|tap|click|scroll|swipe|press|take|navigate|close|clear|play|send|reduce|decrease|" +
            "lower|increase|raise|set|turn|switch|mute|dim|message|select|choose|pause|remind|call|tell|create|add|start|enable|disable|text|email|read|translate|summari[sz]e|skip"

        /** Names people use (matched without "-"), which are also the labels looked for on that settings page. */
        val SWITCHES = listOf(
            "wifi|wi fi|internet" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "battery saver|power saving|power saving mode|power saver|low power mode" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
            "location|gps|location services" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "airplane mode|aeroplane mode|flight mode" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
            "dark mode|dark theme" to Settings.ACTION_DISPLAY_SETTINGS,
            "nfc" to Settings.ACTION_NFC_SETTINGS
        )
    }
}

package com.skydive.assistant.agent

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import com.skydive.assistant.data.ActionSpeed
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.AnnotationItem
import com.skydive.assistant.data.AnnotationShape
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import com.skydive.assistant.overlay.OverlayController
import com.skydive.assistant.service.ScreenCaptureManager
import com.skydive.assistant.service.SkydiveAccessibilityService
import com.skydive.assistant.voice.VoiceController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Orchestrates the real-time Skynomad loop:
 * perceive (UI tree + optional vision) -> fast local route or BYOK LLM -> safety review ->
 * smooth AI mouse animation -> human-like typing/searching/app-opening -> repeat or steer mid-task.
 */
class SkydiveAgentEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val sessionManager: SessionManager,
    private val overlayController: OverlayController,
    private val screenCaptureManager: ScreenCaptureManager,
    private val voiceController: VoiceController
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val localRouter = FastLocalRouter(context)
    private val visionClient = VisionAgentClient()

    private var activeJob: Job? = null
    private var safetyGate: CompletableDeferred<Boolean>? = null
    private var pausedTaskGoal: String? = null
    private val stepHistory = ArrayList<String>()

    init {
        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }
    }

    fun submitPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return

        if (clean.equals("stop listening", ignoreCase = true) ||
            clean.equals("end conversation", ignoreCase = true) ||
            clean.equals("goodbye", ignoreCase = true) ||
            clean.equals("bye skynomad", ignoreCase = true)
        ) {
            voiceController.stopConversation()
            finishIdle("Paused voice.")
            return
        }

        activeJob?.cancel()
        safetyGate?.complete(false)
        safetyGate = null
        pausedTaskGoal = null
        stepHistory.clear()

        if (settingsRepository.settings.value.keepLocalTranscript) {
            sessionManager.log("user", clean)
        }
        sessionManager.updateState {
            it.copy(
                activeTask = clean,
                status = AgentStatus.THINKING,
                statusDetail = "Reading screen...",
                latestReply = "",
                pendingSafetyPrompt = null
            )
        }

        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }

        activeJob = scope.launch {
            runLoop(clean)
        }
    }

    fun runScriptedDemo(
        title: String,
        reply: String,
        actions: List<AgentAction>,
        sensitivePrompt: SafetyPrompt? = null
    ) {
        activeJob?.cancel()
        safetyGate?.complete(false)
        safetyGate = null
        sessionManager.log("user", title)
        sessionManager.updateState {
            it.copy(
                activeTask = title,
                status = AgentStatus.ACTING,
                statusDetail = title,
                latestReply = reply,
                pendingSafetyPrompt = null
            )
        }
        activeJob = scope.launch {
            if (sensitivePrompt != null) {
                val approved = awaitSafetyApproval(sensitivePrompt)
                if (!approved) {
                    sessionManager.log("safety", "Cancelled: ${sensitivePrompt.title}")
                    finishIdle("Cancelled before executing.")
                    return@launch
                }
            }
            for (act in actions) {
                executeSingleAction(act, emptyList())
            }
            if (reply.isNotBlank() && settingsRepository.settings.value.speakReplies) {
                voiceController.speak(reply)
            }
            finishIdle(reply.ifBlank { "Demo finished." })
        }
    }

    fun stopCurrentTask(userInitiated: Boolean = false) {
        activeJob?.cancel()
        activeJob = null
        safetyGate?.complete(false)
        safetyGate = null
        pausedTaskGoal = null
        if (userInitiated) {
            voiceController.stopConversation()
            sessionManager.log("agent", "Stopped.")
        }
        finishIdle("Ready")
    }

    fun approveSafetyPrompt() {
        safetyGate?.complete(true)
        safetyGate = null
        sessionManager.updateState { it.copy(pendingSafetyPrompt = null, status = AgentStatus.ACTING) }
    }

    fun cancelSafetyPrompt() {
        safetyGate?.complete(false)
        safetyGate = null
        sessionManager.updateState { it.copy(pendingSafetyPrompt = null) }
    }

    fun resumeAfterTakeover() {
        val goal = pausedTaskGoal ?: return
        pausedTaskGoal = null
        sessionManager.log("agent", "Resuming: $goal")
        activeJob = scope.launch { runLoop(goal) }
    }

    private fun handleUserTakeover() {
        val current = sessionManager.state.value
        if (current.status == AgentStatus.ACTING || current.status == AgentStatus.THINKING) {
            pausedTaskGoal = current.activeTask.ifBlank { null }
            activeJob?.cancel()
            activeJob = null
            sessionManager.log("safety", "Paused — you took control of the screen.")
            sessionManager.updateState {
                it.copy(
                    status = AgentStatus.PAUSED_BY_USER,
                    statusDetail = "Tap Resume or speak a new command"
                )
            }
        }
    }

    private suspend fun runLoop(goal: String) {
        val maxSteps = 8
        for (step in 1..maxSteps) {
            val started = System.currentTimeMillis()
            val settings = settingsRepository.settings.value
            val (w, h) = overlayController.getDisplaySize()
            val a11y = SkydiveAccessibilityService.instance
            val nodes = a11y?.snapshotScreenNodes() ?: emptyList()

            if (step == 1) {
                val localPlan = localRouter.route(goal, nodes, w, h, settings.executionMode)
                if (localPlan != null) {
                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    sessionManager.recordLatency(elapsed)
                    executePlan(localPlan, nodes)
                    if (localPlan.finished) {
                        finishIdle(localPlan.reply ?: "Done.")
                        return
                    }
                    continue
                }
            }

            // If no API key is set and local router didn't match, don't spam a red error popup
            val isLocalUrl = settings.baseUrl.contains("127.0.0.1") ||
                settings.baseUrl.contains("10.0.2.2") ||
                settings.baseUrl.contains("localhost")
            if (settings.apiKey.isBlank() && !isLocalUrl) {
                val hint = "Try: \"Open YouTube and search…\", \"Go to WhatsApp\", or add an API key in Settings."
                sessionManager.log("agent", hint)
                sessionManager.updateState {
                    it.copy(
                        status = AgentStatus.IDLE,
                        statusDetail = "Tap waveform or type",
                        latestReply = hint
                    )
                }
                voiceController.speak(hint)
                delay(3200L)
                if (sessionManager.state.value.latestReply == hint) {
                    sessionManager.updateState { it.copy(latestReply = "") }
                }
                voiceController.resumeConversationIfActive()
                return
            }

            sessionManager.updateState {
                it.copy(
                    status = AgentStatus.THINKING,
                    statusDetail = "Step $step · ${settings.modelName}"
                )
            }
            val screenshot = if (settings.useVisionWhenAvailable) {
                screenCaptureManager.captureJpegBase64()
            } else null

            val planRes = visionClient.planNextStep(
                settings = settings,
                userGoal = goal,
                nodes = nodes,
                screenshotBase64 = screenshot,
                screenW = w,
                screenH = h,
                history = stepHistory
            )

            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            sessionManager.recordLatency(elapsed)

            if (planRes.isFailure) {
                val msg = planRes.exceptionOrNull()?.message ?: "Could not reach AI model."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        status = AgentStatus.ERROR,
                        statusDetail = "Model connection issue",
                        latestReply = msg
                    )
                }
                delay(2800L)
                finishIdle("")
                return
            }

            val plan = planRes.getOrThrow()
            executePlan(plan, nodes)
            if (plan.finished || plan.actions.isEmpty()) {
                finishIdle(plan.reply ?: "Done.")
                return
            }

            delay(settings.actionSpeed.postActionDelayMs)
        }
        finishIdle("Reached max step limit for safety.")
    }

    private suspend fun executePlan(plan: com.skydive.assistant.data.AgentStepPlan, nodes: List<ScreenNode>) {
        val settings = settingsRepository.settings.value
        if (!plan.reply.isNullOrBlank()) {
            sessionManager.updateState { it.copy(latestReply = plan.reply) }
            sessionManager.log("agent", plan.reply)
            if (settings.speakReplies) voiceController.speak(plan.reply)
        }

        if (plan.isSensitive && settings.confirmSensitive) {
            val prompt = SafetyPrompt(
                id = UUID.randomUUID().toString(),
                title = "Review sensitive step",
                reason = plan.sensitiveReason.ifBlank { "Skynomad wants to confirm before acting." },
                actionSummary = plan.thought.ifBlank { "Proceed with next step?" }
            )
            if (!awaitSafetyApproval(prompt)) {
                sessionManager.log("safety", "Action cancelled by user.")
                return
            }
        }

        for (action in plan.actions) {
            if (settings.confirmSensitive && !plan.isSensitive) {
                val check = SafetyGuard.inspect(action, nodes)
                if (check.needsReview) {
                    val ok = awaitSafetyApproval(
                        SafetyPrompt(
                            id = UUID.randomUUID().toString(),
                            title = check.title,
                            reason = check.reason,
                            actionSummary = check.summary
                        )
                    )
                    if (!ok) {
                        sessionManager.log("safety", "Cancelled: ${check.summary}")
                        return
                    }
                }
            }
            executeSingleAction(action, nodes)
        }
    }

    private suspend fun executeSingleAction(action: AgentAction, nodes: List<ScreenNode>) {
        val speed = settingsRepository.settings.value.actionSpeed
        val a11y = SkydiveAccessibilityService.instance
        val accent = settingsRepository.settings.value.cursorColor

        when (action) {
            is AgentAction.Tap -> {
                sessionManager.updateState {
                    it.copy(status = AgentStatus.ACTING, statusDetail = action.label.ifBlank { "Tapping" })
                }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, action.label.ifBlank { "Tap" })
                delay(speed.preClickPauseMs)
                overlayController.pulseClick(action.x, action.y, longPress = false)
                val ok = a11y?.performTap(action.x, action.y) ?: false
                val logMsg = if (ok) "Tapped ${action.label.ifBlank { "(${action.x.toInt()},${action.y.toInt()})" }}"
                else "Moved cursor to ${action.label.ifBlank { "(${action.x.toInt()},${action.y.toInt()})" }}"
                stepHistory.add(logMsg)
                sessionManager.log("action", logMsg)
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.LongPress -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Long press") }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Hold")
                overlayController.pulseClick(action.x, action.y, longPress = true)
                a11y?.performTap(action.x, action.y, durationMs = 620L)
                stepHistory.add("Long pressed ${action.label}")
                sessionManager.log("action", "Long pressed ${action.label}")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.Swipe -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Scrolling ${action.label}") }
                moveCursorAwait(action.x1, action.y1, speed.moveDurationMs, "Swipe")
                overlayController.drawSwipeTrace(action.x1, action.y1, action.x2, action.y2)
                a11y?.performSwipe(action.x1, action.y1, action.x2, action.y2, speed.swipeDurationMs)
                moveCursorAwait(action.x2, action.y2, speed.swipeDurationMs, "Swipe")
                stepHistory.add("Swiped ${action.label}")
                sessionManager.log("action", "Swiped ${action.label}")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.TypeText -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Typing") }
                if (action.x >= 0f && action.y >= 0f) {
                    moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Type")
                    overlayController.pulseClick(action.x, action.y)
                    a11y?.performTap(action.x, action.y)
                    delay(240L)
                }
                val ok = typeHumanLike(a11y, action.text, action.x, action.y, action.submit, speed)
                stepHistory.add("Typed \"${action.text.take(28)}\"")
                sessionManager.log("action", if (ok) "Typed \"${action.text}\"" else "Focus an input field & enable Accessibility to type")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.GlobalNav -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = action.kind) }
                a11y?.performGlobal(action.kind)
                stepHistory.add("Navigated: ${action.kind}")
                sessionManager.log("action", "Global action: ${action.kind}")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.OpenApp -> {
                val intent = localRouter.resolveLaunchIntent(action.query)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                    stepHistory.add("Opened app ${action.query}")
                    sessionManager.log("action", "Opened ${action.query}")
                } else {
                    sessionManager.log("agent", "Could not find installed app: ${action.query}")
                }
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs + 300L)
            }

            is AgentAction.OpenAppViaCursor -> {
                executeOpenAppViaCursor(action.query, speed)
            }

            is AgentAction.SearchInApp -> {
                executeSearchInApp(action.query, action.submit, speed)
            }

            is AgentAction.TapLabel -> {
                val freshNodes = a11y?.snapshotScreenNodes() ?: nodes
                val match = freshNodes.firstOrNull { it.label.contains(action.query, ignoreCase = true) }
                if (match != null) {
                    executeSingleAction(AgentAction.Tap(match.centerX, match.centerY, match.label), freshNodes)
                }
            }

            is AgentAction.OpenSettings -> {
                val intent = Intent(action.section).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
                stepHistory.add("Opened settings")
                sessionManager.log("action", "Opened system settings")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.AnnotateCircle -> {
                sessionManager.updateState { it.copy(status = AgentStatus.GUIDING, statusDetail = "Highlighting") }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Guide")
                sessionManager.addAnnotation(
                    AnnotationItem(
                        id = UUID.randomUUID().toString(),
                        shape = AnnotationShape.Circle(action.x, action.y, action.radius),
                        note = action.note,
                        accentColor = Color.parseColor("#22D3EE"),
                        anchorX = action.x - action.radius * 0.6f,
                        anchorY = action.y + action.radius + 14f
                    )
                )
                sessionManager.incrementStep()
            }

            is AgentAction.AnnotateBox -> {
                sessionManager.updateState { it.copy(status = AgentStatus.GUIDING, statusDetail = "Outlining") }
                val rect = Rect(action.left.toInt(), action.top.toInt(), action.right.toInt(), action.bottom.toInt())
                moveCursorAwait(rect.exactCenterX(), rect.exactCenterY(), speed.moveDurationMs, "Highlight")
                sessionManager.addAnnotation(
                    AnnotationItem(
                        id = UUID.randomUUID().toString(),
                        shape = AnnotationShape.Box(rect),
                        note = action.note,
                        accentColor = accent,
                        anchorX = action.left,
                        anchorY = action.bottom + 14f
                    )
                )
                sessionManager.incrementStep()
            }

            is AgentAction.AnnotateArrow -> {
                sessionManager.updateState { it.copy(status = AgentStatus.GUIDING, statusDetail = "Pointing") }
                moveCursorAwait(action.x2, action.y2, speed.moveDurationMs, "Look here")
                sessionManager.addAnnotation(
                    AnnotationItem(
                        id = UUID.randomUUID().toString(),
                        shape = AnnotationShape.Arrow(action.x1, action.y1, action.x2, action.y2),
                        note = action.note,
                        accentColor = Color.parseColor("#38BDF8"),
                        anchorX = action.x1,
                        anchorY = action.y1 - 68f
                    )
                )
                sessionManager.incrementStep()
            }

            is AgentAction.AnnotateNote -> {
                sessionManager.updateState { it.copy(status = AgentStatus.GUIDING, statusDetail = "Annotating") }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Note")
                sessionManager.addAnnotation(
                    AnnotationItem(
                        id = UUID.randomUUID().toString(),
                        shape = AnnotationShape.Circle(action.x, action.y, 16f),
                        note = action.note,
                        accentColor = accent,
                        anchorX = action.x + 18f,
                        anchorY = action.y - 24f
                    )
                )
                sessionManager.incrementStep()
            }

            is AgentAction.ClearAnnotations -> {
                sessionManager.clearAnnotations()
                stepHistory.add("Cleared annotations")
            }

            is AgentAction.Speak -> {
                sessionManager.updateState { it.copy(latestReply = action.message) }
                voiceController.speak(action.message)
            }

            is AgentAction.Wait -> delay(action.ms.coerceIn(50L, 4000L))

            is AgentAction.Done -> {
                stepHistory.add("Done: ${action.summary}")
            }
        }
    }

    /**
     * Opens an app naturally through the AI cursor:
     * 1) Checks current screen for the app icon; if not visible, presses Home to show launcher.
     * 2) If icon is on Home screen, glides the cursor onto it, pulses click, and taps it.
     * 3) Otherwise swipes up into the App Drawer, checks again, and falls back seamlessly to launching.
     */
    private suspend fun executeOpenAppViaCursor(query: String, speed: ActionSpeed) {
        val a11y = SkydiveAccessibilityService.instance
        val displayName = localRouter.resolveAppDisplayName(query)
        val (w, h) = overlayController.getDisplaySize()

        sessionManager.updateState {
            it.copy(status = AgentStatus.ACTING, statusDetail = "Opening $displayName")
        }

        if (a11y != null) {
            var currentNodes = a11y.snapshotScreenNodes()
            var iconNode = findAppIconNode(currentNodes, displayName, query)

            if (iconNode == null) {
                // Move cursor toward bottom home area & go Home so launcher icons appear
                moveCursorAwait(w * 0.5f, h * 0.92f, speed.moveDurationMs, "Home")
                a11y.performGlobal("home")
                delay(550L)
                currentNodes = a11y.snapshotScreenNodes()
                iconNode = findAppIconNode(currentNodes, displayName, query)
            }

            if (iconNode == null) {
                // Swipe up smoothly to open App Drawer
                val sx = w * 0.5f
                moveCursorAwait(sx, h * 0.78f, speed.moveDurationMs / 2, "Apps")
                overlayController.drawSwipeTrace(sx, h * 0.78f, sx, h * 0.25f)
                a11y.performSwipe(sx, h * 0.78f, sx, h * 0.25f, speed.swipeDurationMs)
                delay(520L)
                currentNodes = a11y.snapshotScreenNodes()
                iconNode = findAppIconNode(currentNodes, displayName, query)
            }

            if (iconNode != null) {
                moveCursorAwait(iconNode.centerX, iconNode.centerY, speed.moveDurationMs, displayName)
                delay(speed.preClickPauseMs)
                overlayController.pulseClick(iconNode.centerX, iconNode.centerY)
                a11y.performTap(iconNode.centerX, iconNode.centerY)
                stepHistory.add("Tapped $displayName icon")
                sessionManager.log("action", "Opened $displayName via cursor")
                sessionManager.incrementStep()
                delay(850L)
                return
            }
        }

        // Seamless fallback: animate cursor to center launch point and open intent
        moveCursorAwait(w * 0.5f, h * 0.5f, speed.moveDurationMs, displayName)
        overlayController.pulseClick(w * 0.5f, h * 0.5f)
        val intent = localRouter.resolveLaunchIntent(query)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            stepHistory.add("Opened $displayName")
            sessionManager.log("action", "Opened $displayName")
        } else {
            sessionManager.log("agent", "App \"$query\" not found on device.")
        }
        sessionManager.incrementStep()
        delay(900L)
    }

    /**
     * Searches inside the currently open app (WhatsApp, YouTube, Chrome, Settings, websites)
     * by moving the cursor to the search icon/box, tapping it, typing progressively like a human,
     * and submitting.
     */
    private suspend fun executeSearchInApp(query: String, submit: Boolean, speed: ActionSpeed) {
        val a11y = SkydiveAccessibilityService.instance
        if (a11y == null) {
            sessionManager.log("agent", "Enable Accessibility Screen Control to search inside apps.")
            return
        }

        sessionManager.updateState {
            it.copy(status = AgentStatus.ACTING, statusDetail = "Searching \"$query\"")
        }

        var nodes = a11y.snapshotScreenNodes()
        var inputNode = findEditableOrSearchInput(nodes)

        if (inputNode == null) {
            val searchBtn = findSearchTriggerNode(nodes)
            if (searchBtn != null) {
                moveCursorAwait(searchBtn.centerX, searchBtn.centerY, speed.moveDurationMs, "Search")
                delay(speed.preClickPauseMs)
                overlayController.pulseClick(searchBtn.centerX, searchBtn.centerY)
                a11y.performTap(searchBtn.centerX, searchBtn.centerY)
                delay(650L)
                nodes = a11y.snapshotScreenNodes()
                inputNode = findEditableOrSearchInput(nodes)
            }
        }

        if (inputNode != null) {
            moveCursorAwait(inputNode.centerX, inputNode.centerY, speed.moveDurationMs, "Type")
            delay(speed.preClickPauseMs)
            overlayController.pulseClick(inputNode.centerX, inputNode.centerY)
            a11y.performTap(inputNode.centerX, inputNode.centerY)
            delay(280L)
            typeHumanLike(a11y, query, inputNode.centerX, inputNode.centerY, submit, speed)
            stepHistory.add("Searched \"$query\"")
            sessionManager.log("action", "Typed & searched \"$query\"")
        } else {
            // Last resort: try typing into currently focused node
            val ok = typeHumanLike(a11y, query, -1f, -1f, submit, speed)
            sessionManager.log(
                "action",
                if (ok) "Typed \"$query\"" else "Couldn't find a search box on this screen."
            )
        }
        sessionManager.incrementStep()
        delay(speed.postActionDelayMs)
    }

    private suspend fun typeHumanLike(
        a11y: SkydiveAccessibilityService?,
        text: String,
        x: Float,
        y: Float,
        submit: Boolean,
        speed: ActionSpeed
    ): Boolean {
        if (a11y == null) return false
        val stepSize = when (speed) {
            ActionSpeed.DELIBERATE -> 2
            ActionSpeed.BALANCED -> 4
            ActionSpeed.FAST -> 8
        }
        val charDelay = when (speed) {
            ActionSpeed.DELIBERATE -> 65L
            ActionSpeed.BALANCED -> 38L
            ActionSpeed.FAST -> 18L
        }

        var idx = stepSize
        while (idx < text.length) {
            val chunk = text.substring(0, idx)
            if (!a11y.typeTextIntoFocused(chunk, x, y, submit = false)) break
            delay(charDelay)
            idx += stepSize
        }
        return a11y.typeTextIntoFocused(text, x, y, submit = submit)
    }

    private fun findAppIconNode(nodes: List<ScreenNode>, displayName: String, rawQuery: String): ScreenNode? {
        val d = displayName.lowercase()
        val q = rawQuery.lowercase()
        return nodes.firstOrNull {
            val lbl = it.label.lowercase()
            lbl.isNotBlank() && (lbl == d || lbl == q || lbl.contains(d) || lbl.contains(q))
        }
    }

    private fun findEditableOrSearchInput(nodes: List<ScreenNode>): ScreenNode? {
        return nodes.firstOrNull { it.editable }
            ?: nodes.firstOrNull {
                val id = it.viewId.lowercase()
                val lbl = it.label.lowercase()
                id.contains("url_bar") || id.contains("search_src_text") ||
                    id.contains("search_box") || id.contains("omnibox") ||
                    lbl.contains("search or type") || lbl.contains("ask meta ai or search")
            }
    }

    private fun findSearchTriggerNode(nodes: List<ScreenNode>): ScreenNode? {
        return nodes.firstOrNull {
            val lbl = it.label.lowercase()
            val id = it.viewId.lowercase()
            (it.clickable || id.contains("search")) &&
                (lbl.contains("search") || id.contains("search") || id.contains("menu_item_search") || lbl.contains("find"))
        }
    }

    private suspend fun moveCursorAwait(x: Float, y: Float, durationMs: Long, label: String) {
        suspendCancellableCoroutine { cont ->
            overlayController.moveCursor(x, y, durationMs, label) {
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }

    private suspend fun awaitSafetyApproval(prompt: SafetyPrompt): Boolean {
        val gate = CompletableDeferred<Boolean>()
        safetyGate = gate
        sessionManager.updateState {
            it.copy(
                status = AgentStatus.CONFIRMING,
                statusDetail = prompt.title,
                pendingSafetyPrompt = prompt
            )
        }
        overlayController.setCursorBadge("Review")
        sessionManager.log("safety", "Paused for review: ${prompt.actionSummary}")
        return gate.await()
    }

    private fun finishIdle(summary: String) {
        val keepReply = summary.isNotBlank() && summary != "Ready"
        sessionManager.updateState {
            it.copy(
                status = AgentStatus.IDLE,
                statusDetail = if (voiceController.isConversationActive()) "Listening…" else "Tap waveform or type",
                latestReply = if (keepReply) summary else "",
                pendingSafetyPrompt = null
            )
        }
        overlayController.setCursorBadge("")
        voiceController.resumeConversationIfActive()
    }
}

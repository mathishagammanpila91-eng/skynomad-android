package com.skydive.assistant.agent

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.AnnotationItem
import com.skydive.assistant.data.AnnotationShape
import com.skydive.assistant.data.ExecutionMode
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
 * Orchestrates the real-time Skydive loop:
 * perceive (UI tree + optional vision) -> fast local route or LLM -> safety review ->
 * smooth AI mouse animation -> execute gesture/annotation -> repeat or steer mid-task.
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
        // Wire user takeover detection from Accessibility Service if already connected
        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }
    }

    fun submitPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return

        // Mid-task steering: cancel prior step loop and pivot immediately to the new instruction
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
                statusDetail = "Analyzing screen...",
                latestReply = "",
                pendingSafetyPrompt = null
            )
        }

        // Keep takeover hook attached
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

            // Step 1: Try instant zero-latency local router on step 1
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

            // Step 2: Vision/LLM planner (BYOK)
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
                        statusDetail = "Check API key or try a local command",
                        latestReply = msg
                    )
                }
                delay(2600L)
                finishIdle(msg)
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
                reason = plan.sensitiveReason.ifBlank { "Skydive wants to confirm before acting." },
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
                else "Moved cursor to ${action.label.ifBlank { "(${action.x.toInt()},${action.y.toInt()})" }} (enable Accessibility to tap)"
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
                val ok = a11y?.typeTextIntoFocused(action.text, action.x, action.y) ?: false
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
                delay(speed.postActionDelayMs + 250L)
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
                statusDetail = "Tap mic or type to steer your phone",
                latestReply = if (keepReply) summary else "",
                pendingSafetyPrompt = null
            )
        }
        overlayController.setCursorBadge("")
    }
}

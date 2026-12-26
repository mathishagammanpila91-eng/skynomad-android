package com.skydive.assistant.agent

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import com.skydive.assistant.data.ActionSpeed
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.AgentStepPlan
import com.skydive.assistant.data.AnnotationItem
import com.skydive.assistant.data.AnnotationShape
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import com.skydive.assistant.data.SkydiveSettings
import com.skydive.assistant.overlay.OverlayController
import com.skydive.assistant.service.DeviceControls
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
    private var questionGate: CompletableDeferred<String>? = null
    private var pausedTaskGoal: String? = null
    private val deviceControls = DeviceControls(context)
    private val outcomes = ArrayList<String>()
    private var waitedForUserMs = 0L
    private val stepHistory = ArrayList<String>()

    init {
        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }
    }

    /** Ends the current plan with a message for the user. [tryAi] = the AI may still find another way. */
    private class StepFailed(message: String, val tryAi: Boolean = true) : Exception(message)

    fun submitPrompt(prompt: String, fromVoice: Boolean = false) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        handlePrompt(clean, fromVoice)
        // The mic stays on during tasks, so "stop" and corrections are always heard.
        voiceController.resumeConversationIfActive()
    }

    private fun handlePrompt(clean: String, fromVoice: Boolean) {
        if (clean.equals("stop listening", ignoreCase = true) ||
            clean.equals("end conversation", ignoreCase = true) ||
            clean.equals("goodbye", ignoreCase = true) ||
            clean.equals("bye skynomad", ignoreCase = true)
        ) {
            stopCurrentTask()
            voiceController.stopConversation()
            finishIdle("Paused voice.")
            return
        }

        if (safetyGate != null) {
            when (CommandParser.yesNo(clean)) {
                true -> return approveSafetyPrompt()
                false -> return cancelSafetyPrompt()
                null -> if (fromVoice) {
                    sessionManager.updateState { it.copy(statusDetail = "Say yes or no") }
                    return
                }
            }
        }
        if (CommandParser.isStop(clean)) {
            stopCurrentTask()
            sessionManager.log("agent", "Stopped.")
            voiceController.speak("Stopped.")
            return
        }
        questionGate?.let {
            sessionManager.log("user", clean)
            it.complete(clean)
            return
        }

        val status = sessionManager.state.value.status
        val busy = activeJob?.isActive == true &&
            (status == AgentStatus.ACTING || status == AgentStatus.THINKING || status == AgentStatus.GUIDING)
        val interrupted = if (busy) sessionManager.state.value.activeTask else pausedTaskGoal
        if (!interrupted.isNullOrBlank()) {
            if (!busy && CommandParser.isResume(clean)) return resumeAfterTakeover()
            if (CommandParser.isCorrection(clean)) {
                sessionManager.log("user", clean)
                return startTask("$interrupted\nThe user then said: $clean", keepHistory = true)
            }
            if (busy && fromVoice && !CommandParser.looksLikeCommand(clean)) {
                // Background talk must not throw away a running task.
                sessionManager.log("agent", "Heard \"$clean\" while working. Say \"stop\" or start with \"actually\" to change the task.")
                return
            }
        }

        // A late "yes" or "no" with nothing waiting for it is not a task.
        if (fromVoice && CommandParser.yesNo(clean) != null && clean.split(' ').size <= 2) return

        if (settingsRepository.settings.value.keepLocalTranscript) {
            sessionManager.log("user", clean)
        }
        startTask(clean, keepHistory = false)
    }

    /** [keepHistory] = continuing an earlier goal: goes to the AI, which can see what was already done. */
    private fun startTask(goal: String, keepHistory: Boolean) {
        activeJob?.cancel()
        safetyGate?.complete(false)
        safetyGate = null
        questionGate = null
        pausedTaskGoal = null
        if (!keepHistory) stepHistory.clear()
        sessionManager.updateState {
            it.copy(
                activeTask = goal,
                status = AgentStatus.THINKING,
                statusDetail = "Reading screen...",
                latestReply = "",
                pendingSafetyPrompt = null
            )
        }

        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }

        activeJob = scope.launch {
            runLoop(goal, skipLocal = keepHistory)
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
            try {
                for (act in actions) executeSingleAction(act, emptyList())
            } catch (e: StepFailed) {
                return@launch finishTask(e.message.orEmpty())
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
        questionGate = null
        pausedTaskGoal = null
        if (userInitiated) {
            voiceController.stopConversation()
            sessionManager.log("agent", "Stopped.")
        }
        finishIdle("Ready")
    }

    fun approveSafetyPrompt() = answerSafetyPrompt(true)

    fun cancelSafetyPrompt() = answerSafetyPrompt(false)

    private fun answerSafetyPrompt(approved: Boolean) {
        val gate = safetyGate ?: return
        // Order matters: completing the gate can run the rest of the task right here.
        safetyGate = null
        sessionManager.updateState {
            it.copy(pendingSafetyPrompt = null, status = if (approved) AgentStatus.ACTING else it.status)
        }
        gate.complete(approved)
    }

    fun resumeAfterTakeover() {
        val goal = pausedTaskGoal ?: return
        sessionManager.log("agent", "Resuming: $goal")
        // With nothing done yet, restart normally; otherwise let the AI continue from the current screen.
        startTask(goal, keepHistory = stepHistory.isNotEmpty() && settingsRepository.settings.value.aiReady)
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
                    statusDetail = "Tap Resume, or say \"continue\""
                )
            }
            voiceController.resumeConversationIfActive()
        }
    }

    private suspend fun runLoop(goal: String, skipLocal: Boolean = false) {
        outcomes.clear()
        waitedForUserMs = 0L
        val settings = settingsRepository.settings.value

        if (!skipLocal) {
            val started = System.currentTimeMillis()
            val (w, h) = overlayController.getDisplaySize()
            val nodes = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: emptyList()
            val localPlan = localRouter.route(goal, nodes, w, h, settings.executionMode)
            if (localPlan != null) {
                sessionManager.recordLatency((System.currentTimeMillis() - started).coerceAtLeast(1L))
                try {
                    if (!executePlan(localPlan, nodes, speakReply = true)) return finishTask("Cancelled.")
                    // The plan's reply was already spoken; results such as "Brightness is now 40 percent" were not.
                    return if (outcomes.isNotEmpty()) finishTask(outcomes.joinToString(" "))
                    else finishIdle(localPlan.reply.orEmpty().ifBlank { "Done." })
                } catch (e: StepFailed) {
                    val msg = e.message.orEmpty()
                    if (!e.tryAi || !settings.aiReady) return finishTask(msg)
                    stepHistory.add("FAILED: $msg")
                }
            }
        }

        if (!settings.aiReady) {
            val hint = "I can't do all of that without the AI. Add an API key in Skynomad's settings."
            sessionManager.updateState { it.copy(status = AgentStatus.IDLE) }
            return finishTask(hint)
        }
        if (SkydiveAccessibilityService.instance == null && settings.executionMode != ExecutionMode.GUIDE_ME) {
            return finishTask("Turn on Accessibility Screen Control for Skynomad so I can use the screen.")
        }

        val startedAt = System.currentTimeMillis()
        val stuck = StuckDetector()
        var idleTurns = 0
        for (step in 1..MAX_STEPS) {
            if (System.currentTimeMillis() - startedAt - waitedForUserMs > MAX_TASK_MS) {
                return finishTask("I ran out of time before finishing. Say \"continue\" to keep going.", unfinished = goal)
            }
            val a11y = SkydiveAccessibilityService.instance
            val (w, h) = overlayController.getDisplaySize()
            val nodes = a11y?.snapshotScreenNodes() ?: emptyList()
            sessionManager.updateState {
                it.copy(status = AgentStatus.THINKING, statusDetail = "Step $step · ${settings.modelName}")
            }

            val planRes = planWithRetry(settings, goal, nodes, w, h, a11y?.getActivePackageName().orEmpty())
            val plan = planRes.getOrElse {
                val msg = it.message.orEmpty()
                sessionManager.log("agent", msg)
                return finishTask(
                    when {
                        msg.startsWith("HTTP 401") || msg.startsWith("HTTP 403") -> "The AI service rejected the API key. Check it in Skynomad's settings."
                        msg.startsWith("HTTP 429") -> "The AI service says the limit is reached. Try again later."
                        msg.startsWith("HTTP") -> "The AI service returned an error: ${msg.take(120)}"
                        else -> "I couldn't reach the AI. Check the connection and say \"continue\"."
                    },
                    unfinished = goal
                )
            }

            val before = screenSignature(nodes)
            val repeats = stuck.repeats(before, plan.actions)
            if (repeats >= 3) return finishTask("I'm stuck: the same step keeps having no effect.", unfinished = goal)

            val real = plan.actions.filterNot { it is AgentAction.Done }
            try {
                // Speaking mutes the mic, so only the first and last messages are spoken.
                val approved = executePlan(plan, nodes, speakReply = step == 1 || plan.finished)
                if (!approved) return finishTask("Cancelled.")
            } catch (e: StepFailed) {
                if (!e.tryAi) return finishTask(e.message.orEmpty())
                stepHistory.add("FAILED: ${e.message}")
                continue
            }
            if (plan.finished) return finishIdle(plan.reply ?: "Done.")
            if (real.isEmpty()) {
                if (++idleTurns >= 2) return finishIdle(plan.reply ?: "I couldn't work out the next step.")
                stepHistory.add("No action was given. Give the next action, or set finished to true.")
                continue
            }
            idleTurns = 0

            val changed = waitForSettledScreen() != before
            stepHistory.add(if (changed) "-> the screen changed" else "-> the screen did NOT change")
            if (repeats > 0) stepHistory.add("This was already tried on the same screen. Try a different way.")
        }
        finishTask("I stopped after $MAX_STEPS steps without finishing. Say \"continue\" to keep going.", unfinished = goal)
    }

    private suspend fun planWithRetry(
        settings: SkydiveSettings, goal: String, nodes: List<ScreenNode>, w: Int, h: Int, app: String
    ): Result<AgentStepPlan> {
        var attempt = 0
        while (true) {
            val started = System.currentTimeMillis()
            val screenshot = if (settings.useVisionWhenAvailable) screenCaptureManager.captureJpegBase64() else null
            val res = visionClient.planNextStep(settings, goal, nodes, screenshot, w, h, stepHistory, app)
            if (res.isSuccess) {
                sessionManager.recordLatency((System.currentTimeMillis() - started).coerceAtLeast(1L))
                return res
            }
            if (++attempt >= 4 || !CommandParser.isRetryable(res.exceptionOrNull()?.message)) return res
            sessionManager.updateState { it.copy(statusDetail = "AI not responding · retry $attempt") }
            delay(1_000L shl (attempt - 1))
        }
    }

    private fun screenSignature(nodes: List<ScreenNode>): Int =
        nodes.map { listOf(it.label, it.viewId, it.checked, it.bounds.flattenToString()) }.hashCode()

    /** Waits until two looks in a row are the same (or 2.5 s pass), then returns that screen's signature. */
    private suspend fun waitForSettledScreen(): Int {
        val a11y = SkydiveAccessibilityService.instance ?: return 0
        var last = screenSignature(a11y.snapshotScreenNodes())
        repeat(10) {
            delay(250L)
            val now = screenSignature(a11y.snapshotScreenNodes())
            if (now == last) return now
            last = now
        }
        return last
    }

    private suspend fun <T : Any> waitFor(timeoutMs: Long, find: (List<ScreenNode>) -> T?): T? {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            SkydiveAccessibilityService.instance?.let { a11y -> find(a11y.snapshotScreenNodes())?.let { return it } }
            if (System.currentTimeMillis() > until) return null
            delay(200L)
        }
    }

    /** Says the result out loud and ends the task. [unfinished] keeps the goal so "continue" works. */
    private fun finishTask(message: String, unfinished: String? = null) {
        pausedTaskGoal = unfinished
        sessionManager.log("agent", message)
        finishIdle(message)
        voiceController.speak(message)
    }

    /** Returns false when the user rejected a step: the caller must stop the task. */
    private suspend fun executePlan(plan: AgentStepPlan, nodes: List<ScreenNode>, speakReply: Boolean): Boolean {
        val settings = settingsRepository.settings.value
        if (!plan.reply.isNullOrBlank()) {
            sessionManager.updateState { it.copy(latestReply = plan.reply) }
            sessionManager.log("agent", plan.reply)
            if (speakReply && plan.actions.none { it is AgentAction.Ask }) voiceController.speak(plan.reply)
        }

        // SendMessage asks for itself, with the contact name it really found.
        val flagged = plan.isSensitive && settings.confirmSensitive && plan.actions.any { it !is AgentAction.SendMessage && it !is AgentAction.Done }
        if (flagged) {
            val steps = plan.actions.filterNot { it is AgentAction.Done || it is AgentAction.Wait }
                .joinToString(", then ") { SafetyGuard.summarize(it, nodes) }
            val prompt = SafetyPrompt(
                id = UUID.randomUUID().toString(),
                title = "Review sensitive step",
                reason = plan.sensitiveReason.ifBlank { "Skynomad wants to confirm before acting." },
                actionSummary = steps
            )
            if (!awaitSafetyApproval(prompt)) return false
            ensureSameTargets(plan.actions, nodes)
        }

        for (action in plan.actions) {
            if (settings.confirmSensitive && !flagged) {
                // Earlier actions of this plan may have changed the screen: judge what is there now.
                val current = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: nodes
                val check = SafetyGuard.inspect(action, current)
                if (check.needsReview) {
                    val ok = awaitSafetyApproval(
                        SafetyPrompt(
                            id = UUID.randomUUID().toString(),
                            title = check.title,
                            reason = check.reason,
                            actionSummary = check.summary
                        )
                    )
                    if (!ok) return false
                    ensureSameTargets(listOf(action), current)
                }
            }
            if (!executeSingleAction(action, nodes)) return false
        }
        return true
    }

    /** The user may have moved to another screen while deciding; an approval only covers what was shown. */
    private fun ensureSameTargets(actions: List<AgentAction>, approvedOn: List<ScreenNode>) {
        val now = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: return
        val firstTap = actions.firstOrNull { it is AgentAction.Tap || it is AgentAction.LongPress } ?: return
        val (x, y) = when (firstTap) {
            is AgentAction.Tap -> firstTap.x to firstTap.y
            is AgentAction.LongPress -> firstTap.x to firstTap.y
            else -> return
        }
        if (SafetyGuard.labelAt(now, x, y) != SafetyGuard.labelAt(approvedOn, x, y)) {
            throw StepFailed("The screen changed while waiting for approval, so I didn't tap.")
        }
    }

    /** Returns false when the user rejected the action. Throws [StepFailed] when it did not work. */
    private suspend fun executeSingleAction(action: AgentAction, nodes: List<ScreenNode>): Boolean {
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
                else "FAILED to tap ${action.label.ifBlank { "(${action.x.toInt()},${action.y.toInt()})" }}"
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
                if (!ok) throw StepFailed("I couldn't type: no text field is selected.")
                stepHistory.add("Typed \"${action.text.take(80)}\"")
                sessionManager.log("action", "Typed \"${action.text}\"")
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
                    throw StepFailed("I couldn't find an app called ${action.query}.")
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
                val match = waitFor(3_000L) { fresh ->
                    fresh.firstOrNull { it.label.equals(action.query, ignoreCase = true) }
                        ?: fresh.firstOrNull { it.label.contains(action.query, ignoreCase = true) }
                } ?: throw StepFailed("I couldn't find \"${action.query}\" on the screen.")
                return executeSingleAction(AgentAction.Tap(match.centerX, match.centerY, match.label), nodes)
            }

            is AgentAction.SetLevel -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = action.target.label) }
                val outcome = deviceControls.apply(action.target, action.change)
                outcome.openSettings?.let {
                    runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                if (!outcome.ok) throw StepFailed(outcome.message, tryAi = false)
                outcomes.add(outcome.message)
                stepHistory.add(outcome.message)
                sessionManager.log("action", outcome.message)
                sessionManager.incrementStep()
            }

            is AgentAction.SendMessage -> return sendWhatsApp(action.contact, action.text, speed)

            is AgentAction.YouTube -> openYouTube(action.query, action.play, speed)

            is AgentAction.Ask -> stepHistory.add("Asked \"${action.question}\". The user answered: \"${askUser(action.question)}\"")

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
        return true
    }

    private suspend fun tapNode(node: ScreenNode, label: String, speed: ActionSpeed) {
        moveCursorAwait(node.centerX, node.centerY, speed.moveDurationMs, label)
        delay(speed.preClickPauseMs)
        overlayController.pulseClick(node.centerX, node.centerY)
        SkydiveAccessibilityService.instance?.performTap(node.centerX, node.centerY)
    }

    /**
     * Taps [target] until [result] shows up. An opening animation can move the target away from the first tap.
     * Only for taps that are harmless to repeat: never use it for Send.
     */
    private suspend fun tapUntil(
        label: String, speed: ActionSpeed,
        target: (List<ScreenNode>) -> ScreenNode?, result: (List<ScreenNode>) -> ScreenNode?
    ): ScreenNode? {
        repeat(3) {
            val node = waitFor(2_000L, target) ?: return waitFor(3_000L, result)
            tapNode(node, label, speed)
            waitFor(3_000L, result)?.let { return it }
        }
        return null
    }

    /** Opens an app on its first screen, not wherever it was left. */
    private fun launchFresh(app: String) {
        val intent = localRouter.resolveLaunchIntent(app) ?: throw StepFailed("$app isn't installed.", tryAi = false)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throw StepFailed("I couldn't open $app.") }
        stepHistory.add("Opened $app")
    }

    /**
     * Finds the chat, confirms with the contact name actually found, then types and sends.
     * Every step is checked on screen; after the Send tap nothing is ever retried, so it can't send twice.
     */
    private suspend fun sendWhatsApp(contact: String, text: String, speed: ActionSpeed): Boolean {
        val a11y = SkydiveAccessibilityService.instance
            ?: throw StepFailed("Turn on Accessibility Screen Control for Skynomad so I can use WhatsApp.", tryAi = false)
        launchFresh("WhatsApp")
        val packageName = localRouter.resolveLaunchIntent("WhatsApp")?.component?.packageName
        waitFor(6_000L) { if (a11y.getActivePackageName() == packageName) true else null }
            ?: throw StepFailed("WhatsApp didn't open.")
        waitForSettledScreen()
        executeSearchInApp(contact, submit = false, speed = speed)

        fun rows(nodes: List<ScreenNode>): List<ScreenNode> {
            val named = nodes.filter { it.viewId.contains("contact_name") }
            // ponytail: falls back to any matching short text if WhatsApp renames its ids; the header check below still guards it.
            return named.ifEmpty { nodes.filter { !it.editable && it.label.length <= 40 } }
        }
        waitFor(4_000L) { n -> CommandParser.pickContact(rows(n).map { it.label }, contact).takeIf { it.isNotEmpty() } }
            ?: throw StepFailed("I couldn't find $contact in WhatsApp.", tryAi = false)
        waitForSettledScreen()
        var matches = CommandParser.pickContact(rows(a11y.snapshotScreenNodes()).map { it.label }, contact)
        if (matches.size > 1) {
            val answer = askUser("I found ${matches.take(4).joinToString(", ")}. Which one?")
            matches = CommandParser.pickContact(matches, answer).ifEmpty { CommandParser.pickContact(matches, "$contact $answer") }
        }
        val name = matches.singleOrNull() ?: throw StepFailed("I'm not sure which $contact you mean, so I didn't send anything.", tryAi = false)
        // The chat is open only if its header shows the name and there is a message box.
        val (_, screenH) = overlayController.getDisplaySize()
        fun messageBox(nodes: List<ScreenNode>): ScreenNode? {
            val header = nodes.any { it.label == name && !it.editable && (it.viewId.contains("conversation_contact") || it.centerY < screenH * 0.14f) }
            return if (header) nodes.lastOrNull { it.editable && !it.viewId.contains("search") } else null
        }
        tapUntil(name, speed, { n -> rows(n).firstOrNull { it.label == name } }) { messageBox(it) } ?: throw StepFailed("I couldn't open $name's chat, so I didn't send anything.", tryAi = false)

        if (settingsRepository.settings.value.confirmSensitive) {
            val ok = awaitSafetyApproval(
                SafetyPrompt(
                    id = UUID.randomUUID().toString(),
                    title = "Send to $name?",
                    reason = "WhatsApp message",
                    actionSummary = "Send \"$text\" to $name?"
                )
            )
            if (!ok) return false
        }
        sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Sending to $name") }
        // Checked again: the user may have moved to another chat while deciding.
        val box = messageBox(a11y.snapshotScreenNodes())
            ?: throw StepFailed("$name's chat is no longer open, so I didn't send anything.", tryAi = false)
        typeHumanLike(a11y, text, box.centerX, box.centerY, submit = false, speed = speed)
        val shown = text.trim().take(SkydiveAccessibilityService.MAX_LABEL)
        val send = waitFor(3_000L) { n ->
            if (messageBox(n)?.label != shown) null
            else n.firstOrNull { it.viewId == "send" } ?: n.firstOrNull { it.clickable && it.label.equals("send", ignoreCase = true) }
        } ?: throw StepFailed("I couldn't type the message correctly, so I didn't send it.", tryAi = false)
        tapNode(send, "Send", speed)
        waitFor(4_000L) { n -> messageBox(n)?.takeIf { it.label != shown } }
            ?: throw StepFailed("I pressed Send but couldn't confirm it went through. Please check the chat.", tryAi = false)

        val done = "Sent \"$text\" to $name."
        outcomes.add(done)
        stepHistory.add(done)
        sessionManager.log("action", done)
        sessionManager.incrementStep()
        return true
    }

    private suspend fun openYouTube(query: String, play: Boolean, speed: ActionSpeed) {
        sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Searching YouTube") }
        val search = Intent(Intent.ACTION_SEARCH).setPackage(YOUTUBE).putExtra("query", query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        runCatching { context.startActivity(search) }.onFailure { throw StepFailed("I couldn't open YouTube.") }
        stepHistory.add("Searched YouTube for \"$query\"")
        sessionManager.log("action", "Searched YouTube for \"$query\"")
        sessionManager.incrementStep()
        if (!play) {
            outcomes.add("Here are the YouTube results for $query.")
            return
        }

        val a11y = SkydiveAccessibilityService.instance
            ?: throw StepFailed("The results are open. Turn on Accessibility Screen Control so I can start the video.", tryAi = false)
        val words = query.lowercase().split(' ').filter { it.length > 1 }
        fun best(nodes: List<ScreenNode>): ScreenNode? = nodes
            .filter { it.clickable && VIDEO_ROW.containsMatchIn(it.label) && !AD_ROW.containsMatchIn(it.label) }
            .maxByOrNull { n -> words.count { n.label.lowercase().contains(it) } }
        waitFor(8_000L) { n -> if (a11y.getActivePackageName() == YOUTUBE) best(n) else null }
            ?: throw StepFailed("The YouTube results are open, but I couldn't tell which one is the video.")
        waitForSettledScreen()
        val video = best(a11y.snapshotScreenNodes()) ?: throw StepFailed("The YouTube results moved before I could tap one.")
        tapNode(video, "Play", speed)
        val done = "Playing ${video.label.substringBefore(" - ").take(60)}."
        outcomes.add(done)
        stepHistory.add("Tapped the video \"${video.label.take(60)}\"")
        sessionManager.log("action", done)
    }

    private suspend fun askUser(question: String): String {
        val gate = CompletableDeferred<String>()
        questionGate = gate
        sessionManager.updateState {
            it.copy(status = AgentStatus.CONFIRMING, statusDetail = "Waiting for your answer", latestReply = question)
        }
        sessionManager.log("agent", question)
        voiceController.speak(question)
        val answer = waitingForUser { gate.await() }
        questionGate = null
        sessionManager.updateState { it.copy(status = AgentStatus.ACTING, latestReply = "") }
        return answer
    }

    private suspend fun <T> waitingForUser(block: suspend () -> T): T {
        val from = System.currentTimeMillis()
        return block().also { waitedForUserMs += System.currentTimeMillis() - from }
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
            throw StepFailed("I couldn't find an app called $query.", tryAi = false)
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
            ?: throw StepFailed("Turn on Accessibility Screen Control for Skynomad so I can search in apps.", tryAi = false)

        sessionManager.updateState {
            it.copy(status = AgentStatus.ACTING, statusDetail = "Searching \"$query\"")
        }

        // The app may still be opening: wait for a search box or a search button.
        waitFor(4_000L) { findSearchInput(it) ?: findSearchTriggerNode(it) }
        var inputNode = findSearchInput(a11y.snapshotScreenNodes())
        if (inputNode == null) {
            inputNode = tapUntil("Search", speed, { findSearchTriggerNode(it) }) { n ->
                findSearchInput(n) ?: n.firstOrNull { it.editable }
            }
        }
        val input = inputNode ?: throw StepFailed("I couldn't find a search box on this screen.")

        tapNode(input, "Type", speed)
        delay(280L)
        // Tapping can replace the box (browsers, WhatsApp), so look for it again.
        val target = waitFor(1_500L) { n -> findSearchInput(n)?.takeIf { it.editable } ?: n.firstOrNull { it.editable } } ?: input
        if (!typeHumanLike(a11y, query, target.centerX, target.centerY, submit, speed)) {
            throw StepFailed("I couldn't type into the search box.")
        }
        stepHistory.add("Searched \"$query\"")
        sessionManager.log("action", "Typed & searched \"$query\"")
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

    /** Never a plain text field: in an open chat that would be the message box. */
    private fun findSearchInput(nodes: List<ScreenNode>): ScreenNode? {
        fun searchy(n: ScreenNode) = Regex("search|url|query|omnibox|find", RegexOption.IGNORE_CASE).containsMatchIn("${n.viewId} ${n.label}")
        return nodes.firstOrNull { it.editable && searchy(it) }
            ?: nodes.firstOrNull { Regex("url_bar|search_src_text|search_box|omnibox").containsMatchIn(it.viewId.lowercase()) }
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
        voiceController.speak("${prompt.actionSummary.trimEnd('?', '.')}? Say yes or no.")
        val approved = waitingForUser { gate.await() }
        if (!approved) sessionManager.log("safety", "Cancelled: ${prompt.actionSummary}")
        return approved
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

    private companion object {
        const val MAX_STEPS = 40
        const val MAX_TASK_MS = 6 * 60_000L
        const val YOUTUBE = "com.google.android.youtube"
        // YouTube describes a result as "Title - 4 minutes, 2 seconds - Go to channel - … - play video"
        val VIDEO_ROW = Regex("play video|\\d+ (?:hours?|minutes?|seconds?)\\b", RegexOption.IGNORE_CASE)
        val AD_ROW = Regex("\\b(?:sponsored|ad|advertisement|play short)\\b", RegexOption.IGNORE_CASE)
    }
}

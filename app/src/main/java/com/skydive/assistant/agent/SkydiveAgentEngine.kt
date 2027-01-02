package com.skydive.assistant.agent

import com.skydive.assistant.Speed
import com.skydive.assistant.Names
import com.skydive.assistant.voice.HeardWords
import com.skydive.assistant.Usage
import java.util.Locale
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import android.os.BatteryManager
import com.skydive.assistant.SkydiveApp
import android.net.ConnectivityManager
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
import com.skydive.assistant.data.ConfirmsItself
import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.data.Details
import com.skydive.assistant.data.Secrets
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.Library
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.ScreenNode
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import com.skydive.assistant.data.SkydiveSettings
import com.skydive.assistant.overlay.OverlayController
import com.skydive.assistant.safety.AppRule
import com.skydive.assistant.safety.AppRules
import com.skydive.assistant.safety.HandOver
import com.skydive.assistant.safety.pressChecked
import com.skydive.assistant.service.DeviceControls
import com.skydive.assistant.service.ScreenCaptureManager
import com.skydive.assistant.service.SkydiveAccessibilityService
import com.skydive.assistant.voice.VoiceController
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
    internal val context: Context,
    internal val settingsRepository: SettingsRepository,
    internal val sessionManager: SessionManager,
    internal val overlayController: OverlayController,
    private val screenCaptureManager: ScreenCaptureManager,
    internal val voiceController: VoiceController,
    internal val library: Library,
    internal val appRules: AppRules,
    chatGpt: ChatGptAuth
) {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val localRouter = FastLocalRouter(context)
    private val details = Secrets(context, "skynomad_details")
    internal val visionClient = VisionAgentClient(chatGpt) { Details.hide(it, savedDetails()) }
    internal val localModel = LocalModel(context)

    /** The elements behind the numbers on screen, so "tap 7" means the one the user saw. */
    private var numbered: List<ScreenNode> = emptyList()

    /** The last scroll or level change, which "again" or "a little more" repeats for a few seconds. */
    private var nudge: AgentAction? = null
    private var nudgeAt = 0L

    private var activeJob: Job? = null
    private var safetyGate: CompletableDeferred<Boolean>? = null
    private var questionGate: CompletableDeferred<String>? = null
    private var pausedTaskGoal: String? = null

    /** Requests made while another was running, oldest first. */
    private val queue = ArrayDeque<String>()
    /** The app the user agreed to have a form filled in, for the rest of that task. */
    private var fillApp: String? = null
    private var openedEarly = ""
    private var openedEarlyAt = 0L

    /** Apps the user's own words brought into this task, and apps they have since said yes to. */
    internal var scope: Set<String> = emptySet()
    internal val granted = HashSet<String>()
    private var waitingHandOver = false
    internal var unlockedAt = 0L
    internal val teacher get() = SkydiveApp.instance.teacher

    /** The message waiting for "yes", so "change it to …" can correct it. */
    private var editing: String? = null
    private var edited: String? = null

    private var lastPromptAt = 0L
    private var lastHeard = "" to 0L

    /** The command being run, until its result is in the history. */
    private var unrecorded: String? = null
    private var unrecordedSince = 0L
    private val deviceControls = DeviceControls(context)
    internal val outcomes = ArrayList<String>()
    private var waitedForUserMs = 0L
    internal val stepHistory = ArrayList<String>()
    internal val follow = FollowUp()

    init {
        SkydiveAccessibilityService.instance?.onUserTakeoverDetected = { handleUserTakeover() }
    }

    /**
     * Opens the app named at the start of a sentence before the user has finished it. Only that: nothing
     * is tapped, typed or sent until the whole request is heard.
     */
    fun onPartialSpeech(partial: String) {
        if (activeJob?.isActive == true || safetyGate != null || questionGate != null || waitingHandOver || teacher.active) return
        val settings = settingsRepository.settings.value
        // With voice lock on, half a sentence can't be checked against the user's voice.
        if (settings.executionMode != ExecutionMode.DO_IT || settings.voiceLock) return
        val app = CommandParser.earlyOpen(partial) ?: return
        val now = System.currentTimeMillis()
        if (app.equals(openedEarly, true) && now - openedEarlyAt < 30_000L) return
        // The exact name of an installed app only, so a half-heard word opens nothing.
        if (!localRouter.resolveAppDisplayName(app).equals(app, true)) return
        // "Don't allow" and "Ask every time" apps wait for the usual checks.
        if (appRules.rule(packageFor(app)) != AppRule.ALLOW || SkydiveAccessibilityService.instance?.blockedApp() != null) return
        val intent = localRouter.resolveLaunchIntent(app) ?: return
        openedEarly = app
        openedEarlyAt = now
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Ends the current plan with a message for the user. [tryAi] = the AI may still find another way. */
    internal class StepFailed(message: String, val tryAi: Boolean = true) : Exception(message)

    fun submitPrompt(prompt: String, fromVoice: Boolean = false) {
        var clean = prompt.trim()
        if (clean.isEmpty()) return
        if (!fromVoice) sessionManager.updateState { it.copy(heard = "") }
        // Only a fresh command is repaired: never an answer, a sign-in or "stop".
        if (fromVoice && safetyGate == null && questionGate == null && !waitingHandOver && !CommandParser.isStop(clean)) {
            clean = voiceController.taught.apply(clean)
            val apps = Names.apps(context).filter { !appRules.isBlocked(it.packageName) }.map { it.label }
            HeardWords.openIntent(clean, apps)?.let { clean = it }
            val idle = activeJob?.isActive != true && pausedTaskGoal.isNullOrBlank()
            if (idle && CommandParser.parse(clean) == null && CommandParser.yesNo(clean) == null && library.shortcut(clean) == null) {
                HeardWords.guess(clean, apps)?.let { return askIfMeant(clean, it) }
            }
        }
        handlePrompt(clean, fromVoice)
        // The mic stays on during tasks, so "stop" and corrections are always heard.
        voiceController.resumeConversationIfActive()
    }

    /** Asked rather than guessed, and rather than sending half a sentence to the AI. */
    private fun askIfMeant(said: String, app: String) {
        sessionManager.log("user", said)
        activeJob = mainScope.launch {
            val yes = awaitSafetyApproval(SafetyPrompt(UUID.randomUUID().toString(), "Did you mean open $app?", "I heard \"$said\".", "Open $app"))
            if (yes) handlePrompt("open $app", false) else finishIdle("Okay. Please say it again.")
        }
        voiceController.resumeConversationIfActive()
    }

    private fun handlePrompt(clean: String, fromVoice: Boolean) {
        // While the user signs in or pays, only "continue", "stop" or a typed command are heard, and nothing else is kept.
        if (waitingHandOver && fromVoice && !CommandParser.isResume(clean) && !CommandParser.isStop(clean)) return

        if (!waitingHandOver && safetyGate == null && teaching(clean)) return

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
            editing?.let { current ->
                CommandParser.editMessage(current, clean)?.let {
                    edited = it
                    return cancelSafetyPrompt()
                }
            }
            when (CommandParser.yesNo(clean)) {
                true -> return approveSafetyPrompt()
                false -> return cancelSafetyPrompt()
                null -> if (fromVoice) {
                    sessionManager.updateState { it.copy(statusDetail = if (editing != null) "Say yes, no, or \"change it to…\"" else "Say yes or no") }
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
        // A double tap or an echo: the same command again while it is still running.
        val now = System.currentTimeMillis()
        if (questionGate == null && activeJob?.isActive == true && clean.equals(lastHeard.first, ignoreCase = true) && now - lastHeard.second < 3_000L) return
        lastHeard = clean to now
        if (answerQuickly(clean) || repeatNudge(clean)) return
        questionGate?.let {
            sessionManager.log("user", clean)
            it.complete(clean)
            return
        }

        val recent = System.currentTimeMillis() - lastPromptAt < 30_000L
        val continued = if (fromVoice && recent) CommandParser.continueCommand(library.data.value.lastCommand, clean) else null

        val status = sessionManager.state.value.status
        val busy = activeJob?.isActive == true &&
            (status == AgentStatus.ACTING || status == AgentStatus.THINKING || status == AgentStatus.GUIDING)
        val interrupted = if (busy) sessionManager.state.value.activeTask else pausedTaskGoal
        if (!interrupted.isNullOrBlank()) {
            if (!busy && CommandParser.isResume(clean)) return resumeAfterTakeover()
            if (CommandParser.isCorrection(clean) && continued == null) {
                sessionManager.log("user", clean)
                return startTask("$interrupted\nThe user then said: $clean", keepHistory = true)
            }
            if (busy && fromVoice && continued == null && !CommandParser.looksLikeCommand(clean)) {
                // Background talk must not throw away a running task.
                sessionManager.log("agent", "Heard \"$clean\" while working. Say \"stop\" or start with \"actually\" to change the task.")
                return
            }
        }

        // A late "yes" or "no" with nothing waiting for it is not a task.
        if (CommandParser.yesNo(clean) != null && clean.split(' ').size <= 2) return

        if (settingsRepository.settings.value.keepLocalTranscript) {
            sessionManager.log("user", clean)
        }
        var goal = continued ?: localRouter.stripPolitePrefixes(clean).ifBlank { clean }
        follow.resolve(goal)?.let { goal = it }
        lastPromptAt = System.currentTimeMillis()
        if (CommandParser.parse(goal) == AgentAction.RepeatLast) {
            goal = library.data.value.lastCommand.ifBlank { return finishTask("There is nothing to repeat yet.") }
        }
        // A new request waits its turn. "Actually …" still changes the running one, and "stop" ends it.
        if (busy && continued == null) {
            queue.addLast(goal)
            sessionManager.log("agent", "Queued: $goal")
            voiceController.speak("I'll do that next.")
            return
        }
        // Anything still waiting behind an abandoned task is dropped, not run later by surprise.
        if (!busy) queue.clear()
        begin(goal)
    }

    private fun begin(goal: String) {
        library.update { it.copy(lastCommand = goal) }
        follow.note(goal)
        // A shortcut's steps are used as they are, so one shortcut can't loop into another.
        val routine = if (settingsRepository.settings.value.teachOnce) library.routine(goal) else null
        if (routine != null) return startTask(goal, keepHistory = false) { runRoutine(routine.first, routine.second) }
        startTask(library.shortcut(goal) ?: goal, keepHistory = false)
    }

    /**
     * A message has just arrived and the user asked to hear them. Said only when nothing else is
     * going on, in the phone's own voice, and never over a sign-in or a "Don't allow" app.
     */
    fun announce(title: String, app: String, text: String) {
        if (activeJob?.isActive == true || safetyGate != null || questionGate != null || waitingHandOver) return
        if (SkydiveAccessibilityService.instance?.blockedApp() != null || voiceController.musicPlaying()) return
        follow.heardFrom(title)
        val said = "$title on $app says: ${text.take(200)}"
        voiceController.keepOnPhone(said)
        voiceController.speak(said)
    }

    /** "Is it done?" and "is this risky?" are answered here, without any model. */
    private fun answerQuickly(clean: String): Boolean {
        val asked = clean.lowercase().trim(' ', '?', '.', '!')
        val state = sessionManager.state.value
        val answer = when {
            asked.matches(Regex("(what('s| is) the time( now)?|what time is it( now)?)")) ->
                "It's ${LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))}."
            asked.matches(Regex("(what('s| is) (the date|today's date)( today)?|what (day|date) is (it|today)( today)?)")) ->
                "It's ${LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))}."
            asked.matches(Regex("(how much battery( do i have)?( left)?|(what('s| is) (my |the )?)?battery( level| percentage)?)")) ->
                "Battery is at ${context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} percent."
            asked.matches(Regex("(what are|show|read)( me)? my reminders")) -> library.data.value.reminders
                .filter { it.at > System.currentTimeMillis() }.take(5)
                .joinToString(". ") { "${it.text}, ${Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEEE h:mm a", Locale.ENGLISH))}" }
                .ifEmpty { "You have no reminders." }
            asked.matches(Regex("(is (it|that) (done|finished)|did (it|that) work|are you (done|finished))( yet)?")) -> when {
                activeJob?.isActive == true -> "Not yet. ${state.statusDetail}."
                pausedTaskGoal != null -> "No, it's unfinished. Say continue to carry on."
                else -> state.latestReply.ifBlank { "Nothing is running." }
            }
            asked.matches(Regex("is (this|that|it) (risky|safe|dangerous)")) ->
                state.pendingSafetyPrompt?.let { "Yes, check it first: ${it.actionSummary}. ${it.reason}" }
                    ?: "Nothing risky is waiting. I'll ask before sending, deleting or paying."
            else -> return false
        }
        sessionManager.log("agent", answer)
        sessionManager.updateState { it.copy(latestReply = answer) }
        voiceController.speak(answer)
        return true
    }

    /** "Again" or "a little more" right after a scroll or a level change: done on the spot. */
    private fun repeatNudge(clean: String): Boolean {
        val last = nudge ?: return false
        if (activeJob?.isActive == true || System.currentTimeMillis() - nudgeAt > 15_000L) return false
        val said = clean.lowercase().trim(' ', '?', '.', '!').removeSuffix(" please")
        val more = said.matches(Regex("(a )?(little|bit)( bit)?( more)?|(a )?(little |bit )?more|some more"))
        if (!more && !said.matches(Regex("again|once more|do that again"))) return false
        val action = if (more && last is AgentAction.SetLevel) {
            val down = (last.change as? LevelChange.By)?.let { it.percent < 0 } == true
            AgentAction.SetLevel(last.target, LevelChange.By(if (down) -10 else 10))
        } else last
        sessionManager.log("user", clean)
        outcomes.clear()
        activeJob = mainScope.launch {
            guarded(clean) {
                try {
                    executeSingleAction(action, emptyList())
                    if (outcomes.isNotEmpty()) finishTask(outcomes.joinToString(" ")) else finishIdle("Done.")
                } catch (e: StepFailed) {
                    finishTask(e.message.orEmpty())
                }
            }
        }
        return true
    }

    private fun showNumbersNow() {
        sessionManager.clearAnnotations()
        val nodes = SkydiveAccessibilityService.instance?.snapshotScreenNodes().orEmpty()
        numbered = nodes.filter { it.clickable || it.editable || it.checkable }.take(60).mapIndexed { i, n -> n.copy(id = i + 1) }
        numbered.forEach { n ->
            sessionManager.addAnnotation(
                AnnotationItem(
                    id = UUID.randomUUID().toString(),
                    shape = AnnotationShape.Number(n.bounds.left.toFloat(), n.bounds.top.toFloat(), n.id),
                    accentColor = Color.parseColor("#FACC15"),
                    anchorX = n.centerX,
                    anchorY = n.centerY
                )
            )
        }
    }

    internal fun showNumbers() {
        showNumbersNow()
        report(if (numbered.isEmpty()) "I can't see any buttons here." else "Say tap and the number.")
    }

    internal fun hideNumbers() {
        if (numbered.isEmpty()) return
        numbered = emptyList()
        sessionManager.clearAnnotations()
    }

    /** "Tap 7" while the numbers are showing. */
    private fun numberPlan(goal: String): AgentStepPlan? {
        if (numbered.isEmpty()) return null
        val m = Regex("(tap|press|click|hold)\\s+(?:on\\s+)?(?:number\\s+)?(\\w+)", RegexOption.IGNORE_CASE)
            .matchEntire(goal.trim(' ', '.', '!')) ?: return null
        val said = m.groupValues[2].lowercase()
        val number = said.toIntOrNull() ?: (NUMBER_WORDS.indexOf(said) + 1)
        val node = numbered.getOrNull(number - 1) ?: return null
        val action = if (m.groupValues[1].equals("hold", true)) AgentAction.LongPress(node.centerX, node.centerY, node.label)
        else AgentAction.Tap(node.centerX, node.centerY, node.label)
        hideNumbers()
        return AgentStepPlan(thought = goal, actions = listOf(action), finished = true)
    }

    /** [keepHistory] = continuing an earlier goal: goes to the AI, which can see what was already done. */
    private fun startTask(goal: String, keepHistory: Boolean, sameTask: Boolean = keepHistory, work: (suspend () -> Unit)? = null) {
        unlockedAt = 0L
        teacher.cancel()
        activeJob?.cancel()
        safetyGate?.complete(false)
        safetyGate = null
        questionGate = null
        pausedTaskGoal = null
        editing = null
        if (!keepHistory) stepHistory.clear()
        endHandOver()
        if (!sameTask) granted.clear()
        fillApp = null
        // Only the user's words decide this. A correction or "continue" keeps what was already allowed.
        scope = if (sameTask) scope + scopeFor(goal, "") else scopeFor(goal, frontApp())
        unrecorded = goal.substringBefore('\n')
        unrecordedSince = System.currentTimeMillis()
        waitedForUserMs = 0L
        sessionManager.updateState {
            it.copy(
                activeTask = goal,
                status = AgentStatus.THINKING,
                statusDetail = "Reading screen...",
                latestReply = "",
                pendingSafetyPrompt = null
            )
        }

        watchScreen()

        val job = mainScope.launch(start = CoroutineStart.LAZY) {
            guarded(goal) { if (work != null) work() else runLoop(goal, skipLocal = keepHistory) }
        }
        activeJob = job
        // A cancelled task (stopped, replaced or taken over) doesn't start the next one.
        job.invokeOnCompletion { cause -> if (cause == null) mainScope.launch { startQueued() } }
        job.start()
    }

    /** An unfinished task keeps the queue waiting, so "continue" still works. */
    private fun startQueued() {
        if (activeJob?.isActive == true || pausedTaskGoal != null) return
        begin(queue.removeFirstOrNull() ?: return)
    }

    private fun watchScreen() {
        val a11y = SkydiveAccessibilityService.instance ?: return
        a11y.onUserTakeoverDetected = { handleUserTakeover() }
        a11y.onBlockedApp = { name -> handleBlockedApp(name) }
    }

    /** A "Don't allow" app came up while working or waiting: stop at once. */
    private fun handleBlockedApp(name: String) {
        if (activeJob?.isActive != true) return
        queue.clear()
        activeJob?.cancel()
        activeJob = null
        safetyGate?.complete(false)
        safetyGate = null
        questionGate = null
        finishTask(blockedMessage(name))
    }

    private suspend fun guarded(goal: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Halt) {
            queue.clear()
            finishTask(e.message.orEmpty())
        } catch (e: HandOverNeeded) {
            handOver(goal, e.kind)
        }
    }

    /** Stops reading and capturing altogether until the user says continue. */
    private fun handOver(goal: String, kind: HandOver.Kind) {
        pausedTaskGoal = goal
        waitingHandOver = true
        SkydiveAccessibilityService.handsOff = true
        sessionManager.clearAnnotations()
        numbered = emptyList()
        val message = "Your turn. ${kind.tell}, then tap Resume or say continue."
        sessionManager.log("safety", message)
        sessionManager.updateState {
            it.copy(status = AgentStatus.PAUSED_BY_USER, statusDetail = "Needs you", latestReply = message, pendingSafetyPrompt = null)
        }
        overlayController.setCursorBadge("")
        voiceController.speak(message)
    }

    private fun endHandOver() {
        waitingHandOver = false
        SkydiveAccessibilityService.handsOff = false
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
        endHandOver()
        granted.clear()
        scope = emptySet()
        activeJob = mainScope.launch {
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
            } catch (e: Halt) {
                return@launch finishTask(e.message.orEmpty())
            } catch (e: HandOverNeeded) {
                return@launch handOver(title, e.kind)
            }
            if (reply.isNotBlank() && settingsRepository.settings.value.speakReplies) {
                voiceController.speak(reply)
            }
            finishIdle(reply.ifBlank { "Demo finished." })
        }
    }

    fun stopCurrentTask(userInitiated: Boolean = false) {
        queue.clear()
        activeJob?.cancel()
        activeJob = null
        safetyGate?.complete(false)
        safetyGate = null
        questionGate = null
        pausedTaskGoal = null
        endHandOver()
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
        startTask(goal, keepHistory = stepHistory.isNotEmpty() && settingsRepository.settings.value.aiReady, sameTask = true)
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

    private val recent = RecentAnswers()

    private suspend fun runLoop(spoken: String, skipLocal: Boolean = false) {
        var goal = spoken
        outcomes.clear()
        waitedForUserMs = 0L
        val settings = settingsRepository.settings.value

        if (!skipLocal) {
            val started = System.currentTimeMillis()
            val (w, h) = overlayController.getDisplaySize()
            val nodes = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: emptyList()
            val localPlan = numberPlan(goal) ?: localRouter.route(goal, nodes, w, h, settings.executionMode)
            if (localPlan != null) {
                sessionManager.recordLatency((System.currentTimeMillis() - started).coerceAtLeast(1L))
                if (localPlan.actions.all { it is AgentAction.Done || it is AgentAction.Speak }) {
                    SkydiveAccessibilityService.instance?.blockedApp()?.let { throw Halt(blockedMessage(it)) }
                }
                try {
                    if (!executePlan(localPlan, nodes, speakReply = true)) return finishTask("Cancelled.")
                    // The plan's reply was already spoken; results such as "Brightness is now 40 percent" were not.
                    return if (outcomes.isNotEmpty()) finishTask(outcomes.joinToString(" "))
                    else finishIdle(localPlan.reply.orEmpty().ifBlank { "Done." })
                } catch (e: StepFailed) {
                    val msg = e.message.orEmpty()
                    if (!e.tryAi || (!settings.aiReady && !localModel.available())) return finishTask(msg)
                    stepHistory.add("FAILED: $msg")
                }
            }
        }

        if (!settings.aiReady && !localModel.available()) {
            val hint = "I can't do all of that without AI. Add an API key or a Gemma model in Skynomad's settings."
            sessionManager.updateState { it.copy(status = AgentStatus.IDLE) }
            return finishTask(hint)
        }
        if (SkydiveAccessibilityService.instance == null && settings.executionMode != ExecutionMode.GUIDE_ME) {
            return finishTask("Turn on Accessibility Screen Control for Skynomad so I can use the screen.")
        }
        hideNumbers()

        // The phone's own model is slow, so it only steps in when the online AI can't be used.
        if (!skipLocal && useLocal(settings) && tryLocalModel(goal, settings)) return
        if (!settings.aiReady) {
            return finishTask("The model on this phone couldn't do that. Add an API key to let the online AI try.", unfinished = goal)
        }

        val startedAt = System.currentTimeMillis()
        val stuck = StuckDetector()
        var idleTurns = 0
        var struggling = false
        var fullList = false
        var zoom: Pair<Float, Float>? = null
        var look = false
        // Asked this before, and the answer was to open one app: no need to ask the AI again.
        val phrase = goal.lowercase().trim(' ', '.', '!', '?')
        val learnable = phrase.split(' ').size <= 8 && !Regex("\\b(it|that|this|them|there|again)\\b").containsMatchIn(phrase)
        library.data.value.quick[phrase]?.takeIf { learnable }?.let { saved ->
            val (kind, what) = saved.split(':', limit = 2)
            val action = if (kind == "app") AgentAction.OpenApp(what) else AgentAction.OpenSettings(what)
            try {
                if (!perform(action, emptyList(), null)) return finishTask("Cancelled.")
                return finishTask("Opened $what.")
            } catch (e: StepFailed) {
                library.update { it.copy(quick = it.quick - phrase) }
            }
        }
        recent.get(phrase)?.let {
            SkydiveAccessibilityService.instance?.blockedApp()?.let { app -> throw Halt(blockedMessage(app)) }
            voiceController.speak(it)
            return finishIdle(it)
        }
        var actionsDone = 0
        val task = goal.substringBefore('\n')
        val lastTime = Lessons.find(library.data.value.lessons, task)
        var onlyOpened: String? = null
        for (step in 1..MAX_STEPS) {
            if (System.currentTimeMillis() - startedAt - waitedForUserMs > MAX_TASK_MS) {
                return finishTask("I ran out of time before finishing. Say \"continue\" to keep going.", unfinished = goal)
            }
            val a11y = SkydiveAccessibilityService.instance
            val (w, h) = overlayController.getDisplaySize()
            val visible = canSeeScreen(acted = stepHistory.isNotEmpty())
            val nodes = if (visible) a11y?.snapshotScreenNodes() ?: emptyList() else emptyList()
            val model = ModelPicker.apply(settings, goal, struggling)
            sessionManager.updateState {
                it.copy(status = AgentStatus.THINKING, statusDetail = "Step $step · ${model.modelName}")
            }
            // The screen's text is far cheaper than a picture, which goes only when the text isn't enough.
            // The first look includes the picture, so the first tap lands on the right button.
            val needsPicture = step == 1 || look || zoom != null || struggling || idleTurns > 0 || VISUAL_GOAL.containsMatchIn(goal) ||
                nodes.count { (it.clickable || it.editable) && it.label.isNotBlank() } < 6
            look = false
            // A screenshot would show the user's saved details, so none is sent while they may be on screen.
            val saved = savedDetails()
            val private = fillApp != null || nodes.any { Details.hide(it.label, saved) != it.label }
            val image = if (visible && needsPicture && !private && settings.useVisionWhenAvailable) screenCaptureManager.captureJpegBase64(
                zoom = zoom,
                marks = if (zoom != null) emptyList() else nodes.filter { it.clickable || it.editable || it.checkable }.map { it.id to it.bounds }
            ) else null
            // Looked at once more: the app in front may have changed while the picture was taken.
            a11y?.blockedApp()?.let { throw Halt(blockedMessage(it)) }
            zoom = null
            val screen = lineScreen(nodes, w, h)
            val before = screenSignature(nodes)

            val done = ArrayList<AgentAction>()
            var summary: String? = null
            var confirm: String? = null
            var more = false
            var moved = false
            var lines = 0
            var attempt = 0
            val started = System.currentTimeMillis()
            try {
                while (true) {
                    try {
                        val elements = if (visible) elementList(nodes, fullList) else "(hidden: this app is not part of the task)"
                        visionClient.planLines(model, goal, elements, image, follow.earlier(goal) + stepHistory, a11y?.getActivePackageName().orEmpty(), listOfNotNull(
                            lastTime?.let { "A similar task once got past a problem like this (a hint, check the screen): $it" },
                            saved.keys.takeIf { it.isNotEmpty() }?.let { "Saved details you can fill: ${it.joinToString()}" }
                        ).joinToString("\n"))
                            .collect { raw ->
                                if (summary != null || more) return@collect
                                val line = LineCommands.parse(raw, screen) ?: return@collect
                                if (lines++ == 0) {
                                    val waited = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                                    sessionManager.recordLatency(waited)
                                    Speed.thought(waited)
                                }
                                when (line) {
                                    is LineCommands.Line.Act -> {
                                        // Planned ahead by number or position, but the screen has moved on: look again first.
                                        val pinned = line.action is AgentAction.Tap || line.action is AgentAction.LongPress
                                        if (pinned && done.isNotEmpty() && screenSignature(a11y?.snapshotScreenNodes().orEmpty()) != before) {
                                            more = true
                                            moved = true
                                            return@collect
                                        }
                                        if (!perform(line.action, nodes, confirm)) throw Declined()
                                        confirm = null
                                        done.add(line.action)
                                        actionsDone++
                                        onlyOpened = when (val a = line.action) {
                                            is AgentAction.OpenApp -> "app:${a.query}"
                                            is AgentAction.OpenSettings -> "settings:${a.section}"
                                            else -> null
                                        }
                                    }
                                    is LineCommands.Line.Confirm -> confirm = line.reason
                                    is LineCommands.Line.Done -> summary = line.summary
                                    is LineCommands.Line.Zoom -> zoom = line.x to line.y
                                    is LineCommands.Line.Reject -> throw StepFailed(line.why)
                                    LineCommands.Line.More -> more = true
                                    LineCommands.Line.Look -> look = true
                                    LineCommands.Line.Pass -> Unit
                                }
                            }
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: StepFailed) {
                        throw e
                    } catch (e: Declined) {
                        throw e
                    } catch (e: Halt) {
                        throw e
                    } catch (e: HandOverNeeded) {
                        throw e
                    } catch (e: Exception) {
                        val msg = e.message.orEmpty()
                        // Once a line has run, asking again could do it twice.
                        if (lines > 0 || ++attempt >= 3 || System.currentTimeMillis() - started > 60_000L || !CommandParser.isRetryable(msg)) {
                            sessionManager.log("agent", msg)
                            return finishTask(aiError(msg), unfinished = goal)
                        }
                        sessionManager.updateState { it.copy(statusDetail = "AI not responding · retry $attempt") }
                        delay(1_000L shl (attempt - 1))
                    }
                }
            } catch (_: Declined) {
                return finishTask("Cancelled.")
            } catch (e: StepFailed) {
                if (!e.tryAi) return finishTask(e.message.orEmpty())
                stepHistory.add("FAILED: ${e.message}")
                struggling = true
                continue
            }

            summary?.let {
                val opened = onlyOpened
                if (learnable && actionsDone == 1 && opened != null) library.update { d -> d.copy(quick = d.quick + (phrase to opened)) }
                learn(task)
                recent.put(phrase, it)
                voiceController.speak(it)
                return finishIdle(it)
            }
            if (more && !moved && !fullList) {
                fullList = true
                continue
            }
            if (zoom != null || (look && done.isEmpty())) continue
            if (done.isEmpty()) {
                struggling = true
                if (++idleTurns >= 2) return finishIdle("I couldn't work out the next step.")
                stepHistory.add("No usable command was given. Write commands only, one per line.")
                continue
            }
            idleTurns = 0
            fullList = false

            val repeats = stuck.repeats(before, done)
            if (repeats >= 3) return finishTask("I'm stuck: the same step keeps having no effect.", unfinished = goal)
            val changed = waitForSettledScreen() != before
            if (!changed) struggling = true
            stepHistory.add(if (changed) "-> the screen changed" else "-> the screen did NOT change")
            if (repeats > 0) stepHistory.add("This was already tried on the same screen. Try a different way.")
            // A yes/no question costs far less than another full round of planning.
            if (changed && isGoalDone(goal)) {
                learn(task)
                return finishIdle("Done.")
            }
        }
        finishTask("I stopped after $MAX_STEPS steps without finishing. Say \"continue\" to keep going.", unfinished = goal)
    }

    private fun learn(task: String) {
        // With history off, nothing about a task is kept.
        if (!settingsRepository.settings.value.keepLocalTranscript) return
        val steps = Lessons.worked(stepHistory) ?: return
        library.update { it.copy(lessons = Lessons.add(it.lessons, task, steps)) }
    }

    /** True when the task has been dealt with; false hands it on to the online AI. */
    private suspend fun tryLocalModel(goal: String, settings: SkydiveSettings): Boolean {
        if (!localModel.available()) return false
        sessionManager.updateState { it.copy(status = AgentStatus.THINKING, statusDetail = "Thinking on the phone") }
        val (w, h) = overlayController.getDisplaySize()
        val visible = canSeeScreen(acted = false)
        val nodes = if (visible) SkydiveAccessibilityService.instance?.snapshotScreenNodes().orEmpty() else emptyList()
        val guide = if (settings.executionMode == ExecutionMode.GUIDE_ME) "Never tap or type: only use circle, arrow, note and say.\n" else ""
        val reply = localModel.ask(
            "You operate an Android phone. Reply with commands only, one per line.\n${LineCommands.GRAMMAR}\n$guide" +
                "If you are not sure how to do the whole goal, reply with exactly: pass\n\nGoal: $goal\nElements on screen:\n${elementList(nodes, false)}"
        ) ?: return false
        val screen = lineScreen(nodes, w, h)
        val lines = reply.lines().mapNotNull { LineCommands.parse(it, screen) }
        val tooHard = lines.none { it is LineCommands.Line.Act } ||
            lines.any { it is LineCommands.Line.Pass || it is LineCommands.Line.More || it is LineCommands.Line.Zoom || it is LineCommands.Line.Reject }
        if (tooHard) return false

        var confirm: String? = null
        try {
            for (line in lines) when (line) {
                is LineCommands.Line.Confirm -> confirm = line.reason
                is LineCommands.Line.Act -> {
                    if (!perform(line.action, nodes, confirm)) {
                        finishTask("Cancelled.")
                        return true
                    }
                    confirm = null
                }
                else -> Unit
            }
        } catch (e: StepFailed) {
            if (!e.tryAi) {
                finishTask(e.message.orEmpty())
                return true
            }
            stepHistory.add("FAILED: ${e.message}")
            return false
        }
        waitForSettledScreen()
        if (isGoalDone(goal)) {
            finishIdle("Done.")
            return true
        }
        if (!settings.aiReady) {
            finishIdle("I did what I could on the phone. Check that it worked.")
            return true
        }
        stepHistory.add("The phone's own model tried these steps, but the goal is not complete yet.")
        return false
    }

    private class Declined : Exception()

    /** One model-written action, through the same safety review as everything else. */
    private suspend fun perform(action: AgentAction, nodes: List<ScreenNode>, confirm: String?): Boolean =
        executePlan(
            AgentStepPlan(thought = "", actions = listOf(action), isSensitive = confirm != null, sensitiveReason = confirm.orEmpty()),
            nodes,
            speakReply = false
        )

    /** No key, or no network at all. */
    private fun useLocal(settings: SkydiveSettings): Boolean =
        !settings.aiReady || context.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    /**
     * Whether the screen may be shown to an AI. A "Don't allow" app or a sign-in screen stops the task.
     * The app the user merely happened to be in, when the task is about another one, is left unread;
     * an unexpected app that turns up along the way is asked about.
     */
    private suspend fun canSeeScreen(acted: Boolean): Boolean {
        checkScreen()
        val front = frontApp()
        if (front.isEmpty() || appRules.isSystemScreen(front)) return true
        if (!acted && front !in scope && front !in granted) return false
        useApp(front)
        checkScreen()
        return true
    }

    private suspend fun isGoalDone(goal: String): Boolean {
        checkScreen()
        val front = frontApp()
        if (front.isNotEmpty() && !appRules.isSystemScreen(front) && front !in granted && appRules.rule(front) != AppRule.ALLOW) return false
        val nodes = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: return false
        val question = "Goal: $goal\nSteps taken:\n${stepHistory.takeLast(6).joinToString("\n")}\nScreen now:\n${elementList(nodes, false)}\n" +
            "Is the whole goal completely done? Answer yes or no. If unsure, answer no."
        val settings = settingsRepository.settings.value
        val answer = if (useLocal(settings)) localModel.ask(question)
            else visionClient.complete(ModelPicker.apply(settings, goal, fixed = Strength.LIGHT), "Answer with one word: yes or no.", question).getOrNull()
        return answer?.trim()?.startsWith("yes", ignoreCase = true) == true
    }

    private fun savedDetails(): Map<String, String> =
        Details.FIELDS.mapNotNull { f -> details.get(f)?.let { f to it } }.toMap()

    private suspend fun fill(action: AgentAction.Fill, speed: ActionSpeed): Boolean {
        val value = details.get(action.field) ?: throw StepFailed("You haven't saved your ${action.field} in Skynomad's settings.", tryAi = false)
        val a11y = SkydiveAccessibilityService.instance ?: throw StepFailed("Screen control is off.", tryAi = false)
        val app = frontApp()
        if (app != fillApp) {
            if (!confirm("Fill in this form?", "Your saved details will be typed into ${appRules.label(app)}.", "Fill in my details here")) return false
            beforeTouch()
            // The user may have moved while deciding.
            if (frontApp() != app) throw StepFailed("The screen changed, so I didn't fill anything.")
            fillApp = app
        }
        // The box must still be there: details are never typed into whatever else has the focus.
        if (a11y.snapshotScreenNodes().none { it.editable && it.bounds.contains(action.x.toInt(), action.y.toInt()) }) {
            throw StepFailed("There is no text box there any more.")
        }
        acting("Filling your ${action.field}")
        moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Fill")
        overlayController.pulseClick(action.x, action.y)
        if (!a11y.typeTextIntoFocused(value, action.x, action.y)) throw StepFailed("I couldn't fill in your ${action.field}.")
        stepHistory.add("Filled ${action.field}")
        sessionManager.log("action", "Filled your ${action.field}")
        sessionManager.incrementStep()
        delay(speed.postActionDelayMs)
        return true
    }

    /** Short by default: only what can be pressed. The full list is sent when the model asks. */
    private fun elementList(nodes: List<ScreenNode>, full: Boolean): String {
        val shown = if (full) nodes else nodes.filter { it.clickable || it.editable || it.checkable }.take(30)
        val saved = savedDetails()
        return shown.joinToString("\n") {
            "${it.id} ${it.shortType()} \"${Details.hide(it.label, saved).ifBlank { it.viewId }.replace('\n', ' ').take(if (full) 90 else 40)}\""
        }
    }

    private fun lineScreen(nodes: List<ScreenNode>, w: Int, h: Int): LineCommands.Screen {
        val reach = (28 * context.resources.displayMetrics.density).toInt()
        val buttons = nodes.filter { it.clickable || it.editable || it.checkable }
        return LineCommands.Screen(
            w, h,
            element = { id -> nodes.firstOrNull { it.id == id }?.let { Triple(it.centerX, it.centerY, it.label) } },
            // A game or drawing has no known buttons, so there is nothing to check a tap against.
            nearButton = { x, y ->
                buttons.isEmpty() || buttons.any { Rect(it.bounds).apply { inset(-reach, -reach) }.contains(x.toInt(), y.toInt()) }
            }
        )
    }

    private fun aiError(msg: String) = when {
        (msg.startsWith("HTTP 401") || msg.startsWith("HTTP 403")) && settingsRepository.settings.value.provider == AiProvider.CHATGPT ->
            "ChatGPT didn't accept the sign-in. Sign in again in Skynomad's settings."
        msg.startsWith("HTTP 401") || msg.startsWith("HTTP 403") -> "The AI service rejected the API key. Check it in Skynomad's settings."
        msg.startsWith("HTTP 429") -> "The AI service says the limit is reached. Try again later."
        msg.startsWith("HTTP") -> "The AI service returned an error: ${msg.take(120)}"
        else -> "I couldn't reach the AI. Check the connection and say \"continue\"."
    }

    internal fun screenSignature(nodes: List<ScreenNode>): Int =
        nodes.map { listOf(it.label, it.viewId, it.checked, it.bounds.flattenToString()) }.hashCode()

    /** Waits until two looks in a row are the same (or 2.5 s pass), then returns that screen's signature. */
    internal suspend fun waitForSettledScreen(): Int {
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

    internal suspend fun <T : Any> waitFor(timeoutMs: Long, find: (List<ScreenNode>) -> T?): T? {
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

        if (plan.actions.any { it.touchesScreen() }) checkScreen()
        // Messages and calls ask for themselves, with the contact name they really found.
        val flagged = plan.isSensitive && settings.confirmSensitive && plan.actions.any { it !is ConfirmsItself && it !is AgentAction.Done } &&
            SafetyGuard.paysDeletesOrSends(plan.sensitiveReason)
        if (flagged) {
            val steps = plan.actions.filterNot { it is AgentAction.Done || it is AgentAction.Wait }
                .joinToString(", then ") { SafetyGuard.summarize(it, nodes) }
            val prompt = SafetyPrompt(
                id = UUID.randomUUID().toString(),
                title = "Review sensitive step",
                reason = plan.sensitiveReason.ifBlank { "Skynomad wants to confirm before acting." },
                actionSummary = steps
            )
            val app = appToAsk(plan.actions.firstOrNull { it.touchesScreen() })
            if (!awaitSafetyApproval(inApp(prompt, app))) return false
            app?.let { granted.add(it) }
            ensureSameTargets(plan.actions, nodes)
        }

        for (action in plan.actions) {
            if (action.touchesScreen()) checkScreen()
            if (settings.confirmSensitive && !flagged) {
                // Earlier actions of this plan may have changed the screen: judge what is there now.
                val current = SkydiveAccessibilityService.instance?.snapshotScreenNodes() ?: nodes
                val check = SafetyGuard.inspect(action, current)
                if (check.needsReview) {
                    val app = appToAsk(action)
                    val ok = awaitSafetyApproval(inApp(SafetyPrompt(UUID.randomUUID().toString(), check.title, check.reason, check.summary), app))
                    if (!ok) return false
                    app?.let { granted.add(it) }
                    ensureSameTargets(listOf(action), current)
                }
            }
            if (!executeSingleAction(action, nodes)) return false
        }
        return true
    }

    /** The app a confirmation should also ask about, so there is one question and not two. */
    private fun appToAsk(action: AgentAction?): String? =
        if (action?.touchesScreen() == true) frontApp().takeIf { needsConsent(it) } else null

    private fun inApp(prompt: SafetyPrompt, app: String?) =
        if (app == null) prompt else prompt.copy(actionSummary = "${prompt.actionSummary} in ${appRules.label(app)}")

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
    internal suspend fun executeSingleAction(action: AgentAction, nodes: List<ScreenNode>): Boolean {
        val speed = settingsRepository.settings.value.actionSpeed
        val a11y = SkydiveAccessibilityService.instance
        val accent = settingsRepository.settings.value.cursorColor
        val turbo = settingsRepository.settings.value.let { it.turbo || !it.alwaysShowCursor }
        beforeAction(action)
        if (action is AgentAction.Swipe || action is AgentAction.SetLevel) {
            nudge = action
            nudgeAt = System.currentTimeMillis()
        }

        when (action) {
            is AgentAction.Tap -> {
                sessionManager.updateState {
                    it.copy(status = AgentStatus.ACTING, statusDetail = action.label.ifBlank { "Tapping" })
                }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, action.label.ifBlank { "Tap" })
                if (!turbo) delay(speed.preClickPauseMs)
                overlayController.pulseClick(action.x, action.y, longPress = false)
                press(action.x, action.y, action.label)
                val logMsg = "Tapped ${action.label.ifBlank { "(${action.x.toInt()},${action.y.toInt()})" }}"
                stepHistory.add(logMsg)
                sessionManager.log("action", logMsg)
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.LongPress -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Long press") }
                moveCursorAwait(action.x, action.y, speed.moveDurationMs, "Hold")
                overlayController.pulseClick(action.x, action.y, longPress = true)
                press(action.x, action.y, action.label, long = true)
                stepHistory.add("Long pressed ${action.label}")
                sessionManager.log("action", "Long pressed ${action.label}")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.Swipe -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = "Scrolling ${action.label}") }
                moveCursorAwait(action.x1, action.y1, speed.moveDurationMs, "Swipe")
                overlayController.drawSwipeTrace(action.x1, action.y1, action.x2, action.y2)
                val swiped = pressChecked(
                    attempt = { a11y?.performSwipe(action.x1, action.y1, action.x2, action.y2, speed.swipeDurationMs) == true },
                    mayRetry = { beforeTouch(); true }
                )
                if (!swiped) {
                    checkScreen()
                    throw StepFailed("I couldn't scroll: the phone didn't accept it.", tryAi = false)
                }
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
                    press(action.x, action.y, "the text box")
                    delay(240L)
                }
                if (action.submit && nodes.any { Regex("message|reply|comment", RegexOption.IGNORE_CASE).containsMatchIn(it.label) }) requireFingerprint("send a message")
                val ok = typeHumanLike(a11y, action.text, action.x, action.y, action.submit, speed)
                if (!ok) {
                    checkScreen()
                    throw StepFailed("I couldn't type: no text field is selected.")
                }
                stepHistory.add("Typed \"${action.text.take(80)}\"")
                sessionManager.log("action", "Typed \"${action.text}\"")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.GlobalNav -> {
                sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = action.kind) }
                val went = pressChecked(
                    attempt = { a11y?.performGlobal(action.kind) == true },
                    mayRetry = { delay(300L); beforeAction(action); true }
                )
                if (!went) {
                    sessionManager.log("action", "FAILED: ${action.kind}")
                    throw StepFailed("I couldn't do \"${action.kind.replace('_', ' ')}\": the phone didn't accept it. I stopped there.", tryAi = false)
                }
                stepHistory.add("Navigated: ${action.kind}")
                sessionManager.log("action", "Global action: ${action.kind}")
                sessionManager.incrementStep()
                delay(speed.postActionDelayMs)
            }

            is AgentAction.OpenApp -> {
                val intent = localRouter.resolveLaunchIntent(action.query)
                if (intent != null) {
                    if (action.fresh) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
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

            is AgentAction.YouTube -> openYouTube(action.query, action.play, speed)

            is AgentAction.Ask -> {
                val answer = askUser(action.question)
                // An app the user names in an answer joins the task.
                scope = scope + scopeFor(answer, "")
                stepHistory.add("Asked \"${action.question}\". The user answered: \"$answer\"")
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

            is AgentAction.Fill -> return fill(action, speed)

            else -> return runSkill(action, speed)
        }
        return true
    }

    internal suspend fun tapNode(node: ScreenNode, label: String, speed: ActionSpeed) {
        moveCursorAwait(node.centerX, node.centerY, speed.moveDurationMs, label)
        delay(speed.preClickPauseMs)
        overlayController.pulseClick(node.centerX, node.centerY)
        press(node.centerX, node.centerY, node.label.ifBlank { label })
    }

    /**
     * Taps [target] until [result] shows up. An opening animation can move the target away from the first tap.
     * Only for taps that are harmless to repeat: never use it for Send.
     */
    internal suspend fun tapUntil(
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
    internal suspend fun launchFresh(app: String) {
        openCheck(packageFor(app))
        val intent = localRouter.resolveLaunchIntent(app) ?: throw StepFailed("$app isn't installed.", tryAi = false)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throw StepFailed("I couldn't open $app.") }
        stepHistory.add("Opened $app")
    }

    /** Records a finished step: spoken at the end, visible to the AI and in the log. */
    internal fun report(outcome: String) {
        outcomes.add(outcome)
        stepHistory.add(outcome)
        sessionManager.log("action", outcome)
        sessionManager.incrementStep()
    }

    internal fun acting(detail: String) = sessionManager.updateState { it.copy(status = AgentStatus.ACTING, statusDetail = detail) }

    /**
     * Asks before something that reaches other people. Follows the "pause before sensitive actions" setting.
     * [app] = an app this also needs permission for: that part is asked whatever the setting says.
     */
    internal suspend fun confirm(title: String, reason: String, summary: String, app: String? = null): Boolean {
        if (!settingsRepository.settings.value.confirmSensitive && app == null) return true
        val approved = awaitSafetyApproval(SafetyPrompt(UUID.randomUUID().toString(), title, reason, summary))
        if (approved && app != null) granted.add(app)
        return approved
    }

    /** Like [confirm], but the text can be corrected by voice first. Returns the final text, or null for "no". */
    internal suspend fun confirmText(title: String, reason: String, text: String, app: String? = null, summary: (String) -> String): String? {
        var current = text
        while (true) {
            editing = current
            edited = null
            val ok = try { confirm(title, reason, summary(current), app) } finally { editing = null }
            if (ok) return current
            current = edited ?: return null
        }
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
        useApp(YOUTUBE)
        tapNode(video, "Play", speed)
        val done = "Playing ${video.label.substringBefore(" - ").take(60)}."
        outcomes.add(done)
        stepHistory.add("Tapped the video \"${video.label.take(60)}\"")
        sessionManager.log("action", done)
    }

    internal suspend fun askUser(question: String): String {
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

    internal suspend fun <T> waitingForUser(block: suspend () -> T): T {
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
                if (!a11y.performTap(iconNode.centerX, iconNode.centerY)) {
                    checkScreen()
                    throw StepFailed("I couldn't tap the $displayName icon. I stopped there.", tryAi = false)
                }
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
    internal suspend fun executeSearchInApp(query: String, submit: Boolean, speed: ActionSpeed) {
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

    internal suspend fun typeHumanLike(
        a11y: SkydiveAccessibilityService?,
        text: String,
        x: Float,
        y: Float,
        submit: Boolean,
        speed: ActionSpeed
    ): Boolean {
        if (a11y == null) return false
        beforeTouch()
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
        if (settingsRepository.settings.value.let { it.turbo || !it.alwaysShowCursor }) return
        suspendCancellableCoroutine { cont ->
            overlayController.moveCursor(x, y, durationMs, label) {
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }

    internal suspend fun awaitSafetyApproval(prompt: SafetyPrompt): Boolean {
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
        if (settingsRepository.settings.value.speakReplies) voiceController.listenForAnswer { submitPrompt(it, fromVoice = true) }
        voiceController.speak("${prompt.actionSummary.trimEnd('?', '.')}? Say yes or no.")
        val approved = waitingForUser { gate.await() }
        if (!approved && edited == null) sessionManager.log("safety", "Cancelled: ${prompt.actionSummary}")
        return approved
    }

    private fun finishIdle(summary: String) {
        val keepReply = summary.isNotBlank() && summary != "Ready"
        unrecorded?.let {
            unrecorded = null
            Usage.finish(it)
            Speed.finish(it, System.currentTimeMillis() - unrecordedSince - waitedForUserMs)
            if (settingsRepository.settings.value.keepLocalTranscript) library.addHistory(it, if (keepReply) summary.take(300) else "Stopped.", ((System.currentTimeMillis() - unrecordedSince) / 1000).toInt())
        }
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
        val NUMBER_WORDS = listOf(
            "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"
        )
        const val MAX_STEPS = 40
        val VISUAL_GOAL = Regex("(?i)\\b(look|see|show|picture|photo|image|video|colou?r|icon|draw|game|map|screen)\\b")
        const val MAX_TASK_MS = 6 * 60_000L
        const val YOUTUBE = "com.google.android.youtube"
        // YouTube describes a result as "Title - 4 minutes, 2 seconds - Go to channel - … - play video"
        val VIDEO_ROW = Regex("play video|\\d+ (?:hours?|minutes?|seconds?)\\b", RegexOption.IGNORE_CASE)
        val AD_ROW = Regex("\\b(?:sponsored|ad|advertisement|play short)\\b", RegexOption.IGNORE_CASE)
    }
}

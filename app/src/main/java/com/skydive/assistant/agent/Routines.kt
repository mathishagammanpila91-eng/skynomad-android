package com.skydive.assistant.agent

import android.content.Intent
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.TaughtStep
import com.skydive.assistant.service.SkydiveAccessibilityService
import java.util.UUID

private val WATCH = Regex("""^(?:watch me(?: do)?|learn this as|teach you)\s*[:,]?\s+(?:how to\s+|the\s+|my\s+)?(.+)$""", RegexOption.IGNORE_CASE)
private val FINISH = Regex("""^(?:done teaching|finished? teaching|stop teaching|save (?:it|that|the routine))$""", RegexOption.IGNORE_CASE)

/** "Watch me ..." and "done teaching". True when [clean] was one of those. */
internal fun SkydiveAgentEngine.teaching(clean: String): Boolean {
    val said = clean.trim(' ', '.', '!')
    if (teacher.active) {
        if (CommandParser.isStop(said)) {
            teacher.cancel()
            return false // "stop" also stops whatever else is going on
        }
        if (!FINISH.matches(said)) return false
        val name = teacher.name.orEmpty()
        val stopped = teacher.stoppedBy
        val missed = teacher.missed
        val steps = teacher.finish()
        answer(
            when {
                stopped != null -> "I didn't save $name. $stopped"
                steps.isEmpty() -> "I didn't see any button presses, so there's nothing to save."
                else -> {
                    library.update { it.copy(routines = it.routines + (name to steps)) }
                    "Saved $name: ${steps.joinToString(", then ") { it.label }}." +
                        (if (missed > 0) " $missed presses had no name, so I left them out." else "") + " Say \"$name\" to run it."
                }
            }
        )
        return true
    }
    val name = WATCH.matchEntire(said)?.groupValues?.get(1)?.lowercase()?.trim() ?: return false
    if (!settingsRepository.settings.value.teachOnce) return false
    if (SkydiveAccessibilityService.instance == null) {
        answer("Turn on Accessibility Screen Control first, so I can see what you press.")
        return true
    }
    stopCurrentTask()
    teacher.start(name)
    answer("I'm watching. Press the buttons for $name, then say \"done teaching\". I only note button names, never what you type.")
    return true
}

private fun SkydiveAgentEngine.answer(text: String) {
    sessionManager.log("agent", text)
    sessionManager.updateState { it.copy(latestReply = text) }
    voiceController.speak(text)
}

/** Repeats the taught presses. Each one goes through the same checks as any other task. */
internal suspend fun SkydiveAgentEngine.runRoutine(name: String, steps: List<TaughtStep>) {
    scope = scope + steps.map { it.app }
    var app = ""
    for (step in steps) {
        if (step.app != app) {
            openCheck(step.app)
            if (frontApp() != step.app || app.isEmpty()) {
                val launch = context.packageManager.getLaunchIntentForPackage(step.app)
                    ?: throw SkydiveAgentEngine.StepFailed("The app for $name isn't installed any more.", tryAi = false)
                start(launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
                waitFor(6_000L) { if (frontApp() == step.app) true else null }
                    ?: throw SkydiveAgentEngine.StepFailed("The app for $name didn't open.", tryAi = false)
                waitForSettledScreen()
            }
            app = step.app
        }
        beforeTouch()
        // The exact name only: a near match could be a different button.
        val node = waitFor(4_000L) { nodes -> nodes.firstOrNull { it.label.trim().take(80).equals(step.label, ignoreCase = true) } }
            ?: throw SkydiveAgentEngine.StepFailed("I couldn't find \"${step.label}\", so I stopped $name there.", tryAi = false)
        val tap = AgentAction.Tap(node.centerX, node.centerY, node.label)
        val check = SafetyGuard.inspect(tap, SkydiveAccessibilityService.instance?.snapshotScreenNodes().orEmpty())
        if (check.needsReview && !awaitSafetyApproval(SafetyPrompt(UUID.randomUUID().toString(), check.title, check.reason, check.summary))) {
            throw Halt("Okay, I stopped $name.")
        }
        executeSingleAction(tap, emptyList())
        waitForSettledScreen()
    }
    throw Halt("Finished $name.")
}

package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.safety.AppRule
import com.skydive.assistant.safety.Fingerprint
import com.skydive.assistant.safety.HandOver
import com.skydive.assistant.safety.TaskScope
import com.skydive.assistant.safety.pressChecked
import com.skydive.assistant.service.SkydiveAccessibilityService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.UUID

/*
 * The app rules, login hand-over and press checks every task goes through.
 * These are enforced here and in the accessibility service, not by what the AI is told.
 */

/** Ends the task and tells the user why. Not a [SkydiveAgentEngine.StepFailed]: nothing may try another way. */
internal class Halt(message: String) : Exception(message)

/** A sign-in, code, card or payment screen: the user's turn. */
internal class HandOverNeeded(val kind: HandOver.Kind) : Exception()

internal fun blockedMessage(app: String) =
    "$app is set to \"Don't allow\", so I stopped. I haven't read or touched it. Do that part yourself."

internal fun neverOpenMessage(app: String) = "I never open $app. Please open it yourself."

internal fun SkydiveAgentEngine.frontApp(): String = SkydiveAccessibilityService.instance?.getActivePackageName().orEmpty()

/** Stops for a "Don't allow" app, or for a screen that asks for a secret or the final payment. */
internal fun SkydiveAgentEngine.checkScreen() {
    val a11y = SkydiveAccessibilityService.instance ?: return
    a11y.blockedApp()?.let { throw Halt(blockedMessage(it)) }
    // Our own screens have an API key box, which is not a sign-in to hand over.
    if (a11y.getActivePackageName() == context.packageName) return
    HandOver.detect(a11y.snapshotScreenNodes(300))?.let { throw HandOverNeeded(it) }
}

/** True when the user has not yet agreed to this app being used in this task. */
internal fun SkydiveAgentEngine.needsConsent(app: String): Boolean {
    if (app.isEmpty() || appRules.isSystemScreen(app)) return false
    if (appRules.isBlocked(app)) throw Halt(blockedMessage(appRules.label(app)))
    if (app in granted) return false
    if (appRules.rule(app) == AppRule.ALLOW && app in scope) {
        granted.add(app)
        return false
    }
    return true
}

/** True when the user's own words did not bring this app into the task. */
internal fun SkydiveAgentEngine.outOfScope(app: String): Boolean {
    if (app.isEmpty() || appRules.isSystemScreen(app)) return false
    if (appRules.isBlocked(app)) throw Halt(neverOpenMessage(appRules.label(app)))
    return app !in scope && app !in granted
}

/** Asks once per app per task before reading, pressing or typing in it. */
internal suspend fun SkydiveAgentEngine.useApp(app: String) {
    if (!needsConsent(app)) return
    val name = appRules.label(app)
    val why = if (app in scope) "$name is set to \"Ask every time\"." else "You didn't mention $name in this task."
    val approved = awaitSafetyApproval(SafetyPrompt(UUID.randomUUID().toString(), "Use $name?", why, "Let me use $name for this"))
    if (!approved) throw Halt("Okay, I didn't use $name.")
    granted.add(app)
}

/** Opening an app the user named needs no question; any other app does. A blocked one is never opened. */
internal suspend fun SkydiveAgentEngine.openCheck(app: String) {
    if (app.isEmpty()) return
    if (appRules.isBlocked(app)) throw Halt(neverOpenMessage(appRules.label(app)))
    if (outOfScope(app)) useApp(app)
}

internal fun SkydiveAgentEngine.packageFor(query: String): String =
    localRouter.resolveLaunchIntent(query)?.let { it.component?.packageName ?: it.`package` ?: if (query.equals("settings", true)) appRules.defaults().settings else null }.orEmpty()

internal fun AgentAction.touchesScreen() = this is AgentAction.Tap || this is AgentAction.LongPress || this is AgentAction.Swipe ||
    this is AgentAction.TypeText || this is AgentAction.TapLabel || this is AgentAction.GoTo || this is AgentAction.Toggle ||
    this is AgentAction.SearchInApp

/** Right before anything on screen is pressed or typed into. */
internal suspend fun SkydiveAgentEngine.beforeTouch() {
    currentCoroutineContext().ensureActive()
    checkScreen()
    useApp(frontApp())
    // The answer to "may I use it?" took time: look again.
    checkScreen()
}

/** Right before an action of any kind. */
internal suspend fun SkydiveAgentEngine.beforeAction(action: AgentAction) {
    currentCoroutineContext().ensureActive()
    when {
        action.touchesScreen() -> beforeTouch()
        action is AgentAction.Summarise || action is AgentAction.AskScreen || (action is AgentAction.Translate && action.text.isBlank()) -> beforeTouch()
        action is AgentAction.GlobalNav && !action.kind.equals("home", true) ->
            SkydiveAccessibilityService.instance?.blockedApp()?.let { throw Halt(blockedMessage(it)) }
        action is AgentAction.OpenApp -> openCheck(packageFor(action.query))
        action is AgentAction.OpenAppViaCursor -> openCheck(packageFor(action.query))
        action is AgentAction.OpenSettings -> openCheck(appRules.defaults().settings)
        action is AgentAction.YouTube -> openCheck(appRules.defaults().youtube)
    }
}

/** One fingerprint covers the next minute of the same task: a call is often two or three presses. */
internal suspend fun SkydiveAgentEngine.requireFingerprint(what: String) {
    if (!settingsRepository.settings.value.fingerprintSend) return
    if (System.currentTimeMillis() - unlockedAt < 60_000L) return
    if (!Fingerprint.hasLock(context)) throw Halt("Set a screen lock or fingerprint on this phone first. I didn't $what.")
    SkydiveAccessibilityService.instance?.ignoreTouches(65_000L)
    acting("Waiting for your fingerprint")
    val ok = try { Fingerprint.ask(context, what) } finally { SkydiveAccessibilityService.instance?.ignoreTouches(1_500L) }
    if (!ok) throw Halt("I didn't get your fingerprint, so I didn't $what.")
    unlockedAt = System.currentTimeMillis()
    // Wait for the app underneath to come back before touching it.
    waitFor(3_000L) { if (frontApp() != context.packageName) true else null }
    delay(400L)
}

/** A tap or long press that is checked: repeated once only when harmless, otherwise reported. */
internal suspend fun SkydiveAgentEngine.press(x: Float, y: Float, label: String, long: Boolean = false) {
    val a11y = SkydiveAccessibilityService.instance
        ?: throw SkydiveAgentEngine.StepFailed("Turn on Accessibility Screen Control for Skynomad so I can use the screen.", tryAi = false)
    beforeTouch()
    fun under() = SafetyGuard.labelAt(a11y.snapshotScreenNodes(), x, y).ifBlank { label }
    val name = under()
    if (settingsRepository.settings.value.fingerprintSend && (Fingerprint.isSendOrCall(name) || Fingerprint.isSendOrCall(label))) {
        requireFingerprint("press ${name.take(40)}")
        beforeTouch()
        if (under() != name) throw SkydiveAgentEngine.StepFailed("The screen changed while you were unlocking, so I didn't press anything.", tryAi = false)
    }
    val landed = pressChecked(
        attempt = { a11y.performTap(x, y, if (long) 620L else 65L) },
        mayRetry = {
            delay(300L)
            beforeTouch()
            val now = a11y.snapshotScreenNodes()
            SafetyGuard.labelAt(now, x, y).ifBlank { label } == name && SafetyGuard.mayRepeat(label, now, x, y)
        }
    )
    if (!landed) {
        checkScreen()
        val what = if (long) "long press" else "tap"
        val why = if (frontApp().let { "permissioncontroller" in it || "packageinstaller" in it }) "That box is Android's own, so press it yourself." else "The phone didn't accept it."
        sessionManager.log("action", "FAILED to $what ${name.take(60)}")
        throw SkydiveAgentEngine.StepFailed("I couldn't $what ${name.take(60).ifBlank { "that spot" }}. $why I stopped there.", tryAi = false)
    }
}

internal fun SkydiveAgentEngine.scopeFor(goal: String, front: String): Set<String> =
    TaskScope.packagesFor(goal, appRules.scopeApps(), appRules.defaults(), if (front.isNotEmpty() && !appRules.isSystemScreen(front)) front else "")

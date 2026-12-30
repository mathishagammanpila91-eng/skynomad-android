package com.skydive.assistant

import android.app.Application
import com.skydive.assistant.agent.SkydiveAgentEngine
import com.skydive.assistant.data.Library
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import com.skydive.assistant.overlay.OverlayController
import com.skydive.assistant.safety.AppRules
import com.skydive.assistant.service.ScreenCaptureManager
import com.skydive.assistant.service.TaskNotifier
import com.skydive.assistant.service.UpdateChecker
import com.skydive.assistant.voice.VoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class SkydiveApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var sessionManager: SessionManager
        private set
    lateinit var library: Library
        private set
    val teacher = com.skydive.assistant.agent.Teacher()
    lateinit var appRules: AppRules
        private set
    lateinit var screenCaptureManager: ScreenCaptureManager
        private set
    lateinit var overlayController: OverlayController
        private set
    lateinit var voiceController: VoiceController
        private set
    lateinit var agentEngine: SkydiveAgentEngine
        private set

    /** Opens the connection to the AI ahead of the first command. */
    fun warmUp() = agentEngine.visionClient.warm(settingsRepository.settings.value)

    override fun onCreate() {
        super.onCreate()
        instance = this
        Names.load(this)
        Usage.load(this)
        settingsRepository = SettingsRepository(this)
        sessionManager = SessionManager()
        library = Library(this)
        appRules = AppRules(this)
        screenCaptureManager = ScreenCaptureManager(this, sessionManager)
        overlayController = OverlayController(this, settingsRepository, sessionManager)
        voiceController = VoiceController(this, settingsRepository, sessionManager)
        agentEngine = SkydiveAgentEngine(
            context = this,
            settingsRepository = settingsRepository,
            sessionManager = sessionManager,
            overlayController = overlayController,
            screenCaptureManager = screenCaptureManager,
            voiceController = voiceController,
            library = library,
            appRules = appRules
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        // Hands-free waits for "Hey Skynomad" whenever the floating bar is open and nobody is talking to it.
        scope.launch {
            combine(settingsRepository.settings, sessionManager.state) { s, st -> s.wakeWord && st.isOverlayActive && !st.isConversationActive }
                .distinctUntilChanged()
                .collect { on ->
                    if (on) voiceController.startStandby { agentEngine.submitPrompt(it, fromVoice = true) } else voiceController.stopStandby()
                }
        }
        TaskNotifier(this).follow(scope, sessionManager.state)
        scope.launch(Dispatchers.IO) { UpdateChecker.daily(this@SkydiveApp) }
        overlayController.bindCallbacks(
            onSubmitPrompt = { prompt -> agentEngine.submitPrompt(prompt) },
            onToggleMic = { voiceController.toggleListening { finalText -> agentEngine.submitPrompt(finalText, fromVoice = true) } },
            onStopTask = { agentEngine.stopCurrentTask(userInitiated = true) },
            onClearAnnotations = {
                sessionManager.clearAnnotations()
                overlayController.hideSafetyPrompt()
            },
            onApproveSafety = { agentEngine.approveSafetyPrompt() },
            onCancelSafety = { agentEngine.cancelSafetyPrompt() },
            onResumeAfterTakeover = { agentEngine.resumeAfterTakeover() },
            onCycleMode = {
                settingsRepository.update { s ->
                    val next = when (s.executionMode) {
                        com.skydive.assistant.data.ExecutionMode.DO_IT -> com.skydive.assistant.data.ExecutionMode.GUIDE_ME
                        com.skydive.assistant.data.ExecutionMode.GUIDE_ME -> com.skydive.assistant.data.ExecutionMode.HYBRID
                        com.skydive.assistant.data.ExecutionMode.HYBRID -> com.skydive.assistant.data.ExecutionMode.DO_IT
                    }
                    s.copy(executionMode = next)
                }
            },
            onMinimizeToggle = {
                sessionManager.updateState { it.copy(isMinimized = !it.isMinimized) }
            },
            onCloseOverlay = {
                agentEngine.stopCurrentTask(userInitiated = true)
                com.skydive.assistant.service.SkydiveOverlayService.stop(this)
            }
        )
    }

    companion object {
        @Volatile
        lateinit var instance: SkydiveApp
            private set
    }
}

package com.skydive.assistant

import android.app.Application
import com.skydive.assistant.agent.SkydiveAgentEngine
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import com.skydive.assistant.overlay.OverlayController
import com.skydive.assistant.service.ScreenCaptureManager
import com.skydive.assistant.voice.VoiceController

class SkydiveApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var sessionManager: SessionManager
        private set
    lateinit var screenCaptureManager: ScreenCaptureManager
        private set
    lateinit var overlayController: OverlayController
        private set
    lateinit var voiceController: VoiceController
        private set
    lateinit var agentEngine: SkydiveAgentEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
        sessionManager = SessionManager()
        screenCaptureManager = ScreenCaptureManager(this, sessionManager)
        overlayController = OverlayController(this, settingsRepository, sessionManager)
        voiceController = VoiceController(this, settingsRepository, sessionManager)
        agentEngine = SkydiveAgentEngine(
            context = this,
            settingsRepository = settingsRepository,
            sessionManager = sessionManager,
            overlayController = overlayController,
            screenCaptureManager = screenCaptureManager,
            voiceController = voiceController
        )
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

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.skydive.assistant

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import android.os.BatteryManager
import android.content.IntentFilter
import android.content.Intent
import android.content.Context
import android.content.BroadcastReceiver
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
    fun warmUp() {
        val settings = settingsRepository.settings.value
        if (settings.piperSpeak && settings.speakReplies) voiceController.piper.prepare()
        agentEngine.visionClient.warm(settings)
    }

    private fun lowBattery(): StateFlow<Boolean> {
        val low = MutableStateFlow(false)
        fun read(intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            low.value = isLowBattery(level, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = read(intent)
        }
        // Sent by the system only; the current state comes back at once.
        registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::read)
        return low
    }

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
            combine(settingsRepository.settings, sessionManager.state, lowBattery()) { s, st, low ->
                // The wake word keeps the mic open, so it pauses while the battery is low.
                s.wakeWord && !low && st.isOverlayActive && !st.isConversationActive
            }
                .distinctUntilChanged()
                // The sensors are only watched while it would be listening.
                .flatMapLatest { wanted -> if (wanted) covered(this@SkydiveApp).map { !it } else flowOf(false) }
                .distinctUntilChanged()
                .collect { on ->
                    if (on) voiceController.startStandby { agentEngine.submitPrompt(it, fromVoice = true) } else voiceController.stopStandby()
                }
        }
        TaskNotifier(this).follow(scope, sessionManager.state)
        scope.launch(Dispatchers.IO) { UpdateChecker.daily(this@SkydiveApp) }
        scope.launch(Dispatchers.IO) { Housekeeping.weekly(this@SkydiveApp, library) }
        overlayController.bindCallbacks(
            onSubmitPrompt = { prompt -> agentEngine.submitPrompt(prompt) },
            onToggleMic = { voiceController.toggleListening { finalText -> agentEngine.submitPrompt(finalText, fromVoice = true) } },
            onStopTask = { agentEngine.stopCurrentTask(userInitiated = true) },
            onAskScreen = {
                // Open the mic first, so the question can simply be spoken.
                if (!sessionManager.state.value.isConversationActive) {
                    voiceController.toggleListening { finalText -> agentEngine.submitPrompt(finalText, fromVoice = true) }
                }
                agentEngine.submitPrompt("ask about this screen")
            },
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

internal fun isLowBattery(level: Int, pluggedIn: Boolean) = !pluggedIn && level <= 15

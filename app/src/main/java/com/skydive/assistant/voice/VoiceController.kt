package com.skydive.assistant.voice

import com.skydive.assistant.Speed
import com.skydive.assistant.agent.firstSentence
import android.net.NetworkCapabilities
import android.net.ConnectivityManager
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.Names
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.skydive.assistant.service.SkydiveAccessibilityService
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.skydive.assistant.agent.CommandParser
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import java.util.Locale
import java.util.UUID

/**
 * Full-duplex-style continuous conversation controller:
 * - Tap the waveform/speak button once to enter Live Conversation Mode.
 * - Joins phrases split by a pause into one command, because many recognizers ignore the requested silence length.
 * - Quietly re-arms listening on silence/no-match instead of failing or stopping.
 * - Stays on while a task runs, so "stop" and corrections work mid-task.
 * - Recovers from network/audio errors with a growing delay instead of ending the conversation.
 * - Pauses microphone while TTS is speaking, then automatically resumes listening on utterance completion.
 * - Tap again (or Stop) to exit conversation mode.
 */
class VoiceController(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val sessionManager: SessionManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile
    private var isSpeaking = false

    private var onFinalCallback: ((String) -> Unit)? = null
    private var conversationActive = false
    private var failureCount = 0
    private var useDefaultLanguage = false
    private var lastLanguage = ""

    /** Hands-free: listening only for "Hey Skynomad"; everything else that is heard is dropped. */
    private var standby = false
    private var wokenByVoice = false
    private var awakeUntil = 0L
    private var onDeviceFailed = false
    private var rearmRunnable: Runnable? = null

    /** What has been said so far, while the user is still talking. */
    var onPartial: ((String) -> Unit)? = null

    val ear = WhisperEar(context)
    private val fish = FishEar()
    private val groq = GroqEar()
    private val azure = AzureEar()
    private val google = GoogleEar()
    val piper = PiperVoice(context)
    private val noise = NoiseFilter(context)
    val taught = HeardWords.Memory(context.getSharedPreferences("skynomad_heard_v1", Context.MODE_PRIVATE))
    /** Which engine wrote out the last phrase. */
    @Volatile private var engine = "Android"
    val lock = VoiceLock(context)
    private val locked get() = settingsRepository.settings.value.voiceLock
    private var whisperFailed = false

    /** Contact and app names, so the recognizer is more likely to hear them right. */
    @Volatile private var names: List<String> = emptyList()
    private var namesLoadedAt = 0L

    /** Phrases of the current command so far, and the live text of the phrase being spoken now. */
    private var heard = ""
    private var livePartial = ""
    private val submitHeard = Runnable {
        val command = CommandParser.joinSpeech(heard, livePartial)
        clearHeard()
        stayAwake()
        stopInternal(resetStatus = false)
        sessionManager.updateState { it.copy(voiceAmplitude = 0f, partialTranscript = "", heard = if (command.isEmpty() || SkydiveAccessibilityService.handsOff) "" else "\"$command\" ($engine)") }
        if (command.isNotEmpty()) onFinalCallback?.invoke(command)
    }

    private fun clearHeard() {
        mainHandler.removeCallbacks(submitHeard)
        heard = ""
        livePartial = ""
    }

    private fun submitAfter(delayMs: Long) {
        mainHandler.removeCallbacks(submitHeard)
        mainHandler.postDelayed(submitHeard, delayMs)
    }

    /** The recognizer ended a phrase. The user may only be pausing, so keep listening before acting on it. */
    private fun onPhrase(spoken: String) {
        var text = spoken
        if (standby) {
            livePartial = ""
            text = CommandParser.afterWakeWord(spoken) ?: return scheduleRearm(200L)
            // The wake word is heard by the phone, which gives no audio to check: ask for the command again.
            if (locked) text = ""
            standby = false
            wokenByVoice = true
            stayAwake()
            sessionManager.updateState { it.copy(isConversationActive = true) }
            if (text.isBlank()) {
                showVoiceStatus("Yes? I'm listening")
                startListeningInternal()
                return
            }
        }
        val answering = sessionManager.state.value.status == AgentStatus.CONFIRMING
        val stop = CommandParser.isStop(text)
        heard = if (stop) text else CommandParser.joinSpeech(heard, text)
        livePartial = ""
        if (stop || (answering && CommandParser.yesNo(heard) != null)) {
            submitAfter(0L)
            return
        }
        sessionManager.updateState { it.copy(voiceAmplitude = 0f, partialTranscript = heard) }
        submitAfter(CommandParser.pauseAllowanceMs(heard))
        startListeningInternal()
    }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val spotter = Spotter(context)
    private var spotterFailed = false
    private val live = LiveWords(context)

    /** What is being said now, so its own words can't cut it off. */
    private var saying = ""

    /** "Hey Skynomad", heard by the built-in model. */
    private fun woken() {
        standby = false
        wokenByVoice = true
        stayAwake()
        sessionManager.updateState { it.copy(isConversationActive = true) }
        showVoiceStatus("Yes? I'm listening")
        startListeningInternal()
    }

    /**
     * While it speaks, "stop" or "Hey Skynomad" cuts it off and opens the microphone. That is all it
     * does: nothing is approved or stopped until the next words are heard.
     */
    private fun listenForInterruption() {
        if (!settingsRepository.settings.value.interrupt || !conversationActive || !hasMic()) return
        spotter.start(talkingOver = true, onWord = { word ->
            if (word == "stop" && saying.contains("stop", ignoreCase = true)) return@start
            mainHandler.post {
                if (!isSpeaking) return@post
                spotter.stop()
                fishVoiceOut.cancel()
                runCatching { tts?.stop() }
                spokenEarly = null
                mainHandler.removeCallbacks(speechWatchdog)
                isSpeaking = false
                if (standby) woken() else {
                    stayAwake()
                    startListeningInternal()
                }
            }
        }, onFailed = {})
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED


    @Volatile private var thinkingSince = 0L

    /** Some recognizers silently die without any callback: start over if nothing is heard from them. */
    private val listenWatchdog = Runnable {
        stopInternal(resetStatus = false)
        scheduleRearm(200L)
    }

    /** Some speech engines never report completion, which would keep the mic muted forever. */
    private val speechWatchdog = Runnable { onSpeechFinished() }

    private fun feedWatchdog() {
        mainHandler.removeCallbacks(listenWatchdog)
        mainHandler.postDelayed(listenWatchdog, 20_000L)
    }

    private fun onSpeechFinished() {
        spotter.stop()
        mainHandler.removeCallbacks(speechWatchdog)
        isSpeaking = false
        stayAwake()
        resumeConversationIfActive()
    }

    /** The mic now runs during tasks too, so it may only show its own status when nothing else is going on. */
    private fun showVoiceStatus(detail: String) {
        sessionManager.updateState {
            when (it.status) {
                AgentStatus.IDLE, AgentStatus.LISTENING, AgentStatus.ERROR -> if (standby) it.copy(status = AgentStatus.IDLE, statusDetail = "Say \"Hey Skynomad\"") else
                    it.copy(status = AgentStatus.LISTENING, statusDetail = detail)
                else -> it
            }
        }
    }

    init {
        mainHandler.post {
            runCatching {
                tts = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        tts?.language = Locale.getDefault()
                        runCatching { femaleVoice()?.let { tts?.voice = it } }
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                isSpeaking = true
                            }

                            override fun onDone(utteranceId: String?) {
                                utteranceOver(utteranceId)
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                utteranceOver(utteranceId)
                            }
                        })
                        ttsReady = true
                    }
                }
            }
        }
    }

    fun musicPlaying(): Boolean = audioManager.isMusicActive

    fun isConversationActive(): Boolean = conversationActive && !standby

    private fun stayAwake() { awakeUntil = System.currentTimeMillis() + AWAKE_MS }

    /** Waits for "Hey Skynomad". The conversation ends by itself after a quiet while and comes back here. */
    fun startStandby(onFinalResult: (String) -> Unit) {
        if (conversationActive) return
        onFinalCallback = onFinalResult
        conversationActive = true
        standby = true
        failureCount = 0
        startListeningInternal()
    }

    /** A yes-or-no question is about to be asked, so the mic has to open after it even if nobody was talking. */
    fun listenForAnswer(onFinalResult: (String) -> Unit) {
        if (conversationActive && !standby) return
        onFinalCallback = onFinalResult
        conversationActive = true
        standby = false
        failureCount = 0
        // Ends by itself after a quiet while, and "Hey Skynomad" takes over again.
        wokenByVoice = true
        stayAwake()
        sessionManager.updateState { it.copy(isConversationActive = true) }
    }

    fun stopStandby() {
        if (standby) stopConversation()
    }

    fun toggleListening(onFinalResult: (String) -> Unit) {
        if (standby) {
            startConversation(onFinalResult)
        } else if (conversationActive && !sessionManager.state.value.isListening && !isSpeaking && audioManager.isMusicActive) {
            startListeningInternal() // held back because music is playing: a tap means "listen now"
        } else if (conversationActive || sessionManager.state.value.isListening) {
            stopConversation()
        } else {
            startConversation(onFinalResult)
        }
    }

    fun startConversation(onFinalResult: (String) -> Unit) {
        SkydiveApp.instance.warmUp()
        onFinalCallback = onFinalResult
        conversationActive = true
        standby = false
        wokenByVoice = false
        failureCount = 0
        sessionManager.updateState { it.copy(isConversationActive = true) }
        startListeningInternal()
    }

    fun stopConversation() {
        conversationActive = false
        standby = false
        wokenByVoice = false
        rearmRunnable?.let { mainHandler.removeCallbacks(it) }
        rearmRunnable = null
        mainHandler.post {
            clearHeard()
            fishVoiceOut.cancel()
            spokenEarly = null
            runCatching { tts?.stop() }
            mainHandler.removeCallbacks(speechWatchdog)
            isSpeaking = false
            stopInternal(resetStatus = true)
            sessionManager.updateState {
                it.copy(isConversationActive = false, isListening = false, voiceAmplitude = 0f, partialTranscript = "")
            }
        }
    }

    fun resumeConversationIfActive() {
        if (!conversationActive) return
        if (isSpeaking) return
        if (sessionManager.state.value.isListening) return
        scheduleRearm(260L)
    }

    private fun scheduleRearm(delayMs: Long) {
        rearmRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!conversationActive || isSpeaking) return@Runnable
            val status = sessionManager.state.value.status
            val waitingForAnswer = status == AgentStatus.CONFIRMING
            val quiet = status == AgentStatus.IDLE || status == AgentStatus.LISTENING || status == AgentStatus.ERROR
            if (wokenByVoice && quiet && heard.isEmpty() && System.currentTimeMillis() > awakeUntil) return@Runnable stopConversation()
            if (audioManager.isMusicActive && !waitingForAnswer) {
                // Song lyrics must not become commands: check again shortly.
                showVoiceStatus("Audio playing · tap waveform to talk")
                scheduleRearm(1_000L)
            } else {
                startListeningInternal()
            }
        }
        rearmRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun startListeningInternal() {
        mainHandler.post {
            if (!conversationActive || isSpeaking) return@post

            if (!hasMic()) {
                conversationActive = false
                val msg = "Microphone permission needed. Open Skynomad and enable Microphone."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        isConversationActive = false,
                        isListening = false,
                        status = AgentStatus.ERROR,
                        statusDetail = "Mic permission required",
                        latestReply = msg
                    )
                }
                return@post
            }

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                conversationActive = false
                val msg = "Voice recognition unavailable on this device. Tap the keyboard icon to type."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        isConversationActive = false,
                        isListening = false,
                        status = AgentStatus.ERROR,
                        statusDetail = "STT unavailable",
                        latestReply = msg
                    )
                }
                return@post
            }

            stopInternal(resetStatus = false)
            loadNames()

            if (standby && settingsRepository.settings.value.builtInWake && !spotterFailed) {
                spotter.start(
                    talkingOver = false,
                    onWord = { word -> mainHandler.post { if (word == "wake" && standby && conversationActive) woken() } },
                    // Android's recognizer takes over if the built-in one can't run.
                    onFailed = { mainHandler.post { spotterFailed = true; scheduleRearm(300L) } }
                )
                showVoiceStatus("Say \"Hey Skynomad\"")
                return@post
            }

            // On a weak signal Whisper, on the phone, is quicker than waiting for the upload.
            val online = onlineEngine().let { it != null && !(ear.ready() && weakSignal()) }
            if (!standby && locked && !(lock.ready() && ear.ready())) {
                voiceUnavailable("\"Only my voice\" is on, but Whisper or your voice print is missing. Type instead, or fix it in Settings.")
                return@post
            }
            if (!standby && (locked || online || (!whisperFailed && settingsRepository.settings.value.run { whisper || fishVoice || groq || this.azure || this.google } && ear.ready()))) {
                listenWithWhisper(online)
                return@post
            }

            // Hands-free listens for hours, so it stays on the phone wherever Android can do that.
            val onDevice = standby && !onDeviceFailed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            val sr = try {
                if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
            } catch (e: Throwable) {
                conversationActive = false
                val msg = "Could not start voice engine: ${e.message ?: "error"}. Use keyboard typing."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        isConversationActive = false,
                        isListening = false,
                        status = AgentStatus.ERROR,
                        latestReply = msg
                    )
                }
                return@post
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (recognizer !== sr) return
                    feedWatchdog()
                    sessionManager.updateState { it.copy(isListening = true, partialTranscript = heard) }
                    showVoiceStatus(if (heard.isEmpty()) "Listening… speak naturally" else "Go on, I'm listening…")
                }

                override fun onBeginningOfSpeech() {
                    if (recognizer !== sr) return
                    failureCount = 0
                    feedWatchdog()
                    if (heard.isNotEmpty()) submitAfter(STILL_SPEAKING_MS)
                    showVoiceStatus("Hearing you…")
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    sessionManager.updateState { it.copy(voiceAmplitude = norm) }
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    sessionManager.updateState { it.copy(voiceAmplitude = 0.14f) }
                    showVoiceStatus("Processing speech…")
                }

                override fun onError(error: Int) {
                    if (recognizer !== sr) return // late callback from a recognizer we already replaced
                    val partial = livePartial
                    livePartial = ""
                    stopInternal(resetStatus = false)

                    // If we already got a partial phrase before timeout/no-match, execute it!
                    if (partial.isNotEmpty() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        onPhrase(partial)
                        return
                    }

                    if (onDevice && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        onDeviceFailed = true
                        return scheduleRearm(300L)
                    }

                    // In continuous conversation mode only a missing permission or language ends listening.
                    if (conversationActive && settingsRepository.settings.value.continuousListening) {
                        sessionManager.updateState { it.copy(voiceAmplitude = 0f, partialTranscript = heard) }
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                failureCount = 0
                                showVoiceStatus("Listening…")
                                scheduleRearm(220L)
                                return
                            }
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Unit
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> if (!useDefaultLanguage) {
                                useDefaultLanguage = true
                                scheduleRearm(300L)
                                return
                            }
                            else -> {
                                val wait = CommandParser.micRetryDelayMs(failureCount++)
                                if (failureCount > 1) {
                                    showVoiceStatus(
                                        when (error) {
                                            SpeechRecognizer.ERROR_NETWORK,
                                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "No connection for voice · retrying"
                                            SpeechRecognizer.ERROR_AUDIO -> "Microphone in use · retrying"
                                            else -> "Reconnecting voice…"
                                        }
                                    )
                                }
                                scheduleRearm(wait)
                                return
                            }
                        }
                    }

                    val message = when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied. Enable it in Settings."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice needs a network connection (or offline speech pack)."
                        SpeechRecognizer.ERROR_AUDIO -> "Microphone busy with another app."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Speech language pack unavailable."
                        else -> "Voice paused. Tap waveform to resume or type."
                    }

                    conversationActive = false
                    sessionManager.log("agent", message)
                    sessionManager.updateState {
                        it.copy(
                            isConversationActive = false,
                            isListening = false,
                            voiceAmplitude = 0f,
                            partialTranscript = "",
                            status = if (it.status == AgentStatus.LISTENING) AgentStatus.IDLE else it.status,
                            statusDetail = "Tap waveform to speak",
                            latestReply = message
                        )
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (recognizer !== sr) return
                    failureCount = 0
                    engine = "Android"
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull { standby && CommandParser.afterWakeWord(it) != null }
                        ?: VoiceMatch.best(matches.orEmpty(), names)
                    val phrase = text.ifEmpty { livePartial }

                    livePartial = ""
                    stopInternal(resetStatus = false)
                    if (phrase.isNotEmpty()) {
                        onPhrase(phrase)
                    } else if (conversationActive) {
                        scheduleRearm(240L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (recognizer !== sr) return
                    feedWatchdog()
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        livePartial = partial
                        if (heard.isNotEmpty()) submitAfter(STILL_SPEAKING_MS)
                        if (!standby) {
                            val soFar = CommandParser.joinSpeech(heard, partial)
                            sessionManager.updateState { it.copy(partialTranscript = soFar) }
                            onPartial?.invoke(soFar)
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            // Sinhala was removed in 1.5: a phone that had it selected goes back to its own language.
            val chosen = settingsRepository.settings.value.voiceLanguage.takeUnless { it.startsWith("si") }.orEmpty()
            if (chosen != lastLanguage) {
                lastLanguage = chosen
                useDefaultLanguage = false
            }
            // "Hey Skynomad" is English whatever language the commands are in.
            val language = if (standby) "en-US" else chosen.ifEmpty { Locale.getDefault().toLanguageTag() }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                if (!useDefaultLanguage) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L) // longer pauses are joined by onPhrase
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(listOf("Hey Skynomad") + names.take(500)))
                }
            }

            recognizer = sr
            feedWatchdog()
            runCatching {
                sr.startListening(intent)
            }.onFailure { e ->
                conversationActive = false
                val msg = "Failed to open microphone: ${e.message ?: "error"}"
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(isConversationActive = false, isListening = false, status = AgentStatus.ERROR, latestReply = msg)
                }
            }
        }
    }

    /**
     * The online engine this phrase may go to, or null: none switched on or keyed, or the user is
     * signing in or paying, or has a "Don't allow" app open.
     */
    private fun onlineEngine(): String? {
        val s = settingsRepository.settings.value
        if (SkydiveAccessibilityService.handsOff || SkydiveAccessibilityService.instance?.blockedApp() != null || !online()) return null
        return when {
            s.groq && s.groqKey.isNotBlank() && !groq.resting() -> "Groq"
            s.azure && hasAzure() && !azure.resting() -> "Azure"
            s.google && s.googleKey.isNotBlank() && !google.resting() -> "Google"
            s.fishVoice && canFish() && !fish.resting() -> "Online"
            else -> null
        }
    }

    private fun hasAzure() = settingsRepository.settings.value.let { it.azureKey.isNotBlank() && Azure.region(it.azureRegion) != null }

    private fun azureHears(samples: FloatArray): String? {
        val s = settingsRepository.settings.value
        return azure.transcribe(samples, s.azureKey, s.azureRegion, s.voiceLanguage.ifEmpty { Locale.getDefault().toLanguageTag() })
    }

    private fun googleHears(samples: FloatArray): String? {
        val s = settingsRepository.settings.value
        return google.transcribe(samples, s.googleKey, s.voiceLanguage.ifEmpty { Locale.getDefault().toLanguageTag() }, appHints())
    }

    private fun canFish() = settingsRepository.settings.value.let { it.apiKey.isNotBlank() && it.baseUrl.toHttpUrlOrNull()?.host == "openrouter.ai" }

    /** App names to tell Groq about. Blocked apps are left out: which bank you use is nobody's business. */
    private fun appHints(): List<String> = Names.apps(context).filter { !SkydiveApp.instance.appRules.isBlocked(it.packageName) }.map { it.label }

    private fun online(): Boolean {
        val network = context.getSystemService(ConnectivityManager::class.java)
        return network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun weakSignal(): Boolean {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return true
        return isWeak(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), caps.linkUpstreamBandwidthKbps)
    }

    private fun voiceUnavailable(message: String) {
        conversationActive = false
        stopInternal(resetStatus = false)
        sessionManager.log("agent", message)
        sessionManager.updateState { it.copy(isConversationActive = false, isListening = false, status = AgentStatus.ERROR, latestReply = message) }
    }

    /** One sentence for teaching the owner's voice. [done] gets an empty array if nothing was heard. */
    fun recordSample(filtered: Boolean = false, done: (FloatArray) -> Unit) {
        stopConversation()
        var heard = FloatArray(0)
        // Posted so it starts after the stop above, which is posted too and would cancel this recording.
        mainHandler.post {
            ear.listen("en", onSpeech = {}, onLevel = {}, onThinking = {}, online = { heard = it; "" }, filter = noise.takeIf { filtered }) { mainHandler.post { done(heard) } }
        }
    }

    /**
     * The user says [meant]. Every engine that can take a recording writes it out, what each got
     * wrong is remembered, and [done] gets a line about each.
     */
    fun teach(meant: String, done: (String) -> Unit) {
        recordSample(filtered = settingsRepository.settings.value.noiseCancel) { samples ->
            if (samples.isEmpty()) return@recordSample done("I didn't hear anything. Try again.")
            Thread {
                val s = settingsRepository.settings.value
                val language = language()
                val apps = Names.apps(context).map { it.label }
                val heard = buildList {
                    if (canFish()) add("Online" to fish.transcribe(samples, s.apiKey))
                    if (s.groqKey.isNotBlank()) add("Groq" to groq.transcribe(samples, s.groqKey, language, appHints()))
                    if (hasAzure()) add("Azure" to azureHears(samples))
                    if (s.googleKey.isNotBlank()) add("Google" to googleHears(samples))
                    if (ear.ready()) add("On phone" to runCatching { ear.transcribe(samples, language) }.getOrNull())
                }
                val lines = heard.map { (name, text) ->
                    when {
                        text == null -> "$name: no answer"
                        HeardWords.norm(text) == HeardWords.norm(meant) -> "$name: got it right"
                        taught.learn(text, meant, apps) -> "$name: heard \"$text\". Remembered."
                        else -> "$name: heard \"$text\". Not remembered, as it could mean something else."
                    }
                }
                mainHandler.post { done(if (lines.isEmpty()) "Set up an online or on-phone engine first. Android's can't be tested this way." else lines.joinToString("\n")) }
            }.start()
        }
    }

    private fun language(): String {
        val chosen = settingsRepository.settings.value.voiceLanguage.takeUnless { it.startsWith("si") }.orEmpty()
        return chosen.ifEmpty { Locale.getDefault().toLanguageTag() }.substringBefore('-')
    }

    private fun listenWithWhisper(online: Boolean) {
        val language = language()
        val use = if (online) onlineEngine() else null
        engine = "On phone"
        sessionManager.updateState { it.copy(isListening = true, partialTranscript = heard) }
        showVoiceStatus(if (heard.isEmpty()) "Listening… speak naturally" else "Go on, I'm listening…")
        // Shown only; English only, like the model.
        val showLive = settingsRepository.settings.value.liveWords && language == "en" && !SkydiveAccessibilityService.handsOff
        live.end()
        ear.listen(
            language,
            onSpeech = {
                // Connects to the AI while the words are still being spoken.
                SkydiveApp.instance.warmUp()
                mainHandler.post { mainHandler.removeCallbacks(submitHeard); showVoiceStatus("Hearing you…") }
            },
            onLevel = { level -> sessionManager.updateState { it.copy(voiceAmplitude = level) } },
            onThinking = {
                thinkingSince = System.currentTimeMillis()
                mainHandler.post { showVoiceStatus("Working out the words…") }
            },
            onChunk = if (!showLive) null else { chunk ->
                val words = live.add(chunk)
                if (words.isNotEmpty() && !SkydiveAccessibilityService.handsOff) {
                    val soFar = CommandParser.joinSpeech(heard, words)
                    sessionManager.updateState { it.copy(partialTranscript = soFar) }
                    mainHandler.post { onPartial?.invoke(soFar) }
                }
            },
            filter = noise.takeIf { settingsRepository.settings.value.noiseCancel },
            online = if (use == null) null else { samples ->
                // Asked again: a sign-in screen may have appeared while the user was speaking.
                if (SkydiveAccessibilityService.handsOff) null else if (use == "Groq") {
                    groq.transcribe(samples, settingsRepository.settings.value.groqKey, language, appHints())?.also { engine = use }
                } else if (use == "Azure") {
                    azureHears(samples)?.also { engine = use }
                } else if (use == "Google") {
                    googleHears(samples)?.also { engine = use }
                } else {
                    val key = settingsRepository.settings.value.apiKey
                    fish.transcribe(samples, key) ?: if (!fish.lostConnection || ear.ready()) null else {
                        // No Whisper to take over: hold the recording a moment and send it again,
                        // so the words don't have to be repeated. It stays in memory only.
                        mainHandler.post { showVoiceStatus("Connection dropped · trying again") }
                        Thread.sleep(2_000L)
                        if (SkydiveAccessibilityService.handsOff) null else fish.transcribe(samples, key)
                    }.also { if (it != null) engine = use }
                }
            },
            isUser = if (locked) lock::isOwner else null,
            onRejected = {
                mainHandler.post {
                    stopInternal(resetStatus = false)
                    showVoiceStatus("That didn't sound like you")
                    scheduleRearm(600L)
                }
            },
            onText = { text ->
                live.end()
                if (!text.isNullOrEmpty()) Speed.heard(System.currentTimeMillis() - thinkingSince, engine)
                mainHandler.post {
                    stopInternal(resetStatus = false)
                    when {
                        // The phone's recognizer takes over. A Fish failure says nothing about Whisper.
                        // Never to the phone's recognizer while locked: it can't check who is speaking.
                        text == null && locked -> voiceUnavailable("I couldn't work out the words. Type instead.")
                        text == null -> {
                            if (!online) whisperFailed = true else showVoiceStatus("Online voice unavailable · please say that again")
                            scheduleRearm(300L)
                        }
                        text.isNotEmpty() -> onPhrase(text)
                        heard.isNotEmpty() -> submitAfter(0L)
                        else -> scheduleRearm(100L)
                    }
                }
            }
        )
    }

    private fun femaleVoice() = tts?.voices
        ?.filter { it.locale.language == Locale.getDefault().language && !it.isNetworkConnectionRequired && isFemaleVoice(it.name) }
        ?.minByOrNull { if (it.locale.country == Locale.getDefault().country) 0 else 1 }

    private fun loadNames() {
        if (System.currentTimeMillis() - namesLoadedAt < 600_000L) return
        namesLoadedAt = System.currentTimeMillis()
        Thread {
            val found = LinkedHashSet<String>()
            runCatching { found.addAll(Names.contacts(context)) }
            runCatching { Names.apps(context).forEach { found.add(it.label) } }
            names = found.toList()
        }.start()
    }

    private fun stopInternal(resetStatus: Boolean) {
        mainHandler.removeCallbacks(listenWatchdog)
        ear.stop()
        spotter.stop()
        val sr = recognizer
        recognizer = null
        // A listening flag left on here would block every later re-arm.
        sessionManager.updateState { it.copy(isListening = false) }
        if (sr != null) {
            runCatching { sr.stopListening() }
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
        if (resetStatus) {
            sessionManager.updateState {
                it.copy(
                    isListening = false,
                    voiceAmplitude = 0f,
                    partialTranscript = "",
                    status = if (it.status == AgentStatus.LISTENING) AgentStatus.IDLE else it.status
                )
            }
        }
    }

    val fishVoiceOut = FishVoice(context) { text, stillWanted ->
        // On the phone: the built-in voice, unless the user chose Android's or it can't read this.
        if (!usesQueue() || !piper.say(text, stillWanted)) speakOnPhoneAndWait(text, stillWanted)
    }

    /** Every choice but "Android" speaks through one queue, so voices never talk over each other. */
    private fun usesQueue() = settingsRepository.settings.value.let { it.fishSpeak || it.azureSpeak || it.googleSpeak || it.piperSpeak }
    private val privateText = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var spokenEarly: String? = null
    @Volatile private var lastUtterance = ""
    @Volatile private var phoneWait: Pair<String, java.util.concurrent.CountDownLatch>? = null

    /** Text from notifications: whatever contains it is read by the phone's own voice. */
    fun keepOnPhone(text: String) {
        privateText.add(text)
        while (privateText.size > 5) privateText.removeAt(0)
    }

    /** The first sentence of a reply that is still being written. */
    fun speakEarly(sentence: String) {
        if (!canSpeak()) return
        mainHandler.post {
            say(sentence, flush = true)
            spokenEarly = sentence
        }
    }

    fun speak(message: String) {
        if (!canSpeak() || message.isBlank()) {
            mainHandler.post { resumeConversationIfActive() }
            return
        }
        mainHandler.post {
            val early = spokenEarly
            spokenEarly = null
            if (early != null && early in message) {
                val rest = message.replaceFirst(early, "").trim()
                if (rest.isNotEmpty()) say(rest, flush = false)
            } else {
                say(message, flush = true)
            }
        }
    }

    /** The online and built-in voices work even on a phone with no voice of its own. */
    private fun canSpeak() = settingsRepository.settings.value.speakReplies && (ttsReady || usesQueue())

    /** Which online voices this may be said with, or null to keep it on the phone. */
    private fun onlineRoute(text: String): FishVoice.Route? {
        val s = settingsRepository.settings.value
        val private = synchronized(privateText) { privateText.any { it in text } }
        if (private || !online() || !FishVoice.maySend(text) || SkydiveAccessibilityService.handsOff) return null
        val ours = fishVoiceOut.url != FishVoice.URL || s.baseUrl.toHttpUrlOrNull()?.host == "openrouter.ai"
        return when {
            s.azureSpeak && hasAzure() -> FishVoice.Route(listOf(FishVoice.Voice.AZURE), s.azureKey, s.azureRegion)
            s.googleSpeak && s.googleKey.isNotBlank() && Google.canRead(text) -> FishVoice.Route(listOf(FishVoice.Voice.GOOGLE), s.googleKey)
            s.fishSpeak && s.apiKey.isNotBlank() && ours -> FishVoice.Route(listOf(FishVoice.Voice.FISH, FishVoice.Voice.HEYGEN), s.apiKey)
            else -> null
        }
    }

    /** Main thread only. [flush] replaces whatever is being said. */
    private fun say(text: String, flush: Boolean) {
        // Mute recognizer while Skynomad is speaking so it doesn't hear itself
        stopInternal(resetStatus = false)
        isSpeaking = true
        mainHandler.removeCallbacks(speechWatchdog)
        mainHandler.postDelayed(speechWatchdog, 20_000L + text.length * 120L)
        if (flush) {
            fishVoiceOut.cancel()
            runCatching { tts?.stop() }
        }
        saying = if (flush) text else "$saying $text"
        listenForInterruption()
        if (usesQueue()) {
            // Everything goes through the one queue, the phone's voice included.
            val first = if (text.length > 120) firstSentence(text) else null
            val parts = if (first == null) listOf(text) else listOf(first, text.removePrefix(first).trim())
            for (part in parts) fishVoiceOut.say(part, onlineRoute(part)) { mainHandler.post { onSpeechFinished() } }
            return
        }
        lastUtterance = "skynomad_${UUID.randomUUID()}"
        val ok = runCatching {
            tts?.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, lastUtterance)
        }.getOrNull()
        if (ok != TextToSpeech.SUCCESS) onSpeechFinished()
    }

    private fun speakOnPhoneAndWait(text: String, stillWanted: () -> Boolean) {
        val wait = "skynomad_${UUID.randomUUID()}" to java.util.concurrent.CountDownLatch(1)
        phoneWait = wait
        if (runCatching { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, wait.first) }.getOrNull() != TextToSpeech.SUCCESS) return
        val end = System.currentTimeMillis() + 5_000L + text.length * 120L
        while (stillWanted() && System.currentTimeMillis() < end) {
            if (wait.second.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) return
        }
    }

    private fun utteranceOver(id: String?) {
        val wait = phoneWait
        if (wait != null && id == wait.first) wait.second.countDown()
        else if (id == lastUtterance) mainHandler.post { onSpeechFinished() }
    }

    private companion object {
        /** Safety net: if a phrase starts but the recognizer never finishes it, act on what was heard. */
        const val STILL_SPEAKING_MS = 5_000L
        const val AWAKE_MS = 25_000L
    }
}

/** Android's own estimate of the connection. An upload speed of 0 means it doesn't know. */
internal fun isWeak(validated: Boolean, upKbps: Int) = !validated || upKbps in 1..255

/** Android doesn't say which voices are women's, so this goes by the names Google and Samsung give them. */
internal fun isFemaleVoice(name: String) =
    Regex("female|SMTf|-x-(sfg|tpc|tpf|iob|iog|gba|gbc|gbg|fis|ena|enc|aua|auc)\\b").containsMatchIn(name)

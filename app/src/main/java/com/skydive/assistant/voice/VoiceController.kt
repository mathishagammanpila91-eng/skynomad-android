package com.skydive.assistant.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import java.util.Locale
import java.util.UUID

/**
 * Full-duplex-style continuous conversation controller:
 * - Tap the waveform/speak button once to enter Live Conversation Mode.
 * - Quietly re-arms listening on silence/no-match instead of failing or stopping.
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
    private var isSpeaking = false

    private var onFinalCallback: ((String) -> Unit)? = null
    private var conversationActive = false
    private var busyRetryCount = 0
    private var rearmRunnable: Runnable? = null

    init {
        mainHandler.post {
            runCatching {
                tts = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        tts?.language = Locale.getDefault()
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                isSpeaking = true
                            }

                            override fun onDone(utteranceId: String?) {
                                isSpeaking = false
                                mainHandler.post { resumeConversationIfActive() }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                isSpeaking = false
                                mainHandler.post { resumeConversationIfActive() }
                            }
                        })
                        ttsReady = true
                    }
                }
            }
        }
    }

    fun isConversationActive(): Boolean = conversationActive

    fun toggleListening(onFinalResult: (String) -> Unit) {
        if (conversationActive || sessionManager.state.value.isListening) {
            stopConversation()
        } else {
            startConversation(onFinalResult)
        }
    }

    fun startConversation(onFinalResult: (String) -> Unit) {
        onFinalCallback = onFinalResult
        conversationActive = true
        busyRetryCount = 0
        sessionManager.updateState { it.copy(isConversationActive = true) }
        startListeningInternal()
    }

    fun stopConversation() {
        conversationActive = false
        rearmRunnable?.let { mainHandler.removeCallbacks(it) }
        rearmRunnable = null
        mainHandler.post {
            runCatching { tts?.stop() }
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
        val st = sessionManager.state.value.status
        if (st == AgentStatus.ACTING || st == AgentStatus.THINKING || st == AgentStatus.CONFIRMING || st == AgentStatus.PAUSED_BY_USER) {
            return
        }
        if (sessionManager.state.value.isListening) return
        scheduleRearm(260L)
    }

    private fun scheduleRearm(delayMs: Long) {
        rearmRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (conversationActive && !isSpeaking) {
                startListeningInternal()
            }
        }
        rearmRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun startListeningInternal() {
        mainHandler.post {
            if (!conversationActive) return@post

            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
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

            val sr = try {
                SpeechRecognizer.createSpeechRecognizer(context)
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
                    busyRetryCount = 0
                    sessionManager.updateState {
                        it.copy(
                            isListening = true,
                            status = AgentStatus.LISTENING,
                            statusDetail = "Listening… speak naturally",
                            partialTranscript = ""
                        )
                    }
                }

                override fun onBeginningOfSpeech() {
                    sessionManager.updateState {
                        it.copy(statusDetail = "Hearing you…")
                    }
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    sessionManager.updateState { it.copy(voiceAmplitude = norm) }
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    sessionManager.updateState {
                        it.copy(voiceAmplitude = 0.14f, statusDetail = "Processing speech…")
                    }
                }

                override fun onError(error: Int) {
                    val partial = sessionManager.state.value.partialTranscript.trim()
                    stopInternal(resetStatus = false)

                    // If we already got a partial phrase before timeout/no-match, execute it!
                    if (partial.isNotEmpty() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        sessionManager.updateState {
                            it.copy(isListening = false, voiceAmplitude = 0f, partialTranscript = "")
                        }
                        onFinalCallback?.invoke(partial)
                        return
                    }

                    // In continuous conversation mode, quietly re-arm on silence/no-match/busy
                    if (conversationActive && settingsRepository.settings.value.continuousListening) {
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                sessionManager.updateState {
                                    it.copy(
                                        isListening = false,
                                        voiceAmplitude = 0f,
                                        partialTranscript = "",
                                        status = AgentStatus.LISTENING,
                                        statusDetail = "Listening…"
                                    )
                                }
                                scheduleRearm(220L)
                                return
                            }
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                            SpeechRecognizer.ERROR_CLIENT -> {
                                if (busyRetryCount < 5) {
                                    busyRetryCount += 1
                                    scheduleRearm(360L)
                                    return
                                }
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
                            status = AgentStatus.IDLE,
                            statusDetail = "Tap waveform to speak",
                            latestReply = message
                        )
                    }
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
                    val fallbackPartial = sessionManager.state.value.partialTranscript.trim()
                    val finalCommand = text.ifEmpty { fallbackPartial }

                    stopInternal(resetStatus = false)
                    sessionManager.updateState {
                        it.copy(isListening = false, voiceAmplitude = 0f, partialTranscript = "")
                    }
                    if (finalCommand.isNotEmpty()) {
                        onFinalCallback?.invoke(finalCommand)
                    } else if (conversationActive) {
                        scheduleRearm(240L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        sessionManager.updateState { it.copy(partialTranscript = partial) }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }

            recognizer = sr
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

    private fun stopInternal(resetStatus: Boolean) {
        val sr = recognizer
        recognizer = null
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

    fun speak(message: String) {
        if (!ttsReady || !settingsRepository.settings.value.speakReplies || message.isBlank()) {
            mainHandler.post { resumeConversationIfActive() }
            return
        }
        mainHandler.post {
            // Mute recognizer while Skynomad is speaking so it doesn't hear itself
            stopInternal(resetStatus = false)
            isSpeaking = true
            val ok = runCatching {
                tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "skynomad_${UUID.randomUUID()}")
            }.getOrNull()
            if (ok != TextToSpeech.SUCCESS) {
                isSpeaking = false
                resumeConversationIfActive()
            }
        }
    }
}

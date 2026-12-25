package com.skydive.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import java.util.Locale

/**
 * Streams real-time microphone audio RMS & partial speech transcripts into the Skydive HUD
 * waveform visualizer and triggers actions immediately on utterance completion.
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
    private var onFinalCallback: ((String) -> Unit)? = null

    init {
        mainHandler.post {
            runCatching {
                tts = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        tts?.language = Locale.getDefault()
                        ttsReady = true
                    }
                }
            }
        }
    }

    fun toggleListening(onFinalResult: (String) -> Unit) {
        if (sessionManager.state.value.isListening) {
            stopListening()
        } else {
            startListening(onFinalResult)
        }
    }

    fun startListening(onFinalResult: (String) -> Unit) {
        onFinalCallback = onFinalResult
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                sessionManager.log("agent", "Speech recognition not available on this device.")
                sessionManager.updateState {
                    it.copy(latestReply = "Voice recognition unavailable. Use keyboard typing.")
                }
                return@post
            }
            stopInternal()
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    sessionManager.updateState {
                        it.copy(
                            isListening = true,
                            status = AgentStatus.LISTENING,
                            statusDetail = "Listening… speak now",
                            partialTranscript = ""
                        )
                    }
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    sessionManager.updateState { it.copy(voiceAmplitude = norm) }
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    sessionManager.updateState { it.copy(voiceAmplitude = 0.1f) }
                }

                override fun onError(error: Int) {
                    sessionManager.updateState {
                        it.copy(
                            isListening = false,
                            voiceAmplitude = 0f,
                            partialTranscript = "",
                            status = if (it.status == AgentStatus.LISTENING) AgentStatus.IDLE else it.status
                        )
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    sessionManager.updateState {
                        it.copy(isListening = false, voiceAmplitude = 0f, partialTranscript = "")
                    }
                    if (text.isNotEmpty()) {
                        onFinalCallback?.invoke(text)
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
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            }
            recognizer = sr
            runCatching { sr.startListening(intent) }
        }
    }

    fun stopListening() {
        mainHandler.post { stopInternal() }
    }

    private fun stopInternal() {
        runCatching {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
        sessionManager.updateState {
            it.copy(
                isListening = false,
                voiceAmplitude = 0f,
                partialTranscript = "",
                status = if (it.status == AgentStatus.LISTENING) AgentStatus.IDLE else it.status
            )
        }
    }

    fun speak(message: String) {
        if (!ttsReady || !settingsRepository.settings.value.speakReplies) return
        mainHandler.post {
            runCatching {
                tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "skydive_utterance")
            }
        }
    }
}

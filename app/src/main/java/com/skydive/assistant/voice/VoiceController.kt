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
import androidx.core.content.ContextCompat
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import java.util.Locale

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
    private var busyRetryDone = false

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
            busyRetryDone = false
            startListening(onFinalResult)
        }
    }

    fun startListening(onFinalResult: (String) -> Unit) {
        onFinalCallback = onFinalResult
        mainHandler.post {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                val msg = "Microphone permission needed. Open Skyfall and enable Microphone."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        isListening = false,
                        status = AgentStatus.ERROR,
                        statusDetail = "Mic permission required",
                        latestReply = msg
                    )
                }
                return@post
            }

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                val msg = "Speech recognition service unavailable on this phone. Tap the keyboard icon to type."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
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
                val msg = "Could not start voice engine: ${e.message ?: "unknown error"}. Use keyboard typing."
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(
                        isListening = false,
                        status = AgentStatus.ERROR,
                        latestReply = msg
                    )
                }
                return@post
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    busyRetryDone = false
                    sessionManager.updateState {
                        it.copy(
                            isListening = true,
                            status = AgentStatus.LISTENING,
                            statusDetail = "Listening… speak now",
                            partialTranscript = "",
                            latestReply = ""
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
                        it.copy(voiceAmplitude = 0.12f, statusDetail = "Finishing transcript…")
                    }
                }

                override fun onError(error: Int) {
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && !busyRetryDone) {
                        busyRetryDone = true
                        stopInternal(resetStatus = false)
                        mainHandler.postDelayed({ startListening(onFinalResult) }, 280L)
                        return
                    }

                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap the waveform and try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard. Tap the waveform to speak."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied. Enable it in Settings."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice needs a network connection (or offline speech pack)."
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording issue. Check if another app is using the mic."
                        SpeechRecognizer.ERROR_CLIENT -> "Voice client reset. Tap the waveform to try again."
                        SpeechRecognizer.ERROR_SERVER -> "Speech server error. Try again or type your request."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Speech language pack unavailable. Check Google Voice settings."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice engine is busy. Wait a second and tap again."
                        else -> "Voice error ($error). Tap the keyboard icon to type."
                    }

                    val isMild = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

                    stopInternal(resetStatus = false)
                    sessionManager.log("agent", message)
                    sessionManager.updateState {
                        it.copy(
                            isListening = false,
                            voiceAmplitude = 0f,
                            partialTranscript = "",
                            status = if (isMild) AgentStatus.IDLE else AgentStatus.ERROR,
                            statusDetail = if (isMild) "Tap waveform to speak" else "Voice issue",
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
                    } else {
                        sessionManager.updateState {
                            it.copy(
                                status = AgentStatus.IDLE,
                                latestReply = "Didn't catch that. Tap the waveform or type."
                            )
                        }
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
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            }

            recognizer = sr
            runCatching {
                sr.startListening(intent)
            }.onFailure { e ->
                val msg = "Failed to open microphone: ${e.message ?: "error"}"
                sessionManager.log("agent", msg)
                sessionManager.updateState {
                    it.copy(isListening = false, status = AgentStatus.ERROR, latestReply = msg)
                }
            }
        }
    }

    fun stopListening() {
        mainHandler.post { stopInternal(resetStatus = true) }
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
        if (!ttsReady || !settingsRepository.settings.value.speakReplies) return
        mainHandler.post {
            runCatching {
                tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "skyfall_utterance")
            }
        }
    }
}

package com.skydive.assistant.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.skydive.assistant.Interpreter
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.agent.ModelPicker
import com.skydive.assistant.agent.Strength
import com.skydive.assistant.voice.FishVoice
import com.skydive.assistant.voice.Azure
import com.skydive.assistant.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Two people, two languages, one phone. Only translates: nothing said here is ever treated as a
 * command, and nothing is saved.
 */
class InterpreterActivity : ComponentActivity() {
    private var recognizer: SpeechRecognizer? = null
    private var voice: TextToSpeech? = null

    private var language by mutableStateOf(Interpreter.languages.first())
    private var listeningMine by mutableStateOf<Boolean?>(null)
    private var said by mutableStateOf("")
    private var translated by mutableStateOf("")
    private var note by mutableStateOf("")

    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        note = if (ok) "Now tap who is speaking." else "Interpreter mode needs the microphone."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        language = Interpreter.named(intent.getStringExtra(EXTRA_LANGUAGE)) ?: language
        voice = TextToSpeech(this) {}
        setContent { SkydiveTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        // The assistant lets go of the microphone while this is open.
        open.value = true
        SkydiveApp.instance.voiceController.stopConversation()
    }

    override fun onPause() {
        super.onPause()
        open.value = false
        stopListening()
        voice?.stop()
        SkydiveApp.instance.voiceController.fishVoiceOut.cancel()
    }

    override fun onDestroy() {
        voice?.shutdown()
        super.onDestroy()
    }

    private fun stopListening() {
        recognizer?.destroy()
        recognizer = null
        listeningMine = null
    }

    private fun listen(mine: Boolean) {
        if (listeningMine != null) return stopListening()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            note = "This phone has no speech recognition."
            return
        }
        voice?.stop()
        said = ""
        translated = ""
        note = "Listening…"
        listeningMine = mine
        val heard = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = heard
        heard.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                stopListening()
                if (text.isBlank()) note = "I didn't catch that. Tap and try again." else translate(text, mine)
            }

            override fun onError(error: Int) {
                stopListening()
                note = "I didn't catch that. Tap and try again."
            }

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { said = it }
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val tag = if (mine) Interpreter.MINE_TAG else language.tag
        heard.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        )
    }

    private fun translate(text: String, mine: Boolean) {
        said = text
        note = "Translating…"
        val other = language
        lifecycleScope.launch {
            translateWith(text, if (mine) Interpreter.MINE_NAME else other.name, if (mine) other.name else Interpreter.MINE_NAME)
                .onSuccess {
                    translated = it
                    note = ""
                    speak(it, if (mine) other.tag else Interpreter.MINE_TAG)
                }
                .onFailure { note = "Couldn't translate: ${it.message?.take(120)}" }
        }
    }

    /** The phone's own voice for that language; Azure for Sinhala or Tamil if the phone has none. */
    private fun speak(text: String, tag: String) {
        val phone = voice
        if (phone != null && phone.setLanguage(Locale.forLanguageTag(tag)) >= TextToSpeech.LANG_AVAILABLE) {
            phone.speak(text, TextToSpeech.QUEUE_FLUSH, null, "interpreter")
            return
        }
        val settings = SkydiveApp.instance.settingsRepository.settings.value
        if ((tag.startsWith("si") || tag.startsWith("ta")) && settings.azureKey.isNotBlank() && Azure.region(settings.azureRegion) != null) {
            SkydiveApp.instance.voiceController.fishVoiceOut.say(
                text, FishVoice.Route(listOf(FishVoice.Voice.AZURE), settings.azureKey, settings.azureRegion)
            ) {}
        } else {
            note = "This phone has no voice for that language, so show them the screen."
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Screen() {
        Surface(color = SkydiveBg, modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier.safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Interpreter", color = SkydiveText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Interpreter.languages.forEach {
                        FilterChip(selected = it.name == language.name, onClick = { stopListening(); language = it }, label = { Text(it.name) })
                    }
                }
                Button(onClick = { listen(true) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Text(if (listeningMine == true) "Stop" else "I speak English", fontSize = 17.sp)
                }
                Button(onClick = { listen(false) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Text(if (listeningMine == false) "Stop" else "They speak ${language.name}", fontSize = 17.sp)
                }
                if (said.isNotEmpty()) Text(said, color = SkydiveMuted, fontSize = 16.sp)
                if (translated.isNotEmpty()) Text(translated, color = SkydiveText, fontSize = 28.sp, lineHeight = 36.sp)
                if (note.isNotEmpty()) Text(note, color = SkydiveMuted, fontSize = 13.sp)
                Text(
                    "Speech is written out by your phone's recogniser and translated by your AI provider, so both see it. Nothing is saved.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
                TextButton(onClick = { finish() }) { Text("Close") }
            }
        }
    }

    companion object {
        private const val EXTRA_LANGUAGE = "language"

        /** True while the screen is showing, so hands-free listening stays off. */
        val open = MutableStateFlow(false)

        fun intent(context: Context, language: String): Intent = Intent(context, InterpreterActivity::class.java)
            .putExtra(EXTRA_LANGUAGE, language)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        suspend fun translateWith(text: String, from: String, to: String): Result<String> {
            val settings = ModelPicker.apply(SkydiveApp.instance.settingsRepository.settings.value, text, fixed = Strength.LIGHT)
            return SkydiveApp.instance.agentEngine.visionClient.complete(settings, Interpreter.instructions(from, to), text)
                .map { it.trim() }
        }
    }
}

package com.skydive.assistant.debug

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Base64
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.safety.AppRule
import com.skydive.assistant.service.NotificationReader
import com.skydive.assistant.service.SkydiveAccessibilityService
import com.skydive.assistant.service.TaskNotifier
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sin

/** Lets the emulator tests drive Skynomad. Debug builds only. */
class TestBridge : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = SkydiveApp.instance
        val arg = intent.getStringExtra("arg")?.let { String(Base64.decode(it, Base64.DEFAULT)) }.orEmpty()
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun task() = notifications.activeNotifications.firstOrNull { it.id == TaskNotifier.ID }?.notification
        when (intent.getStringExtra("cmd")) {
            "configure" -> app.settingsRepository.update {
                it.copy(provider = AiProvider.LOCAL_OLLAMA, baseUrl = arg, apiKey = "sk-test-emulator-123", modelName = "fake", speakReplies = false)
            }
            "prompt" -> app.agentEngine.submitPrompt(arg)
            "approve" -> app.agentEngine.approveSafetyPrompt()
            "deny" -> app.agentEngine.cancelSafetyPrompt()
            "resume" -> app.agentEngine.resumeAfterTakeover()
            "stop" -> app.agentEngine.stopCurrentTask(userInitiated = true)
            "press_stop" -> task()?.actions?.firstOrNull { it.title == "Stop" }?.actionIntent?.send()
            "rule" -> arg.split(' ').let { (pkg, rule) -> app.appRules.set(pkg, AppRule.valueOf(rule)) }
            "reject" -> SkydiveAccessibilityService.refuseForTest = if (arg == "on") ({ true }) else null
            "clear" -> app.sessionManager.clearActivities()
            "flag" -> arg.split(' ').let { (name, value) ->
                app.settingsRepository.update {
                    val on = value == "on"
                    if (name == "fingerprint") it.copy(fingerprintSend = on) else it.copy(teachOnce = on)
                }
            }
            "speak_online" -> {
                app.voiceController.fishVoiceOut.url = arg
                app.settingsRepository.update { it.copy(speakReplies = true, fishSpeak = true) }
            }
            "quiet" -> app.settingsRepository.update { it.copy(speakReplies = false, googleSpeak = false, googleKey = "") }
            "speak_google" -> {
                app.voiceController.fishVoiceOut.googleUrl = "$arg/text:synthesize"
                app.settingsRepository.update { it.copy(speakReplies = true, fishSpeak = false, googleSpeak = true, googleKey = "test-google-key") }
            }
            "googlecheck" -> Thread {
                val tone = FloatArray(16_000) { (kotlin.math.sin(it * 0.17) * 0.4).toFloat() }
                val words = com.skydive.assistant.voice.GoogleEar("$arg/speech:recognize").transcribe(tone, "test-google-key", "en-LK", listOf("WhatsApp"))
                app.sessionManager.log("test", "google=$words")
            }.start()
            "listencheck" -> Thread {
                val ear = com.skydive.assistant.voice.FishEar(arg)
                val tone = FloatArray(16_000) { (kotlin.math.sin(it * 0.17) * 0.4).toFloat() }
                val words = ear.transcribe(tone, "test-key")
                app.sessionManager.log("test", "heard=$words as=${ear.sentAs}")
            }.start()
            "voicecheck" -> Thread { voiceCheck(context) }.start()
            "pausecheck" -> pauseCheck(context, twice = arg == "twice")
            "noisecheck" -> Thread { noiseCheck(context) }.start()
            "pipercheck" -> Thread { piperCheck(context) }.start()
            "modelcheck" -> Thread { modelCheck(context) }.start()
            "hush" -> app.voiceController.stopConversation()
            "hide_bar" -> app.overlayController.detach()
        }
        val state = app.sessionManager.state.value
        val a11y = SkydiveAccessibilityService.instance
        val note = task()
        val json = JSONObject()
            .put("status", state.status.name)
            .put("spoken", app.voiceController.fishVoiceOut.last)
            .put("detail", state.statusDetail)
            .put("reply", state.latestReply)
            .put("prompt", state.pendingSafetyPrompt?.let { "${it.title} | ${it.reason} | ${it.actionSummary}" }.orEmpty())
            .put("log", JSONArray(state.activities.map { "${it.role}: ${it.text}" }))
            .put("talking", state.isConversationActive)
            .put("connected", a11y != null)
            .put("front", a11y?.getActivePackageName().orEmpty())
            .put("apps", JSONArray(app.appRules.installed().map { "${it.packageName} ${it.rule}" }))
            .put("keyMatches", app.settingsRepository.settings.value.apiKey == "sk-test-emulator-123")
            .put("notification", note?.extras?.let { "${it.getCharSequence("android.title")} | ${it.getCharSequence("android.text")}" }.orEmpty())
            .put("promotable", // Android 16 method, newer than the SDK this compiles against.
                if (Build.VERSION.SDK_INT >= 36 && note != null) Notification::class.java.getMethod("hasPromotableCharacteristics").invoke(note) as Boolean else false)
        if (intent.getStringExtra("cmd") == "look") {
            json.put("points", JSONObject().apply { a11y?.snapshotScreenNodes()?.forEach { put(it.label, "${it.centerX.toInt()} ${it.centerY.toInt()}") } })
            json.put("seen", JSONArray(a11y?.snapshotScreenNodes()?.map { it.label }.orEmpty()))
                .put("text", JSONArray(a11y?.readText().orEmpty()))
                .put("mayCapture", a11y?.mayCapture() == true)
                .put("notifications", JSONArray(NotificationReader.instance?.items()?.map { "${it.title} ${it.text}" }.orEmpty()))
        }
        File(context.filesDir, "test_state.json").writeText(json.toString())
    }

    /** Loads the real voice model on the device. No speech here, so it only proves a sound matches itself. */
    /** The noise models load on a real phone, hear speech in noise, and don't hear it in noise alone. */
    private fun noiseCheck(context: Context) {
        val filter = com.skydive.assistant.voice.NoiseFilter(context)
        val bytes = context.assets.open("noisy_speech.wav").use { it.readBytes() }
        val data = java.nio.ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = FloatArray(data.remaining()) { data.get(it) / 32768f }
        fun hears(samples: FloatArray): Boolean {
            val detector = filter.detector() ?: return false
            var found = false
            for (start in 0..samples.size - 1600 step 1600) {
                detector.acceptWaveform(samples.copyOfRange(start, start + 1600))
                found = found || detector.isSpeechDetected()
            }
            return found
        }
        val random = java.util.Random(1)
        val hiss = FloatArray(48_000) { (random.nextGaussian() * 0.05).toFloat() }
        val cleaned = filter.clean(speech)
        val changed = !cleaned.contentEquals(speech)
        File(context.filesDir, "noise_result.txt").writeText(
            "loaded=${filter.detector() != null} speech=${hears(speech)} hiss=${hears(hiss)} cleaned=$changed kept=${hears(cleaned)}"
        )
    }

    /** The two listening models load on the phone: one stays quiet on other talk, one writes words. */
    private fun modelCheck(context: Context) {
        val result = runCatching {
            val bytes = context.assets.open("noisy_speech.wav").use { it.readBytes() }
            val data = java.nio.ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val speech = FloatArray(data.remaining()) { data.get(it) / 32768f }
            val spotter = com.skydive.assistant.voice.Spotter(context)
            val live = com.skydive.assistant.voice.LiveWords(context)
            var words = ""
            for (start in speech.indices step 1600) words = live.add(speech.copyOfRange(start, minOf(start + 1600, speech.size)))
            words = live.add(FloatArray(16_000))
            live.end()
            "falsewake=${spotter.find(speech) != null} words=${words.isNotBlank()} text=$words"
        }.getOrElse { "failed: $it" }
        File(context.filesDir, "model_result.txt").writeText(result)
    }

    /**
     * The real listening loop, fed recorded speech instead of the microphone. With [twice], more is
     * said after a pause, while the first part is still being written out.
     */
    private fun pauseCheck(context: Context, twice: Boolean) {
        val bytes = context.assets.open("noisy_speech.wav").use { it.readBytes() }
        val data = java.nio.ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val speech = ShortArray(data.remaining()) { data.get(it) }
        val pause = ShortArray(3 * 16_000)
        val sound = if (twice) speech + pause + speech else speech
        var at = 0
        var pieces = 0
        val ear = SkydiveApp.instance.voiceController.ear
        val app = SkydiveApp.instance
        ear.testSound = { chunk ->
            Thread.sleep(100) // as fast as a microphone, no faster
            for (i in chunk.indices) chunk[i] = if (at < sound.size) sound[at++] else 0
            chunk.size
        }
        val filter = com.skydive.assistant.voice.NoiseFilter(context)
        ear.listen(
            "en", onSpeech = {}, onLevel = {}, onThinking = {},
            online = { _ -> val n = ++pieces; Thread.sleep(4_000); "piece $n" }, filter = filter
        ) { text ->
            ear.testSound = null
            app.sessionManager.log("test", "paused=$text")
        }
    }

    /** The built-in voice loads on a real phone and makes sound. */
    private fun piperCheck(context: Context) {
        val result = runCatching {
            val samples = SkydiveApp.instance.voiceController.piper.generate("Opening WhatsApp now.")
            "made=${samples.size > 10_000} loud=${samples.any { kotlin.math.abs(it) > 0.1f }} samples=${samples.size} peak=${samples.maxOfOrNull { kotlin.math.abs(it) }}"
        }.getOrElse { "failed: $it" }
        File(context.filesDir, "piper_result.txt").writeText(result)
    }

    private fun voiceCheck(context: Context) {
        val lock = SkydiveApp.instance.voiceController.lock
        val result = File(context.filesDir, "voice_result.txt")
        val tone = FloatArray(48_000) { i -> (0.3 * sin(i * 0.05) + 0.2 * sin(i * 0.31) + 0.1 * sin(i * 0.77)).toFloat() * (if (i / 4000 % 2 == 0) 1f else 0.3f) }
        val downloaded = runBlocking { lock.download() }
        val enrolled = downloaded && lock.enroll(listOf(tone, tone, tone))
        val own = enrolled && lock.isOwner(tone)
        val short = enrolled && lock.isOwner(tone.copyOf(4_000))
        lock.forget()
        result.writeText("downloaded=$downloaded enrolled=$enrolled own=$own short=$short forgotten=${!lock.enrolled()}")
    }
}

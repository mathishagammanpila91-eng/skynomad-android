package com.skydive.assistant.data

import android.graphics.Rect
import java.time.LocalDate
import java.time.LocalDateTime

enum class ActionSpeed(
    val label: String,
    val description: String,
    val moveDurationMs: Long,
    val preClickPauseMs: Long,
    val postActionDelayMs: Long,
    val swipeDurationMs: Long
) {
    DELIBERATE(
        label = "Deliberate",
        description = "Easy to follow & steer",
        moveDurationMs = 780L,
        preClickPauseMs = 260L,
        postActionDelayMs = 620L,
        swipeDurationMs = 560L
    ),
    BALANCED(
        label = "Balanced",
        description = "Default Skynomad pace",
        moveDurationMs = 380L,
        preClickPauseMs = 110L,
        postActionDelayMs = 320L,
        swipeDurationMs = 320L
    ),
    FAST(
        label = "Fast",
        description = "Speed of thought",
        moveDurationMs = 150L,
        preClickPauseMs = 40L,
        postActionDelayMs = 150L,
        swipeDurationMs = 190L
    )
}

enum class ExecutionMode(val label: String, val shortLabel: String, val description: String) {
    DO_IT("Act for me", "Act", "Skynomad moves its cursor, clicks, scrolls, and types."),
    GUIDE_ME("Guide & annotate", "Guide", "Circles, arrows, and callout notes instead of clicking."),
    HYBRID("Smart hybrid", "Smart", "Asks or guides on ambiguous steps, acts on clear ones.")
}

enum class AiProvider(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4.1-mini"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
    ANTHROPIC_COMPAT("OpenRouter / Custom", "https://openrouter.ai/api/v1", "openai/gpt-4.1-mini"),
    LOCAL_OLLAMA("Local Ollama", "http://10.0.2.2:11434/v1", "llama3.2-vision"),
    CLAUDE("Claude", "https://api.anthropic.com/v1", "claude-opus-5-6"),
    // No default model: the signed-in plan says which ones it has.
    CHATGPT("ChatGPT plan", "https://api.openai.com/v1", "")
}

enum class AgentStatus(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    ACTING("Acting"),
    GUIDING("Guiding"),
    CONFIRMING("Needs review"),
    PAUSED_BY_USER("You took over"),
    ERROR("Issue")
}

data class ScreenNode(
    val id: Int,
    val label: String,
    val className: String,
    val viewId: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val password: Boolean = false,
    val hint: String = ""
) {
    val centerX: Float get() = bounds.exactCenterX()
    val centerY: Float get() = bounds.exactCenterY()

    fun shortType(): String {
        val simple = className.substringAfterLast('.')
        return when {
            editable -> "Input"
            checkable -> if (checked) "Switch(ON)" else "Switch(OFF)"
            clickable -> "Button"
            scrollable -> "List"
            else -> simple.ifBlank { "View" }
        }
    }
}

sealed class AnnotationShape {
    data class Circle(val cx: Float, val cy: Float, val radius: Float) : AnnotationShape()
    data class Box(val rect: Rect) : AnnotationShape()
    data class Arrow(val startX: Float, val startY: Float, val endX: Float, val endY: Float) : AnnotationShape()
    /** The number to say in "tap 7". */
    data class Number(val cx: Float, val cy: Float, val number: Int) : AnnotationShape()
}

data class AnnotationItem(
    val id: String,
    val shape: AnnotationShape,
    val note: String? = null,
    val accentColor: Int,
    val anchorX: Float,
    val anchorY: Float,
    val createdAt: Long = System.currentTimeMillis()
)

data class SafetyPrompt(
    val id: String,
    val title: String,
    val reason: String,
    val actionSummary: String,
    val countdownSeconds: Int = 6,
    val x: Float = -1f,
    val y: Float = -1f
)

data class ActivityEntry(
    val id: Long,
    val role: String, // "user", "agent", "action", "safety"
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class SkydiveSettings(
    val actionSpeed: ActionSpeed = ActionSpeed.BALANCED,
    val executionMode: ExecutionMode = ExecutionMode.DO_IT,
    val confirmSensitive: Boolean = true,
    val speakReplies: Boolean = true,
    val useVisionWhenAvailable: Boolean = true,
    val continuousListening: Boolean = true,
    val customInstructions: String = "Ask before sending messages or deleting files. Keep replies short and clear.",
    val overlayBgColor: Int = 0xEB0F172A.toInt(),
    val overlayTextColor: Int = 0xFFF8FAFC.toInt(),
    val cursorColor: Int = 0xFF38BDF8.toInt(),
    val cursorScale: Float = 1.0f,
    val alwaysShowCursor: Boolean = true,
    val provider: AiProvider = AiProvider.OPENAI,
    val apiKey: String = "",
    val groqKey: String = "",
    /** Listen with Groq (needs its own free key). */
    val groq: Boolean = false,
    val noiseCancel: Boolean = true,
    val azureKey: String = "",
    val azureRegion: String = "",
    /** Listen with Azure, and speak with it. */
    val azure: Boolean = false,
    val azureSpeak: Boolean = false,
    val googleKey: String = "",
    /** Listen with Google Cloud, and speak with it. */
    val google: Boolean = false,
    val googleSpeak: Boolean = false,
    /** Reply with the voice built into the app. */
    val piperSpeak: Boolean = false,
    val baseUrl: String = AiProvider.OPENAI.defaultBaseUrl,
    val modelName: String = AiProvider.OPENAI.defaultModel,
    val keepLocalTranscript: Boolean = true,
    val voiceLanguage: String = "", // empty = the phone's language
    val wakeWord: Boolean = false,
    val turbo: Boolean = false, // skip the cursor glide
    val strength: String = "AUTO", // a Strength name
    val whisper: Boolean = false, // listen with Whisper once its model is downloaded
    val fishVoice: Boolean = true,
    val fishSpeak: Boolean = true, // reply with Fish Audio's free voice through OpenRouter
    /** Fingerprint or screen lock before Skynomad sends a message or places a call. */
    val fingerprintSend: Boolean = false,
    val teachOnce: Boolean = false,
    /** Listen for "Hey Skynomad" with the model inside the app, in place of Android's recognizer. */
    val builtInWake: Boolean = false,
    val interrupt: Boolean = true,
    val liveWords: Boolean = true,
    /** Read new messages aloud as they arrive, while the phone is unlocked. */
    val announce: Boolean = false,
    /** Voice commands are only taken from the voice recorded on this phone. */
    val voiceLock: Boolean = false, // send speech to Fish Audio's free model through OpenRouter
    val effort: String = "", // how hard the model thinks; set per request, never saved
    val chatGptSignedIn: Boolean = false // read from the sign-in store, never saved here
) {
    val onOpenRouter: Boolean get() = "openrouter.ai" in baseUrl

    /** A key is set, or the model runs locally and needs none. */
    val aiReady: Boolean
        get() = if (provider == AiProvider.CHATGPT) chatGptSignedIn && modelName.isNotBlank() else apiKey.isNotBlank() || listOf("127.0.0.1", "10.0.2.2", "localhost").any { it in baseUrl }
}

enum class LevelTarget(val label: String) {
    BRIGHTNESS("Brightness"),
    RINGTONE("Ringtone volume"),
    NOTIFICATION("Notification volume"),
    ALARM("Alarm volume"),
    CALL("Call volume"),
    MEDIA("Media volume")
}

sealed class LevelChange {
    data class To(val percent: Int) : LevelChange()
    data class By(val percent: Int) : LevelChange()
}

/** Asks the user itself, naming the contact it really found. */
sealed interface ConfirmsItself

/** Taps its own way through WhatsApp or YouTube: not allowed in guide mode. */
sealed interface DrivesScreen

enum class MediaKey { PLAY, PAUSE, NEXT, PREVIOUS }
enum class OfficeKind(val label: String, val extension: String, val mime: String) {
    EXCEL("spreadsheet", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    POWERPOINT("presentation", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
}

/** [extensions] empty = any type. [day] = the day the file was added. */
data class FileQuery(
    val extensions: List<String> = emptyList(),
    val words: List<String> = emptyList(),
    val day: LocalDate? = null
)

sealed class OfficeEdit {
    data class SetCell(val cell: String, val value: String) : OfficeEdit()
    data class AddRow(val values: List<String>) : OfficeEdit()
    data class Total(val column: String?) : OfficeEdit() // null = the last column with numbers
    data class SlideTitle(val slide: Int?, val title: String) : OfficeEdit() // null = ask, -1 = last
    data class AddSlide(val topic: String) : OfficeEdit()
}

sealed class AgentAction {
    data class SetLevel(val target: LevelTarget, val change: LevelChange) : AgentAction()

    /** Types a saved detail, named by [field], into the box at this point. */
    data class Fill(val x: Float, val y: Float, val field: String) : AgentAction()

    // WhatsApp. An empty contact or text means "ask the user for it".
    data class SendMessage(val contact: String, val text: String) : AgentAction(), ConfirmsItself, DrivesScreen
    data class MessageMany(val contacts: List<String>, val text: String) : AgentAction(), ConfirmsItself, DrivesScreen
    data class OpenChat(val contact: String) : AgentAction(), DrivesScreen
    data class WhatsAppCall(val contact: String, val video: Boolean) : AgentAction(), ConfirmsItself, DrivesScreen
    data class SendPhoto(val contact: String, val screenshot: Boolean) : AgentAction(), ConfirmsItself, DrivesScreen

    data class Call(val who: String) : AgentAction(), ConfirmsItself
    data class Sms(val contact: String, val text: String) : AgentAction(), ConfirmsItself
    data class Email(val to: String, val subject: String, val body: String) : AgentAction()
    data class ReplyNotification(val from: String, val text: String) : AgentAction(), ConfirmsItself
    data object ReadNotifications : AgentAction()
    /** "What did Sam say?" An empty name means whoever wrote last. */
    data class ReadFrom(val from: String) : AgentAction()

    data class SetAlarm(val at: LocalDateTime) : AgentAction()
    data class SetTimer(val seconds: Int) : AgentAction()
    data class Remind(val text: String, val at: LocalDateTime?) : AgentAction()
    data class AddEvent(val title: String, val at: LocalDateTime, val allDay: Boolean) : AgentAction()
    data class Directions(val place: String) : AgentAction()

    data class Media(val key: MediaKey) : AgentAction()
    data class Torch(val on: Boolean) : AgentAction()
    data class DoNotDisturb(val on: Boolean) : AgentAction()
    data object Screenshot : AgentAction()

    data class SaveNote(val text: String) : AgentAction()
    data object ReadNotes : AgentAction()
    data class FindFile(val query: FileQuery) : AgentAction()
    data class SaveShortcut(val name: String, val steps: String) : AgentAction()
    data object ListShortcuts : AgentAction()
    data class SaveNickname(val nickname: String, val contact: String) : AgentAction()
    data class Forget(val name: String) : AgentAction()
    data object ReadHistory : AgentAction()
    data object RepeatLast : AgentAction()

    data object Summarise : AgentAction()
    data class Translate(val language: String, val text: String = "") : AgentAction() // empty text = the screen

    data class CreateOffice(val kind: OfficeKind, val topic: String) : AgentAction()
    data class EditOffice(val edit: OfficeEdit) : AgentAction()
    data object UndoOffice : AgentAction()

    data object CheckUpdate : AgentAction()
    data object CheckSetup : AgentAction()
    data class ShowNumbers(val on: Boolean) : AgentAction()
    data class Turbo(val on: Boolean) : AgentAction()
    data class WriteFile(val name: String, val text: String) : AgentAction()
    data class ReadFile(val name: String) : AgentAction()
    data class CodeTemplate(val language: String, val name: String) : AgentAction()
    data class Sketch(val title: String, val steps: List<String>) : AgentAction()
    data class WebLookup(val query: String) : AgentAction()
    data class VoiceLanguage(val tag: String) : AgentAction()
    data class WakeWord(val on: Boolean) : AgentAction()

    /** Later step of a command: opens the named item, scrolling to find it, or the app of that name. */
    data class GoTo(val label: String) : AgentAction()
    data class Toggle(val label: String, val on: Boolean) : AgentAction()

    data class YouTube(val query: String, val play: Boolean) : AgentAction()
    data class Ask(val question: String) : AgentAction()
    data class Tap(val x: Float, val y: Float, val label: String = "") : AgentAction()
    data class LongPress(val x: Float, val y: Float, val label: String = "") : AgentAction()
    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val label: String = "") : AgentAction()
    data class TypeText(val text: String, val x: Float = -1f, val y: Float = -1f, val submit: Boolean = false) : AgentAction()
    data class GlobalNav(val kind: String) : AgentAction() // back, home, recents, notifications
    /** [fresh]: at its first page, not wherever it was left. */
    data class OpenApp(val query: String, val fresh: Boolean = false) : AgentAction()
    data class OpenAppViaCursor(val query: String) : AgentAction()
    data class SearchInApp(val query: String, val submit: Boolean = true, val openFirstMatch: Boolean = false) : AgentAction()
    data class TapLabel(val query: String) : AgentAction()
    data class OpenSettings(val section: String) : AgentAction()
    data class AnnotateCircle(val x: Float, val y: Float, val radius: Float, val note: String?) : AgentAction()
    data class AnnotateBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val note: String?) : AgentAction()
    data class AnnotateArrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val note: String?) : AgentAction()
    data class AnnotateNote(val x: Float, val y: Float, val note: String) : AgentAction()
    data object ClearAnnotations : AgentAction()
    data class Speak(val message: String) : AgentAction()
    data class Wait(val ms: Long) : AgentAction()
    data class Done(val summary: String) : AgentAction()
}

data class AgentStepPlan(
    val thought: String,
    val reply: String? = null,
    val actions: List<AgentAction>,
    val isSensitive: Boolean = false,
    val sensitiveReason: String = "",
    val finished: Boolean = false
)

data class SessionUiState(
    val isOverlayActive: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val isMediaProjectionReady: Boolean = false,
    val isMinimized: Boolean = false,
    val isListening: Boolean = false,
    val isConversationActive: Boolean = false,
    val voiceAmplitude: Float = 0f,
    val partialTranscript: String = "",
    val status: AgentStatus = AgentStatus.IDLE,
    val statusDetail: String = "Tap mic or type to steer your phone",
    val latestReply: String = "",
    /** The last spoken command as it was written out, and by which engine. */
    val heard: String = "",
    val activeTask: String = "",
    val pendingSafetyPrompt: SafetyPrompt? = null,
    val annotationCount: Int = 0,
    val stepsExecuted: Int = 0,
    val averageLatencyMs: Long = 0L,
    val playgroundDarkMode: Boolean = true,
    val playgroundChartType: String = "Line",
    val playgroundLegendPosition: String = "Top",
    val playgroundNotificationBanner: String? = null,
    val activities: List<ActivityEntry> = emptyList()
)

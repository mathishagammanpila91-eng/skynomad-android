package com.skydive.assistant.ui

import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.agent.Strength
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.assistant.data.ActionSpeed
import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.data.Details
import com.skydive.assistant.data.Secrets
import androidx.compose.runtime.remember
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.SkydiveSettings
import com.skydive.assistant.service.SkydiveAccessibilityService
import com.skydive.assistant.ui.theme.SkydiveBlue
import com.skydive.assistant.ui.theme.SkydiveBorder
import com.skydive.assistant.ui.theme.SkydiveCyan
import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveSurface
import com.skydive.assistant.ui.theme.SkydiveText

@Composable
fun SettingsScreen(
    settings: SkydiveSettings,
    onUpdate: ((SkydiveSettings) -> SkydiveSettings) -> Unit,
    onResetMemory: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    modelStatus: String,
    onPickModel: () -> Unit,
    onRemoveModel: () -> Unit,
    whisperStatus: String,
    onDownloadWhisper: () -> Unit,
    onRemoveWhisper: () -> Unit,
    voiceLockStatus: String,
    voiceRecording: Boolean,
    voicePaused: Boolean,
    onRecordVoice: () -> Unit,
    onPauseVoice: () -> Unit,
    onStopVoice: () -> Unit,
    teachStatus: String,
    onTeachWords: (String) -> Unit,
    onForgetWords: () -> Unit,
    chatGptStatus: String,
    chatGptModels: List<String>,
    onChatGptSignIn: () -> Unit,
    onChatGptSignOut: () -> Unit,
    details: Secrets
) {
    // Skynomad never presses its own settings, so it can't change its own safety choices.
    DisposableEffect(Unit) {
        SkydiveAccessibilityService.settingsOpen = true
        onDispose { SkydiveAccessibilityService.settingsOpen = false }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionTitle("Skynomad Settings", "Customize speed, cursor, colors & optional AI model")
        }

        // Action / Mouse Speed
        item {
            SettingsCard("Mouse & Action Speed", "Controls how fast Skynomad moves its cursor, clicks, and types.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionSpeed.entries.forEach { speed ->
                        val selected = settings.actionSpeed == speed
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdate { it.copy(actionSpeed = speed) } },
                            label = { Text(speed.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                                selectedLabelColor = SkydiveCyan
                            )
                        )
                    }
                }
                Text(settings.actionSpeed.description, color = SkydiveMuted, fontSize = 12.sp)

                Spacer(Modifier.height(10.dp))
                Text("Cursor size (${"%.1f".format(settings.cursorScale)}×)", color = SkydiveText, fontSize = 13.sp)
                Slider(
                    value = settings.cursorScale,
                    onValueChange = { v -> onUpdate { it.copy(cursorScale = v) } },
                    valueRange = 0.7f..1.6f,
                    colors = SliderDefaults.colors(thumbColor = SkydiveCyan, activeTrackColor = SkydiveBlue)
                )
                ToggleRow("Always show AI mouse cursor", settings.alwaysShowCursor) { v ->
                    onUpdate { it.copy(alwaysShowCursor = v) }
                }
            }
        }

        // Behavior & Safety
        item {
            SettingsCard("Behavior & Safety", "You are always in control and can steer or interrupt mid-task.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExecutionMode.entries.forEach { mode ->
                        val selected = settings.executionMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdate { it.copy(executionMode = mode) } },
                            label = { Text(mode.shortLabel, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                                selectedLabelColor = SkydiveCyan
                            )
                        )
                    }
                }
                Text(settings.executionMode.description, color = SkydiveMuted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                ToggleRow("Pause before sensitive actions", settings.confirmSensitive) { v ->
                    onUpdate { it.copy(confirmSensitive = v) }
                }
                Text(
                    "Turning this off does not turn off your app choices, the bank and password blocks, or handing sign-ins and payments to you.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
                ToggleRow("Speak replies aloud (TTS)", settings.speakReplies) { v ->
                    onUpdate { it.copy(speakReplies = v) }
                }
                ToggleRow("Attach live screen image for Vision AI", settings.useVisionWhenAvailable) { v ->
                    onUpdate { it.copy(useVisionWhenAvailable = v) }
                }
                ToggleRow("Turbo: press without moving the cursor first", settings.turbo) { v -> onUpdate { it.copy(turbo = v) } }
            }
        }

        item { AppsCard() }

        item {
            SettingsCard("Model on this phone (Gemma)", "Tried after Skynomad's own rules and before the online AI. Nothing leaves the phone.") {
                Text(modelStatus, color = SkydiveText, fontSize = 13.sp)
                Text("Pick a .litertlm file you downloaded, for example Gemma from huggingface.co/litert-community.", color = SkydiveMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onPickModel) { Text("Choose model file", color = SkydiveCyan) }
                    TextButton(onClick = onRemoveModel) { Text("Remove", color = SkydiveMuted) }
                }
            }
        }

        item {
            SettingsCard("Voice", "Language and hands-free listening.") {
                ToggleRow("Hands-free: \"Hey Skynomad\" (pauses at 15% battery)", settings.wakeWord) { v -> onUpdate { it.copy(wakeWord = v) } }
                Text(
                    "Keeps the microphone on while the floating bar is open, which uses more battery. What is heard before \"Hey Skynomad\" is not kept. " +
                        "On phones that can't recognise speech themselves, it is handled by the phone's speech service. " +
                        "It pauses while the phone is face down or in your pocket.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
                ToggleRow("Use the built-in wake word listener", settings.builtInWake) { v -> onUpdate { it.copy(builtInWake = v) } }
                Text(
                    "Runs inside the app and uses less battery, but misses more often. Pause briefly after \"Hey Skynomad\" before your command.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
                ToggleRow("Let me talk over it (\"stop\" or \"Hey Skynomad\")", settings.interrupt) { v -> onUpdate { it.copy(interrupt = v) } }
                ToggleRow("Show my words as I speak (English, with Groq, Azure, Google, Online or On phone)", settings.liveWords) { v -> onUpdate { it.copy(liveWords = v) } }
                ToggleRow("Read new messages aloud", settings.announce) { v -> onUpdate { it.copy(announce = v) } }
                Text("Needs notification access. Only while the phone is unlocked, never from \"Don't allow\" apps, and in the phone's own voice.", color = SkydiveMuted, fontSize = 12.sp)
            }
        }

        item {
            SettingsCard("Better voice (Whisper)", "Writes out what you say on the phone itself. About 375 MB, downloaded once over Wi-Fi.") {
                Text(whisperStatus, color = SkydiveText, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDownloadWhisper) { Text("Download", color = SkydiveCyan) }
                    TextButton(onClick = onRemoveWhisper) { Text("Remove", color = SkydiveMuted) }
                }
            }
        }

        item {
            SettingsCard("Only respond to my voice", "Ignores other people's voice commands. Needs Whisper above. A recording of you would still get through, so it isn't security.") {
                Text(voiceLockStatus, color = SkydiveText, fontSize = 13.sp)
                ToggleRow("Only my voice", settings.voiceLock) { v -> onUpdate { it.copy(voiceLock = v) } }
                Text("Teach my voice: record 3 sentences in your normal voice.", color = SkydiveMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onRecordVoice, enabled = !voiceRecording) { Text("Record", color = if (voiceRecording) SkydiveMuted else SkydiveCyan) }
                    TextButton(onClick = onPauseVoice, enabled = voiceRecording) { Text(if (voicePaused) "Resume" else "Pause", color = if (voiceRecording) SkydiveCyan else SkydiveMuted) }
                    TextButton(onClick = onStopVoice, enabled = voiceRecording) { Text("Stop", color = if (voiceRecording) SkydiveCyan else SkydiveMuted) }
                }
            }
        }

        item {
            SettingsCard("Fingerprint before sending", "Asks for your fingerprint or screen lock before Skynomad sends a message or places a call.") {
                ToggleRow("Ask for my fingerprint", settings.fingerprintSend) { v -> onUpdate { it.copy(fingerprintSend = v) } }
            }
        }

        item {
            SettingsCard("Teach me once", "Say \"watch me work mode\", press the buttons, then \"done teaching\". Say \"work mode\" to repeat them. It learns button presses only, not typing or scrolling.") {
                ToggleRow("Let me teach it", settings.teachOnce) { v -> onUpdate { it.copy(teachOnce = v) } }
            }
        }

        item {
            SettingsCard("Voice", "Online is Fish Audio, through your OpenRouter key. Groq, Azure and Google need their own keys. On phone is Whisper.") {
                Text("Listen with", color = SkydiveText, fontSize = 13.sp)
                Choices(
                    listOf("Online", "Groq", "Azure", "Google", "On phone", "Android"),
                    if (settings.groq) 1 else if (settings.azure) 2 else if (settings.google) 3 else if (settings.fishVoice) 0 else if (settings.whisper) 4 else 5
                ) { pick -> onUpdate { it.copy(fishVoice = pick == 0, groq = pick == 1, azure = pick == 2, google = pick == 3, whisper = pick == 4) } }
                if (settings.google) Text("Your voice and your app names (not blocked apps, not contacts) go to Google.", color = SkydiveMuted, fontSize = 12.sp)
                if (settings.azure) Text("Your voice goes to Microsoft. The free plan can't be told your app names.", color = SkydiveMuted, fontSize = 12.sp)
                if (settings.groq) {
                    OutlinedTextField(
                        value = settings.groqKey,
                        onValueChange = { v -> onUpdate { it.copy(groqKey = v) } },
                        label = { Text("Groq key (free, from console.groq.com)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Your voice and your app names (not blocked apps, not contacts) go to Groq.", color = SkydiveMuted, fontSize = 12.sp)
                }
                ToggleRow("Noise cancelling", settings.noiseCancel) { v -> onUpdate { it.copy(noiseCancel = v) } }
                Text("Works with every choice except Android, whose listening does its own.", color = SkydiveMuted, fontSize = 12.sp)
                Text("Speak with", color = SkydiveText, fontSize = 13.sp)
                Choices(
                    listOf("Online", "Azure", "Google", "Piper", "Android"),
                    if (settings.azureSpeak) 1 else if (settings.googleSpeak) 2 else if (settings.fishSpeak) 0 else if (settings.piperSpeak) 3 else 4
                ) { pick -> onUpdate { it.copy(fishSpeak = pick == 0, azureSpeak = pick == 1, googleSpeak = pick == 2, piperSpeak = pick == 3) } }
                if (settings.google || settings.googleSpeak) {
                    OutlinedTextField(
                        value = settings.googleKey,
                        onValueChange = { v -> onUpdate { it.copy(googleKey = v) } },
                        label = { Text("Google Cloud API key (from console.cloud.google.com)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Google needs billing switched on, even within its free allowance.", color = SkydiveMuted, fontSize = 12.sp)
                }
                if (settings.azure || settings.azureSpeak) {
                    OutlinedTextField(
                        value = settings.azureKey,
                        onValueChange = { v -> onUpdate { it.copy(azureKey = v) } },
                        label = { Text("Azure Speech key (from portal.azure.com)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = settings.azureRegion,
                        onValueChange = { v -> onUpdate { it.copy(azureRegion = v) } },
                        label = { Text("Azure region, e.g. southeastasia") },
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "Skynomad speaks in a woman's voice. Online sends replies to Fish Audio, or HeyGen if that fails; Azure sends them to Microsoft, and Google to Google (English only). Piper is built into the app and works offline. It also covers notification read-outs, long numbers and no signal, unless you pick Android.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
                Text(
                    if (!settings.onOpenRouter) "The Online choices need OpenRouter as your AI provider, with its key."
                    else "Online, Groq, Azure and Google send your voice away. If they fail, Whisper (if downloaded) or Android takes over. " +
                        "Not used for \"Hey Skynomad\", sign-ins, payments or blocked apps.",
                    color = SkydiveMuted,
                    fontSize = 12.sp
                )
            }
        }

        item {
            SettingsCard("Teach it how you speak", "Type a command, tap Record and say it. What gets misheard is remembered on this phone and corrected next time.") {
                var phrase by rememberSaveable { mutableStateOf("open WhatsApp") }
                OutlinedTextField(
                    value = phrase,
                    onValueChange = { phrase = it },
                    label = { Text("Command") },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { if (phrase.isNotBlank()) onTeachWords(phrase.trim()) }) { Text("Record", color = SkydiveCyan) }
                    TextButton(onClick = onForgetWords) { Text("Forget all", color = SkydiveMuted) }
                }
                Text(teachStatus, color = SkydiveText, fontSize = 13.sp)
                Text("The recording is tried on each engine you have set up, so it goes to the online ones too.", color = SkydiveMuted, fontSize = 12.sp)
            }
        }

        item {
            SettingsCard("Backup", "Settings, notes, reminders, shortcuts and nicknames in one file.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onBackup, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, SkydiveBorder)) { Text("Save backup", color = SkydiveText) }
                    OutlinedButton(onClick = onRestore, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, SkydiveBorder)) { Text("Restore", color = SkydiveText) }
                }
                Text("Your API key and history are never included.", color = SkydiveMuted, fontSize = 12.sp)
            }
        }

        // Accessibility Overlay Colors
        item {
            SettingsCard("Overlay & Accessibility Colors", "Customize Skynomad's on-screen replies and pointer accent.") {
                // Live preview bubble
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(settings.overlayBgColor))
                        .border(1.5.dp, Color(settings.cursorColor), RoundedCornerShape(16.dp))
                        .padding(14.dp)
                ) {
                    Column {
                        Text(
                            "Skynomad · Guiding",
                            color = Color(settings.cursorColor),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Tap the highlighted switch to turn on Dark Mode.",
                            color = Color(settings.overlayTextColor),
                            fontSize = 13.sp
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Cursor accent", color = SkydiveMuted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                ColorSwatchRow(
                    colors = listOf(0xFF38BDF8.toInt(), 0xFF60A5FA.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(), 0xFFF43F5E.toInt()),
                    selected = settings.cursorColor
                ) { c -> onUpdate { it.copy(cursorColor = c) } }

                Spacer(Modifier.height(10.dp))
                Text("Reply bubble theme", color = SkydiveMuted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                val themes = listOf(
                    Triple("Obsidian", 0xEB0F172A.toInt(), 0xFFF8FAFC.toInt()),
                    Triple("Contrast", 0xF5111111.toInt(), 0xFFFDE047.toInt()),
                    Triple("Light", 0xF2F8FAFC.toInt(), 0xFF0F172A.toInt()),
                    Triple("Ocean", 0xEB0C2D48.toInt(), 0xFFE0F2FE.toInt())
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    themes.forEach { (name, bg, fg) ->
                        FilterChip(
                            selected = settings.overlayBgColor == bg,
                            onClick = { onUpdate { it.copy(overlayBgColor = bg, overlayTextColor = fg) } },
                            label = { Text(name, fontSize = 11.5.sp) }
                        )
                    }
                }
            }
        }

        // BYOK AI Provider
        item {
            SettingsCard("AI Model Backend (BYOK)", "Works offline with built-in local commands, or connect any vision model.") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(AiProvider.OPENAI, AiProvider.GEMINI).forEach { p ->
                            FilterChip(
                                selected = settings.provider == p,
                                onClick = {
                                    if (settings.provider != p) onUpdate {
                                        it.copy(provider = p, baseUrl = p.defaultBaseUrl, modelName = p.defaultModel)
                                    }
                                },
                                label = { Text(p.label, fontSize = 11.5.sp) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(AiProvider.ANTHROPIC_COMPAT, AiProvider.LOCAL_OLLAMA).forEach { p ->
                            FilterChip(
                                selected = settings.provider == p,
                                onClick = {
                                    if (settings.provider != p) onUpdate {
                                        it.copy(provider = p, baseUrl = p.defaultBaseUrl, modelName = p.defaultModel)
                                    }
                                },
                                label = { Text(p.label, fontSize = 11.5.sp) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(AiProvider.CLAUDE, AiProvider.CHATGPT).forEach { p ->
                            FilterChip(
                                selected = settings.provider == p,
                                onClick = {
                                    if (settings.provider != p) onUpdate {
                                        it.copy(provider = p, baseUrl = p.defaultBaseUrl, modelName = p.defaultModel)
                                    }
                                },
                                label = { Text(p.label, fontSize = 11.5.sp) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                val chatGpt = settings.provider == AiProvider.CHATGPT
                if (chatGpt) {
                    Text(
                        "Uses your ChatGPT plan instead of an API key. Sign-in opens in your browser.",
                        color = SkydiveMuted,
                        fontSize = 12.sp
                    )
                    OutlinedButton(
                        onClick = if (settings.chatGptSignedIn) onChatGptSignOut else onChatGptSignIn,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, SkydiveBorder)
                    ) {
                        Text(if (settings.chatGptSignedIn) "Sign out of ChatGPT" else "Sign in with ChatGPT", color = SkydiveText)
                    }
                    if (chatGptStatus.isNotEmpty()) Text(chatGptStatus, color = SkydiveMuted, fontSize = 12.sp)
                    chatGptModels.forEach { model ->
                        FilterChip(
                            selected = settings.modelName == model,
                            onClick = { onUpdate { it.copy(modelName = model) } },
                            label = { Text(model, fontSize = 11.5.sp) }
                        )
                    }
                }
                if (!chatGpt) OutlinedTextField(
                    value = settings.baseUrl,
                    onValueChange = { v -> onUpdate { it.copy(baseUrl = v) } },
                    label = { Text("API Base URL") },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                if (settings.onOpenRouter) {
                    Text("Model strength. Auto picks one for each task.", color = SkydiveMuted, fontSize = 12.sp)
                    Strength.entries.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { s ->
                                FilterChip(
                                    selected = settings.strength == s.name,
                                    onClick = { onUpdate { it.copy(strength = s.name) } },
                                    label = { Text(s.label, fontSize = 11.5.sp) }
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = settings.modelName,
                    onValueChange = { v -> onUpdate { it.copy(modelName = v) } },
                    label = { Text("Model name") },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (settings.onOpenRouter) {
                    Text("For \"My model\", type a name or tap one.", color = SkydiveMuted, fontSize = 12.sp)
                    // ponytail: fixed list, checked on OpenRouter 2026-12-29; fetch /models if it goes stale too often.
                    listOf(
                        "moonshotai/kimi-k3.2-flash",
                        "deepseek/deepseek-v4.1-flash",
                        "qwen/qwen3.8-flash",
                        "anthropic/claude-haiku-5.5",
                        "openai/gpt-6-luna",
                        "google/gemini-3.1-flash-lite"
                    ).forEach { model ->
                        FilterChip(
                            selected = settings.modelName == model,
                            onClick = { onUpdate { it.copy(modelName = model, strength = Strength.MINE.name) } },
                            label = { Text(model, fontSize = 11.5.sp) }
                        )
                    }
                }
                if (settings.provider == AiProvider.CLAUDE) {
                    listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-haiku-5-5").forEach { model ->
                        FilterChip(
                            selected = settings.modelName == model,
                            onClick = { onUpdate { it.copy(modelName = model) } },
                            label = { Text(model, fontSize = 11.5.sp) }
                        )
                    }
                    Text(
                        "If Claude's safety check declines a request, another Claude model may answer it instead.",
                        color = SkydiveMuted,
                        fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                if (!chatGpt) OutlinedTextField(
                    value = settings.apiKey,
                    onValueChange = { v -> onUpdate { it.copy(apiKey = v) } },
                    label = { Text("API Key (stored locally on device)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            SettingsCard("My details for forms", "Saved encrypted on this phone. The AI asks for them by name and never receives the values.") {
                Details.FIELDS.forEach { field ->
                    var value by remember { mutableStateOf(details.get(field).orEmpty()) }
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it; details.put(field, it) },
                        label = { Text(field.replaceFirstChar(Char::uppercase)) },
                        singleLine = true,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text("Don't put passwords or card numbers here.", color = SkydiveMuted, fontSize = 11.5.sp)
            }
        }

        // Custom Instructions & Privacy
        item {
            SettingsCard("Custom Instructions & Privacy", "Standing rules respected by Skynomad on every action.") {
                OutlinedTextField(
                    value = settings.customInstructions,
                    onValueChange = { v -> onUpdate { it.copy(customInstructions = v) } },
                    label = { Text("Standing preferences") },
                    minLines = 2,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                ToggleRow("Keep a history of commands on this phone", settings.keepLocalTranscript) { v ->
                    onUpdate { it.copy(keepLocalTranscript = v) }
                }
                Text(
                    "Privacy guarantee: Screen video frames and microphone audio are processed ephemerally in memory and never saved on disk.",
                    color = SkydiveMuted,
                    fontSize = 11.5.sp
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onResetMemory,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, SkydiveBorder)
                ) {
                    Text("Reset Skynomad Instructions", color = SkydiveText)
                }
            }
        }
    }
}

@Composable
internal fun SettingsCard(title: String, subtitle: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SkydiveSurface),
        border = BorderStroke(1.dp, SkydiveBorder),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, color = SkydiveText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = SkydiveMuted, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    // Wraps onto a second line on narrow screens.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label -> FilterChip(selected = i == selected, onClick = { onPick(i) }, label = { Text(label) }) }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = SkydiveText, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = SkydiveBlue)
        )
    }
}

@Composable
private fun ColorSwatchRow(colors: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        colors.forEach { argb ->
            val isSel = argb == selected
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(if (isSel) 3.dp else 1.dp, if (isSel) Color.White else SkydiveBorder, CircleShape)
                    .clickable { onPick(argb) }
            )
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = SkydiveCyan,
    unfocusedBorderColor = SkydiveBorder,
    focusedTextColor = SkydiveText,
    unfocusedTextColor = SkydiveText,
    focusedLabelColor = SkydiveCyan,
    unfocusedLabelColor = SkydiveMuted
)

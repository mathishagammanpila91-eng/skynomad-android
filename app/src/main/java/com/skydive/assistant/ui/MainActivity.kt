package com.skydive.assistant.ui

import androidx.compose.material.icons.rounded.BarChart
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.skydive.assistant.data.AiProvider
import com.skydive.assistant.data.Secrets
import kotlin.coroutines.cancellation.CancellationException
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.data.Backup
import com.skydive.assistant.service.Reminders
import com.skydive.assistant.service.SkydiveOverlayService
import kotlinx.coroutines.CompletableDeferred
import android.widget.Toast
import com.skydive.assistant.ui.theme.SkydiveBg
import com.skydive.assistant.ui.theme.SkydiveBlue
import com.skydive.assistant.ui.theme.SkydiveCyan
import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveSurface
import com.skydive.assistant.ui.theme.SkydiveTheme

class MainActivity : ComponentActivity() {

    private var permissionSnapshot by mutableStateOf(
        PermissionSnapshot(overlayGranted = false, accessibilityGranted = false, micGranted = false, notificationGranted = true)
    )

    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshPermissions()
    }

    /** One or more ordinary permissions: from the setup list, or asked for by a running command. */
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissions()
        permissionAnswer?.let { answer ->
            permissionAnswer = null
            moveTaskToBack(true) // back to the app the command was working in
            answer.complete(Unit)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        askFor(intent)
    }

    private fun askFor(intent: Intent) {
        val wanted = intent.getStringArrayExtra(EXTRA_PERMISSIONS) ?: return
        intent.removeExtra(EXTRA_PERMISSIONS)
        if (permissionAnswer != null) permissionLauncher.launch(wanted)
    }

    /** Asks once; when Android won't show the question any more, opens the app's settings page instead. */
    private fun request(vararg permissions: String) {
        val asked = getSharedPreferences("skynomad_asked", MODE_PRIVATE)
        if (permissions.any { asked.getBoolean(it, false) && !shouldShowRequestPermissionRationale(it) }) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            return
        }
        asked.edit().apply { permissions.forEach { putBoolean(it, true) } }.apply()
        permissionLauncher.launch(arrayOf(*permissions))
    }

    private fun open(intent: Intent) = runCatching { startActivity(intent) }

    private val backupSaver = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@registerForActivityResult
        val app = SkydiveApp.instance
        val ok = runCatching {
            contentResolver.openOutputStream(uri)!!.use { it.write(Backup.export(app.settingsRepository.settings.value, app.library.data.value).toByteArray()) }
        }.isSuccess
        Toast.makeText(this, if (ok) "Backup saved" else "Couldn't save the backup", Toast.LENGTH_LONG).show()
    }

    private var modelStatus by mutableStateOf("")
    private var chatGptStatus by mutableStateOf("")
    private var chatGptModels by mutableStateOf(emptyList<String>())

    private fun signInToChatGpt() {
        val app = SkydiveApp.instance
        chatGptStatus = "Waiting for you to finish signing in in the browser…"
        lifecycleScope.launch {
            try {
                app.chatGpt.signIn()
                app.settingsRepository.update { it.copy(chatGptSignedIn = true) }
                loadChatGptModels()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chatGptStatus = e.message ?: "Sign-in didn't finish. Try again."
            }
        }
    }

    private fun loadChatGptModels() {
        val app = SkydiveApp.instance
        if (!app.chatGpt.signedIn) return
        lifecycleScope.launch {
            try {
                chatGptModels = app.chatGpt.models()
                chatGptStatus = "Signed in."
                app.settingsRepository.update {
                    if (it.provider != AiProvider.CHATGPT || it.modelName in chatGptModels) it
                    else it.copy(modelName = chatGptModels.firstOrNull().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chatGptStatus = "Couldn't read the model list: ${e.message.orEmpty().take(120)}"
            }
        }
    }

    private fun showModelStatus() {
        val model = SkydiveApp.instance.agentEngine.localModel
        modelStatus = if (model.available()) "Ready (${model.sizeMb()} MB)" else "No model yet"
    }

    private var whisperStatus by mutableStateOf("")
    private var voiceLockStatus by mutableStateOf("")
    private var teachStatus by mutableStateOf("")

    private fun teachWords(phrase: String) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 41)
            return
        }
        if (teachStatus.startsWith("Listening")) return
        teachStatus = "Listening: say \"$phrase\""
        SkydiveApp.instance.voiceController.teach(phrase) { teachStatus = it }
    }

    private val recorder = com.skydive.assistant.voice.VoiceRecorder()
    private val voiceSamples = ArrayList<FloatArray>()
    private var voiceRecording by mutableStateOf(false)
    private var voicePaused by mutableStateOf(false)

    private fun recordVoice() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 41)
            return
        }
        if (voiceRecording || voiceLockStatus.startsWith("Downloading")) return
        val voice = SkydiveApp.instance.voiceController
        lifecycleScope.launch {
            if (!voice.lock.downloaded()) {
                voiceLockStatus = "Downloading the voice model (30 MB)…"
                if (!voice.lock.download()) {
                    voiceLockStatus = "The download didn't finish. Try again."
                    return@launch
                }
            }
            voice.stopConversation()
            voiceRecording = true
            voicePaused = false
            val step = "Sentence ${voiceSamples.size + 1} of 3"
            voiceLockStatus = "$step: say a full sentence, then tap Stop"
            // Posted so the mic is free: the stop above is posted too.
            window.decorView.post {
                if (voiceRecording) recorder.start(
                    onTick = { t -> runOnUiThread { if (voiceRecording && !voicePaused) voiceLockStatus = "$step: recording ${t / 10} s. Tap Stop when done." } },
                    onEnd = { runOnUiThread { stopVoice() } }
                )
            }
        }
    }

    private fun pauseVoice() {
        if (!voiceRecording) return
        voicePaused = !voicePaused
        recorder.paused = voicePaused
        voiceLockStatus = if (voicePaused) "Paused. Tap Resume to carry on." else "Recording…"
    }

    private fun stopVoice() {
        if (!voiceRecording) return
        voiceRecording = false
        val samples = recorder.stop()
        // 1.5 seconds of talking, at 16,000 samples a second.
        if (samples.size < 24_000) {
            voiceLockStatus = "I didn't catch enough. Tap Record and say sentence ${voiceSamples.size + 1} again."
            return
        }
        voiceSamples.add(samples)
        if (voiceSamples.size < 3) {
            voiceLockStatus = "Got sentence ${voiceSamples.size} of 3. Tap Record for the next one."
            return
        }
        val recordings = voiceSamples.toList()
        voiceSamples.clear()
        voiceLockStatus = "Saving…"
        lifecycleScope.launch {
            val lock = SkydiveApp.instance.voiceController.lock
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { lock.enroll(recordings) }
            voiceLockStatus = if (ok) "Your voice is saved. Turn on \"Only my voice\"." else "That didn't work. Try again."
        }
    }

    override fun onStop() {
        super.onStop()
        // The microphone never stays on once the app is out of sight.
        if (voiceRecording) {
            voiceRecording = false
            recorder.stop()
            voiceLockStatus = "Recording stopped. Tap Record to try that sentence again."
        }
    }

    private fun showWhisperStatus() {
        if (!whisperStatus.startsWith("Downloading")) whisperStatus = if (SkydiveApp.instance.voiceController.ear.ready()) "Downloaded" else "Not downloaded"
    }

    private fun downloadWhisper() {
        if (whisperStatus.startsWith("Downloading")) return
        if (getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered) {
            Toast.makeText(this, "Connect to Wi-Fi first: the download is about 375 MB.", Toast.LENGTH_LONG).show()
            return
        }
        whisperStatus = "Downloading… keep Skynomad open"
        lifecycleScope.launch {
            val app = SkydiveApp.instance
            val ok = app.voiceController.ear.download { p -> whisperStatus = "Downloading… $p%" }
            whisperStatus = ""
            showWhisperStatus()
            if (ok) app.settingsRepository.update { it.copy(whisper = true) }
            else Toast.makeText(this@MainActivity, "The download didn't finish. Tap Download to try again.", Toast.LENGTH_LONG).show()
        }
    }

    private val modelOpener = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        modelStatus = "Copying the model. This can take a few minutes."
        lifecycleScope.launch {
            val ok = SkydiveApp.instance.agentEngine.localModel.import(uri)
            showModelStatus()
            if (!ok) Toast.makeText(this@MainActivity, "That isn't a .litertlm model file.", Toast.LENGTH_LONG).show()
        }
    }

    private val backupOpener = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        val app = SkydiveApp.instance
        runCatching {
            val text = contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            Backup.read(text, app.settingsRepository.settings.value)
        }.onSuccess { (settings, saved) ->
            val hadKey = app.settingsRepository.settings.value.apiKey.isNotBlank()
            app.settingsRepository.update { settings }
            // Added to what is there, so restoring never loses a newer note.
            app.library.update {
                it.copy(
                    notes = (it.notes + saved.notes).distinct().sortedByDescending { n -> n.at },
                    reminders = (it.reminders + saved.reminders.filter { r -> r.at > System.currentTimeMillis() }).distinctBy { r -> r.id }.sortedBy { r -> r.at },
                    shortcuts = it.shortcuts + saved.shortcuts,
                    nicknames = it.nicknames + saved.nicknames,
                    heard = it.heard + saved.heard,
                    quick = it.quick + saved.quick,
                    routines = it.routines + saved.routines
                )
            }
            Reminders.scheduleAll(this)
            Toast.makeText(this, if (hadKey && app.settingsRepository.settings.value.apiKey.isBlank()) "Restored. The AI address changed, so enter your API key again." else "Backup restored", Toast.LENGTH_LONG).show()
        }.onFailure { Toast.makeText(this, "That isn't a Skynomad backup", Toast.LENGTH_LONG).show() }
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshPermissions()
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            SkydiveOverlayService.attachProjection(this, res.resultCode, res.data!!)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()

        val app = SkydiveApp.instance
        askFor(intent)

        showModelStatus()
        showWhisperStatus()
        loadChatGptModels()
        setContent {
            SkydiveTheme {
                val state by app.sessionManager.state.collectAsState()
                val settings by app.settingsRepository.settings.collectAsState()
                val library by app.library.data.collectAsState()
                var tab by remember { mutableIntStateOf(0) }

                Scaffold(
                    containerColor = SkydiveBg,
                    bottomBar = {
                        NavigationBar(containerColor = SkydiveSurface) {
                            val items = listOf(
                                Triple("Home", Icons.Rounded.Home, 0),
                                Triple("Playground", Icons.Rounded.TouchApp, 1),
                                Triple("Saved", Icons.Rounded.Bookmarks, 3),
                                Triple("Settings", Icons.Rounded.Settings, 2),
                                Triple("Usage", Icons.Rounded.BarChart, 4)
                            )
                            items.forEach { (label, icon, idx) ->
                                NavigationBarItem(
                                    selected = tab == idx,
                                    onClick = { tab = idx },
                                    icon = { Icon(icon, contentDescription = label) },
                                    label = { Text(label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = SkydiveCyan,
                                        selectedTextColor = SkydiveCyan,
                                        indicatorColor = SkydiveBlue.copy(alpha = 0.25f),
                                        unselectedIconColor = SkydiveMuted,
                                        unselectedTextColor = SkydiveMuted
                                    )
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (tab) {
                            0 -> HomeScreen(
                                state = state,
                                settings = settings,
                                permissions = permissionSnapshot,
                                onToggleOverlay = {
                                    if (state.isOverlayActive) {
                                        SkydiveOverlayService.stop(this@MainActivity)
                                    } else {
                                        if (!permissionSnapshot.overlayGranted && !permissionSnapshot.accessibilityGranted) {
                                            PermissionHelper.openOverlaySettings(this@MainActivity)
                                        } else {
                                            SkydiveOverlayService.start(this@MainActivity)
                                        }
                                    }
                                },
                                onSelectMode = { mode ->
                                    app.settingsRepository.update { it.copy(executionMode = mode) }
                                },
                                onRequestOverlay = { PermissionHelper.openOverlaySettings(this@MainActivity) },
                                onRequestAccessibility = { PermissionHelper.openAccessibilitySettings(this@MainActivity) },
                                onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                onRequestNotifications = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                onRequestWriteSettings = { PermissionHelper.openWriteSettings(this@MainActivity) },
                                onRequestNotificationReading = { open(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                                onRequestPeople = { request(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS) },
                                onRequestPhotos = { request(PermissionHelper.photos) },
                                onRequestFiles = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) open(PermissionHelper.allFilesIntent(this@MainActivity))
                                    else request(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                },
                                onRequestDnd = { open(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
                                onRequestVision = {
                                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                    projectionLauncher.launch(mgr.createScreenCaptureIntent())
                                },
                                onRunPrompt = { prompt ->
                                    if (!state.isOverlayActive && (permissionSnapshot.overlayGranted || permissionSnapshot.accessibilityGranted)) {
                                        SkydiveOverlayService.start(this@MainActivity)
                                    }
                                    app.agentEngine.submitPrompt(prompt)
                                },
                                onClearActivities = { app.sessionManager.clearActivities() }
                            )

                            1 -> PlaygroundScreen(
                                state = state,
                                onEnsureOverlayStarted = {
                                    if (!permissionSnapshot.overlayGranted && !permissionSnapshot.accessibilityGranted) {
                                        PermissionHelper.openOverlaySettings(this@MainActivity)
                                    } else if (!state.isOverlayActive) {
                                        SkydiveOverlayService.start(this@MainActivity)
                                    }
                                },
                                onTogglePlaygroundDarkMode = { next ->
                                    app.sessionManager.updateState { it.copy(playgroundDarkMode = next) }
                                },
                                onSetChartType = { type ->
                                    app.sessionManager.updateState { it.copy(playgroundChartType = type) }
                                },
                                onSetLegendPosition = { pos ->
                                    app.sessionManager.updateState { it.copy(playgroundLegendPosition = pos) }
                                },
                                onShowBanner = { msg ->
                                    app.sessionManager.updateState { it.copy(playgroundNotificationBanner = msg) }
                                },
                                onRunScriptedDemo = { title, reply, actions, safety ->
                                    app.agentEngine.runScriptedDemo(title, reply, actions, safety)
                                }
                            )

                            2 -> SettingsScreen(
                                settings = settings,
                                onUpdate = { transform -> app.settingsRepository.update(transform) },
                                onResetMemory = {
                                    app.settingsRepository.resetMemory()
                                    app.library.update { it.copy(lessons = emptyList()) }
                                },
                                onBackup = { tryPicker { backupSaver.launch("skynomad-backup.json") } },
                                onRestore = { tryPicker { backupOpener.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) } },
                                modelStatus = modelStatus,
                                onPickModel = { tryPicker { modelOpener.launch(arrayOf("*/*")) } },
                                details = remember { Secrets(app, "skynomad_details") },
                                chatGptStatus = chatGptStatus,
                                chatGptModels = chatGptModels,
                                onChatGptSignIn = { signInToChatGpt() },
                                onChatGptSignOut = {
                                    app.chatGpt.signOut()
                                    chatGptModels = emptyList()
                                    chatGptStatus = ""
                                    app.settingsRepository.update { it.copy(chatGptSignedIn = false) }
                                },
                                onRemoveModel = {
                                    lifecycleScope.launch {
                                        app.agentEngine.localModel.remove()
                                        showModelStatus()
                                    }
                                },
                                whisperStatus = whisperStatus,
                                onDownloadWhisper = { downloadWhisper() },
                                voiceLockStatus = voiceLockStatus.ifEmpty { if (app.voiceController.lock.ready()) "Your voice is saved" else "Not set up" },
                                voiceRecording = voiceRecording,
                                voicePaused = voicePaused,
                                onRecordVoice = { recordVoice() },
                                onPauseVoice = { pauseVoice() },
                                onStopVoice = { stopVoice() },
                                teachStatus = teachStatus,
                                onTeachWords = { teachWords(it) },
                                onForgetWords = {
                                    app.voiceController.taught.forget()
                                    teachStatus = "Forgotten."
                                },
                                onRemoveWhisper = {
                                    app.voiceController.ear.remove()
                                    whisperStatus = ""
                                    showWhisperStatus()
                                }
                            )

                            4 -> UsageScreen()
                            3 -> SavedScreen(
                                library = library,
                                onUpdate = { transform -> app.library.update(transform) },
                                onRemoveReminder = { Reminders.remove(this@MainActivity, it) }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        com.skydive.assistant.SkydiveApp.instance.warmUp()
    }

    private fun refreshPermissions() {
        permissionSnapshot = PermissionHelper.snapshot(this)
    }

    /** Some phones have no file picker; that must not crash the app. */
    private fun tryPicker(launch: () -> Unit) {
        runCatching(launch).onFailure { Toast.makeText(this, "This phone has no file picker", Toast.LENGTH_LONG).show() }
    }

    companion object {
        const val EXTRA_PERMISSIONS = "permissions"

        /** Completed when the user has answered the permission question a command asked for. */
        @Volatile
        var permissionAnswer: CompletableDeferred<Unit>? = null
    }
}

package com.skydive.assistant.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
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
import com.skydive.assistant.service.SkydiveOverlayService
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

        setContent {
            SkydiveTheme {
                val state by app.sessionManager.state.collectAsState()
                val settings by app.settingsRepository.settings.collectAsState()
                var tab by remember { mutableIntStateOf(0) }

                Scaffold(
                    containerColor = SkydiveBg,
                    bottomBar = {
                        NavigationBar(containerColor = SkydiveSurface) {
                            val items = listOf(
                                Triple("Home", Icons.Rounded.Home, 0),
                                Triple("Playground", Icons.Rounded.TouchApp, 1),
                                Triple("Settings", Icons.Rounded.Settings, 2)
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
                                onResetMemory = { app.settingsRepository.resetMemory() }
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
    }

    private fun refreshPermissions() {
        permissionSnapshot = PermissionHelper.snapshot(this)
    }
}

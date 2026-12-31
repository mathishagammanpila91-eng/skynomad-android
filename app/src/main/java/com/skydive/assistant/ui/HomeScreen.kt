package com.skydive.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveRedEye
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.assistant.data.ActivityEntry
import com.skydive.assistant.data.ExecutionMode
import com.skydive.assistant.data.SessionUiState
import com.skydive.assistant.data.SkydiveSettings
import com.skydive.assistant.ui.theme.SkydiveAmber
import com.skydive.assistant.ui.theme.SkydiveBlue
import com.skydive.assistant.ui.theme.SkydiveBorder
import com.skydive.assistant.ui.theme.SkydiveCyan
import com.skydive.assistant.ui.theme.SkydiveGreen
import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveRed
import com.skydive.assistant.ui.theme.SkydiveSurface
import com.skydive.assistant.ui.theme.SkydiveSurfaceHigh
import com.skydive.assistant.ui.theme.SkydiveText

@Composable
fun HomeScreen(
    state: SessionUiState,
    settings: SkydiveSettings,
    permissions: PermissionSnapshot,
    onToggleOverlay: () -> Unit,
    onSelectMode: (ExecutionMode) -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestWriteSettings: () -> Unit,
    onRequestNotificationReading: () -> Unit,
    onRequestPeople: () -> Unit,
    onRequestPhotos: () -> Unit,
    onRequestFiles: () -> Unit,
    onRequestDnd: () -> Unit,
    onRequestVision: () -> Unit,
    onRunPrompt: (String) -> Unit,
    onClearActivities: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Launch Card
        item {
            HeroStatusCard(
                state = state,
                settings = settings,
                onToggleOverlay = onToggleOverlay,
                onSelectMode = onSelectMode
            )
        }

        item {
            val context = androidx.compose.ui.platform.LocalContext.current
            OutlinedButton(
                onClick = { context.startActivity(InterpreterActivity.intent(context, "")) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Interpreter: talk with someone in another language") }
        }

        // Permissions Setup Checklist
        item {
            SectionTitle("Setup Permissions", "Required for full screen & mouse control")
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = SkydiveSurface),
                border = BorderStroke(1.dp, SkydiveBorder),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PermissionRow(
                        icon = Icons.Rounded.Layers,
                        title = "Display over other apps",
                        subtitle = "Floating pill bar, AI cursor & annotations",
                        granted = permissions.overlayGranted,
                        onAction = onRequestOverlay
                    )
                    PermissionRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "Accessibility Screen Control",
                        subtitle = "Read UI elements & perform mouse taps/swipes",
                        granted = permissions.accessibilityGranted,
                        onAction = onRequestAccessibility
                    )
                    PermissionRow(
                        icon = Icons.Rounded.Mic,
                        title = "Microphone",
                        subtitle = "Real-time voice commands & live waveform",
                        granted = permissions.micGranted,
                        onAction = onRequestMic
                    )
                    PermissionRow(
                        icon = Icons.Rounded.Notifications,
                        title = "Notifications",
                        subtitle = "Quick Stop / Clear controls in shade",
                        granted = permissions.notificationGranted,
                        onAction = onRequestNotifications
                    )
                    PermissionRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "Brightness control (Optional)",
                        subtitle = "\"Reduce brightness\" by voice",
                        granted = permissions.writeSettingsGranted,
                        onAction = onRequestWriteSettings
                    )
                    PermissionRow(
                        icon = Icons.Rounded.MarkEmailUnread,
                        title = "Read notifications (Optional)",
                        subtitle = "\"Read my notifications\", \"Reply to Kasun\"",
                        granted = permissions.notificationReadingGranted,
                        onAction = onRequestNotificationReading
                    )
                    PermissionRow(
                        icon = Icons.Rounded.Contacts,
                        title = "Contacts, calls & texts (Optional)",
                        subtitle = "\"Call Amma\", \"Text Nimal\"",
                        granted = permissions.contactsGranted && permissions.callsGranted && permissions.smsGranted,
                        onAction = onRequestPeople
                    )
                    PermissionRow(
                        icon = Icons.Rounded.Photo,
                        title = "Photos (Optional)",
                        subtitle = "\"Send my last photo to Kasun\"",
                        granted = permissions.photosGranted,
                        onAction = onRequestPhotos
                    )
                    PermissionRow(
                        icon = Icons.Rounded.Folder,
                        title = "Files (Optional)",
                        subtitle = "Find files and edit your Excel & PowerPoint files",
                        granted = permissions.filesGranted,
                        onAction = onRequestFiles
                    )
                    PermissionRow(
                        icon = Icons.Rounded.DoNotDisturbOn,
                        title = "Do Not Disturb (Optional)",
                        subtitle = "\"Turn on do not disturb\"",
                        granted = permissions.dndGranted,
                        onAction = onRequestDnd
                    )
                    PermissionRow(
                        icon = Icons.Rounded.RemoveRedEye,
                        title = "Live Screen Vision (Optional)",
                        subtitle = "Ephemeral frames for BYOK Vision AI models",
                        granted = state.isMediaProjectionReady || permissions.accessibilityGranted,
                        actionLabel = if (state.isMediaProjectionReady) "Ready" else "Capture",
                        onAction = onRequestVision
                    )
                }
            }
        }

        // Quick Try Prompt Chips
        item {
            SectionTitle("Quick Commands", "Tap to run on the live Skynomad overlay")
            Spacer(Modifier.height(8.dp))
            val quickPrompts = listOf(
                "Open YouTube and search lo-fi",
                "Reduce brightness",
                "Go to WhatsApp",
                "Read my notifications",
                "Create a presentation about healthy food",
                "Check my setup",
                "Demo cursor tour",
                "Scroll down",
                "Clear annotations"
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickPrompts.forEach { cmd ->
                    Surface(
                        color = SkydiveSurfaceHigh,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, SkydiveBorder),
                        modifier = Modifier.clickable { onRunPrompt(cmd) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = SkydiveCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(cmd, color = SkydiveText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Live Session Feed Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionTitle("Live Session Log", "Local only — never uploads recordings")
                if (state.activities.isNotEmpty()) {
                    IconButton(onClick = onClearActivities) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear log", tint = SkydiveMuted)
                    }
                }
            }
        }

        if (state.activities.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = SkydiveSurface),
                    border = BorderStroke(1.dp, SkydiveBorder),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Launch Skynomad to see the top floating pill, animated mouse cursor, and live action trace here.",
                        color = SkydiveMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(state.activities, key = { it.id }) { entry ->
                ActivityRow(entry)
            }
        }
    }
}

@Composable
private fun HeroStatusCard(
    state: SessionUiState,
    settings: SkydiveSettings,
    onToggleOverlay: () -> Unit,
    onSelectMode: (ExecutionMode) -> Unit
) {
    val active = state.isOverlayActive
    val accent by animateColorAsState(if (active) SkydiveCyan else SkydiveBlue, label = "heroAccent")

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        Color(0xFF0F2547),
                        Color(0xFF0C1528),
                        Color(0xFF091120)
                    )
                )
            )
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
            .padding(20.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(SkydiveBlue, SkydiveCyan))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Mouse, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            "Skynomad",
                            color = SkydiveText,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (active) "Overlay active · ${state.status.label}" else "Control Android at the speed of thought",
                            color = if (active) SkydiveCyan else SkydiveMuted,
                            fontSize = 12.5.sp
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (active) SkydiveGreen else SkydiveMuted.copy(alpha = 0.4f))
                )
            }

            Spacer(Modifier.height(16.dp))

            // Mode selector pills
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExecutionMode.entries.forEach { mode ->
                    val selected = settings.executionMode == mode
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectMode(mode) },
                        label = { Text(mode.shortLabel, fontWeight = FontWeight.SemiBold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                            selectedLabelColor = SkydiveCyan,
                            containerColor = Color.White.copy(alpha = 0.05f),
                            labelColor = SkydiveMuted
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = SkydiveBorder,
                            selectedBorderColor = SkydiveCyan
                        )
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Telemetry strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MiniStat("Speed", settings.actionSpeed.label, Modifier.weight(1f))
                MiniStat("Steps", state.stepsExecuted.toString(), Modifier.weight(1f))
                MiniStat("Latency", if (state.averageLatencyMs > 0) "${state.averageLatencyMs}ms" else "—", Modifier.weight(1f))
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = onToggleOverlay,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (active) SkydiveRed else SkydiveBlue,
                    contentColor = Color.White
                )
            ) {
                Icon(
                    if (active) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (active) "Stop Skynomad Overlay" else "Launch Skynomad Overlay & Cursor",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(label, color = SkydiveMuted, fontSize = 11.sp)
        Text(value, color = SkydiveText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String = "Enable",
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (granted) SkydiveGreen.copy(alpha = 0.16f) else SkydiveSurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (granted) SkydiveGreen else SkydiveCyan,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = SkydiveText, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = SkydiveMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (granted) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = "Granted", tint = SkydiveGreen, modifier = Modifier.size(22.dp))
        } else {
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, SkydiveCyan.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Text(actionLabel, color = SkydiveCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ActivityRow(entry: ActivityEntry) {
    val badgeColor = when (entry.role) {
        "user" -> SkydiveBlue
        "safety" -> SkydiveAmber
        "action" -> SkydiveCyan
        else -> SkydiveGreen
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SkydiveSurface)
            .border(1.dp, SkydiveBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(badgeColor)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            entry.role.uppercase(),
            color = badgeColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(48.dp)
        )
        Text(
            entry.text,
            color = SkydiveText,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String? = null) {
    Column {
        Text(title, color = SkydiveText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, color = SkydiveMuted, fontSize = 12.sp)
        }
    }
}

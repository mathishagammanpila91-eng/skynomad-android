package com.skydive.assistant.ui

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.SessionUiState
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
import java.util.UUID

/**
 * Interactive Practice Arena mirroring OpenAI Skydive's official examples:
 * 1) "Where do I turn on dark mode?" -> Guide mode circles & points to the switch
 * 2) "Turn on dark mode for me" -> AI cursor glides onto the exact toggle & flips it
 * 3) "Turn this into a bar chart and move the legend below" -> Multi-step live demo
 * 4) "Send message" -> Triggers Skydive's real-time Safety Review pause with Approve/Cancel
 */
@Composable
fun PlaygroundScreen(
    state: SessionUiState,
    onEnsureOverlayStarted: () -> Unit,
    onTogglePlaygroundDarkMode: (Boolean) -> Unit,
    onSetChartType: (String) -> Unit,
    onSetLegendPosition: (String) -> Unit,
    onShowBanner: (String) -> Unit,
    onRunScriptedDemo: (title: String, reply: String, actions: List<AgentAction>, safety: SafetyPrompt?) -> Unit
) {
    var darkSwitchCenter by remember { mutableStateOf(Offset(760f, 520f)) }
    var barChipCenter by remember { mutableStateOf(Offset(420f, 980f)) }
    var legendBottomCenter by remember { mutableStateOf(Offset(640f, 1080f)) }
    var sendBtnCenter by remember { mutableStateOf(Offset(760f, 1450f)) }

    val cardBg = if (state.playgroundDarkMode) SkydiveSurface else Color(0xFFF1F5F9)
    val cardText = if (state.playgroundDarkMode) SkydiveText else Color(0xFF0F172A)
    val cardSub = if (state.playgroundDarkMode) SkydiveMuted else Color(0xFF475569)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionTitle(
                "Skynomad Practice Arena",
                "Try Guide annotations, AI cursor control & safety prompts — no API key needed"
            )
        }

        if (!state.isOverlayActive) {
            item {
                Button(
                    onClick = onEnsureOverlayStarted,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue)
                ) {
                    Icon(Icons.Rounded.TouchApp, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Turn On Overlay & Cursor to Run Demos", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Demo Launcher Row
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DemoButton(
                        title = "Guide: Dark Mode",
                        accent = SkydiveCyan,
                        modifier = Modifier.weight(1f)
                    ) {
                        onEnsureOverlayStarted()
                        onRunScriptedDemo(
                            "Where do I turn on dark mode?",
                            "Right here! I circled the Dark Mode switch for you.",
                            listOf(
                                AgentAction.ClearAnnotations,
                                AgentAction.AnnotateCircle(darkSwitchCenter.x, darkSwitchCenter.y, 76f, null),
                                AgentAction.AnnotateArrow(
                                    (darkSwitchCenter.x - 240f).coerceAtLeast(80f),
                                    (darkSwitchCenter.y - 120f).coerceAtLeast(220f),
                                    darkSwitchCenter.x - 72f,
                                    darkSwitchCenter.y,
                                    "Toggle Dark Mode here"
                                )
                            ),
                            null
                        )
                    }
                    DemoButton(
                        title = "Act: Flip Switch",
                        accent = SkydiveGreen,
                        modifier = Modifier.weight(1f)
                    ) {
                        onEnsureOverlayStarted()
                        val target = !state.playgroundDarkMode
                        onRunScriptedDemo(
                            "Can you toggle dark mode for me?",
                            if (target) "Switching preview to Dark Mode." else "Switching preview to Light Mode.",
                            listOf(
                                AgentAction.ClearAnnotations,
                                AgentAction.Tap(darkSwitchCenter.x, darkSwitchCenter.y, "Dark Mode switch")
                            ),
                            null
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DemoButton(
                        title = "Act: Bar Chart",
                        accent = SkydiveBlue,
                        modifier = Modifier.weight(1f)
                    ) {
                        onEnsureOverlayStarted()
                        onRunScriptedDemo(
                            "Turn this into a bar chart and put legend below",
                            "Changing to Bar chart and moving legend to Bottom.",
                            listOf(
                                AgentAction.ClearAnnotations,
                                AgentAction.Tap(barChipCenter.x, barChipCenter.y, "Bar"),
                                AgentAction.Tap(legendBottomCenter.x, legendBottomCenter.y, "Bottom")
                            ),
                            null
                        )
                    }
                    DemoButton(
                        title = "Safety: Send Demo",
                        accent = SkydiveAmber,
                        modifier = Modifier.weight(1f)
                    ) {
                        onEnsureOverlayStarted()
                        onRunScriptedDemo(
                            "Send the invoice email now",
                            "Pausing for your review before sending.",
                            listOf(
                                AgentAction.ClearAnnotations,
                                AgentAction.AnnotateCircle(sendBtnCenter.x, sendBtnCenter.y, 70f, "Requires approval"),
                                AgentAction.Tap(sendBtnCenter.x, sendBtnCenter.y, "Send")
                            ),
                            SafetyPrompt(
                                id = UUID.randomUUID().toString(),
                                title = "Confirm before sending",
                                reason = "Sending messages is irreversible. Review recipient & content.",
                                actionSummary = "Tap \"Send\" to alice@example.com",
                                countdownSeconds = 5
                            )
                        )
                    }
                }
            }
        }

        // Mock Display Settings Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, SkydiveBorder),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (state.playgroundDarkMode) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                        contentDescription = null,
                        tint = if (state.playgroundDarkMode) SkydiveCyan else SkydiveAmber,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Dark mode", color = cardText, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Mock Settings panel for Guide & Act", color = cardSub, fontSize = 12.sp)
                    }
                    Switch(
                        checked = state.playgroundDarkMode,
                        onCheckedChange = onTogglePlaygroundDarkMode,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = SkydiveBlue
                        ),
                        modifier = Modifier.onGloballyPositioned { coords ->
                            val b = coords.boundsInWindow()
                            darkSwitchCenter = Offset(b.center.x, b.center.y)
                        }
                    )
                }
            }
        }

        // Mock Slide Chart Editor Card (OpenAI Help Center example!)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = SkydiveSurface),
                border = BorderStroke(1.dp, SkydiveBorder),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AutoGraph, contentDescription = null, tint = SkydiveCyan)
                        Spacer(Modifier.width(8.dp))
                        Text("Slide · Q4 Growth Chart", color = SkydiveText, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                    Spacer(Modifier.height(10.dp))

                    if (state.playgroundLegendPosition == "Top") {
                        ChartLegendRow()
                        Spacer(Modifier.height(8.dp))
                    }

                    // Live chart preview canvas
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0A1120))
                            .padding(12.dp)
                    ) {
                        val bars = listOf(0.45f, 0.72f, 0.60f, 0.92f, 0.78f)
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            if (state.playgroundChartType == "Bar") {
                                val slot = w / bars.size
                                bars.forEachIndexed { idx, v ->
                                    val bh = h * v
                                    drawRoundRect(
                                        color = if (idx == 3) Color(0xFF38BDF8) else Color(0xFF2563EB),
                                        topLeft = Offset(idx * slot + slot * 0.18f, h - bh),
                                        size = Size(slot * 0.64f, bh),
                                        cornerRadius = CornerRadius(10f, 10f)
                                    )
                                }
                            } else {
                                val path = Path()
                                bars.forEachIndexed { idx, v ->
                                    val x = idx * (w / (bars.size - 1))
                                    val y = h - h * v
                                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                drawPath(path, color = Color(0xFF38BDF8), style = Stroke(width = 6f))
                                bars.forEachIndexed { idx, v ->
                                    val x = idx * (w / (bars.size - 1))
                                    val y = h - h * v
                                    drawCircle(color = Color.White, radius = 8f, center = Offset(x, y))
                                }
                            }
                        }
                    }

                    if (state.playgroundLegendPosition == "Bottom") {
                        Spacer(Modifier.height(8.dp))
                        ChartLegendRow()
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Type:", color = SkydiveMuted, fontSize = 12.sp)
                        listOf("Line", "Bar").forEach { type ->
                            FilterChip(
                                selected = state.playgroundChartType == type,
                                onClick = { onSetChartType(type) },
                                label = { Text(type) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                                    selectedLabelColor = SkydiveCyan
                                ),
                                modifier = if (type == "Bar") Modifier.onGloballyPositioned { c ->
                                    val b = c.boundsInWindow()
                                    barChipCenter = Offset(b.center.x, b.center.y)
                                } else Modifier
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Legend:", color = SkydiveMuted, fontSize = 12.sp)
                        listOf("Top", "Bottom").forEach { pos ->
                            FilterChip(
                                selected = state.playgroundLegendPosition == pos,
                                onClick = { onSetLegendPosition(pos) },
                                label = { Text(pos) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                                    selectedLabelColor = SkydiveCyan
                                ),
                                modifier = if (pos == "Bottom") Modifier.onGloballyPositioned { c ->
                                    val b = c.boundsInWindow()
                                    legendBottomCenter = Offset(b.center.x, b.center.y)
                                } else Modifier
                            )
                        }
                    }
                }
            }
        }

        // Mock Sensitive Action Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = SkydiveSurface),
                border = BorderStroke(1.dp, SkydiveAmber.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Draft Email · Sensitive Action Test", color = SkydiveAmber, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("To: alice@example.com — Subject: Q4 Invoice", color = SkydiveText, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    state.playgroundNotificationBanner?.let { banner ->
                        Text(banner, color = SkydiveGreen, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { onShowBanner("Draft deleted locally.") },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, SkydiveRed.copy(alpha = 0.6f))
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = SkydiveRed, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Delete", color = SkydiveRed)
                        }
                        Button(
                            onClick = { onShowBanner("Mock email sent to alice@example.com!") },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = SkydiveAmber, contentColor = Color(0xFF0F172A)),
                            modifier = Modifier.onGloballyPositioned { c ->
                                val b = c.boundsInWindow()
                                sendBtnCenter = Offset(b.center.x, b.center.y)
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartLegendRow() {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(SkydiveBlue))
            Spacer(Modifier.width(5.dp))
            Text("Organic", color = SkydiveMuted, fontSize = 11.5.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(SkydiveCyan))
            Spacer(Modifier.width(5.dp))
            Text("Peak Month", color = SkydiveMuted, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun DemoButton(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = SkydiveSurfaceHigh,
            contentColor = accent
        ),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

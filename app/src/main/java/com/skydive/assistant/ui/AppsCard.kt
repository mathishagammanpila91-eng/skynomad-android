package com.skydive.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.skydive.assistant.SkydiveApp
import com.skydive.assistant.safety.AppRule
import com.skydive.assistant.safety.AppRules
import com.skydive.assistant.ui.theme.SkydiveBlue
import com.skydive.assistant.ui.theme.SkydiveCyan
import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveSurface
import com.skydive.assistant.ui.theme.SkydiveText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings entry and searchable list: what Skynomad may do in each installed app. */
@Composable
fun AppsCard() {
    var open by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppRules.Info>?>(null) }
    val rules = SkydiveApp.instance.appRules

    LaunchedEffect(open) {
        if (apps == null || open) apps = withContext(Dispatchers.IO) { rules.installed() }
    }
    val blocked = apps.orEmpty().filter { it.rule == AppRule.BLOCK }

    SettingsCard("Apps Skynomad may use", "Banks, wallets and password apps start on \"Don't allow\". Everything else starts on \"Always allow\"; you are still asked before paying, deleting or sending.") {
        Text(
            if (apps == null) "Looking at your apps…"
            else if (blocked.isEmpty()) "No app is set to \"Don't allow\". Check that your bank apps aren't missing."
            else "Don't allow: ${blocked.joinToString { it.label }}",
            color = SkydiveText, fontSize = 13.sp
        )
        if (!rules.reviewed) Text("Please check this list once. Names can't catch every bank.", color = SkydiveCyan, fontSize = 12.sp)
        TextButton(onClick = { open = true }) { Text("Choose for each app", color = SkydiveCyan) }
    }

    if (open) {
        var query by remember { mutableStateOf("") }
        val close = {
            rules.reviewed = true
            open = false
        }
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(SkydiveSurface).systemBarsPadding().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Apps Skynomad may use", color = SkydiveText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = close) { Text("Done", color = SkydiveCyan) }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    items(apps.orEmpty().filter { it.label.contains(query.trim(), ignoreCase = true) }, key = { it.packageName }) { app ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(app.label, color = SkydiveText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            app.kind?.let { Text("Found as: ${it.label}", color = SkydiveMuted, fontSize = 11.sp) }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AppRule.entries.forEach { rule ->
                                    FilterChip(
                                        selected = app.rule == rule,
                                        onClick = {
                                            rules.set(app.packageName, rule)
                                            apps = apps.orEmpty().map { if (it.packageName == app.packageName) it.copy(rule = rule) else it }
                                        },
                                        label = { Text(rule.label, fontSize = 11.sp) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = SkydiveBlue.copy(alpha = 0.35f),
                                            selectedLabelColor = SkydiveCyan
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

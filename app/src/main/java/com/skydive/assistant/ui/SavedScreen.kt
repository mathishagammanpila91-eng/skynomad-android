package com.skydive.assistant.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.OutlinedTextField
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.assistant.data.LibraryData
import com.skydive.assistant.ui.theme.SkydiveCyan
import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveText

/** Everything saved by voice, plus the history of what Skynomad did. */
@Composable
fun SavedScreen(library: LibraryData, onUpdate: ((LibraryData) -> LibraryData) -> Unit, onRemoveReminder: (Int) -> Unit) {
    val context = LocalContext.current
    fun date(ms: Long) = DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SettingsCard("Reminders", "\"Remind me to pay the bill at 5\"") {
                library.reminders.forEach { r -> Entry(r.text, date(r.at)) { onRemoveReminder(r.id) } }
                Empty(library.reminders.isEmpty())
            }
        }
        item {
            SettingsCard("Notes", "\"Take a note: buy milk\"") {
                library.notes.forEach { n -> Entry(n.text, date(n.at)) { onUpdate { it.copy(notes = it.notes - n) } } }
                Empty(library.notes.isEmpty())
            }
        }
        item {
            SettingsCard("Routines", "\"When I say work mode, turn on do not disturb and open Slack\"") {
                library.shortcuts.forEach { (name, steps) -> Entry(name, steps) { onUpdate { it.copy(shortcuts = it.shortcuts - name) } } }
                Empty(library.shortcuts.isEmpty())
                NewRoutine(hasMorning = "good morning" in library.shortcuts) { phrase, steps ->
                    onUpdate { it.copy(shortcuts = it.shortcuts + (phrase to steps)) }
                }
            }
        }
        item {
            SettingsCard("Corrected names", "Learned when you answer \"Did you mean…?\"") {
                library.heard.forEach { (heard, name) -> Entry("Heard \"$heard\"", name) { onUpdate { it.copy(heard = it.heard - heard) } } }
                Empty(library.heard.isEmpty())
            }
        }
        item {
            SettingsCard("Taught routines", "\"Watch me work mode\"") {
                library.routines.forEach { (name, steps) -> Entry(name, steps.joinToString(", then ") { it.label }) { onUpdate { it.copy(routines = it.routines - name) } } }
                Empty(library.routines.isEmpty())
            }
        }
        item {
            SettingsCard("Shortcut answers", "Commands that only ever opened one thing, now done without the AI") {
                library.quick.forEach { (phrase, what) -> Entry(phrase, "Opens " + what.substringAfter(':')) { onUpdate { it.copy(quick = it.quick - phrase) } } }
                Empty(library.quick.isEmpty())
            }
        }
        item {
            SettingsCard("Slow or failed", "Commands worth telling me about") {
                val troubled = library.history.filter { it.troubled }.take(15)
                troubled.forEach { item -> Entry(item.command, "${item.seconds}s · ${item.result}") { onUpdate { it.copy(history = it.history - item) } } }
                Empty(troubled.isEmpty())
            }
        }
        item {
            SettingsCard("Nicknames", "\"My boss is Nimal Perera\"") {
                library.nicknames.forEach { (nick, name) -> Entry(nick, name) { onUpdate { it.copy(nicknames = it.nicknames - nick) } } }
                Empty(library.nicknames.isEmpty())
            }
        }
        item {
            SettingsCard("History", "What Skynomad did. Kept only on this phone.") {
                library.history.take(60).forEach { h -> Entry(h.command, "${date(h.at)} · ${h.result}") { onUpdate { it.copy(history = it.history - h) } } }
                Empty(library.history.isEmpty())
                if (library.history.isNotEmpty()) TextButton(onClick = { onUpdate { it.copy(history = emptyList()) } }) { Text("Clear history", color = SkydiveCyan) }
            }
        }
    }
}

/** One phrase that does several things, typed instead of spoken. */
@Composable
private fun NewRoutine(hasMorning: Boolean, onAdd: (String, String) -> Unit) {
    var phrase by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf("") }
    OutlinedTextField(phrase, { phrase = it }, Modifier.fillMaxWidth(), label = { Text("When I say") }, singleLine = true)
    OutlinedTextField(steps, { steps = it }, Modifier.fillMaxWidth(), label = { Text("Do this, joined with \"and\"") })
    TextButton(
        enabled = phrase.isNotBlank() && steps.isNotBlank(),
        onClick = {
            onAdd(phrase.lowercase().trim(' ', '.', '!', '?'), steps.trim())
            phrase = ""
            steps = ""
        }
    ) { Text("Add routine", color = SkydiveCyan) }
    if (!hasMorning) TextButton(onClick = {
        phrase = "good morning"
        steps = "tell me the battery level and read my reminders and read my notifications"
    }) { Text("Fill in a \"good morning\" example", color = SkydiveCyan) }
}

@Composable
private fun Empty(show: Boolean) {
    if (show) Text("Nothing here yet.", color = SkydiveMuted, fontSize = 13.sp)
}

@Composable
private fun Entry(title: String, detail: String, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SelectionContainer(Modifier.weight(1f)) {
            Column {
                Text(title, color = SkydiveText, fontSize = 14.sp)
                Text(detail, color = SkydiveMuted, fontSize = 12.sp)
            }
        }
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, contentDescription = "Remove $title", tint = SkydiveMuted) }
    }
}

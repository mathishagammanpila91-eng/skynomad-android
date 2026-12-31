package com.skydive.assistant.ui

import com.skydive.assistant.ui.theme.SkydiveMuted
import com.skydive.assistant.ui.theme.SkydiveText
import com.skydive.assistant.ui.theme.SkydiveSurface
import java.time.format.DateTimeFormatter
import java.time.YearMonth
import java.time.LocalDate
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.skydive.assistant.Speed
import com.skydive.assistant.Usage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun UsageScreen() {
    val state by Usage.state.collectAsState()
    val timings by Speed.state.collectAsState()
    var monthly by remember { mutableStateOf(false) }
    val month = state.months().firstOrNull { it.first == YearMonth.now().toString() }?.second ?: Usage.Totals()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Line("Today", summary(state.today())) }
        item { Line("This month", summary(month)) }
        item { Text("Speed", color = SkydiveText, style = MaterialTheme.typography.titleMedium) }
        if (timings.isEmpty()) item { Text("Give a command and its timings show here.", color = SkydiveMuted) }
        items(timings.take(8)) { t ->
            Line(t.command, listOfNotNull(
                t.hearMs?.let { "Hearing ${seconds(it)} (${t.engine})" },
                "AI ${seconds(t.aiMs)}", "Doing ${seconds(t.actMs)}", "Total ${seconds(t.totalMs)}"
            ).joinToString(" · "))
        }
        item {
            Text("OpenRouter allows 50 free voice requests a day, or 1,000 once you've bought $10 of credit.", color = SkydiveMuted, style = MaterialTheme.typography.bodySmall)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !monthly, onClick = { monthly = false }, label = { Text("Daily") })
                FilterChip(selected = monthly, onClick = { monthly = true }, label = { Text("Monthly") })
            }
        }
        val rows = if (monthly) state.months().map { (key, t) -> YearMonth.parse(key).format(MONTH) to t }
            else state.days.entries.sortedByDescending { it.key }.take(31).map { LocalDate.parse(it.key).format(DAY) to it.value }
        if (rows.isEmpty()) item { Text("Nothing has been used yet.", color = SkydiveMuted) }
        items(rows) { (label, totals) -> Line(label, summary(totals)) }
        if (state.entries.isNotEmpty()) item { Text("Recent commands", color = SkydiveText, style = MaterialTheme.typography.titleMedium) }
        items(state.entries.take(30)) { e ->
            Line(e.command, "${SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(e.at))} · ${e.requests} requests · ${e.tokensIn} in, ${e.tokensOut} out · ${money(e.cost)}")
        }
        if (state.days.isNotEmpty()) item { TextButton(onClick = { Usage.clear() }) { Text("Clear usage", color = SkydiveMuted) } }
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

private fun summary(t: Usage.Totals) =
    "${t.requests} AI requests · ${t.tokensIn + t.tokensOut} tokens · ${money(t.cost)}\nOnline voice: listened ${t.listened}, spoke ${t.spoken}"

private fun seconds(ms: Long) = String.format(Locale.ENGLISH, "%.1fs", ms / 1000.0)

private fun money(dollars: Double) = if (dollars == 0.0) "no charge reported" else "$" + String.format(Locale.ENGLISH, "%.4f", dollars)

@Composable
private fun Line(title: String, detail: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = SkydiveSurface)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = SkydiveText)
            Text(detail, color = SkydiveMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

package com.skydive.assistant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(val at: Long, val command: String, val result: String)
data class TaughtStep(val app: String, val label: String)
data class Note(val at: Long, val text: String)
data class Reminder(val id: Int, val at: Long, val text: String)

data class LibraryData(
    val notes: List<Note> = emptyList(),
    val reminders: List<Reminder> = emptyList(),
    val shortcuts: Map<String, String> = emptyMap(), // spoken name -> command
    val heard: Map<String, String> = emptyMap(), // a misheard name -> the contact the user confirmed
    val routines: Map<String, List<TaughtStep>> = emptyMap(), // taught by pressing the buttons
    val nicknames: Map<String, String> = emptyMap(), // "boss" -> contact name
    val history: List<HistoryItem> = emptyList(),
    val lastCommand: String = "",
    val lastOffice: Map<String, String> = emptyMap() // file extension -> the file Skynomad last made or edited
)

/** What the user taught or saved in Skynomad. Stays on the phone. */
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("skynomad_library_v1", Context.MODE_PRIVATE)
    private val _data = MutableStateFlow(runCatching { fromJson(JSONObject(prefs.getString("data", "{}")!!)) }.getOrDefault(LibraryData()))
    val data: StateFlow<LibraryData> = _data.asStateFlow()

    @Synchronized
    fun update(transform: (LibraryData) -> LibraryData) {
        val next = transform(_data.value)
        _data.value = next
        prefs.edit().putString("data", toJson(next, everything = true).toString()).apply()
    }

    fun addHistory(command: String, result: String) = update {
        it.copy(history = (listOf(HistoryItem(System.currentTimeMillis(), command, result)) + it.history).take(200))
    }

    fun routine(phrase: String): Pair<String, List<TaughtStep>>? {
        val said = phrase.lowercase().trim(' ', '.', '!', '?')
        val bare = said.replace(Regex("^(?:run|start|do)\\s+(?:my\\s+|the\\s+)?|\\s+(?:please|routine)$"), "")
        return listOf(said, bare).firstNotNullOfOrNull { key -> _data.value.routines[key]?.let { key to it } }
    }

    fun shortcut(phrase: String): String? {
        val key = phrase.lowercase().trim(' ', '.', '!', '?').replace(Regex("^(?:run|start|activate|turn on|do)\\s+(?:my\\s+|the\\s+)?|\\s+(?:please|shortcut)$"), "")
        val all = _data.value.shortcuts
        return all[phrase.lowercase().trim(' ', '.', '!', '?')] ?: all[key]
    }

    companion object {
        /** [everything] = false is the backup: no history, because it holds what was said and to whom. */
        fun toJson(d: LibraryData, everything: Boolean): JSONObject = JSONObject().apply {
            put("notes", JSONArray(d.notes.map { JSONObject().put("at", it.at).put("text", it.text) }))
            put("reminders", JSONArray(d.reminders.map { JSONObject().put("id", it.id).put("at", it.at).put("text", it.text) }))
            put("shortcuts", JSONObject(d.shortcuts))
            put("nicknames", JSONObject(d.nicknames))
            put("heard", JSONObject(d.heard))
            put("routines", JSONObject().apply {
                d.routines.forEach { (name, steps) -> put(name, JSONArray(steps.map { JSONObject().put("app", it.app).put("label", it.label) })) }
            })
            if (everything) {
                put("history", JSONArray(d.history.map { JSONObject().put("at", it.at).put("command", it.command).put("result", it.result) }))
                put("lastCommand", d.lastCommand)
                put("lastOffice", JSONObject(d.lastOffice))
            }
        }

        fun fromJson(o: JSONObject): LibraryData {
            fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            fun map(key: String) = o.optJSONObject(key)?.let { m -> m.keys().asSequence().associateWith { m.getString(it) } }.orEmpty()
            return LibraryData(
                notes = list("notes").map { Note(it.getLong("at"), it.getString("text")) },
                reminders = list("reminders").map { Reminder(it.getInt("id"), it.getLong("at"), it.getString("text")) },
                shortcuts = map("shortcuts"),
                nicknames = map("nicknames"),
                heard = map("heard"),
                routines = o.optJSONObject("routines")?.let { r ->
                    r.keys().asSequence().associateWith { name ->
                        val a = r.getJSONArray(name)
                        (0 until a.length()).map { a.getJSONObject(it).let { s -> TaughtStep(s.getString("app"), s.getString("label")) } }
                    }
                }.orEmpty(),
                history = list("history").map { HistoryItem(it.getLong("at"), it.getString("command"), it.getString("result")) },
                lastCommand = o.optString("lastCommand"),
                lastOffice = map("lastOffice")
            )
        }
    }
}

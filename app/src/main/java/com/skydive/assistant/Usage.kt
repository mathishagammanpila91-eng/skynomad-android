package com.skydive.assistant

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** What was asked of the online services, by command, day and month. Kept on the phone, never backed up or sent. */
object Usage {
    data class Entry(val at: Long, val command: String, val requests: Int, val tokensIn: Long, val tokensOut: Long, val cost: Double)

    data class Totals(
        val requests: Int = 0, val tokensIn: Long = 0, val tokensOut: Long = 0, val cost: Double = 0.0,
        val listened: Int = 0, val spoken: Int = 0
    ) {
        operator fun plus(o: Totals) = Totals(
            requests + o.requests, tokensIn + o.tokensIn, tokensOut + o.tokensOut, cost + o.cost, listened + o.listened, spoken + o.spoken
        )
    }

    /** [days] is keyed "2026-12-30". */
    data class State(val entries: List<Entry> = emptyList(), val days: Map<String, Totals> = emptyMap()) {
        fun today(date: LocalDate = LocalDate.now()) = days[date.toString()] ?: Totals()

        /** Newest first, keyed "2026-12". */
        fun months(): List<Pair<String, Totals>> = days.entries.groupBy { it.key.take(7) }
            .map { (month, list) -> month to list.fold(Totals()) { sum, day -> sum + day.value } }
            .sortedByDescending { it.first }
    }

    private val flow = MutableStateFlow(State())
    val state: StateFlow<State> = flow
    private var prefs: SharedPreferences? = null

    /** What the command now running has used. */
    private var current = Totals()

    fun load(context: Context) {
        prefs = context.getSharedPreferences("skynomad_usage", Context.MODE_PRIVATE)
        runCatching {
            val o = JSONObject(prefs!!.getString("data", "{}")!!)
            val list = o.optJSONArray("entries") ?: JSONArray()
            val days = o.optJSONObject("days") ?: JSONObject()
            flow.value = State(
                (0 until list.length()).map { list.getJSONObject(it) }.map {
                    Entry(it.getLong("at"), it.getString("command"), it.getInt("requests"), it.getLong("in"), it.getLong("out"), it.getDouble("cost"))
                },
                days.keys().asSequence().associateWith { day ->
                    val d = days.getJSONObject(day)
                    Totals(d.optInt("requests"), d.optLong("in"), d.optLong("out"), d.optDouble("cost", 0.0), d.optInt("listened"), d.optInt("spoken"))
                }
            )
        }
    }

    /** One request to the AI. */
    @Synchronized
    fun asked() = add(Totals(requests = 1), toCommand = true)

    /** The service's own count of a reply, when it gives one. */
    @Synchronized
    fun counted(usage: JSONObject?) {
        usage ?: return
        add(Totals(tokensIn = usage.optLong("prompt_tokens"), tokensOut = usage.optLong("completion_tokens"), cost = usage.optDouble("cost", 0.0)), toCommand = true)
    }

    @Synchronized
    fun listened() = add(Totals(listened = 1), toCommand = false)

    @Synchronized
    fun spoke() = add(Totals(spoken = 1), toCommand = false)

    /** A command has ended: what it used goes under its name. */
    @Synchronized
    fun finish(command: String) {
        val used = current
        current = Totals()
        if (used.requests == 0) return
        val entry = Entry(System.currentTimeMillis(), command.take(80), used.requests, used.tokensIn, used.tokensOut, used.cost)
        save(flow.value.copy(entries = (listOf(entry) + flow.value.entries).take(200)))
    }

    @Synchronized
    fun dropCommandsBefore(time: Long) = save(flow.value.copy(entries = flow.value.entries.filter { it.at >= time }))

    @Synchronized
    fun clear() = save(State())

    private fun add(amount: Totals, toCommand: Boolean) {
        if (toCommand) current += amount
        val day = LocalDate.now().toString()
        val days = flow.value.days + (day to flow.value.today() + amount)
        // A little over a year of days is enough.
        save(flow.value.copy(days = days.toSortedMap().entries.toList().takeLast(400).associate { it.key to it.value }))
    }

    private fun save(next: State) {
        flow.value = next
        val list = JSONArray(next.entries.map {
            JSONObject().put("at", it.at).put("command", it.command).put("requests", it.requests).put("in", it.tokensIn).put("out", it.tokensOut).put("cost", it.cost)
        })
        val days = JSONObject()
        next.days.forEach { (day, t) ->
            days.put(day, JSONObject().put("requests", t.requests).put("in", t.tokensIn).put("out", t.tokensOut).put("cost", t.cost)
                .put("listened", t.listened).put("spoken", t.spoken))
        }
        prefs?.edit()?.putString("data", JSONObject().put("entries", list).put("days", days).toString())?.apply()
    }
}

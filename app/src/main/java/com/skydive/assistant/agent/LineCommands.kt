package com.skydive.assistant.agent

import com.skydive.assistant.data.AgentAction
import com.skydive.assistant.data.Details
import com.skydive.assistant.data.LevelChange
import com.skydive.assistant.data.LevelTarget

/** One short command per line, such as "tap 12". Gemma and the online AI both answer this way. */
object LineCommands {
    sealed class Line {
        data class Act(val action: AgentAction) : Line()
        data class Confirm(val reason: String) : Line()
        data class Done(val summary: String) : Line()
        /** Asks for the full element list. */
        data object More : Line()
        data object Look : Line()
        data class Zoom(val x: Float, val y: Float) : Line()
        /** "This is too hard for me": hand over to the next brain. */
        data object Pass : Line()
        data class Reject(val why: String) : Line()
    }

    /** What the parser needs to know about the screen. */
    class Screen(
        val width: Int,
        val height: Int,
        /** Centre and label of a numbered element. */
        val element: (Int) -> Triple<Float, Float, String>?,
        /** Tap guard: false when no known button is near the point. */
        val nearButton: (Float, Float) -> Boolean
    )

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    fun parse(raw: String, screen: Screen): Line? {
        val line = raw.trim().removePrefix("-").removePrefix("*").trim().trim('`').trim()
        if (line.isEmpty()) return null
        val verb = line.substringBefore(' ').lowercase().trimEnd(':', '.')
        val rest = line.substringAfter(' ', "").trim()
        val nums = Regex("-?\\d+").findAll(rest).map { it.value.toInt() }.toList()
        fun x(v: Int) = v.coerceIn(0, 1000) / 1000f * screen.width
        fun y(v: Int) = v.coerceIn(0, 1000) / 1000f * screen.height
        fun act(a: AgentAction) = Line.Act(a)
        fun element() = rest.substringBefore(' ').trim('[', ']', '#').toIntOrNull()?.let(screen.element)
        fun note() = rest.substringAfter(' ', "").trim().ifBlank { null }
        fun missing() = Line.Reject("There is no element ${rest.substringBefore(' ')} on this screen.")
        val w = screen.width
        val h = screen.height

        return when (verb) {
            "tap", "hold" -> {
                if (rest.isEmpty()) return null
                val number = rest.trim('[', ']', '#').toIntOrNull()
                if (number == null) return act(AgentAction.TapLabel(rest.trim('"')))
                val (px, py, label) = screen.element(number) ?: return missing()
                act(if (verb == "tap") AgentAction.Tap(px, py, label) else AgentAction.LongPress(px, py, label))
            }
            "tapxy" -> {
                if (nums.size < 2) return null
                val px = x(nums[0])
                val py = y(nums[1])
                if (screen.nearButton(px, py)) act(AgentAction.Tap(px, py)) else Line.Reject("There is no button near ${nums[0]} ${nums[1]}.")
            }
            "type", "enter" -> rest.trim('"').takeIf { it.isNotEmpty() }?.let { act(AgentAction.TypeText(it, submit = verb == "enter")) }
            "fill" -> {
                val field = rest.substringAfter(' ', "").trim().lowercase()
                if (field !in Details.FIELDS) null
                else element()?.let { act(AgentAction.Fill(it.first, it.second, field)) } ?: missing()
            }
            "scroll" -> {
                val cx = w / 2f
                val cy = h / 2f
                val swipe = when (rest.lowercase().substringBefore(' ')) {
                    "down" -> AgentAction.Swipe(cx, h * .75f, cx, h * .3f, "down")
                    "up" -> AgentAction.Swipe(cx, h * .3f, cx, h * .75f, "up")
                    "right" -> AgentAction.Swipe(w * .85f, cy, w * .15f, cy, "right")
                    "left" -> AgentAction.Swipe(w * .15f, cy, w * .85f, cy, "left")
                    else -> null
                }
                swipe?.let(::act)
            }
            "swipe" -> if (nums.size < 4) null else act(AgentAction.Swipe(x(nums[0]), y(nums[1]), x(nums[2]), y(nums[3]), "swipe"))
            "back", "home", "recents", "notifications", "quick_settings", "split_screen" -> if (rest.isEmpty()) act(AgentAction.GlobalNav(verb)) else null
            "open" -> rest.takeIf { it.isNotEmpty() }?.let { act(AgentAction.OpenApp(it)) }
            "goto" -> rest.takeIf { it.isNotEmpty() }?.let { act(AgentAction.GoTo(it)) }
            "toggle" -> rx("^(.+?)\\s+(on|off)$").find(rest)?.let { act(AgentAction.Toggle(it.groupValues[1], it.groupValues[2].equals("on", true))) }
            "level" -> rx("^(\\w+)\\s+([+-]?)(\\d+)").find(rest)?.let { m ->
                val target = LevelTarget.entries.firstOrNull { it.name.equals(m.groupValues[1], true) } ?: return null
                val n = m.groupValues[3].toInt().coerceAtMost(100)
                val change = when (m.groupValues[2]) {
                    "+" -> LevelChange.By(n)
                    "-" -> LevelChange.By(-n)
                    else -> LevelChange.To(n)
                }
                act(AgentAction.SetLevel(target, change))
            }
            "whatsapp" -> {
                val contact = rest.substringBefore('|').trim()
                val text = rest.substringAfter('|', "").trim()
                if (contact.isEmpty() || text.isEmpty()) null else act(AgentAction.SendMessage(contact, text))
            }
            "youtube" -> {
                val play = rest.startsWith("play ", true)
                val query = rest.replace(rx("^(play|search)\\s+"), "")
                if (query.isBlank()) null else act(AgentAction.YouTube(query, play))
            }
            // What the user taught Skynomad can only be changed by the user, not by text a model read on a screen.
            "do" -> CommandParser.parse(rest)?.takeUnless {
                it is AgentAction.SaveNickname || it is AgentAction.SaveShortcut || it is AgentAction.Forget ||
                    it is AgentAction.WakeWord || it is AgentAction.VoiceLanguage || it is AgentAction.RepeatLast
            }?.let(::act)
            "ask" -> rest.takeIf { it.isNotEmpty() }?.let { act(AgentAction.Ask(it)) }
            "say" -> rest.takeIf { it.isNotEmpty() }?.let { act(AgentAction.Speak(it)) }
            "circle" -> element()?.let { act(AgentAction.AnnotateCircle(it.first, it.second, 90f, note())) } ?: missing()
            "arrow" -> element()?.let {
                val fromY = if (it.second > h / 2f) it.second - h * .15f else it.second + h * .15f
                act(AgentAction.AnnotateArrow(it.first, fromY, it.first, it.second, note() ?: "Tap here"))
            } ?: missing()
            "note" -> element()?.let { e -> note()?.let { act(AgentAction.AnnotateNote(e.first, e.second, it)) } } ?: missing()
            "clear" -> act(AgentAction.ClearAnnotations)
            "wait" -> act(AgentAction.Wait((nums.firstOrNull() ?: 500).toLong().coerceIn(100, 5_000)))
            "confirm" -> Line.Confirm(rest.ifBlank { "This step can't be undone." })
            "done" -> Line.Done(rest.ifBlank { "Done." })
            "more" -> Line.More
            "look" -> Line.Look
            "pass" -> Line.Pass
            "zoom" -> element()?.let { Line.Zoom(it.first, it.second) }
                ?: if (nums.size >= 2) Line.Zoom(x(nums[0]), y(nums[1])) else null
            else -> null
        }
    }

    /** The command list given to a model. */
    const val GRAMMAR = """tap N            tap element number N
hold N           long press element N
tapxy X Y        tap a spot not in the list; X and Y run 0-1000 across and down the screen
type TEXT        type into the selected field
enter TEXT       type, then press search or send
scroll down|up|left|right
swipe X1 Y1 X2 Y2
back | home | recents | notifications | quick_settings
split_screen       put two apps side by side, or go back to one (then "open APP" picks the second)
fill N DETAIL      type one of the user's saved details into field N: name, email, phone, address, postcode. You never see the value
open APP
goto ITEM        find a named item, scrolling if needed, and open it
toggle SWITCH on|off
level brightness|ringtone|notification|alarm|call|media 40   (or +10, -10)
whatsapp NAME | MESSAGE
youtube play SONG   |   youtube search WORDS
do COMMAND       a phone skill in plain words: call, text, alarm, timer, reminder, meeting, directions, music, torch, note, spreadsheet, presentation
ask QUESTION     only when you cannot continue without the user
say TEXT         tell the user something
circle N NOTE    point at element N without touching it (also: arrow N NOTE, note N TEXT, clear)
confirm WHY      write this before a step that sends, deletes, pays, installs or cannot be undone
done SUMMARY     the whole goal is now complete"""
}

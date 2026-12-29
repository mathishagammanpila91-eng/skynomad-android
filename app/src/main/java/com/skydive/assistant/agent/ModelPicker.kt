package com.skydive.assistant.agent

import com.skydive.assistant.data.SkydiveSettings

/** How strong a model a task gets. Decided by rules on the phone, so choosing costs nothing. */
enum class Strength(val label: String, val model: String, val effort: String) {
    AUTO("Auto", "", ""),
    LIGHT("Light", "deepseek/deepseek-v4.1-flash", "low"),
    EVERYDAY("Everyday", "moonshotai/kimi-k3.2-flash", "low"),
    STRONG("Strong", "moonshotai/kimi-k3.2-flash", "high"),
    MINE("My model", "", "low")
}

object ModelPicker {
    private val writing = Regex("""\b(write|draft|compose|reply|summari[sz]e|translate|explain|email|message|tell|text)\b""", RegexOption.IGNORE_CASE)
    private val severalSteps = Regex("""\b(and|then|after|before)\b|,""", RegexOption.IGNORE_CASE)

    fun pick(goal: String, struggling: Boolean): Strength = when {
        struggling || writing.containsMatchIn(goal) -> Strength.STRONG
        !severalSteps.containsMatchIn(goal) && goal.trim().split(Regex("\\s+")).size <= 8 -> Strength.LIGHT
        else -> Strength.EVERYDAY
    }

    /** The model names are OpenRouter's, so any other service keeps the model typed in Settings. */
    fun apply(settings: SkydiveSettings, goal: String, struggling: Boolean = false, fixed: Strength? = null): SkydiveSettings {
        if (!settings.onOpenRouter) return settings
        var chosen = Strength.entries.firstOrNull { it.name == settings.strength } ?: Strength.AUTO
        if (chosen == Strength.AUTO) chosen = fixed ?: pick(goal, struggling)
        return if (chosen == Strength.MINE) settings.copy(effort = chosen.effort)
        else settings.copy(modelName = chosen.model, effort = chosen.effort)
    }
}

package com.skydive.assistant.agent

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.skydive.assistant.data.TaughtStep

/**
 * "Watch me": notes which buttons the user presses, so the same presses can be repeated later.
 * Only button names are kept. Nothing typed, nothing from keyboards, password boxes, sign-in or
 * payment screens, or "Don't allow" apps.
 */
class Teacher {
    var name: String? = null
        private set
    private val steps = ArrayList<TaughtStep>()
    var missed = 0
        private set
    var stoppedBy: String? = null
        private set

    val active get() = name != null

    fun start(routine: String) {
        name = routine
        steps.clear()
        missed = 0
        stoppedBy = null
    }

    fun finish(): List<TaughtStep> = steps.toList().also { cancel() }

    fun cancel() {
        name = null
        steps.clear()
    }

    /** A screen that must not be recorded ends the lesson, and nothing of it is saved. */
    fun abort(why: String) {
        if (!active) return
        stoppedBy = why
        steps.clear()
    }

    fun record(event: AccessibilityEvent, app: String) {
        if (!active || stoppedBy != null || steps.size >= MAX) return
        val source = event.source
        if (source != null && (source.isPassword || source.isEditable)) return
        val label = (source?.let { labelOf(it) } ?: event.contentDescription?.toString() ?: event.text.firstOrNull()?.toString())
            ?.trim()?.take(80).orEmpty()
        if (label.isEmpty()) {
            missed++
            return
        }
        steps.add(TaughtStep(app, label))
    }

    private fun labelOf(node: AccessibilityNodeInfo, depth: Int = 0): String? {
        if (node.isPassword || node.isEditable) return null
        (node.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: node.text?.toString()?.takeIf { it.isNotBlank() })?.let { return it }
        if (depth >= 3) return null
        return (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let { labelOf(it, depth + 1) } }
    }

    private companion object {
        const val MAX = 30
    }
}

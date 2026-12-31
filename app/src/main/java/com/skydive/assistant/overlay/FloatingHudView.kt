package com.skydive.assistant.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.SafetyPrompt
import com.skydive.assistant.data.SessionUiState
import com.skydive.assistant.data.SkydiveSettings
import kotlin.math.abs
import kotlin.math.sin

/**
 * Skydive's signature top-center floating overlay pill:
 * - Draggable across the screen
 * - Animated audio waveform (tap to mute/unmute)
 * - Voice <-> Typing switch (dynamically requests/releases focus)
 * - Act / Guide / Smart mode chip
 * - Clear annotations button
 * - Stop task button & Minimize to compact orb
 * - Customizable reply callout bubble (bg/text colors for accessibility)
 * - Safety review Approve/Cancel bar with countdown
 * - Instant User Takeover resume bar
 */
class FloatingHudView(
    context: Context,
    private val onDragBy: (dx: Float, dy: Float) -> Unit,
    private val onFocusChanged: (wantFocus: Boolean) -> Unit,
    private val onSubmitPrompt: (String) -> Unit,
    private val onToggleMic: () -> Unit,
    private val onStopTask: () -> Unit,
    private val onAskScreen: () -> Unit,
    private val onClearAnnotations: () -> Unit,
    private val onApproveSafety: () -> Unit,
    private val onCancelSafety: () -> Unit,
    private val onResumeTakeover: () -> Unit,
    private val onCycleMode: () -> Unit,
    private val onMinimizeToggle: () -> Unit,
    private val onCloseOverlay: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private var currentSettings = SkydiveSettings()
    private var currentState = SessionUiState()
    private var typingExpanded = false
    private var minimized = false

    private val rootColumn: LinearLayout
    private val pillBar: LinearLayout
    private val compactOrb: FrameLayout
    private val statusDot: View
    private val waveformView: WaveformBarsView
    private val modeChip: TextView
    private val typeToggleBtn: TextView
    private val clearBtn: TextView
    private val stopBtn: TextView
    private val minBtn: TextView
    private val closeBtn: TextView

    private val inputRow: LinearLayout
    private val promptInput: EditText
    private val sendBtn: TextView

    private val replyCard: LinearLayout
    private val replyRoleLabel: TextView
    private val replyTextView: TextView

    private val safetyCard: LinearLayout
    private val safetyTitle: TextView
    private val safetyReason: TextView
    private val approveBtn: TextView
    private val cancelSafetyBtn: TextView

    private val takeoverBar: LinearLayout
    private val takeoverText: TextView
    private val resumeBtn: TextView
    private val stopTakeoverBtn: TextView

    private var dragStartX = 0f
    private var dragStartY = 0f
    private var isDragging = false

    private var countdownJob: Runnable? = null

    init {
        rootColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        // Main sleek top pill bar
        pillBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
            elevation = dp(12).toFloat()
            background = pillBg(0xEB0F172A.toInt(), 0x5538BDF8.toInt())
            // The default (match parent) shrinks the bar to a short reply's width and cuts off its buttons.
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        statusDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) }
            background = circleBg(Color.parseColor("#38BDF8"))
        }

        waveformView = WaveformBarsView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(24)).apply { marginEnd = dp(6) }
            setOnClickListener { onToggleMic() }
            contentDescription = "Toggle voice listening"
        }

        modeChip = makeChip("Act", 0x3338BDF8, Color.parseColor("#7DD3FC")).apply {
            setOnClickListener { onCycleMode() }
        }

        typeToggleBtn = makeIconBtn("⌨", "Type").apply {
            setOnClickListener { toggleTypingInput() }
        }

        clearBtn = makeChip("Clear", 0x3364748B, Color.WHITE).apply {
            visibility = View.GONE
            setOnClickListener { onClearAnnotations() }
        }

        stopBtn = makeChip("Stop", 0xD9EF4444.toInt(), Color.WHITE).apply {
            visibility = View.GONE
            setOnClickListener { onStopTask() }
        }

        val askBtn = makeIconBtn("?", "Ask about this screen").apply {
            setOnClickListener { onAskScreen() }
        }

        minBtn = makeIconBtn("—", "Minimize").apply {
            setOnClickListener { onMinimizeToggle() }
        }

        closeBtn = makeIconBtn("✕", "Close Skynomad").apply {
            setTextColor(0xFFFCA5A5.toInt())
            setOnClickListener { onCloseOverlay() }
        }

        pillBar.addView(statusDot)
        pillBar.addView(waveformView)
        pillBar.addView(modeChip)
        pillBar.addView(typeToggleBtn)
        pillBar.addView(clearBtn)
        pillBar.addView(stopBtn)
        pillBar.addView(askBtn)
        pillBar.addView(minBtn)
        pillBar.addView(closeBtn)

        // Draggable handle across the pill background
        val dragListener = makeDragTouchListener()
        pillBar.setOnTouchListener(dragListener)

        // Expandable text input row
        inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(6), dp(6), dp(6))
            elevation = dp(10).toFloat()
            background = pillBg(0xF20F172A.toInt(), 0x7738BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(320), LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }

        promptInput = EditText(context).apply {
            hint = "Tell Skynomad what to do or search..."
            setHintTextColor(0x99CBD5E1.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEND || enter) {
                    submitTypedPrompt()
                    true
                } else false
            }
        }

        sendBtn = makeChip("Go", 0xFF2563EB.toInt(), Color.WHITE).apply {
            setOnClickListener { submitTypedPrompt() }
        }

        inputRow.addView(promptInput)
        inputRow.addView(sendBtn)

        // Live reply / status card (customizable background & text colors!)
        replyCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(10), dp(14), dp(10))
            elevation = dp(10).toFloat()
            background = roundedBg(currentSettings.overlayBgColor, 0x44FFFFFF, dp(18))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }
        replyRoleLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF7DD3FC.toInt())
        }
        replyTextView = TextView(context).apply {
            maxWidth = dp(310)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(currentSettings.overlayTextColor)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        replyCard.addView(replyRoleLabel)
        replyCard.addView(replyTextView)

        // Safety confirmation review card (mirrors Skydive pause-before-send/delete)
        safetyCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(14).toFloat()
            background = roundedBg(0xF51E1B12.toInt(), 0xCCF59E0B.toInt(), dp(18))
            layoutParams = LinearLayout.LayoutParams(dp(320), LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        safetyTitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.parseColor("#FBBF24"))
        }
        safetyReason = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#FEF3C7"))
            setPadding(0, dp(3), 0, dp(9))
        }
        val safetyButtons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        cancelSafetyBtn = makeChip("Cancel", 0x33FFFFFF, Color.WHITE).apply {
            setOnClickListener { onCancelSafety() }
        }
        approveBtn = makeChip("Approve", 0xFFF59E0B.toInt(), 0xFF0F172A.toInt()).apply {
            setOnClickListener { onApproveSafety() }
        }
        safetyButtons.addView(cancelSafetyBtn)
        safetyButtons.addView(approveBtn)
        safetyCard.addView(safetyTitle)
        safetyCard.addView(safetyReason)
        safetyCard.addView(safetyButtons)

        // User takeover resume bar
        takeoverBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(7), dp(8), dp(7))
            elevation = dp(12).toFloat()
            background = pillBg(0xF01F172A.toInt(), 0xBBFB7185.toInt())
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        takeoverText = TextView(context).apply {
            text = "You took over  "
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDA4AF"))
        }
        resumeBtn = makeChip("Resume", 0xFF2563EB.toInt(), Color.WHITE).apply {
            setOnClickListener { onResumeTakeover() }
        }
        stopTakeoverBtn = makeChip("End", 0x33FFFFFF, Color.WHITE).apply {
            setOnClickListener { onStopTask() }
        }
        takeoverBar.addView(takeoverText)
        takeoverBar.addView(resumeBtn)
        takeoverBar.addView(stopTakeoverBtn)

        // Minimized floating orb
        compactOrb = FrameLayout(context).apply {
            visibility = View.GONE
            layoutParams = LayoutParams(dp(50), dp(50))
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(Color.parseColor("#2563EB"), Color.parseColor("#0EA5E9"))
                setStroke(dp(2), 0x88FFFFFF.toInt())
            }
            val icon = TextView(context).apply {
                text = "✦"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            }
            addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            setOnClickListener { onMinimizeToggle() }
            setOnTouchListener(makeDragTouchListener(allowClick = true))
        }

        rootColumn.addView(pillBar)
        rootColumn.addView(inputRow)
        rootColumn.addView(safetyCard)
        rootColumn.addView(takeoverBar)
        rootColumn.addView(replyCard)

        addView(rootColumn)
        addView(compactOrb)
    }

    private fun makeDragTouchListener(allowClick: Boolean = false): OnTouchListener {
        return OnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragStartX
                    val dy = event.rawY - dragStartY
                    if (!isDragging && (abs(dx) > dp(6) || abs(dy) > dp(6))) {
                        isDragging = true
                    }
                    if (isDragging) {
                        onDragBy(dx, dy)
                        dragStartX = event.rawX
                        dragStartY = event.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging && allowClick) v.performClick()
                    isDragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleTypingInput() {
        typingExpanded = !typingExpanded
        inputRow.visibility = if (typingExpanded) View.VISIBLE else View.GONE
        onFocusChanged(typingExpanded)
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (typingExpanded) {
            promptInput.postDelayed({
                promptInput.requestFocus()
                imm.showSoftInput(promptInput, InputMethodManager.SHOW_IMPLICIT)
            }, 80L)
        } else {
            imm.hideSoftInputFromWindow(promptInput.windowToken, 0)
            promptInput.clearFocus()
        }
    }

    private fun submitTypedPrompt() {
        val text = promptInput.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            promptInput.setText("")
            collapseTyping()
            onSubmitPrompt(text)
        }
    }

    fun collapseTyping() {
        if (!typingExpanded) return
        typingExpanded = false
        inputRow.visibility = View.GONE
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(promptInput.windowToken, 0)
        onFocusChanged(false)
    }

    fun render(state: SessionUiState, settings: SkydiveSettings) {
        currentState = state
        currentSettings = settings
        minimized = state.isMinimized

        if (minimized) {
            rootColumn.visibility = View.GONE
            compactOrb.visibility = View.VISIBLE
            return
        } else {
            rootColumn.visibility = View.VISIBLE
            compactOrb.visibility = View.GONE
        }

        // Update pill styling & mode chip
        val accent = when (state.status) {
            AgentStatus.CONFIRMING -> Color.parseColor("#F59E0B")
            AgentStatus.PAUSED_BY_USER -> Color.parseColor("#FB7185")
            AgentStatus.ERROR -> Color.parseColor("#EF4444")
            AgentStatus.GUIDING -> Color.parseColor("#22D3EE")
            else -> settings.cursorColor
        }
        statusDot.background = circleBg(accent)
        pillBar.background = pillBg(settings.overlayBgColor, Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent)))
        waveformView.updateState(state.isListening, state.status, state.voiceAmplitude, accent)

        modeChip.text = settings.executionMode.shortLabel
        clearBtn.visibility = if (state.annotationCount > 0) View.VISIBLE else View.GONE

        val isBusy = state.isConversationActive ||
            state.status == AgentStatus.THINKING ||
            state.status == AgentStatus.ACTING ||
            state.status == AgentStatus.GUIDING ||
            state.status == AgentStatus.LISTENING ||
            state.status == AgentStatus.CONFIRMING
        stopBtn.visibility = if (isBusy) View.VISIBLE else View.GONE

        // Takeover banner
        takeoverBar.visibility = if (state.status == AgentStatus.PAUSED_BY_USER) View.VISIBLE else View.GONE
        takeoverText.text = if (state.statusDetail == "Needs you") "Needs you  " else "You took over  "

        // Reply / transcript bubble with user-customizable colors
        replyCard.background = roundedBg(settings.overlayBgColor, Color.argb(95, Color.red(accent), Color.green(accent), Color.blue(accent)), dp(18))
        replyTextView.setTextColor(settings.overlayTextColor)
        replyRoleLabel.setTextColor(accent)

        val messageToShow = when {
            state.isListening && state.partialTranscript.isNotBlank() -> Pair("Listening", state.partialTranscript)
            state.pendingSafetyPrompt != null -> null
            state.status == AgentStatus.PAUSED_BY_USER -> null
            state.latestReply.isNotBlank() -> Pair("Skynomad · ${state.status.label}", (if (state.heard.isBlank()) "" else "I heard ${state.heard}\n") + state.latestReply)
            state.status != AgentStatus.IDLE && state.statusDetail.isNotBlank() -> Pair(state.status.label, state.statusDetail)
            else -> null
        }

        if (messageToShow != null) {
            replyRoleLabel.text = messageToShow.first
            replyTextView.text = messageToShow.second
            replyCard.visibility = View.VISIBLE
        } else {
            replyCard.visibility = View.GONE
        }

        // Safety card
        renderSafetyPrompt(state.pendingSafetyPrompt)
    }

    private fun renderSafetyPrompt(prompt: SafetyPrompt?) {
        countdownJob?.let { handler.removeCallbacks(it) }
        if (prompt == null) {
            safetyCard.visibility = View.GONE
            return
        }
        safetyTitle.text = "⚠ ${prompt.title}"
        safetyReason.text = "${prompt.reason}\n${prompt.actionSummary}"
        safetyCard.visibility = View.VISIBLE
        var remaining = prompt.countdownSeconds
        val tick = object : Runnable {
            override fun run() {
                if (safetyCard.visibility != View.VISIBLE) return
                approveBtn.text = if (remaining > 0) "Approve (${remaining}s)" else "Approve"
                if (remaining > 0) {
                    remaining -= 1
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        countdownJob = tick
        handler.post(tick)
    }

    private fun makeChip(label: String, bgColor: Int, textColor: Int): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = pillBg(bgColor, 0x22FFFFFF)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(5)
            }
        }
    }

    private fun makeIconBtn(symbol: String, desc: String): TextView {
        return TextView(context).apply {
            text = symbol
            contentDescription = desc
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minWidth = dp(28)
            minHeight = dp(28)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            }
        }
    }

    private fun pillBg(fill: Int, stroke: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(999).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun roundedBg(fill: Int, stroke: Int, radiusPx: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx.toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun circleBg(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        countdownJob?.let { handler.removeCallbacks(it) }
    }

    /**
     * Animated 5-bar waveform directly reflecting live mic RMS or active agent state.
     */
    private class WaveformBarsView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.FILL
        }
        private var listening = false
        private var status = AgentStatus.IDLE
        private var amplitude = 0f
        private var phase = 0f
        private var color = Color.parseColor("#38BDF8")

        private val loop = object : Runnable {
            override fun run() {
                phase += if (listening) 0.34f else 0.14f
                invalidate()
                postDelayed(this, 32L)
            }
        }

        init {
            post(loop)
        }

        fun updateState(isListening: Boolean, agentStatus: AgentStatus, rms: Float, accent: Int) {
            listening = isListening
            status = agentStatus
            amplitude = rms.coerceIn(0f, 1f)
            color = accent
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val count = 5
            val barW = width / (count * 2f)
            val gap = barW
            val startX = (width - (count * barW + (count - 1) * gap)) / 2f
            val midY = height / 2f
            barPaint.color = if (listening) color else Color.argb(190, Color.red(color), Color.green(color), Color.blue(color))

            for (i in 0 until count) {
                val wave = 0.5f + 0.5f * sin(phase + i * 0.95f)
                val targetHeight = when {
                    listening -> height * (0.22f + (0.68f * amplitude + 0.25f) * wave)
                    status == AgentStatus.THINKING || status == AgentStatus.ACTING -> height * (0.26f + 0.52f * wave)
                    else -> height * (0.22f + 0.16f * wave)
                }.coerceIn(barW, height * 0.92f)
                val left = startX + i * (barW + gap)
                canvas.drawRoundRect(
                    left,
                    midY - targetHeight / 2f,
                    left + barW,
                    midY + targetHeight / 2f,
                    barW / 2f,
                    barW / 2f,
                    barPaint
                )
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            removeCallbacks(loop)
        }
    }
}

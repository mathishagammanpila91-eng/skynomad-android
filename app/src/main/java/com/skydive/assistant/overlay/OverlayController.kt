package com.skydive.assistant.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.skydive.assistant.data.AgentStatus
import com.skydive.assistant.data.AnnotationItem
import com.skydive.assistant.data.SessionManager
import com.skydive.assistant.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coordinates all system overlay layers:
 * 1) Fullscreen click-through AnnotationOverlayView (circles, boxes, arrows)
 * 2) Fullscreen click-through SkydiveCursorView (animated AI mouse pointer)
 * 3) Top-center draggable FloatingHudView (waveform, prompt, status, safety bar)
 * 4) Individual dismissible floating Note Chips (with upper-left 'X' close button)
 */
class OverlayController(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val sessionManager: SessionManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var activeWindowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private var attached = false

    private var glowView: EdgeGlowView? = null
    private var annotationView: AnnotationOverlayView? = null
    private var cursorView: SkydiveCursorView? = null
    private var hudView: FloatingHudView? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private val noteChipViews = LinkedHashMap<String, View>()

    private var stateJob: Job? = null
    private var annotationJob: Job? = null

    private var cbSubmitPrompt: (String) -> Unit = {}
    private var cbToggleMic: () -> Unit = {}
    private var cbStopTask: () -> Unit = {}
    private var cbClearAnnotations: () -> Unit = {}
    private var cbApproveSafety: () -> Unit = {}
    private var cbCancelSafety: () -> Unit = {}
    private var cbResumeTakeover: () -> Unit = {}
    private var cbCycleMode: () -> Unit = {}
    private var cbMinimizeToggle: () -> Unit = {}
    private var cbCloseOverlay: () -> Unit = {}

    fun bindCallbacks(
        onSubmitPrompt: (String) -> Unit,
        onToggleMic: () -> Unit,
        onStopTask: () -> Unit,
        onClearAnnotations: () -> Unit,
        onApproveSafety: () -> Unit,
        onCancelSafety: () -> Unit,
        onResumeAfterTakeover: () -> Unit,
        onCycleMode: () -> Unit,
        onMinimizeToggle: () -> Unit,
        onCloseOverlay: () -> Unit
    ) {
        cbSubmitPrompt = onSubmitPrompt
        cbToggleMic = onToggleMic
        cbStopTask = onStopTask
        cbClearAnnotations = onClearAnnotations
        cbApproveSafety = onApproveSafety
        cbCancelSafety = onCancelSafety
        cbResumeTakeover = onResumeAfterTakeover
        cbCycleMode = onCycleMode
        cbMinimizeToggle = onMinimizeToggle
        cbCloseOverlay = onCloseOverlay
    }

    fun isAttached(): Boolean = attached

    fun getDisplaySize(): Pair<Int, Int> {
        val wm = windowManager ?: context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    fun attach(preferredWm: WindowManager, windowType: Int) {
        mainHandler.post {
            // A restarted accessibility service brings a new window manager, and its old windows are gone.
            if (attached && activeWindowType == windowType && windowManager === preferredWm) return@post
            if (attached) detachInternal()

            windowManager = preferredWm
            activeWindowType = windowType

            val fullFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            val fullParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                fullFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val glow = EdgeGlowView(context)
            val annView = AnnotationOverlayView(context)
            val curView = SkydiveCursorView(context)
            val (w, h) = getDisplaySize()
            curView.setPositionImmediate(w * 0.56f, h * 0.48f)

            val density = context.resources.displayMetrics.density
            val hudLp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = (42 * density).toInt()
            }

            val hud = FloatingHudView(
                context = context,
                onDragBy = { dx, dy -> moveHudBy(dx, dy) },
                onFocusChanged = { wantFocus -> setHudFocusable(wantFocus) },
                onSubmitPrompt = cbSubmitPrompt,
                onToggleMic = cbToggleMic,
                onStopTask = cbStopTask,
                onClearAnnotations = cbClearAnnotations,
                onApproveSafety = cbApproveSafety,
                onCancelSafety = cbCancelSafety,
                onResumeTakeover = cbResumeTakeover,
                onCycleMode = cbCycleMode,
                onMinimizeToggle = cbMinimizeToggle,
                onCloseOverlay = cbCloseOverlay
            )

            runCatching {
                preferredWm.addView(glow, fullParams)
                preferredWm.addView(annView, fullParams)
                preferredWm.addView(curView, fullParams)
                preferredWm.addView(hud, hudLp)

                glowView = glow
                annotationView = annView
                cursorView = curView
                hudView = hud
                hudParams = hudLp
                attached = true
                sessionManager.updateState { it.copy(isOverlayActive = true) }
                startObservers()
            }.onFailure { err ->
                sessionManager.log("agent", "Overlay attach failed: ${err.message}")
            }
        }
    }

    fun detach() {
        mainHandler.post { detachInternal() }
    }

    private fun detachInternal() {
        stateJob?.cancel()
        annotationJob?.cancel()
        val wm = windowManager
        if (wm != null) {
            noteChipViews.values.forEach { view -> runCatching { wm.removeViewImmediate(view) } }
            noteChipViews.clear()
            glowView?.let { runCatching { wm.removeViewImmediate(it) } }
            annotationView?.let { runCatching { wm.removeViewImmediate(it) } }
            cursorView?.let { runCatching { wm.removeViewImmediate(it) } }
            hudView?.let { runCatching { wm.removeViewImmediate(it) } }
        }
        glowView = null
        annotationView = null
        cursorView = null
        hudView = null
        hudParams = null
        attached = false
        sessionManager.updateState { it.copy(isOverlayActive = false) }
    }

    private fun startObservers() {
        stateJob?.cancel()
        stateJob = scope.launch {
            combine(sessionManager.state, settingsRepository.settings) { st, cfg -> st to cfg }
                .collect { (st, cfg) ->
                    hudView?.render(st, cfg)
                    cursorView?.setStyle(cfg.cursorColor, cfg.cursorScale, cfg.alwaysShowCursor || st.status != AgentStatus.IDLE)
                    cursorView?.setStatus(st.status)
                    val working = st.status == AgentStatus.LISTENING || st.status == AgentStatus.THINKING ||
                        st.status == AgentStatus.ACTING || st.status == AgentStatus.GUIDING
                    glowView?.glow(if (working) cfg.cursorColor else 0)
                }
        }
        annotationJob?.cancel()
        annotationJob = scope.launch {
            sessionManager.annotations.collect { list ->
                annotationView?.setAnnotations(list)
                syncNoteChips(list)
            }
        }
    }

    private fun syncNoteChips(list: List<AnnotationItem>) {
        val wm = windowManager ?: return
        val wantedIds = list.filter { !it.note.isNullOrBlank() }.map { it.id }.toSet()

        val stale = noteChipViews.keys.filterNot { it in wantedIds }
        for (id in stale) {
            noteChipViews.remove(id)?.let { runCatching { wm.removeViewImmediate(it) } }
        }

        val (screenW, screenH) = getDisplaySize()
        val density = context.resources.displayMetrics.density
        val cfg = settingsRepository.settings.value

        for (item in list) {
            val noteText = item.note
            if (noteText.isNullOrBlank() || noteChipViews.containsKey(item.id)) continue

            val chip = buildNoteChip(item.id, noteText, item.accentColor, cfg.overlayBgColor, cfg.overlayTextColor)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                activeWindowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = item.anchorX.toInt().coerceIn((12 * density).toInt(), (screenW - 220 * density).toInt().coerceAtLeast(16))
                y = item.anchorY.toInt().coerceIn((96 * density).toInt(), (screenH - 120 * density).toInt().coerceAtLeast(100))
            }
            runCatching {
                wm.addView(chip, lp)
                noteChipViews[item.id] = chip
            }
        }
    }

    private fun buildNoteChip(
        id: String,
        text: String,
        accent: Int,
        bgColor: Int,
        textColor: Int
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = FrameLayout(context)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(bgColor)
                setStroke(dp(1) + 1, accent)
            }
            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                marginStart = dp(8)
            }
            layoutParams = lp
        }

        val noteTv = TextView(context).apply {
            this.text = text
            maxWidth = dp(220)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        card.addView(noteTv)

        // Upper-left 'X' dismiss badge matching ChatGPT Skydive annotations
        val closeBadge = TextView(context).apply {
            this.text = "✕"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xEE1E293B.toInt())
                setStroke(dp(1), accent)
            }
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20)).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            setOnClickListener {
                sessionManager.removeAnnotation(id)
            }
        }

        container.addView(card)
        container.addView(closeBadge)
        return container
    }

    private fun moveHudBy(dx: Float, dy: Float) {
        val wm = windowManager ?: return
        val hud = hudView ?: return
        val lp = hudParams ?: return
        val (w, h) = getDisplaySize()
        lp.x = (lp.x + dx.toInt()).coerceIn(-w / 2 + 40, w / 2 - 40)
        lp.y = (lp.y + dy.toInt()).coerceIn(0, h - 120)
        runCatching { wm.updateViewLayout(hud, lp) }
    }

    private fun setHudFocusable(wantFocus: Boolean) {
        val wm = windowManager ?: return
        val hud = hudView ?: return
        val lp = hudParams ?: return
        lp.flags = if (wantFocus) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        runCatching { wm.updateViewLayout(hud, lp) }
    }

    /** Call on the main thread. Lets touches pass through the floating bar while [block] runs. */
    suspend fun <T> withHudPassthrough(block: suspend () -> T): T {
        setHudTouchable(false)
        try {
            delay(60L) // let the window manager apply the change
            return block()
        } finally {
            setHudTouchable(true)
        }
    }

    private fun setHudTouchable(touchable: Boolean) {
        val lp = hudParams ?: return
        val hud = hudView ?: return
        lp.flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        runCatching { windowManager?.updateViewLayout(hud, lp) }
    }

    fun moveCursor(x: Float, y: Float, durationMs: Long, label: String = "", onEnd: (() -> Unit)? = null) {
        mainHandler.post {
            val view = cursorView
            if (view == null) {
                onEnd?.invoke()
                return@post
            }
            if (label.isNotBlank()) view.setStatus(sessionManager.state.value.status, label)
            view.moveTo(x, y, durationMs, onEnd)
        }
    }

    fun pulseClick(x: Float, y: Float, longPress: Boolean = false) {
        mainHandler.post {
            cursorView?.triggerClickRipple(x, y, longPress)
        }
    }

    fun drawSwipeTrace(x1: Float, y1: Float, x2: Float, y2: Float) {
        mainHandler.post {
            cursorView?.addSwipeTrace(x1, y1, x2, y2)
        }
    }

    fun getCursorPosition(): PointF = cursorView?.getCurrentPosition() ?: PointF(500f, 900f)

    fun setCursorBadge(label: String) {
        mainHandler.post {
            cursorView?.setStatus(sessionManager.state.value.status, label)
        }
    }

    fun hideSafetyPrompt() {
        sessionManager.updateState { it.copy(pendingSafetyPrompt = null) }
    }
}

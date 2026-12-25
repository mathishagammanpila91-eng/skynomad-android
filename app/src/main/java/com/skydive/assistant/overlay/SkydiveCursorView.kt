package com.skydive.assistant.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.PathInterpolator
import com.skydive.assistant.data.AgentStatus
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

class SkydiveCursorView(context: Context) : View(context) {

    private data class TrailPoint(val x: Float, val y: Float, var alpha: Float)
    private data class Ripple(val x: Float, val y: Float, var progress: Float, val maxRadius: Float, val color: Int)
    private data class SwipeTrace(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        var alpha: Float, val color: Int
    )

    private var cursorX = 520f
    private var cursorY = 920f
    private var targetTilt = 0f
    private var currentTilt = 0f
    private var cursorScale = 1.0f
    private var accentColor = Color.parseColor("#38BDF8")
    private var status: AgentStatus = AgentStatus.IDLE
    private var badgeText: String = ""
    private var pressScale = 1.0f
    private var pulsePhase = 0f
    private var cursorVisible = true

    private val density = resources.displayMetrics.density
    private val trail = ArrayList<TrailPoint>(24)
    private val ripples = ArrayList<Ripple>(8)
    private val swipes = ArrayList<SwipeTrace>(4)

    private val cursorPath = Path()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        pathEffect = CornerPathEffect(2.4f * density)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeJoin = Paint.Join.ROUND
        pathEffect = CornerPathEffect(2.4f * density)
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEA0F172A.toInt()
        style = Paint.Style.FILL
    }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgeRect = RectF()

    private val easeInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private var moveAnimator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null
    private var lastFrameTime = System.nanoTime()

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        buildCursorPath()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameTime = System.nanoTime()
        removeCallbacks(frameRunnable)
        post(frameRunnable)
    }

    private fun buildCursorPath() {
        val s = density
        cursorPath.reset()
        cursorPath.moveTo(0f, 0f)
        cursorPath.lineTo(0f, 26f * s)
        cursorPath.lineTo(7.2f * s, 20.4f * s)
        cursorPath.lineTo(11.8f * s, 30.2f * s)
        cursorPath.lineTo(16.0f * s, 28.4f * s)
        cursorPath.lineTo(11.4f * s, 18.6f * s)
        cursorPath.lineTo(20.0f * s, 17.8f * s)
        cursorPath.close()
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = ((now - lastFrameTime) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastFrameTime = now

            pulsePhase += dt * when (status) {
                AgentStatus.THINKING, AgentStatus.ACTING -> 7.0f
                AgentStatus.LISTENING -> 5.2f
                AgentStatus.CONFIRMING -> 8.0f
                else -> 2.2f
            }

            currentTilt += (targetTilt - currentTilt) * (dt * 12f).coerceAtMost(1f)
            targetTilt *= 0.90f

            var needsMore = false

            val tIter = trail.iterator()
            while (tIter.hasNext()) {
                val p = tIter.next()
                p.alpha -= dt * 3.0f
                if (p.alpha <= 0f) tIter.remove() else needsMore = true
            }

            val rIter = ripples.iterator()
            while (rIter.hasNext()) {
                val r = rIter.next()
                r.progress += dt * 2.4f
                if (r.progress >= 1f) rIter.remove() else needsMore = true
            }

            val sIter = swipes.iterator()
            while (sIter.hasNext()) {
                val sw = sIter.next()
                sw.alpha -= dt * 1.15f
                if (sw.alpha <= 0f) sIter.remove() else needsMore = true
            }

            if (cursorVisible || needsMore || ripples.isNotEmpty() || swipes.isNotEmpty()) {
                invalidate()
            }
            postDelayed(this, 16L)
        }
    }

    fun setStyle(accent: Int, scale: Float, visible: Boolean) {
        accentColor = accent
        cursorScale = scale.coerceIn(0.7f, 1.6f)
        cursorVisible = visible
        invalidate()
    }

    fun setStatus(newStatus: AgentStatus, label: String = "") {
        status = newStatus
        badgeText = label
        invalidate()
    }

    fun setPositionImmediate(x: Float, y: Float) {
        moveAnimator?.cancel()
        cursorX = x
        cursorY = y
        invalidate()
    }

    fun getCurrentPosition(): PointF = PointF(cursorX, cursorY)

    fun moveTo(x: Float, y: Float, durationMs: Long, onEnd: (() -> Unit)? = null) {
        moveAnimator?.cancel()
        val startX = cursorX
        val startY = cursorY
        val dist = hypot(x - startX, y - startY)
        if (dist < 4f || durationMs <= 16L) {
            cursorX = x
            cursorY = y
            invalidate()
            onEnd?.invoke()
            return
        }

        // Slight natural arc control point perpendicular to path
        val dx = x - startX
        val dy = y - startY
        val perpX = -dy / dist
        val perpY = dx / dist
        val arcOffset = (dist * 0.08f).coerceAtMost(48f * density) * if (dx >= 0f) 1f else -1f
        val ctrlX = (startX + x) * 0.5f + perpX * arcOffset
        val ctrlY = (startY + y) * 0.5f + perpY * arcOffset

        var prevX = startX
        var prevY = startY

        moveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(80L, 1400L)
            interpolator = easeInterpolator
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val inv = 1f - t
                val nx = inv * inv * startX + 2f * inv * t * ctrlX + t * t * x
                val ny = inv * inv * startY + 2f * inv * t * ctrlY + t * t * y
                val stepDx = nx - prevX
                targetTilt = (stepDx * 0.55f).coerceIn(-18f, 18f)
                prevX = nx
                prevY = ny
                cursorX = nx
                cursorY = ny
                if (trail.size > 22) trail.removeAt(0)
                trail.add(TrailPoint(nx, ny, 0.9f))
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    fun triggerClickRipple(x: Float = cursorX, y: Float = cursorY, longPress: Boolean = false) {
        val color = activeStateColor()
        ripples.add(
            Ripple(
                x = x,
                y = y,
                progress = 0f,
                maxRadius = if (longPress) 54f * density else 34f * density,
                color = color
            )
        )
        if (longPress) {
            ripples.add(Ripple(x, y, -0.22f, 44f * density, Color.WHITE))
        }

        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(1f, 0.78f, 1.06f, 1f).apply {
            duration = if (longPress) 380L else 210L
            addUpdateListener {
                pressScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun addSwipeTrace(x1: Float, y1: Float, x2: Float, y2: Float) {
        swipes.add(SwipeTrace(x1, y1, x2, y2, 1f, activeStateColor()))
        invalidate()
    }

    private fun activeStateColor(): Int = when (status) {
        AgentStatus.CONFIRMING -> Color.parseColor("#F59E0B")
        AgentStatus.PAUSED_BY_USER -> Color.parseColor("#FB7185")
        AgentStatus.GUIDING -> Color.parseColor("#22D3EE")
        AgentStatus.LISTENING -> Color.parseColor("#60A5FA")
        AgentStatus.ERROR -> Color.parseColor("#EF4444")
        else -> accentColor
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val color = activeStateColor()

        // 1. Swipe traces
        for (sw in swipes) {
            trailPaint.strokeWidth = 6f * density
            trailPaint.shader = LinearGradient(
                sw.x1, sw.y1, sw.x2, sw.y2,
                Color.argb(0, Color.red(sw.color), Color.green(sw.color), Color.blue(sw.color)),
                Color.argb((sw.alpha * 220).toInt(), Color.red(sw.color), Color.green(sw.color), Color.blue(sw.color)),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(sw.x1, sw.y1, sw.x2, sw.y2, trailPaint)
            trailPaint.shader = null
            // Endpoint chevron
            val angle = atan2((sw.y2 - sw.y1).toDouble(), (sw.x2 - sw.x1).toDouble()).toFloat()
            val len = 12f * density
            val p = Path()
            p.moveTo(
                sw.x2 - len * kotlin.math.cos(angle - 0.55).toFloat(),
                sw.y2 - len * sin(angle - 0.55).toFloat()
            )
            p.lineTo(sw.x2, sw.y2)
            p.lineTo(
                sw.x2 - len * kotlin.math.cos(angle + 0.55).toFloat(),
                sw.y2 - len * sin(angle + 0.55).toFloat()
            )
            trailPaint.color = Color.argb((sw.alpha * 240).toInt(), 255, 255, 255)
            trailPaint.strokeWidth = 2.6f * density
            canvas.drawPath(p, trailPaint)
        }

        // 2. Click ripples
        for (r in ripples) {
            if (r.progress < 0f) continue
            val ease = 1f - (1f - r.progress) * (1f - r.progress)
            val radius = ease * r.maxRadius
            val alpha = ((1f - r.progress) * 235).toInt().coerceIn(0, 255)
            ripplePaint.color = Color.argb(alpha, Color.red(r.color), Color.green(r.color), Color.blue(r.color))
            ripplePaint.strokeWidth = (3.5f - r.progress * 2.2f) * density
            canvas.drawCircle(r.x, r.y, radius, ripplePaint)
        }

        if (!cursorVisible) return

        // 3. Motion ribbon trail
        if (trail.size >= 2) {
            trailPaint.shader = null
            for (i in 1 until trail.size) {
                val p0 = trail[i - 1]
                val p1 = trail[i]
                val ratio = i.toFloat() / trail.size
                val alpha = (p1.alpha * ratio * 155).toInt().coerceIn(0, 255)
                trailPaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
                trailPaint.strokeWidth = (ratio * 7.5f * cursorScale + 1f) * density
                canvas.drawLine(p0.x, p0.y, p1.x, p1.y, trailPaint)
            }
        }

        // 4. Tip aura ring
        val pulse = 0.5f + 0.5f * sin(pulsePhase)
        val auraRadius = (10f + pulse * 8f) * density * cursorScale
        val auraAlpha = when (status) {
            AgentStatus.IDLE -> (40 + pulse * 45).toInt()
            else -> (90 + pulse * 105).toInt()
        }
        haloPaint.color = Color.argb(auraAlpha, Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawCircle(cursorX, cursorY, auraRadius, haloPaint)

        // 5. Crisp AI mouse pointer
        canvas.save()
        canvas.translate(cursorX, cursorY)
        canvas.rotate(currentTilt)
        canvas.scale(cursorScale * pressScale, cursorScale * pressScale)

        // Subtle drop shadow
        canvas.save()
        canvas.translate(1.8f * density, 3.0f * density)
        canvas.drawPath(cursorPath, shadowPaint)
        canvas.restore()

        strokePaint.color = color
        corePaint.color = color
        canvas.drawPath(cursorPath, fillPaint)
        canvas.drawPath(cursorPath, strokePaint)
        canvas.drawCircle(7.0f * density, 11.4f * density, 2.3f * density, corePaint)
        canvas.restore()

        // 6. Floating status pill next to cursor
        val label = badgeText.ifBlank {
            if (status == AgentStatus.IDLE) "" else status.label
        }
        if (label.isNotBlank()) {
            val padH = 9f * density
            val padV = 4.5f * density
            val tw = badgeTextPaint.measureText(label)
            val left = (cursorX + 18f * density * cursorScale).coerceAtMost(width - tw - padH * 2 - 8f * density)
            val top = (cursorY + 22f * density * cursorScale).coerceAtMost(height - 32f * density)
            badgeRect.set(
                left.coerceAtLeast(8f * density),
                top.coerceAtLeast(8f * density),
                left.coerceAtLeast(8f * density) + tw + padH * 2,
                top.coerceAtLeast(8f * density) + 14f * density + padV * 2
            )
            val corner = badgeRect.height() / 2f
            badgeStrokePaint.color = Color.argb(200, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawRoundRect(badgeRect, corner, corner, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, corner, corner, badgeStrokePaint)
            canvas.drawText(label, badgeRect.left + padH, badgeRect.centerY() + 4f * density, badgeTextPaint)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frameRunnable)
        moveAnimator?.cancel()
        pressAnimator?.cancel()
    }
}

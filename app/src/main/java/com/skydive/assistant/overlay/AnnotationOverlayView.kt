package com.skydive.assistant.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.skydive.assistant.data.AnnotationItem
import com.skydive.assistant.data.AnnotationShape
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Click-through Canvas layer that draws Skydive's Teach / Guide Mode overlays:
 * circles, highlight boxes, directional arrows, and glowing target rings.
 * Individual text note chips with upper-left 'X' close buttons are mounted separately
 * by OverlayController so the rest of the screen stays 100% touch-through.
 */
class AnnotationOverlayView(context: Context) : View(context) {

    private var items: List<AnnotationItem> = emptyList()
    private val density = resources.displayMetrics.density
    private var animPhase = 0f
    private var lastTime = System.nanoTime()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rectF = RectF()
    private val numberBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FACC15.toInt() }
    private val numberText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val arrowPath = Path()

    private val ticker = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = ((now - lastTime) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastTime = now
            if (items.isNotEmpty()) {
                animPhase += dt * 4.5f
                invalidate()
                postDelayed(this, 16L)
            }
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun setAnnotations(list: List<AnnotationItem>) {
        val wasEmpty = items.isEmpty()
        items = list
        invalidate()
        if (wasEmpty && list.isNotEmpty()) {
            lastTime = System.nanoTime()
            post(ticker)
        } else if (list.isEmpty()) {
            removeCallbacks(ticker)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty()) return

        val now = System.currentTimeMillis()
        for (item in items) {
            val age = ((now - item.createdAt) / 280f).coerceIn(0f, 1f)
            val ease = 1f - (1f - age) * (1f - age) * (1f - age)
            val pulse = 0.5f + 0.5f * sin(animPhase)
            val c = item.accentColor

            glowPaint.color = Color.argb((65 + pulse * 45).toInt(), Color.red(c), Color.green(c), Color.blue(c))
            glowPaint.strokeWidth = 10f * density
            strokePaint.color = c
            strokePaint.strokeWidth = 3.5f * density
            fillPaint.color = Color.argb(30, Color.red(c), Color.green(c), Color.blue(c))

            when (val shape = item.shape) {
                is AnnotationShape.Number -> {
                    val radius = 11f * density
                    val cx = shape.cx.coerceAtLeast(radius)
                    val cy = shape.cy.coerceAtLeast(radius)
                    canvas.drawCircle(cx, cy, radius, numberBack)
                    canvas.drawText(shape.number.toString(), cx, cy + 4.5f * density, numberText)
                }
                is AnnotationShape.Circle -> {
                    val r = shape.radius * (0.65f + 0.35f * ease) + pulse * 3f * density
                    canvas.drawCircle(shape.cx, shape.cy, r, fillPaint)
                    canvas.drawCircle(shape.cx, shape.cy, r, glowPaint)
                    canvas.drawCircle(shape.cx, shape.cy, r, strokePaint)
                }

                is AnnotationShape.Box -> {
                    val pad = 4f * density
                    rectF.set(
                        shape.rect.left - pad,
                        shape.rect.top - pad,
                        shape.rect.right + pad,
                        shape.rect.bottom + pad
                    )
                    val corner = 14f * density
                    canvas.drawRoundRect(rectF, corner, corner, fillPaint)
                    canvas.drawRoundRect(rectF, corner, corner, glowPaint)
                    strokePaint.pathEffect = DashPathEffect(floatArrayOf(12f * density, 6f * density), -animPhase * 12f)
                    canvas.drawRoundRect(rectF, corner, corner, strokePaint)
                    strokePaint.pathEffect = null
                }

                is AnnotationShape.Arrow -> {
                    val ex = shape.startX + (shape.endX - shape.startX) * ease
                    val ey = shape.startY + (shape.endY - shape.startY) * ease
                    // Slight curve
                    val midX = (shape.startX + ex) * 0.5f
                    val midY = (shape.startY + ey) * 0.5f - 28f * density
                    arrowPath.reset()
                    arrowPath.moveTo(shape.startX, shape.startY)
                    arrowPath.quadTo(midX, midY, ex, ey)
                    canvas.drawPath(arrowPath, glowPaint)
                    canvas.drawPath(arrowPath, strokePaint)

                    // Arrowhead
                    val angle = atan2((ey - midY).toDouble(), (ex - midX).toDouble())
                    val headLen = 16f * density
                    val xA = ex - headLen * cos(angle - 0.52).toFloat()
                    val yA = ey - headLen * sin(angle - 0.52).toFloat()
                    val xB = ex - headLen * cos(angle + 0.52).toFloat()
                    val yB = ey - headLen * sin(angle + 0.52).toFloat()
                    arrowPath.reset()
                    arrowPath.moveTo(xA, yA)
                    arrowPath.lineTo(ex, ey)
                    arrowPath.lineTo(xB, yB)
                    canvas.drawPath(arrowPath, strokePaint)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(ticker)
    }
}

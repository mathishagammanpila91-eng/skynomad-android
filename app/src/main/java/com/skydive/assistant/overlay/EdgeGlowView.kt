package com.skydive.assistant.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A soft pulsing light around the screen while Skynomad is listening or working. */
class EdgeGlowView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var color = 0
    private val pulse = ValueAnimator.ofFloat(0.45f, 1f).apply {
        duration = 900
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { alpha = it.animatedValue as Float }
    }

    init {
        visibility = GONE
    }

    /** 0 turns it off. */
    fun glow(argb: Int) {
        if (argb == color) return
        color = argb
        if (argb == 0) {
            pulse.cancel()
            visibility = GONE
        } else {
            visibility = VISIBLE
            if (!pulse.isStarted) pulse.start()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        // Wider strokes are fainter, which reads as a glow without needing blur.
        for (i in 4 downTo 1) {
            paint.strokeWidth = i * 7f * density
            paint.color = (color and 0x00FFFFFF) or ((150 / i) shl 24)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
}

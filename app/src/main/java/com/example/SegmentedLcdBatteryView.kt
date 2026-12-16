package com.example

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Lightweight custom View drawing a segmented 5-bar LCD battery/load indicator
 * inspired by the top status bar of digital USB charger displays.
 */
class SegmentedLcdBatteryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var activeBars: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, TOTAL_BARS)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var activeColor: Int = 0xFFE6F4FF.toInt()
        set(value) {
            field = value
            invalidate()
        }

    var inactiveColor: Int = 0x447CB3FF
        set(value) {
            field = value
            invalidate()
        }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bodyRect = RectF()
    private val nubRect = RectF()
    private val segmentRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val strokeWidth = (h * 0.08f).coerceAtLeast(2f)
        borderPaint.strokeWidth = strokeWidth
        borderPaint.color = activeColor

        val nubWidth = (w * 0.08f).coerceAtLeast(3f)
        val bodyRight = w - nubWidth - strokeWidth * 0.5f
        val halfStroke = strokeWidth * 0.5f

        bodyRect.set(halfStroke, halfStroke, bodyRight, h - halfStroke)
        val corner = h * 0.14f
        canvas.drawRoundRect(bodyRect, corner, corner, borderPaint)

        // Battery terminal nub on the right
        fillPaint.color = activeColor
        val nubTop = h * 0.28f
        val nubBottom = h * 0.72f
        nubRect.set(bodyRight, nubTop, w, nubBottom)
        canvas.drawRoundRect(nubRect, corner * 0.5f, corner * 0.5f, fillPaint)

        // 5 segmented bars inside the battery shell
        val innerPadding = strokeWidth * 1.6f
        val innerLeft = bodyRect.left + innerPadding
        val innerRight = bodyRect.right - innerPadding
        val innerTop = bodyRect.top + innerPadding
        val innerBottom = bodyRect.bottom - innerPadding
        val availableWidth = (innerRight - innerLeft).coerceAtLeast(0f)
        val gap = (availableWidth * 0.06f).coerceAtLeast(2f)
        val segmentWidth = ((availableWidth - gap * (TOTAL_BARS - 1)) / TOTAL_BARS).coerceAtLeast(1f)

        for (i in 0 until TOTAL_BARS) {
            val left = innerLeft + i * (segmentWidth + gap)
            val right = left + segmentWidth
            segmentRect.set(left, innerTop, right, innerBottom)
            fillPaint.color = if (i < activeBars) activeColor else inactiveColor
            canvas.drawRoundRect(segmentRect, 1.5f, 1.5f, fillPaint)
        }
    }

    companion object {
        private const val TOTAL_BARS = 5
    }
}

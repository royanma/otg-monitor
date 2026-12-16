package com.example

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Lightweight real-time waveform oscilloscope View for the last 60 seconds of OTG current (mA).
 */
class OtgWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val samples = ArrayDeque<Double>(MAX_SAMPLES)
    private var maxScaleMa = MIN_SCALE_MA

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF071D46.toInt()
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F53B0.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x443B76DE
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E676.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7CE8FF.toInt()
        textSize = 24f
        isFakeBoldText = true
    }

    private val linePath = Path()
    private val fillPath = Path()

    fun addSample(currentMa: Double) {
        if (samples.size >= MAX_SAMPLES) {
            samples.removeFirst()
        }
        samples.addLast(currentMa.coerceAtLeast(0.0))
        recomputeScale()
        invalidate()
    }

    fun setSamples(values: List<Double>) {
        samples.clear()
        values.takeLast(MAX_SAMPLES).forEach { samples.addLast(it.coerceAtLeast(0.0)) }
        recomputeScale()
        invalidate()
    }

    fun getSamples(): List<Double> = samples.toList()

    fun clearSamples() {
        samples.clear()
        maxScaleMa = MIN_SCALE_MA
        invalidate()
    }

    private fun recomputeScale() {
        val peak = samples.maxOrNull() ?: 0.0
        maxScaleMa = when {
            peak <= 450.0 -> 500.0
            peak <= 950.0 -> 1000.0
            peak <= 1450.0 -> 1500.0
            peak <= 1950.0 -> 2000.0
            else -> max(2500.0, peak * 1.15)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) {
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                0x5500E676,
                0x0500E676,
                Shader.TileMode.CLAMP
            )
            labelPaint.textSize = (h * 0.14f).coerceIn(18f, 28f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 4f
        canvas.drawRoundRect(pad, pad, w - pad, h - pad, 12f, 12f, bgPaint)
        canvas.drawRoundRect(pad, pad, w - pad, h - pad, 12f, 12f, borderPaint)

        val chartLeft = 14f
        val chartRight = w - 14f
        val chartTop = 18f
        val chartBottom = h - 14f
        val chartW = (chartRight - chartLeft).coerceAtLeast(1f)
        val chartH = (chartBottom - chartTop).coerceAtLeast(1f)

        // Horizontal reference lines (50% and 100%)
        val midY = chartTop + chartH * 0.5f
        canvas.drawLine(chartLeft, chartTop, chartRight, chartTop, gridPaint)
        canvas.drawLine(chartLeft, midY, chartRight, midY, gridPaint)

        // Scale label
        canvas.drawText("${maxScaleMa.toInt()} mA", chartLeft + 4f, chartTop + labelPaint.textSize, labelPaint)

        if (samples.isEmpty()) return

        linePath.reset()
        fillPath.reset()

        val count = samples.size
        val stepX = if (MAX_SAMPLES > 1) chartW / (MAX_SAMPLES - 1) else chartW
        // Right-align samples so newest data appears on the right and scrolls left
        val startOffsetIndex = MAX_SAMPLES - count

        var firstX = chartLeft
        var lastX = chartLeft

        samples.forEachIndexed { index, value ->
            val x = chartLeft + (startOffsetIndex + index) * stepX
            val normalized = (value / maxScaleMa).coerceIn(0.0, 1.0).toFloat()
            val y = chartBottom - normalized * chartH

            if (index == 0) {
                firstX = x
                linePath.moveTo(x, y)
                fillPath.moveTo(x, chartBottom)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            lastX = x
        }

        if (count == 1) {
            // Draw a visible horizontal dash for single sample
            val y = chartBottom - ((samples.first() / maxScaleMa).coerceIn(0.0, 1.0).toFloat()) * chartH
            canvas.drawCircle(lastX, y, 5f, linePaint)
        } else {
            fillPath.lineTo(lastX, chartBottom)
            fillPath.lineTo(firstX, chartBottom)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }
    }

    companion object {
        const val MAX_SAMPLES = 60
        private const val MIN_SCALE_MA = 500.0
    }
}

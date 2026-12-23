package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Transparent, pass-through (FLAG_NOT_TOUCHABLE) touchscreen heatmap overlay.
 *
 * Visualizes live gaze focus and recent dwell/click hotspots with soft translucent
 * thermal glows so the user always sees where a wink click will land without blocking touch.
 */
class GazeHeatmapOverlayView(context: Context) : View(context) {

    private val cols = 12
    private val rows = 22
    private val heatGrid = FloatArray(cols * rows)

    private var gazeNormX = 0.5f
    private var gazeNormY = 0.5f
    private var hasActiveFace = false
    private var lastDecayMs = SystemClock.elapsedRealtime()

    private var tapNormX = 0.5f
    private var tapNormY = 0.5f
    private var tapPulseStartMs = -10_000L

    private val heatPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorWhiteBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        color = Color.argb(215, 255, 255, 255)
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.argb(235, 2, 132, 199)
    }
    private val cursorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(245, 2, 132, 199)
    }
    private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(46, 56, 189, 248)
    }
    private val tapRipplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    fun updateGaze(normX: Float, normY: Float, faceActive: Boolean) {
        gazeNormX = normX.coerceIn(0.02f, 0.98f)
        gazeNormY = normY.coerceIn(0.02f, 0.98f)
        hasActiveFace = faceActive

        val now = SystemClock.elapsedRealtime()
        decayGrid(now)

        if (faceActive) {
            depositHeat(gazeNormX, gazeNormY, amount = 0.14f)
        }
        postInvalidateOnAnimation()
    }

    fun triggerClickRipple(normX: Float, normY: Float) {
        tapNormX = normX.coerceIn(0.02f, 0.98f)
        tapNormY = normY.coerceIn(0.02f, 0.98f)
        tapPulseStartMs = SystemClock.elapsedRealtime()
        depositHeat(tapNormX, tapNormY, amount = 0.55f)
        postInvalidateOnAnimation()
    }

    fun clearHeatmap() {
        heatGrid.fill(0f)
        hasActiveFace = false
        invalidate()
    }

    private fun depositHeat(normX: Float, normY: Float, amount: Float) {
        val cx = (normX * cols).toInt().coerceIn(0, cols - 1)
        val cy = (normY * rows).toInt().coerceIn(0, rows - 1)

        for (dy in -1..1) {
            for (dx in -1..1) {
                val nx = cx + dx
                val ny = cy + dy
                if (nx in 0 until cols && ny in 0 until rows) {
                    val falloff = if (dx == 0 && dy == 0) 1.0f else 0.42f
                    val idx = ny * cols + nx
                    heatGrid[idx] = min(1.0f, heatGrid[idx] + amount * falloff)
                }
            }
        }
    }

    private fun decayGrid(nowMs: Long) {
        val dtSec = ((nowMs - lastDecayMs).coerceAtLeast(0L)) / 1000f
        if (dtSec < 0.08f) return
        lastDecayMs = nowMs
        val factor = max(0.70f, 1.0f - dtSec * 0.18f)
        for (i in heatGrid.indices) {
            heatGrid[i] = if (heatGrid[i] < 0.015f) 0f else heatGrid[i] * factor
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.elapsedRealtime()
        decayGrid(now)

        val cellW = w / cols
        val cellH = h / rows
        val radius = max(cellW, cellH) * 1.15f

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val intensity = heatGrid[r * cols + c]
                if (intensity <= 0.03f) continue

                val cx = (c + 0.5f) * cellW
                val cy = (r + 0.5f) * cellH
                val alpha = (intensity * 68f).toInt().coerceIn(6, 72)

                val centerColor = when {
                    intensity > 0.72f -> Color.argb(alpha, 236, 72, 153)   // Warm coral/magenta
                    intensity > 0.38f -> Color.argb(alpha, 245, 158, 11)   // Warm amber
                    else -> Color.argb(alpha, 14, 165, 233)                // Cool cyan
                }

                heatPaint.shader = RadialGradient(
                    cx,
                    cy,
                    radius,
                    intArrayOf(centerColor, Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, radius, heatPaint)
            }
        }
        heatPaint.shader = null

        if (hasActiveFace) {
            val gx = gazeNormX * w
            val gy = gazeNormY * h
            val density = resources.displayMetrics.density
            val ringR = 13.5f * density
            canvas.drawCircle(gx, gy, 24f * density, cursorHaloPaint)
            canvas.drawCircle(gx, gy, ringR, cursorWhiteBorderPaint)
            canvas.drawCircle(gx, gy, ringR, cursorRingPaint)
            canvas.drawCircle(gx, gy, 4f * density, cursorDotPaint)
        }

        val rippleElapsed = now - tapPulseStartMs
        if (rippleElapsed in 0L..550L) {
            val progress = rippleElapsed / 550f
            val density = resources.displayMetrics.density
            val rippleRadius = (12f + progress * 34f) * density
            val alpha = ((1f - progress) * 210f).toInt().coerceIn(0, 210)
            tapRipplePaint.color = Color.argb(alpha, 236, 72, 153)
            canvas.drawCircle(tapNormX * w, tapNormY * h, rippleRadius, tapRipplePaint)
            postInvalidateOnAnimation()
        }
    }
}

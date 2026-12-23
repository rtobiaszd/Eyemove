package com.example.vision

import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.sqrt

data class FrameImageMetrics(
    val ambientLuma: Float,
    val centerContrast: Float,
    val sceneMotionEnergy: Float
)

/**
 * Extracts lightweight ambient luminance, contrast, and frame-to-frame motion energy
 * from CameraX YUV_420_888 Y-plane pixels completely offline.
 */
class CameraSignalExtractor {

    private var previousGrid: FloatArray? = null
    private var lumaEma = 0.55f
    private var contrastEma = 0.50f
    private var motionEma = 0f

    fun extract(imageProxy: ImageProxy): FrameImageMetrics {
        val plane = imageProxy.planes.firstOrNull() ?: return currentMetrics()
        val width = imageProxy.width
        val height = imageProxy.height
        if (width <= 0 || height <= 0) return currentMetrics()

        val buffer = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val capacity = buffer.limit()

        val grid = FloatArray(GRID_COLS * GRID_ROWS)
        var idx = 0
        for (gy in 0 until GRID_ROWS) {
            val y = ((gy + 0.5f) / GRID_ROWS * height).toInt().coerceIn(0, height - 1)
            val rowOffset = y * rowStride
            for (gx in 0 until GRID_COLS) {
                val x = ((gx + 0.5f) / GRID_COLS * width).toInt().coerceIn(0, width - 1)
                val pos = rowOffset + x * pixelStride
                val luma = if (pos in 0 until capacity) {
                    (buffer.get(pos).toInt() and 0xFF) / 255f
                } else {
                    lumaEma
                }
                grid[idx++] = luma
            }
        }

        return evaluateGrid(grid)
    }

    fun evaluateGrid(grid: FloatArray): FrameImageMetrics {
        if (grid.isEmpty()) return currentMetrics()

        var sum = 0f
        for (v in grid) sum += v
        val mean = sum / grid.size

        var sqDiffSum = 0f
        for (v in grid) {
            val d = v - mean
            sqDiffSum += d * d
        }
        val stdDev = sqrt(sqDiffSum / grid.size)
        val normalizedContrast = (stdDev * 3.2f).coerceIn(0f, 1f)

        val prev = previousGrid
        var motion = 0f
        if (prev != null && prev.size == grid.size) {
            var diffSum = 0f
            for (i in grid.indices) {
                diffSum += abs(grid[i] - prev[i])
            }
            motion = (diffSum / grid.size).coerceIn(0f, 1f)
        }
        previousGrid = grid.copyOf()

        lumaEma = lumaEma * 0.78f + mean * 0.22f
        contrastEma = contrastEma * 0.78f + normalizedContrast * 0.22f
        motionEma = motionEma * 0.70f + motion * 0.30f

        return currentMetrics()
    }

    fun reset() {
        previousGrid = null
        motionEma = 0f
    }

    private fun currentMetrics(): FrameImageMetrics = FrameImageMetrics(
        ambientLuma = lumaEma,
        centerContrast = contrastEma,
        sceneMotionEnergy = motionEma
    )

    companion object {
        private const val GRID_COLS = 12
        private const val GRID_ROWS = 9
    }
}

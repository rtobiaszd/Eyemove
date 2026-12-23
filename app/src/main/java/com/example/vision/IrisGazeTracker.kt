package com.example.vision

import android.graphics.PointF
import android.graphics.Rect
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class IrisObservation(
    val normX: Float,
    val normY: Float,
    val confidence: Float
)

data class EyeCalibrationMatrix(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val gainX: Float = 1.0f,
    val gainY: Float = 1.0f,
    val isCalibrated: Boolean = false
)

data class CalibrationTargetSample(
    val targetNormX: Float,
    val targetNormY: Float,
    val rawFeatureX: Float,
    val rawFeatureY: Float
)

/**
 * Pure-Kotlin 2D One-Euro adaptive low-pass filter.
 * Provides rock-solid cursor stability during fixation while eliminating lag on saccades.
 */
class OneEuroFilter2D(
    private val minCutoffHz: Float = 1.1f,
    private val beta: Float = 12.0f,
    private val dCutoffHz: Float = 1.5f
) {
    private var prevTimeMs: Long = -1L
    private var xHat: Float = 0.5f
    private var yHat: Float = 0.5f
    private var dxHat: Float = 0f
    private var dyHat: Float = 0f

    fun reset(x: Float = 0.5f, y: Float = 0.5f) {
        prevTimeMs = -1L
        xHat = x
        yHat = y
        dxHat = 0f
        dyHat = 0f
    }

    fun filter(timestampMs: Long, rawX: Float, rawY: Float): Pair<Float, Float> {
        if (prevTimeMs < 0L) {
            prevTimeMs = timestampMs
            xHat = rawX
            yHat = rawY
            dxHat = 0f
            dyHat = 0f
            return xHat to yHat
        }

        val dtSec = ((timestampMs - prevTimeMs).coerceIn(10L, 250L)) / 1000f
        prevTimeMs = timestampMs

        val dx = (rawX - xHat) / dtSec
        val dy = (rawY - yHat) / dtSec

        val alphaD = smoothingAlpha(dtSec, dCutoffHz)
        dxHat = dxHat + alphaD * (dx - dxHat)
        dyHat = dyHat + alphaD * (dy - dyHat)

        val speed = hypot(dxHat, dyHat)
        val cutoff = minCutoffHz + beta * speed
        val alpha = smoothingAlpha(dtSec, cutoff)

        xHat = (xHat + alpha * (rawX - xHat)).coerceIn(0.01f, 0.99f)
        yHat = (yHat + alpha * (rawY - yHat)).coerceIn(0.01f, 0.99f)
        return xHat to yHat
    }

    private fun smoothingAlpha(dtSec: Float, cutoffHz: Float): Float {
        val tau = 1.0f / (2.0f * PI.toFloat() * cutoffHz.coerceAtLeast(0.1f))
        return (1.0f / (1.0f + tau / dtSec)).coerceIn(0.05f, 0.96f)
    }
}

/**
 * Extracts sub-pixel iris/pupil position relative to each eye socket directly from
 * CameraX Y-luminance pixels + ML Kit Eye Contours / Landmarks.
 */
object IrisGazeTracker {

    fun uprightToBufferCoords(
        ux: Float,
        uy: Float,
        bufferWidth: Int,
        bufferHeight: Int,
        rotationDegrees: Int
    ): Pair<Float, Float> {
        return when (((rotationDegrees % 360) + 360) % 360) {
            90 -> uy to (bufferHeight - 1f - ux)
            180 -> (bufferWidth - 1f - ux) to (bufferHeight - 1f - uy)
            270 -> (bufferWidth - 1f - uy) to ux
            else -> ux to uy
        }
    }

    fun uprightDimensions(
        bufferWidth: Int,
        bufferHeight: Int,
        rotationDegrees: Int
    ): Pair<Int, Int> {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        return if (normalized == 90 || normalized == 270) {
            bufferHeight to bufferWidth
        } else {
            bufferWidth to bufferHeight
        }
    }

    fun extractIrisObservation(
        imageProxy: ImageProxy,
        face: Face
    ): IrisObservation? {
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val bufW = imageProxy.width
        val bufH = imageProxy.height
        if (bufW <= 0 || bufH <= 0) return null

        val rotation = imageProxy.imageInfo.rotationDegrees
        val buffer = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val capacity = buffer.limit()

        val leftObs = extractSingleEye(
            contourPoints = face.getContour(FaceContour.LEFT_EYE)?.points,
            landmarkPos = face.getLandmark(FaceLandmark.LEFT_EYE)?.position,
            faceBounds = face.boundingBox,
            eyeOpenProb = face.leftEyeOpenProbability ?: 0.85f,
            rollDeg = face.headEulerAngleZ,
            sampleLuma = { ux, uy ->
                val (bx, by) = uprightToBufferCoords(ux, uy, bufW, bufH, rotation)
                val ix = bx.toInt().coerceIn(0, bufW - 1)
                val iy = by.toInt().coerceIn(0, bufH - 1)
                val idx = iy * rowStride + ix * pixelStride
                if (idx in 0 until capacity) (buffer.get(idx).toInt() and 0xFF) / 255f else 0.5f
            }
        )

        val rightObs = extractSingleEye(
            contourPoints = face.getContour(FaceContour.RIGHT_EYE)?.points,
            landmarkPos = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position,
            faceBounds = face.boundingBox,
            eyeOpenProb = face.rightEyeOpenProbability ?: 0.85f,
            rollDeg = face.headEulerAngleZ,
            sampleLuma = { ux, uy ->
                val (bx, by) = uprightToBufferCoords(ux, uy, bufW, bufH, rotation)
                val ix = bx.toInt().coerceIn(0, bufW - 1)
                val iy = by.toInt().coerceIn(0, bufH - 1)
                val idx = iy * rowStride + ix * pixelStride
                if (idx in 0 until capacity) (buffer.get(idx).toInt() and 0xFF) / 255f else 0.5f
            }
        )

        return when {
            leftObs != null && rightObs != null -> {
                val wL = leftObs.confidence
                val wR = rightObs.confidence
                val totalW = (wL + wR).coerceAtLeast(0.01f)
                IrisObservation(
                    normX = (leftObs.normX * wL + rightObs.normX * wR) / totalW,
                    normY = (leftObs.normY * wL + rightObs.normY * wR) / totalW,
                    confidence = max(wL, wR)
                )
            }
            leftObs != null -> leftObs
            rightObs != null -> rightObs
            else -> null
        }
    }

    private fun extractSingleEye(
        contourPoints: List<PointF>?,
        landmarkPos: PointF?,
        faceBounds: Rect,
        eyeOpenProb: Float,
        rollDeg: Float,
        sampleLuma: (ux: Float, uy: Float) -> Float
    ): IrisObservation? {
        if (eyeOpenProb < 0.42f) return null

        val minX: Float
        val maxX: Float
        val minY: Float
        val maxY: Float

        if (!contourPoints.isNullOrEmpty() && contourPoints.size >= 6) {
            var x0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (p in contourPoints) {
                if (p.x < x0) x0 = p.x
                if (p.x > x1) x1 = p.x
                if (p.y < y0) y0 = p.y
                if (p.y > y1) y1 = p.y
            }
            minX = x0
            maxX = x1
            minY = y0
            maxY = y1
        } else if (landmarkPos != null && faceBounds.width() > 0) {
            val halfW = faceBounds.width() * 0.11f
            val halfH = faceBounds.height() * 0.045f
            minX = landmarkPos.x - halfW
            maxX = landmarkPos.x + halfW
            minY = landmarkPos.y - halfH
            maxY = landmarkPos.y + halfH
        } else {
            return null
        }

        val eyeW = (maxX - minX)
        val eyeH = (maxY - minY)
        if (eyeW < 10f || eyeH < 3.5f) return null

        val socketCx = (minX + maxX) * 0.5f
        val socketCy = (minY + maxY) * 0.5f

        // Sample interior palpebral aperture (skipping inner/outer corners and upper eyelash shadow)
        val cols = 15
        val rows = 9
        val xStart = minX + eyeW * 0.12f
        val xEnd = maxX - eyeW * 0.12f
        val yStart = minY + eyeH * 0.18f
        val yEnd = maxY - eyeH * 0.10f

        val lumas = FloatArray(cols * rows)
        val xs = FloatArray(cols * rows)
        val ys = FloatArray(cols * rows)

        var idx = 0
        for (r in 0 until rows) {
            val fy = if (rows > 1) r / (rows - 1f) else 0.5f
            val uy = yStart + fy * (yEnd - yStart)
            for (c in 0 until cols) {
                val fx = if (cols > 1) c / (cols - 1f) else 0.5f
                val ux = xStart + fx * (xEnd - xStart)
                xs[idx] = ux
                ys[idx] = uy
                lumas[idx] = sampleLuma(ux, uy)
                idx++
            }
        }

        return estimateIrisFromPatch(
            xs = xs,
            ys = ys,
            lumas = lumas,
            socketCx = socketCx,
            socketCy = socketCy,
            eyeWidth = eyeW,
            rollDeg = rollDeg,
            eyeOpenProb = eyeOpenProb
        )
    }

    /**
     * Pure-Kotlin sub-pixel iris centroid solver inside an eye ROI patch.
     * Separates dark iris core from sclera using adaptive 24th-percentile threshold +
     * quadratic darkness weighting, then de-rotates by head roll.
     */
    fun estimateIrisFromPatch(
        xs: FloatArray,
        ys: FloatArray,
        lumas: FloatArray,
        socketCx: Float,
        socketCy: Float,
        eyeWidth: Float,
        rollDeg: Float,
        eyeOpenProb: Float
    ): IrisObservation? {
        if (lumas.isEmpty() || eyeWidth <= 1f) return null

        val sorted = lumas.sortedArray()
        val p10 = sorted[(sorted.size * 0.10f).toInt().coerceIn(0, sorted.lastIndex)]
        val p32 = sorted[(sorted.size * 0.32f).toInt().coerceIn(0, sorted.lastIndex)]
        val p85 = sorted[(sorted.size * 0.85f).toInt().coerceIn(0, sorted.lastIndex)]

        val irisContrast = (p85 - p10).coerceAtLeast(0f)
        if (irisContrast < 0.035f) return null

        val threshold = p32 + irisContrast * 0.10f
        var weightSum = 0f
        var sumX = 0f
        var sumY = 0f

        for (i in lumas.indices) {
            val luma = lumas[i]
            if (luma <= threshold) {
                val depth = (threshold - luma).coerceAtLeast(0.002f)
                val w = depth * depth
                weightSum += w
                sumX += xs[i] * w
                sumY += ys[i] * w
            }
        }

        if (weightSum <= 1e-6f) return null

        val irisX = sumX / weightSum
        val irisY = sumY / weightSum

        val rawDx = irisX - socketCx
        val rawDy = irisY - socketCy

        // De-rotate by head roll so sideways head tilt maps correctly to screen X/Y
        val rad = Math.toRadians((-rollDeg).toDouble())
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val alignedDx = rawDx * cosR - rawDy * sinR
        val alignedDy = rawDx * sinR + rawDy * cosR

        // In upright camera coordinates (facing subject):
        // subject looking to screen LEFT moves iris toward +X in image -> negate alignedDx
        // subject looking DOWN moves iris toward +Y in image -> +alignedDy
        // Normalize both axes by stable eyeWidth (horizontally ~0.28*eyeW, vertically ~0.13*eyeW)
        val normOffsetX = (-alignedDx / (eyeWidth * 0.26f)).coerceIn(-1.5f, 1.5f)
        val normOffsetY = (alignedDy / (eyeWidth * 0.13f)).coerceIn(-1.5f, 1.5f)

        val confidence = ((irisContrast * 3.5f).coerceIn(0.25f, 1.0f)) * eyeOpenProb.coerceIn(0.4f, 1.0f)
        return IrisObservation(
            normX = normOffsetX,
            normY = normOffsetY,
            confidence = confidence.coerceIn(0.1f, 1.0f)
        )
    }
}

object GazeCalibrationFitter {

    /**
     * Fits gain and center offset from 5-point calibration samples using linear regression
     * mapping raw gaze feature [-1..1] -> screen coordinates [0..1] (centered around 0.5).
     */
    fun fit(samples: List<CalibrationTargetSample>): EyeCalibrationMatrix? {
        if (samples.size < 3) return null

        val gainX = fitAxisGain(samples.map { it.rawFeatureX to (it.targetNormX - 0.5f) })
            .coerceIn(0.55f, 4.20f)
        val gainY = fitAxisGain(samples.map { it.rawFeatureY to (it.targetNormY - 0.5f) })
            .coerceIn(0.55f, 4.20f)

        var sumBiasX = 0f
        var sumBiasY = 0f
        for (s in samples) {
            sumBiasX += (s.targetNormX - 0.5f) - (s.rawFeatureX * gainX * 0.5f)
            sumBiasY += (s.targetNormY - 0.5f) - (s.rawFeatureY * gainY * 0.5f)
        }
        val offsetX = (sumBiasX / samples.size).coerceIn(-0.28f, 0.28f)
        val offsetY = (sumBiasY / samples.size).coerceIn(-0.28f, 0.28f)

        return EyeCalibrationMatrix(
            offsetX = offsetX,
            offsetY = offsetY,
            gainX = gainX,
            gainY = gainY,
            isCalibrated = true
        )
    }

    private fun fitAxisGain(points: List<Pair<Float, Float>>): Float {
        val meanX = points.map { it.first }.average().toFloat()
        val meanY = points.map { it.second }.average().toFloat()
        var num = 0f
        var den = 0f
        for ((x, y) in points) {
            val dx = x - meanX
            val dy = y - meanY
            num += dx * dy
            den += dx * dx
        }
        if (den < 0.01f) return 1.0f
        // Raw feature in [-1..1] maps via (feature * gain * 0.5 + 0.5) -> target - 0.5 = feature * (gain * 0.5)
        val slope = num / den
        return (slope * 2.0f)
    }
}

package com.example

import com.example.vision.CalibrationTargetSample
import com.example.vision.GazeCalibrationFitter
import com.example.vision.IrisGazeTracker
import com.example.vision.OneEuroFilter2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrisGazeTrackerTest {

    @Test
    fun `uprightToBufferCoords maps all four rotations accurately`() {
        val (bx0, by0) = IrisGazeTracker.uprightToBufferCoords(10f, 20f, 640, 480, 0)
        assertEquals(10f, bx0, 0.01f)
        assertEquals(20f, by0, 0.01f)

        val (bx90, by90) = IrisGazeTracker.uprightToBufferCoords(10f, 20f, 640, 480, 90)
        assertEquals(20f, bx90, 0.01f)
        assertEquals(469f, by90, 0.01f)

        val (bx180, by180) = IrisGazeTracker.uprightToBufferCoords(10f, 20f, 640, 480, 180)
        assertEquals(629f, bx180, 0.01f)
        assertEquals(459f, by180, 0.01f)

        val (bx270, by270) = IrisGazeTracker.uprightToBufferCoords(10f, 20f, 640, 480, 270)
        assertEquals(619f, bx270, 0.01f)
        assertEquals(10f, by270, 0.01f)
    }

    @Test
    fun `estimateIrisFromPatch locates dark pupil when looking left vs right and up vs down`() {
        val cols = 15
        val rows = 9
        val eyeWidth = 30f
        val socketCx = 100f
        val socketCy = 50f

        fun buildPatch(pupilCx: Float, pupilCy: Float): Triple<FloatArray, FloatArray, FloatArray> {
            val xs = FloatArray(cols * rows)
            val ys = FloatArray(cols * rows)
            val lumas = FloatArray(cols * rows)
            var idx = 0
            for (r in 0 until rows) {
                val y = socketCy - 6f + (r / (rows - 1f)) * 12f
                for (c in 0 until cols) {
                    val x = socketCx - 12f + (c / (cols - 1f)) * 24f
                    val dist = kotlin.math.hypot(x - pupilCx, y - pupilCy)
                    xs[idx] = x
                    ys[idx] = y
                    // Dark iris core (0.12 luma) surrounded by bright sclera (0.82 luma)
                    lumas[idx] = if (dist < 4.5f) 0.12f else 0.82f
                    idx++
                }
            }
            return Triple(xs, ys, lumas)
        }

        // Looking screen LEFT -> iris moves toward +X in upright camera frame -> normX < 0
        val (lx, ly, ll) = buildPatch(pupilCx = socketCx + 6f, pupilCy = socketCy)
        val lookLeft = IrisGazeTracker.estimateIrisFromPatch(lx, ly, ll, socketCx, socketCy, eyeWidth, 0f, 0.9f)
        assertNotNull(lookLeft)
        assertTrue(lookLeft!!.normX < -0.35f)

        // Looking screen RIGHT -> iris moves toward -X in upright camera frame -> normX > 0
        val (rx, ry, rl) = buildPatch(pupilCx = socketCx - 6f, pupilCy = socketCy)
        val lookRight = IrisGazeTracker.estimateIrisFromPatch(rx, ry, rl, socketCx, socketCy, eyeWidth, 0f, 0.9f)
        assertNotNull(lookRight)
        assertTrue(lookRight!!.normX > 0.35f)

        // Looking DOWN -> iris moves toward +Y -> normY > 0
        val (dx, dy, dl) = buildPatch(pupilCx = socketCx, pupilCy = socketCy + 3.2f)
        val lookDown = IrisGazeTracker.estimateIrisFromPatch(dx, dy, dl, socketCx, socketCy, eyeWidth, 0f, 0.9f)
        assertNotNull(lookDown)
        assertTrue(lookDown!!.normY > 0.35f)
    }

    @Test
    fun `one euro filter stays smooth on fixation and tracks fast saccade rapidly`() {
        val filter = OneEuroFilter2D(minCutoffHz = 1.0f, beta = 14.0f)

        filter.filter(0L, 0.50f, 0.50f)
        val (jx, jy) = filter.filter(33L, 0.515f, 0.490f)
        // Small jitter should be heavily damped (< 50% of step)
        assertTrue(kotlin.math.abs(jx - 0.50f) < 0.008f)
        assertTrue(kotlin.math.abs(jy - 0.50f) < 0.006f)

        // Large saccade toward 0.85 should accelerate rapidly over ~3 frames
        filter.filter(66L, 0.85f, 0.20f)
        filter.filter(99L, 0.85f, 0.20f)
        val (sx, sy) = filter.filter(132L, 0.85f, 0.20f)
        assertTrue(sx > 0.72f)
        assertTrue(sy < 0.30f)
    }

    @Test
    fun `five-point calibration fitter recovers accurate gain and offset`() {
        val samples = listOf(
            CalibrationTargetSample(0.50f, 0.50f, 0.05f, -0.04f),
            CalibrationTargetSample(0.16f, 0.18f, -0.20f, -0.26f),
            CalibrationTargetSample(0.84f, 0.18f, 0.30f, -0.26f),
            CalibrationTargetSample(0.16f, 0.80f, -0.20f, 0.18f),
            CalibrationTargetSample(0.84f, 0.80f, 0.30f, 0.18f)
        )

        val matrix = GazeCalibrationFitter.fit(samples)
        assertNotNull(matrix)
        assertTrue(matrix!!.isCalibrated)
        assertTrue(matrix.gainX > 1.15f)
        assertTrue(matrix.gainY > 1.15f)

        // Verify fitted transform maps top-left sample closely to (0.16, 0.18)
        val predX = 0.5f + (-0.20f) * matrix.gainX * 0.5f + matrix.offsetX
        val predY = 0.5f + (-0.26f) * matrix.gainY * 0.5f + matrix.offsetY
        assertEquals(0.16f, predX, 0.03f)
        assertEquals(0.18f, predY, 0.03f)
    }
}

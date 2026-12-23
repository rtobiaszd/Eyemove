package com.example

import com.example.vision.AdaptiveIntentLearner
import com.example.vision.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveIntentLearnerTest {

    @Test
    fun `immediate reverse scroll raises threshold to prevent accidental misfires`() {
        val learner = AdaptiveIntentLearner()
        val initialUp = learner.profile.upThresholdDeg

        // User scrolls UP at t=1000, then immediately corrects DOWN at t=1800 (< 2200ms)
        learner.onScrollTriggered(1000L, ScrollDirection.UP, 9.0f)
        val corrected = learner.onScrollTriggered(1800L, ScrollDirection.DOWN, -9.5f)

        assertTrue(corrected)
        assertTrue(learner.profile.upThresholdDeg > initialUp)
        assertEquals(1, learner.profile.correctionCount)
    }

    @Test
    fun `confirmed gentle upward gestures adapt upThreshold downward smoothly`() {
        val learner = AdaptiveIntentLearner()
        val initialUp = learner.profile.upThresholdDeg

        // Repeated confirmed UP gestures with comfortable 9.0 deg peak (target ~6.48 deg)
        var t = 1000L
        repeat(4) {
            learner.onScrollTriggered(t, ScrollDirection.UP, 9.0f)
            learner.flushPendingConfirmation(t + 2600L)
            t += 4000L
        }

        assertTrue(learner.profile.upThresholdDeg < initialUp)
        assertEquals(4, learner.profile.confirmedGesturesCount)
    }

    @Test
    fun `near miss sub-threshold nod nudges threshold toward user reach`() {
        val learner = AdaptiveIntentLearner()
        val initialDown = learner.profile.downThresholdDeg

        val changed = learner.onNearMissGesture(2000L, ScrollDirection.DOWN, 6.8f)

        assertTrue(changed)
        assertTrue(learner.profile.downThresholdDeg < initialDown)
    }

    @Test
    fun `resting eye baseline adapts downward for users with lower open probability`() {
        val learner = AdaptiveIntentLearner()

        var t = 0L
        repeat(30) {
            learner.observeRestingFrame(
                timestampMs = t,
                deltaPitchDeg = 0.3f,
                leftEyeOpenProb = 0.70f,
                rightEyeOpenProb = 0.72f
            )
            t += 50L
        }

        assertTrue(learner.profile.leftOpenBaseline < 0.80f)
        assertTrue(learner.effectiveLeftOpenThreshold() < 0.56f)
    }

    @Test
    fun `immediate horizontal reverse scroll raises leftThresholdDeg`() {
        val learner = AdaptiveIntentLearner()
        val initialLeft = learner.profile.leftThresholdDeg

        learner.onScrollTriggered(1000L, ScrollDirection.LEFT, 11.5f)
        val corrected = learner.onScrollTriggered(1900L, ScrollDirection.RIGHT, -12.0f)

        assertTrue(corrected)
        assertTrue(learner.profile.leftThresholdDeg > initialLeft)
        assertEquals(1, learner.profile.correctionCount)
    }

    @Test
    fun `heatmap snap adjustment learns user screen gaze bias`() {
        val learner = AdaptiveIntentLearner()

        val updated = learner.onHeatmapSnapAdjustment(
            rawGazeNormX = 0.42f,
            rawGazeNormY = 0.55f,
            snappedNormX = 0.52f,
            snappedNormY = 0.45f
        )

        assertTrue(updated)
        assertTrue(learner.profile.gazeBiasNormX > 0f)
        assertTrue(learner.profile.gazeBiasNormY < 0f)
        assertEquals(1, learner.profile.confirmedGesturesCount)
    }
}

package com.example

import com.example.vision.AdaptiveIntentLearner
import com.example.vision.EnvironmentMode
import com.example.vision.ManualCorrectionType
import com.example.vision.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveIntentLearnerTest {

    @Test
    fun `immediate reverse scroll raises threshold to prevent accidental misfires`() {
        val learner = AdaptiveIntentLearner()
        val initialUp = learner.profile.upThresholdDeg

        learner.onScrollTriggered(1000L, ScrollDirection.UP, 9.0f)
        val corrected = learner.onScrollTriggered(1800L, ScrollDirection.DOWN, -9.5f)

        assertTrue(corrected)
        assertTrue(learner.profile.upThresholdDeg > initialUp)
        assertEquals(1, learner.profile.correctionCount)
    }

    @Test
    fun `manual touch opposite scroll correction strongly penalizes direction and reduces velocity boost`() {
        val learner = AdaptiveIntentLearner()
        val initialDown = learner.profile.downThresholdDeg
        val initialVelocityBoost = learner.profile.velocitySensitivityBoost

        val corrected = learner.onManualCorrectionDetected(
            timestampMs = 2000L,
            type = ManualCorrectionType.OPPOSITE_MANUAL_SCROLL,
            direction = ScrollDirection.DOWN
        )

        assertTrue(corrected)
        assertTrue(learner.profile.downThresholdDeg >= initialDown + 1.4f)
        assertTrue(learner.profile.velocitySensitivityBoost < initialVelocityBoost)
        assertEquals(1, learner.profile.correctionCount)
        assertTrue(learner.profile.lastCorrectionSummary.isNotBlank())
    }

    @Test
    fun `manual scroll after near-miss captures missed user intent`() {
        val learner = AdaptiveIntentLearner()
        val initialUp = learner.profile.upThresholdDeg

        // User made a near-miss glance (not enough to trigger) and then scrolled manually
        learner.onNearMissGesture(1000L, ScrollDirection.UP, 6.2f)
        val learned = learner.onManualCorrectionDetected(
            timestampMs = 2200L,
            type = ManualCorrectionType.MISSED_INTENT_MANUAL_SCROLL,
            direction = ScrollDirection.UP
        )

        assertTrue(learned)
        assertTrue(learner.profile.upThresholdDeg < initialUp)
        assertEquals(1, learner.profile.correctionCount)
    }

    @Test
    fun `manual back after wink click raises wink hold guard`() {
        val learner = AdaptiveIntentLearner()
        val initialHold = learner.profile.winkHoldMs
        val initialClosed = learner.profile.winkClosedThreshold

        val corrected = learner.onManualCorrectionDetected(
            timestampMs = 3000L,
            type = ManualCorrectionType.BACK_OR_UNDO_AFTER_CLICK,
            direction = null
        )

        assertTrue(corrected)
        assertTrue(learner.profile.winkHoldMs > initialHold)
        assertTrue(learner.profile.winkClosedThreshold < initialClosed)
    }

    @Test
    fun `moving environment raises effective scroll threshold to reject shake`() {
        val learner = AdaptiveIntentLearner()
        val steady = learner.effectiveUpThresholdDeg(EnvironmentMode.PADRAO_ESTAVEL, 0.2f)
        val moving = learner.effectiveUpThresholdDeg(EnvironmentMode.EM_MOVIMENTO, 1.5f)

        assertTrue(moving > steady)
    }

    @Test
    fun `confirmed gentle upward gestures adapt upThreshold downward smoothly`() {
        val learner = AdaptiveIntentLearner()
        val initialUp = learner.profile.upThresholdDeg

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
    fun `heatmap snap adjustment learns user screen gaze bias and spatial grid`() {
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
        assertTrue(learner.spatialPriorAt(0.52f, 0.45f) > 0f)
        assertEquals(1, learner.profile.confirmedGesturesCount)
    }
}

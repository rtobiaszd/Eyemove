package com.example

import com.example.vision.GestureState
import com.example.vision.GestureStateMachine
import com.example.vision.OverlayStatus
import com.example.vision.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GestureStateMachineTest {

    @Test
    fun `single upward movement triggers scroll up immediately`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
        }

        assertNull(sm.evaluate(0L, 0f, 0.9f).triggeredScroll)
        assertNull(sm.evaluate(100L, 0.2f, 0.9f).triggeredScroll)

        val trigger = sm.evaluate(200L, 10.5f, 0.9f)
        assertEquals(GestureState.TRIGGERED, trigger.state)
        assertEquals(ScrollDirection.UP, trigger.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_UP_TRIGGERED, trigger.overlayStatus)
    }

    @Test
    fun `single downward movement triggers scroll down immediately`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
        }

        sm.evaluate(0L, 0f, 0.9f)
        val trigger = sm.evaluate(150L, -10.5f, 0.9f)
        assertEquals(GestureState.TRIGGERED, trigger.state)
        assertEquals(ScrollDirection.DOWN, trigger.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_DOWN_TRIGGERED, trigger.overlayStatus)
    }

    @Test
    fun `horizontal look left and right trigger LEFT and RIGHT scroll directions`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
            horizontalEnabled = true
        }

        sm.evaluate(0L, 0f, 0f, 0.9f)
        val leftTrigger = sm.evaluate(150L, 0f, 12.0f, 0.9f)
        assertEquals(GestureState.TRIGGERED, leftTrigger.state)
        assertEquals(ScrollDirection.LEFT, leftTrigger.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_LEFT_TRIGGERED, leftTrigger.overlayStatus)

        // Return to neutral after cooldown
        sm.evaluate(1150L, 0f, 0f, 0.9f)
        assertEquals(GestureState.IDLE, sm.state)

        val rightTrigger = sm.evaluate(1300L, 0f, -12.0f, 0.9f)
        assertEquals(GestureState.TRIGGERED, rightTrigger.state)
        assertEquals(ScrollDirection.RIGHT, rightTrigger.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_RIGHT_TRIGGERED, rightTrigger.overlayStatus)
    }

    @Test
    fun `disabling horizontal scroll ignores yaw excursions`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
            horizontalEnabled = false
        }

        sm.evaluate(0L, 0f, 0f, 0.9f)
        val result = sm.evaluate(150L, 0f, 18.0f, 0.9f)
        assertNull(result.triggeredScroll)
        assertEquals(GestureState.IDLE, result.state)
    }

    @Test
    fun `cooldown and neutral return prevent duplicate firing while holding tilt`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
        }

        sm.evaluate(0L, 0f, 0.9f)
        val first = sm.evaluate(100L, 11f, 0.9f)
        assertEquals(ScrollDirection.UP, first.triggeredScroll)

        // Still tilted during cooldown -> no second trigger
        assertNull(sm.evaluate(400L, 11f, 0.9f).triggeredScroll)

        // Return to neutral after cooldown -> re-arms IDLE
        sm.evaluate(1100L, 0.5f, 0.9f)
        assertEquals(GestureState.IDLE, sm.state)

        // Next single gesture triggers cleanly
        val second = sm.evaluate(1250L, -11f, 0.9f)
        assertEquals(ScrollDirection.DOWN, second.triggeredScroll)
    }

    @Test
    fun `rolling baseline adapts to lying down posture over 2 seconds`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            cooldownMs = 900L
        }

        sm.evaluate(0L, 0f, 0.9f)
        var t = 1000L
        while (t <= 4200L) {
            sm.evaluate(t, 20f, 0.9f)
            t += 200L
        }

        // Single gesture up relative to +20 deg baseline
        val trigger = sm.evaluate(4400L, 30f, 0.9f)
        assertEquals(ScrollDirection.UP, trigger.triggeredScroll)
    }

    @Test
    fun `fast intentional velocity flick triggers near threshold while slow drift does not`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 10.0f
            cooldownMs = 900L
            velocitySensitivityBoost = 1.15f
        }

        // Slow drift to 7.8 deg over 250ms (~31 deg/s, below gate) -> no trigger
        sm.evaluate(0L, 0f, 0.9f)
        sm.evaluate(150L, 3.8f, 0.9f)
        val slow = sm.evaluate(400L, 7.8f, 0.9f)
        assertNull(slow.triggeredScroll)

        // Reset and simulate fast intentional flick from 0 -> 8.0 deg in 60ms (~133 deg/s)
        sm.reset()
        sm.evaluate(0L, 0f, 0.9f)
        val fast = sm.evaluate(60L, 8.0f, 0.9f)
        assertEquals(ScrollDirection.UP, fast.triggeredScroll)
    }

    @Test
    fun `camera signal extractor measures ambient luminance and scene motion energy`() {
        val extractor = com.example.vision.CameraSignalExtractor()
        val darkStill = FloatArray(108) { 0.15f }
        val brightMoving = FloatArray(108) { idx -> if (idx % 2 == 0) 0.90f else 0.50f }

        val first = extractor.evaluateGrid(darkStill)
        val second = extractor.evaluateGrid(brightMoving)

        assert(first.ambientLuma < 0.55f)
        assert(second.ambientLuma > first.ambientLuma)
        assert(second.sceneMotionEnergy > 0.10f)
        assert(second.centerContrast > 0.25f)
    }
}

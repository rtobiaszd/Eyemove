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
    fun `double upward movement within 900ms triggers scroll up`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            doubleGestureWindowMs = 900L
            cooldownMs = 1000L
        }

        // Neutral baseline frames
        assertNull(sm.evaluate(0L, 0f, 0.9f).triggeredScroll)
        assertNull(sm.evaluate(100L, 0.2f, 0.9f).triggeredScroll)

        // First pulse up
        val p1 = sm.evaluate(200L, 10.5f, 0.9f)
        assertEquals(GestureState.FIRST_PULSE_UP, p1.state)
        assertNull(p1.triggeredScroll)

        // Return to neutral -> waiting for 2nd pulse
        val wait = sm.evaluate(400L, 1.0f, 0.9f)
        assertEquals(GestureState.WAIT_SECOND_UP, wait.state)
        assertEquals(OverlayStatus.WAITING_SECOND_UP, wait.overlayStatus)
        assertNull(wait.triggeredScroll)

        // Second pulse up within 900ms (200ms -> 650ms = 450ms)
        val p2 = sm.evaluate(650L, 11.0f, 0.9f)
        assertEquals(GestureState.TRIGGER_SCROLL_UP, p2.state)
        assertEquals(ScrollDirection.UP, p2.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_UP_TRIGGERED, p2.overlayStatus)
    }

    @Test
    fun `double downward movement within 900ms triggers scroll down`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            doubleGestureWindowMs = 900L
            cooldownMs = 1000L
        }

        sm.evaluate(0L, 0f, 0.9f)
        val p1 = sm.evaluate(150L, -11.0f, 0.9f)
        assertEquals(GestureState.FIRST_PULSE_DOWN, p1.state)

        val wait = sm.evaluate(350L, -1.0f, 0.9f)
        assertEquals(GestureState.WAIT_SECOND_DOWN, wait.state)
        assertEquals(OverlayStatus.WAITING_SECOND_DOWN, wait.overlayStatus)

        val p2 = sm.evaluate(550L, -10.5f, 0.9f)
        assertEquals(ScrollDirection.DOWN, p2.triggeredScroll)
        assertEquals(OverlayStatus.SCROLL_DOWN_TRIGGERED, p2.overlayStatus)
    }

    @Test
    fun `single nod or expired window does not trigger scroll`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            doubleGestureWindowMs = 900L
        }

        sm.evaluate(0L, 0f, 0.9f)
        sm.evaluate(100L, 11f, 0.9f)
        sm.evaluate(250L, 0f, 0.9f)

        // Second pulse arrives at 1100ms (elapsed 1000ms > 900ms) -> resets to IDLE, no trigger
        val expired = sm.evaluate(1100L, 11f, 0.9f)
        assertNull(expired.triggeredScroll)
    }

    @Test
    fun `cooldown of 1000ms blocks consecutive triggers`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            doubleGestureWindowMs = 900L
            cooldownMs = 1000L
        }

        sm.evaluate(0L, 0f, 0.9f)
        sm.evaluate(100L, 11f, 0.9f)
        sm.evaluate(250L, 0f, 0.9f)
        val firstTrigger = sm.evaluate(400L, 11f, 0.9f)
        assertEquals(ScrollDirection.UP, firstTrigger.triggeredScroll)

        // Immediate attempt during cooldown (400ms + 500ms < 1400ms)
        assertNull(sm.evaluate(500L, 0f, 0.9f).triggeredScroll)
        val blocked = sm.evaluate(700L, 12f, 0.9f)
        assertEquals(GestureState.IDLE, blocked.state)
        assertNull(blocked.triggeredScroll)

        // After 1000ms cooldown (t >= 1450ms) -> works again
        sm.evaluate(1450L, 0f, 0.9f)
        sm.evaluate(1550L, 11f, 0.9f)
        sm.evaluate(1700L, 0f, 0.9f)
        val secondTrigger = sm.evaluate(1850L, 11f, 0.9f)
        assertEquals(ScrollDirection.UP, secondTrigger.triggeredScroll)
    }

    @Test
    fun `rolling baseline adapts to lying down posture over 2 seconds`() {
        val sm = GestureStateMachine().apply {
            angleThresholdDeg = 8.5f
            doubleGestureWindowMs = 900L
            cooldownMs = 1000L
        }

        // User was sitting at 0 deg, then lies back resting steadily at +20 deg for > 2s
        sm.evaluate(0L, 0f, 0.9f)
        var t = 1000L
        while (t <= 4200L) {
            sm.evaluate(t, 20f, 0.9f)
            t += 200L
        }

        // Now double nod up relative to the new +20 deg baseline (+20 -> +30 -> +20 -> +30)
        val p1 = sm.evaluate(4400L, 30f, 0.9f)
        assertEquals(GestureState.FIRST_PULSE_UP, p1.state)

        val wait = sm.evaluate(4600L, 21f, 0.9f)
        assertEquals(GestureState.WAIT_SECOND_UP, wait.state)

        val p2 = sm.evaluate(4800L, 31f, 0.9f)
        assertEquals(ScrollDirection.UP, p2.triggeredScroll)
    }
}

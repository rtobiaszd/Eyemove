package com.example

import android.graphics.Rect
import com.example.service.AccessibilityCandidate
import com.example.service.AccessibilityTargetMatcher
import com.example.vision.WinkAction
import com.example.vision.WinkDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WinkAndTargetTest {

    @Test
    fun `right eye wink triggers RIGHT_LIKE_OR_CLOSE after hold`() {
        val detector = WinkDetector()

        assertNull(detector.evaluate(0L, 0.90f, 0.90f))
        assertNull(detector.evaluate(100L, 0.88f, 0.12f))
        assertEquals(WinkAction.RIGHT_LIKE_OR_CLOSE, detector.evaluate(250L, 0.86f, 0.10f))
        assertNull(detector.evaluate(350L, 0.86f, 0.10f))
    }

    @Test
    fun `left eye wink triggers LEFT_CLICK_OR_CLOSE after hold`() {
        val detector = WinkDetector()

        assertNull(detector.evaluate(0L, 0.90f, 0.90f))
        assertNull(detector.evaluate(100L, 0.10f, 0.88f))
        assertEquals(WinkAction.LEFT_CLICK_OR_CLOSE, detector.evaluate(250L, 0.12f, 0.85f))
    }

    @Test
    fun `simultaneous two-eye blink does not trigger any wink action`() {
        val detector = WinkDetector()

        assertNull(detector.evaluate(0L, 0.90f, 0.90f))
        assertNull(detector.evaluate(100L, 0.10f, 0.12f))
        assertNull(detector.evaluate(260L, 0.10f, 0.10f))
    }

    @Test
    fun `swapEyes flips left and right wink outputs`() {
        val detector = WinkDetector().apply { swapEyes = true }

        assertNull(detector.evaluate(0L, 0.90f, 0.90f))
        assertNull(detector.evaluate(100L, 0.10f, 0.90f))
        assertEquals(WinkAction.RIGHT_LIKE_OR_CLOSE, detector.evaluate(260L, 0.10f, 0.90f))
    }

    @Test
    fun `matcher prioritizes Skip Ad for both right and left winks`() {
        val likeNode = AccessibilityCandidate(
            text = "",
            contentDescription = "Curtir",
            viewId = "com.google.android.youtube:id/like_button",
            packageName = "com.google.android.youtube",
            bounds = Rect(920, 900, 1040, 1020),
            isClickable = true,
            isEditable = false
        )
        val skipAdNode = AccessibilityCandidate(
            text = "Pular anúncio",
            contentDescription = "Pular anúncio",
            viewId = "com.google.android.youtube:id/skip_ad_button",
            packageName = "com.google.android.youtube",
            bounds = Rect(780, 1420, 1040, 1520),
            isClickable = true,
            isEditable = false
        )
        val shareNode = AccessibilityCandidate(
            text = "",
            contentDescription = "Compartilhar",
            viewId = "com.google.android.youtube:id/share_button",
            packageName = "com.google.android.youtube",
            bounds = Rect(920, 1180, 1040, 1300),
            isClickable = true,
            isEditable = false
        )

        val rightTarget = AccessibilityTargetMatcher.findBestTarget(
            action = WinkAction.RIGHT_LIKE_OR_CLOSE,
            candidates = listOf(likeNode, skipAdNode, shareNode),
            screenWidth = 1080,
            screenHeight = 2400
        )
        val leftTarget = AccessibilityTargetMatcher.findBestTarget(
            action = WinkAction.LEFT_CLICK_OR_CLOSE,
            candidates = listOf(likeNode, skipAdNode, shareNode),
            screenWidth = 1080,
            screenHeight = 2400
        )

        assertEquals(skipAdNode, rightTarget)
        assertEquals(skipAdNode, leftTarget)
    }

    @Test
    fun `left wink no longer triggers Share and uses gaze cursor instead of Like`() {
        val likeNode = AccessibilityCandidate(
            text = "",
            contentDescription = "Amei",
            viewId = "com.instagram.android:id/like_button",
            packageName = "com.instagram.android",
            bounds = Rect(920, 1100, 1040, 1220),
            isClickable = true,
            isEditable = false
        )
        val sendNode = AccessibilityCandidate(
            text = "",
            contentDescription = "Enviar para",
            viewId = "com.instagram.android:id/direct_share_button",
            packageName = "com.instagram.android",
            bounds = Rect(920, 1400, 1040, 1520),
            isClickable = true,
            isEditable = false
        )

        val rightTarget = AccessibilityTargetMatcher.findBestTarget(
            action = WinkAction.RIGHT_LIKE_OR_CLOSE,
            candidates = listOf(likeNode, sendNode),
            screenWidth = 1080,
            screenHeight = 2400
        )
        // Gaze at center (540, 1200) is far from sendNode (980, 1460) and likeNode (980, 1160)
        val leftResolution = AccessibilityTargetMatcher.resolveTarget(
            action = WinkAction.LEFT_CLICK_OR_CLOSE,
            candidates = listOf(likeNode, sendNode),
            screenWidth = 1080,
            screenHeight = 2400,
            gazeNormX = 0.50f,
            gazeNormY = 0.50f,
            heatmapSnapRadiusPx = 220f
        )

        assertEquals(likeNode, rightTarget)
        assertNull(leftResolution.candidate)
        assertFalse(leftResolution.isHeatmapSnap)
    }

    @Test
    fun `matcher snaps to nearest clickable UI control near gaze heatmap cursor in normal apps`() {
        val topButton = AccessibilityCandidate(
            text = "Configurações",
            contentDescription = "Configurações",
            viewId = "com.android.settings:id/settings_btn",
            packageName = "com.android.settings",
            bounds = Rect(100, 200, 300, 320),
            isClickable = true,
            isEditable = false
        )
        val nearbyItem = AccessibilityCandidate(
            text = "Abrir artigo",
            contentDescription = "Abrir artigo",
            viewId = "com.android.chrome:id/article_card",
            packageName = "com.android.chrome",
            bounds = Rect(420, 1140, 680, 1280),
            isClickable = true,
            isEditable = false
        )

        val resolution = AccessibilityTargetMatcher.resolveTarget(
            action = WinkAction.LEFT_CLICK_OR_CLOSE,
            candidates = listOf(topButton, nearbyItem),
            screenWidth = 1080,
            screenHeight = 2400,
            gazeNormX = 0.50f,
            gazeNormY = 0.50f,
            heatmapSnapRadiusPx = 260f
        )

        assertEquals(nearbyItem, resolution.candidate)
        assertTrue(resolution.isHeatmapSnap)
    }
}

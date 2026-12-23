package com.example.vision

import com.example.data.GazeSettings
import kotlin.math.abs

data class AdaptiveProfile(
    val upThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG,
    val downThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG,
    val restingJitterDeg: Float = 0.8f,
    val leftOpenBaseline: Float = 0.88f,
    val rightOpenBaseline: Float = 0.88f,
    val winkClosedThreshold: Float = 0.30f,
    val winkHoldMs: Long = 130L,
    val confirmedGesturesCount: Int = 0,
    val correctionCount: Int = 0
) {
    val totalSamples: Int
        get() = confirmedGesturesCount + correctionCount

    val learningConfidence: Float
        get() = (totalSamples / 20f).coerceIn(0f, 1f)
}

/**
 * 100% on-device adaptive intent learner.
 *
 * Continuously refines head-pitch thresholds (up/down independently), noise floor,
 * and unilateral wink thresholds based on the user's real biomechanical patterns,
 * near-miss gestures, and immediate reverse-scroll corrections.
 */
class AdaptiveIntentLearner(
    initialProfile: AdaptiveProfile = AdaptiveProfile()
) {
    var enabled: Boolean = true
    var baseSensitivityDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG

    var profile: AdaptiveProfile = initialProfile
        private set

    private var lastScrollTimeMs: Long = -10_000L
    private var lastScrollDirection: ScrollDirection? = null
    private var pendingConfirmation: PendingScroll? = null
    private var lastNearMissTimeMs: Long = -10_000L
    private var prevRestingPitch: Float? = null

    private data class PendingScroll(
        val timestampMs: Long,
        val direction: ScrollDirection,
        val peakDeltaDeg: Float
    )

    fun loadProfile(newProfile: AdaptiveProfile) {
        profile = newProfile
    }

    fun resetProfile(baseAngleDeg: Float = baseSensitivityDeg): AdaptiveProfile {
        lastScrollTimeMs = -10_000L
        lastScrollDirection = null
        pendingConfirmation = null
        lastNearMissTimeMs = -10_000L
        prevRestingPitch = null
        profile = AdaptiveProfile(
            upThresholdDeg = baseAngleDeg,
            downThresholdDeg = baseAngleDeg
        )
        return profile
    }

    fun effectiveUpThresholdDeg(): Float {
        if (!enabled) return baseSensitivityDeg
        val noiseFloor = (profile.restingJitterDeg * 2.3f).coerceIn(3.5f, 12.0f)
        // Blend user slider preference (40%) with learned biomechanical threshold (60%)
        val blended = baseSensitivityDeg * 0.40f + profile.upThresholdDeg * 0.60f
        return maxOf(blended, noiseFloor).coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
    }

    fun effectiveDownThresholdDeg(): Float {
        if (!enabled) return baseSensitivityDeg
        val noiseFloor = (profile.restingJitterDeg * 2.3f).coerceIn(3.5f, 12.0f)
        val blended = baseSensitivityDeg * 0.40f + profile.downThresholdDeg * 0.60f
        return maxOf(blended, noiseFloor).coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
    }

    fun effectiveLeftOpenThreshold(): Float {
        if (!enabled) return 0.58f
        return (profile.leftOpenBaseline * 0.70f).coerceIn(0.42f, 0.65f)
    }

    fun effectiveRightOpenThreshold(): Float {
        if (!enabled) return 0.58f
        return (profile.rightOpenBaseline * 0.70f).coerceIn(0.42f, 0.65f)
    }

    fun effectiveWinkClosedThreshold(): Float {
        return if (enabled) profile.winkClosedThreshold.coerceIn(0.20f, 0.42f) else 0.30f
    }

    fun effectiveWinkHoldMs(): Long {
        return if (enabled) profile.winkHoldMs.coerceIn(95L, 210L) else 130L
    }

    /**
     * Observes calm resting frames to calibrate environmental jitter and natural open-eye baselines.
     */
    fun observeRestingFrame(
        timestampMs: Long,
        deltaPitchDeg: Float,
        leftEyeOpenProb: Float?,
        rightEyeOpenProb: Float?
    ): Boolean {
        if (!enabled) return false

        // Confirm any unreversed scroll once 2.4s have passed without immediate reversal
        var profileChanged = checkPendingConfirmation(timestampMs)

        // Update resting pitch jitter via slow EMA
        val prev = prevRestingPitch
        if (prev != null && abs(deltaPitchDeg) < baseSensitivityDeg * 0.65f) {
            val instantJitter = abs(deltaPitchDeg - prev).coerceIn(0f, 6f)
            val newJitter = profile.restingJitterDeg * 0.94f + instantJitter * 0.06f
            if (abs(newJitter - profile.restingJitterDeg) > 0.05f) {
                profile = profile.copy(restingJitterDeg = newJitter)
                profileChanged = true
            }
        }
        prevRestingPitch = deltaPitchDeg

        // Update calm open-eye baselines when both eyes are clearly open
        if (leftEyeOpenProb != null && rightEyeOpenProb != null &&
            leftEyeOpenProb > 0.50f && rightEyeOpenProb > 0.50f &&
            abs(leftEyeOpenProb - rightEyeOpenProb) < 0.28f
        ) {
            val newLeft = (profile.leftOpenBaseline * 0.96f + leftEyeOpenProb * 0.04f)
                .coerceIn(0.62f, 0.98f)
            val newRight = (profile.rightOpenBaseline * 0.96f + rightEyeOpenProb * 0.04f)
                .coerceIn(0.62f, 0.98f)
            profile = profile.copy(
                leftOpenBaseline = newLeft,
                rightOpenBaseline = newRight
            )
        }

        return profileChanged
    }

    /**
     * Records a triggered scroll. If it immediately reverses the previous scroll within 2.2s,
     * treats the previous scroll as an accidental false-positive and raises that direction's threshold.
     */
    fun onScrollTriggered(
        timestampMs: Long,
        direction: ScrollDirection,
        peakDeltaDeg: Float
    ): Boolean {
        if (!enabled) return false

        val prevDir = lastScrollDirection
        val elapsedSinceLast = timestampMs - lastScrollTimeMs

        if (prevDir != null && prevDir != direction && elapsedSinceLast in 1L..2200L) {
            // Immediate reverse correction detected: previous scroll was likely unintended
            pendingConfirmation = null
            val correctedUp = if (prevDir == ScrollDirection.UP) {
                (profile.upThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG)
            } else {
                profile.upThresholdDeg
            }
            val correctedDown = if (prevDir == ScrollDirection.DOWN) {
                (profile.downThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG)
            } else {
                profile.downThresholdDeg
            }
            profile = profile.copy(
                upThresholdDeg = correctedUp,
                downThresholdDeg = correctedDown,
                correctionCount = profile.correctionCount + 1
            )
            lastScrollDirection = null
            lastScrollTimeMs = timestampMs
            return true
        }

        lastScrollDirection = direction
        lastScrollTimeMs = timestampMs
        pendingConfirmation = PendingScroll(timestampMs, direction, abs(peakDeltaDeg))
        return false
    }

    /**
     * Called when the user makes a deliberate un-triggered head movement that reaches 68%-98%
     * of the threshold and returns to neutral, signaling they expected a scroll to fire.
     */
    fun onNearMissGesture(
        timestampMs: Long,
        direction: ScrollDirection,
        peakAbsDeltaDeg: Float
    ): Boolean {
        if (!enabled) return false
        if (timestampMs - lastNearMissTimeMs < 1500L) return false
        lastNearMissTimeMs = timestampMs

        val currentThreshold = if (direction == ScrollDirection.UP) {
            profile.upThresholdDeg
        } else {
            profile.downThresholdDeg
        }

        if (peakAbsDeltaDeg >= currentThreshold * 0.68f && peakAbsDeltaDeg < currentThreshold) {
            val nudged = (currentThreshold - 0.45f)
                .coerceAtLeast(GazeSettings.MIN_ANGLE_DEG)
            profile = if (direction == ScrollDirection.UP) {
                profile.copy(upThresholdDeg = nudged)
            } else {
                profile.copy(downThresholdDeg = nudged)
            }
            return true
        }
        return false
    }

    fun onWinkConfirmed(
        closedEyeProb: Float,
        holdDurationMs: Long
    ): Boolean {
        if (!enabled) return false

        // Adapt closed threshold comfortably slightly above the user's typical closed eye prob
        val targetClosed = (closedEyeProb + 0.14f).coerceIn(0.22f, 0.40f)
        val newClosed = (profile.winkClosedThreshold * 0.82f + targetClosed * 0.18f)
            .coerceIn(0.22f, 0.40f)

        val targetHold = (holdDurationMs * 0.85f).toLong().coerceIn(95L, 200L)
        val newHold = ((profile.winkHoldMs * 0.82f) + (targetHold * 0.18f)).toLong()
            .coerceIn(95L, 200L)

        profile = profile.copy(
            winkClosedThreshold = newClosed,
            winkHoldMs = newHold,
            confirmedGesturesCount = profile.confirmedGesturesCount + 1
        )
        return true
    }

    fun flushPendingConfirmation(timestampMs: Long): Boolean {
        if (!enabled) return false
        return checkPendingConfirmation(timestampMs)
    }

    private fun checkPendingConfirmation(timestampMs: Long): Boolean {
        val pending = pendingConfirmation ?: return false
        if (timestampMs - pending.timestampMs < 2400L) return false

        pendingConfirmation = null
        // Target threshold ~72% of user's comfortable peak amplitude
        val targetThreshold = (pending.peakDeltaDeg * 0.72f)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)

        profile = when (pending.direction) {
            ScrollDirection.UP -> {
                val updated = (profile.upThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
                profile.copy(
                    upThresholdDeg = updated,
                    confirmedGesturesCount = profile.confirmedGesturesCount + 1
                )
            }
            ScrollDirection.DOWN -> {
                val updated = (profile.downThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
                profile.copy(
                    downThresholdDeg = updated,
                    confirmedGesturesCount = profile.confirmedGesturesCount + 1
                )
            }
        }
        return true
    }
}

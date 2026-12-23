package com.example.vision

import com.example.data.GazeSettings
import kotlin.math.abs

data class AdaptiveProfile(
    val upThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG,
    val downThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG,
    val leftThresholdDeg: Float = GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG,
    val rightThresholdDeg: Float = GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG,
    val restingJitterDeg: Float = 0.8f,
    val leftOpenBaseline: Float = 0.88f,
    val rightOpenBaseline: Float = 0.88f,
    val winkClosedThreshold: Float = 0.30f,
    val winkHoldMs: Long = 130L,
    val gazeBiasNormX: Float = 0f,
    val gazeBiasNormY: Float = 0f,
    val confirmedGesturesCount: Int = 0,
    val correctionCount: Int = 0
) {
    val totalSamples: Int
        get() = confirmedGesturesCount + correctionCount
}

/**
 * 100% on-device adaptive intent learner.
 *
 * Continuously refines 4-way head/gaze thresholds (up/down/left/right independently),
 * environmental jitter floor, unilateral wink thresholds, and screen gaze-aim bias
 * based on the user's real biomechanical patterns and corrections.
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
        val horizBase = (baseAngleDeg + 2.5f).coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
        profile = AdaptiveProfile(
            upThresholdDeg = baseAngleDeg,
            downThresholdDeg = baseAngleDeg,
            leftThresholdDeg = horizBase,
            rightThresholdDeg = horizBase
        )
        return profile
    }

    fun effectiveUpThresholdDeg(): Float = blendWithNoiseFloor(profile.upThresholdDeg, baseSensitivityDeg)

    fun effectiveDownThresholdDeg(): Float = blendWithNoiseFloor(profile.downThresholdDeg, baseSensitivityDeg)

    fun effectiveLeftThresholdDeg(): Float = blendWithNoiseFloor(
        profile.leftThresholdDeg,
        (baseSensitivityDeg + 2.5f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG)
    )

    fun effectiveRightThresholdDeg(): Float = blendWithNoiseFloor(
        profile.rightThresholdDeg,
        (baseSensitivityDeg + 2.5f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG)
    )

    private fun blendWithNoiseFloor(learnedDeg: Float, sliderBaseDeg: Float): Float {
        if (!enabled) return sliderBaseDeg
        val noiseFloor = (profile.restingJitterDeg * 2.3f).coerceIn(3.5f, 12.0f)
        val blended = sliderBaseDeg * 0.40f + learnedDeg * 0.60f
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

    fun observeRestingFrame(
        timestampMs: Long,
        deltaPitchDeg: Float,
        leftEyeOpenProb: Float?,
        rightEyeOpenProb: Float?
    ): Boolean {
        if (!enabled) return false

        var profileChanged = checkPendingConfirmation(timestampMs)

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

    fun onScrollTriggered(
        timestampMs: Long,
        direction: ScrollDirection,
        peakDeltaDeg: Float
    ): Boolean {
        if (!enabled) return false

        val prevDir = lastScrollDirection
        val elapsedSinceLast = timestampMs - lastScrollTimeMs

        if (prevDir != null && prevDir.opposite() == direction && elapsedSinceLast in 1L..2200L) {
            pendingConfirmation = null
            profile = when (prevDir) {
                ScrollDirection.UP -> profile.copy(
                    upThresholdDeg = (profile.upThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
                    correctionCount = profile.correctionCount + 1
                )
                ScrollDirection.DOWN -> profile.copy(
                    downThresholdDeg = (profile.downThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
                    correctionCount = profile.correctionCount + 1
                )
                ScrollDirection.LEFT -> profile.copy(
                    leftThresholdDeg = (profile.leftThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
                    correctionCount = profile.correctionCount + 1
                )
                ScrollDirection.RIGHT -> profile.copy(
                    rightThresholdDeg = (profile.rightThresholdDeg + 0.9f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
                    correctionCount = profile.correctionCount + 1
                )
            }
            lastScrollDirection = null
            lastScrollTimeMs = timestampMs
            return true
        }

        lastScrollDirection = direction
        lastScrollTimeMs = timestampMs
        pendingConfirmation = PendingScroll(timestampMs, direction, abs(peakDeltaDeg))
        return false
    }

    fun onNearMissGesture(
        timestampMs: Long,
        direction: ScrollDirection,
        peakAbsDeltaDeg: Float
    ): Boolean {
        if (!enabled) return false
        if (timestampMs - lastNearMissTimeMs < 1500L) return false
        lastNearMissTimeMs = timestampMs

        val currentThreshold = when (direction) {
            ScrollDirection.UP -> profile.upThresholdDeg
            ScrollDirection.DOWN -> profile.downThresholdDeg
            ScrollDirection.LEFT -> profile.leftThresholdDeg
            ScrollDirection.RIGHT -> profile.rightThresholdDeg
        }

        if (peakAbsDeltaDeg >= currentThreshold * 0.68f && peakAbsDeltaDeg < currentThreshold) {
            val nudged = (currentThreshold - 0.45f).coerceAtLeast(GazeSettings.MIN_ANGLE_DEG)
            profile = when (direction) {
                ScrollDirection.UP -> profile.copy(upThresholdDeg = nudged)
                ScrollDirection.DOWN -> profile.copy(downThresholdDeg = nudged)
                ScrollDirection.LEFT -> profile.copy(leftThresholdDeg = nudged)
                ScrollDirection.RIGHT -> profile.copy(rightThresholdDeg = nudged)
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

    /**
     * Learns subtle gaze-to-UI target alignment bias whenever a wink click snaps to a nearby
     * accessible UI control on the touchscreen.
     */
    fun onHeatmapSnapAdjustment(
        rawGazeNormX: Float,
        rawGazeNormY: Float,
        snappedNormX: Float,
        snappedNormY: Float
    ): Boolean {
        if (!enabled) return false
        val errX = (snappedNormX - rawGazeNormX).coerceIn(-0.18f, 0.18f)
        val errY = (snappedNormY - rawGazeNormY).coerceIn(-0.18f, 0.18f)
        val newBiasX = (profile.gazeBiasNormX + errX * 0.22f).coerceIn(-0.18f, 0.18f)
        val newBiasY = (profile.gazeBiasNormY + errY * 0.22f).coerceIn(-0.18f, 0.18f)
        profile = profile.copy(
            gazeBiasNormX = newBiasX,
            gazeBiasNormY = newBiasY,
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
        val targetThreshold = (pending.peakDeltaDeg * 0.72f)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)

        profile = when (pending.direction) {
            ScrollDirection.UP -> profile.copy(
                upThresholdDeg = (profile.upThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
                confirmedGesturesCount = profile.confirmedGesturesCount + 1
            )
            ScrollDirection.DOWN -> profile.copy(
                downThresholdDeg = (profile.downThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
                confirmedGesturesCount = profile.confirmedGesturesCount + 1
            )
            ScrollDirection.LEFT -> profile.copy(
                leftThresholdDeg = (profile.leftThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
                confirmedGesturesCount = profile.confirmedGesturesCount + 1
            )
            ScrollDirection.RIGHT -> profile.copy(
                rightThresholdDeg = (profile.rightThresholdDeg * 0.82f + targetThreshold * 0.18f)
                    .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
                confirmedGesturesCount = profile.confirmedGesturesCount + 1
            )
        }
        return true
    }
}

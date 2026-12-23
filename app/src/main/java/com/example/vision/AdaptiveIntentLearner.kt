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
    val eyeGainX: Float = 1.0f,
    val eyeGainY: Float = 1.0f,
    val eyeOffsetX: Float = 0f,
    val eyeOffsetY: Float = 0f,
    val isEyeMouseCalibrated: Boolean = false,
    val velocitySensitivityBoost: Float = 1.0f,
    val spatialPriorGrid: List<Float> = List(SPATIAL_GRID_CELLS) { 0f },
    val lastCorrectionSummary: String = "",
    val confirmedGesturesCount: Int = 0,
    val correctionCount: Int = 0
) {
    val totalSamples: Int
        get() = confirmedGesturesCount + correctionCount

    companion object {
        const val SPATIAL_COLS = 3
        const val SPATIAL_ROWS = 4
        const val SPATIAL_GRID_CELLS = SPATIAL_COLS * SPATIAL_ROWS
    }
}

/**
 * 100% on-device adaptive intent learner with correction-first priority.
 *
 * Weights explicit user corrections (reverse gaze swipes, manual touch counter-scrolls,
 * back/undo taps after clicks, and missed-intent manual scrolls) much more strongly than
 * routine passive confirmations, while fusing local camera, sensor, and Wi-Fi stability signals.
 */
class AdaptiveIntentLearner(
    initialProfile: AdaptiveProfile = AdaptiveProfile()
) {
    var enabled: Boolean = true
    var baseSensitivityDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG

    var profile: AdaptiveProfile = sanitizeProfile(initialProfile)
        private set

    private var lastScrollTimeMs: Long = -10_000L
    private var lastScrollDirection: ScrollDirection? = null
    private var pendingConfirmation: PendingScroll? = null
    private var lastNearMissTimeMs: Long = -10_000L
    private var lastNearMissDir: ScrollDirection? = null
    private var prevRestingPitch: Float? = null

    private data class PendingScroll(
        val timestampMs: Long,
        val direction: ScrollDirection,
        val peakDeltaDeg: Float
    )

    fun loadProfile(newProfile: AdaptiveProfile) {
        profile = sanitizeProfile(newProfile)
    }

    fun applyEyeCalibration(matrix: EyeCalibrationMatrix): AdaptiveProfile {
        profile = profile.copy(
            eyeGainX = matrix.gainX.coerceIn(0.55f, 4.20f),
            eyeGainY = matrix.gainY.coerceIn(0.55f, 4.20f),
            eyeOffsetX = matrix.offsetX.coerceIn(-0.28f, 0.28f),
            eyeOffsetY = matrix.offsetY.coerceIn(-0.28f, 0.28f),
            isEyeMouseCalibrated = matrix.isCalibrated,
            lastCorrectionSummary = "Mouse ocular calibrado (5 pontos)"
        )
        return profile
    }

    fun resetProfile(baseAngleDeg: Float = baseSensitivityDeg): AdaptiveProfile {
        lastScrollTimeMs = -10_000L
        lastScrollDirection = null
        pendingConfirmation = null
        lastNearMissTimeMs = -10_000L
        lastNearMissDir = null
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

    fun effectiveUpThresholdDeg(
        envMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL,
        motionJitter: Float = 0f
    ): Float = blendWithContext(profile.upThresholdDeg, baseSensitivityDeg, envMode, motionJitter)

    fun effectiveDownThresholdDeg(
        envMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL,
        motionJitter: Float = 0f
    ): Float = blendWithContext(profile.downThresholdDeg, baseSensitivityDeg, envMode, motionJitter)

    fun effectiveLeftThresholdDeg(
        envMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL,
        motionJitter: Float = 0f
    ): Float = blendWithContext(
        profile.leftThresholdDeg,
        (baseSensitivityDeg + 2.5f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
        envMode,
        motionJitter
    )

    fun effectiveRightThresholdDeg(
        envMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL,
        motionJitter: Float = 0f
    ): Float = blendWithContext(
        profile.rightThresholdDeg,
        (baseSensitivityDeg + 2.5f).coerceAtMost(GazeSettings.MAX_ANGLE_DEG),
        envMode,
        motionJitter
    )

    private fun blendWithContext(
        learnedDeg: Float,
        sliderBaseDeg: Float,
        envMode: EnvironmentMode,
        motionJitter: Float
    ): Float {
        if (!enabled) return sliderBaseDeg
        val noiseFloor = (profile.restingJitterDeg * 2.3f).coerceIn(3.5f, 12.5f)
        val envMargin = when (envMode) {
            EnvironmentMode.EM_MOVIMENTO -> (1.1f + motionJitter * 0.9f).coerceAtMost(3.2f)
            EnvironmentMode.ESTACIONARIO_LEITURA -> 0.45f
            else -> 0f
        }
        // Corrections shift personal profile more strongly -> 68% learned / 32% base slider
        val blended = sliderBaseDeg * 0.32f + learnedDeg * 0.68f + envMargin
        return maxOf(blended, noiseFloor + envMargin)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
    }

    fun effectiveLeftOpenThreshold(): Float {
        if (!enabled) return 0.58f
        return (profile.leftOpenBaseline * 0.70f).coerceIn(0.42f, 0.65f)
    }

    fun effectiveRightOpenThreshold(): Float {
        if (!enabled) return 0.58f
        return (profile.rightOpenBaseline * 0.70f).coerceIn(0.42f, 0.65f)
    }

    fun effectiveWinkClosedThreshold(ambientLuma: Float = 0.55f): Float {
        if (!enabled) return 0.30f
        // In dim lighting, eye-open probability drops slightly; relax closed gate gently
        val lowLightAdjust = if (ambientLuma < 0.25f) 0.03f else 0f
        return (profile.winkClosedThreshold + lowLightAdjust).coerceIn(0.20f, 0.44f)
    }

    fun effectiveWinkHoldMs(
        ambientLuma: Float = 0.55f,
        envMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL
    ): Long {
        if (!enabled) return 130L
        val extraMs = when {
            envMode == EnvironmentMode.EM_MOVIMENTO -> 20L
            ambientLuma < 0.25f -> 15L
            else -> 0L
        }
        return (profile.winkHoldMs + extraMs).coerceIn(95L, 230L)
    }

    fun effectiveVelocityBoost(): Float = if (enabled) profile.velocitySensitivityBoost else 1.0f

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

        // Reverse gaze scroll within 2.5s = high-priority user correction!
        if (prevDir != null && prevDir.opposite() == direction && elapsedSinceLast in 1L..2500L) {
            pendingConfirmation = null
            profile = applyThresholdPenalty(
                targetDir = prevDir,
                deltaDeg = 1.15f,
                velocityDelta = -0.04f,
                summary = "Correção ${dirLabel(prevDir)} (+1.2°)"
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
     * Learns directly from real manual touch interventions detected by AccessibilityService:
     * - User manually scrolling opposite to GazeScroll -> strong penalty against false trigger
     * - User manually scrolling right after a near-miss -> lowers threshold to capture missed intent
     * - User tapping Back/Undo right after a wink click -> tightens wink guard
     */
    fun onManualCorrectionDetected(
        timestampMs: Long,
        type: ManualCorrectionType,
        direction: ScrollDirection?
    ): Boolean {
        if (!enabled) return false

        return when (type) {
            ManualCorrectionType.OPPOSITE_MANUAL_SCROLL -> {
                pendingConfirmation = null
                val targetDir = direction ?: lastScrollDirection ?: return false
                profile = applyThresholdPenalty(
                    targetDir = targetDir,
                    deltaDeg = 1.45f,
                    velocityDelta = -0.06f,
                    summary = "Toque corrigiu ${dirLabel(targetDir)} (+1.5°)"
                )
                lastScrollDirection = null
                true
            }

            ManualCorrectionType.MISSED_INTENT_MANUAL_SCROLL -> {
                val recentDir = direction ?: lastNearMissDir
                if (recentDir != null && (timestampMs - lastNearMissTimeMs) <= 4500L) {
                    val lowered = (thresholdFor(recentDir) - 0.65f)
                        .coerceAtLeast(GazeSettings.MIN_ANGLE_DEG)
                    profile = copyWithThreshold(recentDir, lowered).copy(
                        velocitySensitivityBoost = (profile.velocitySensitivityBoost + 0.03f)
                            .coerceIn(0.75f, 1.35f),
                        correctionCount = profile.correctionCount + 1,
                        lastCorrectionSummary = "Intenção captada ${dirLabel(recentDir)} (-0.7°)"
                    )
                    lastNearMissDir = null
                    true
                } else {
                    false
                }
            }

            ManualCorrectionType.BACK_OR_UNDO_AFTER_CLICK -> {
                val newHold = (profile.winkHoldMs + 16L).coerceIn(95L, 210L)
                val newClosed = (profile.winkClosedThreshold - 0.02f).coerceIn(0.20f, 0.40f)
                profile = profile.copy(
                    winkHoldMs = newHold,
                    winkClosedThreshold = newClosed,
                    correctionCount = profile.correctionCount + 1,
                    lastCorrectionSummary = "Piscada protegida (${newHold}ms)"
                )
                true
            }
        }
    }

    fun onNearMissGesture(
        timestampMs: Long,
        direction: ScrollDirection,
        peakAbsDeltaDeg: Float
    ): Boolean {
        if (!enabled) return false
        lastNearMissDir = direction
        if (timestampMs - lastNearMissTimeMs < 1500L) return false
        lastNearMissTimeMs = timestampMs

        val currentThreshold = thresholdFor(direction)
        if (peakAbsDeltaDeg >= currentThreshold * 0.68f && peakAbsDeltaDeg < currentThreshold) {
            val nudged = (currentThreshold - 0.45f).coerceAtLeast(GazeSettings.MIN_ANGLE_DEG)
            profile = copyWithThreshold(direction, nudged)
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
        val newClosed = (profile.winkClosedThreshold * 0.85f + targetClosed * 0.15f)
            .coerceIn(0.22f, 0.40f)

        val targetHold = (holdDurationMs * 0.85f).toLong().coerceIn(95L, 200L)
        val newHold = ((profile.winkHoldMs * 0.85f) + (targetHold * 0.15f)).toLong()
            .coerceIn(95L, 200L)

        profile = profile.copy(
            winkClosedThreshold = newClosed,
            winkHoldMs = newHold,
            confirmedGesturesCount = profile.confirmedGesturesCount + 1
        )
        return true
    }

    fun onHeatmapSnapAdjustment(
        rawGazeNormX: Float,
        rawGazeNormY: Float,
        snappedNormX: Float,
        snappedNormY: Float
    ): Boolean {
        if (!enabled) return false
        val errX = (snappedNormX - rawGazeNormX).coerceIn(-0.18f, 0.18f)
        val errY = (snappedNormY - rawGazeNormY).coerceIn(-0.18f, 0.18f)
        val newBiasX = (profile.gazeBiasNormX + errX * 0.28f).coerceIn(-0.18f, 0.18f)
        val newBiasY = (profile.gazeBiasNormY + errY * 0.28f).coerceIn(-0.18f, 0.18f)

        val updatedGrid = reinforceSpatialCell(
            grid = profile.spatialPriorGrid,
            normX = snappedNormX,
            normY = snappedNormY,
            amount = 0.18f
        )

        profile = profile.copy(
            gazeBiasNormX = newBiasX,
            gazeBiasNormY = newBiasY,
            spatialPriorGrid = updatedGrid,
            lastCorrectionSummary = "Mira ajustada (${String.format("%+.2f", newBiasX)}, ${String.format("%+.2f", newBiasY)})",
            confirmedGesturesCount = profile.confirmedGesturesCount + 1
        )
        return true
    }

    fun spatialPriorAt(normX: Float, normY: Float): Float {
        val idx = spatialCellIndex(normX, normY)
        return profile.spatialPriorGrid.getOrElse(idx) { 0f }
    }

    fun flushPendingConfirmation(timestampMs: Long): Boolean {
        if (!enabled) return false
        return checkPendingConfirmation(timestampMs)
    }

    private fun checkPendingConfirmation(timestampMs: Long): Boolean {
        val pending = pendingConfirmation ?: return false
        if (timestampMs - pending.timestampMs < 2500L) return false

        pendingConfirmation = null
        val targetThreshold = (pending.peakDeltaDeg * 0.72f)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)

        val current = thresholdFor(pending.direction)
        // Passive confirmation weight is intentionally gentler (12%) than correction weight
        val updated = (current * 0.88f + targetThreshold * 0.12f)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)

        profile = copyWithThreshold(pending.direction, updated).copy(
            confirmedGesturesCount = profile.confirmedGesturesCount + 1
        )
        return true
    }

    private fun applyThresholdPenalty(
        targetDir: ScrollDirection,
        deltaDeg: Float,
        velocityDelta: Float,
        summary: String
    ): AdaptiveProfile {
        val raised = (thresholdFor(targetDir) + deltaDeg)
            .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
        return copyWithThreshold(targetDir, raised).copy(
            velocitySensitivityBoost = (profile.velocitySensitivityBoost + velocityDelta)
                .coerceIn(0.75f, 1.35f),
            correctionCount = profile.correctionCount + 1,
            lastCorrectionSummary = summary
        )
    }

    private fun thresholdFor(direction: ScrollDirection): Float = when (direction) {
        ScrollDirection.UP -> profile.upThresholdDeg
        ScrollDirection.DOWN -> profile.downThresholdDeg
        ScrollDirection.LEFT -> profile.leftThresholdDeg
        ScrollDirection.RIGHT -> profile.rightThresholdDeg
    }

    private fun copyWithThreshold(direction: ScrollDirection, value: Float): AdaptiveProfile =
        when (direction) {
            ScrollDirection.UP -> profile.copy(upThresholdDeg = value)
            ScrollDirection.DOWN -> profile.copy(downThresholdDeg = value)
            ScrollDirection.LEFT -> profile.copy(leftThresholdDeg = value)
            ScrollDirection.RIGHT -> profile.copy(rightThresholdDeg = value)
        }

    private fun reinforceSpatialCell(
        grid: List<Float>,
        normX: Float,
        normY: Float,
        amount: Float
    ): List<Float> {
        val targetIdx = spatialCellIndex(normX, normY)
        return List(AdaptiveProfile.SPATIAL_GRID_CELLS) { idx ->
            val prev = grid.getOrElse(idx) { 0f }
            val decayed = prev * 0.96f
            if (idx == targetIdx) (decayed + amount).coerceIn(0f, 1f) else decayed
        }
    }

    private fun spatialCellIndex(normX: Float, normY: Float): Int {
        val col = (normX.coerceIn(0f, 0.999f) * AdaptiveProfile.SPATIAL_COLS).toInt()
        val row = (normY.coerceIn(0f, 0.999f) * AdaptiveProfile.SPATIAL_ROWS).toInt()
        return (row * AdaptiveProfile.SPATIAL_COLS + col)
            .coerceIn(0, AdaptiveProfile.SPATIAL_GRID_CELLS - 1)
    }

    private fun dirLabel(direction: ScrollDirection): String = when (direction) {
        ScrollDirection.UP -> "↑"
        ScrollDirection.DOWN -> "↓"
        ScrollDirection.LEFT -> "←"
        ScrollDirection.RIGHT -> "→"
    }

    private fun sanitizeProfile(raw: AdaptiveProfile): AdaptiveProfile {
        val sanitizedGrid = if (raw.spatialPriorGrid.size == AdaptiveProfile.SPATIAL_GRID_CELLS) {
            raw.spatialPriorGrid.map { it.coerceIn(0f, 1f) }
        } else {
            List(AdaptiveProfile.SPATIAL_GRID_CELLS) { 0f }
        }
        return raw.copy(
            velocitySensitivityBoost = raw.velocitySensitivityBoost.coerceIn(0.75f, 1.35f),
            spatialPriorGrid = sanitizedGrid
        )
    }
}

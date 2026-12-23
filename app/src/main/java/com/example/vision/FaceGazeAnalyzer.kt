package com.example.vision

import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.data.GazeSettings
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class GestureState {
    IDLE,
    TRIGGERED,
    COOLDOWN_RETURN
}

data class GestureEvaluation(
    val state: GestureState,
    val overlayStatus: OverlayStatus,
    val triggeredScroll: ScrollDirection?,
    val baselinePitchDeg: Float,
    val deltaPitchDeg: Float,
    val baselineYawDeg: Float = 0f,
    val deltaYawDeg: Float = 0f,
    val angularVelocityDegPerSec: Float = 0f,
    val intentConfidence: Float = 0f
)

data class WinkDetectionResult(
    val action: WinkAction,
    val closedEyeProb: Float,
    val holdDurationMs: Long
)

class WinkDetector(
    private val reopenThreshold: Float = 0.50f,
    private val cooldownMs: Long = 1200L
) {
    private var rightWinkStartMs: Long? = null
    private var leftWinkStartMs: Long? = null
    private var awaitingRightReopen = false
    private var awaitingLeftReopen = false
    private var lastTriggerMs: Long = -10_000L

    var enabled: Boolean = true
    var swapEyes: Boolean = false
    var closedThreshold: Float = 0.30f
    var leftOpenThreshold: Float = 0.58f
    var rightOpenThreshold: Float = 0.58f
    var minHoldMs: Long = 130L

    fun reset() {
        rightWinkStartMs = null
        leftWinkStartMs = null
        awaitingRightReopen = false
        awaitingLeftReopen = false
        lastTriggerMs = -10_000L
    }

    fun evaluate(
        timestampMs: Long,
        leftEyeOpenProb: Float?,
        rightEyeOpenProb: Float?
    ): WinkAction? = evaluateDetailed(timestampMs, leftEyeOpenProb, rightEyeOpenProb)?.action

    fun evaluateDetailed(
        timestampMs: Long,
        leftEyeOpenProb: Float?,
        rightEyeOpenProb: Float?
    ): WinkDetectionResult? {
        if (!enabled || leftEyeOpenProb == null || rightEyeOpenProb == null) {
            return null
        }

        val effectiveLeft = if (swapEyes) rightEyeOpenProb else leftEyeOpenProb
        val effectiveRight = if (swapEyes) leftEyeOpenProb else rightEyeOpenProb
        val reqLeftOpen = if (swapEyes) rightOpenThreshold else leftOpenThreshold
        val reqRightOpen = if (swapEyes) leftOpenThreshold else rightOpenThreshold

        if (effectiveRight >= reopenThreshold) {
            awaitingRightReopen = false
        }
        if (effectiveLeft >= reopenThreshold) {
            awaitingLeftReopen = false
        }

        if (effectiveLeft < 0.38f && effectiveRight < 0.38f) {
            rightWinkStartMs = null
            leftWinkStartMs = null
            return null
        }

        val inCooldown = (timestampMs - lastTriggerMs) < cooldownMs

        val isRightWink = effectiveRight <= closedThreshold && effectiveLeft >= reqLeftOpen
        if (isRightWink && !awaitingRightReopen && !inCooldown) {
            val start = rightWinkStartMs ?: timestampMs.also { rightWinkStartMs = it }
            val heldMs = timestampMs - start
            if (heldMs >= minHoldMs) {
                rightWinkStartMs = null
                leftWinkStartMs = null
                awaitingRightReopen = true
                lastTriggerMs = timestampMs
                return WinkDetectionResult(
                    action = WinkAction.RIGHT_LIKE_OR_CLOSE,
                    closedEyeProb = effectiveRight,
                    holdDurationMs = heldMs
                )
            }
        } else if (!isRightWink) {
            rightWinkStartMs = null
        }

        val isLeftWink = effectiveLeft <= closedThreshold && effectiveRight >= reqRightOpen
        if (isLeftWink && !awaitingLeftReopen && !inCooldown) {
            val start = leftWinkStartMs ?: timestampMs.also { leftWinkStartMs = it }
            val heldMs = timestampMs - start
            if (heldMs >= minHoldMs) {
                leftWinkStartMs = null
                rightWinkStartMs = null
                awaitingLeftReopen = true
                lastTriggerMs = timestampMs
                return WinkDetectionResult(
                    action = WinkAction.LEFT_CLICK_OR_CLOSE,
                    closedEyeProb = effectiveLeft,
                    holdDurationMs = heldMs
                )
            }
        } else if (!isLeftWink) {
            leftWinkStartMs = null
        }

        return null
    }
}

/**
 * 4-way finite-state machine combining angular excursion + ballistic angular velocity
 * intent boost with a 2-second rolling baseline and near-miss tracking.
 */
class GestureStateMachine(
    private val baselineWindowMs: Long = 2000L,
    private val triggerFeedbackDurationMs: Long = 600L
) {
    private data class AngleSample(val timestampMs: Long, val pitchDeg: Float, val yawDeg: Float)

    private val baselineSamples = ArrayDeque<AngleSample>()

    var state: GestureState = GestureState.IDLE
        private set

    var angleThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
        set(value) {
            field = value
            upThresholdDeg = value
            downThresholdDeg = value
            val horiz = (value + 2.5f).coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG)
            leftThresholdDeg = horiz
            rightThresholdDeg = horiz
        }

    var upThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
    var downThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
    var leftThresholdDeg: Float = GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG
    var rightThresholdDeg: Float = GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG
    var horizontalEnabled: Boolean = true
    var cooldownMs: Long = GazeSettings.DEFAULT_COOLDOWN_MS
    var velocitySensitivityBoost: Float = 1.0f

    private var lastTriggerMs: Long = -10_000L
    private var lastTriggeredDirection: ScrollDirection? = null
    private var lastEvaluatedPitch: Float? = null
    private var lastEvaluatedYaw: Float? = null
    private var lastEvalTimestampMs: Long? = null
    private var currentPitchBaselineDeg: Float = 0f
    private var currentYawBaselineDeg: Float = 0f

    private var excursionDirection: ScrollDirection? = null
    private var excursionPeakAbsDeg: Float = 0f
    private var excursionStartMs: Long = 0L

    var onNearMissDetected: ((ScrollDirection, Float) -> Unit)? = null

    fun reset() {
        baselineSamples.clear()
        state = GestureState.IDLE
        lastTriggerMs = -10_000L
        lastTriggeredDirection = null
        lastEvaluatedPitch = null
        lastEvaluatedYaw = null
        lastEvalTimestampMs = null
        currentPitchBaselineDeg = 0f
        currentYawBaselineDeg = 0f
        excursionDirection = null
        excursionPeakAbsDeg = 0f
    }

    fun evaluate(
        timestampMs: Long,
        combinedPitchDeg: Float,
        eyesOpenAvg: Float
    ): GestureEvaluation = evaluate(
        timestampMs = timestampMs,
        combinedPitchDeg = combinedPitchDeg,
        combinedYawDeg = 0f,
        eyesOpenAvg = eyesOpenAvg
    )

    fun evaluate(
        timestampMs: Long,
        combinedPitchDeg: Float,
        combinedYawDeg: Float,
        eyesOpenAvg: Float
    ): GestureEvaluation {
        if (eyesOpenAvg in 0f..0.15f) {
            return GestureEvaluation(
                state = state,
                overlayStatus = statusForState(timestampMs),
                triggeredScroll = null,
                baselinePitchDeg = currentPitchBaselineDeg,
                deltaPitchDeg = combinedPitchDeg - currentPitchBaselineDeg,
                baselineYawDeg = currentYawBaselineDeg,
                deltaYawDeg = combinedYawDeg - currentYawBaselineDeg
            )
        }

        if (baselineSamples.isEmpty()) {
            baselineSamples.addLast(AngleSample(timestampMs, combinedPitchDeg, combinedYawDeg))
            currentPitchBaselineDeg = combinedPitchDeg
            currentYawBaselineDeg = combinedYawDeg
            lastEvaluatedPitch = combinedPitchDeg
            lastEvaluatedYaw = combinedYawDeg
            lastEvalTimestampMs = timestampMs
        }

        val upThresh = upThresholdDeg.coerceAtLeast(3.0f)
        val downThresh = downThresholdDeg.coerceAtLeast(3.0f)
        val leftThresh = leftThresholdDeg.coerceAtLeast(3.5f)
        val rightThresh = rightThresholdDeg.coerceAtLeast(3.5f)

        val deltaPitch = combinedPitchDeg - currentPitchBaselineDeg
        val deltaYaw = combinedYawDeg - currentYawBaselineDeg

        val prevPitch = lastEvaluatedPitch ?: combinedPitchDeg
        val prevYaw = lastEvaluatedYaw ?: combinedYawDeg
        val dtSec = ((timestampMs - (lastEvalTimestampMs ?: timestampMs)).coerceIn(16L, 400L)) / 1000f

        val pitchVelDegPerSec = (combinedPitchDeg - prevPitch) / dtSec
        val yawVelDegPerSec = (combinedYawDeg - prevYaw) / dtSec
        val combinedVel = hypot(pitchVelDegPerSec, yawVelDegPerSec)

        lastEvaluatedPitch = combinedPitchDeg
        lastEvaluatedYaw = combinedYawDeg
        lastEvalTimestampMs = timestampMs

        val activePitchThresh = if (deltaPitch >= 0f) upThresh else downThresh
        val activeYawThresh = if (deltaYaw >= 0f) leftThresh else rightThresh

        val basePitchRatio = abs(deltaPitch) / activePitchThresh
        val baseYawRatio = if (horizontalEnabled) abs(deltaYaw) / activeYawThresh else 0f

        // Ballistic intent boost: sharp intentional flicks in same direction assist near-threshold triggers
        val velGate = (38f / velocitySensitivityBoost.coerceIn(0.75f, 1.35f))
        val pitchVelAligned = (deltaPitch >= 0f && pitchVelDegPerSec >= velGate) ||
            (deltaPitch < 0f && pitchVelDegPerSec <= -velGate)
        val yawVelAligned = (deltaYaw >= 0f && yawVelDegPerSec >= velGate) ||
            (deltaYaw < 0f && yawVelDegPerSec <= -velGate)

        val pitchIntentScore = if (pitchVelAligned && basePitchRatio >= 0.72f) {
            basePitchRatio + ((abs(pitchVelDegPerSec) - velGate) / 110f).coerceIn(0f, 0.28f)
        } else {
            basePitchRatio
        }
        val yawIntentScore = if (horizontalEnabled && yawVelAligned && baseYawRatio >= 0.72f) {
            baseYawRatio + ((abs(yawVelDegPerSec) - velGate) / 110f).coerceIn(0f, 0.28f)
        } else {
            baseYawRatio
        }

        val intentConfidence = maxOf(pitchIntentScore, yawIntentScore).coerceIn(0f, 1.25f) / 1.25f

        val inCooldown = (timestampMs - lastTriggerMs) < cooldownMs
        val isSteady = abs(combinedPitchDeg - prevPitch) < 1.8f && abs(combinedYawDeg - prevYaw) < 2.0f

        var triggered: ScrollDirection? = null

        when (state) {
            GestureState.TRIGGERED -> {
                val backToNeutral = abs(deltaPitch) <= activePitchThresh * 0.50f &&
                    (!horizontalEnabled || abs(deltaYaw) <= activeYawThresh * 0.50f)
                if (!inCooldown && backToNeutral) {
                    state = GestureState.IDLE
                    recordBaselineSample(timestampMs, combinedPitchDeg, combinedYawDeg)
                } else {
                    state = GestureState.COOLDOWN_RETURN
                }
            }

            GestureState.IDLE -> {
                if (!inCooldown) {
                    if (pitchIntentScore >= 1.0f || yawIntentScore >= 1.0f) {
                        val direction = if (pitchIntentScore >= yawIntentScore) {
                            if (deltaPitch >= 0f) ScrollDirection.UP else ScrollDirection.DOWN
                        } else {
                            if (deltaYaw >= 0f) ScrollDirection.LEFT else ScrollDirection.RIGHT
                        }
                        state = GestureState.TRIGGERED
                        lastTriggerMs = timestampMs
                        lastTriggeredDirection = direction
                        triggered = direction
                        excursionDirection = null
                        excursionPeakAbsDeg = 0f
                    } else {
                        trackNearMissExcursion(
                            timestampMs = timestampMs,
                            deltaPitch = deltaPitch,
                            deltaYaw = deltaYaw,
                            activePitchThresh = activePitchThresh,
                            activeYawThresh = activeYawThresh
                        )
                        recordBaselineSample(timestampMs, combinedPitchDeg, combinedYawDeg)
                    }
                } else if (isSteady && basePitchRatio < 0.7f && baseYawRatio < 0.7f) {
                    recordBaselineSample(timestampMs, combinedPitchDeg, combinedYawDeg)
                }
            }

            GestureState.COOLDOWN_RETURN -> {
                if (!inCooldown) {
                    val backToNeutral = abs(deltaPitch) <= activePitchThresh * 0.50f &&
                        (!horizontalEnabled || abs(deltaYaw) <= activeYawThresh * 0.50f)
                    if (backToNeutral) {
                        state = GestureState.IDLE
                        recordBaselineSample(timestampMs, combinedPitchDeg, combinedYawDeg)
                    } else if (isSteady) {
                        recordBaselineSample(timestampMs, combinedPitchDeg, combinedYawDeg)
                        val settled = abs(combinedPitchDeg - currentPitchBaselineDeg) <= activePitchThresh * 0.50f &&
                            (!horizontalEnabled || abs(combinedYawDeg - currentYawBaselineDeg) <= activeYawThresh * 0.50f)
                        if (settled) {
                            state = GestureState.IDLE
                        }
                    }
                }
            }
        }

        val overlayStatus = when (triggered) {
            ScrollDirection.UP -> OverlayStatus.SCROLL_UP_TRIGGERED
            ScrollDirection.DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
            ScrollDirection.LEFT -> OverlayStatus.SCROLL_LEFT_TRIGGERED
            ScrollDirection.RIGHT -> OverlayStatus.SCROLL_RIGHT_TRIGGERED
            null -> statusForState(timestampMs)
        }

        return GestureEvaluation(
            state = state,
            overlayStatus = overlayStatus,
            triggeredScroll = triggered,
            baselinePitchDeg = currentPitchBaselineDeg,
            deltaPitchDeg = combinedPitchDeg - currentPitchBaselineDeg,
            baselineYawDeg = currentYawBaselineDeg,
            deltaYawDeg = combinedYawDeg - currentYawBaselineDeg,
            angularVelocityDegPerSec = combinedVel,
            intentConfidence = intentConfidence
        )
    }

    private fun trackNearMissExcursion(
        timestampMs: Long,
        deltaPitch: Float,
        deltaYaw: Float,
        activePitchThresh: Float,
        activeYawThresh: Float
    ) {
        val pitchRatio = abs(deltaPitch) / activePitchThresh
        val yawRatio = if (horizontalEnabled) abs(deltaYaw) / activeYawThresh else 0f

        val (dir, absDelta, thresh) = if (pitchRatio >= yawRatio) {
            Triple(
                if (deltaPitch >= 0f) ScrollDirection.UP else ScrollDirection.DOWN,
                abs(deltaPitch),
                activePitchThresh
            )
        } else {
            Triple(
                if (deltaYaw >= 0f) ScrollDirection.LEFT else ScrollDirection.RIGHT,
                abs(deltaYaw),
                activeYawThresh
            )
        }

        if (absDelta >= thresh * 0.65f) {
            if (excursionDirection != dir) {
                excursionDirection = dir
                excursionPeakAbsDeg = absDelta
                excursionStartMs = timestampMs
            } else if (absDelta > excursionPeakAbsDeg) {
                excursionPeakAbsDeg = absDelta
            }
        } else if (absDelta <= thresh * 0.42f && excursionDirection != null) {
            val duration = timestampMs - excursionStartMs
            val recordedDir = excursionDirection
            val peak = excursionPeakAbsDeg
            excursionDirection = null
            excursionPeakAbsDeg = 0f
            if (recordedDir != null && duration in 80L..900L) {
                onNearMissDetected?.invoke(recordedDir, peak)
            }
        }
    }

    private fun statusForState(timestampMs: Long): OverlayStatus {
        val recentlyTriggered = (timestampMs - lastTriggerMs) < triggerFeedbackDurationMs
        if (recentlyTriggered) {
            return when (lastTriggeredDirection) {
                ScrollDirection.UP -> OverlayStatus.SCROLL_UP_TRIGGERED
                ScrollDirection.DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
                ScrollDirection.LEFT -> OverlayStatus.SCROLL_LEFT_TRIGGERED
                ScrollDirection.RIGHT -> OverlayStatus.SCROLL_RIGHT_TRIGGERED
                null -> OverlayStatus.ACTIVE_FACE
            }
        }
        return OverlayStatus.ACTIVE_FACE
    }

    private fun recordBaselineSample(timestampMs: Long, pitchDeg: Float, yawDeg: Float) {
        baselineSamples.addLast(AngleSample(timestampMs, pitchDeg, yawDeg))
        while (baselineSamples.isNotEmpty() &&
            (timestampMs - baselineSamples.first().timestampMs) > baselineWindowMs
        ) {
            baselineSamples.removeFirst()
        }
        var sumPitch = 0f
        var sumYaw = 0f
        for (sample in baselineSamples) {
            sumPitch += sample.pitchDeg
            sumYaw += sample.yawDeg
        }
        if (baselineSamples.isNotEmpty()) {
            currentPitchBaselineDeg = sumPitch / baselineSamples.size
            currentYawBaselineDeg = sumYaw / baselineSamples.size
        }
    }
}

class FaceGazeAnalyzer(
    private val onScrollGestureDetected: (ScrollDirection) -> Unit,
    private val onWinkDetected: (action: WinkAction, gazeNormX: Float, gazeNormY: Float) -> Unit,
    private val onAdaptiveProfileUpdated: (AdaptiveProfile) -> Unit = {}
) : ImageAnalysis.Analyzer {

    private val stateMachine = GestureStateMachine()
    private val winkDetector = WinkDetector()
    private val learner = AdaptiveIntentLearner()
    private val cameraSignalExtractor = CameraSignalExtractor()
    private val pointerFilter = OneEuroFilter2D(minCutoffHz = 1.15f, beta = 14.0f, dCutoffHz = 1.5f)

    private data class GazeFixationPoint(val timestampMs: Long, val x: Float, val y: Float)
    private val fixationHistory = ArrayDeque<GazeFixationPoint>(12)

    @Volatile
    private var lastWinkFeedbackMs: Long = -10_000L

    @Volatile
    private var lastWinkFeedbackAction: WinkAction? = null

    @Volatile
    private var lastProfilePersistMs: Long = 0L

    @Volatile
    private var pointerGain: Float = GazeSettings.DEFAULT_GAZE_POINTER_GAIN

    private var smoothedGazeX: Float = 0.5f
    private var smoothedGazeY: Float = 0.5f
    private var mouseHeadAnchorInitialized = false
    private var mouseHeadAnchorPitch = 0f
    private var mouseHeadAnchorYaw = 0f
    private var frameCounter = 0
    private var latestImageMetrics = FrameImageMetrics(0.55f, 0.50f, 0f)

    init {
        stateMachine.onNearMissDetected = { dir, peak ->
            val now = SystemClock.elapsedRealtime()
            if (learner.onNearMissGesture(now, dir, peak)) {
                applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
                persistProfile(force = true, nowMs = now)
            }
        }

        GazeEngineBus.onManualCorrectionListener = { type, direction, _ ->
            val now = SystemClock.elapsedRealtime()
            if (learner.onManualCorrectionDetected(now, type, direction)) {
                applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
                persistProfile(force = true, nowMs = now)
            }
        }
    }

    @Volatile
    var isPaused: Boolean = false
        set(value) {
            field = value
            if (value) {
                stateMachine.reset()
                winkDetector.reset()
                cameraSignalExtractor.reset()
                pointerFilter.reset(0.5f, 0.5f)
                fixationHistory.clear()
                mouseHeadAnchorInitialized = false
                smoothedGazeX = 0.5f
                smoothedGazeY = 0.5f
            }
        }

    fun loadAdaptiveProfile(profile: AdaptiveProfile) {
        learner.loadProfile(profile)
        applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
    }

    fun updateSettings(settings: GazeSettings) {
        learner.enabled = settings.adaptiveLearningEnabled
        learner.baseSensitivityDeg = settings.angleSensitivityDeg
        pointerGain = settings.gazePointerGain
        stateMachine.horizontalEnabled = settings.horizontalScrollEnabled
        stateMachine.cooldownMs = settings.cooldownMs
        winkDetector.enabled = settings.winkActionsEnabled
        winkDetector.swapEyes = settings.swapEyes
        applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
    }

    fun recordHeatmapSnap(rawNormX: Float, rawNormY: Float, snappedNormX: Float, snappedNormY: Float) {
        val now = SystemClock.elapsedRealtime()
        if (learner.onHeatmapSnapAdjustment(rawNormX, rawNormY, snappedNormX, snappedNormY)) {
            persistProfile(force = true, nowMs = now)
        }
    }

    fun flushPendingLearning() {
        val now = SystemClock.elapsedRealtime()
        if (learner.flushPendingConfirmation(now)) {
            applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
            persistProfile(force = true, nowMs = now)
        }
    }

    private fun applyAdaptiveThresholds(ambientLuma: Float) {
        val busState = GazeEngineBus.telemetry.value
        val envMode = busState.environmentMode
        val combinedJitter = maxOf(
            busState.deviceSensors.handMotionJitter,
            latestImageMetrics.sceneMotionEnergy * 8f
        )

        stateMachine.upThresholdDeg = learner.effectiveUpThresholdDeg(envMode, combinedJitter)
        stateMachine.downThresholdDeg = learner.effectiveDownThresholdDeg(envMode, combinedJitter)
        stateMachine.leftThresholdDeg = learner.effectiveLeftThresholdDeg(envMode, combinedJitter)
        stateMachine.rightThresholdDeg = learner.effectiveRightThresholdDeg(envMode, combinedJitter)
        stateMachine.velocitySensitivityBoost = learner.effectiveVelocityBoost()
        winkDetector.closedThreshold = learner.effectiveWinkClosedThreshold(ambientLuma)
        winkDetector.leftOpenThreshold = learner.effectiveLeftOpenThreshold()
        winkDetector.rightOpenThreshold = learner.effectiveRightOpenThreshold()
        winkDetector.minHoldMs = learner.effectiveWinkHoldMs(ambientLuma, envMode)
    }

    private fun persistProfile(force: Boolean, nowMs: Long) {
        val current = learner.profile
        GazeEngineBus.updateAdaptiveProfile(current)
        if (force || (nowMs - lastProfilePersistMs) >= 8000L) {
            lastProfilePersistMs = nowMs
            onAdaptiveProfileUpdated(current)
        }
    }

    private val detectorOptions = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.18f)
        .build()

    private val faceDetector: FaceDetector = FaceDetection.getClient(detectorOptions)

    private var consecutiveNoFaceFrames = 0

    @SuppressLint("UnsafeOptInUsageError")
    override fun analyze(imageProxy: ImageProxy) {
        if (isPaused) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        frameCounter++
        if (frameCounter % 3 == 0) {
            latestImageMetrics = cameraSignalExtractor.extract(imageProxy)
        }

        val frameWidth = imageProxy.width.coerceAtLeast(1)
        val frameHeight = imageProxy.height.coerceAtLeast(1)

        val inputImage = InputImage.fromMediaImage(
            mediaImage,
            imageProxy.imageInfo.rotationDegrees
        )

        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                if (isPaused) return@addOnSuccessListener

                val primaryFace = faces.maxByOrNull {
                    it.boundingBox.width() * it.boundingBox.height()
                }

                if (primaryFace == null) {
                    consecutiveNoFaceFrames++
                    if (consecutiveNoFaceFrames >= 4) {
                        GazeEngineBus.updateFrameTelemetry(
                            status = OverlayStatus.NO_FACE,
                            currentPitchDeg = 0f,
                            baselinePitchDeg = 0f,
                            deltaPitchDeg = 0f,
                            deltaYawDeg = 0f,
                            gazeNormX = 0.5f,
                            gazeNormY = 0.5f,
                            eyeOpenScore = 0f,
                            cameraSignals = CameraImageSignals(
                                ambientLuma = latestImageMetrics.ambientLuma,
                                sceneMotionEnergy = latestImageMetrics.sceneMotionEnergy,
                                centerContrast = latestImageMetrics.centerContrast
                            )
                        )
                    }
                    return@addOnSuccessListener
                }

                consecutiveNoFaceFrames = 0
                val nowMs = SystemClock.elapsedRealtime()
                applyAdaptiveThresholds(latestImageMetrics.ambientLuma)

                val leftOpen = primaryFace.leftEyeOpenProbability ?: 0.85f
                val rightOpen = primaryFace.rightEyeOpenProbability ?: 0.85f
                val eyeOpenScore = computeEyeOpenScore(primaryFace)
                val (combinedPitch, combinedYaw) = computeRollCompensatedPitchAndYaw(primaryFace)

                val faceArea = (primaryFace.boundingBox.width() * primaryFace.boundingBox.height()).toFloat()
                val frameArea = (frameWidth * frameHeight).toFloat()
                val faceDistanceScore = (faceArea / frameArea).coerceIn(0.05f, 0.85f)

                val winkResult = winkDetector.evaluateDetailed(
                    timestampMs = nowMs,
                    leftEyeOpenProb = primaryFace.leftEyeOpenProbability,
                    rightEyeOpenProb = primaryFace.rightEyeOpenProbability
                )

                val evaluation = stateMachine.evaluate(
                    timestampMs = nowMs,
                    combinedPitchDeg = combinedPitch,
                    combinedYawDeg = combinedYaw,
                    eyesOpenAvg = eyeOpenScore
                )

                // Separate slow head neutral anchor for mouse cursor so holding gaze on corners never drifts back
                if (!mouseHeadAnchorInitialized) {
                    mouseHeadAnchorInitialized = true
                    mouseHeadAnchorPitch = combinedPitch
                    mouseHeadAnchorYaw = combinedYaw
                } else if (leftOpen > 0.65f && rightOpen > 0.65f &&
                    abs(combinedPitch - mouseHeadAnchorPitch) < 12f &&
                    abs(combinedYaw - mouseHeadAnchorYaw) < 12f
                ) {
                    // Ultra-slow posture drift adaptation (~15s time constant)
                    mouseHeadAnchorPitch = mouseHeadAnchorPitch * 0.992f + combinedPitch * 0.008f
                    mouseHeadAnchorYaw = mouseHeadAnchorYaw * 0.992f + combinedYaw * 0.008f
                }

                val isWinkingOrBlinking = leftOpen < 0.54f || rightOpen < 0.54f || abs(leftOpen - rightOpen) > 0.22f
                val irisObs = if (!isWinkingOrBlinking) {
                    IrisGazeTracker.extractIrisObservation(imageProxy, primaryFace)
                } else {
                    null
                }

                val headVecX = (-(combinedYaw - mouseHeadAnchorYaw) / 20f).coerceIn(-1.1f, 1.1f)
                val headVecY = (-(combinedPitch - mouseHeadAnchorPitch) / 16f).coerceIn(-1.1f, 1.1f)

                val rawFeatureX: Float
                val rawFeatureY: Float
                if (irisObs != null) {
                    rawFeatureX = (irisObs.normX * 0.72f + headVecX * 0.28f).coerceIn(-1.25f, 1.25f)
                    rawFeatureY = (irisObs.normY * 0.72f + headVecY * 0.28f).coerceIn(-1.25f, 1.25f)
                } else {
                    rawFeatureX = headVecX
                    rawFeatureY = headVecY
                }

                if (!isWinkingOrBlinking) {
                    val prof = learner.profile
                    val effGainX = prof.eyeGainX * pointerGain
                    val effGainY = prof.eyeGainY * pointerGain
                    val mappedX = (0.5f + rawFeatureX * effGainX * 0.5f + prof.eyeOffsetX + prof.gazeBiasNormX)
                        .coerceIn(0.02f, 0.98f)
                    val mappedY = (0.5f + rawFeatureY * effGainY * 0.5f + prof.eyeOffsetY + prof.gazeBiasNormY)
                        .coerceIn(0.02f, 0.98f)

                    val (fx, fy) = pointerFilter.filter(nowMs, mappedX, mappedY)
                    smoothedGazeX = fx
                    smoothedGazeY = fy

                    fixationHistory.addLast(GazeFixationPoint(nowMs, fx, fy))
                    while (fixationHistory.size > 10) {
                        fixationHistory.removeFirst()
                    }
                }

                var shouldPersist = false
                var forcePersist = false

                if (evaluation.state == GestureState.IDLE && winkResult == null && !isWinkingOrBlinking) {
                    if (learner.observeRestingFrame(
                            timestampMs = nowMs,
                            deltaPitchDeg = evaluation.deltaPitchDeg,
                            leftEyeOpenProb = primaryFace.leftEyeOpenProbability,
                            rightEyeOpenProb = primaryFace.rightEyeOpenProbability
                        )
                    ) {
                        applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
                        shouldPersist = true
                    }
                }

                if (winkResult != null) {
                    lastWinkFeedbackMs = nowMs
                    lastWinkFeedbackAction = winkResult.action
                    // Use pre-wink stable fixation coordinate (~140ms before wink trigger) so eyelid closure never pulls aim!
                    val preWinkTarget = fixationHistory.lastOrNull { (nowMs - it.timestampMs) >= 130L }
                        ?: GazeFixationPoint(nowMs, smoothedGazeX, smoothedGazeY)

                    if (learner.onWinkConfirmed(winkResult.closedEyeProb, winkResult.holdDurationMs)) {
                        applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
                        shouldPersist = true
                        forcePersist = true
                    }
                    GazeEngineBus.recordWinkTriggered(winkResult.action)
                    onWinkDetected(winkResult.action, preWinkTarget.x, preWinkTarget.y)
                }

                val effectiveStatus = if ((nowMs - lastWinkFeedbackMs) < 750L) {
                    when (lastWinkFeedbackAction) {
                        WinkAction.RIGHT_LIKE_OR_CLOSE -> OverlayStatus.RIGHT_WINK_TRIGGERED
                        WinkAction.LEFT_CLICK_OR_CLOSE -> OverlayStatus.LEFT_WINK_TRIGGERED
                        null -> evaluation.overlayStatus
                    }
                } else {
                    evaluation.overlayStatus
                }

                GazeEngineBus.updateFrameTelemetry(
                    status = effectiveStatus,
                    currentPitchDeg = combinedPitch,
                    baselinePitchDeg = evaluation.baselinePitchDeg,
                    deltaPitchDeg = evaluation.deltaPitchDeg,
                    deltaYawDeg = evaluation.deltaYawDeg,
                    gazeNormX = smoothedGazeX,
                    gazeNormY = smoothedGazeY,
                    eyeOpenScore = eyeOpenScore,
                    cameraSignals = CameraImageSignals(
                        ambientLuma = latestImageMetrics.ambientLuma,
                        sceneMotionEnergy = latestImageMetrics.sceneMotionEnergy,
                        centerContrast = latestImageMetrics.centerContrast,
                        faceDistanceScore = faceDistanceScore,
                        headRollDeg = primaryFace.headEulerAngleZ,
                        angularVelocityDegPerSec = evaluation.angularVelocityDegPerSec,
                        intentConfidence = evaluation.intentConfidence,
                        irisTrackingActive = irisObs != null,
                        irisConfidence = irisObs?.confidence ?: 0f,
                        rawGazeFeatureX = rawFeatureX,
                        rawGazeFeatureY = rawFeatureY
                    )
                )

                evaluation.triggeredScroll?.let { direction ->
                    val peak = if (direction == ScrollDirection.UP || direction == ScrollDirection.DOWN) {
                        evaluation.deltaPitchDeg
                    } else {
                        evaluation.deltaYawDeg
                    }
                    if (learner.onScrollTriggered(nowMs, direction, peak)) {
                        applyAdaptiveThresholds(latestImageMetrics.ambientLuma)
                        shouldPersist = true
                        forcePersist = true
                    }
                    GazeEngineBus.recordScrollTriggered(direction)
                    onScrollGestureDetected(direction)
                }

                if (shouldPersist) {
                    persistProfile(force = forcePersist, nowMs = nowMs)
                }
            }
            .addOnFailureListener { error ->
                Log.w(TAG, "ML Kit face detection failed", error)
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun computeEyeOpenScore(face: Face): Float {
        val left = face.leftEyeOpenProbability
        val right = face.rightEyeOpenProbability
        return when {
            left != null && right != null -> (left + right) * 0.5f
            left != null -> left
            right != null -> right
            else -> 0.85f
        }
    }

    private fun computeRollCompensatedPitchAndYaw(face: Face): Pair<Float, Float> {
        val headPitch = face.headEulerAngleX
        val headYaw = face.headEulerAngleY
        val rollDeg = face.headEulerAngleZ

        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val noseBase = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
        val faceHeight = face.boundingBox.height().toFloat().coerceAtLeast(1f)
        val faceWidth = face.boundingBox.width().toFloat().coerceAtLeast(1f)

        var pitchBoost = 0f
        var yawBoost = 0f

        if (leftEye != null && rightEye != null && noseBase != null) {
            val eyeMidY = (leftEye.y + rightEye.y) * 0.5f
            val eyeMidX = (leftEye.x + rightEye.x) * 0.5f
            val yRatio = (noseBase.y - eyeMidY) / faceHeight
            val xRatio = (noseBase.x - eyeMidX) / faceWidth
            pitchBoost = ((0.22f - yRatio) * 18f).coerceIn(-4.5f, 4.5f)
            yawBoost = (xRatio * 18f).coerceIn(-4.5f, 4.5f)

            if (mouthLeft != null && mouthRight != null) {
                val mouthMidX = (mouthLeft.x + mouthRight.x) * 0.5f
                val mouthYawBoost = (((mouthMidX - eyeMidX) / faceWidth) * 10f).coerceIn(-2.5f, 2.5f)
                yawBoost = (yawBoost * 0.75f + mouthYawBoost * 0.25f)
            }
        }

        val rawPitch = headPitch + pitchBoost
        val rawYaw = headYaw + yawBoost

        // Compensate for lateral head roll (lying on side or tilted head) when roll > 5 deg
        if (abs(rollDeg) > 5f) {
            val rad = Math.toRadians((-rollDeg).toDouble())
            val cosR = cos(rad).toFloat()
            val sinR = sin(rad).toFloat()
            val rotatedYaw = rawYaw * cosR - rawPitch * sinR
            val rotatedPitch = rawYaw * sinR + rawPitch * cosR
            return rotatedPitch to rotatedYaw
        }

        return rawPitch to rawYaw
    }

    fun close() {
        GazeEngineBus.onManualCorrectionListener = null
        runCatching { faceDetector.close() }
    }

    companion object {
        private const val TAG = "FaceGazeAnalyzer"
    }
}

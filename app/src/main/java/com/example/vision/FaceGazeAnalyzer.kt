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

enum class GestureState {
    IDLE,
    TRIGGER_SCROLL_UP,
    TRIGGER_SCROLL_DOWN,
    COOLDOWN_RETURN
}

data class GestureEvaluation(
    val state: GestureState,
    val overlayStatus: OverlayStatus,
    val triggeredScroll: ScrollDirection?,
    val baselinePitchDeg: Float,
    val deltaPitchDeg: Float
)

data class WinkDetectionResult(
    val action: WinkAction,
    val closedEyeProb: Float,
    val holdDurationMs: Long
)

/**
 * Pure detector for unilateral eye winks (distinguishing intentional single-eye winks
 * from natural two-eye blinks) with adaptive per-eye thresholds.
 */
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

        // Reject simultaneous blink (both eyes closed)
        if (effectiveLeft < 0.38f && effectiveRight < 0.38f) {
            rightWinkStartMs = null
            leftWinkStartMs = null
            return null
        }

        val inCooldown = (timestampMs - lastTriggerMs) < cooldownMs

        // Right eye closed, left eye clearly open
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

        // Left eye closed, right eye clearly open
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
                    action = WinkAction.LEFT_SHARE_OR_CLOSE,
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
 * Finite-state machine for single-gesture vertical head/gaze scrolling with
 * independent directional thresholds and near-miss tracking for local adaptation.
 */
class GestureStateMachine(
    private val baselineWindowMs: Long = 2000L,
    private val triggerFeedbackDurationMs: Long = 600L
) {
    private data class PitchSample(val timestampMs: Long, val pitchDeg: Float)

    private val baselineSamples = ArrayDeque<PitchSample>()

    var state: GestureState = GestureState.IDLE
        private set

    var angleThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
        set(value) {
            field = value
            upThresholdDeg = value
            downThresholdDeg = value
        }

    var upThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
    var downThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
    var cooldownMs: Long = GazeSettings.DEFAULT_COOLDOWN_MS

    private var lastTriggerMs: Long = -10_000L
    private var lastTriggeredDirection: ScrollDirection? = null
    private var lastEvaluatedPitch: Float? = null
    private var currentBaselineDeg: Float = 0f

    // Sub-threshold excursion tracking for near-miss intent learning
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
        currentBaselineDeg = 0f
        excursionDirection = null
        excursionPeakAbsDeg = 0f
    }

    fun evaluate(
        timestampMs: Long,
        combinedPitchDeg: Float,
        eyesOpenAvg: Float
    ): GestureEvaluation {
        if (eyesOpenAvg in 0f..0.15f) {
            return GestureEvaluation(
                state = state,
                overlayStatus = statusForState(timestampMs),
                triggeredScroll = null,
                baselinePitchDeg = currentBaselineDeg,
                deltaPitchDeg = combinedPitchDeg - currentBaselineDeg
            )
        }

        if (baselineSamples.isEmpty()) {
            baselineSamples.addLast(PitchSample(timestampMs, combinedPitchDeg))
            currentBaselineDeg = combinedPitchDeg
            lastEvaluatedPitch = combinedPitchDeg
        }

        val upThresh = upThresholdDeg.coerceAtLeast(3.0f)
        val downThresh = downThresholdDeg.coerceAtLeast(3.0f)
        val activeThresh = if ((combinedPitchDeg - currentBaselineDeg) >= 0f) upThresh else downThresh
        val returnBand = activeThresh * 0.50f
        val delta = combinedPitchDeg - currentBaselineDeg
        val inCooldown = (timestampMs - lastTriggerMs) < cooldownMs
        val prevPitch = lastEvaluatedPitch ?: combinedPitchDeg
        val isSteady = abs(combinedPitchDeg - prevPitch) < 1.8f
        lastEvaluatedPitch = combinedPitchDeg

        var triggered: ScrollDirection? = null

        when (state) {
            GestureState.TRIGGER_SCROLL_UP, GestureState.TRIGGER_SCROLL_DOWN -> {
                state = GestureState.COOLDOWN_RETURN
            }

            GestureState.IDLE -> {
                if (!inCooldown) {
                    if (delta >= upThresh) {
                        state = GestureState.TRIGGER_SCROLL_UP
                        lastTriggerMs = timestampMs
                        lastTriggeredDirection = ScrollDirection.UP
                        triggered = ScrollDirection.UP
                        excursionDirection = null
                        excursionPeakAbsDeg = 0f
                    } else if (delta <= -downThresh) {
                        state = GestureState.TRIGGER_SCROLL_DOWN
                        lastTriggerMs = timestampMs
                        lastTriggeredDirection = ScrollDirection.DOWN
                        triggered = ScrollDirection.DOWN
                        excursionDirection = null
                        excursionPeakAbsDeg = 0f
                    } else {
                        trackNearMissExcursion(timestampMs, delta, upThresh, downThresh)
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    }
                } else if (isSteady && abs(delta) < activeThresh * 0.7f) {
                    recordBaselineSample(timestampMs, combinedPitchDeg)
                }
            }

            GestureState.COOLDOWN_RETURN -> {
                if (!inCooldown) {
                    if (abs(delta) <= returnBand) {
                        state = GestureState.IDLE
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    } else if (isSteady) {
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                        if (abs(combinedPitchDeg - currentBaselineDeg) <= returnBand) {
                            state = GestureState.IDLE
                        }
                    }
                }
            }
        }

        val overlayStatus = when (triggered) {
            ScrollDirection.UP -> OverlayStatus.SCROLL_UP_TRIGGERED
            ScrollDirection.DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
            null -> statusForState(timestampMs)
        }

        return GestureEvaluation(
            state = state,
            overlayStatus = overlayStatus,
            triggeredScroll = triggered,
            baselinePitchDeg = currentBaselineDeg,
            deltaPitchDeg = combinedPitchDeg - currentBaselineDeg
        )
    }

    private fun trackNearMissExcursion(
        timestampMs: Long,
        delta: Float,
        upThresh: Float,
        downThresh: Float
    ) {
        val dir = if (delta >= 0f) ScrollDirection.UP else ScrollDirection.DOWN
        val thresh = if (dir == ScrollDirection.UP) upThresh else downThresh
        val absDelta = abs(delta)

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
                null -> OverlayStatus.ACTIVE_FACE
            }
        }
        return OverlayStatus.ACTIVE_FACE
    }

    private fun recordBaselineSample(timestampMs: Long, pitchDeg: Float) {
        baselineSamples.addLast(PitchSample(timestampMs, pitchDeg))
        while (baselineSamples.isNotEmpty() &&
            (timestampMs - baselineSamples.first().timestampMs) > baselineWindowMs
        ) {
            baselineSamples.removeFirst()
        }
        var sum = 0f
        for (sample in baselineSamples) {
            sum += sample.pitchDeg
        }
        if (baselineSamples.isNotEmpty()) {
            currentBaselineDeg = sum / baselineSamples.size
        }
    }
}

class FaceGazeAnalyzer(
    private val onScrollGestureDetected: (ScrollDirection) -> Unit,
    private val onWinkDetected: (WinkAction) -> Unit,
    private val onAdaptiveProfileUpdated: (AdaptiveProfile) -> Unit = {}
) : ImageAnalysis.Analyzer {

    private val stateMachine = GestureStateMachine()
    private val winkDetector = WinkDetector()
    private val learner = AdaptiveIntentLearner()

    @Volatile
    private var lastWinkFeedbackMs: Long = -10_000L

    @Volatile
    private var lastWinkFeedbackAction: WinkAction? = null

    @Volatile
    private var lastProfilePersistMs: Long = 0L

    init {
        stateMachine.onNearMissDetected = { dir, peak ->
            val now = SystemClock.elapsedRealtime()
            if (learner.onNearMissGesture(now, dir, peak)) {
                applyAdaptiveThresholds()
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
            }
        }

    fun loadAdaptiveProfile(profile: AdaptiveProfile) {
        learner.loadProfile(profile)
        applyAdaptiveThresholds()
    }

    fun updateSettings(settings: GazeSettings) {
        learner.enabled = settings.adaptiveLearningEnabled
        learner.baseSensitivityDeg = settings.angleSensitivityDeg
        stateMachine.cooldownMs = settings.cooldownMs
        winkDetector.enabled = settings.winkActionsEnabled
        winkDetector.swapEyes = settings.swapEyes
        applyAdaptiveThresholds()
    }

    fun flushPendingLearning() {
        val now = SystemClock.elapsedRealtime()
        if (learner.flushPendingConfirmation(now)) {
            applyAdaptiveThresholds()
            persistProfile(force = true, nowMs = now)
        }
    }

    private fun applyAdaptiveThresholds() {
        stateMachine.upThresholdDeg = learner.effectiveUpThresholdDeg()
        stateMachine.downThresholdDeg = learner.effectiveDownThresholdDeg()
        winkDetector.closedThreshold = learner.effectiveWinkClosedThreshold()
        winkDetector.leftOpenThreshold = learner.effectiveLeftOpenThreshold()
        winkDetector.rightOpenThreshold = learner.effectiveRightOpenThreshold()
        winkDetector.minHoldMs = learner.effectiveWinkHoldMs()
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
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.20f)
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
                            eyeOpenScore = 0f
                        )
                    }
                    return@addOnSuccessListener
                }

                consecutiveNoFaceFrames = 0
                val nowMs = SystemClock.elapsedRealtime()
                val eyeOpenScore = computeEyeOpenScore(primaryFace)
                val combinedPitch = computeCombinedPitchAndGaze(primaryFace)

                val winkResult = winkDetector.evaluateDetailed(
                    timestampMs = nowMs,
                    leftEyeOpenProb = primaryFace.leftEyeOpenProbability,
                    rightEyeOpenProb = primaryFace.rightEyeOpenProbability
                )

                val evaluation = stateMachine.evaluate(
                    timestampMs = nowMs,
                    combinedPitchDeg = combinedPitch,
                    eyesOpenAvg = eyeOpenScore
                )

                var shouldPersist = false
                var forcePersist = false

                if (evaluation.state == GestureState.IDLE && winkResult == null) {
                    if (learner.observeRestingFrame(
                            timestampMs = nowMs,
                            deltaPitchDeg = evaluation.deltaPitchDeg,
                            leftEyeOpenProb = primaryFace.leftEyeOpenProbability,
                            rightEyeOpenProb = primaryFace.rightEyeOpenProbability
                        )
                    ) {
                        applyAdaptiveThresholds()
                        shouldPersist = true
                    }
                }

                if (winkResult != null) {
                    lastWinkFeedbackMs = nowMs
                    lastWinkFeedbackAction = winkResult.action
                    if (learner.onWinkConfirmed(winkResult.closedEyeProb, winkResult.holdDurationMs)) {
                        applyAdaptiveThresholds()
                        shouldPersist = true
                        forcePersist = true
                    }
                    GazeEngineBus.recordWinkTriggered(winkResult.action)
                    onWinkDetected(winkResult.action)
                }

                val effectiveStatus = if ((nowMs - lastWinkFeedbackMs) < 750L) {
                    when (lastWinkFeedbackAction) {
                        WinkAction.RIGHT_LIKE_OR_CLOSE -> OverlayStatus.RIGHT_WINK_TRIGGERED
                        WinkAction.LEFT_SHARE_OR_CLOSE -> OverlayStatus.LEFT_WINK_TRIGGERED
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
                    eyeOpenScore = eyeOpenScore
                )

                evaluation.triggeredScroll?.let { direction ->
                    if (learner.onScrollTriggered(nowMs, direction, evaluation.deltaPitchDeg)) {
                        applyAdaptiveThresholds()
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

    private fun computeCombinedPitchAndGaze(face: Face): Float {
        val headPitch = face.headEulerAngleX
        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val noseBase = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        val faceHeight = face.boundingBox.height().toFloat().coerceAtLeast(1f)

        val gazeBoost = if (leftEye != null && rightEye != null && noseBase != null) {
            val eyeMidY = (leftEye.y + rightEye.y) * 0.5f
            val ratio = (noseBase.y - eyeMidY) / faceHeight
            ((0.22f - ratio) * 18f).coerceIn(-4.5f, 4.5f)
        } else {
            0f
        }

        return headPitch + gazeBoost
    }

    fun close() {
        runCatching { faceDetector.close() }
    }

    companion object {
        private const val TAG = "FaceGazeAnalyzer"
    }
}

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

/**
 * Finite-state machine for single-gesture vertical head/gaze scrolling:
 * - 1 deliberate movement UP -> Scroll Up
 * - 1 deliberate movement DOWN -> Scroll Down
 *
 * Maintains a 2000ms rolling baseline of the user's neutral posture so the detector
 * adapts seamlessly whether sitting, standing, or lying down, and waits for cooldown +
 * return toward neutral (or posture settling) before arming the next trigger.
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
    var cooldownMs: Long = GazeSettings.DEFAULT_COOLDOWN_MS

    private var lastTriggerMs: Long = -10_000L
    private var lastTriggeredDirection: ScrollDirection? = null
    private var lastEvaluatedPitch: Float? = null
    private var currentBaselineDeg: Float = 0f

    fun reset() {
        baselineSamples.clear()
        state = GestureState.IDLE
        lastTriggerMs = -10_000L
        lastTriggeredDirection = null
        lastEvaluatedPitch = null
        currentBaselineDeg = 0f
    }

    fun evaluate(
        timestampMs: Long,
        combinedPitchDeg: Float,
        eyesOpenAvg: Float
    ): GestureEvaluation {
        // Ignore frames where both eyes are tightly shut (blink) so blinks don't skew pitch/baseline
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

        val threshold = angleThresholdDeg.coerceAtLeast(3.0f)
        val returnBand = threshold * 0.50f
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
                    if (delta >= threshold) {
                        state = GestureState.TRIGGER_SCROLL_UP
                        lastTriggerMs = timestampMs
                        lastTriggeredDirection = ScrollDirection.UP
                        triggered = ScrollDirection.UP
                    } else if (delta <= -threshold) {
                        state = GestureState.TRIGGER_SCROLL_DOWN
                        lastTriggerMs = timestampMs
                        lastTriggeredDirection = ScrollDirection.DOWN
                        triggered = ScrollDirection.DOWN
                    } else {
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    }
                } else if (isSteady && abs(delta) < threshold * 0.7f) {
                    recordBaselineSample(timestampMs, combinedPitchDeg)
                }
            }

            GestureState.COOLDOWN_RETURN -> {
                if (!inCooldown) {
                    if (abs(delta) <= returnBand) {
                        state = GestureState.IDLE
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    } else if (isSteady) {
                        // User held a new resting posture (e.g., leaned back / lay down):
                        // gradually adapt baseline instead of firing repeatedly.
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
    private val onScrollGestureDetected: (ScrollDirection) -> Unit
) : ImageAnalysis.Analyzer {

    private val stateMachine = GestureStateMachine()

    @Volatile
    var isPaused: Boolean = false
        set(value) {
            field = value
            if (value) {
                stateMachine.reset()
            }
        }

    fun updateSettings(settings: GazeSettings) {
        stateMachine.angleThresholdDeg = settings.angleSensitivityDeg
        stateMachine.cooldownMs = settings.cooldownMs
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

                val evaluation = stateMachine.evaluate(
                    timestampMs = nowMs,
                    combinedPitchDeg = combinedPitch,
                    eyesOpenAvg = eyeOpenScore
                )

                GazeEngineBus.updateFrameTelemetry(
                    status = evaluation.overlayStatus,
                    currentPitchDeg = combinedPitch,
                    baselinePitchDeg = evaluation.baselinePitchDeg,
                    deltaPitchDeg = evaluation.deltaPitchDeg,
                    eyeOpenScore = eyeOpenScore
                )

                evaluation.triggeredScroll?.let { direction ->
                    GazeEngineBus.recordScrollTriggered(direction)
                    onScrollGestureDetected(direction)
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

    /**
     * Combines vertical head pitch (headEulerAngleX) with normalized eye-to-nose vertical
     * landmark geometry so subtle upward/downward gaze tilts reinforce the primary head pitch.
     */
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

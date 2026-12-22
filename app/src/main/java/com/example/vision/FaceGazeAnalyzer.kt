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
    FIRST_PULSE_UP,
    WAIT_SECOND_UP,
    TRIGGER_SCROLL_UP,
    FIRST_PULSE_DOWN,
    WAIT_SECOND_DOWN,
    TRIGGER_SCROLL_DOWN
}

data class GestureEvaluation(
    val state: GestureState,
    val overlayStatus: OverlayStatus,
    val triggeredScroll: ScrollDirection?,
    val baselinePitchDeg: Float,
    val deltaPitchDeg: Float
)

/**
 * Pure finite-state machine for double-nod / gaze-pitch gesture recognition.
 *
 * Maintains a 2000ms rolling baseline of the user's neutral posture so the detector
 * adapts seamlessly whether the user is sitting, standing, or lying down.
 */
class GestureStateMachine(
    private val baselineWindowMs: Long = 2000L,
    private val triggerFeedbackDurationMs: Long = 650L
) {
    private data class PitchSample(val timestampMs: Long, val pitchDeg: Float)

    private val baselineSamples = ArrayDeque<PitchSample>()

    var state: GestureState = GestureState.IDLE
        private set

    var angleThresholdDeg: Float = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
    var doubleGestureWindowMs: Long = GazeSettings.DEFAULT_DOUBLE_GESTURE_WINDOW_MS
    var cooldownMs: Long = GazeSettings.DEFAULT_COOLDOWN_MS

    private var gestureStartMs: Long = 0L
    private var lastTriggerMs: Long = -10_000L
    private var lastEvaluatedPitch: Float? = null
    private var currentBaselineDeg: Float = 0f

    fun reset() {
        baselineSamples.clear()
        state = GestureState.IDLE
        gestureStartMs = 0L
        lastTriggerMs = -10_000L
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
        val returnBand = threshold * 0.45f
        val delta = combinedPitchDeg - currentBaselineDeg
        val inCooldown = (timestampMs - lastTriggerMs) < cooldownMs
        val prevPitch = lastEvaluatedPitch ?: combinedPitchDeg
        val isSteady = abs(combinedPitchDeg - prevPitch) < 1.8f
        lastEvaluatedPitch = combinedPitchDeg

        var triggered: ScrollDirection? = null

        when (state) {
            GestureState.TRIGGER_SCROLL_UP, GestureState.TRIGGER_SCROLL_DOWN -> {
                // Immediately transition back to IDLE after emitting trigger frame
                state = GestureState.IDLE
            }

            GestureState.IDLE -> {
                if (!inCooldown) {
                    if (delta >= threshold) {
                        state = GestureState.FIRST_PULSE_UP
                        gestureStartMs = timestampMs
                    } else if (delta <= -threshold) {
                        state = GestureState.FIRST_PULSE_DOWN
                        gestureStartMs = timestampMs
                    } else {
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    }
                } else if (isSteady && abs(delta) < threshold * 0.7f) {
                    recordBaselineSample(timestampMs, combinedPitchDeg)
                }
            }

            GestureState.FIRST_PULSE_UP -> {
                if (timestampMs - gestureStartMs > doubleGestureWindowMs) {
                    // User held the new posture instead of returning: treat as posture shift
                    state = GestureState.IDLE
                    if (isSteady) {
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    }
                } else if (delta <= -threshold) {
                    state = GestureState.IDLE
                } else if (delta <= returnBand) {
                    state = GestureState.WAIT_SECOND_UP
                }
            }

            GestureState.WAIT_SECOND_UP -> {
                if (timestampMs - gestureStartMs > doubleGestureWindowMs) {
                    state = GestureState.IDLE
                } else if (delta >= threshold) {
                    state = GestureState.TRIGGER_SCROLL_UP
                    lastTriggerMs = timestampMs
                    triggered = ScrollDirection.UP
                } else if (delta <= -threshold) {
                    state = GestureState.IDLE
                }
            }

            GestureState.FIRST_PULSE_DOWN -> {
                if (timestampMs - gestureStartMs > doubleGestureWindowMs) {
                    state = GestureState.IDLE
                    if (isSteady) {
                        recordBaselineSample(timestampMs, combinedPitchDeg)
                    }
                } else if (delta >= threshold) {
                    state = GestureState.IDLE
                } else if (delta >= -returnBand) {
                    state = GestureState.WAIT_SECOND_DOWN
                }
            }

            GestureState.WAIT_SECOND_DOWN -> {
                if (timestampMs - gestureStartMs > doubleGestureWindowMs) {
                    state = GestureState.IDLE
                } else if (delta <= -threshold) {
                    state = GestureState.TRIGGER_SCROLL_DOWN
                    lastTriggerMs = timestampMs
                    triggered = ScrollDirection.DOWN
                } else if (delta >= threshold) {
                    state = GestureState.IDLE
                }
            }
        }

        // Adapt baseline slowly if user settled in a new angle while in IDLE
        if (state == GestureState.IDLE && isSteady && abs(delta) >= threshold && !inCooldown) {
            recordBaselineSample(timestampMs, combinedPitchDeg)
        }

        val overlayStatus = when {
            triggered == ScrollDirection.UP -> OverlayStatus.SCROLL_UP_TRIGGERED
            triggered == ScrollDirection.DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
            else -> statusForState(timestampMs)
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
            return when (state) {
                GestureState.TRIGGER_SCROLL_UP -> OverlayStatus.SCROLL_UP_TRIGGERED
                GestureState.TRIGGER_SCROLL_DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
                else -> GazeEngineBus.telemetry.value.lastDirection?.let {
                    if (it == ScrollDirection.UP) OverlayStatus.SCROLL_UP_TRIGGERED
                    else OverlayStatus.SCROLL_DOWN_TRIGGERED
                } ?: OverlayStatus.ACTIVE_FACE
            }
        }
        return when (state) {
            GestureState.WAIT_SECOND_UP -> OverlayStatus.WAITING_SECOND_UP
            GestureState.WAIT_SECOND_DOWN -> OverlayStatus.WAITING_SECOND_DOWN
            GestureState.TRIGGER_SCROLL_UP -> OverlayStatus.SCROLL_UP_TRIGGERED
            GestureState.TRIGGER_SCROLL_DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
            else -> OverlayStatus.ACTIVE_FACE
        }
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
        stateMachine.doubleGestureWindowMs = settings.doubleGestureWindowMs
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
            // Neutral eye-to-nose vertical fraction is ~0.22 of bounding box height.
            // Looking up shrinks eye-to-nose projected Y ratio; looking down increases it.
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

package com.example.vision

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ScrollDirection {
    UP,
    DOWN
}

enum class WinkAction {
    RIGHT_LIKE_OR_CLOSE,
    LEFT_SHARE_OR_CLOSE
}

enum class OverlayStatus {
    NO_FACE,
    ACTIVE_FACE,
    SCROLL_UP_TRIGGERED,
    SCROLL_DOWN_TRIGGERED,
    RIGHT_WINK_TRIGGERED,
    LEFT_WINK_TRIGGERED,
    PAUSED
}

data class GazeTelemetry(
    val overlayStatus: OverlayStatus = OverlayStatus.NO_FACE,
    val isServiceRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val currentPitchDeg: Float = 0f,
    val baselinePitchDeg: Float = 0f,
    val deltaPitchDeg: Float = 0f,
    val eyeOpenScore: Float = 1f,
    val scrollCount: Int = 0,
    val actionCount: Int = 0,
    val lastDirection: ScrollDirection? = null,
    val lastWinkAction: WinkAction? = null,
    val adaptiveProfile: AdaptiveProfile = AdaptiveProfile()
)

object GazeEngineBus {
    private val _telemetry = MutableStateFlow(GazeTelemetry())
    val telemetry: StateFlow<GazeTelemetry> = _telemetry.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _telemetry.update {
            if (!running) {
                it.copy(
                    isServiceRunning = false,
                    isPaused = false,
                    overlayStatus = OverlayStatus.NO_FACE,
                    currentPitchDeg = 0f,
                    deltaPitchDeg = 0f
                )
            } else {
                it.copy(
                    isServiceRunning = true,
                    overlayStatus = if (it.isPaused) OverlayStatus.PAUSED else OverlayStatus.NO_FACE
                )
            }
        }
    }

    fun setPaused(paused: Boolean) {
        _telemetry.update {
            it.copy(
                isPaused = paused,
                overlayStatus = if (paused) OverlayStatus.PAUSED else OverlayStatus.NO_FACE
            )
        }
    }

    fun togglePaused(): Boolean {
        var nowPaused = false
        _telemetry.update {
            nowPaused = !it.isPaused
            it.copy(
                isPaused = nowPaused,
                overlayStatus = if (nowPaused) OverlayStatus.PAUSED else OverlayStatus.NO_FACE
            )
        }
        return nowPaused
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _telemetry.update { it.copy(isAccessibilityConnected = connected) }
    }

    fun updateFrameTelemetry(
        status: OverlayStatus,
        currentPitchDeg: Float,
        baselinePitchDeg: Float,
        deltaPitchDeg: Float,
        eyeOpenScore: Float
    ) {
        _telemetry.update { current ->
            val effectiveStatus = if (current.isPaused) OverlayStatus.PAUSED else status
            current.copy(
                overlayStatus = effectiveStatus,
                currentPitchDeg = currentPitchDeg,
                baselinePitchDeg = baselinePitchDeg,
                deltaPitchDeg = deltaPitchDeg,
                eyeOpenScore = eyeOpenScore
            )
        }
    }

    fun recordScrollTriggered(direction: ScrollDirection) {
        _telemetry.update { current ->
            current.copy(
                overlayStatus = if (direction == ScrollDirection.UP) {
                    OverlayStatus.SCROLL_UP_TRIGGERED
                } else {
                    OverlayStatus.SCROLL_DOWN_TRIGGERED
                },
                scrollCount = current.scrollCount + 1,
                lastDirection = direction
            )
        }
    }

    fun recordWinkTriggered(action: WinkAction) {
        _telemetry.update { current ->
            current.copy(
                overlayStatus = if (action == WinkAction.RIGHT_LIKE_OR_CLOSE) {
                    OverlayStatus.RIGHT_WINK_TRIGGERED
                } else {
                    OverlayStatus.LEFT_WINK_TRIGGERED
                },
                actionCount = current.actionCount + 1,
                lastWinkAction = action
            )
        }
    }

    fun updateAdaptiveProfile(profile: AdaptiveProfile) {
        _telemetry.update { it.copy(adaptiveProfile = profile) }
    }
}

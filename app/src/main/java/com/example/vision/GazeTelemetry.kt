package com.example.vision

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ScrollDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT;

    fun opposite(): ScrollDirection = when (this) {
        UP -> DOWN
        DOWN -> UP
        LEFT -> RIGHT
        RIGHT -> LEFT
    }
}

enum class WinkAction {
    RIGHT_LIKE_OR_CLOSE,
    LEFT_CLICK_OR_CLOSE
}

enum class OverlayStatus {
    NO_FACE,
    ACTIVE_FACE,
    SCROLL_UP_TRIGGERED,
    SCROLL_DOWN_TRIGGERED,
    SCROLL_LEFT_TRIGGERED,
    SCROLL_RIGHT_TRIGGERED,
    RIGHT_WINK_TRIGGERED,
    LEFT_WINK_TRIGGERED,
    PAUSED
}

enum class DevicePosture(val labelPt: String) {
    VERT_MAO("Na mão"),
    INCLINADO("Inclinado"),
    DEITADO_SUPINO("Deitado"),
    DEITADO_LATERAL("De lado"),
    MESA_PLANO("Na mesa")
}

enum class AppCategory(val labelPt: String) {
    VIDEO("Vídeo/Reels"),
    SOCIAL("Rede Social"),
    LEITURA_WEB("Leitura/Web"),
    GERAL("Uso Geral")
}

enum class EnvironmentMode(val labelPt: String) {
    PADRAO_ESTAVEL("Ambiente estável"),
    ESTACIONARIO_VIDEO("Foco em vídeo"),
    ESTACIONARIO_LEITURA("Modo leitura"),
    NOTURNO_REPOUSO("Repouso/Pouca luz"),
    EM_MOVIMENTO("Em movimento")
}

data class CameraImageSignals(
    val ambientLuma: Float = 0.55f,
    val sceneMotionEnergy: Float = 0f,
    val centerContrast: Float = 0.5f,
    val faceDistanceScore: Float = 0.35f,
    val headRollDeg: Float = 0f,
    val angularVelocityDegPerSec: Float = 0f,
    val intentConfidence: Float = 0f,
    val irisTrackingActive: Boolean = false,
    val irisConfidence: Float = 0f,
    val rawGazeFeatureX: Float = 0f,
    val rawGazeFeatureY: Float = 0f
)

data class WifiContextSnapshot(
    val wifiEnabled: Boolean = false,
    val wifiConnected: Boolean = false,
    val transportLabel: String = "Offline",
    val rssiDbm: Int = -127,
    val frequencyMhz: Int = 0,
    val linkSpeedMbps: Int = 0,
    val signalStability: Float = 1.0f
)

data class DeviceSensorSnapshot(
    val posture: DevicePosture = DevicePosture.VERT_MAO,
    val handMotionJitter: Float = 0f,
    val hardwareLux: Float = -1f
)

data class BehavioralContextSnapshot(
    val activePackage: String = "",
    val appCategory: AppCategory = AppCategory.GERAL,
    val manualCorrectionsCount: Int = 0,
    val manualScrollsObserved: Int = 0,
    val lastCorrectionLabel: String = "",
    val averageDwellMs: Long = 0L
)

enum class ManualCorrectionType {
    OPPOSITE_MANUAL_SCROLL,
    MISSED_INTENT_MANUAL_SCROLL,
    BACK_OR_UNDO_AFTER_CLICK
}

data class GazeTelemetry(
    val overlayStatus: OverlayStatus = OverlayStatus.NO_FACE,
    val isServiceRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isAccessibilityConnected: Boolean = false,
    val currentPitchDeg: Float = 0f,
    val baselinePitchDeg: Float = 0f,
    val deltaPitchDeg: Float = 0f,
    val deltaYawDeg: Float = 0f,
    val gazeNormX: Float = 0.5f,
    val gazeNormY: Float = 0.5f,
    val lastTapNormX: Float? = null,
    val lastTapNormY: Float? = null,
    val tapSequenceId: Long = 0L,
    val eyeOpenScore: Float = 1f,
    val scrollCount: Int = 0,
    val actionCount: Int = 0,
    val lastDirection: ScrollDirection? = null,
    val lastWinkAction: WinkAction? = null,
    val adaptiveProfile: AdaptiveProfile = AdaptiveProfile(),
    val cameraSignals: CameraImageSignals = CameraImageSignals(),
    val wifiContext: WifiContextSnapshot = WifiContextSnapshot(),
    val deviceSensors: DeviceSensorSnapshot = DeviceSensorSnapshot(),
    val behavioralContext: BehavioralContextSnapshot = BehavioralContextSnapshot(),
    val environmentMode: EnvironmentMode = EnvironmentMode.PADRAO_ESTAVEL
)

object GazeEngineBus {
    private val _telemetry = MutableStateFlow(GazeTelemetry())
    val telemetry: StateFlow<GazeTelemetry> = _telemetry.asStateFlow()

    @Volatile
    var onManualCorrectionListener: ((ManualCorrectionType, ScrollDirection?, String) -> Unit)? = null

    fun setServiceRunning(running: Boolean) {
        _telemetry.update {
            if (!running) {
                it.copy(
                    isServiceRunning = false,
                    isPaused = false,
                    overlayStatus = OverlayStatus.NO_FACE,
                    currentPitchDeg = 0f,
                    deltaPitchDeg = 0f,
                    deltaYawDeg = 0f,
                    gazeNormX = 0.5f,
                    gazeNormY = 0.5f
                )
            } else {
                it.copy(
                    isServiceRunning = true,
                    overlayStatus = if (it.isPaused) OverlayStatus.PAUSED else OverlayStatus.NO_FACE
                )
            }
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
        deltaYawDeg: Float,
        gazeNormX: Float,
        gazeNormY: Float,
        eyeOpenScore: Float,
        cameraSignals: CameraImageSignals? = null
    ) {
        _telemetry.update { current ->
            val effectiveStatus = if (current.isPaused) OverlayStatus.PAUSED else status
            val nextCamera = cameraSignals ?: current.cameraSignals
            val env = classifyEnvironment(
                camera = nextCamera,
                wifi = current.wifiContext,
                sensors = current.deviceSensors,
                behavioral = current.behavioralContext
            )
            current.copy(
                overlayStatus = effectiveStatus,
                currentPitchDeg = currentPitchDeg,
                baselinePitchDeg = baselinePitchDeg,
                deltaPitchDeg = deltaPitchDeg,
                deltaYawDeg = deltaYawDeg,
                gazeNormX = gazeNormX,
                gazeNormY = gazeNormY,
                eyeOpenScore = eyeOpenScore,
                cameraSignals = nextCamera,
                environmentMode = env
            )
        }
    }

    fun updateDeviceAndWifiContext(
        wifi: WifiContextSnapshot,
        sensors: DeviceSensorSnapshot
    ) {
        _telemetry.update { current ->
            val env = classifyEnvironment(
                camera = current.cameraSignals,
                wifi = wifi,
                sensors = sensors,
                behavioral = current.behavioralContext
            )
            current.copy(
                wifiContext = wifi,
                deviceSensors = sensors,
                environmentMode = env
            )
        }
    }

    fun updateActiveAppContext(packageName: String, category: AppCategory) {
        _telemetry.update { current ->
            val nextBeh = current.behavioralContext.copy(
                activePackage = packageName,
                appCategory = category
            )
            val env = classifyEnvironment(
                camera = current.cameraSignals,
                wifi = current.wifiContext,
                sensors = current.deviceSensors,
                behavioral = nextBeh
            )
            current.copy(
                behavioralContext = nextBeh,
                environmentMode = env
            )
        }
    }

    fun recordManualScrollObserved() {
        _telemetry.update { current ->
            current.copy(
                behavioralContext = current.behavioralContext.copy(
                    manualScrollsObserved = current.behavioralContext.manualScrollsObserved + 1
                )
            )
        }
    }

    fun recordManualCorrection(
        type: ManualCorrectionType,
        direction: ScrollDirection?,
        label: String
    ) {
        _telemetry.update { current ->
            current.copy(
                behavioralContext = current.behavioralContext.copy(
                    manualCorrectionsCount = current.behavioralContext.manualCorrectionsCount + 1,
                    lastCorrectionLabel = label
                )
            )
        }
        onManualCorrectionListener?.invoke(type, direction, label)
    }

    fun recordScrollTriggered(direction: ScrollDirection) {
        _telemetry.update { current ->
            val status = when (direction) {
                ScrollDirection.UP -> OverlayStatus.SCROLL_UP_TRIGGERED
                ScrollDirection.DOWN -> OverlayStatus.SCROLL_DOWN_TRIGGERED
                ScrollDirection.LEFT -> OverlayStatus.SCROLL_LEFT_TRIGGERED
                ScrollDirection.RIGHT -> OverlayStatus.SCROLL_RIGHT_TRIGGERED
            }
            current.copy(
                overlayStatus = status,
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

    fun recordHeatmapClick(normX: Float, normY: Float) {
        _telemetry.update { current ->
            current.copy(
                lastTapNormX = normX.coerceIn(0f, 1f),
                lastTapNormY = normY.coerceIn(0f, 1f),
                tapSequenceId = current.tapSequenceId + 1L
            )
        }
    }

    fun updateAdaptiveProfile(profile: AdaptiveProfile) {
        _telemetry.update { it.copy(adaptiveProfile = profile) }
    }

    fun classifyEnvironment(
        camera: CameraImageSignals,
        wifi: WifiContextSnapshot,
        sensors: DeviceSensorSnapshot,
        behavioral: BehavioralContextSnapshot
    ): EnvironmentMode {
        val unstableWifi = wifi.wifiConnected && wifi.signalStability < 0.55f
        if (sensors.handMotionJitter > 1.25f || camera.sceneMotionEnergy > 0.14f || unstableWifi) {
            return EnvironmentMode.EM_MOVIMENTO
        }
        val isDark = camera.ambientLuma < 0.28f || (sensors.hardwareLux in 0f..18f)
        if (isDark || sensors.posture == DevicePosture.DEITADO_SUPINO || sensors.posture == DevicePosture.DEITADO_LATERAL) {
            return EnvironmentMode.NOTURNO_REPOUSO
        }
        return when (behavioral.appCategory) {
            AppCategory.VIDEO, AppCategory.SOCIAL -> EnvironmentMode.ESTACIONARIO_VIDEO
            AppCategory.LEITURA_WEB -> EnvironmentMode.ESTACIONARIO_LEITURA
            AppCategory.GERAL -> EnvironmentMode.PADRAO_ESTAVEL
        }
    }
}

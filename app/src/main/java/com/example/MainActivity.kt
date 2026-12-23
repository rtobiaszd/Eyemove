package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.GazeSettings
import com.example.service.FloatingOverlayService
import com.example.ui.GazeMainUiState
import com.example.ui.MainViewModel
import com.example.ui.theme.GazeScrollTheme
import com.example.vision.CalibrationTargetSample
import com.example.vision.EyeCalibrationMatrix
import com.example.vision.FaceGazeAnalyzer
import com.example.vision.GazeCalibrationFitter
import com.example.vision.GazeEngineBus
import com.example.vision.OverlayStatus
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        setContent {
            GazeScrollTheme {
                GazeScrollApp(
                    onStartBackgroundService = {
                        val serviceIntent = Intent(this, FloatingOverlayService::class.java)
                        ContextCompat.startForegroundService(this, serviceIntent)
                        moveTaskToBack(true)
                    },
                    onStopBackgroundService = {
                        stopService(Intent(this, FloatingOverlayService::class.java))
                    }
                )
            }
        }
    }
}

@Composable
fun GazeScrollApp(
    onStartBackgroundService: () -> Unit,
    onStopBackgroundService: () -> Unit,
    viewModel: MainViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
    }

    val openOverlaySettings = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        context.startActivity(intent)
    }

    val openAccessibilitySettings = {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        context.startActivity(intent)
    }

    var showCalibration by remember { mutableStateOf(false) }

    GazeScrollScreen(
        uiState = uiState,
        onRequestCamera = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        onRequestOverlay = openOverlaySettings,
        onRequestAccessibility = openAccessibilitySettings,
        onAngleChanged = viewModel::onAngleSensitivityChanged,
        onScrollDurationChanged = viewModel::onScrollDurationChanged,
        onCooldownChanged = viewModel::onCooldownChanged,
        onPointerGainChanged = viewModel::onGazePointerGainChanged,
        onWinkActionsChanged = viewModel::onWinkActionsEnabledChanged,
        onSwapEyesChanged = viewModel::onSwapEyesChanged,
        onAdaptiveLearningChanged = viewModel::onAdaptiveLearningChanged,
        onHorizontalScrollChanged = viewModel::onHorizontalScrollChanged,
        onHeatmapOverlayChanged = viewModel::onHeatmapOverlayChanged,
        onStartCalibration = {
            if (uiState.permissions.hasCamera) {
                showCalibration = true
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        },
        onResetAdaptiveLearning = viewModel::resetAdaptiveProfile,
        onResetDefaults = viewModel::resetDefaults,
        onTogglePause = {
            val toggleIntent = Intent(context, FloatingOverlayService::class.java).apply {
                action = FloatingOverlayService.ACTION_TOGGLE_PAUSE
            }
            context.startService(toggleIntent)
        },
        onStartBackground = {
            when {
                !uiState.permissions.hasCamera -> cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                !uiState.permissions.hasOverlay -> openOverlaySettings()
                !uiState.permissions.hasAccessibility -> openAccessibilitySettings()
                else -> onStartBackgroundService()
            }
        },
        onStopBackground = onStopBackgroundService
    )

    if (showCalibration) {
        EyeMouseCalibrationOverlay(
            isServiceRunning = uiState.telemetry.isServiceRunning,
            onCancel = { showCalibration = false },
            onCalibrationComplete = { matrix ->
                viewModel.saveEyeCalibration(matrix)
                showCalibration = false
            }
        )
    }
}

@Composable
fun GazeScrollScreen(
    uiState: GazeMainUiState,
    onRequestCamera: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onAngleChanged: (Float) -> Unit,
    onScrollDurationChanged: (Long) -> Unit,
    onCooldownChanged: (Long) -> Unit,
    onPointerGainChanged: (Float) -> Unit,
    onWinkActionsChanged: (Boolean) -> Unit,
    onSwapEyesChanged: (Boolean) -> Unit,
    onAdaptiveLearningChanged: (Boolean) -> Unit,
    onHorizontalScrollChanged: (Boolean) -> Unit,
    onHeatmapOverlayChanged: (Boolean) -> Unit,
    onStartCalibration: () -> Unit,
    onResetAdaptiveLearning: () -> Unit,
    onResetDefaults: () -> Unit,
    onTogglePause: () -> Unit,
    onStartBackground: () -> Unit,
    onStopBackground: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            BottomControlDock(
                uiState = uiState,
                onTogglePause = onTogglePause,
                onStartBackground = onStartBackground,
                onStopBackground = onStopBackground
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                MinimalHeader(uiState = uiState)

                HorizonCard(
                    uiState = uiState,
                    onStartCalibration = onStartCalibration
                )

                ContextSignalsCard(uiState = uiState)

                PermissionsCard(
                    uiState = uiState,
                    onRequestCamera = onRequestCamera,
                    onRequestOverlay = onRequestOverlay,
                    onRequestAccessibility = onRequestAccessibility
                )

                CalibrationCard(
                    settings = uiState.settings,
                    adaptiveProfile = uiState.adaptiveProfile,
                    onAngleChanged = onAngleChanged,
                    onScrollDurationChanged = onScrollDurationChanged,
                    onCooldownChanged = onCooldownChanged,
                    onPointerGainChanged = onPointerGainChanged,
                    onWinkActionsChanged = onWinkActionsChanged,
                    onSwapEyesChanged = onSwapEyesChanged,
                    onAdaptiveLearningChanged = onAdaptiveLearningChanged,
                    onHorizontalScrollChanged = onHorizontalScrollChanged,
                    onHeatmapOverlayChanged = onHeatmapOverlayChanged,
                    onResetAdaptiveLearning = onResetAdaptiveLearning,
                    onResetDefaults = onResetDefaults
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun MinimalHeader(uiState: GazeMainUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.app_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Text(
                text = if (uiState.telemetry.scrollCount > 0) {
                    "${uiState.telemetry.scrollCount}×"
                } else {
                    stringResource(R.string.offline_badge)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun HorizonCard(
    uiState: GazeMainUiState,
    onStartCalibration: () -> Unit
) {
    val telemetry = uiState.telemetry
    val statusColor by animateColorAsState(
        targetValue = when {
            !telemetry.isServiceRunning -> MaterialTheme.colorScheme.primary
            telemetry.overlayStatus == OverlayStatus.ACTIVE_FACE -> MaterialTheme.colorScheme.secondary
            telemetry.overlayStatus == OverlayStatus.RIGHT_WINK_TRIGGERED -> MaterialTheme.colorScheme.tertiary
            telemetry.overlayStatus == OverlayStatus.LEFT_WINK_TRIGGERED -> MaterialTheme.colorScheme.primary
            telemetry.overlayStatus == OverlayStatus.SCROLL_UP_TRIGGERED ||
                telemetry.overlayStatus == OverlayStatus.SCROLL_DOWN_TRIGGERED ||
                telemetry.overlayStatus == OverlayStatus.SCROLL_LEFT_TRIGGERED ||
                telemetry.overlayStatus == OverlayStatus.SCROLL_RIGHT_TRIGGERED -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(),
        label = "status_color"
    )

    val statusText = when {
        !telemetry.isServiceRunning -> "Pronto • toque em Iniciar"
        telemetry.overlayStatus == OverlayStatus.ACTIVE_FACE -> {
            if (telemetry.cameraSignals.irisTrackingActive) {
                "Rastreamento ocular ativo (íris + cabeça)"
            } else {
                "Monitorando rosto e mapa de calor"
            }
        }
        telemetry.overlayStatus == OverlayStatus.SCROLL_UP_TRIGGERED -> "Rolou para cima ↑"
        telemetry.overlayStatus == OverlayStatus.SCROLL_DOWN_TRIGGERED -> "Rolou para baixo ↓"
        telemetry.overlayStatus == OverlayStatus.SCROLL_LEFT_TRIGGERED -> "Rolou para esquerda ←"
        telemetry.overlayStatus == OverlayStatus.SCROLL_RIGHT_TRIGGERED -> "Rolou para direita →"
        telemetry.overlayStatus == OverlayStatus.RIGHT_WINK_TRIGGERED -> "Piscada direita • Clique executado"
        telemetry.overlayStatus == OverlayStatus.LEFT_WINK_TRIGGERED -> "Piscada esquerda • Clique executado"
        telemetry.overlayStatus == OverlayStatus.PAUSED -> "Pausado"
        else -> "Posicione o rosto na câmera…"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Text(
                    text = if (telemetry.isServiceRunning) {
                        if (telemetry.cameraSignals.irisTrackingActive) {
                            "Íris ${(telemetry.cameraSignals.irisConfidence * 100).roundToInt()}%"
                        } else {
                            "X ${String.format("%+.0f", telemetry.deltaYawDeg)}° • Y ${String.format("%+.0f", telemetry.deltaPitchDeg)}°"
                        }
                    } else if (uiState.adaptiveProfile.isEyeMouseCalibrated) {
                        "Calibrado ✓"
                    } else {
                        "Base 2s"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            MinimalHorizonGauge(
                isServiceRunning = telemetry.isServiceRunning,
                deltaPitchDeg = telemetry.deltaPitchDeg,
                deltaYawDeg = telemetry.deltaYawDeg,
                thresholdDeg = uiState.settings.angleSensitivityDeg,
                accentColor = statusColor
            )

            OutlinedButton(
                onClick = onStartCalibration,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("calibrate_eye_mouse_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.btn_calibrate_eye_mouse))
            }
        }
    }
}

@Composable
private fun ContextSignalsCard(uiState: GazeMainUiState) {
    val telemetry = uiState.telemetry
    val profile = uiState.adaptiveProfile
    val cam = telemetry.cameraSignals
    val wifi = telemetry.wifiContext
    val sensors = telemetry.deviceSensors
    val beh = telemetry.behavioralContext

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.context_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = telemetry.environmentMode.labelPt,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignalMiniTile(
                    label = "Câmera & Luz",
                    value = "${(cam.ambientLuma * 100).roundToInt()}% • ${String.format("%+.0f", cam.headRollDeg)}°",
                    modifier = Modifier.weight(1f)
                )
                SignalMiniTile(
                    label = "Postura",
                    value = sensors.posture.labelPt,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SignalMiniTile(
                    label = "Wi-Fi Local",
                    value = if (wifi.wifiConnected && wifi.rssiDbm > -120) {
                        "${wifi.transportLabel} (${wifi.rssiDbm}dBm)"
                    } else {
                        wifi.transportLabel
                    },
                    modifier = Modifier.weight(1f)
                )
                SignalMiniTile(
                    label = "Comportamento",
                    value = "${beh.appCategory.labelPt} • ${profile.correctionCount} corr.",
                    modifier = Modifier.weight(1f)
                )
            }

            if (profile.lastCorrectionSummary.isNotBlank()) {
                Text(
                    text = "Última adaptação: ${profile.lastCorrectionSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun SignalMiniTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun MinimalHorizonGauge(
    isServiceRunning: Boolean,
    deltaPitchDeg: Float,
    deltaYawDeg: Float,
    thresholdDeg: Float,
    accentColor: Color
) {
    val infiniteTransition = rememberInfiniteTransition(label = "idle_scan")
    val idleSweep by infiniteTransition.animateFloat(
        initialValue = -0.25f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idle_sweep"
    )

    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val lineColor = MaterialTheme.colorScheme.outline
    val markerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(MaterialTheme.shapes.small)
            .background(trackColor)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midY = size.height / 2f
            val leftX = 8f
            val rightX = size.width - 8f
            val spanX = (rightX - leftX).coerceAtLeast(1f)
            val centerX = leftX + spanX * 0.5f

            drawLine(
                color = lineColor,
                start = Offset(leftX, midY),
                end = Offset(rightX, midY),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = lineColor,
                start = Offset(centerX, 4f),
                end = Offset(centerX, size.height - 4f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )

            val thresholdOffset = spanX * 0.32f
            drawLine(
                color = markerColor,
                start = Offset(centerX - thresholdOffset, midY - 9f),
                end = Offset(centerX - thresholdOffset, midY + 9f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = markerColor,
                start = Offset(centerX + thresholdOffset, midY - 9f),
                end = Offset(centerX + thresholdOffset, midY + 9f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )

            val normX = if (isServiceRunning) {
                (-deltaYawDeg / (thresholdDeg * 1.6f)).coerceIn(-1f, 1f)
            } else {
                idleSweep
            }
            val normY = if (isServiceRunning) {
                (-deltaPitchDeg / (thresholdDeg * 1.45f)).coerceIn(-1f, 1f)
            } else {
                0f
            }

            val indicatorX = centerX + normX * (spanX * 0.45f)
            val indicatorY = midY + normY * (size.height * 0.36f)

            drawCircle(
                color = accentColor.copy(alpha = 0.18f),
                radius = 14f,
                center = Offset(indicatorX, indicatorY)
            )
            drawCircle(
                color = accentColor,
                radius = 6.5f,
                center = Offset(indicatorX, indicatorY),
                style = Stroke(width = 3.5f)
            )
            drawCircle(
                color = accentColor,
                radius = 3.5f,
                center = Offset(indicatorX, indicatorY)
            )
        }
    }
}

@Composable
private fun PermissionsCard(
    uiState: GazeMainUiState,
    onRequestCamera: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        if (uiState.permissions.allGranted) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Permissões prontas (3/3)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        } else {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Permissões",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${uiState.permissions.completedCount}/3",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                PermissionRow(
                    title = stringResource(R.string.step_camera_title),
                    description = stringResource(R.string.step_camera_desc),
                    granted = uiState.permissions.hasCamera,
                    actionLabel = stringResource(R.string.btn_grant),
                    testTag = "permission_camera_button",
                    onAction = onRequestCamera
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

                PermissionRow(
                    title = stringResource(R.string.step_overlay_title),
                    description = stringResource(R.string.step_overlay_desc),
                    granted = uiState.permissions.hasOverlay,
                    actionLabel = stringResource(R.string.btn_open_settings),
                    testTag = "permission_overlay_button",
                    onAction = onRequestOverlay
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

                PermissionRow(
                    title = stringResource(R.string.step_accessibility_title),
                    description = stringResource(R.string.step_accessibility_desc),
                    granted = uiState.permissions.hasAccessibility,
                    actionLabel = stringResource(R.string.btn_open_settings),
                    testTag = "permission_accessibility_button",
                    onAction = onRequestAccessibility
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = stringResource(R.string.btn_granted),
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(22.dp)
            )
        } else {
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier.testTag(testTag),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(text = actionLabel)
            }
        }
    }
}

@Composable
private fun CalibrationCard(
    settings: GazeSettings,
    adaptiveProfile: com.example.vision.AdaptiveProfile,
    onAngleChanged: (Float) -> Unit,
    onScrollDurationChanged: (Long) -> Unit,
    onCooldownChanged: (Long) -> Unit,
    onPointerGainChanged: (Float) -> Unit,
    onWinkActionsChanged: (Boolean) -> Unit,
    onSwapEyesChanged: (Boolean) -> Unit,
    onAdaptiveLearningChanged: (Boolean) -> Unit,
    onHorizontalScrollChanged: (Boolean) -> Unit,
    onHeatmapOverlayChanged: (Boolean) -> Unit,
    onResetAdaptiveLearning: () -> Unit,
    onResetDefaults: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ajustes",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                TextButton(
                    onClick = onResetDefaults,
                    modifier = Modifier.testTag("reset_defaults_button")
                ) {
                    Text(stringResource(R.string.btn_reset_defaults))
                }
            }

            MinimalToggleRow(
                title = stringResource(R.string.toggle_adaptive_title),
                subtitle = if (adaptiveProfile.totalSamples > 0) {
                    "↑${String.format("%.1f", adaptiveProfile.upThresholdDeg)}° " +
                        "↓${String.format("%.1f", adaptiveProfile.downThresholdDeg)}° " +
                        "↔${String.format("%.1f", (adaptiveProfile.leftThresholdDeg + adaptiveProfile.rightThresholdDeg) * 0.5f)}° • " +
                        "${adaptiveProfile.correctionCount} correções / ${adaptiveProfile.confirmedGesturesCount} conf."
                } else {
                    stringResource(R.string.toggle_adaptive_desc)
                },
                checked = settings.adaptiveLearningEnabled,
                testTag = "switch_adaptive_learning",
                onCheckedChange = onAdaptiveLearningChanged
            )

            if (adaptiveProfile.totalSamples > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onResetAdaptiveLearning,
                        modifier = Modifier.testTag("reset_learning_button")
                    ) {
                        Text(stringResource(R.string.btn_reset_learning))
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalToggleRow(
                title = stringResource(R.string.toggle_horizontal_title),
                subtitle = stringResource(R.string.toggle_horizontal_desc),
                checked = settings.horizontalScrollEnabled,
                testTag = "switch_horizontal_scroll",
                onCheckedChange = onHorizontalScrollChanged
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalToggleRow(
                title = stringResource(R.string.toggle_heatmap_title),
                subtitle = stringResource(R.string.toggle_heatmap_desc),
                checked = settings.heatmapOverlayEnabled,
                testTag = "switch_heatmap_overlay",
                onCheckedChange = onHeatmapOverlayChanged
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalToggleRow(
                title = stringResource(R.string.toggle_wink_title),
                subtitle = stringResource(R.string.toggle_wink_desc),
                checked = settings.winkActionsEnabled,
                testTag = "switch_wink_actions",
                onCheckedChange = onWinkActionsChanged
            )

            if (settings.winkActionsEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.toggle_swap_eyes_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 12.dp)
                    )
                    Switch(
                        checked = settings.swapEyes,
                        onCheckedChange = onSwapEyesChanged,
                        modifier = Modifier.testTag("switch_swap_eyes")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalSlider(
                label = stringResource(R.string.slider_pointer_gain_title),
                valueLabel = "${String.format("%.2f", settings.gazePointerGain)}×",
                value = settings.gazePointerGain,
                valueRange = GazeSettings.MIN_POINTER_GAIN..GazeSettings.MAX_POINTER_GAIN,
                testTag = "slider_pointer_gain",
                onValueChange = onPointerGainChanged
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalSlider(
                label = stringResource(R.string.slider_angle_title),
                valueLabel = "${String.format("%.1f", settings.angleSensitivityDeg)}°",
                value = settings.angleSensitivityDeg,
                valueRange = GazeSettings.MIN_ANGLE_DEG..GazeSettings.MAX_ANGLE_DEG,
                testTag = "slider_angle_sensitivity",
                onValueChange = onAngleChanged
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalSlider(
                label = stringResource(R.string.slider_scroll_speed_title),
                valueLabel = "${settings.scrollDurationMs} ms",
                value = settings.scrollDurationMs.toFloat(),
                valueRange = GazeSettings.MIN_SCROLL_DURATION_MS.toFloat()..
                    GazeSettings.MAX_SCROLL_DURATION_MS.toFloat(),
                testTag = "slider_scroll_speed",
                onValueChange = { onScrollDurationChanged(it.roundToInt().toLong()) }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            MinimalSlider(
                label = stringResource(R.string.slider_cooldown_title),
                valueLabel = "${settings.cooldownMs} ms",
                value = settings.cooldownMs.toFloat(),
                valueRange = GazeSettings.MIN_COOLDOWN_MS.toFloat()..
                    GazeSettings.MAX_COOLDOWN_MS.toFloat(),
                testTag = "slider_gesture_cooldown",
                onValueChange = { onCooldownChanged(it.roundToInt().toLong()) }
            )
        }
    }
}

@Composable
private fun EyeMouseCalibrationOverlay(
    isServiceRunning: Boolean,
    onCancel: () -> Unit,
    onCalibrationComplete: (EyeCalibrationMatrix) -> Unit
) {
    BackHandler { onCancel() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val telemetry by GazeEngineBus.telemetry.collectAsStateWithLifecycle()

    val targets = remember {
        listOf(
            0.50f to 0.50f,
            0.16f to 0.18f,
            0.84f to 0.18f,
            0.16f to 0.80f,
            0.84f to 0.80f
        )
    }

    var currentIndex by remember { mutableIntStateOf(0) }
    var progressRatio by remember { mutableStateOf(0f) }
    val collectedSamples = remember { mutableStateListOf<CalibrationTargetSample>() }

    // Bind a temporary CameraX analyzer if background service isn't already running
    if (!isServiceRunning) {
        DisposableEffect(lifecycleOwner) {
            val executor = Executors.newSingleThreadExecutor()
            val analyzer = FaceGazeAnalyzer(
                onScrollGestureDetected = {},
                onWinkDetected = { _, _, _ -> }
            )
            var provider: ProcessCameraProvider? = null
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                runCatching {
                    val camProvider = future.get()
                    provider = camProvider
                    val selector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(640, 480),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(selector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .apply { setAnalyzer(executor, analyzer) }
                    camProvider.unbindAll()
                    camProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_FRONT_CAMERA,
                        analysis
                    )
                }
            }, ContextCompat.getMainExecutor(context))

            onDispose {
                runCatching { provider?.unbindAll() }
                runCatching { analyzer.close() }
                runCatching { executor.shutdown() }
            }
        }
    }

    LaunchedEffect(currentIndex) {
        if (currentIndex >= targets.size) return@LaunchedEffect
        progressRatio = 0f
        // Let eyes saccade to the new dot before sampling
        delay(420L)

        val (tx, ty) = targets[currentIndex]
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        val steps = 16
        for (i in 1..steps) {
            delay(55L)
            progressRatio = i / steps.toFloat()
            val cam = GazeEngineBus.telemetry.value.cameraSignals
            xs.add(cam.rawGazeFeatureX)
            ys.add(cam.rawGazeFeatureY)
        }

        val meanX = if (xs.isNotEmpty()) xs.average().toFloat() else 0f
        val meanY = if (ys.isNotEmpty()) ys.average().toFloat() else 0f
        collectedSamples.add(
            CalibrationTargetSample(
                targetNormX = tx,
                targetNormY = ty,
                rawFeatureX = meanX,
                rawFeatureY = meanY
            )
        )

        if (currentIndex + 1 < targets.size) {
            currentIndex++
        } else {
            val matrix = GazeCalibrationFitter.fit(collectedSamples.toList())
                ?: EyeCalibrationMatrix(isCalibrated = true)
            onCalibrationComplete(matrix)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val (targetX, targetY) = targets[currentIndex.coerceIn(0, targets.lastIndex)]

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Ponto ${currentIndex + 1} de ${targets.size}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.calibration_instruction),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = if (telemetry.cameraSignals.irisTrackingActive) {
                        "Íris detectada (${(telemetry.cameraSignals.irisConfidence * 100).roundToInt()}%)"
                    } else {
                        "Centralize o rosto na câmera frontal…"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            // Live target dot
            val dotSize = 48.dp
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (targetX * widthPx - 24.dp.toPx()).roundToInt(),
                            y = (targetY * heightPx - 24.dp.toPx()).roundToInt()
                        )
                    }
                    .size(dotSize),
                contentAlignment = Alignment.Center
            ) {
                val primaryColor = MaterialTheme.colorScheme.primary
                val trackColor = MaterialTheme.colorScheme.outline
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(color = trackColor, style = Stroke(width = 6f))
                    drawArc(
                        color = primaryColor,
                        startAngle = -90f,
                        sweepAngle = 360f * progressRatio,
                        useCenter = false,
                        style = Stroke(width = 8f, cap = StrokeCap.Round)
                    )
                    drawCircle(color = primaryColor, radius = 14f)
                }
            }

            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
                    .testTag("cancel_calibration_button")
            ) {
                Text(stringResource(R.string.calibration_cancel))
            }
        }
    }
}

@Composable
private fun MinimalToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun MinimalSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

@Composable
private fun BottomControlDock(
    uiState: GazeMainUiState,
    onTogglePause: () -> Unit,
    onStartBackground: () -> Unit,
    onStopBackground: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!uiState.permissions.allGranted) {
                    Text(
                        text = stringResource(R.string.permissions_required_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (uiState.telemetry.isServiceRunning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onTogglePause,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("toggle_pause_button"),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(
                                imageVector = if (uiState.telemetry.isPaused) {
                                    Icons.Rounded.PlayArrow
                                } else {
                                    Icons.Rounded.Pause
                                },
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(
                                    if (uiState.telemetry.isPaused) {
                                        R.string.action_resume
                                    } else {
                                        R.string.action_pause
                                    }
                                )
                            )
                        }

                        OutlinedButton(
                            onClick = onStopBackground,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("stop_background_button"),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(imageVector = Icons.Rounded.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.btn_stop_background))
                        }
                    }
                } else {
                    Button(
                        onClick = onStartBackground,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("start_background_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (uiState.permissions.allGranted) {
                                stringResource(R.string.btn_start_background)
                            } else {
                                "Conceder Permissão (${uiState.permissions.completedCount}/3)"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

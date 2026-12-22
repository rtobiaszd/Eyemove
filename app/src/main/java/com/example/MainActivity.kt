package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.GazeSettings
import com.example.service.FloatingOverlayService
import com.example.ui.GazeMainUiState
import com.example.ui.MainViewModel
import com.example.ui.theme.GazeScrollTheme
import com.example.vision.OverlayStatus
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

    GazeScrollScreen(
        uiState = uiState,
        onRequestCamera = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        onRequestOverlay = openOverlaySettings,
        onRequestAccessibility = openAccessibilitySettings,
        onAngleChanged = viewModel::onAngleSensitivityChanged,
        onScrollDurationChanged = viewModel::onScrollDurationChanged,
        onDoubleWindowChanged = viewModel::onDoubleWindowChanged,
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
}

@Composable
fun GazeScrollScreen(
    uiState: GazeMainUiState,
    onRequestCamera: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onAngleChanged: (Float) -> Unit,
    onScrollDurationChanged: (Long) -> Unit,
    onDoubleWindowChanged: (Long) -> Unit,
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
                .padding(innerPadding)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.background
                        )
                    )
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                HeroHeader(uiState = uiState)

                GestureGuideRow()

                PermissionsChecklistCard(
                    uiState = uiState,
                    onRequestCamera = onRequestCamera,
                    onRequestOverlay = onRequestOverlay,
                    onRequestAccessibility = onRequestAccessibility
                )

                CalibrationCard(
                    settings = uiState.settings,
                    onAngleChanged = onAngleChanged,
                    onScrollDurationChanged = onScrollDurationChanged,
                    onDoubleWindowChanged = onDoubleWindowChanged,
                    onResetDefaults = onResetDefaults
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun HeroHeader(uiState: GazeMainUiState) {
    val telemetry = uiState.telemetry
    val statusColor by animateColorAsState(
        targetValue = when {
            !telemetry.isServiceRunning -> MaterialTheme.colorScheme.primary
            telemetry.overlayStatus == OverlayStatus.ACTIVE_FACE -> MaterialTheme.colorScheme.secondary
            telemetry.overlayStatus == OverlayStatus.WAITING_SECOND_UP ||
                telemetry.overlayStatus == OverlayStatus.WAITING_SECOND_DOWN -> MaterialTheme.colorScheme.tertiary
            telemetry.overlayStatus == OverlayStatus.SCROLL_UP_TRIGGERED ||
                telemetry.overlayStatus == OverlayStatus.SCROLL_DOWN_TRIGGERED -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(),
        label = "status_color"
    )

    val statusText = when {
        !telemetry.isServiceRunning -> "Pronto para iniciar (${uiState.permissions.completedCount}/3 permissões)"
        telemetry.overlayStatus == OverlayStatus.ACTIVE_FACE -> "Monitorando rosto • Baseline ativo"
        telemetry.overlayStatus == OverlayStatus.WAITING_SECOND_UP -> "1º pulso ↑ detectado — repita para subir"
        telemetry.overlayStatus == OverlayStatus.WAITING_SECOND_DOWN -> "1º pulso ↓ detectado — repita para descer"
        telemetry.overlayStatus == OverlayStatus.SCROLL_UP_TRIGGERED -> "Scroll ↑ executado!"
        telemetry.overlayStatus == OverlayStatus.SCROLL_DOWN_TRIGGERED -> "Scroll ↓ executado!"
        telemetry.overlayStatus == OverlayStatus.PAUSED -> "Leitura pausada pelo overlay"
        else -> "Procurando rosto na câmera frontal…"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Visibility,
                            contentDescription = stringResource(R.string.app_name),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.app_tagline),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.offline_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }

                if (telemetry.scrollCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "${telemetry.scrollCount} scrolls",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            HorizonPitchVisualizer(
                isServiceRunning = telemetry.isServiceRunning,
                deltaPitchDeg = telemetry.deltaPitchDeg,
                thresholdDeg = uiState.settings.angleSensitivityDeg,
                accentColor = statusColor
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun HorizonPitchVisualizer(
    isServiceRunning: Boolean,
    deltaPitchDeg: Float,
    thresholdDeg: Float,
    accentColor: Color
) {
    val infiniteTransition = rememberInfiniteTransition(label = "idle_scan")
    val idleSweep by infiniteTransition.animateFloat(
        initialValue = -0.35f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idle_sweep"
    )

    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val baselineColor = MaterialTheme.colorScheme.outline
    val thresholdColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(MaterialTheme.shapes.small)
            .background(trackColor.copy(alpha = 0.65f))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midY = size.height / 2f
            val leftX = 12f
            val rightX = size.width - 12f
            val span = (rightX - leftX).coerceAtLeast(1f)
            val centerX = leftX + span * 0.5f

            // Baseline track
            drawLine(
                color = baselineColor,
                start = Offset(leftX, midY),
                end = Offset(rightX, midY),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )

            // Threshold markers (-threshold and +threshold)
            val thresholdOffset = span * 0.32f
            drawLine(
                color = thresholdColor,
                start = Offset(centerX - thresholdOffset, 4f),
                end = Offset(centerX - thresholdOffset, size.height - 4f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = thresholdColor,
                start = Offset(centerX + thresholdOffset, 4f),
                end = Offset(centerX + thresholdOffset, size.height - 4f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )

            // Center neutral tick
            drawCircle(
                color = baselineColor,
                radius = 4f,
                center = Offset(centerX, midY)
            )

            val normalized = if (isServiceRunning) {
                (deltaPitchDeg / (thresholdDeg * 1.45f)).coerceIn(-1f, 1f)
            } else {
                idleSweep
            }

            val indicatorX = centerX + normalized * (span * 0.45f)

            drawCircle(
                color = accentColor.copy(alpha = 0.22f),
                radius = 16f,
                center = Offset(indicatorX, midY)
            )
            drawCircle(
                color = accentColor,
                radius = 8f,
                center = Offset(indicatorX, midY),
                style = Stroke(width = 4f)
            )
            drawCircle(
                color = accentColor,
                radius = 4.5f,
                center = Offset(indicatorX, midY)
            )
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = "↓ Baixo",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (isServiceRunning) {
                    "Δ ${String.format("%+.1f", deltaPitchDeg)}°"
                } else {
                    "Baseline 2.0s"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "↑ Cima",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GestureGuideRow() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GesturePillCard(
            modifier = Modifier.weight(1f),
            icon = Icons.Rounded.ArrowUpward,
            title = "2× Cabeça p/ Cima",
            subtitle = "Avançar Feed (75%→25%)",
            tint = MaterialTheme.colorScheme.primary
        )
        GesturePillCard(
            modifier = Modifier.weight(1f),
            icon = Icons.Rounded.ArrowDownward,
            title = "2× Cabeça p/ Baixo",
            subtitle = "Voltar Feed (25%→75%)",
            tint = MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun GesturePillCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PermissionsChecklistCard(
    uiState: GazeMainUiState,
    onRequestCamera: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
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
                Text(
                    text = "Checklist de Permissões",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${uiState.permissions.completedCount}/3",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (uiState.permissions.allGranted) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }

            PermissionStepRow(
                icon = Icons.Rounded.CameraAlt,
                title = stringResource(R.string.step_camera_title),
                description = stringResource(R.string.step_camera_desc),
                granted = uiState.permissions.hasCamera,
                actionLabel = stringResource(R.string.btn_grant),
                testTag = "permission_camera_button",
                onAction = onRequestCamera
            )

            PermissionStepRow(
                icon = Icons.Rounded.Layers,
                title = stringResource(R.string.step_overlay_title),
                description = stringResource(R.string.step_overlay_desc),
                granted = uiState.permissions.hasOverlay,
                actionLabel = stringResource(R.string.btn_open_settings),
                testTag = "permission_overlay_button",
                onAction = onRequestOverlay
            )

            PermissionStepRow(
                icon = Icons.Rounded.AccessibilityNew,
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

@Composable
private fun PermissionStepRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (granted) 0.45f else 0.7f),
        border = BorderStroke(
            width = 1.dp,
            color = if (granted) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (granted) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.size(24.dp)
            )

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
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = stringResource(R.string.btn_granted),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onAction,
                    modifier = Modifier.testTag(testTag),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(text = actionLabel, maxLines = 1)
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationCard(
    settings: GazeSettings,
    onAngleChanged: (Float) -> Unit,
    onScrollDurationChanged: (Long) -> Unit,
    onDoubleWindowChanged: (Long) -> Unit,
    onResetDefaults: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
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
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Calibração & Sensibilidade",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                TextButton(
                    onClick = onResetDefaults,
                    modifier = Modifier.testTag("reset_defaults_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.btn_reset_defaults))
                }
            }

            CalibrationSliderItem(
                label = stringResource(R.string.slider_angle_title),
                valueLabel = "${String.format("%.1f", settings.angleSensitivityDeg)}°",
                helper = "Menor ângulo = disparo mais leve",
                value = settings.angleSensitivityDeg,
                valueRange = GazeSettings.MIN_ANGLE_DEG..GazeSettings.MAX_ANGLE_DEG,
                testTag = "slider_angle_sensitivity",
                onValueChange = onAngleChanged
            )

            CalibrationSliderItem(
                label = stringResource(R.string.slider_scroll_speed_title),
                valueLabel = "${settings.scrollDurationMs} ms",
                helper = "Duração do gesto de deslize na tela",
                value = settings.scrollDurationMs.toFloat(),
                valueRange = GazeSettings.MIN_SCROLL_DURATION_MS.toFloat()..
                    GazeSettings.MAX_SCROLL_DURATION_MS.toFloat(),
                testTag = "slider_scroll_speed",
                onValueChange = { onScrollDurationChanged(it.roundToInt().toLong()) }
            )

            CalibrationSliderItem(
                label = stringResource(R.string.slider_window_title),
                valueLabel = "${settings.doubleGestureWindowMs} ms",
                helper = "Janela máxima entre o 1º e 2º pulso (cooldown fixo: 1000 ms)",
                value = settings.doubleGestureWindowMs.toFloat(),
                valueRange = GazeSettings.MIN_WINDOW_MS.toFloat()..
                    GazeSettings.MAX_WINDOW_MS.toFloat(),
                testTag = "slider_double_window",
                onValueChange = { onDoubleWindowChanged(it.roundToInt().toLong()) }
            )
        }
    }
}

@Composable
private fun CalibrationSliderItem(
    label: String,
    valueLabel: String,
    helper: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            ) {
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        Text(
            text = helper,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        tonalElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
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
                    .widthIn(max = 600.dp)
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
                            shape = MaterialTheme.shapes.medium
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
                            shape = MaterialTheme.shapes.medium,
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
                            .height(54.dp)
                            .testTag("start_background_button"),
                        shape = MaterialTheme.shapes.medium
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
                                "Conceder Próxima Permissão (${uiState.permissions.completedCount}/3)"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

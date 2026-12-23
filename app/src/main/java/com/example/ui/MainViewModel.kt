package com.example.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.context.LocalContextCollector
import com.example.data.GazeSettings
import com.example.data.GazeSettingsRepository
import com.example.service.AutoScrollAccessibilityService
import com.example.vision.AdaptiveIntentLearner
import com.example.vision.AdaptiveProfile
import com.example.vision.EyeCalibrationMatrix
import com.example.vision.GazeEngineBus
import com.example.vision.GazeTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PermissionChecklistState(
    val hasCamera: Boolean = false,
    val hasOverlay: Boolean = false,
    val hasAccessibility: Boolean = false
) {
    val completedCount: Int
        get() = listOf(hasCamera, hasOverlay, hasAccessibility).count { it }

    val allGranted: Boolean
        get() = hasCamera && hasOverlay && hasAccessibility
}

data class GazeMainUiState(
    val permissions: PermissionChecklistState = PermissionChecklistState(),
    val settings: GazeSettings = GazeSettings(),
    val telemetry: GazeTelemetry = GazeTelemetry(),
    val adaptiveProfile: AdaptiveProfile = AdaptiveProfile()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepository = GazeSettingsRepository(application.applicationContext)
    private val contextCollector = LocalContextCollector(application.applicationContext)
    private val permissionsFlow = MutableStateFlow(readPermissions(application.applicationContext))

    val uiState: StateFlow<GazeMainUiState> = combine(
        permissionsFlow,
        settingsRepository.settingsFlow,
        GazeEngineBus.telemetry,
        settingsRepository.adaptiveProfileFlow
    ) { permissions, settings, telemetry, savedProfile ->
        val effectivePermissions = permissions.copy(
            hasAccessibility = permissions.hasAccessibility || telemetry.isAccessibilityConnected
        )
        val activeProfile = if (telemetry.isServiceRunning &&
            telemetry.adaptiveProfile.totalSamples >= savedProfile.totalSamples
        ) {
            telemetry.adaptiveProfile
        } else {
            savedProfile
        }
        GazeMainUiState(
            permissions = effectivePermissions,
            settings = settings,
            telemetry = telemetry,
            adaptiveProfile = activeProfile
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = GazeMainUiState(permissions = permissionsFlow.value)
    )

    fun refreshPermissions() {
        permissionsFlow.value = readPermissions(getApplication<Application>().applicationContext)
        if (!GazeEngineBus.telemetry.value.isServiceRunning) {
            contextCollector.snapshotOnce()
        }
    }

    fun onAngleSensitivityChanged(angleDeg: Float) {
        viewModelScope.launch {
            settingsRepository.updateAngleSensitivity(angleDeg)
        }
    }

    fun onScrollDurationChanged(durationMs: Long) {
        viewModelScope.launch {
            settingsRepository.updateScrollDuration(durationMs)
        }
    }

    fun onCooldownChanged(cooldownMs: Long) {
        viewModelScope.launch {
            settingsRepository.updateCooldown(cooldownMs)
        }
    }

    fun onWinkActionsEnabledChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateWinkActionsEnabled(enabled)
        }
    }

    fun onSwapEyesChanged(swapped: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSwapEyes(swapped)
        }
    }

    fun onAdaptiveLearningChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAdaptiveLearningEnabled(enabled)
        }
    }

    fun onHorizontalScrollChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateHorizontalScrollEnabled(enabled)
        }
    }

    fun onHeatmapOverlayChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateHeatmapOverlayEnabled(enabled)
        }
    }

    fun onGazePointerGainChanged(gain: Float) {
        viewModelScope.launch {
            settingsRepository.updateGazePointerGain(gain)
        }
    }

    fun saveEyeCalibration(matrix: EyeCalibrationMatrix) {
        viewModelScope.launch {
            val current = GazeEngineBus.telemetry.value.adaptiveProfile
            val learner = AdaptiveIntentLearner(current)
            val updated = learner.applyEyeCalibration(matrix)
            settingsRepository.saveAdaptiveProfile(updated)
            GazeEngineBus.updateAdaptiveProfile(updated)
        }
    }

    fun resetAdaptiveProfile() {
        viewModelScope.launch {
            settingsRepository.resetAdaptiveProfile()
            GazeEngineBus.updateAdaptiveProfile(AdaptiveProfile())
        }
    }

    fun resetDefaults() {
        viewModelScope.launch {
            settingsRepository.resetDefaults()
        }
    }

    private fun readPermissions(context: Context): PermissionChecklistState {
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val hasOverlay = Settings.canDrawOverlays(context)
        val hasAccessibility = isAccessibilityServiceEnabled(context) ||
            GazeEngineBus.telemetry.value.isAccessibilityConnected

        return PermissionChecklistState(
            hasCamera = hasCamera,
            hasOverlay = hasOverlay,
            hasAccessibility = hasAccessibility
        )
    }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0
        ) == 1
        if (!enabled) return false

        val expectedComponent = ComponentName(
            context,
            AutoScrollAccessibilityService::class.java
        )
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentName = ComponentName.unflattenFromString(splitter.next())
            if (componentName == expectedComponent) {
                return true
            }
        }
        return false
    }
}

package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.vision.AdaptiveProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gazeDataStore: DataStore<Preferences> by preferencesDataStore(name = "gaze_scroll_prefs")

data class GazeSettings(
    val angleSensitivityDeg: Float = DEFAULT_ANGLE_SENSITIVITY_DEG,
    val scrollDurationMs: Long = DEFAULT_SCROLL_DURATION_MS,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val winkActionsEnabled: Boolean = true,
    val swapEyes: Boolean = false,
    val adaptiveLearningEnabled: Boolean = true,
    val horizontalScrollEnabled: Boolean = true,
    val heatmapOverlayEnabled: Boolean = true,
    val gazePointerGain: Float = DEFAULT_GAZE_POINTER_GAIN
) {
    companion object {
        const val DEFAULT_ANGLE_SENSITIVITY_DEG = 8.5f
        const val DEFAULT_HORIZONTAL_SENSITIVITY_DEG = 11.0f
        const val DEFAULT_SCROLL_DURATION_MS = 260L
        const val DEFAULT_COOLDOWN_MS = 900L
        const val DEFAULT_GAZE_POINTER_GAIN = 1.25f

        const val MIN_ANGLE_DEG = 4.0f
        const val MAX_ANGLE_DEG = 18.0f

        const val MIN_SCROLL_DURATION_MS = 160L
        const val MAX_SCROLL_DURATION_MS = 500L

        const val MIN_COOLDOWN_MS = 450L
        const val MAX_COOLDOWN_MS = 2000L

        const val MIN_POINTER_GAIN = 0.70f
        const val MAX_POINTER_GAIN = 3.00f
    }
}

class GazeSettingsRepository(private val context: Context) {

    private object Keys {
        val ANGLE_SENSITIVITY = floatPreferencesKey("angle_sensitivity_deg")
        val SCROLL_DURATION_MS = longPreferencesKey("scroll_duration_ms")
        val COOLDOWN_MS = longPreferencesKey("gesture_cooldown_ms")
        val WINK_ACTIONS_ENABLED = booleanPreferencesKey("wink_actions_enabled")
        val SWAP_EYES = booleanPreferencesKey("swap_eyes")
        val ADAPTIVE_LEARNING_ENABLED = booleanPreferencesKey("adaptive_learning_enabled")
        val HORIZONTAL_SCROLL_ENABLED = booleanPreferencesKey("horizontal_scroll_enabled")
        val HEATMAP_OVERLAY_ENABLED = booleanPreferencesKey("heatmap_overlay_enabled")
        val GAZE_POINTER_GAIN = floatPreferencesKey("gaze_pointer_gain")

        val LEARNED_UP_DEG = floatPreferencesKey("learned_up_deg")
        val LEARNED_DOWN_DEG = floatPreferencesKey("learned_down_deg")
        val LEARNED_LEFT_DEG = floatPreferencesKey("learned_left_deg")
        val LEARNED_RIGHT_DEG = floatPreferencesKey("learned_right_deg")
        val LEARNED_JITTER_DEG = floatPreferencesKey("learned_jitter_deg")
        val LEARNED_LEFT_OPEN = floatPreferencesKey("learned_left_open")
        val LEARNED_RIGHT_OPEN = floatPreferencesKey("learned_right_open")
        val LEARNED_WINK_CLOSED = floatPreferencesKey("learned_wink_closed")
        val LEARNED_WINK_HOLD_MS = longPreferencesKey("learned_wink_hold_ms")
        val LEARNED_BIAS_X = floatPreferencesKey("learned_gaze_bias_x")
        val LEARNED_BIAS_Y = floatPreferencesKey("learned_gaze_bias_y")
        val LEARNED_EYE_GAIN_X = floatPreferencesKey("learned_eye_gain_x")
        val LEARNED_EYE_GAIN_Y = floatPreferencesKey("learned_eye_gain_y")
        val LEARNED_EYE_OFFSET_X = floatPreferencesKey("learned_eye_offset_x")
        val LEARNED_EYE_OFFSET_Y = floatPreferencesKey("learned_eye_offset_y")
        val LEARNED_EYE_CALIBRATED = booleanPreferencesKey("learned_eye_calibrated")
        val LEARNED_CONFIRMED_COUNT = intPreferencesKey("learned_confirmed_count")
        val LEARNED_CORRECTION_COUNT = intPreferencesKey("learned_correction_count")
        val LEARNED_VELOCITY_BOOST = floatPreferencesKey("learned_velocity_boost")
        val LEARNED_SPATIAL_GRID = androidx.datastore.preferences.core.stringPreferencesKey("learned_spatial_grid")
        val LEARNED_CORRECTION_SUMMARY = androidx.datastore.preferences.core.stringPreferencesKey("learned_correction_summary")
    }

    val settingsFlow: Flow<GazeSettings> = context.gazeDataStore.data.map { prefs ->
        GazeSettings(
            angleSensitivityDeg = (prefs[Keys.ANGLE_SENSITIVITY]
                ?: GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            scrollDurationMs = (prefs[Keys.SCROLL_DURATION_MS]
                ?: GazeSettings.DEFAULT_SCROLL_DURATION_MS)
                .coerceIn(GazeSettings.MIN_SCROLL_DURATION_MS, GazeSettings.MAX_SCROLL_DURATION_MS),
            cooldownMs = (prefs[Keys.COOLDOWN_MS]
                ?: GazeSettings.DEFAULT_COOLDOWN_MS)
                .coerceIn(GazeSettings.MIN_COOLDOWN_MS, GazeSettings.MAX_COOLDOWN_MS),
            winkActionsEnabled = prefs[Keys.WINK_ACTIONS_ENABLED] ?: true,
            swapEyes = prefs[Keys.SWAP_EYES] ?: false,
            adaptiveLearningEnabled = prefs[Keys.ADAPTIVE_LEARNING_ENABLED] ?: true,
            horizontalScrollEnabled = prefs[Keys.HORIZONTAL_SCROLL_ENABLED] ?: true,
            heatmapOverlayEnabled = prefs[Keys.HEATMAP_OVERLAY_ENABLED] ?: true,
            gazePointerGain = (prefs[Keys.GAZE_POINTER_GAIN]
                ?: GazeSettings.DEFAULT_GAZE_POINTER_GAIN)
                .coerceIn(GazeSettings.MIN_POINTER_GAIN, GazeSettings.MAX_POINTER_GAIN)
        )
    }

    val adaptiveProfileFlow: Flow<AdaptiveProfile> = context.gazeDataStore.data.map { prefs ->
        val rawGrid = prefs[Keys.LEARNED_SPATIAL_GRID].orEmpty()
        val parsedGrid = if (rawGrid.isBlank()) {
            List(AdaptiveProfile.SPATIAL_GRID_CELLS) { 0f }
        } else {
            val parts = rawGrid.split(',').mapNotNull { it.toFloatOrNull()?.coerceIn(0f, 1f) }
            if (parts.size == AdaptiveProfile.SPATIAL_GRID_CELLS) {
                parts
            } else {
                List(AdaptiveProfile.SPATIAL_GRID_CELLS) { 0f }
            }
        }
        AdaptiveProfile(
            upThresholdDeg = (prefs[Keys.LEARNED_UP_DEG]
                ?: GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            downThresholdDeg = (prefs[Keys.LEARNED_DOWN_DEG]
                ?: GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            leftThresholdDeg = (prefs[Keys.LEARNED_LEFT_DEG]
                ?: GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            rightThresholdDeg = (prefs[Keys.LEARNED_RIGHT_DEG]
                ?: GazeSettings.DEFAULT_HORIZONTAL_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            restingJitterDeg = (prefs[Keys.LEARNED_JITTER_DEG] ?: 0.8f).coerceIn(0.1f, 6.0f),
            leftOpenBaseline = (prefs[Keys.LEARNED_LEFT_OPEN] ?: 0.88f).coerceIn(0.62f, 0.98f),
            rightOpenBaseline = (prefs[Keys.LEARNED_RIGHT_OPEN] ?: 0.88f).coerceIn(0.62f, 0.98f),
            winkClosedThreshold = (prefs[Keys.LEARNED_WINK_CLOSED] ?: 0.30f).coerceIn(0.20f, 0.42f),
            winkHoldMs = (prefs[Keys.LEARNED_WINK_HOLD_MS] ?: 130L).coerceIn(95L, 210L),
            gazeBiasNormX = (prefs[Keys.LEARNED_BIAS_X] ?: 0f).coerceIn(-0.18f, 0.18f),
            gazeBiasNormY = (prefs[Keys.LEARNED_BIAS_Y] ?: 0f).coerceIn(-0.18f, 0.18f),
            eyeGainX = (prefs[Keys.LEARNED_EYE_GAIN_X] ?: 1.0f).coerceIn(0.55f, 4.20f),
            eyeGainY = (prefs[Keys.LEARNED_EYE_GAIN_Y] ?: 1.0f).coerceIn(0.55f, 4.20f),
            eyeOffsetX = (prefs[Keys.LEARNED_EYE_OFFSET_X] ?: 0f).coerceIn(-0.28f, 0.28f),
            eyeOffsetY = (prefs[Keys.LEARNED_EYE_OFFSET_Y] ?: 0f).coerceIn(-0.28f, 0.28f),
            isEyeMouseCalibrated = prefs[Keys.LEARNED_EYE_CALIBRATED] ?: false,
            velocitySensitivityBoost = (prefs[Keys.LEARNED_VELOCITY_BOOST] ?: 1.0f).coerceIn(0.75f, 1.35f),
            spatialPriorGrid = parsedGrid,
            lastCorrectionSummary = prefs[Keys.LEARNED_CORRECTION_SUMMARY].orEmpty(),
            confirmedGesturesCount = (prefs[Keys.LEARNED_CONFIRMED_COUNT] ?: 0).coerceAtLeast(0),
            correctionCount = (prefs[Keys.LEARNED_CORRECTION_COUNT] ?: 0).coerceAtLeast(0)
        )
    }

    suspend fun updateAngleSensitivity(angleDeg: Float) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.ANGLE_SENSITIVITY] = angleDeg.coerceIn(
                GazeSettings.MIN_ANGLE_DEG,
                GazeSettings.MAX_ANGLE_DEG
            )
        }
    }

    suspend fun updateScrollDuration(durationMs: Long) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.SCROLL_DURATION_MS] = durationMs.coerceIn(
                GazeSettings.MIN_SCROLL_DURATION_MS,
                GazeSettings.MAX_SCROLL_DURATION_MS
            )
        }
    }

    suspend fun updateCooldown(cooldownMs: Long) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.COOLDOWN_MS] = cooldownMs.coerceIn(
                GazeSettings.MIN_COOLDOWN_MS,
                GazeSettings.MAX_COOLDOWN_MS
            )
        }
    }

    suspend fun updateWinkActionsEnabled(enabled: Boolean) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.WINK_ACTIONS_ENABLED] = enabled
        }
    }

    suspend fun updateSwapEyes(swapped: Boolean) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.SWAP_EYES] = swapped
        }
    }

    suspend fun updateAdaptiveLearningEnabled(enabled: Boolean) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.ADAPTIVE_LEARNING_ENABLED] = enabled
        }
    }

    suspend fun updateHorizontalScrollEnabled(enabled: Boolean) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.HORIZONTAL_SCROLL_ENABLED] = enabled
        }
    }

    suspend fun updateHeatmapOverlayEnabled(enabled: Boolean) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.HEATMAP_OVERLAY_ENABLED] = enabled
        }
    }

    suspend fun updateGazePointerGain(gain: Float) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.GAZE_POINTER_GAIN] = gain.coerceIn(
                GazeSettings.MIN_POINTER_GAIN,
                GazeSettings.MAX_POINTER_GAIN
            )
        }
    }

    suspend fun saveAdaptiveProfile(profile: AdaptiveProfile) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.LEARNED_UP_DEG] = profile.upThresholdDeg
            prefs[Keys.LEARNED_DOWN_DEG] = profile.downThresholdDeg
            prefs[Keys.LEARNED_LEFT_DEG] = profile.leftThresholdDeg
            prefs[Keys.LEARNED_RIGHT_DEG] = profile.rightThresholdDeg
            prefs[Keys.LEARNED_JITTER_DEG] = profile.restingJitterDeg
            prefs[Keys.LEARNED_LEFT_OPEN] = profile.leftOpenBaseline
            prefs[Keys.LEARNED_RIGHT_OPEN] = profile.rightOpenBaseline
            prefs[Keys.LEARNED_WINK_CLOSED] = profile.winkClosedThreshold
            prefs[Keys.LEARNED_WINK_HOLD_MS] = profile.winkHoldMs
            prefs[Keys.LEARNED_BIAS_X] = profile.gazeBiasNormX
            prefs[Keys.LEARNED_BIAS_Y] = profile.gazeBiasNormY
            prefs[Keys.LEARNED_EYE_GAIN_X] = profile.eyeGainX
            prefs[Keys.LEARNED_EYE_GAIN_Y] = profile.eyeGainY
            prefs[Keys.LEARNED_EYE_OFFSET_X] = profile.eyeOffsetX
            prefs[Keys.LEARNED_EYE_OFFSET_Y] = profile.eyeOffsetY
            prefs[Keys.LEARNED_EYE_CALIBRATED] = profile.isEyeMouseCalibrated
            prefs[Keys.LEARNED_VELOCITY_BOOST] = profile.velocitySensitivityBoost
            prefs[Keys.LEARNED_SPATIAL_GRID] = profile.spatialPriorGrid.joinToString(",") {
                String.format(java.util.Locale.US, "%.3f", it)
            }
            prefs[Keys.LEARNED_CORRECTION_SUMMARY] = profile.lastCorrectionSummary
            prefs[Keys.LEARNED_CONFIRMED_COUNT] = profile.confirmedGesturesCount
            prefs[Keys.LEARNED_CORRECTION_COUNT] = profile.correctionCount
        }
    }

    suspend fun resetAdaptiveProfile() {
        saveAdaptiveProfile(AdaptiveProfile())
    }

    suspend fun resetDefaults() {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.ANGLE_SENSITIVITY] = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
            prefs[Keys.SCROLL_DURATION_MS] = GazeSettings.DEFAULT_SCROLL_DURATION_MS
            prefs[Keys.COOLDOWN_MS] = GazeSettings.DEFAULT_COOLDOWN_MS
            prefs[Keys.WINK_ACTIONS_ENABLED] = true
            prefs[Keys.SWAP_EYES] = false
            prefs[Keys.ADAPTIVE_LEARNING_ENABLED] = true
            prefs[Keys.HORIZONTAL_SCROLL_ENABLED] = true
            prefs[Keys.HEATMAP_OVERLAY_ENABLED] = true
            prefs[Keys.GAZE_POINTER_GAIN] = GazeSettings.DEFAULT_GAZE_POINTER_GAIN
        }
    }
}

package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gazeDataStore: DataStore<Preferences> by preferencesDataStore(name = "gaze_scroll_prefs")

data class GazeSettings(
    val angleSensitivityDeg: Float = DEFAULT_ANGLE_SENSITIVITY_DEG,
    val scrollDurationMs: Long = DEFAULT_SCROLL_DURATION_MS,
    val doubleGestureWindowMs: Long = DEFAULT_DOUBLE_GESTURE_WINDOW_MS,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    companion object {
        const val DEFAULT_ANGLE_SENSITIVITY_DEG = 8.5f
        const val DEFAULT_SCROLL_DURATION_MS = 260L
        const val DEFAULT_DOUBLE_GESTURE_WINDOW_MS = 900L
        const val DEFAULT_COOLDOWN_MS = 1000L

        const val MIN_ANGLE_DEG = 4.0f
        const val MAX_ANGLE_DEG = 18.0f

        const val MIN_SCROLL_DURATION_MS = 160L
        const val MAX_SCROLL_DURATION_MS = 500L

        const val MIN_WINDOW_MS = 500L
        const val MAX_WINDOW_MS = 1500L
    }
}

class GazeSettingsRepository(private val context: Context) {

    private object Keys {
        val ANGLE_SENSITIVITY = floatPreferencesKey("angle_sensitivity_deg")
        val SCROLL_DURATION_MS = longPreferencesKey("scroll_duration_ms")
        val DOUBLE_GESTURE_WINDOW_MS = longPreferencesKey("double_gesture_window_ms")
    }

    val settingsFlow: Flow<GazeSettings> = context.gazeDataStore.data.map { prefs ->
        GazeSettings(
            angleSensitivityDeg = (prefs[Keys.ANGLE_SENSITIVITY]
                ?: GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG)
                .coerceIn(GazeSettings.MIN_ANGLE_DEG, GazeSettings.MAX_ANGLE_DEG),
            scrollDurationMs = (prefs[Keys.SCROLL_DURATION_MS]
                ?: GazeSettings.DEFAULT_SCROLL_DURATION_MS)
                .coerceIn(GazeSettings.MIN_SCROLL_DURATION_MS, GazeSettings.MAX_SCROLL_DURATION_MS),
            doubleGestureWindowMs = (prefs[Keys.DOUBLE_GESTURE_WINDOW_MS]
                ?: GazeSettings.DEFAULT_DOUBLE_GESTURE_WINDOW_MS)
                .coerceIn(GazeSettings.MIN_WINDOW_MS, GazeSettings.MAX_WINDOW_MS),
            cooldownMs = GazeSettings.DEFAULT_COOLDOWN_MS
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

    suspend fun updateDoubleGestureWindow(windowMs: Long) {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.DOUBLE_GESTURE_WINDOW_MS] = windowMs.coerceIn(
                GazeSettings.MIN_WINDOW_MS,
                GazeSettings.MAX_WINDOW_MS
            )
        }
    }

    suspend fun resetDefaults() {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.ANGLE_SENSITIVITY] = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
            prefs[Keys.SCROLL_DURATION_MS] = GazeSettings.DEFAULT_SCROLL_DURATION_MS
            prefs[Keys.DOUBLE_GESTURE_WINDOW_MS] = GazeSettings.DEFAULT_DOUBLE_GESTURE_WINDOW_MS
        }
    }
}

package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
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
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val winkActionsEnabled: Boolean = true,
    val swapEyes: Boolean = false
) {
    companion object {
        const val DEFAULT_ANGLE_SENSITIVITY_DEG = 8.5f
        const val DEFAULT_SCROLL_DURATION_MS = 260L
        const val DEFAULT_COOLDOWN_MS = 900L

        const val MIN_ANGLE_DEG = 4.0f
        const val MAX_ANGLE_DEG = 18.0f

        const val MIN_SCROLL_DURATION_MS = 160L
        const val MAX_SCROLL_DURATION_MS = 500L

        const val MIN_COOLDOWN_MS = 450L
        const val MAX_COOLDOWN_MS = 2000L
    }
}

class GazeSettingsRepository(private val context: Context) {

    private object Keys {
        val ANGLE_SENSITIVITY = floatPreferencesKey("angle_sensitivity_deg")
        val SCROLL_DURATION_MS = longPreferencesKey("scroll_duration_ms")
        val COOLDOWN_MS = longPreferencesKey("gesture_cooldown_ms")
        val WINK_ACTIONS_ENABLED = booleanPreferencesKey("wink_actions_enabled")
        val SWAP_EYES = booleanPreferencesKey("swap_eyes")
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
            swapEyes = prefs[Keys.SWAP_EYES] ?: false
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

    suspend fun resetDefaults() {
        context.gazeDataStore.edit { prefs ->
            prefs[Keys.ANGLE_SENSITIVITY] = GazeSettings.DEFAULT_ANGLE_SENSITIVITY_DEG
            prefs[Keys.SCROLL_DURATION_MS] = GazeSettings.DEFAULT_SCROLL_DURATION_MS
            prefs[Keys.COOLDOWN_MS] = GazeSettings.DEFAULT_COOLDOWN_MS
            prefs[Keys.WINK_ACTIONS_ENABLED] = true
            prefs[Keys.SWAP_EYES] = false
        }
    }
}

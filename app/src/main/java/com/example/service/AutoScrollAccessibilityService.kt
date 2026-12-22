package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.example.vision.GazeEngineBus
import com.example.vision.ScrollDirection
import kotlin.random.Random

class AutoScrollAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        GazeEngineBus.setAccessibilityConnected(true)
        Log.i(TAG, "AutoScrollAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Minimal event footprint: gestures are dispatched on demand from FaceGazeAnalyzer.
    }

    override fun onInterrupt() {
        Log.w(TAG, "AutoScrollAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        GazeEngineBus.setAccessibilityConnected(false)
        super.onDestroy()
    }

    fun performScroll(direction: ScrollDirection, durationMs: Long) {
        mainHandler.post {
            val (width, height) = getScreenDimensions()
            if (width <= 0 || height <= 0) return@post

            val centerX = width * 0.5f
            val startX = (centerX + Random.nextInt(-28, 29)).coerceIn(40f, width - 40f)
            val controlX = (centerX + Random.nextInt(-24, 25)).coerceIn(40f, width - 40f)
            val endX = (centerX + Random.nextInt(-20, 21)).coerceIn(40f, width - 40f)

            val startY: Float
            val endY: Float
            if (direction == ScrollDirection.UP) {
                // Swipe up: bottom (75%) -> top (25%) to advance feed
                startY = height * 0.75f
                endY = height * 0.25f
            } else {
                // Swipe down: top (25%) -> bottom (75%) to scroll back
                startY = height * 0.25f
                endY = height * 0.75f
            }

            val controlY = (startY + endY) * 0.5f + Random.nextInt(-18, 19)

            val path = Path().apply {
                moveTo(startX, startY)
                quadTo(controlX, controlY, endX, endY)
            }

            val safeDuration = durationMs.coerceIn(120L, 900L)
            val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
            val gesture = GestureDescription.Builder()
                .addStroke(stroke)
                .build()

            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.d(TAG, "Scroll $direction gesture completed (${safeDuration}ms)")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "Scroll $direction gesture cancelled")
                    }
                },
                null
            )

            if (!dispatched) {
                Log.w(TAG, "dispatchGesture returned false for $direction")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getScreenDimensions(): Pair<Int, Int> {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    companion object {
        private const val TAG = "AutoScrollA11yService"

        @Volatile
        var instance: AutoScrollAccessibilityService? = null
            private set

        fun dispatchScroll(direction: ScrollDirection, durationMs: Long): Boolean {
            val service = instance ?: return false
            service.performScroll(direction, durationMs)
            return true
        }
    }
}

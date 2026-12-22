package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.vision.ScrollDirection
import com.example.vision.WinkAction
import com.example.vision.GazeEngineBus
import kotlin.random.Random

data class AccessibilityCandidate(
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val packageName: String,
    val bounds: Rect,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val nodeRef: AccessibilityNodeInfo? = null
)

object AccessibilityTargetMatcher {

    private val SOCIAL_VIDEO_PACKAGES = setOf(
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.ss.android.ugc.aweme",
        "com.instagram.android",
        "com.google.android.youtube",
        "com.kwai.video",
        "com.smile.gifmaker",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.snapchat.android"
    )

    fun isSocialVideoPackage(packageName: String): Boolean {
        val pkg = packageName.lowercase()
        return SOCIAL_VIDEO_PACKAGES.any { pkg.contains(it) }
    }

    fun findBestTarget(
        action: WinkAction,
        candidates: List<AccessibilityCandidate>,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityCandidate? {
        // Priority 1 (both Right & Left wink): Skip / Close Ad or Video Stream overlay on the right side
        val adSkipCandidate = findBestAdSkipOrClose(candidates, screenWidth, screenHeight)
        if (adSkipCandidate != null) {
            return adSkipCandidate
        }

        // Priority 2: Social video action depending on Right vs Left eye wink
        return when (action) {
            WinkAction.RIGHT_LIKE_OR_CLOSE -> findBestLikeTarget(candidates, screenWidth)
            WinkAction.LEFT_SHARE_OR_CLOSE -> findBestShareTarget(candidates, screenWidth)
        }
    }

    private fun findBestAdSkipOrClose(
        candidates: List<AccessibilityCandidate>,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityCandidate? {
        var best: AccessibilityCandidate? = null
        var bestScore = 0

        for (c in candidates) {
            if (c.isEditable || !c.isClickable) continue
            val combined = "${c.text} ${c.contentDescription} ${c.viewId}".lowercase()
            if (combined.isBlank()) continue
            if (combined.contains("fechar aplicativo") || combined.contains("close app")) continue

            val cx = c.bounds.centerX()
            val cy = c.bounds.centerY()
            val onRightSide = cx >= screenWidth * 0.50f
            val inCornerZone = cx >= screenWidth * 0.62f &&
                (cy <= screenHeight * 0.30f || cy >= screenHeight * 0.62f)

            var score = 0
            when {
                combined.contains("pular anúncio") ||
                    combined.contains("pular anuncio") ||
                    combined.contains("skip ad") ||
                    combined.contains("skip_ad") ||
                    combined.contains("ad_skip") -> score += 120

                combined.contains("pular") ||
                    combined.contains("skip") -> score += 100

                combined.contains("fechar anúncio") ||
                    combined.contains("fechar anuncio") ||
                    combined.contains("close ad") ||
                    combined.contains("interstitial_close") ||
                    combined.contains("ad_close") -> score += 95

                (combined.contains("fechar") ||
                    combined.contains("close") ||
                    combined.contains("dismiss") ||
                    combined.contains("ignorar") ||
                    combined.contains("dispensar")) && inCornerZone -> score += 80

                (c.viewId.lowercase().contains("close") ||
                    c.viewId.lowercase().contains("skip")) && inCornerZone -> score += 75
            }

            if (score > 0) {
                if (onRightSide) score += 20
                if (inCornerZone) score += 15
                if (score > bestScore) {
                    bestScore = score
                    best = c
                }
            }
        }
        return best
    }

    private fun findBestLikeTarget(
        candidates: List<AccessibilityCandidate>,
        screenWidth: Int
    ): AccessibilityCandidate? {
        var best: AccessibilityCandidate? = null
        var bestScore = 0

        for (c in candidates) {
            if (c.isEditable || !c.isClickable) continue
            val combined = "${c.text} ${c.contentDescription} ${c.viewId}".lowercase()
            if (combined.isBlank()) continue
            if (combined.contains("dislike") ||
                combined.contains("não gostei") ||
                combined.contains("nao gostei") ||
                combined.contains("descurtir")
            ) {
                continue
            }

            var score = 0
            when {
                combined.contains("curtir") ||
                    combined.contains("amei") ||
                    combined.contains("gostei") -> score += 95
                combined.contains("like_button") ||
                    combined.contains("btn_like") ||
                    combined.contains("reel_like") ||
                    combined.contains("shorts_like") ||
                    combined.contains("digg") -> score += 95
                combined.contains("like") ||
                    combined.contains("heart") ||
                    combined.contains("coração") -> score += 80
            }

            if (score > 0) {
                if (c.bounds.centerX() >= screenWidth * 0.65f) score += 35
                if (score > bestScore) {
                    bestScore = score
                    best = c
                }
            }
        }
        return best
    }

    private fun findBestShareTarget(
        candidates: List<AccessibilityCandidate>,
        screenWidth: Int
    ): AccessibilityCandidate? {
        var best: AccessibilityCandidate? = null
        var bestScore = 0

        for (c in candidates) {
            if (c.isEditable || !c.isClickable) continue
            val combined = "${c.text} ${c.contentDescription} ${c.viewId}".lowercase()
            if (combined.isBlank()) continue
            if (combined.contains("curtir") ||
                combined.contains("like") ||
                combined.contains("amei")
            ) {
                continue
            }

            var score = 0
            when {
                combined.contains("enviar para") ||
                    combined.contains("compartilhar") -> score += 95
                combined.contains("share_button") ||
                    combined.contains("btn_share") ||
                    combined.contains("send_button") -> score += 95
                combined.contains("enviar") ||
                    combined.contains("share") ||
                    combined.contains("send") ||
                    combined.contains("encaminhar") -> score += 80
            }

            if (score > 0) {
                if (c.bounds.centerX() >= screenWidth * 0.65f) score += 35
                if (score > bestScore) {
                    bestScore = score
                    best = c
                }
            }
        }
        return best
    }
}

class AutoScrollAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        GazeEngineBus.setAccessibilityConnected(true)
        Log.i(TAG, "AutoScrollAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand node inspection happens during wink actions.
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
                startY = height * 0.75f
                endY = height * 0.25f
            } else {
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

            dispatchGesture(gesture, null, null)
        }
    }

    fun performWinkAction(action: WinkAction) {
        mainHandler.post {
            val (width, height) = getScreenDimensions()
            if (width <= 0 || height <= 0) return@post

            val candidates = collectWindowCandidates()
            val target = AccessibilityTargetMatcher.findBestTarget(
                action = action,
                candidates = candidates,
                screenWidth = width,
                screenHeight = height
            )

            if (target != null) {
                val clicked = target.nodeRef?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                if (!clicked) {
                    dispatchTap(
                        x = target.bounds.centerX().toFloat().coerceIn(8f, width - 8f),
                        y = target.bounds.centerY().toFloat().coerceIn(8f, height - 8f)
                    )
                }
                Log.d(TAG, "Wink $action clicked target: ${target.contentDescription.ifBlank { target.text }}")
                return@post
            }

            // Smart right-rail fallback for social video apps whose players don't expose accessibility labels
            val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
            if (AccessibilityTargetMatcher.isSocialVideoPackage(activePkg)) {
                val fallbackX = width * 0.91f
                val fallbackY = when (action) {
                    WinkAction.RIGHT_LIKE_OR_CLOSE -> height * 0.56f
                    WinkAction.LEFT_SHARE_OR_CLOSE -> height * 0.72f
                }
                dispatchTap(fallbackX, fallbackY)
                Log.d(TAG, "Wink $action used social right-rail fallback tap at ($fallbackX, $fallbackY)")
            }
        }
    }

    private fun collectWindowCandidates(): List<AccessibilityCandidate> {
        val result = ArrayList<AccessibilityCandidate>(64)
        val roots = mutableListOf<AccessibilityNodeInfo>()

        windows?.forEach { window ->
            window.root?.let { roots.add(it) }
        }
        if (roots.isEmpty()) {
            rootInActiveWindow?.let { roots.add(it) }
        }

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        roots.forEach { queue.addLast(it) }

        var visited = 0
        while (queue.isNotEmpty() && visited < 450) {
            val node = queue.removeFirst()
            visited++

            if (node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                val viewId = node.viewIdResourceName.orEmpty()

                if (!rect.isEmpty && (text.isNotBlank() || desc.isNotBlank() || viewId.isNotBlank())) {
                    val clickableNode = findClickableAncestor(node)
                    val clickableBounds = Rect()
                    if (clickableNode != null) {
                        clickableNode.getBoundsInScreen(clickableBounds)
                    } else {
                        clickableBounds.set(rect)
                    }

                    result.add(
                        AccessibilityCandidate(
                            text = text,
                            contentDescription = desc,
                            viewId = viewId,
                            packageName = node.packageName?.toString().orEmpty(),
                            bounds = clickableBounds,
                            isClickable = clickableNode != null,
                            isEditable = node.isEditable,
                            nodeRef = clickableNode ?: node
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }

        return result
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= 4) {
            if (current.isClickable && current.isEnabled) {
                return current
            }
            current = current.parent
            depth++
        }
        return null
    }

    private fun dispatchTap(x: Float, y: Float) {
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        dispatchGesture(gesture, null, null)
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

        fun dispatchWinkAction(action: WinkAction): Boolean {
            val service = instance ?: return false
            service.performWinkAction(action)
            return true
        }
    }
}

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
import com.example.vision.GazeEngineBus
import com.example.vision.ScrollDirection
import com.example.vision.WinkAction
import kotlin.math.hypot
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

data class WinkTargetResolution(
    val candidate: AccessibilityCandidate?,
    val isHeatmapSnap: Boolean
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
        screenHeight: Int,
        gazeNormX: Float = 0.5f,
        gazeNormY: Float = 0.5f,
        heatmapSnapRadiusPx: Float = 260f
    ): AccessibilityCandidate? = resolveTarget(
        action = action,
        candidates = candidates,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        gazeNormX = gazeNormX,
        gazeNormY = gazeNormY,
        heatmapSnapRadiusPx = heatmapSnapRadiusPx
    ).candidate

    fun resolveTarget(
        action: WinkAction,
        candidates: List<AccessibilityCandidate>,
        screenWidth: Int,
        screenHeight: Int,
        gazeNormX: Float = 0.5f,
        gazeNormY: Float = 0.5f,
        heatmapSnapRadiusPx: Float = 260f
    ): WinkTargetResolution {
        // Priority 1: Skip / Close Ad or Video Stream overlay on right side
        val adSkipCandidate = findBestAdSkipOrClose(candidates, screenWidth, screenHeight)
        if (adSkipCandidate != null) {
            return WinkTargetResolution(adSkipCandidate, isHeatmapSnap = false)
        }

        // Priority 2: Social video action depending on Right (Like) vs Left (Share/Send)
        val socialCandidate = when (action) {
            WinkAction.RIGHT_LIKE_OR_CLOSE -> findBestLikeTarget(candidates, screenWidth)
            WinkAction.LEFT_SHARE_OR_CLOSE -> findBestShareTarget(candidates, screenWidth)
        }
        if (socialCandidate != null) {
            return WinkTargetResolution(socialCandidate, isHeatmapSnap = false)
        }

        // Priority 3: Normal phone operation -> snap to clickable UI element near Gaze Heatmap cursor
        val gazeX = (gazeNormX * screenWidth).toInt()
        val gazeY = (gazeNormY * screenHeight).toInt()
        val nearest = findNearestClickableToGaze(candidates, gazeX, gazeY, heatmapSnapRadiusPx)
        return WinkTargetResolution(nearest, isHeatmapSnap = nearest != null)
    }

    private fun findNearestClickableToGaze(
        candidates: List<AccessibilityCandidate>,
        gazeX: Int,
        gazeY: Int,
        maxRadiusPx: Float
    ): AccessibilityCandidate? {
        var best: AccessibilityCandidate? = null
        var bestDist = Float.MAX_VALUE

        for (c in candidates) {
            if (!c.isClickable) continue
            if (c.bounds.contains(gazeX, gazeY)) {
                return c
            }
            val dist = hypot(
                (c.bounds.centerX() - gazeX).toFloat(),
                (c.bounds.centerY() - gazeY).toFloat()
            )
            if (dist <= maxRadiusPx && dist < bestDist) {
                bestDist = dist
                best = c
            }
        }
        return best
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
                (cy <= heightBoundaryTop(screenHeight) || cy >= screenHeight * 0.62f)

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

    private fun heightBoundaryTop(screenHeight: Int): Float = screenHeight * 0.30f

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
        // Node inspection occurs on demand during wink actions.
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

            val startX: Float
            val startY: Float
            val endX: Float
            val endY: Float
            val controlX: Float
            val controlY: Float

            when (direction) {
                ScrollDirection.UP -> {
                    val cx = width * 0.5f
                    startX = (cx + Random.nextInt(-26, 27)).coerceIn(40f, width - 40f)
                    controlX = (cx + Random.nextInt(-20, 21)).coerceIn(40f, width - 40f)
                    endX = (cx + Random.nextInt(-18, 19)).coerceIn(40f, width - 40f)
                    startY = height * 0.75f
                    endY = height * 0.25f
                    controlY = (startY + endY) * 0.5f + Random.nextInt(-16, 17)
                }
                ScrollDirection.DOWN -> {
                    val cx = width * 0.5f
                    startX = (cx + Random.nextInt(-26, 27)).coerceIn(40f, width - 40f)
                    controlX = (cx + Random.nextInt(-20, 21)).coerceIn(40f, width - 40f)
                    endX = (cx + Random.nextInt(-18, 19)).coerceIn(40f, width - 40f)
                    startY = height * 0.25f
                    endY = height * 0.75f
                    controlY = (startY + endY) * 0.5f + Random.nextInt(-16, 17)
                }
                ScrollDirection.LEFT -> {
                    // Looking left -> swipe right-to-left (82% -> 18%)
                    val cy = height * 0.5f
                    startY = (cy + Random.nextInt(-24, 25)).coerceIn(60f, height - 60f)
                    controlY = (cy + Random.nextInt(-18, 19)).coerceIn(60f, height - 60f)
                    endY = (cy + Random.nextInt(-16, 17)).coerceIn(60f, height - 60f)
                    startX = width * 0.82f
                    endX = width * 0.18f
                    controlX = (startX + endX) * 0.5f + Random.nextInt(-16, 17)
                }
                ScrollDirection.RIGHT -> {
                    // Looking right -> swipe left-to-right (18% -> 82%)
                    val cy = height * 0.5f
                    startY = (cy + Random.nextInt(-24, 25)).coerceIn(60f, height - 60f)
                    controlY = (cy + Random.nextInt(-18, 19)).coerceIn(60f, height - 60f)
                    endY = (cy + Random.nextInt(-16, 17)).coerceIn(60f, height - 60f)
                    startX = width * 0.18f
                    endX = width * 0.82f
                    controlX = (startX + endX) * 0.5f + Random.nextInt(-16, 17)
                }
            }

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

    fun performWinkAction(
        action: WinkAction,
        gazeNormX: Float,
        gazeNormY: Float,
        onSnapFeedback: (rawX: Float, rawY: Float, snappedX: Float, snappedY: Float) -> Unit = { _, _, _, _ -> }
    ) {
        mainHandler.post {
            val (width, height) = getScreenDimensions()
            if (width <= 0 || height <= 0) return@post

            val snapRadiusPx = 96f * resources.displayMetrics.density
            val candidates = collectWindowCandidates()
            val resolution = AccessibilityTargetMatcher.resolveTarget(
                action = action,
                candidates = candidates,
                screenWidth = width,
                screenHeight = height,
                gazeNormX = gazeNormX,
                gazeNormY = gazeNormY,
                heatmapSnapRadiusPx = snapRadiusPx
            )

            val target = resolution.candidate
            if (target != null) {
                val tx = target.bounds.centerX().toFloat().coerceIn(8f, width - 8f)
                val ty = target.bounds.centerY().toFloat().coerceIn(8f, height - 8f)
                val clicked = target.nodeRef?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                if (!clicked) {
                    dispatchTap(tx, ty)
                }
                val normTx = (tx / width).coerceIn(0f, 1f)
                val normTy = (ty / height).coerceIn(0f, 1f)
                GazeEngineBus.recordHeatmapClick(normTx, normTy)
                if (resolution.isHeatmapSnap) {
                    onSnapFeedback(gazeNormX, gazeNormY, normTx, normTy)
                }
                return@post
            }

            val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
            if (AccessibilityTargetMatcher.isSocialVideoPackage(activePkg)) {
                val fallbackX = width * 0.91f
                val fallbackY = when (action) {
                    WinkAction.RIGHT_LIKE_OR_CLOSE -> height * 0.56f
                    WinkAction.LEFT_SHARE_OR_CLOSE -> height * 0.72f
                }
                dispatchTap(fallbackX, fallbackY)
                GazeEngineBus.recordHeatmapClick(fallbackX / width, fallbackY / height)
                return@post
            }

            // Normal phone operation fallback: tap directly on the marked gaze heatmap coordinate
            val tapX = (gazeNormX * width).coerceIn(12f, width - 12f)
            val tapY = (gazeNormY * height).coerceIn(12f, height - 12f)
            dispatchTap(tapX, tapY)
            GazeEngineBus.recordHeatmapClick(gazeNormX, gazeNormY)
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
                val clickableNode = findClickableAncestor(node)

                if (!rect.isEmpty && (text.isNotBlank() || desc.isNotBlank() || viewId.isNotBlank() || clickableNode != null)) {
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

        fun dispatchWinkAction(
            action: WinkAction,
            gazeNormX: Float,
            gazeNormY: Float,
            onSnapFeedback: (rawX: Float, rawY: Float, snappedX: Float, snappedY: Float) -> Unit = { _, _, _, _ -> }
        ): Boolean {
            val service = instance ?: return false
            service.performWinkAction(action, gazeNormX, gazeNormY, onSnapFeedback)
            return true
        }
    }
}

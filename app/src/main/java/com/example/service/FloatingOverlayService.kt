package com.example.service

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.context.LocalContextCollector
import com.example.data.GazeSettings
import com.example.data.GazeSettingsRepository
import com.example.vision.FaceGazeAnalyzer
import com.example.vision.GazeEngineBus
import com.example.vision.OverlayStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class FloatingOverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepository: GazeSettingsRepository
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var faceGazeAnalyzer: FaceGazeAnalyzer
    private lateinit var localContextCollector: LocalContextCollector

    private var cameraProvider: ProcessCameraProvider? = null
    private var currentSettings = GazeSettings()

    private var overlayView: LinearLayout? = null
    private var statusDotView: View? = null
    private var statusIconView: ImageView? = null
    private var statusLabelView: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var heatmapOverlayView: GazeHeatmapOverlayView? = null
    private var lastHandledTapSeq: Long = 0L

    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settingsRepository = GazeSettingsRepository(applicationContext)
        localContextCollector = LocalContextCollector(applicationContext)
        cameraExecutor = Executors.newSingleThreadExecutor()

        faceGazeAnalyzer = FaceGazeAnalyzer(
            onScrollGestureDetected = { direction ->
                AutoScrollAccessibilityService.dispatchScroll(
                    direction = direction,
                    durationMs = currentSettings.scrollDurationMs
                )
            },
            onWinkDetected = { winkAction, gazeX, gazeY ->
                AutoScrollAccessibilityService.dispatchWinkAction(
                    action = winkAction,
                    gazeNormX = gazeX,
                    gazeNormY = gazeY,
                    onSnapFeedback = { rawX, rawY, snappedX, snappedY ->
                        faceGazeAnalyzer.recordHeatmapSnap(rawX, rawY, snappedX, snappedY)
                    }
                )
            },
            onAdaptiveProfileUpdated = { profile ->
                persistenceScope.launch {
                    settingsRepository.saveAdaptiveProfile(profile)
                }
            }
        )

        createNotificationChannel()
        startForegroundCompat()

        if (!hasRequiredPermissions()) {
            Log.w(TAG, "Missing required permissions; stopping FloatingOverlayService")
            stopSelf()
            return
        }

        GazeEngineBus.setServiceRunning(true)
        localContextCollector.start()
        setupHeatmapOverlay()
        setupFloatingPillOverlay()
        observeSettingsAndTelemetry()
        startFrontCameraAnalysis()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                val nowPaused = GazeEngineBus.togglePaused()
                faceGazeAnalyzer.isPaused = nowPaused
                updateNotification()
            }
            ACTION_STOP -> {
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun hasRequiredPermissions(): Boolean {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val hasOverlay = Settings.canDrawOverlays(this)
        return hasCamera && hasOverlay
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(isPaused = GazeEngineBus.telemetry.value.isPaused)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(isPaused: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingOverlayService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = getString(
            if (isPaused) R.string.notification_title_paused else R.string.notification_title_active
        )
        val text = getString(
            if (isPaused) R.string.notification_text_paused else R.string.notification_text_active
        )
        val toggleLabel = getString(if (isPaused) R.string.action_resume else R.string.action_pause)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, toggleLabel, toggleIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(GazeEngineBus.telemetry.value.isPaused))
    }

    private fun observeSettingsAndTelemetry() {
        lifecycleScope.launch {
            settingsRepository.adaptiveProfileFlow.collectLatest { savedProfile ->
                faceGazeAnalyzer.loadAdaptiveProfile(savedProfile)
                GazeEngineBus.updateAdaptiveProfile(savedProfile)
            }
        }

        lifecycleScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                faceGazeAnalyzer.updateSettings(settings)
                heatmapOverlayView?.visibility = if (
                    settings.heatmapOverlayEnabled && !GazeEngineBus.telemetry.value.isPaused
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        }

        lifecycleScope.launch {
            GazeEngineBus.telemetry.collectLatest { telemetry ->
                faceGazeAnalyzer.isPaused = telemetry.isPaused
                updateOverlayAppearance(telemetry.overlayStatus)

                val heatmap = heatmapOverlayView
                if (heatmap != null) {
                    val shouldShow = currentSettings.heatmapOverlayEnabled && !telemetry.isPaused
                    heatmap.visibility = if (shouldShow) View.VISIBLE else View.GONE
                    if (shouldShow) {
                        val faceActive = telemetry.overlayStatus != OverlayStatus.NO_FACE &&
                            telemetry.overlayStatus != OverlayStatus.PAUSED
                        heatmap.updateGaze(telemetry.gazeNormX, telemetry.gazeNormY, faceActive)
                        if (telemetry.tapSequenceId != lastHandledTapSeq) {
                            lastHandledTapSeq = telemetry.tapSequenceId
                            val tx = telemetry.lastTapNormX
                            val ty = telemetry.lastTapNormY
                            if (tx != null && ty != null) {
                                heatmap.triggerClickRipple(tx, ty)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startFrontCameraAnalysis() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            runCatching {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .apply {
                        setAnalyzer(cameraExecutor, faceGazeAnalyzer)
                    }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageAnalysis
                )
            }.onFailure { error ->
                Log.e(TAG, "Failed to bind CameraX front analysis in service", error)
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupHeatmapOverlay() {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        val heatmap = GazeHeatmapOverlayView(this)
        heatmapOverlayView = heatmap
        runCatching {
            windowManager.addView(heatmap, params)
        }.onFailure { error ->
            Log.w(TAG, "Unable to attach heatmap overlay", error)
            heatmapOverlayView = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingPillOverlay() {
        val density = resources.displayMetrics.density
        val minHeightPx = (48 * density).toInt()
        val padH = (14 * density).toInt()
        val padV = (10 * density).toInt()
        val dotSizePx = (12 * density).toInt()
        val iconSizePx = (18 * density).toInt()
        val gapPx = (8 * density).toInt()

        val background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28 * density
            setColor(Color.parseColor("#F5FFFFFF"))
            setStroke((1.2f * density).toInt(), Color.parseColor("#CBD5E1"))
        }

        val dotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#94A3B8"))
        }

        val dotView = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dotSizePx, dotSizePx).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            setBackground(dotDrawable)
        }

        val iconView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = gapPx
            }
            setImageResource(android.R.drawable.ic_menu_view)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
            visibility = View.GONE
        }

        val labelView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = gapPx
            }
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            text = getString(R.string.overlay_status_no_face)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = minHeightPx
            minimumWidth = minHeightPx
            setPadding(padH, padV, padH, padV)
            setBackground(background)
            elevation = 10 * density
            contentDescription = getString(R.string.overlay_content_desc)
            addView(dotView)
            addView(iconView)
            addView(labelView)
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val (screenW, screenH) = getScreenDimensions()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - (136 * density).toInt()).coerceAtLeast(16)
            y = (screenH * 0.28f).toInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val (w, h) = getScreenDimensions()
                        params.x = (initialX + dx).coerceIn(0, (w - container.width).coerceAtLeast(0))
                        params.y = (initialY + dy).coerceIn(0, (h - container.height).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        val nowPaused = GazeEngineBus.togglePaused()
                        faceGazeAnalyzer.isPaused = nowPaused
                        updateNotification()
                    } else {
                        snapPillToNearestEdge(container, params)
                    }
                    true
                }
                else -> false
            }
        }

        overlayView = container
        statusDotView = dotView
        statusIconView = iconView
        statusLabelView = labelView
        overlayParams = params

        runCatching {
            windowManager.addView(container, params)
        }.onFailure { error ->
            Log.e(TAG, "Failed to attach floating overlay view", error)
            stopSelf()
        }
    }

    private fun snapPillToNearestEdge(
        container: View,
        params: WindowManager.LayoutParams
    ) {
        val (screenW, _) = getScreenDimensions()
        val marginPx = (12 * resources.displayMetrics.density).toInt()
        val viewWidth = container.width.takeIf { it > 0 } ?: 120
        val targetX = if (params.x + viewWidth / 2 < screenW / 2) {
            marginPx
        } else {
            (screenW - viewWidth - marginPx).coerceAtLeast(marginPx)
        }

        ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                params.x = animator.animatedValue as Int
                if (container.isAttachedToWindow) {
                    runCatching { windowManager.updateViewLayout(container, params) }
                }
            }
            start()
        }
    }

    private fun updateOverlayAppearance(status: OverlayStatus) {
        val container = overlayView ?: return
        val dot = statusDotView ?: return
        val label = statusLabelView ?: return

        val (dotHex, borderHex, textRes) = when (status) {
            OverlayStatus.ACTIVE_FACE -> Triple("#10B981", "#6EE7B7", R.string.overlay_status_active)
            OverlayStatus.SCROLL_UP_TRIGGERED -> Triple("#0284C7", "#7DD3FC", R.string.overlay_status_scroll_up)
            OverlayStatus.SCROLL_DOWN_TRIGGERED -> Triple("#0284C7", "#7DD3FC", R.string.overlay_status_scroll_down)
            OverlayStatus.SCROLL_LEFT_TRIGGERED -> Triple("#0284C7", "#7DD3FC", R.string.overlay_status_scroll_left)
            OverlayStatus.SCROLL_RIGHT_TRIGGERED -> Triple("#0284C7", "#7DD3FC", R.string.overlay_status_scroll_right)
            OverlayStatus.RIGHT_WINK_TRIGGERED -> Triple("#EC4899", "#F9A8D4", R.string.overlay_status_wink_right)
            OverlayStatus.LEFT_WINK_TRIGGERED -> Triple("#6366F1", "#A5B4FC", R.string.overlay_status_wink_left)
            OverlayStatus.PAUSED -> Triple("#94A3B8", "#CBD5E1", R.string.overlay_status_paused)
            OverlayStatus.NO_FACE -> Triple("#94A3B8", "#CBD5E1", R.string.overlay_status_no_face)
        }

        (dot.background as? GradientDrawable)?.setColor(Color.parseColor(dotHex))
        val density = resources.displayMetrics.density
        (container.background as? GradientDrawable)?.setStroke(
            (1.5f * density).toInt(),
            Color.parseColor(borderHex)
        )
        label.setText(textRes)
    }

    @Suppress("DEPRECATION")
    private fun getScreenDimensions(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    override fun onDestroy() {
        runCatching { localContextCollector.stop() }
        runCatching { faceGazeAnalyzer.flushPendingLearning() }
        GazeEngineBus.setServiceRunning(false)
        runCatching { cameraProvider?.unbindAll() }
        runCatching { faceGazeAnalyzer.close() }
        runCatching { cameraExecutor.shutdown() }
        overlayView?.let { view ->
            if (view.isAttachedToWindow) {
                runCatching { windowManager.removeView(view) }
            }
        }
        overlayView = null
        heatmapOverlayView?.let { view ->
            if (view.isAttachedToWindow) {
                runCatching { windowManager.removeView(view) }
            }
        }
        heatmapOverlayView = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FloatingOverlayService"
        private const val CHANNEL_ID = "gazescroll_tracking_channel"
        private const val NOTIFICATION_ID = 4091

        const val ACTION_TOGGLE_PAUSE = "com.example.gazescroll.ACTION_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.example.gazescroll.ACTION_STOP"
    }
}

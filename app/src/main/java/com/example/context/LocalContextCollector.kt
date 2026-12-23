package com.example.context

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import com.example.vision.DevicePosture
import com.example.vision.DeviceSensorSnapshot
import com.example.vision.GazeEngineBus
import com.example.vision.WifiContextSnapshot
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 100% offline context collector combining physical inertial/light sensors and local
 * Wi-Fi radio metrics (without location permissions or internet traffic).
 */
class LocalContextCollector(private val context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false

    private var currentPosture = DevicePosture.VERT_MAO
    private var handJitterEma = 0f
    private var lastAccelMag = 9.81f
    private var hardwareLux = -1f
    private var lastEmitMs = 0L

    private val rssiHistory = ArrayDeque<Int>(12)
    private var latestWifiSnapshot = WifiContextSnapshot()

    private val wifiPollRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            refreshWifiContext()
            emitCombinedContext()
            mainHandler.postDelayed(this, WIFI_POLL_INTERVAL_MS)
        }
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (running) return
        running = true

        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { accel ->
            sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL)
        }
        sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { light ->
            sensorManager.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL)
        }

        registerNetworkObserver()
        refreshWifiContext()
        emitCombinedContext()
        mainHandler.postDelayed(wifiPollRunnable, WIFI_POLL_INTERVAL_MS)
    }

    fun snapshotOnce() {
        refreshWifiContext()
        emitCombinedContext()
    }

    fun stop() {
        running = false
        mainHandler.removeCallbacks(wifiPollRunnable)
        runCatching { sensorManager?.unregisterListener(this) }
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
                    ?: Surface.ROTATION_0

                val rawX = event.values[0]
                val rawY = event.values[1]
                val rawZ = event.values[2]

                // Remap X/Y according to active display rotation
                val (ax, ay) = when (rotation) {
                    Surface.ROTATION_90 -> -rawY to rawX
                    Surface.ROTATION_180 -> -rawX to -rawY
                    Surface.ROTATION_270 -> rawY to -rawX
                    else -> rawX to rawY
                }
                val az = rawZ

                val mag = sqrt(ax * ax + ay * ay + az * az)
                val deltaMag = abs(mag - lastAccelMag).coerceIn(0f, 8f)
                lastAccelMag = mag
                handJitterEma = handJitterEma * 0.85f + deltaMag * 0.15f

                currentPosture = classifyPosture(ax, ay, az)

                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= SENSOR_EMIT_THROTTLE_MS) {
                    lastEmitMs = now
                    emitCombinedContext()
                }
            }

            Sensor.TYPE_LIGHT -> {
                hardwareLux = event.values.firstOrNull()?.coerceAtLeast(0f) ?: -1f
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun classifyPosture(ax: Float, ay: Float, az: Float): DevicePosture {
        val norm = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(1f)
        val nx = ax / norm
        val ny = ay / norm
        val nz = az / norm
        val pitchRad = atan2(ny.toDouble(), sqrt((nx * nx + nz * nz).toDouble()))
        val pitchDeg = Math.toDegrees(pitchRad).toFloat()

        return when {
            abs(nx) > 0.72f && abs(ny) < 0.45f -> DevicePosture.DEITADO_LATERAL
            nz < -0.58f -> DevicePosture.DEITADO_SUPINO
            nz > 0.88f && abs(pitchDeg) < 22f -> DevicePosture.MESA_PLANO
            pitchDeg >= 52f -> DevicePosture.VERT_MAO
            else -> DevicePosture.INCLINADO
        }
    }

    private fun registerNetworkObserver() {
        val cm = connectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                mainHandler.post {
                    refreshWifiContext()
                    emitCombinedContext()
                }
            }

            override fun onLost(network: Network) {
                mainHandler.post {
                    refreshWifiContext()
                    emitCombinedContext()
                }
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                mainHandler.post {
                    refreshWifiContext(capabilities)
                    emitCombinedContext()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    @Suppress("DEPRECATION")
    private fun refreshWifiContext(knownCaps: NetworkCapabilities? = null) {
        val cm = connectivityManager
        val caps = knownCaps ?: runCatching {
            cm?.getNetworkCapabilities(cm.activeNetwork)
        }.getOrNull()

        val wifiEnabled = runCatching { wifiManager?.isWifiEnabled == true }.getOrDefault(false)
        val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val hasCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

        var rssi = -127
        var freqMhz = 0
        var linkSpeed = 0

        if (hasWifi) {
            val infoFromCaps: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps?.transportInfo as? WifiInfo
            } else {
                null
            }
            val wifiInfo = infoFromCaps ?: runCatching { wifiManager?.connectionInfo }.getOrNull()
            rssi = when {
                wifiInfo != null && wifiInfo.rssi in -120..-10 -> wifiInfo.rssi
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    caps != null &&
                    caps.signalStrength != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED -> {
                    caps.signalStrength
                }
                else -> -65
            }
            freqMhz = wifiInfo?.frequency ?: 0
            linkSpeed = wifiInfo?.linkSpeed ?: 0

            if (rssi in -120..-10) {
                rssiHistory.addLast(rssi)
                if (rssiHistory.size > 10) rssiHistory.removeFirst()
            }
        } else {
            rssiHistory.clear()
        }

        val stability = computeRssiStability()
        val transportLabel = when {
            hasWifi -> if (freqMhz >= 4900) "Wi-Fi 5G" else "Wi-Fi"
            hasCellular -> "Dados móveis"
            wifiEnabled -> "Wi-Fi sem conexão"
            else -> "Offline"
        }

        latestWifiSnapshot = WifiContextSnapshot(
            wifiEnabled = wifiEnabled,
            wifiConnected = hasWifi,
            transportLabel = transportLabel,
            rssiDbm = rssi,
            frequencyMhz = freqMhz,
            linkSpeedMbps = linkSpeed,
            signalStability = stability
        )
    }

    private fun computeRssiStability(): Float {
        if (rssiHistory.size < 3) return 1.0f
        val mean = rssiHistory.average().toFloat()
        var sumSq = 0f
        for (sample in rssiHistory) {
            val d = sample - mean
            sumSq += d * d
        }
        val stdDev = sqrt(sumSq / rssiHistory.size)
        // High stdDev (> 8 dBm) indicates changing physical location / walking
        return (1.0f - (stdDev / 10f)).coerceIn(0.2f, 1.0f)
    }

    private fun emitCombinedContext() {
        GazeEngineBus.updateDeviceAndWifiContext(
            wifi = latestWifiSnapshot,
            sensors = DeviceSensorSnapshot(
                posture = currentPosture,
                handMotionJitter = handJitterEma,
                hardwareLux = hardwareLux
            )
        )
    }

    companion object {
        private const val WIFI_POLL_INTERVAL_MS = 3000L
        private const val SENSOR_EMIT_THROTTLE_MS = 280L
    }
}

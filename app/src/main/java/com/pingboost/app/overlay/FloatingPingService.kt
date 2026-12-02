package com.pingboost.app.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.telephony.CellSignalStrength
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import com.pingboost.app.network.PingAnalyzer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FloatingPingService : Service() {
    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var pingJob: Job? = null

    companion object {
        const val ACTION_START = "com.pingboost.app.START_OVERLAY"
        const val ACTION_STOP = "com.pingboost.app.STOP_OVERLAY"
        const val EXTRA_HOST = "OVERLAY_HOST"
        const val EXTRA_PORT = "OVERLAY_PORT"
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { removeOverlay(); stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                val host = intent.getStringExtra(EXTRA_HOST) ?: "1.1.1.1"
                val port = intent.getIntExtra(EXTRA_PORT, 443)
                showOverlay(host, port)
            }
        }
        return START_STICKY
    }

    private fun showOverlay(host: String, port: Int) {
        removeOverlay()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC160B0E"))
            cornerRadius = 36f
            setStroke(3, Color.parseColor("#E51937"))
        }

        val tv = TextView(this).apply {
            text = "⚡ -- ms"
            setTextColor(Color.parseColor("#00E676"))
            textSize = 11f
            setPadding(16, 8, 16, 8)
            background = bg
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f
        tv.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager?.updateViewLayout(tv, params)
                    true
                }
                else -> false
            }
        }

        try {
            windowManager?.addView(tv, params)
            overlayView = tv
            _isRunning.value = true
            startPingLoop(host, port, tv)
        } catch (_: Exception) {
            _isRunning.value = false
        }
    }

    private fun readBatteryStats(): Pair<Int?, Float?> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return Pair(null, null)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val tempC = if (tempRaw != Int.MIN_VALUE && tempRaw > 0) tempRaw / 10f else null
        return Pair(pct, tempC)
    }

    private fun readSignalLabel(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "Net"
        val activeNet = cm.activeNetwork ?: return "NoNet"
        val caps = cm.getNetworkCapabilities(activeNet) ?: return "Net"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            val wifiMgr = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val rssi = wifiMgr?.connectionInfo?.rssi
            return if (rssi != null && rssi < 0) "WiFi ${rssi}dBm" else "WiFi"
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val dbm = try {
                    tm?.signalStrength?.cellSignalStrengths?.firstOrNull()?.dbm
                } catch (_: SecurityException) {
                    null
                }
                return if (dbm != null && dbm != CellSignalStrength.SIGNAL_STRENGTH_NONE_OR_UNKNOWN) {
                    "4G/5G ${dbm}dBm"
                } else {
                    "4G/5G"
                }
            }
            return "4G/5G"
        }
        return "Net"
    }

    private fun startPingLoop(host: String, port: Int, tv: TextView) {
        pingJob?.cancel()
        val analyzer = PingAnalyzer()
        pingJob = serviceScope.launch {
            while (isActive) {
                val stats = analyzer.measureServer(host, port)
                val (batPct, tempC) = readBatteryStats()
                val sigLabel = readSignalLabel()
                val batStr = batPct?.let { "${it}%" } ?: "--%"
                val tempStr = tempC?.let { String.format("%.1f°C", it) } ?: "--°C"

                if (stats.isReachable) {
                    val color = when {
                        stats.pingMs <= 50 -> "#00E676"
                        stats.pingMs <= 100 -> "#FFD600"
                        else -> "#FF5252"
                    }
                    tv.setTextColor(Color.parseColor(color))
                    tv.text = run {
                        val ovPrefs = applicationContext.getSharedPreferences("netboost_overlay_prefs", Context.MODE_PRIVATE)
                        val sPing = ovPrefs.getBoolean("show_ping_jitter", true)
                        val sTemp = ovPrefs.getBoolean("show_temp", false)
                        val sBat = ovPrefs.getBoolean("show_battery", false)
                        val sSig = ovPrefs.getBoolean("show_signal", false)
                        val parts = mutableListOf<String>()
                        if (sPing) parts.add("⚡ ${stats.pingMs}ms J:${stats.jitterMs}ms")
                        if (sBat) parts.add("🔋 $batStr")
                        if (sTemp) parts.add("🌡 $tempStr")
                        if (sSig) parts.add("📶 $sigLabel")
                        if (parts.isEmpty()) "⚡ ${stats.pingMs}ms J:${stats.jitterMs}ms" else parts.joinToString(" · ")
                    }
                } else {
                    tv.setTextColor(Color.parseColor("#FF5252"))
                    tv.text = "⚡ Timeout | 🔋$batStr $tempStr | 📶$sigLabel"
                }
                delay(2000L)
            }
        }
    }

    private fun removeOverlay() {
        pingJob?.cancel()
        overlayView?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }
        overlayView = null
        _isRunning.value = false
    }

    override fun onDestroy() {
        removeOverlay()
        serviceScope.cancel()
        super.onDestroy()
    }
}

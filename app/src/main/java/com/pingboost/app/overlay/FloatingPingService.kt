package com.pingboost.app.overlay

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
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
            textSize = 13f
            setPadding(28, 14, 28, 14)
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

    private fun startPingLoop(host: String, port: Int, tv: TextView) {
        pingJob?.cancel()
        val analyzer = PingAnalyzer()
        pingJob = serviceScope.launch {
            while (isActive) {
                val stats = analyzer.measureServer(host, port)
                if (stats.isReachable) {
                    val color = when {
                        stats.pingMs <= 50 -> "#00E676"
                        stats.pingMs <= 100 -> "#FFD600"
                        else -> "#FF5252"
                    }
                    tv.setTextColor(Color.parseColor(color))
                    tv.text = "⚡ ${stats.pingMs}ms | J:${stats.jitterMs}ms"
                } else {
                    tv.setTextColor(Color.parseColor("#FF5252"))
                    tv.text = "⚡ Timeout"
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

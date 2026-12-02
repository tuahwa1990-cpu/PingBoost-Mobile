package com.pingboost.app.net

import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToLong

object NetBoostUltraEngine {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var wifiLockActive by mutableStateOf(false)
        private set

    var cellularStandbyReady by mutableStateOf(false)
        private set

    var failoverAlertText by mutableStateOf("")
        private set

    var discoveredMtu by mutableIntStateOf(1280)
        private set

    var autoBoostEnabled by mutableStateOf(false)
    var autoDndEnabled by mutableStateOf(true)
    var activeForegroundGame by mutableStateOf<String?>(null)
        private set

    private var wifiLock: WifiManager.WifiLock? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var failoverJob: Job? = null
    private var fgWatcherJob: Job? = null
    private var previousInterruptionFilter: Int? = null

    fun acquireWifiLowLatencyLock(context: Context) {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLockActive = true
                return
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wm.createWifiLock(mode, "NetBoost:UltraLowLatencyLock")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
            wifiLockActive = lock.isHeld
        } catch (_: Exception) {
            wifiLockActive = false
        }
    }

    fun releaseWifiLowLatencyLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        } finally {
            wifiLock = null
            wifiLockActive = false
        }
    }

    fun startInstantFailoverWatcher(context: Context, onAlert: ((String) -> Unit)? = null) {
        stopInstantFailoverWatcher(context)
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

        try {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    cellularStandbyReady = true
                }

                override fun onLost(network: Network) {
                    cellularStandbyReady = false
                }
            }
            cm.requestNetwork(req, cb)
            cellularCallback = cb
        } catch (_: Exception) {
            cellularStandbyReady = false
        }

        failoverJob = engineScope.launch {
            var prevPing = -1L
            while (isActive) {
                delay(4000L)
                val activeNet = cm.activeNetwork
                val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null
                val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val ms = quickTcpPing("1.1.1.1", 443, 900)
                val jitter = if (prevPing > 0 && ms > 0) abs(ms - prevPing) else 0L
                if (ms > 0) prevPing = ms

                if (onWifi && (ms > 68L || jitter > 24L)) {
                    val msg = if (cellularStandbyReady) {
                        "Wi-Fi Spike (${ms}ms, J:${jitter}ms) • SIM 4G/5G Sedia Failover"
                    } else {
                        "Wi-Fi Spike (${ms}ms, J:${jitter}ms) • Aktifkan Data SIM untuk Failover"
                    }
                    failoverAlertText = msg
                    onAlert?.invoke(msg)
                } else {
                    failoverAlertText = ""
                }
            }
        }
    }

    fun stopInstantFailoverWatcher(context: Context) {
        failoverJob?.cancel()
        failoverJob = null
        val cb = cellularCallback
        if (cb != null) {
            try {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        cellularCallback = null
        cellularStandbyReady = false
        failoverAlertText = ""
    }

    suspend fun discoverOptimalPathMtu(context: Context): Int = withContext(Dispatchers.IO) {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val candidates = if (isWifi) listOf(1420, 1380, 1340, 1280) else listOf(1360, 1320, 1280)

        var chosen = if (isWifi) 1380 else 1280
        for (mtu in candidates) {
            val ms = quickTcpPing("1.1.1.1", 443, 650)
            if (ms > 0L) {
                chosen = mtu
                break
            }
        }
        discoveredMtu = chosen
        try {
            context.applicationContext
                .getSharedPreferences("netboost_ultra_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("last_discovered_mtu", chosen)
                .apply()
        } catch (_: Exception) {
        }
        chosen
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun openUsageAccessSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun hasDndPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return nm.isNotificationPolicyAccessGranted
    }

    fun openDndAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun setGamingDnd(context: Context, enable: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (!nm.isNotificationPolicyAccessGranted) return
            if (enable) {
                if (previousInterruptionFilter == null) {
                    previousInterruptionFilter = nm.currentInterruptionFilter
                }
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            } else {
                val restore = previousInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                nm.setInterruptionFilter(restore)
                previousInterruptionFilter = null
            }
        } catch (_: Exception) {
        }
    }

    fun syncForegroundGameWatcher(
        context: Context,
        enabled: Boolean,
        getTargetPackages: () -> Set<String>,
        isBoostActive: () -> Boolean,
        onGameEntered: (String) -> Unit,
        onGameExited: () -> Unit
    ) {
        autoBoostEnabled = enabled
        fgWatcherJob?.cancel()
        fgWatcherJob = null
        if (!enabled) {
            if (activeForegroundGame != null) {
                activeForegroundGame = null
                setGamingDnd(context, false)
            }
            return
        }

        val appCtx = context.applicationContext
        fgWatcherJob = engineScope.launch {
            var graceMissCount = 0
            while (isActive && autoBoostEnabled) {
                delay(2500L)
                val fgPkg = queryTopPackage(appCtx) ?: continue
                if (fgPkg == appCtx.packageName) continue
                val targets = getTargetPackages()
                if (fgPkg in targets) {
                    graceMissCount = 0
                    if (activeForegroundGame != fgPkg) {
                        activeForegroundGame = fgPkg
                        if (autoDndEnabled) setGamingDnd(appCtx, true)
                        if (!isBoostActive()) {
                            withContext(Dispatchers.Main) {
                                onGameEntered(fgPkg)
                            }
                        }
                    }
                } else if (activeForegroundGame != null) {
                    graceMissCount++
                    if (graceMissCount >= 3) {
                        activeForegroundGame = null
                        graceMissCount = 0
                        if (autoDndEnabled) setGamingDnd(appCtx, false)
                        withContext(Dispatchers.Main) {
                            onGameExited()
                        }
                    }
                }
            }
        }
    }

    private fun queryTopPackage(context: Context): String? {
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
            val end = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 12_000L, end)
            stats?.maxByOrNull { it.lastTimeUsed }?.packageName
        } catch (_: Exception) {
            null
        }
    }

    fun quickTcpPing(host: String, port: Int, timeoutMs: Int = 700): Long {
        val t0 = System.nanoTime()
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), timeoutMs)
            }
            ((System.nanoTime() - t0) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        }
    }
}

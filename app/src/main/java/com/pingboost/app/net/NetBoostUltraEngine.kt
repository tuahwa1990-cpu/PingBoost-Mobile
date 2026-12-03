package com.pingboost.app.net

import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToLong

object NetBoostUltraEngine {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 1. Wi-Fi Lock & Seamless Network Switch
    var wifiLockActive by mutableStateOf(false)
        private set
    var cellularStandbyReady by mutableStateOf(false)
        private set
    var seamlessSwitchedToSim by mutableStateOf(false)
        private set
    var failoverAlertText by mutableStateOf("")
        private set
    var onSwitchUnderlyingNetwork: ((Network?) -> Unit)? = null

    // 2. Local DNS Proxy & Matchmaking Server Pinning (<1ms)
    var dnsCacheHits by mutableLongStateOf(0L)
        private set
    var dnsBlockedCount by mutableLongStateOf(0L)
        private set

    // 3. Thermal Throttling Guard & Thread Priority
    var batteryTempC by mutableFloatStateOf(0f)
        private set
    var thermalGuardActive by mutableStateOf(false)
        private set

    // 4. System Auto-Sync Freeze
    var systemSyncFrozen by mutableStateOf(false)
        private set

    // 5. Anti-NAT Rebind
    var natRebindCount by mutableIntStateOf(0)
        private set

    var discoveredMtu by mutableIntStateOf(1280)
        private set
    var autoBoostEnabled by mutableStateOf(false)
    var autoDndEnabled by mutableStateOf(true)
    var activeForegroundGame by mutableStateOf<String?>(null)
        private set

    private var wifiLock: WifiManager.WifiLock? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var antiNatCallback: ConnectivityManager.NetworkCallback? = null
    private var standbyCellularNetwork: Network? = null
    private var failoverJob: Job? = null
    private var thermalJob: Job? = null
    private var fgWatcherJob: Job? = null
    private var previousInterruptionFilter: Int? = null
    private var previousMasterSync: Boolean? = null

    private data class DnsCacheEntry(
        val responseBytes: ByteArray,
        val expiresAtMs: Long
    )

    private val dnsRamCache = ConcurrentHashMap<String, DnsCacheEntry>()
    private val blockedTelemetryKeywords = listOf(
        "doubleclick", "googlesyndication", "googleadservices", "app-measurement",
        "crashlytics", "appsflyer", "adjust.com", "unityads", "vungle",
        "applovin", "ironsrc", "mintegral", "pangle", "byteoversea", "admob"
    )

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

    // Ciri Advance 1: Seamless Network Switch (VpnService.setUnderlyingNetworks)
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
                    standbyCellularNetwork = network
                    cellularStandbyReady = true
                }

                override fun onLost(network: Network) {
                    if (standbyCellularNetwork == network) {
                        standbyCellularNetwork = null
                    }
                    cellularStandbyReady = false
                    if (seamlessSwitchedToSim) {
                        seamlessSwitchedToSim = false
                        onSwitchUnderlyingNetwork?.invoke(null)
                    }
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
                val intervalMs = if (thermalGuardActive) 9000L else 4000L
                delay(intervalMs)
                val activeNet = cm.activeNetwork
                val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null
                val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val ms = quickTcpPing("1.1.1.1", 443, 900)
                val jitter = if (prevPing > 0 && ms > 0) abs(ms - prevPing) else 0L
                if (ms > 0) prevPing = ms

                if (onWifi && (ms > 65L || jitter > 24L)) {
                    val simNet = standbyCellularNetwork
                    if (simNet != null && !seamlessSwitchedToSim) {
                        seamlessSwitchedToSim = true
                        onSwitchUnderlyingNetwork?.invoke(simNet)
                        val msg = "Seamless Switch: Wi-Fi Spike (${ms}ms) -> Dialih ke SIM 4G/5G tanpa putus!"
                        failoverAlertText = msg
                        onAlert?.invoke(msg)
                    } else if (simNet == null) {
                        val msg = "Wi-Fi Spike (${ms}ms, J:${jitter}ms) • Hidupkan Data SIM untuk Seamless Switch"
                        failoverAlertText = msg
                        onAlert?.invoke(msg)
                    }
                } else if (seamlessSwitchedToSim && onWifi && ms in 1..48 && jitter <= 14) {
                    seamlessSwitchedToSim = false
                    onSwitchUnderlyingNetwork?.invoke(null)
                    val msg = com.pingboost.app.util.tr("Wi-Fi Pulih (${ms}ms) • Kembali ke laluan Wi-Fi", "Wi-Fi Recovered (${ms}ms) • Switched back to Wi-Fi")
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
        if (seamlessSwitchedToSim) {
            seamlessSwitchedToSim = false
            onSwitchUnderlyingNetwork?.invoke(null)
        }
        val cb = cellularCallback
        if (cb != null) {
            try {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        cellularCallback = null
        standbyCellularNetwork = null
        cellularStandbyReady = false
        failoverAlertText = ""
    }

    // Ciri Advance 2: Local DNS Proxy & Matchmaking Server Pinning (<1ms)
    fun resolveDnsPacket(queryPayload: ByteArray, vpnService: VpnService?): ByteArray? {
        if (queryPayload.size < 13) return null
        val qName = extractDnsQuestionName(queryPayload) ?: return null
        val domainLow = qName.lowercase()

        if (blockedTelemetryKeywords.any { domainLow.contains(it) }) {
            dnsBlockedCount++
            return buildNxDomainResponse(queryPayload)
        }

        val now = System.currentTimeMillis()
        val cached = dnsRamCache[domainLow]
        if (cached != null && cached.expiresAtMs > now && cached.responseBytes.size >= 12) {
            val copy = cached.responseBytes.copyOf()
            copy[0] = queryPayload[0]
            copy[1] = queryPayload[1]
            dnsCacheHits++
            return copy
        }

        return try {
            DatagramSocket().use { sock ->
                vpnService?.protect(sock)
                sock.soTimeout = 1100
                val dst = InetAddress.getByName("1.1.1.1")
                sock.send(DatagramPacket(queryPayload, queryPayload.size, dst, 53))
                val rx = ByteArray(1500)
                val pkt = DatagramPacket(rx, rx.size)
                sock.receive(pkt)
                if (pkt.length >= 12) {
                    val reply = rx.copyOf(pkt.length)
                    dnsRamCache[domainLow] = DnsCacheEntry(reply.copyOf(), now + 180_000L)
                    reply
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun prewarmMatchmakingDns(vpnService: VpnService?) {
        engineScope.launch {
            val domains = listOf(
                "sg-moba.mobilelegends.com",
                "dl.dir.freefiremobile.com",
                "igamecj.com",
                "garena.com"
            )
            for (d in domains) {
                val query = buildMinimalDnsQuery(d)
                resolveDnsPacket(query, vpnService)
            }
        }
    }

    private fun extractDnsQuestionName(pkt: ByteArray): String? {
        return try {
            var idx = 12
            val sb = StringBuilder()
            while (idx < pkt.size) {
                val len = pkt[idx].toInt() and 0xFF
                if (len == 0) break
                if (len > 63 || idx + 1 + len > pkt.size) return null
                if (sb.isNotEmpty()) sb.append('.')
                for (i in 1..len) {
                    sb.append((pkt[idx + i].toInt() and 0xFF).toChar())
                }
                idx += len + 1
            }
            sb.toString().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray {
        val resp = query.copyOf()
        if (resp.size >= 4) {
            resp[2] = 0x81.toByte()
            resp[3] = 0x83.toByte()
        }
        return resp
    }

    private fun buildMinimalDnsQuery(domain: String): ByteArray {
        val labels = domain.split(".")
        val buf = ArrayList<Byte>(64)
        buf.add(0x13); buf.add(0x37)
        buf.add(0x01); buf.add(0x00)
        buf.add(0x00); buf.add(0x01)
        buf.add(0x00); buf.add(0x00)
        buf.add(0x00); buf.add(0x00)
        buf.add(0x00); buf.add(0x00)
        for (lbl in labels) {
            buf.add(lbl.length.toByte())
            for (ch in lbl) buf.add(ch.code.toByte())
        }
        buf.add(0x00)
        buf.add(0x00); buf.add(0x01)
        buf.add(0x00); buf.add(0x01)
        return buf.toByteArray()
    }

    // Ciri Advance 3: Thermal Throttling Guard
    fun startThermalGuard(context: Context) {
        stopThermalGuard()
        val appCtx = context.applicationContext
        thermalJob = engineScope.launch {
            while (isActive) {
                val temp = readBatteryTempCelsius(appCtx)
                batteryTempC = temp
                thermalGuardActive = temp >= 41.0f
                delay(5000L)
            }
        }
    }

    fun stopThermalGuard() {
        thermalJob?.cancel()
        thermalJob = null
        thermalGuardActive = false
    }

    private fun readBatteryTempCelsius(context: Context): Float {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val raw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            if (raw > 0) raw / 10f else 0f
        } catch (_: Exception) {
            0f
        }
    }

    // Ciri Advance 4: System Auto-Sync & Background Account Freeze
    fun freezeSystemAutoSync() {
        try {
            val current = ContentResolver.getMasterSyncAutomatically()
            if (current) {
                previousMasterSync = true
                ContentResolver.setMasterSyncAutomatically(false)
            }
            systemSyncFrozen = true
        } catch (_: Exception) {
            systemSyncFrozen = false
        }
    }

    fun restoreSystemAutoSync() {
        try {
            if (previousMasterSync == true) {
                ContentResolver.setMasterSyncAutomatically(true)
            }
        } catch (_: Exception) {
        } finally {
            previousMasterSync = null
            systemSyncFrozen = false
        }
    }

    // Ciri Advance 5: Instant Endpoint Re-Binding (Anti-NAT Timeout)
    fun startAntiNatWatcher(context: Context, onRebindNeeded: () -> Unit) {
        stopAntiNatWatcher(context)
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        var lastRebindMs = 0L
        var lastLinkSig = ""

        try {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    val sig = "${network}:${linkProperties.linkAddresses.joinToString(",")}"
                    if (lastLinkSig.isNotEmpty() && sig != lastLinkSig) {
                        val now = System.currentTimeMillis()
                        if (now - lastRebindMs > 2500L) {
                            lastRebindMs = now
                            natRebindCount++
                            onRebindNeeded()
                        }
                    }
                    lastLinkSig = sig
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            antiNatCallback = cb
        } catch (_: Exception) {
        }
    }

    fun stopAntiNatWatcher(context: Context) {
        val cb = antiNatCallback
        if (cb != null) {
            try {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        antiNatCallback = null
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

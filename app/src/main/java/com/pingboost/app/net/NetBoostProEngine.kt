package com.pingboost.app.net

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

data class BurstProbeResult(
    val host: String,
    val port: Int,
    val mode: String,
    val avgMs: Double,
    val p50Ms: Double,
    val p99Ms: Double,
    val jitterMs: Double,
    val lossPct: Int,
    val optimalMtu: Int,
    val grade: String
) {
    fun toSummary(): String {
        val avgStr = String.format(Locale.US, "%.1f", avgMs)
        val p99Str = String.format(Locale.US, "%.1f", p99Ms)
        val jitStr = String.format(Locale.US, "%.1f", jitterMs)
        val displayHost = if (host.contains(":")) "[$host]" else host
        return "[$grade | $mode] $displayHost:$port\n" +
            "Avg ${avgStr}ms · P99 ${p99Str}ms · Jitter ${jitStr}ms · Loss ${lossPct}%\n" +
            com.pingboost.app.util.tr("Auto-MTU Optimum: $optimalMtu", "Optimal Auto-MTU: $optimalMtu")
    }
}

data class WarpEndpointResult(
    val ip: String,
    val port: Int,
    val avgMs: Double,
    val maxMs: Double,
    val lossPct: Int,
    val directMs: Double? = null,
    val isIpv6: Boolean = false
) {
    fun toSummary(): String {
        val avgStr = String.format(Locale.US, "%.1f", avgMs)
        val maxStr = String.format(Locale.US, "%.1f", maxMs)
        val protoTag = if (isIpv6) "IPv6-Native (Pintas 464XLAT)" else "IPv4"
        val displayHost = if (isIpv6) "[$ip]" else ip
        val directInfo = if (directMs != null) {
            val dStr = String.format(Locale.US, "%.1f", directMs)
            val verdict = if (avgMs + 3.0 < directMs) {
                com.pingboost.app.util.tr("Saranan: GUNA VPS (lebih pantas daripada Direct)", "Recommendation: USE VPS (faster than Direct)")
            } else {
                com.pingboost.app.util.tr("Saranan: Uji Direct (VPS OFF) jika ping game >30ms", "Recommendation: Test Direct (VPS OFF) if game ping >30ms")
            }
            "\nDirect 5G/4G: ${dStr}ms\n$verdict"
        } else ""
        return "[$protoTag] $displayHost:$port\nAvg ${avgStr}ms · Max ${maxStr}ms · Loss ${lossPct}%$directInfo"
    }
}

data class MtuKaTuningResult(
    val optimalMtu: Int,
    val optimalKa: Int,
    val networkLabel: String,
    val avgMs: Double,
    val jitterMs: Double
) {
    fun toSummary(): String {
        val avgStr = String.format(Locale.US, "%.1f", avgMs)
        val jitStr = String.format(Locale.US, "%.1f", jitterMs)
        return "Auto-MTU: $optimalMtu · Auto-KA: ${optimalKa}s ($networkLabel)\n" +
            "Avg ${avgStr}ms · Jitter ${jitStr}ms (Disimpan ke .conf & Profil)"
    }
}

object NetBoostProEngine {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var rrcJob: Job? = null
    private val rrcRunning = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var dualJob: Job? = null
    private val dualRunning = AtomicBoolean(false)
    private val relayVerified = AtomicBoolean(false)
    private val dualSeq = AtomicInteger(1)
    @Volatile private var wifiNetwork: Network? = null
    @Volatile private var cellNetwork: Network? = null
    private var wifiCb: ConnectivityManager.NetworkCallback? = null
    private var cellCb: ConnectivityManager.NetworkCallback? = null
    private var wifiSocket: DatagramSocket? = null
    private var cellSocket: DatagramSocket? = null

    // Pemantau Auto-ON Dual-Path + Pengejut Laluan Selular Sekunder (tanpa Developer Options)
    private val autoWatcherStarted = AtomicBoolean(false)
    private val cellWakeLockObj = Any()
    @Volatile private var autoWifiPresent = false
    @Volatile private var autoCellPresent = false
    @Volatile private var latestConfigText: String = ""
    @Volatile private var autoDualUiListener: ((Boolean, String) -> Unit)? = null
    private var autoWifiCb: ConnectivityManager.NetworkCallback? = null
    private var autoCellCb: ConnectivityManager.NetworkCallback? = null
    private var cellWakeCb: ConnectivityManager.NetworkCallback? = null
    private var mobileDataObserver: ContentObserver? = null

    private val safeDnsKeepWarm = byteArrayOf(
        0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x03, 0x6f, 0x6e, 0x65, 0x03, 0x6f, 0x6e, 0x65, 0x03, 0x6f, 0x6e, 0x65,
        0x03, 0x6f, 0x6e, 0x65, 0x00, 0x00, 0x01, 0x00, 0x01
    )

    fun parseEndpoint(configText: String): Pair<String, Int> {
        for (line in configText.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("Endpoint", ignoreCase = true) && trimmed.contains("=")) {
                val rhs = trimmed.substringAfter("=").trim()
                if (rhs.startsWith("[")) {
                    val closeIdx = rhs.indexOf(']')
                    if (closeIdx > 1) {
                        val host = rhs.substring(1, closeIdx).trim()
                        val portPart = rhs.substring(closeIdx + 1).removePrefix(":").trim()
                        val port = portPart.toIntOrNull() ?: 2408
                        if (host.isNotEmpty()) return host to port
                    }
                } else {
                    val host = rhs.substringBefore(":").trim()
                    val port = rhs.substringAfter(":", "2408").trim().toIntOrNull() ?: 2408
                    if (host.isNotEmpty()) return host to port
                }
            }
        }
        return "188.114.97.1" to 2408
    }

    fun replaceEndpoint(configText: String, newHost: String, newPort: Int = 2408): String {
        val formattedHost = if (newHost.contains(":") && !newHost.startsWith("[")) {
            "[" + newHost + "]"
        } else {
            newHost
        }
        val endpointLine = "Endpoint = " + formattedHost + ":" + newPort
        var replaced = false
        val out = configText.lines().map { ln ->
            val t = ln.trim()
            if (t.startsWith("Endpoint", ignoreCase = true) && t.contains("=")) {
                replaced = true
                endpointLine
            } else {
                ln
            }
        }
        return if (replaced) {
            out.joinToString("\n")
        } else {
            configText.trimEnd() + "\n" + endpointLine + "\n"
        }
    }

    fun applyMtuAndKaToConfig(configText: String, mtu: Int, keepalive: Int): String {
        if (configText.isBlank()) return configText
        var hasMtu = false
        var hasKa = false
        val lines = configText.lines().map { ln ->
            val t = ln.trim()
            when {
                t.startsWith("MTU", ignoreCase = true) && t.contains("=") -> {
                    hasMtu = true
                    "MTU = $mtu"
                }
                t.startsWith("PersistentKeepalive", ignoreCase = true) && t.contains("=") -> {
                    hasKa = true
                    "PersistentKeepalive = $keepalive"
                }
                else -> ln
            }
        }.toMutableList()

        if (!hasMtu) {
            val ifaceIdx = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
            if (ifaceIdx >= 0) {
                lines.add(ifaceIdx + 1, "MTU = $mtu")
            } else {
                lines.add("MTU = $mtu")
            }
        }
        if (!hasKa) {
            lines.add("PersistentKeepalive = $keepalive")
        }
        return lines.joinToString("\n")
    }

    fun isRrcWarmerActive(): Boolean = rrcRunning.get()
    fun isDualPathActive(): Boolean = dualRunning.get()
    fun hasBothWifiAndSim(): Boolean = autoWifiPresent && autoCellPresent

    private fun isMobileDataToggleOn(context: Context): Boolean {
        return try {
            val cr = context.contentResolver
            val main = Settings.Global.getInt(cr, "mobile_data", -1)
            if (main == 1) return true
            if (main == 0) return false
            val s0 = Settings.Global.getInt(cr, "mobile_data0", 0)
            val s1 = Settings.Global.getInt(cr, "mobile_data1", 0)
            s0 == 1 || s1 == 1
        } catch (_: Exception) {
            false
        }
    }

    fun getDualPathStatus(): String {
        if (!dualRunning.get()) {
            return when {
                autoWifiPresent && autoCellPresent -> com.pingboost.app.util.tr("Auto Dual-Path: Sedia (Wi-Fi + Data SIM)", "Auto Dual-Path: Ready (Wi-Fi + Cellular)")
                autoWifiPresent -> com.pingboost.app.util.tr("Auto Dual-Path: OFF (Wi-Fi sahaja)", "Auto Dual-Path: OFF (Wi-Fi only)")
                autoCellPresent -> com.pingboost.app.util.tr("Auto Dual-Path: OFF (Data SIM sahaja)", "Auto Dual-Path: OFF (Cellular only)")
                else -> com.pingboost.app.util.tr("Dual-Path: Tidak aktif", "Dual-Path: Inactive")
            }
        }
        val hasW = wifiNetwork != null || autoWifiPresent
        val hasC = cellNetwork != null || autoCellPresent
        val relayTag = if (relayVerified.get()) com.pingboost.app.util.tr("Relay VPS Aktif", "VPS Relay Active") else "Auto-ON Selamat"
        return when {
            hasW && hasC -> "Dual-Path ($relayTag): Wi-Fi + Data SIM serentak"
            hasW -> com.pingboost.app.util.tr("Dual-Path ($relayTag): Wi-Fi sahaja aktif", "Dual-Path ($relayTag): Wi-Fi only active")
            hasC -> com.pingboost.app.util.tr("Dual-Path ($relayTag): Data SIM sahaja aktif", "Dual-Path ($relayTag): Cellular only active")
            else -> com.pingboost.app.util.tr("Dual-Path ($relayTag): Mengesan rangkaian...", "Dual-Path ($relayTag): Detecting network...")
        }
    }

    fun setAutoDualPathUiListener(listener: ((Boolean, String) -> Unit)?) {
        autoDualUiListener = listener
        if (listener != null) {
            val activeNow = dualRunning.get()
            val statusNow = getDualPathStatus()
            engineScope.launch(Dispatchers.Main) {
                autoDualUiListener?.invoke(activeNow, statusNow)
            }
        }
    }

    fun updateTrackedConfig(configText: String) {
        if (configText.isNotBlank()) {
            latestConfigText = configText
        }
    }

    // Kejutkan laluan Data SIM sekunder melalui requestNetwork apabila Wi-Fi & suis Data SIM kedua-duanya ON
    private fun syncCellularKeepAliveRequest(appCtx: Context) {
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val shouldWakeCell = autoWifiPresent && isMobileDataToggleOn(appCtx)
        synchronized(cellWakeLockObj) {
            if (shouldWakeCell) {
                if (cellWakeCb == null) {
                    val req = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build()
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            autoCellPresent = true
                            evaluateAutoDualPath(appCtx)
                        }

                        override fun onLost(network: Network) {
                            autoCellPresent = false
                            evaluateAutoDualPath(appCtx)
                        }
                    }
                    try {
                        cm.requestNetwork(req, cb)
                        cellWakeCb = cb
                    } catch (_: Exception) {
                        cellWakeCb = null
                    }
                }
            } else {
                cellWakeCb?.let { cb ->
                    try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
                }
                cellWakeCb = null
                if (!isMobileDataToggleOn(appCtx)) {
                    autoCellPresent = false
                }
            }
        }
    }

    fun ensureAutoDualPathWatcher(context: Context, configText: String) {
        updateTrackedConfig(configText)
        val appCtx = context.applicationContext
        if (!autoWatcherStarted.compareAndSet(false, true)) {
            syncCellularKeepAliveRequest(appCtx)
            evaluateAutoDualPath(appCtx)
            return
        }
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

        val wReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        autoWifiCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                autoWifiPresent = true
                syncCellularKeepAliveRequest(appCtx)
                evaluateAutoDualPath(appCtx)
            }

            override fun onLost(network: Network) {
                autoWifiPresent = false
                syncCellularKeepAliveRequest(appCtx)
                evaluateAutoDualPath(appCtx)
            }
        }

        autoCellCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                autoCellPresent = true
                evaluateAutoDualPath(appCtx)
            }

            override fun onLost(network: Network) {
                if (!autoWifiPresent || !isMobileDataToggleOn(appCtx)) {
                    autoCellPresent = false
                    evaluateAutoDualPath(appCtx)
                }
            }
        }

        try { cm.registerNetworkCallback(wReq, autoWifiCb!!) } catch (_: Exception) {}
        try { cm.registerNetworkCallback(cReq, autoCellCb!!) } catch (_: Exception) {}

        // Pantau suis pantas Mobile Data jika pengguna tukar ON/OFF semasa Wi-Fi sedang bersambung
        try {
            val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    syncCellularKeepAliveRequest(appCtx)
                    evaluateAutoDualPath(appCtx)
                }
            }
            mobileDataObserver = obs
            appCtx.contentResolver.registerContentObserver(
                Settings.Global.getUriFor("mobile_data"),
                false,
                obs
            )
        } catch (_: Exception) {}
    }

    fun evaluateAutoDualPath(context: Context) {
        val appCtx = context.applicationContext
        val bothReady = autoWifiPresent && autoCellPresent && isMobileDataToggleOn(appCtx)
        if (bothReady) {
            if (!dualRunning.get()) {
                startDualPath(appCtx, latestConfigText) { st ->
                    notifyAutoDualUi(dualRunning.get(), st)
                }
            } else {
                notifyAutoDualUi(true, getDualPathStatus())
            }
        } else {
            if (dualRunning.get()) {
                stopDualPath(appCtx)
            }
            notifyAutoDualUi(false, getDualPathStatus())
        }
    }

    private fun notifyAutoDualUi(active: Boolean, status: String) {
        engineScope.launch(Dispatchers.Main) {
            autoDualUiListener?.invoke(active, status)
        }
    }

    private fun acquireLowLatencyLocks(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        try {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null) {
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NetBoost::LowLatencyLock")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(2 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
        try {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "NetBoost::WifiLowLatency")
                wifiLock?.setReferenceCounted(false)
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseLowLatencyLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    suspend fun autoTuneMtuAndKeepalive(
        context: Context,
        configText: String
    ): MtuKaTuningResult = withContext(Dispatchers.IO) {
        val (host, _) = parseEndpoint(configText)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val netLabel = when {
            autoWifiPresent && autoCellPresent -> "Wi-Fi + Data SIM"
            isWifi -> "Wi-Fi"
            isCell -> "Data SIM 4G/5G"
            else -> com.pingboost.app.util.tr("Rangkaian Aktif", "Active Network")
        }

        val probeTarget = if (host.isNotBlank()) host else "1.1.1.1"
        val isV6 = probeTarget.contains(":")
        val pingBin = if (isV6) "/system/bin/ping6" else "/system/bin/ping"
        val samples = mutableListOf<Double>()
        try {
            val proc = ProcessBuilder(pingBin, "-c", "5", "-i", "0.2", "-W", "1", probeTarget)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            for (m in Regex("time=([0-9.]+)\\s*ms").findAll(out)) {
                m.groupValues[1].toDoubleOrNull()?.let { samples.add(it) }
            }
        } catch (_: Exception) {}

        val avgMs = if (samples.isNotEmpty()) samples.average() else 25.0
        var jitSum = 0.0
        for (i in 1 until samples.size) {
            jitSum += abs(samples[i] - samples[i - 1])
        }
        val jitterMs = if (samples.size > 1) jitSum / (samples.size - 1) else 3.0

        val bestMtu = selectFastestPassingMtu(probeTarget, isCellOnly = !isWifi)
        val bestKa = if (isWifi && !autoCellPresent && samples.size >= 4 && jitterMs < 3.5 && avgMs < 18.0) {
            25
        } else {
            15
        }

        MtuKaTuningResult(
            optimalMtu = bestMtu,
            optimalKa = bestKa,
            networkLabel = netLabel,
            avgMs = avgMs,
            jitterMs = jitterMs
        )
    }

    private fun selectFastestPassingMtu(host: String, isCellOnly: Boolean): Int {
        if (host.contains(":")) return 1280
        val candidates = if (isCellOnly) listOf(1280, 1320) else listOf(1280, 1320, 1380)
        var bestMtu = 1280
        var bestRtt = Double.MAX_VALUE

        for (wgMtu in candidates) {
            val icmpPayload = (wgMtu + 60) - 28
            try {
                val proc = ProcessBuilder(
                    "/system/bin/ping", "-M", "do", "-c", "2", "-i", "0.2", "-W", "1", "-s", "$icmpPayload", host
                ).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                val code = proc.waitFor()
                if (code == 0) {
                    val times = Regex("time=([0-9.]+)\\s*ms")
                        .findAll(out)
                        .mapNotNull { it.groupValues[1].toDoubleOrNull() }
                        .toList()
                    if (times.isNotEmpty()) {
                        val avg = times.average()
                        if (wgMtu == 1280) {
                            bestMtu = 1280
                            bestRtt = avg
                        } else if (avg + 0.5 < bestRtt) {
                            bestMtu = wgMtu
                            bestRtt = avg
                        }
                    }
                }
            } catch (_: Exception) {
                break
            }
        }
        return bestMtu
    }

    suspend fun runBurstTrainAndMtuProbe(
        context: Context,
        configText: String
    ): BurstProbeResult = withContext(Dispatchers.IO) {
        val (host, port) = parseEndpoint(configText)
        val isV6 = host.contains(":")
        val samples = mutableListOf<Double>()
        val totalProbes = 12
        var mode = "UDP-Relay"

        try {
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { sock ->
                try {
                    sock.sendBufferSize = 32768
                    sock.receiveBufferSize = 32768
                } catch (_: Exception) {}
                sock.soTimeout = 250
                val recvBuf = ByteArray(64)
                var timeouts = 0
                for (i in 0 until totalProbes) {
                    val payload = ByteBuffer.allocate(8)
                        .put("NBPR".toByteArray())
                        .putInt(i)
                        .array()
                    val t0 = System.nanoTime()
                    sock.send(DatagramPacket(payload, payload.size, addr, port))
                    try {
                        val rp = DatagramPacket(recvBuf, recvBuf.size)
                        sock.receive(rp)
                        samples.add((System.nanoTime() - t0) / 1_000_000.0)
                        timeouts = 0
                    } catch (_: SocketTimeoutException) {
                        timeouts++
                        if (i == 1 && samples.isEmpty() && timeouts >= 2) break
                    }
                    delay(20L)
                }
            }
        } catch (_: Exception) {}

        if (samples.isEmpty()) {
            mode = if (isV6) "ICMPv6-Burst" else "ICMP-Burst"
            try {
                val pingBin = if (isV6) "/system/bin/ping6" else "/system/bin/ping"
                val proc = ProcessBuilder(pingBin, "-c", "$totalProbes", "-i", "0.2", "-W", "1", host)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                proc.waitFor()
                for (m in Regex("time=([0-9.]+)\\s*ms").findAll(out)) {
                    m.groupValues[1].toDoubleOrNull()?.let { samples.add(it) }
                }
            } catch (_: Exception) {}
        }

        if (samples.isEmpty()) {
            mode = "DNS-Burst"
            try {
                val dnsAddr = InetAddress.getByName("1.1.1.1")
                DatagramSocket().use { sock ->
                    sock.soTimeout = 400
                    val recvBuf = ByteArray(256)
                    for (i in 0 until 8) {
                        val t0 = System.nanoTime()
                        sock.send(DatagramPacket(safeDnsKeepWarm, safeDnsKeepWarm.size, dnsAddr, 53))
                        try {
                            sock.receive(DatagramPacket(recvBuf, recvBuf.size))
                            samples.add((System.nanoTime() - t0) / 1_000_000.0)
                        } catch (_: SocketTimeoutException) {}
                        delay(30L)
                    }
                }
            } catch (_: Exception) {}
        }

        if (samples.isEmpty()) {
            mode = "TCP-Burst"
            for (i in 0 until 6) {
                val t0 = System.nanoTime()
                try {
                    Socket().use { s -> s.connect(InetSocketAddress("1.1.1.1", 443), 500) }
                    samples.add((System.nanoTime() - t0) / 1_000_000.0)
                } catch (_: Exception) {}
                delay(30L)
            }
        }

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val isCellOnly = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
        val optimalMtu = selectFastestPassingMtu(host, isCellOnly = isCellOnly)

        if (samples.isEmpty()) {
            return@withContext BurstProbeResult(
                host = host,
                port = port,
                mode = com.pingboost.app.util.tr("Tiada Internet", "No Internet"),
                avgMs = 0.0,
                p50Ms = 0.0,
                p99Ms = 0.0,
                jitterMs = 0.0,
                lossPct = 100,
                optimalMtu = optimalMtu,
                grade = "F"
            )
        }

        val sorted = samples.sorted()
        val avg = samples.average()
        val p50 = sorted[sorted.size / 2]
        val p99Idx = ((sorted.size - 1) * 0.99).roundToInt().coerceIn(0, sorted.lastIndex)
        val p99 = sorted[p99Idx]
        var jitSum = 0.0
        for (i in 1 until samples.size) {
            jitSum += abs(samples[i] - samples[i - 1])
        }
        val jitter = if (samples.size > 1) jitSum / (samples.size - 1) else 0.0
        val expected = when (mode) {
            "DNS-Burst" -> 8
            "TCP-Burst" -> 6
            else -> totalProbes
        }
        val lossPct = (((expected - samples.size).coerceAtLeast(0)) * 100) / expected

        val grade = when {
            lossPct == 0 && p99 < 25.0 && jitter < 4.0 -> "S+"
            lossPct == 0 && p99 < 45.0 && jitter < 6.0 -> "S"
            lossPct <= 5 && p99 < 75.0 && jitter < 12.0 -> "A"
            lossPct <= 10 && p99 < 120.0 -> "B"
            else -> "C"
        }

        BurstProbeResult(
            host = host,
            port = port,
            mode = mode,
            avgMs = avg,
            p50Ms = p50,
            p99Ms = p99,
            jitterMs = jitter,
            lossPct = lossPct,
            optimalMtu = optimalMtu,
            grade = grade
        )
    }

    fun startRrcWarmer(configText: String, context: Context? = null) {
        stopRrcWarmer()
        rrcRunning.set(true)
        acquireLowLatencyLocks(context)
        rrcJob = engineScope.launch {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {}
            var sock: DatagramSocket? = null
            try {
                val dnsAddr = InetAddress.getByName("1.1.1.1")
                sock = DatagramSocket().apply {
                    try {
                        sendBufferSize = 32768
                        receiveBufferSize = 32768
                    } catch (_: Exception) {}
                    soTimeout = 180
                }
                val recvBuf = ByteArray(128)
                val sendPkt = DatagramPacket(safeDnsKeepWarm, safeDnsKeepWarm.size, dnsAddr, 53)
                while (isActive && rrcRunning.get()) {
                    val tStart = System.currentTimeMillis()
                    try {
                        sock.send(sendPkt)
                        try {
                            sock.receive(DatagramPacket(recvBuf, recvBuf.size))
                        } catch (_: SocketTimeoutException) {}
                    } catch (_: Exception) {}
                    val elapsed = System.currentTimeMillis() - tStart
                    val waitMs = (450L - elapsed).coerceAtLeast(150L)
                    delay(waitMs)
                }
            } catch (_: Exception) {
            } finally {
                try { sock?.close() } catch (_: Exception) {}
                releaseLowLatencyLocks()
            }
        }
    }

    fun stopRrcWarmer() {
        rrcRunning.set(false)
        rrcJob?.cancel()
        rrcJob = null
        releaseLowLatencyLocks()
    }

    fun startDualPath(context: Context, configText: String, onStatus: (String) -> Unit = {}) {
        stopDualPath(context)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            onStatus("Dual-Path: ConnectivityManager tidak tersedia")
            return
        }

        val (host, port) = parseEndpoint(configText)
        dualRunning.set(true)
        relayVerified.set(false)

        fun postStatus() {
            val st = getDualPathStatus()
            engineScope.launch(Dispatchers.Main) { onStatus(st) }
        }

        val wReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        wifiCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                if (relayVerified.get()) rebindWifiSocket(network)
                postStatus()
            }

            override fun onLost(network: Network) {
                if (wifiNetwork == network) {
                    wifiNetwork = null
                    try { wifiSocket?.close() } catch (_: Exception) {}
                    wifiSocket = null
                }
                postStatus()
            }
        }

        cellCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellNetwork = network
                if (relayVerified.get()) rebindCellSocket(network)
                postStatus()
            }

            override fun onLost(network: Network) {
                if (cellNetwork == network) {
                    cellNetwork = null
                    try { cellSocket?.close() } catch (_: Exception) {}
                    cellSocket = null
                }
                postStatus()
            }
        }

        try { cm.registerNetworkCallback(wReq, wifiCb!!) } catch (_: Exception) {}
        try { cm.registerNetworkCallback(cReq, cellCb!!) } catch (_: Exception) {}
        postStatus()

        dualJob = engineScope.launch {
            val isRelay = checkRelaySupport(host, port)
            relayVerified.set(isRelay)
            if (isRelay) {
                wifiNetwork?.let { rebindWifiSocket(it) }
                cellNetwork?.let { rebindCellSocket(it) }
                postStatus()
                val addr = try { InetAddress.getByName(host) } catch (_: Exception) { null } ?: return@launch
                while (isActive && dualRunning.get()) {
                    sendDuplicatedPacket("SYNC".toByteArray(), addr, port)
                    delay(1000L)
                }
            } else {
                postStatus()
            }
        }
    }

    private fun checkRelaySupport(host: String, port: Int): Boolean {
        return try {
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { sock ->
                sock.soTimeout = 350
                val probe = ByteBuffer.allocate(8).put("NBPR".toByteArray()).putInt(0).array()
                sock.send(DatagramPacket(probe, probe.size, addr, port))
                val recv = ByteArray(16)
                val rp = DatagramPacket(recv, recv.size)
                sock.receive(rp)
                rp.length >= 4 && String(recv, 0, 4) == "NBPR"
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun rebindWifiSocket(network: Network) {
        try { wifiSocket?.close() } catch (_: Exception) {}
        try {
            val s = DatagramSocket()
            try {
                s.sendBufferSize = 32768
                s.receiveBufferSize = 32768
            } catch (_: Exception) {}
            network.bindSocket(s)
            wifiSocket = s
        } catch (_: Exception) {}
    }

    private fun rebindCellSocket(network: Network) {
        try { cellSocket?.close() } catch (_: Exception) {}
        try {
            val s = DatagramSocket()
            try {
                s.sendBufferSize = 32768
                s.receiveBufferSize = 32768
            } catch (_: Exception) {}
            network.bindSocket(s)
            cellSocket = s
        } catch (_: Exception) {}
    }

    fun sendDuplicatedPacket(payload: ByteArray, host: InetAddress, port: Int) {
        if (!relayVerified.get()) return
        val seq = dualSeq.getAndIncrement()
        val frame = ByteBuffer.allocate(8 + payload.size)
            .put("NBDP".toByteArray())
            .putInt(seq)
            .put(payload)
            .array()

        wifiSocket?.let { sock ->
            try { sock.send(DatagramPacket(frame, frame.size, host, port)) } catch (_: Exception) {}
        }
        cellSocket?.let { sock ->
            try { sock.send(DatagramPacket(frame, frame.size, host, port)) } catch (_: Exception) {}
        }
    }

    fun stopDualPath(context: Context) {
        dualRunning.set(false)
        relayVerified.set(false)
        dualJob?.cancel()
        dualJob = null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        wifiCb?.let { try { cm?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        cellCb?.let { try { cm?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        wifiCb = null
        cellCb = null
        wifiNetwork = null
        cellNetwork = null
        try { wifiSocket?.close() } catch (_: Exception) {}
        try { cellSocket?.close() } catch (_: Exception) {}
        wifiSocket = null
        cellSocket = null
    }

    suspend fun scanFastestWarpEndpoint(ipv4Only: Boolean = false): WarpEndpointResult? = coroutineScope {
        val candidates = listOf(
            "2606:4700:d0::a29f:c001", "2606:4700:d0::a29f:c002",
            "2606:4700:d0::a29f:c101", "2606:4700:d0::a29f:c301",
            "2606:4700:d1::a29f:c001", "2606:4700:d1::a29f:c002",
            "2606:4700:d1::a29f:c101", "2606:4700:d1::a29f:c301",
            "188.114.97.1", "188.114.97.2", "188.114.97.7",
            "188.114.99.7", "188.114.99.1", "188.114.99.2",
            "188.114.98.7", "188.114.98.1", "188.114.96.3",
            "188.114.96.1", "162.159.192.1", "162.159.193.1",
            "162.159.195.1", "162.159.195.2"
        )

        val targetIps = if (ipv4Only) candidates.filter { !it.contains(":") } else candidates
        val directJob = async(Dispatchers.IO) { pingStats("1.1.1.1")?.avgMs }
        val jobs = targetIps.map { ip -> async(Dispatchers.IO) { pingStats(ip) } }

        val directMs = directJob.await()
        val best = jobs.awaitAll()
            .filterNotNull()
            .minWithOrNull(compareBy<WarpEndpointResult>({ it.lossPct }, { it.maxMs }, { it.avgMs }))

        best?.copy(directMs = directMs)
    }

    private fun pingStats(ip: String): WarpEndpointResult? {
        val isV6 = ip.contains(":")
        val pingBin = if (isV6) "/system/bin/ping6" else "/system/bin/ping"
        return try {
            val proc = ProcessBuilder(pingBin, "-c", "3", "-i", "0.2", "-W", "1", ip)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            val times = mutableListOf<Double>()
            for (m in Regex("time=([0-9.]+)\\s*ms").findAll(out)) {
                m.groupValues[1].toDoubleOrNull()?.let { times.add(it) }
            }
            if (times.isEmpty()) {
                null
            } else {
                val loss = (((3 - times.size).coerceAtLeast(0)) * 100) / 3
                WarpEndpointResult(
                    ip = ip,
                    port = 2408,
                    avgMs = times.average(),
                    maxMs = times.maxOrNull() ?: times.average(),
                    lossPct = loss,
                    isIpv6 = isV6
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}

package com.pingboost.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
        return "[$grade | $mode] $host:$port\n" +
            "Avg ${avgStr}ms · P99 ${p99Str}ms · Jitter ${jitStr}ms · Loss ${lossPct}%\n" +
            "Auto-MTU Optimum: $optimalMtu"
    }
}

object NetBoostProEngine {
    // DSCP EF (46 << 2 = 184 = 0xB8) -> dipetakan ke WMM AC_VO pada penghala Wi-Fi 6/Unifi
    const val DSCP_EF_CLASS = 0xB8

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 1. State RRC-State Warmer + DSCP EF
    private var rrcJob: Job? = null
    private val rrcRunning = AtomicBoolean(false)

    // 2. State Dual-Path Wi-Fi + 5G/4G
    private var dualJob: Job? = null
    private val dualRunning = AtomicBoolean(false)
    private val dualSeq = AtomicInteger(1)
    @Volatile private var wifiNetwork: Network? = null
    @Volatile private var cellNetwork: Network? = null
    private var wifiCb: ConnectivityManager.NetworkCallback? = null
    private var cellCb: ConnectivityManager.NetworkCallback? = null
    private var wifiSocket: DatagramSocket? = null
    private var cellSocket: DatagramSocket? = null

    fun parseEndpoint(configText: String): Pair<String, Int> {
        val regex = Regex("""(?im)^\s*Endpoint\s*=\s*([^\s:]+):(\d+)""")
        val m = regex.find(configText)
        if (m != null) {
            val host = m.groupValues[1].trim()
            val port = m.groupValues[2].toIntOrNull() ?: 2408
            if (host.isNotBlank()) return host to port
        }
        return "162.159.192.1" to 2408
    }

    fun isRrcWarmerActive(): Boolean = rrcRunning.get()
    fun isDualPathActive(): Boolean = dualRunning.get()

    fun getDualPathStatus(): String {
        if (!dualRunning.get()) return "Dual-Path: Tidak aktif"
        val hasW = wifiNetwork != null
        val hasC = cellNetwork != null
        return when {
            hasW && hasC -> "Dual-Path AKTIF: Wi-Fi + Data SIM serentak (DSCP EF)"
            hasW -> "Dual-Path: Wi-Fi aktif (hidupkan Data SIM untuk mod kembar)"
            hasC -> "Dual-Path: Data SIM aktif (sambung Wi-Fi untuk mod kembar)"
            else -> "Dual-Path: Menunggu antara muka Wi-Fi & Data SIM..."
        }
    }

    // =========================================================================
    // ENJIN 1: BURST-TRAIN P99 ROUTE SCORER + ACTIVE PATH-MTU PROBING
    // =========================================================================
    suspend fun runBurstTrainAndMtuProbe(
        context: Context,
        configText: String
    ): BurstProbeResult = withContext(Dispatchers.IO) {
        val (host, port) = parseEndpoint(configText)
        val samples = mutableListOf<Double>()
        val totalProbes = 15
        var mode = "UDP-Relay"

        // Cuba UDP Burst-Train (NBPR) terus ke endpoint (berfungsi penuh dengan netboost-relay.go)
        try {
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { sock ->
                try { sock.trafficClass = DSCP_EF_CLASS } catch (_: Exception) {}
                sock.soTimeout = 280
                val recvBuf = ByteArray(64)
                var consecutiveTimeouts = 0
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
                        val rttMs = (System.nanoTime() - t0) / 1_000_000.0
                        samples.add(rttMs)
                        consecutiveTimeouts = 0
                    } catch (_: SocketTimeoutException) {
                        consecutiveTimeouts++
                        // Jika endpoint ialah WireGuard stealth (tiada balasan UDP), tukar ke ICMP/TCP burst
                        if (i == 2 && samples.isEmpty() && consecutiveTimeouts >= 3) break
                    }
                    delay(20L)
                }
            }
        } catch (_: Exception) {}

        // Fallback 1: ICMP Burst-Train (15 paket selang 200ms) ke IP endpoint
        if (samples.isEmpty()) {
            mode = "ICMP-Burst"
            try {
                val proc = ProcessBuilder("/system/bin/ping", "-c", "$totalProbes", "-i", "0.2", "-W", "1", host)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                proc.waitFor()
                val rttRegex = Regex("""time=([0-9.]+)\s*ms""")
                rttRegex.findAll(out).forEach { match ->
                    match.groupValues[1].toDoubleOrNull()?.let { samples.add(it) }
                }
            } catch (_: Exception) {}
        }

        // Fallback 2: TCP Handshake Burst (jika ICMP turut disekat)
        if (samples.isEmpty()) {
            mode = "TCP-Burst"
            val tcpPorts = listOf(443, 80, 22)
            for (p in tcpPorts) {
                if (samples.isNotEmpty()) break
                for (i in 0 until 8) {
                    val t0 = System.nanoTime()
                    try {
                        Socket().use { s ->
                            try { s.trafficClass = DSCP_EF_CLASS } catch (_: Exception) {}
                            s.connect(InetSocketAddress(host, p), 500)
                        }
                        samples.add((System.nanoTime() - t0) / 1_000_000.0)
                    } catch (_: Exception) {}
                    delay(25L)
                }
            }
        }

        val optimalMtu = probeOptimalPathMtu(context, host)
        if (samples.isEmpty()) {
            return@withContext BurstProbeResult(
                host = host,
                port = port,
                mode = "Timeout",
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
        val expected = if (mode == "TCP-Burst") 8 else totalProbes
        val lossPct = (((expected - samples.size).coerceAtLeast(0)) * 100) / expected

        val grade = when {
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

    private fun probeOptimalPathMtu(context: Context, host: String): Int {
        // Ujian DF (Don't Fragment) pantas untuk saiz MTU WireGuard: 1380 -> 1320 -> 1280
        // Overhead IPv4(20) + ICMP(8) = 28 bait; ruang selamat WireGuard ~60 bait
        val candidates = listOf(1380, 1320, 1280)
        for (wgMtu in candidates) {
            val icmpPayload = (wgMtu + 60) - 28
            try {
                val proc = ProcessBuilder(
                    "/system/bin/ping", "-M", "do", "-c", "1", "-W", "1", "-s", "$icmpPayload", host
                ).redirectErrorStream(true).start()
                val exit = proc.waitFor()
                if (exit == 0) return wgMtu
            } catch (_: Exception) {
                break
            }
        }
        // Heuristik selamat jika ICMP DF disekat: 1280 untuk Cellular (464XLAT), 1320 untuk Wi-Fi PPPoE
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
        return if (isCell) 1280 else 1320
    }

    // =========================================================================
    // ENJIN 2: CELLULAR RRC-STATE WARMER + PENANDAAN DSCP EF (0xB8 / WMM)
    // =========================================================================
    fun startRrcWarmer(configText: String) {
        stopRrcWarmer()
        val (host, port) = parseEndpoint(configText)
        rrcRunning.set(true)
        rrcJob = engineScope.launch {
            var sock: DatagramSocket? = null
            try {
                val addr = InetAddress.getByName(host)
                sock = DatagramSocket().apply {
                    try { trafficClass = DSCP_EF_CLASS } catch (_: Exception) {}
                }
                val pulse = byteArrayOf(0x4E, 0x42) // 2-bait mikro pulse ("NB")
                val pkt = DatagramPacket(pulse, pulse.size, addr, port)
                while (isActive && rrcRunning.get()) {
                    try {
                        sock.send(pkt)
                    } catch (_: Exception) {}
                    delay(900L) // Kekalkan RRC_CONNECTED (4G/5G) & elak Wi-Fi DTIM sleep
                }
            } catch (_: Exception) {
            } finally {
                try { sock?.close() } catch (_: Exception) {}
            }
        }
    }

    fun stopRrcWarmer() {
        rrcRunning.set(false)
        rrcJob?.cancel()
        rrcJob = null
    }

    // =========================================================================
    // ENJIN 3: DUAL-PATH PACKET DUPLICATION (WI-FI + 5G/4G SERENTAK)
    // =========================================================================
    fun startDualPath(context: Context, configText: String, onStatus: (String) -> Unit = {}) {
        stopDualPath(context)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            onStatus("Dual-Path: ConnectivityManager tidak tersedia")
            return
        }

        val (host, port) = parseEndpoint(configText)
        dualRunning.set(true)

        val wReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        wifiCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                rebindWifiSocket(network)
                onStatus(getDualPathStatus())
            }

            override fun onLost(network: Network) {
                if (wifiNetwork == network) {
                    wifiNetwork = null
                    try { wifiSocket?.close() } catch (_: Exception) {}
                    wifiSocket = null
                }
                onStatus(getDualPathStatus())
            }
        }

        cellCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellNetwork = network
                rebindCellSocket(network)
                onStatus(getDualPathStatus())
            }

            override fun onLost(network: Network) {
                if (cellNetwork == network) {
                    cellNetwork = null
                    try { cellSocket?.close() } catch (_: Exception) {}
                    cellSocket = null
                }
                onStatus(getDualPathStatus())
            }
        }

        try { cm.requestNetwork(wReq, wifiCb!!) } catch (_: Exception) {}
        try { cm.requestNetwork(cReq, cellCb!!) } catch (_: Exception) {}
        onStatus(getDualPathStatus())

        // Gelung penghantaran kembar (Wi-Fi + 5G) ke pelayan relay VPS (netboost-relay.go)
        dualJob = engineScope.launch {
            val addr = try { InetAddress.getByName(host) } catch (_: Exception) { null } ?: return@launch
            while (isActive && dualRunning.get()) {
                val heartbeat = "SYNC".toByteArray()
                sendDuplicatedPacket(heartbeat, addr, port)
                delay(500L)
            }
        }
    }

    private fun rebindWifiSocket(network: Network) {
        try { wifiSocket?.close() } catch (_: Exception) {}
        try {
            val s = DatagramSocket()
            try { s.trafficClass = DSCP_EF_CLASS } catch (_: Exception) {}
            network.bindSocket(s)
            wifiSocket = s
        } catch (_: Exception) {}
    }

    private fun rebindCellSocket(network: Network) {
        try { cellSocket?.close() } catch (_: Exception) {}
        try {
            val s = DatagramSocket()
            try { s.trafficClass = DSCP_EF_CLASS } catch (_: Exception) {}
            network.bindSocket(s)
            cellSocket = s
        } catch (_: Exception) {}
    }

    fun sendDuplicatedPacket(payload: ByteArray, host: InetAddress, port: Int) {
        val seq = dualSeq.getAndIncrement()
        val frame = ByteBuffer.allocate(8 + payload.size)
            .put("NBDP".toByteArray())
            .putInt(seq)
            .put(payload)
            .array()

        wifiSocket?.let { sock ->
            try {
                sock.send(DatagramPacket(frame, frame.size, host, port))
            } catch (_: Exception) {}
        }
        cellSocket?.let { sock ->
            try {
                sock.send(DatagramPacket(frame, frame.size, host, port))
            } catch (_: Exception) {}
        }
    }

    fun stopDualPath(context: Context) {
        dualRunning.set(false)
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
}

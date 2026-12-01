package com.pingboost.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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


data class WarpEndpointResult(
    val ip: String,
    val port: Int,
    val avgMs: Double,
    val maxMs: Double,
    val lossPct: Int
) {
    fun toSummary(): String {
        val avgStr = String.format(Locale.US, "%.1f", avgMs)
        val maxStr = String.format(Locale.US, "%.1f", maxMs)
        return "Terpantas: $ip:$port\nAvg ${avgStr}ms · Max ${maxStr}ms · Loss ${lossPct}%\n(Endpoint .conf dikemas kini automatik)"
    }
}

object NetBoostProEngine {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 1. State RRC-State Warmer (Mod Selamat Tanpa Sekatan DSCP/WG)
    private var rrcJob: Job? = null
    private val rrcRunning = AtomicBoolean(false)

    // 2. State Dual-Path Selamat (registerNetworkCallback + NOT_VPN)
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

    // Pertanyaan DNS standard 33 bait (one.one.one.one) untuk memastikan modem 4G/5G kekal aktif
    private val safeDnsKeepWarm = byteArrayOf(
        0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x03, 0x6f, 0x6e, 0x65, 0x03, 0x6f, 0x6e, 0x65, 0x03, 0x6f, 0x6e, 0x65,
        0x03, 0x6f, 0x6e, 0x65, 0x00, 0x00, 0x01, 0x00, 0x01
    )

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
        val relayTag = if (relayVerified.get()) "Relay VPS Aktif" else "Mod Pantau Selamat"
        return when {
            hasW && hasC -> "Dual-Path ($relayTag): Wi-Fi + Data SIM sedia"
            hasW -> "Dual-Path ($relayTag): Wi-Fi sahaja aktif"
            hasC -> "Dual-Path ($relayTag): Data SIM sahaja aktif"
            else -> "Dual-Path ($relayTag): Mengesan rangkaian..."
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
        val totalProbes = 12
        var mode = "UDP-Relay"

        // Semak sama ada endpoint menyokong netboost-relay.go (NBPR)
        try {
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { sock ->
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

        // Fallback 1: ICMP Burst ke endpoint (selamat, tidak mengganggu VPN)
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

        // Fallback 2: DNS UDP Burst ke 1.1.1.1:53 (jika ICMP disekat telco)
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

        // Fallback 3: TCP Handshake Burst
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

        val optimalMtu = probeOptimalPathMtu(context, host)
        if (samples.isEmpty()) {
            return@withContext BurstProbeResult(
                host = host,
                port = port,
                mode = "Tiada Internet",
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
        val candidates = listOf(1380, 1320, 1280)
        for (wgMtu in candidates) {
            val icmpPayload = (wgMtu + 60) - 28
            try {
                val proc = ProcessBuilder(
                    "/system/bin/ping", "-M", "do", "-c", "1", "-W", "1", "-s", "$icmpPayload", host
                ).redirectErrorStream(true).start()
                if (proc.waitFor() == 0) return wgMtu
            } catch (_: Exception) {
                break
            }
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
        return if (isCell) 1280 else 1320
    }

    // =========================================================================
    // ENJIN 2: CELLULAR RRC-STATE WARMER SELAMAT (TANPA DSCP EF / TANPA GANGGU WG)
    // =========================================================================
    fun startRrcWarmer(configText: String) {
        stopRrcWarmer()
        rrcRunning.set(true)
        rrcJob = engineScope.launch {
            var sock: DatagramSocket? = null
            try {
                val dnsAddr = InetAddress.getByName("1.1.1.1")
                sock = DatagramSocket().apply {
                    soTimeout = 800
                }
                val recvBuf = ByteArray(128)
                val sendPkt = DatagramPacket(safeDnsKeepWarm, safeDnsKeepWarm.size, dnsAddr, 53)
                while (isActive && rrcRunning.get()) {
                    try {
                        sock.send(sendPkt)
                        try {
                            sock.receive(DatagramPacket(recvBuf, recvBuf.size))
                        } catch (_: SocketTimeoutException) {}
                    } catch (_: Exception) {}
                    delay(2500L)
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
    // ENJIN 3: DUAL-PATH SELAMAT (PASSIVE CALLBACK + NOT_VPN + SEMAKAN RELAY)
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
        relayVerified.set(false)

        fun postStatus() {
            val st = getDualPathStatus()
            engineScope.launch(Dispatchers.Main) { onStatus(st) }
        }

        // Guna registerNetworkCallback (PASIF) + NOT_VPN supaya TIDAK merampas laluan internet/VPN Android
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

        // Sahkan dahulu sama ada endpoint benar-benar menjalankan netboost-relay.go sebelum menghantar NBDP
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
                // Tiada relay Go: kekal dalam Mod Pantau Selamat tanpa mengganggu internet/WireGuard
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
            network.bindSocket(s)
            wifiSocket = s
        } catch (_: Exception) {}
    }

    private fun rebindCellSocket(network: Network) {
        try { cellSocket?.close() } catch (_: Exception) {}
        try {
            val s = DatagramSocket()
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

    // =========================================================================
    // ENJIN 4: AUTO-SCAN ENDPOINT WARP TERPANTAS (SERENTAK)
    // =========================================================================
    suspend fun scanFastestWarpEndpoint(): WarpEndpointResult? = coroutineScope {
        val candidates = listOf(
            "188.114.99.7", "188.114.99.1", "188.114.99.2",
            "188.114.98.7", "188.114.98.1", "188.114.98.2",
            "188.114.97.2", "188.114.97.1", "188.114.97.7",
            "188.114.96.3", "188.114.96.1", "188.114.96.7",
            "162.159.192.1", "162.159.192.2", "162.159.193.1",
            "162.159.193.2", "162.159.195.1", "162.159.195.2"
        )
        val jobs = candidates.map { ip ->
            async(Dispatchers.IO) {
                try {
                    val proc = ProcessBuilder("/system/bin/ping", "-c", "3", "-i", "0.2", "-W", "1", ip)
                        .redirectErrorStream(true)
                        .start()
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor()
                    val times = Regex("time=([0-9.]+)\\s*ms")
                        .findAll(out)
                        .mapNotNull { it.groupValues[1].toDoubleOrNull() }
                        .toList()
                    if (times.isEmpty()) {
                        null
                    } else {
                        val loss = (((3 - times.size).coerceAtLeast(0)) * 100) / 3
                        WarpEndpointResult(
                            ip = ip,
                            port = 2408,
                            avgMs = times.average(),
                            maxMs = times.maxOrNull() ?: times.average(),
                            lossPct = loss
                        )
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
        jobs.awaitAll()
            .filterNotNull()
            .minWithOrNull(compareBy<WarpEndpointResult>({ it.lossPct }, { it.avgMs }, { it.maxMs }))
    }

    fun replaceEndpointInConfig(configText: String, newHost: String, newPort: Int = 2408): String {
        val regex = Regex("(?im)^(\\s*Endpoint\\s*=\\s*)([^\\r\\n]+)")
        return if (regex.containsMatchIn(configText)) {
            regex.replace(configText, "$1$newHost:$newPort")
        } else {
            configText.trimEnd() + "\nEndpoint = $newHost:$newPort\n"
        }
    }

}

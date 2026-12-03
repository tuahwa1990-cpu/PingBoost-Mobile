package com.pingboost.app.vpn

import android.net.wifi.WifiManager

import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.net.Network
import android.net.ConnectivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.wireguard.android.backend.BackendException
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader

enum class SplitTunnelMode {
    INCLUDE_SELECTED,
    EXCLUDE_SELECTED
}

class WireGuardManager(context: Context) {
    private val appContext = context.applicationContext
    private val backend = GoBackend(appContext)
    private val tunnel = object : Tunnel {
        override fun getName(): String = "netboost_wg"
        override fun onStateChange(newState: Tunnel.State) {
            _isWgActive.value = (newState == Tunnel.State.UP)
        }
    }

    companion object {
        private val _isWgActive = MutableStateFlow(false)
        val isWgActive: StateFlow<Boolean> = _isWgActive

        private val _wgError = MutableStateFlow<String?>(null)
        val wgError: StateFlow<String?> = _wgError

        private val _lastAppliedConfig = MutableStateFlow("")
        val lastAppliedConfig: StateFlow<String> = _lastAppliedConfig

        private val _activeSplitSummary = MutableStateFlow(com.pingboost.app.util.tr("Penuh (Tiada Split)", "Full (No Split)"))
        val activeSplitSummary: StateFlow<String> = _activeSplitSummary

        private val _desiredConnected = MutableStateFlow(false)
        val desiredConnected: StateFlow<Boolean> = _desiredConnected

        private val _reconnectStatus = MutableStateFlow<String?>(null)
        val reconnectStatus: StateFlow<String?> = _reconnectStatus

        const val DEFAULT_TEMPLATE = """[Interface]
PrivateKey = MASUKKAN_PRIVATE_KEY_ANDA
Address = 10.66.66.2/32
DNS = 1.1.1.1
MTU = 1280

[Peer]
PublicKey = MASUKKAN_SERVER_PUBLIC_KEY
Endpoint = engage.cloudflareclient.com:2408
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25"""

        private val KNOWN_KEYS = listOf(
            "PrivateKey", "PublicKey", "PresharedKey",
            "Address", "DNS", "MTU", "AllowedIPs",
            "Endpoint", "PersistentKeepalive", "Table",
            "FwMark", "SaveConfig", "IncludedApplications", "ExcludedApplications"
        )

        fun normalizeConfigText(rawConfig: String): String {
            var text = rawConfig
                .replace("\r\n", "\n")
                .replace("\r", "\n")

            text = text.replace(Regex("(?i)\\[\\s*interface\\s*\\]"), "\n[Interface]\n")
            text = text.replace(Regex("(?i)\\[\\s*peer\\s*\\]"), "\n[Peer]\n")

            for (key in KNOWN_KEYS) {
                text = text.replace(
                    Regex("(?i)(?:^|[\\n\\s]+)" + Regex.escape(key) + "\\s*="),
                    "\n$key = "
                )
            }

            val keyStartRegex = Regex("(?i)^(" + KNOWN_KEYS.joinToString("|") + ")\\s*=")
            val rawLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val resultLines = mutableListOf<String>()

            for (line in rawLines) {
                val isSection = line.equals("[Interface]", ignoreCase = true) || line.equals("[Peer]", ignoreCase = true)
                val isKeyLine = keyStartRegex.containsMatchIn(line)

                if (isSection || isKeyLine) {
                    resultLines.add(line)
                } else if (resultLines.isNotEmpty()) {
                    val lastIdx = resultLines.lastIndex
                    val prev = resultLines[lastIdx]
                    if (prev.equals("[Interface]", ignoreCase = true) || prev.equals("[Peer]", ignoreCase = true)) {
                        resultLines.add(line)
                    } else {
                        resultLines[lastIdx] = "$prev$line".replace("= ", "= ").replace("  ", " ")
                    }
                } else {
                    resultLines.add(line)
                }
            }

            return resultLines.joinToString("\n").trim()
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(trimmed, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(trimmed, 0)
            }
            true
        } catch (_: Exception) {
            appContext.packageManager.getLaunchIntentForPackage(trimmed) != null
        }
    }

    private fun expandPackageCandidates(pkg: String): List<String> {
        val trimmed = pkg.trim()
        return when (trimmed) {
            "com.mobile.legends" -> listOf(
                "com.mobile.legends",
                "com.mobilelegends.mi",
                "com.mobile.legends.vng"
            )
            else -> listOf(trimmed)
        }
    }


    private var wifiLock: WifiManager.WifiLock? = null

    fun acquireLowLatencyWifiLock(context: Context) {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "NetBoost:LowLatencyLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld != true) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    fun releaseLowLatencyWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {}
    }

    fun tuneConfigForStability(
        rawConfig: String,
        isCellular: Boolean,
        customMtu: String? = null,
        customKeepalive: String? = null
    ): String {
        val targetMtu = customMtu?.takeIf { it.isNotBlank() && it != "Auto" } ?: if (isCellular) "1280" else "1380"
        val targetKeepalive = customKeepalive?.takeIf { it.isNotBlank() && it != "Auto" } ?: if (isCellular) "15" else "25"
        val lines = normalizeConfigText(rawConfig).lines().toMutableList()
        var hasMtu = false
        var hasKeepalive = false
        for (i in lines.indices) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("MTU", ignoreCase = true) && trimmed.contains("=")) {
                lines[i] = "MTU = $targetMtu"
                hasMtu = true
            } else if (trimmed.startsWith("PersistentKeepalive", ignoreCase = true) && trimmed.contains("=")) {
                lines[i] = "PersistentKeepalive = $targetKeepalive"
                hasKeepalive = true
            }
        }
        if (!hasMtu) {
            val idx = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
            if (idx != -1) lines.add(idx + 1, "MTU = $targetMtu")
        }
        if (!hasKeepalive) {
            val peerIdx = lines.indexOfFirst { it.trim().equals("[Peer]", ignoreCase = true) }
            if (peerIdx != -1) lines.add(peerIdx + 1, "PersistentKeepalive = $targetKeepalive")
        }
        return lines.joinToString("\n")
    }


    fun shouldBypassTunnelForFastDirect(endpointHost: String): Boolean {
        if (endpointHost.isBlank()) return false
        return try {
            val directRtt = measureQuickTcpOrUdpMs("1.1.1.1", 53, 350)
            val tunnelRtt = measureQuickTcpOrUdpMs(endpointHost, 2408, 450)
            if (directRtt != null && tunnelRtt != null) {
                (tunnelRtt - directRtt) >= 25L && directRtt <= 35L
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun measureQuickTcpOrUdpMs(host: String, port: Int, timeoutMs: Int): Long? {
        return try {
            val addr = java.net.InetAddress.getByName(host)
            val start = System.nanoTime()
            java.net.DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                sock.connect(addr, port)
                val pkt = byteArrayOf(0x04, 0x00, 0x00, 0x00)
                sock.send(java.net.DatagramPacket(pkt, pkt.size, addr, port))
            }
            ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        }
    }

    private fun prepareConfig(
        rawConfig: String,
        targetPackages: Set<String>,
        mode: SplitTunnelMode
    ): String {
        val normalizedLines = normalizeConfigText(rawConfig)
            .lines()
            .filterNot {
                it.startsWith("IncludedApplications", ignoreCase = true) ||
                    it.startsWith("ExcludedApplications", ignoreCase = true)
            }

        val validPackages = targetPackages
            .flatMap { expandPackageCandidates(it) }
            .map { it.trim() }
            .filter { it.isNotEmpty() && isPackageInstalled(it) }
            .distinct()

        if (validPackages.isEmpty()) {
            _activeSplitSummary.value = com.pingboost.app.util.tr("Penuh (Tiada pakej sah aktif)", "Full (No valid active packages)")
            return normalizedLines.joinToString("\n")
        }

        val directiveLine = when (mode) {
            SplitTunnelMode.INCLUDE_SELECTED -> {
                _activeSplitSummary.value = "Include: ${validPackages.joinToString(", ")}"
                "IncludedApplications = ${validPackages.joinToString(", ")}"
            }
            SplitTunnelMode.EXCLUDE_SELECTED -> {
                _activeSplitSummary.value = "Exclude: ${validPackages.joinToString(", ")}"
                "ExcludedApplications = ${validPackages.joinToString(", ")}"
            }
        }

        val output = mutableListOf<String>()
        var inserted = false
        for (line in normalizedLines) {
            output.add(line)
            if (!inserted && line.equals("[Interface]", ignoreCase = true)) {
                output.add(directiveLine)
                inserted = true
            }
        }
        return output.joinToString("\n")
    }

    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchdogJob: Job? = null

    private fun stopGameDnsServiceIfRunning() {
        try {
            val stopIntent = Intent(appContext, GameVpnService::class.java).apply {
                action = GameVpnService.ACTION_STOP
            }
            appContext.startService(stopIntent); try { appContext.stopService(Intent(appContext, com.pingboost.app.net.DirectGameFirewallService::class.java)) } catch (_: Exception) {}
        } catch (_: Exception) {
        }
    }

    fun startWatchdog(intervalMs: Long = 15000L, maxRetries: Int = 3) {
        if (watchdogJob?.isActive == true) return
        watchdogJob = monitorScope.launch {
            var retries = 0
            while (true) {
                delay(intervalMs)
                val shouldStayUp = _desiredConnected.value
                val currentlyUp = _isWgActive.value
                val savedConfig = _lastAppliedConfig.value
                if (shouldStayUp && !currentlyUp && savedConfig.isNotBlank()) {
                    if (retries < maxRetries) {
                        retries++
                        _reconnectStatus.value = "Auto-reconnecting WG ($retries/$maxRetries)..."
                        try {
                            val config = Config.parse(BufferedReader(StringReader(savedConfig)))
                            val state = backend.setState(tunnel, Tunnel.State.UP, config)
                            val up = (state == Tunnel.State.UP)
                            _isWgActive.value = up
                            if (up) {
                                _reconnectStatus.value = null
                                retries = 0
                            }
                        } catch (_: Exception) {
                        }
                    } else {
                        _reconnectStatus.value = "Auto-reconnect limit reached"
                    }
                } else if (currentlyUp) {
                    retries = 0
                    _reconnectStatus.value = null
                }
            }
        }
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun registerFastNetworkSwitch(context: Context) {
        if (networkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!_desiredConnected.value) return
                val cfg = _lastAppliedConfig.value
                if (cfg.isBlank()) return
                monitorScope.launch {
                    _reconnectStatus.value = com.pingboost.app.util.tr("Menukar laluan rangkaian pantas...", "Fast-switching network route...")
                    try {
                        val config = Config.parse(BufferedReader(StringReader(cfg)))
                        backend.setState(tunnel, Tunnel.State.DOWN, config)
                        delay(250L)
                        val state = backend.setState(tunnel, Tunnel.State.UP, config)
                        _isWgActive.value = (state == Tunnel.State.UP)
                        _reconnectStatus.value = if (_isWgActive.value) null else com.pingboost.app.util.tr("Menyambung semula...", "Reconnecting...")
                    } catch (e: Exception) {
                        _reconnectStatus.value = com.pingboost.app.util.tr("Ralat tukar rangkaian: ${e.message}", "Network switch error: ${e.message}")
                    }
                }
            }
        }
        networkCallback = cb
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {}
    }

    fun stopWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    fun setAutoReconnectEnabled(enabled: Boolean) {
        if (!enabled) {
            _desiredConnected.value = false
            _reconnectStatus.value = null
            stopWatchdog()
        } else if (_isWgActive.value) {
            _desiredConnected.value = true
            startWatchdog()
        }
    }

    fun disconnectSync() {
        _desiredConnected.value = false
        _reconnectStatus.value = null
        stopWatchdog()
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
        } catch (_: Exception) {
        }
        _isWgActive.value = false
        _activeSplitSummary.value = "Nyahsambung"
    }

    suspend fun connect(
        configText: String,
        includedPackages: Set<String> = emptySet(),
        mode: SplitTunnelMode = SplitTunnelMode.INCLUDE_SELECTED,
        autoReconnect: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            _wgError.value = null
            _reconnectStatus.value = null
            stopGameDnsServiceIfRunning()
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
            } catch (_: Exception) {
            }
            val rawFinalConfig = prepareConfig(configText, includedPackages, mode)
            val finalConfig = if (com.pingboost.app.net.UdpTurboShieldProxy.isRunning &&
                !rawFinalConfig.contains("IncludedApplications", ignoreCase = true)
            ) {
                if (rawFinalConfig.contains("ExcludedApplications", ignoreCase = true)) {
                    if (rawFinalConfig.contains(appContext.packageName)) rawFinalConfig
                    else rawFinalConfig.replace(Regex("(?i)ExcludedApplications\\s*=\\s*")) { m ->
                        "${m.value}${appContext.packageName}, "
                    }
                } else {
                    rawFinalConfig.replaceFirst("[Interface]", "[Interface]\nExcludedApplications = ${appContext.packageName}")
                }
            } else {
                rawFinalConfig
            }
            _lastAppliedConfig.value = finalConfig
            val config = Config.parse(BufferedReader(StringReader(finalConfig)))
            val state = backend.setState(tunnel, Tunnel.State.UP, config)
            val up = (state == Tunnel.State.UP)
            _isWgActive.value = up
            _desiredConnected.value = up && autoReconnect
            if (up && autoReconnect) {
                startWatchdog()
            } else if (!up) {
                stopWatchdog()
            }
            up
        } catch (e: BadConfigException) {
            _wgError.value = "BadConfig [${e.section.name}]: ${e.reason.name} (${e.text})"
            _isWgActive.value = false
            _desiredConnected.value = false
            false
        } catch (e: BackendException) {
            _wgError.value = "BackendError: ${e.reason.name}"
            _isWgActive.value = false
            _desiredConnected.value = false
            false
        } catch (e: Exception) {
            _wgError.value = "${e.javaClass.simpleName}: ${e.message ?: e.cause?.message ?: "Unknown error"}"
            _isWgActive.value = false
            _desiredConnected.value = false
            false
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        com.pingboost.app.net.UdpTurboShieldProxy.stop()
        _desiredConnected.value = false
        _reconnectStatus.value = null
        stopWatchdog()
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
            _isWgActive.value = false
            _activeSplitSummary.value = "Nyahsambung"
        } catch (e: Exception) {
            _wgError.value = e.message ?: e.javaClass.simpleName
        }
    }

    fun extractEndpoints(configText: String): List<String> {
        val rawLines = configText.lines()
            .map { it.trim() }
            .filter { it.startsWith("Endpoint", ignoreCase = true) }
        val result = mutableListOf<String>()
        for (line in rawLines) {
            val rhs = line.substringAfter("=", "").trim()
            if (rhs.isNotBlank()) {
                rhs.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { ep ->
                    if (!result.contains(ep)) result.add(ep)
                }
            }
        }
        return result
    }

    fun buildConfigWithEndpoint(baseConfig: String, chosenEndpoint: String): String {
        val primaryEp = extractEndpoints(baseConfig).firstOrNull() ?: return baseConfig
        val replaced = baseConfig.lines().joinToString("\n") { line ->
            if (line.trim().startsWith("Endpoint", ignoreCase = true)) {
                "Endpoint = $chosenEndpoint"
            } else {
                line
            }
        }
        return if (replaced.contains(chosenEndpoint)) replaced else baseConfig.replace(primaryEp, chosenEndpoint)
    }

    suspend fun applyConfigWithFailover(rawConfig: String): Boolean {
        val endpoints = extractEndpoints(rawConfig)
        if (endpoints.size <= 1) return false
        for ((index, ep) in endpoints.withIndex()) {
            if (index == 0) continue
            _reconnectStatus.value = com.pingboost.app.util.tr("Failover ke pelayan sandaran ($ep)...", "Failing over to backup server ($ep)...")
            try {
                val candidate = buildConfigWithEndpoint(rawConfig, ep)
                val parsed = Config.parse(BufferedReader(StringReader(candidate)))
                val state = backend.setState(tunnel, Tunnel.State.UP, parsed)
                if (state == Tunnel.State.UP) {
                    _lastAppliedConfig.value = candidate
                    _isWgActive.value = true
                    _reconnectStatus.value = com.pingboost.app.util.tr("Aktif melalui endpoint sandaran: $ep", "Active via backup endpoint: $ep")
                    return true
                }
            } catch (_: Exception) {}
        }
        _reconnectStatus.value = com.pingboost.app.util.tr("Semua endpoint sandaran gagal dihubungi", "All backup endpoints unreachable")
        return false
    }

    suspend fun instantEndpointRebind(): Boolean = withContext(Dispatchers.IO) {
        val cfgText = _lastAppliedConfig.value
        if (!_isWgActive.value || cfgText.isBlank()) return@withContext false
        try {
            val parsed = Config.parse(BufferedReader(StringReader(cfgText)))
            val state = backend.setState(tunnel, Tunnel.State.UP, parsed)
            val ok = (state == Tunnel.State.UP)
            if (ok) {
                _reconnectStatus.value = "Anti-NAT Rebind: Soket UDP disegarkan"
            }
            ok
        } catch (_: Exception) {
            false
        }
    }
}

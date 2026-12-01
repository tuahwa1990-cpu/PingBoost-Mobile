package com.pingboost.app.vpn

import android.content.Context
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader

class WireGuardManager(context: Context) {
    private val backend = GoBackend(context.applicationContext)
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

        const val DEFAULT_TEMPLATE = """[Interface]
PrivateKey = MASUKKAN_PRIVATE_KEY_ANDA
Address = 10.66.66.2/32
DNS = 1.1.1.1
MTU = 1400

[Peer]
PublicKey = MASUKKAN_SERVER_PUBLIC_KEY
Endpoint = IP_VPS_ANDA:51820
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25"""
    }

    private fun applySplitTunneling(rawConfig: String, includedPackages: Set<String>): String {
        val cleanedLines = rawConfig.lines().filterNot {
            it.trim().startsWith("IncludedApplications", ignoreCase = true)
        }
        if (includedPackages.isEmpty()) return cleanedLines.joinToString("\n")
        val result = mutableListOf<String>()
        var injected = false
        for (line in cleanedLines) {
            result.add(line)
            if (!injected && line.trim().equals("[Interface]", ignoreCase = true)) {
                result.add("IncludedApplications = ${includedPackages.joinToString(", ")}")
                injected = true
            }
        }
        return result.joinToString("\n")
    }

    suspend fun connect(configText: String, includedPackages: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        try {
            _wgError.value = null
            val finalConfig = applySplitTunneling(configText.trim(), includedPackages)
            val config = Config.parse(BufferedReader(StringReader(finalConfig)))
            val state = backend.setState(tunnel, Tunnel.State.UP, config)
            val up = (state == Tunnel.State.UP)
            _isWgActive.value = up
            up
        } catch (e: Exception) {
            _wgError.value = e.message ?: "Konfigurasi WireGuard tidak sah"
            _isWgActive.value = false
            false
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
            _isWgActive.value = false
        } catch (e: Exception) {
            _wgError.value = e.message
        }
    }
}

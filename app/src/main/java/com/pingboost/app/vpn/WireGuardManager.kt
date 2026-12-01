package com.pingboost.app.vpn

import android.content.Context
import com.wireguard.android.backend.BackendException
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader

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

    private fun isPackageInstalled(pkg: String): Boolean = try {
        appContext.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun prepareConfig(rawConfig: String, includedPackages: Set<String>): String {
        val normalized = rawConfig
            .replace("\r\n", "\n")
            .replace(Regex("(PrivateKey|PublicKey|PresharedKey|Address|DNS|MTU|AllowedIPs|Endpoint|PersistentKeepalive)\\s*=\\s*\\n\\s*"), "$1 = ").replace(Regex("\\s*(\\[(Interface|Peer)\\])\\s*"), "\n$1\n")

        val cleanedLines = normalized.lines()
            .map { it.trim() }
            .filterNot { it.startsWith("IncludedApplications", ignoreCase = true) }

        val validPackages = includedPackages.filter { isPackageInstalled(it) }
        if (validPackages.isEmpty()) return cleanedLines.joinToString("\n")

        val result = mutableListOf<String>()
        var injected = false
        for (line in cleanedLines) {
            result.add(line)
            if (!injected && line.equals("[Interface]", ignoreCase = true)) {
                result.add("IncludedApplications = ${validPackages.joinToString(", ")}")
                injected = true
            }
        }
        return result.joinToString("\n")
    }

    suspend fun connect(configText: String, includedPackages: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        try {
            _wgError.value = null
            val finalConfig = prepareConfig(configText, includedPackages)
            val config = Config.parse(BufferedReader(StringReader(finalConfig)))
            val state = backend.setState(tunnel, Tunnel.State.UP, config)
            val up = (state == Tunnel.State.UP)
            _isWgActive.value = up
            up
        } catch (e: BadConfigException) {
            _wgError.value = "BadConfig [${e.section.name}]: ${e.reason.name} (${e.text})"
            _isWgActive.value = false
            false
        } catch (e: BackendException) {
            _wgError.value = "BackendError: ${e.reason.name}"
            _isWgActive.value = false
            false
        } catch (e: Exception) {
            _wgError.value = "${e.javaClass.simpleName}: ${e.message ?: e.cause?.message ?: "Unknown error"}"
            _isWgActive.value = false
            false
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
            _isWgActive.value = false
        } catch (e: Exception) {
            _wgError.value = e.message ?: e.javaClass.simpleName
        }
    }
}

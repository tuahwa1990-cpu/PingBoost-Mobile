package com.pingboost.app.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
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

        private val _activeSplitSummary = MutableStateFlow("Penuh (Tiada Split)")
        val activeSplitSummary: StateFlow<String> = _activeSplitSummary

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
            _activeSplitSummary.value = "Penuh (Tiada pakej sah aktif)"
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

    suspend fun connect(
        configText: String,
        includedPackages: Set<String> = emptySet(),
        mode: SplitTunnelMode = SplitTunnelMode.INCLUDE_SELECTED
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            _wgError.value = null
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
            } catch (_: Exception) {
            }
            val finalConfig = prepareConfig(configText, includedPackages, mode)
            _lastAppliedConfig.value = finalConfig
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
            _activeSplitSummary.value = "Nyahsambung"
        } catch (e: Exception) {
            _wgError.value = e.message ?: e.javaClass.simpleName
        }
    }
}

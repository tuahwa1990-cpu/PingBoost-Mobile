package com.pingboost.app.vpn

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

class GameVpnService : VpnService() {
    private var vpnInterface: ParcelFileDescriptor? = null

    companion object {
        const val ACTION_START = "com.pingboost.app.START_VPN"
        const val ACTION_STOP = "com.pingboost.app.STOP_VPN"
        const val EXTRA_PACKAGE = "TARGET_PACKAGE"
        const val EXTRA_DNS_PRIMARY = "DNS_PRIMARY"
        const val EXTRA_DNS_SECONDARY = "DNS_SECONDARY"
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (WireGuardManager.isWgActive.value) {
                    try {
                        WireGuardManager(applicationContext).disconnectSync()
                    } catch (_: Exception) {
                    }
                }
                startTunnel(
                    intent.getStringExtra(EXTRA_PACKAGE),
                    intent.getStringExtra(EXTRA_DNS_PRIMARY) ?: "1.1.1.1",
                    intent.getStringExtra(EXTRA_DNS_SECONDARY) ?: "1.0.0.1"
                )
            }
        }
        return START_STICKY
    }

    private fun startTunnel(packageName: String?, primaryDns: String, secondaryDns: String) {
        stopTunnel()
        val builder = Builder()
            .setSession("PingBoost Route Optimizer")
            .addAddress("10.10.0.2", 32)
            .addDnsServer(primaryDns)
            .addDnsServer(secondaryDns)
            .setMtu(1400)
            .addRoute(primaryDns, 32)
            .addRoute(secondaryDns, 32)
        if (!packageName.isNullOrBlank()) {
            try { builder.addAllowedApplication(packageName) } catch (_: Exception) {}
        }
        try {
            vpnInterface = builder.establish()
            _isRunning.value = vpnInterface != null
        } catch (e: Exception) {
            _isRunning.value = false
        }
    }

    private fun stopTunnel() {
        try { vpnInterface?.close(); vpnInterface = null } catch (_: IOException) {}
        _isRunning.value = false
    }

    override fun onDestroy() { stopTunnel(); super.onDestroy() }
}

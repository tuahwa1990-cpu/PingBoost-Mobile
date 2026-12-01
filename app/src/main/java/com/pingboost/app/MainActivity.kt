package com.pingboost.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.pingboost.app.model.DnsOption
import com.pingboost.app.model.GameItem
import com.pingboost.app.model.ServerRegion
import com.pingboost.app.ui.NetBoostApp
import com.pingboost.app.ui.theme.NetBoostTheme
import com.pingboost.app.vpn.FloatingPingService
import com.pingboost.app.vpn.GameVpnService
import com.pingboost.app.vpn.SplitTunnelMode
import com.pingboost.app.vpn.WireGuardManager
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var wgManager: WireGuardManager
    private var pendingStartAction: (() -> Unit)? = null

    private val vpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) pendingStartAction?.invoke()
        pendingStartAction = null
    }

    private val overlayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(this)) {
            pendingStartAction?.invoke()
        }
        pendingStartAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wgManager = WireGuardManager(this)
        val prefs = getSharedPreferences("netboost_prefs", Context.MODE_PRIVATE)

        setContent {
            NetBoostTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    NetBoostApp(
                        onToggleDnsVpn = { enable, game, dns ->
                            if (enable) startDnsVpn(game, dns) else stopDnsVpn()
                        },
                        onToggleWireGuard = { enable, configText, splitPkgs ->
                            if (enable) {
                                val useExcludeMode = prefs.getBoolean("wg_use_exclude_mode", true)
                                val bypassChrome = prefs.getBoolean("wg_bypass_chrome", true)
                                val mode = if (useExcludeMode) {
                                    SplitTunnelMode.EXCLUDE_SELECTED
                                } else {
                                    SplitTunnelMode.INCLUDE_SELECTED
                                }
                                val finalPkgs = if (useExcludeMode) {
                                    if (bypassChrome) splitPkgs + setOf("com.android.chrome") else splitPkgs
                                } else {
                                    splitPkgs
                                }
                                startWireGuard(configText, finalPkgs, mode)
                            } else {
                                stopWireGuard()
                            }
                        },
                        onToggleOverlay = { enable, region ->
                            toggleFloatingOverlay(enable, region)
                        }
                    )
                }
            }
        }
    }

    private fun runWithVpnPermission(action: () -> Unit) {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            pendingStartAction = action
            vpnLauncher.launch(prep)
        } else {
            action()
        }
    }

    private fun startDnsVpn(game: GameItem, dns: DnsOption) {
        runWithVpnPermission {
            lifecycleScope.launch { wgManager.disconnect() }
            startService(Intent(this, GameVpnService::class.java).apply {
                this.action = GameVpnService.ACTION_START
                putExtra(GameVpnService.EXTRA_PACKAGE, game.packageName)
                putExtra(GameVpnService.EXTRA_DNS_PRIMARY, dns.primary)
                putExtra(GameVpnService.EXTRA_DNS_SECONDARY, dns.secondary)
            })
        }
    }

    private fun stopDnsVpn() {
        startService(Intent(this, GameVpnService::class.java).apply { action = GameVpnService.ACTION_STOP })
    }

    private fun startWireGuard(
        configText: String,
        splitPkgs: Set<String>,
        mode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED
    ) {
        runWithVpnPermission {
            stopDnsVpn()
            lifecycleScope.launch { wgManager.connect(configText, splitPkgs, mode) }
        }
    }

    private fun stopWireGuard() {
        lifecycleScope.launch { wgManager.disconnect() }
    }

    private fun toggleFloatingOverlay(enable: Boolean, region: ServerRegion) {
        if (!enable) {
            startService(Intent(this, FloatingPingService::class.java).apply { action = FloatingPingService.ACTION_STOP })
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingStartAction = {
                startService(Intent(this, FloatingPingService::class.java).apply {
                    action = FloatingPingService.ACTION_START
                    putExtra(FloatingPingService.EXTRA_REGION, region.name)
                })
            }
            overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startService(Intent(this, FloatingPingService::class.java).apply {
            action = FloatingPingService.ACTION_START
            putExtra(FloatingPingService.EXTRA_REGION, region.name)
        })
    }
}

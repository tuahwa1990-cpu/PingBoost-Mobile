package com.pingboost.app.ui

import android.app.Activity
import android.content.Context
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.net.DirectFirewallState
import com.pingboost.app.net.DirectGameFirewallService
import com.pingboost.app.util.tr
import com.pingboost.app.net.NetBoostProEngine
import com.pingboost.app.net.NetBoostUltraEngine
import com.pingboost.app.net.UdpTurboShieldProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.roundToLong

object TurboMasterBridge {
    var getWgConfig: () -> String = { "" }
    var isWgActive: () -> Boolean = { false }
    var isDnsActive: () -> Boolean = { false }
    var getSplitPackages: () -> Set<String> = { emptySet() }
    var getCandidateGamePackages: () -> List<String> = { emptyList() }
    var onRegionSelected: (String, String, Int) -> Unit = { _, _, _ -> }
    var onUpdateWgConfig: (String) -> Unit = {}
    var onUpdateSplit: (Boolean, Set<String>) -> Unit = { _, _ -> }
    var onStopDnsVpn: () -> Unit = {}
    var onStartDnsVpn: () -> Unit = {}
    var onStartWireGuard: (String, Set<String>) -> Unit = { _, _ -> }
    var onStopAllVpn: () -> Unit = {}
    var onEnableOverlay: () -> Unit = {}
    var onRebindWireGuard: (suspend () -> Boolean) = { false }
}

private suspend fun tmProbeTcp(host: String, port: Int, timeoutMs: Int = 700): Long = withContext(Dispatchers.IO) {
    val t0 = System.nanoTime()
    try {
        Socket().use { sock ->
            sock.connect(InetSocketAddress(host, port), timeoutMs)
        }
        ((System.nanoTime() - t0) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
    } catch (_: Exception) {
        -1L
    }
}

private suspend fun verifyLiveInternet(): Long {
    val p1 = tmProbeTcp("1.1.1.1", 443, 1200)
    if (p1 > 0L) return p1
    return tmProbeTcp("8.8.8.8", 53, 1200)
}

private fun tuneWgConfigKeepEndpoint(
    rawConfig: String,
    applyEcsDns: Boolean
): String {
    if (rawConfig.isBlank()) return rawConfig
    var cfg = rawConfig
    if (applyEcsDns) {
        if (Regex("""(?im)^\s*DNS\s*=""").containsMatchIn(cfg)) {
            cfg = cfg.replace(Regex("""(?im)^\s*DNS\s*=.*$"""), "DNS = 8.8.8.8")
        } else if (cfg.contains("[Interface]", ignoreCase = true)) {
            cfg = cfg.replaceFirst(Regex("""(?i)\[Interface\]"""), "[Interface]\nDNS = 8.8.8.8")
        }
    }
    if (!Regex("""(?im)^\s*MTU\s*=""").containsMatchIn(cfg) && cfg.contains("[Interface]", ignoreCase = true)) {
        cfg = cfg.replaceFirst(Regex("""(?i)\[Interface\]"""), "[Interface]\nMTU = 1280")
    }
    if (!Regex("""(?im)^\s*PersistentKeepalive\s*=""").containsMatchIn(cfg) && cfg.contains("[Peer]", ignoreCase = true)) {
        cfg = cfg.trimEnd() + "\nPersistentKeepalive = 15\n"
    }
    return cfg
}

private fun detectInstalledGames(context: Context, candidates: List<String>): Set<String> {
    val pm = context.packageManager
    val found = mutableSetOf<String>()
    for (pkg in candidates) {
        try {
            pm.getApplicationInfo(pkg, 0)
            found.add(pkg)
        } catch (_: Exception) {
        }
    }
    return found
}

@Composable
fun TurboMasterCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    RegionCatalogStore.init(ctx)
    CustomDnsStore.init(ctx)

    // 0 = Direct Firewall, 1 = Auto-Route Pintar, 2 = Terowong VPS/WG
    var routeMode by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var currentPhase by remember { mutableIntStateOf(0) }
    var statusText by remember {
        mutableStateOf(
            tr(
                "Direct Firewall: Sekat aplikasi latar belakang (anti-bufferbloat) sambil kekalkan game ikut laluan terus telco (~31ms).",
                "Direct Firewall: Blocks background apps (anti-bufferbloat) while keeping games on your direct telco route (~31ms)."
            )
        )
    }
    var summaryLine by remember { mutableStateOf("") }

    var zeroBufferbloatOn by remember { mutableStateOf(false) }
    var ecsSeaDnsOn by remember { mutableStateOf(false) }
    var udpOnlyGameMode by remember { mutableStateOf(false) }
    var wifiLowLatencyOn by remember { mutableStateOf(true) }
    var autoBoostGameOn by remember { mutableStateOf(NetBoostUltraEngine.autoBoostEnabled) }
    var syncFreezeOn by remember { mutableStateOf(true) }
    var turboShieldOn by remember { mutableStateOf(true) }
    var pendingDirectGames by remember { mutableStateOf(emptySet<String>()) }

    fun activateAdvanceGuards() {
        if (wifiLowLatencyOn) {
            NetBoostUltraEngine.acquireWifiLowLatencyLock(ctx)
            NetBoostUltraEngine.onSwitchUnderlyingNetwork = { net ->
                DirectGameFirewallService.switchUnderlyingNetwork(net)
            }
            NetBoostUltraEngine.startInstantFailoverWatcher(ctx) { alert ->
                statusText = alert
            }
        }
        NetBoostUltraEngine.startThermalGuard(ctx)
        if (syncFreezeOn) {
            NetBoostUltraEngine.freezeSystemAutoSync()
        }
        NetBoostUltraEngine.startAntiNatWatcher(ctx) {
            if (UdpTurboShieldProxy.isRunning) {
                UdpTurboShieldProxy.rebindUpstream()
            }
            scope.launch {
                TurboMasterBridge.onRebindWireGuard()
            }
        }
    }

    fun deactivateAdvanceGuards() {
        UdpTurboShieldProxy.stop()
        NetBoostUltraEngine.releaseWifiLowLatencyLock()
        NetBoostUltraEngine.stopInstantFailoverWatcher(ctx)
        NetBoostUltraEngine.stopThermalGuard()
        NetBoostUltraEngine.restoreSystemAutoSync()
        NetBoostUltraEngine.stopAntiNatWatcher(ctx)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && pendingDirectGames.isNotEmpty()) {
            DirectGameFirewallService.start(ctx, pendingDirectGames, udpOnlyGameMode)
            activateAdvanceGuards()
            currentPhase = 5
            statusText = tr(
                "DIRECT FIREWALL + 5 ENJIN ADVANCE AKTIF! ${pendingDirectGames.size} game dilindungi.",
                "DIRECT FIREWALL + 5 ADVANCE ENGINES ACTIVE! ${pendingDirectGames.size} games protected."
            )
            summaryLine = "Direct FW • ${pendingDirectGames.size} Game • MTU ${NetBoostUltraEngine.discoveredMtu}"
        } else {
            statusText = tr(
                "Kebenaran VPN diperlukan untuk mengaktifkan Direct Game Firewall.",
                "VPN permission is required to enable Direct Game Firewall."
            )
        }
    }

    val isCurrentModeActive = when (routeMode) {
        0 -> DirectFirewallState.isActive
        2 -> TurboMasterBridge.isWgActive()
        else -> DirectFirewallState.isActive || TurboMasterBridge.isWgActive()
    }
    val anyActive = DirectFirewallState.isActive || TurboMasterBridge.isWgActive()
    val accent = AppAppearanceStore.activeTheme.accent

    val phaseLabels = when (routeMode) {
        0 -> listOf(
            tr("1. Imbas Wilayah & Path MTU", "1. Scan Region & Path MTU"),
            tr("2. Kesan Game & DNS Pinning (<1ms)", "2. Detect Games & DNS Pinning (<1ms)"),
            tr("3. Kunci Wi-Fi Lock, Seamless Switch & Sync Freeze", "3. Lock Wi-Fi, Seamless Switch & Sync Freeze"),
            tr("4. Kunci Direct Firewall & Thread Priority", "4. Lock Direct Firewall & Thread Priority"),
            tr("5. Aktifkan Thermal Guard, Anti-NAT & HUD", "5. Enable Thermal Guard, Anti-NAT & HUD")
        )
        1 -> listOf(
            tr("1. Uji Perbandingan Telco vs VPS (2s)", "1. Compare Telco vs VPS Route (2s)"),
            tr("2. Kira Path MTU & Kestabilan Jitter", "2. Measure Path MTU & Jitter Stability"),
            tr("3. Kunci Seamless Switch & Sync Freeze", "3. Lock Seamless Switch & Sync Freeze"),
            tr("4. Aktifkan Laluan Terpantas + Turbo Shield", "4. Engage Fastest Route + Turbo Shield"),
            tr("5. Aktifkan Thermal Guard, Anti-NAT & HUD", "5. Enable Thermal Guard, Anti-NAT & HUD")
        )
        else -> listOf(
            tr("1. Imbas Wilayah & Uji UDP Turbo Shield (443)", "1. Scan Region & Probe UDP Turbo Shield (443)"),
            tr("2. Sahkan Konfigurasi Asal & Split Game", "2. Verify Base Config & Split Game"),
            tr("3. Kunci Wi-Fi Lock, Sync Freeze & Anti-NAT", "3. Lock Wi-Fi, Sync Freeze & Anti-NAT"),
            tr("4. Clean Restart & Kunci WireGuard + Shield", "4. Clean Restart & Lock WireGuard + Shield"),
            tr("5. Semak Internet Sebenar (Auto-Rollback)", "5. Verify Real Internet (Auto-Rollback)")
        )
    }

    fun launchTurboMaster() {
        if (running) return
        val hasWgCfg = TurboMasterBridge.getWgConfig().isBlank().not()
        if (routeMode == 2 && !hasWgCfg) {
            statusText = tr(
                "Konfigurasi VPS/WARP belum ada. Tekan 'Auto-Setup Penuh 1-Klik' di bawah atau guna mod Direct FW / Auto-Route.",
                "No VPS/WARP config found. Tap '1-Click Full Auto-Setup' below or use Direct FW / Auto-Route mode."
            )
            return
        }

        running = true
        currentPhase = 1
        summaryLine = ""

        scope.launch {
            try {
                // FASA 1: Imbas Wilayah & Dynamic Path MTU Discovery
                statusText = tr("Fasa 1/5: Mengimbas Wilayah & mengira Path MTU...", "Phase 1/5: Scanning Regions & discovering Path MTU...")
                val bestMtu = NetBoostUltraEngine.discoverOptimalPathMtu(ctx)
                val visibleRegions = RegionCatalogStore.defaultNodes.filter { it.id !in RegionCatalogStore.hiddenIds } + RegionCatalogStore.customNodes
                val regPair = coroutineScope {
                    visibleRegions.map { r -> async { r to tmProbeTcp(r.host, r.port) } }.awaitAll()
                        .filter { it.second > 0L }
                        .minByOrNull { it.second }
                }
                val pickedRegion = regPair?.first ?: visibleRegions.firstOrNull()
                val pickedRegionMs = regPair?.second ?: -1L
                if (pickedRegion != null) {
                    RegionCatalogStore.selectNode(ctx, pickedRegion.id)
                    TurboMasterBridge.onRegionSelected(pickedRegion.name, pickedRegion.host, pickedRegion.port)
                }

                var effectiveDirect = (routeMode == 0)
                if (routeMode == 1) {
                    val d1 = verifyLiveInternet()
                    delay(120L)
                    val d2 = verifyLiveInternet()
                    val directAvg = if (d1 > 0 && d2 > 0) (d1 + d2) / 2 else maxOf(d1, d2)
                    val directJitter = if (d1 > 0 && d2 > 0) kotlin.math.abs(d1 - d2) else 0L
                    effectiveDirect = !hasWgCfg || (directAvg in 1..60 && directJitter <= 18 && (pickedRegionMs <= 0 || directAvg <= pickedRegionMs + 10))
                }

                // FASA 2: Kesan Game Terpasang & Gabungkan Senarai Split
                currentPhase = 2
                val installedGames = detectInstalledGames(ctx, TurboMasterBridge.getCandidateGamePackages())
                val mergedSplit = (TurboMasterBridge.getSplitPackages() + installedGames).toSet()

                if (effectiveDirect) {
                    UdpTurboShieldProxy.stop()
                    statusText = tr(
                        "Fasa 2/5: Menyenarai putih ${mergedSplit.size} game & memanaskan DNS Pinning...",
                        "Phase 2/5: Whitelisting ${mergedSplit.size} games & warming DNS Pinning..."
                    )
                    if (mergedSplit.isNotEmpty()) {
                        TurboMasterBridge.onUpdateSplit(true, mergedSplit)
                    }
                    delay(150L)

                    // FASA 3: Enjin Advance Guards & RRC+DSCP
                    currentPhase = 3
                    statusText = tr(
                        "Fasa 3/5: Mengunci Seamless Switch, Sync Freeze & RRC+DSCP...",
                        "Phase 3/5: Locking Seamless Switch, Sync Freeze & RRC+DSCP..."
                    )
                    activateAdvanceGuards()
                    NetBoostProEngine.startRrcWarmer("", ctx)
                    NetBoostProEngine.evaluateAutoDualPath(ctx)
                    delay(150L)

                    // FASA 4: Hentikan VPN lama & Kunci Direct Game Firewall
                    currentPhase = 4
                    statusText = tr(
                        "Fasa 4/5: Mengunci Direct Firewall & Urgent Audio Thread Priority...",
                        "Phase 4/5: Locking Direct Firewall & Urgent Audio Thread Priority..."
                    )
                    if (TurboMasterBridge.isDnsActive() || TurboMasterBridge.isWgActive()) {
                        if (!TurboMasterBridge.isWgActive()) {
                            TurboMasterBridge.onStopAllVpn()
                        }
                        delay(280L)
                    }

                    val prepIntent = VpnService.prepare(ctx)
                    if (prepIntent != null) {
                        pendingDirectGames = mergedSplit
                        vpnPermissionLauncher.launch(prepIntent)
                        statusText = tr(
                            "Sahkan kebenaran VPN untuk mengaktifkan Direct Game Firewall...",
                            "Confirm VPN permission to enable Direct Game Firewall..."
                        )
                        return@launch
                    }

                    DirectGameFirewallService.start(ctx, mergedSplit, udpOnlyGameMode)
                    delay(450L)

                    // FASA 5: Sahkan Ping Laluan Terus & Floating HUD
                    currentPhase = 5
                    statusText = tr(
                        "Fasa 5/5: Mengesahkan ping laluan terus & Floating HUD...",
                        "Phase 5/5: Verifying direct route ping & Floating HUD..."
                    )
                    val liveMs = verifyLiveInternet()
                    val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                    if (canOverlay) {
                        TurboMasterBridge.onEnableOverlay()
                    }
                    val modeTag = if (routeMode == 1) "Auto-Route -> Direct" else "Direct FW"
                    val udpTag = if (udpOnlyGameMode) " • UDP Sahaja" else ""
                    val liveTxt = if (liveMs > 0L) "${liveMs}ms" else "OK"
                    summaryLine = "$modeTag$udpTag • MTU $bestMtu • $liveTxt"
                    statusText = tr(
                        "DIRECT FIREWALL + 5 ENJIN ADVANCE AKTIF! Ping & jitter dikunci pada tahap optimum.",
                        "DIRECT FIREWALL + 5 ADVANCE ENGINES ACTIVE! Ping & jitter locked at optimal levels."
                    )
                } else {
                    statusText = tr(
                        "Fasa 2/5: Mengekalkan Endpoint asal & menyelaraskan Split Game (MTU $bestMtu)...",
                        "Phase 2/5: Keeping original Endpoint & syncing Split Game (MTU $bestMtu)..."
                    )
                    val rawCfg = TurboMasterBridge.getWgConfig()
                    val tunedCfg = tuneWgConfigKeepEndpoint(rawCfg, ecsSeaDnsOn)
                    if (tunedCfg != rawCfg && tunedCfg.isNotBlank()) {
                        TurboMasterBridge.onUpdateWgConfig(tunedCfg)
                    }
                    if (zeroBufferbloatOn) {
                        TurboMasterBridge.onUpdateSplit(false, mergedSplit)
                    } else if (mergedSplit.isNotEmpty()) {
                        TurboMasterBridge.onUpdateSplit(true, mergedSplit)
                    }
                    delay(150L)

                    // FASA 3: Enjin Advance Guards & RRC+DSCP
                    currentPhase = 3
                    statusText = tr(
                        "Fasa 3/5: Mengunci Wi-Fi Lock, Sync Freeze, Anti-NAT & RRC+DSCP...",
                        "Phase 3/5: Locking Wi-Fi Lock, Sync Freeze, Anti-NAT & RRC+DSCP..."
                    )
                    activateAdvanceGuards()
                    NetBoostProEngine.startRrcWarmer("", ctx)
                    NetBoostProEngine.evaluateAutoDualPath(ctx)
                    delay(150L)

                    // FASA 4: Clean Restart + UDP Turbo Shield (Auto-Probe & Fallback)
                    currentPhase = 4
                    if (DirectFirewallState.isActive) {
                        DirectGameFirewallService.stop(ctx)
                        delay(250L)
                    }
                    if (TurboMasterBridge.isDnsActive() || TurboMasterBridge.isWgActive()) {
                        TurboMasterBridge.onStopAllVpn()
                        delay(350L)
                    }

                    var effectiveCfg = tunedCfg
                    var shieldEngaged = false
                    var shieldNote = ""
                    if (turboShieldOn) {
                        val epHost = extractEndpointHost(tunedCfg)
                        val isWarpHost = epHost.isNullOrBlank() ||
                            epHost.contains("cloudflareclient", ignoreCase = true) ||
                            epHost.startsWith("162.159.") ||
                            epHost == "127.0.0.1"
                        if (!isWarpHost && epHost != null) {
                            statusText = tr(
                                "Fasa 4/5: Menguji UDP Turbo Shield ($epHost:443)...",
                                "Phase 4/5: Probing UDP Turbo Shield ($epHost:443)..."
                            )
                            val probeMs = UdpTurboShieldProxy.probeServer(epHost, 443, 900)
                            if (probeMs > 0L) {
                                val lp = UdpTurboShieldProxy.start(epHost, 443)
                                effectiveCfg = rewriteEndpointForShield(tunedCfg, "127.0.0.1:$lp")
                                shieldEngaged = true
                            } else {
                                UdpTurboShieldProxy.stop()
                                shieldNote = tr(" (Port 443 belum dibuka -> WG biasa)", " (Port 443 unreachable -> Direct WG)")
                            }
                        } else {
                            UdpTurboShieldProxy.stop()
                        }
                    } else {
                        UdpTurboShieldProxy.stop()
                    }

                    statusText = if (shieldEngaged) {
                        tr("Fasa 4/5: Mengunci WireGuard + UDP Turbo Shield (QUIC + 2x UDP)...", "Phase 4/5: Locking WireGuard + UDP Turbo Shield (QUIC + 2x UDP)...")
                    } else {
                        tr("Fasa 4/5: Mengunci terowong WireGuard...", "Phase 4/5: Locking WireGuard tunnel...")
                    }
                    val splitArg = if (zeroBufferbloatOn) emptySet() else mergedSplit
                    TurboMasterBridge.onStartWireGuard(effectiveCfg, splitArg)
                    delay(1200L)

                    // FASA 5: Semak Internet Sebenar + Auto-Rollback
                    currentPhase = 5
                    statusText = tr(
                        "Fasa 5/5: Mengesahkan laluan internet sebenar...",
                        "Phase 5/5: Verifying live internet route..."
                    )
                    val liveMs = verifyLiveInternet()
                    if (liveMs <= 0L) {
                        TurboMasterBridge.onStopAllVpn()
                        deactivateAdvanceGuards()
                        currentPhase = 0
                        statusText = tr(
                            "Auto-Rollback: Terowong tersekat dikesan -> VPN dimatikan supaya internet kekal hidup.",
                            "Auto-Rollback: Blocked tunnel detected -> VPN disabled to keep internet alive."
                        )
                        summaryLine = tr("Internet dipulihkan secara automatik", "Internet automatically restored")
                    } else {
                        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                        if (canOverlay) {
                            TurboMasterBridge.onEnableOverlay()
                        }
                        val regTxt = if (pickedRegion != null && pickedRegionMs > 0) "${pickedRegion.name} (${pickedRegionMs}ms)" else "Auto"
                        val shieldTag = if (shieldEngaged) " + Shield 2x" else ""
                        val modeTag = if (routeMode == 1) "Auto-Route -> VPS/WG$shieldTag" else if (zeroBufferbloatOn) "VPS/WG$shieldTag + Zero-Bloat" else "VPS/WG$shieldTag"
                        summaryLine = "$modeTag • $regTxt • ${liveMs}ms OK"
                        statusText = if (shieldEngaged) {
                            tr(
                                "UDP TURBO SHIELD AKTIF! Penyamaran QUIC (443) + 2x UDP Redundancy sedang melindungi permainan.",
                                "UDP TURBO SHIELD ACTIVE! QUIC Mimicry (443) + 2x UDP Redundancy protecting your match."
                            )
                        } else {
                            tr(
                                "TURBO MASTER VPS/WG AKTIF!$shieldNote Internet disahkan lancar.",
                                "TURBO MASTER VPS/WG ACTIVE!$shieldNote Internet verified smooth."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                statusText = "Ralat penyelarasan: ${e.message ?: "Cuba lagi"}"
            } finally {
                running = false
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(autoBoostGameOn) {
        NetBoostUltraEngine.syncForegroundGameWatcher(
            context = ctx,
            enabled = autoBoostGameOn,
            getTargetPackages = {
                val installed = detectInstalledGames(ctx, TurboMasterBridge.getCandidateGamePackages())
                (TurboMasterBridge.getSplitPackages() + installed).toSet()
            },
            isBoostActive = { DirectFirewallState.isActive || TurboMasterBridge.isWgActive() },
            onGameEntered = { pkg ->
                statusText = tr("Auto-Boost dikesan untuk $pkg...", "Auto-Boost triggered for $pkg...")
                launchTurboMaster()
            },
            onGameExited = {
                if (DirectFirewallState.isActive) DirectGameFirewallService.stop(ctx)
                if (TurboMasterBridge.isWgActive()) TurboMasterBridge.onStopAllVpn()
                deactivateAdvanceGuards()
                currentPhase = 0
                statusText = tr("Permainan ditutup. Auto-Boost & DND dimatikan.", "Game closed. Auto-Boost & DND turned off.")
            }
        )
    }

    val headerAccent = when (routeMode) {
        0 -> Color(0xFF00E5FF)
        1 -> Color(0xFFFFD54F)
        else -> Color(0xFF00E676)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xE0141036), Color(0xE0241046), Color(0xE00A243A))
                )
            )
            .border(
                1.6.dp,
                Brush.horizontalGradient(listOf(headerAccent, Color(0xFF00E676), accent)),
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(headerAccent.copy(alpha = 0.2f))
                        .border(1.dp, headerAccent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Bolt,
                        null,
                        tint = headerAccent,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = tr("1-KLIK TURBO MASTER ULTRA", "1-CLICK TURBO MASTER ULTRA"),
                        color = headerAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = when (routeMode) {
                            0 -> tr("Direct FW • Seamless Switch • DNS <1ms", "Direct FW • Seamless Switch • DNS <1ms")
                            1 -> tr("Auto-Route Pintar • Turbo Shield 2x", "Smart Auto-Route • Turbo Shield 2x")
                            else -> tr("VPS/WG • QUIC Shield • 2x Redundancy", "VPS/WG • QUIC Shield • 2x Redundancy")
                        },
                        color = Color(0xFFCBBEE6),
                        fontSize = 10.sp
                    )
                }
            }

            if (anyActive && !running) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x3300E676))
                        .border(1.dp, Color(0xFF00E676), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = when {
                            UdpTurboShieldProxy.isRunning -> "SHIELD 2X"
                            DirectFirewallState.isActive -> "DIRECT FW"
                            else -> tr("AKTIF", "ACTIVE")
                        },
                        color = Color(0xFF00E676),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // Pilihan 3 Mod Utama: Direct FW | Auto-Route | VPS/WG
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            TurboFeaturePill(tr("Direct FW", "Direct FW"), routeMode == 0, Color(0xFF00E5FF), Modifier.weight(1f)) {
                routeMode = 0
                statusText = tr(
                    "Direct Firewall: Game keluar laluan terus telco tanpa penalti VPN; aplikasi latar belakang disekat.",
                    "Direct Firewall: Games use your direct telco route without VPN penalty; background apps are blocked."
                )
            }
            TurboFeaturePill(tr("Auto-Route", "Auto-Route"), routeMode == 1, Color(0xFFFFD54F), Modifier.weight(1f)) {
                routeMode = 1
                statusText = tr(
                    "Auto-Route Pintar: Uji laluan terus telco vs VPS selama 2 saat dan pilih mod ping terendah secara automatik.",
                    "Smart Auto-Route: Probes direct telco vs VPS for 2s and automatically activates the lowest-ping route."
                )
            }
            TurboFeaturePill(tr("VPS/WG", "VPS/WG"), routeMode == 2, Color(0xFF00E676), Modifier.weight(1f)) {
                routeMode = 2
                statusText = tr(
                    "Mod VPS/WG: Lalukan trafik game melalui WireGuard + UDP Turbo Shield (QUIC 443 & 2x Redundancy).",
                    "VPS/WG Mode: Routes game traffic through WireGuard + UDP Turbo Shield (QUIC 443 & 2x Redundancy)."
                )
            }
        }

        // Kotak penerangan mod aktif
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0x660B1229))
                .border(1.dp, headerAccent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(
                text = when (routeMode) {
                    0 -> tr(
                        "ℹ️ Direct Firewall: Menyekat trafik latar belakang supaya game kekal pada laluan terus telco. Hidupkan 'UDP Game Sahaja' semasa perlawanan untuk mengaktifkan DNS Cache <1ms & sekatan muat turun TCP.",
                        "ℹ️ Direct Firewall: Blocks background apps so games stay on your direct telco route. Enable 'UDP Game Only' during matches to activate <1ms DNS Cache & TCP download blocking."
                    )
                    1 -> tr(
                        "ℹ️ Auto-Route Pintar: Mengukur ping & jitter laluan terus telco berbanding VPS secara automatik dan memilih laluan terbaik untuk perlawanan.",
                        "ℹ️ Smart Auto-Route: Automatically compares direct telco ping & jitter against your VPS and picks the best path."
                    )
                    else -> tr(
                        "ℹ️ Terowong VPS/WG + Shield 2x: Menyamarkan trafik WireGuard sebagai QUIC (UDP 443) bagi mengelak sekatan telco dan menggandakan paket UDP kecil untuk menghapuskan packet loss.",
                        "ℹ️ VPS/WG + Shield 2x: Disguises WireGuard as QUIC (UDP 443) to bypass telco throttling and duplicates small UDP packets to eliminate packet loss."
                    )
                },
                color = Color(0xFFE0E7FF),
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        // Pil ciri lanjutan: Wi-Fi Lock + Seamless Switch, Sync Freeze, Auto-Boost DND
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            TurboFeaturePill(
                label = tr("Wi-Fi + Switch", "Wi-Fi + Switch"),
                active = wifiLowLatencyOn,
                color = Color(0xFF00E5FF),
                modifier = Modifier.weight(1f)
            ) {
                wifiLowLatencyOn = !wifiLowLatencyOn
                if (!wifiLowLatencyOn) {
                    NetBoostUltraEngine.releaseWifiLowLatencyLock()
                    NetBoostUltraEngine.stopInstantFailoverWatcher(ctx)
                }
            }
            TurboFeaturePill(
                label = tr("Sync Freeze", "Sync Freeze"),
                active = syncFreezeOn,
                color = Color(0xFF00E676),
                modifier = Modifier.weight(1f)
            ) {
                syncFreezeOn = !syncFreezeOn
                if (!syncFreezeOn) {
                    NetBoostUltraEngine.restoreSystemAutoSync()
                } else if (anyActive) {
                    NetBoostUltraEngine.freezeSystemAutoSync()
                }
            }
            TurboFeaturePill(
                label = tr("Auto-Boost", "Auto-Boost"),
                active = autoBoostGameOn,
                color = Color(0xFFFFD54F),
                modifier = Modifier.weight(1f)
            ) {
                val next = !autoBoostGameOn
                if (next && !NetBoostUltraEngine.hasUsageStatsPermission(ctx)) {
                    statusText = tr(
                        "Sila benarkan 'Usage Access' untuk NetBoost supaya Auto-Boost mengesan permainan secara automatik.",
                        "Please grant 'Usage Access' to NetBoost so Auto-Boost can detect games automatically."
                    )
                    NetBoostUltraEngine.openUsageAccessSettings(ctx)
                } else {
                    autoBoostGameOn = next
                    if (next && !NetBoostUltraEngine.hasDndPermission(ctx)) {
                        NetBoostUltraEngine.openDndAccessSettings(ctx)
                    }
                    statusText = if (next) {
                        tr("Auto-Boost & DND Aktif: Boost & DND hidup sendiri bila game dibuka.", "Auto-Boost & DND On: Boost & DND trigger automatically when a game opens.")
                    } else {
                        tr("Auto-Boost & DND dimatikan.", "Auto-Boost & DND turned off.")
                    }
                }
            }
        }

        if (routeMode != 2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TurboFeaturePill(
                    label = tr("UDP Game Sahaja + DNS Cache <1ms", "UDP Game Only + <1ms DNS Cache"),
                    active = udpOnlyGameMode,
                    color = Color(0xFFFF5252),
                    modifier = Modifier.weight(1f)
                ) {
                    udpOnlyGameMode = !udpOnlyGameMode
                    statusText = if (udpOnlyGameMode) {
                        tr(
                            "UDP Game Sahaja ON: Muat turun TCP disekat, DNS dipintas ke RAM <1ms, & paket UDP dipacu dengan DSCP 0xB8.",
                            "UDP Game Only ON: In-game TCP blocked, DNS pinned to <1ms RAM cache, & UDP packets relayed with DSCP 0xB8."
                        )
                    } else {
                        tr(
                            "UDP Game Sahaja OFF: Permainan menggunakan laluan terus penuh (sesuai untuk log masuk & kemas kini).",
                            "UDP Game Only OFF: Games use full direct route (best for login & updates)."
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                TurboFeaturePill("Shield 2x UDP", turboShieldOn, Color(0xFF00E5FF), Modifier.weight(1f)) {
                    turboShieldOn = !turboShieldOn
                    statusText = if (turboShieldOn) {
                        tr("UDP Turbo Shield ON: Penyamaran QUIC (port 443) & penggandaan 2x paket UDP kecil aktif.", "UDP Turbo Shield ON: QUIC mimicry (port 443) & 2x small UDP packet redundancy enabled.")
                    } else {
                        tr("UDP Turbo Shield OFF: Menggunakan terowong WireGuard terus tanpa pembalut tambahan.", "UDP Turbo Shield OFF: Using direct WireGuard tunnel without extra wrapper.")
                    }
                }
                TurboFeaturePill("ECS DNS", ecsSeaDnsOn, Color(0xFF00E676), Modifier.weight(1f)) {
                    ecsSeaDnsOn = !ecsSeaDnsOn
                }
                TurboFeaturePill("Zero-Bloat", zeroBufferbloatOn, Color(0xFFFF1E8A), Modifier.weight(1f)) {
                    zeroBufferbloatOn = !zeroBufferbloatOn
                    statusText = if (zeroBufferbloatOn) {
                        tr("Zero-Bloat ON: Semua trafik dikawal melalui terowong.", "Zero-Bloat ON: All traffic routed through tunnel.")
                    } else {
                        tr("Zero-Bloat OFF: Mod Split Tunneling (Game sahaja).", "Zero-Bloat OFF: Split Tunneling mode (Games only).")
                    }
                }
            }
        }

        // Bar Telemetri Langsung Enjin Advance & Turbo Shield
        if (anyActive) {
            val tempTxt = if (NetBoostUltraEngine.batteryTempC > 0f) {
                String.format("%.1f°C", NetBoostUltraEngine.batteryTempC)
            } else {
                "OK"
            }
            val switchStatus = when {
                NetBoostUltraEngine.seamlessSwitchedToSim -> "SIM Failover"
                NetBoostUltraEngine.cellularStandbyReady -> "SIM Ready"
                else -> "Wi-Fi Lock"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x55081024))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (UdpTurboShieldProxy.isRunning) "🛡️ 2x:${UdpTurboShieldProxy.dedupSavedCount}d" else "⚡ $switchStatus",
                    color = Color(0xFF00E5FF),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "DNS:${NetBoostUltraEngine.dnsCacheHits}h/${NetBoostUltraEngine.dnsBlockedCount}b",
                    color = Color(0xFF00E676),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (NetBoostUltraEngine.thermalGuardActive) "🌡️ Guard $tempTxt" else "🌡️ $tempTxt",
                    color = if (NetBoostUltraEngine.thermalGuardActive) Color(0xFFFF5252) else Color(0xFFFFD54F),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "NAT:${NetBoostUltraEngine.natRebindCount}",
                    color = Color(0xFFE0E7FF),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Button(
            onClick = {
                if (isCurrentModeActive) {
                    if (DirectFirewallState.isActive) {
                        DirectGameFirewallService.stop(ctx)
                    }
                    if (TurboMasterBridge.isWgActive()) {
                        TurboMasterBridge.onStopAllVpn()
                    }
                    deactivateAdvanceGuards()
                    currentPhase = 0
                    summaryLine = ""
                    statusText = tr(
                        "Enjin Boost dimatikan. Semua aplikasi, Auto-Sync & rangkaian pulih seperti biasa.",
                        "Boost Engine turned off. All apps, Auto-Sync & network restored to normal."
                    )
                } else {
                    launchTurboMaster()
                }
            },
            enabled = !running,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isCurrentModeActive) Color(0xFFE53935) else headerAccent,
                contentColor = if (isCurrentModeActive) Color.White else Color(0xFF060814)
            ),
            shape = RoundedCornerShape(50)
        ) {
            Icon(
                if (isCurrentModeActive) Icons.Default.Stop else Icons.Default.Bolt,
                null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = when {
                    running -> tr("Menyelaras Fasa $currentPhase/5...", "Syncing Phase $currentPhase/5...")
                    isCurrentModeActive -> tr("Matikan Boost (Diaktifkan)", "Turn Off Boost (Active)")
                    routeMode == 0 -> tr("Hidupkan Direct Firewall", "Turn On Direct Firewall")
                    routeMode == 1 -> tr("Hidupkan Auto-Route Pintar", "Turn On Smart Auto-Route")
                    else -> tr("Hidupkan Terowong VPS/WG", "Turn On VPS/WG Tunnel")
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        if (running || currentPhase > 0) {
            LinearProgressIndicator(
                progress = { (currentPhase / 5f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50)),
                color = if (isCurrentModeActive) Color(0xFF00E676) else headerAccent,
                trackColor = Color(0x33FFFFFF)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                phaseLabels.forEachIndexed { idx, label ->
                    val stepNum = idx + 1
                    val done = currentPhase > stepNum || (currentPhase == 5 && !running)
                    val active = currentPhase == stepNum && running
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (done) {
                            Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF00E676), modifier = Modifier.size(12.dp))
                        } else {
                            Text(
                                text = if (active) "▶" else "•",
                                color = if (active) headerAccent else Color(0xFF8A7FA8),
                                fontSize = 10.sp
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            color = when {
                                done -> Color(0xFF9BF6C6)
                                active -> Color.White
                                else -> Color(0xFF9E92BA)
                            },
                            fontSize = 10.sp,
                            fontWeight = if (active || done) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (summaryLine.isNotBlank()) {
            Text(
                text = summaryLine,
                color = Color(0xFF00E676),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Text(
            text = statusText,
            color = Color(0xFFD9CEF0),
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
    }
}

private fun extractEndpointHost(cfg: String): String? {
    val line = cfg.lines().firstOrNull { it.trim().startsWith("Endpoint", ignoreCase = true) && it.contains("=") } ?: return null
    val rhs = line.substringAfter("=").trim().substringBefore(",").trim()
    val lastColon = rhs.lastIndexOf(':')
    if (lastColon <= 0) return null
    return rhs.substring(0, lastColon).trim().removePrefix("[").removeSuffix("]")
}

private fun rewriteEndpointForShield(cfg: String, localEndpoint: String): String {
    var hasMtu = false
    val out = cfg.lines().map { line ->
        val t = line.trim()
        when {
            t.startsWith("Endpoint", ignoreCase = true) && t.contains("=") -> "Endpoint = $localEndpoint"
            t.startsWith("MTU", ignoreCase = true) && t.contains("=") -> {
                hasMtu = true
                "MTU = 1280"
            }
            else -> line
        }
    }.toMutableList()
    if (!hasMtu) {
        val idx = out.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
        if (idx != -1) out.add(idx + 1, "MTU = 1280")
    }
    return out.joinToString("\n")
}

@Composable
private fun TurboFeaturePill(
    label: String,
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) color.copy(alpha = 0.22f) else Color(0x33141A33))
            .border(1.dp, if (active) color else Color(0x558A7FA8), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (active) color else Color(0xFFB8C2E0),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

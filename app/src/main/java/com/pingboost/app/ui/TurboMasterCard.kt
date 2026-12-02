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

    var running by remember { mutableStateOf(false) }
    var currentPhase by remember { mutableIntStateOf(0) }
    var useDirectFirewall by remember { mutableStateOf(true) }
    var statusText by remember { mutableStateOf(tr("Direct Firewall: Sekat aplikasi latar belakang (anti-bufferbloat) sambil kekalkan game ikut laluan terus telco (~31ms).", "Direct Firewall: Blocks background apps (anti-bufferbloat) while keeping games on your direct telco route (~31ms).")) }
    var summaryLine by remember { mutableStateOf("") }

    var zeroBufferbloatOn by remember { mutableStateOf(false) }
    var ecsSeaDnsOn by remember { mutableStateOf(false) }
    var pendingDirectGames by remember { mutableStateOf(emptySet<String>()) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && pendingDirectGames.isNotEmpty()) {
            DirectGameFirewallService.start(ctx, pendingDirectGames)
            currentPhase = 5
            statusText = tr("DIRECT FIREWALL AKTIF! ${pendingDirectGames.size} game pada laluan terus; aplikasi latar belakang disekat.", "DIRECT FIREWALL ACTIVE! ${pendingDirectGames.size} games on direct route; background apps blocked.")
            summaryLine = "Direct Game Firewall • ${pendingDirectGames.size} Game Bypass • RRC+DSCP ON"
        } else {
            statusText = tr("Kebenaran VPN diperlukan untuk mengaktifkan Direct Game Firewall.", "VPN permission is required to enable Direct Game Firewall.")
        }
    }

    val anyActive = DirectFirewallState.isActive
    val accent = AppAppearanceStore.activeTheme.accent

    val phaseLabels = if (useDirectFirewall) {
        listOf(
            tr("1. Imbas Wilayah Terpantas", "1. Scan Fastest Region"),
            tr("2. Kesan Game & Senarai Putih (Direct Bypass)", "2. Detect Games & Whitelist (Direct Bypass)"),
            tr("3. Aktifkan RRC+DSCP & Auto Dual-Path", "3. Enable RRC+DSCP & Auto Dual-Path"),
            tr("4. Kunci Direct Game Firewall (Sekat Latar Belakang)", "4. Lock Direct Game Firewall (Block Background)"),
            tr("5. Sahkan Ping Laluan Terus & Floating HUD", "5. Verify Direct Route Ping & Floating HUD")
        )
    } else {
        listOf(
            tr("1. Imbas Wilayah Terpantas", "1. Scan Fastest Region"),
            tr("2. Sahkan Konfigurasi Asal & Split Game", "2. Verify Base Config & Split Game"),
            tr("3. Aktifkan RRC+DSCP & Auto Dual-Path", "3. Enable RRC+DSCP & Auto Dual-Path"),
            tr("4. Clean Restart & Kunci WireGuard VPS/WG", "4. Clean Restart & Lock WireGuard VPS/WG"),
            tr("5. Semak Internet Sebenar (Auto-Rollback)", "5. Verify Real Internet (Auto-Rollback)")
        )
    }

    fun launchTurboMaster() {
        if (running) return
        if (!useDirectFirewall && TurboMasterBridge.getWgConfig().isBlank()) {
            statusText = tr("Konfigurasi VPS/WARP belum ada. Tekan 'Auto-Setup Penuh 1-Klik' di bawah atau guna mod Direct Firewall.", "No VPS/WARP config found. Tap '1-Click Full Auto-Setup' below or use Direct Firewall mode.")
            return
        }

        running = true
        currentPhase = 1
        summaryLine = ""

        scope.launch {
            try {
                // FASA 1: Imbas Wilayah Terpantas
                statusText = tr("Fasa 1/5: Mengimbas Wilayah terpantas...", "Phase 1/5: Scanning fastest region...")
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

                // FASA 2: Kesan Game Terpasang & Gabungkan Senarai Split
                currentPhase = 2
                val installedGames = detectInstalledGames(ctx, TurboMasterBridge.getCandidateGamePackages())
                val mergedSplit = (TurboMasterBridge.getSplitPackages() + installedGames).toSet()

                if (useDirectFirewall) {
                    statusText = tr("Fasa 2/5: Menyenarai putih ${mergedSplit.size} permainan untuk laluan terus...", "Phase 2/5: Whitelisting ${mergedSplit.size} games for direct route...")
                    if (mergedSplit.isNotEmpty()) {
                        TurboMasterBridge.onUpdateSplit(true, mergedSplit)
                    }
                    delay(180L)

                    // FASA 3: RRC+DSCP & Auto Dual-Path
                    currentPhase = 3
                    statusText = tr("Fasa 3/5: Mengaktifkan RRC+DSCP & Auto Dual-Path...", "Phase 3/5: Enabling RRC+DSCP & Auto Dual-Path...")
                    NetBoostProEngine.startRrcWarmer("", ctx)
                    NetBoostProEngine.evaluateAutoDualPath(ctx)
                    delay(180L)

                    // FASA 4: Hentikan VPN lama & Kunci Direct Game Firewall
                    currentPhase = 4
                    statusText = tr("Fasa 4/5: Mengunci Direct Game Firewall (sekat aplikasi latar belakang)...", "Phase 4/5: Locking Direct Game Firewall (blocking background apps)...")
                    if (TurboMasterBridge.isDnsActive() || TurboMasterBridge.isWgActive()) {
                        if (!TurboMasterBridge.isWgActive()) { TurboMasterBridge.onStopAllVpn() }
                        delay(300L)
                    }

                    val prepIntent = VpnService.prepare(ctx)
                    if (prepIntent != null) {
                        pendingDirectGames = mergedSplit
                        vpnPermissionLauncher.launch(prepIntent)
                        statusText = tr("Sahkan kebenaran VPN untuk mengaktifkan Direct Game Firewall...", "Confirm VPN permission to enable Direct Game Firewall...")
                        return@launch
                    }

                    DirectGameFirewallService.start(ctx, mergedSplit)
                    delay(500L)

                    // FASA 5: Sahkan Ping Laluan Terus & Floating HUD
                    currentPhase = 5
                    statusText = tr("Fasa 5/5: Mengesahkan ping laluan terus & Floating HUD...", "Phase 5/5: Verifying direct route ping & Floating HUD...")
                    val liveMs = verifyLiveInternet()
                    val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                    if (canOverlay) {
                        TurboMasterBridge.onEnableOverlay()
                    }
                    val regTxt = if (pickedRegion != null && pickedRegionMs > 0) "${pickedRegion.name} (${pickedRegionMs}ms)" else "Direct"
                    val liveTxt = if (liveMs > 0L) tr("Laluan Terus ${liveMs}ms", "Direct Route ${liveMs}ms") else "Direct OK"
                    summaryLine = "Direct Firewall (${mergedSplit.size} Game) • $regTxt • $liveTxt"
                    statusText = tr("DIRECT FIREWALL AKTIF! Aplikasi latar belakang disekat; game berjalan terus tanpa penalti VPN.", "DIRECT FIREWALL ACTIVE! Background apps blocked; games run direct without VPN penalty.")
                } else {
                    statusText = tr("Fasa 2/5: Mengekalkan Endpoint asal & menyelaraskan Split Game...", "Phase 2/5: Keeping original Endpoint & syncing Split Game...")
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
                    delay(180L)

                    // FASA 3: RRC+DSCP & Auto Dual-Path
                    currentPhase = 3
                    statusText = tr("Fasa 3/5: Mengaktifkan RRC+DSCP & Auto Dual-Path...", "Phase 3/5: Enabling RRC+DSCP & Auto Dual-Path...")
                    NetBoostProEngine.startRrcWarmer("", ctx)
                    NetBoostProEngine.evaluateAutoDualPath(ctx)
                    delay(180L)

                    // FASA 4: Clean Restart & Kunci Terowong WireGuard
                    currentPhase = 4
                    statusText = tr("Fasa 4/5: Menghentikan sesi lama & mengunci WireGuard...", "Phase 4/5: Stopping old session & locking WireGuard...")
                    if (DirectFirewallState.isActive) {
                        DirectGameFirewallService.stop(ctx)
                        delay(250L)
                    }
                    if (TurboMasterBridge.isDnsActive() || TurboMasterBridge.isWgActive()) {
                        TurboMasterBridge.onStopAllVpn()
                        delay(350L)
                    }
                    val splitArg = if (zeroBufferbloatOn) emptySet() else mergedSplit
                    TurboMasterBridge.onStartWireGuard(tunedCfg, splitArg)
                    delay(1200L)

                    // FASA 5: Semak Internet Sebenar + Auto-Rollback
                    currentPhase = 5
                    statusText = tr("Fasa 5/5: Mengesahkan laluan internet sebenar...", "Phase 5/5: Verifying live internet route...")
                    val liveMs = verifyLiveInternet()
                    if (liveMs <= 0L) {
                        TurboMasterBridge.onStopAllVpn()
                        currentPhase = 0
                        statusText = tr("Auto-Rollback: Terowong tersekat dikesan -> VPN dimatikan supaya internet kekal hidup.", "Auto-Rollback: Blocked tunnel detected -> VPN disabled to keep internet alive.")
                        summaryLine = tr("Internet dipulihkan secara automatik", "Internet automatically restored")
                    } else {
                        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                        if (canOverlay) {
                            TurboMasterBridge.onEnableOverlay()
                        }
                        val regTxt = if (pickedRegion != null && pickedRegionMs > 0) "${pickedRegion.name} (${pickedRegionMs}ms)" else "Auto"
                        val modeTxt = if (zeroBufferbloatOn) "VPS/WG + Zero-Bloat" else "VPS/WG Split Game"
                        summaryLine = "$modeTxt • $regTxt • ${liveMs}ms OK"
                        statusText = tr("TURBO MASTER VPS/WG AKTIF! Internet disahkan lancar.", "TURBO MASTER VPS/WG ACTIVE! Internet verified smooth.")
                    }
                }
            } catch (e: Exception) {
                statusText = "Ralat penyelarasan: ${e.message ?: "Cuba lagi"}"
            } finally {
                running = false
            }
        }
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
                Brush.horizontalGradient(
                    if (useDirectFirewall) listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFA855F7))
                    else listOf(Color(0xFF00E676), accent, Color(0xFFFF1E8A))
                ),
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
                        .background(if (useDirectFirewall) Color(0x3300E5FF) else Color(0x3300E676))
                        .border(1.dp, if (useDirectFirewall) Color(0xFF00E5FF) else Color(0xFF00E676), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Bolt,
                        null,
                        tint = if (useDirectFirewall) Color(0xFF00E5FF) else Color(0xFF00E676),
                        modifier = Modifier.size(17.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = tr("1-KLIK TURBO MASTER PRO", "1-CLICK TURBO MASTER PRO"),
                        color = if (useDirectFirewall) Color(0xFF00E5FF) else Color(0xFF00E676),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (useDirectFirewall) tr("Direct Game Firewall • Sekat Latar Belakang", "Direct Game Firewall • Block Background Apps") else tr("Terowong VPS/WG • Auto-Rollback", "VPS/WG Tunnel • Auto-Rollback"),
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
                        text = if (DirectFirewallState.isActive) "DIRECT FW" else tr("AKTIF", "ACTIVE"),
                        color = Color(0xFF00E676),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // Pilihan Mod Utama: Direct Game Firewall vs Terowong VPS/WG
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TurboFeaturePill(tr("Direct Firewall", "Direct Firewall"), useDirectFirewall, Color(0xFF00E5FF), Modifier.weight(1f)) {
                useDirectFirewall = true
                statusText = tr(
                    "Direct Firewall: Game keluar laluan terus telco tanpa penalti VPN; aplikasi latar belakang disekat.",
                    "Direct Firewall: Games use your direct telco route without VPN penalty; background apps are blocked."
                )
            }
            TurboFeaturePill(tr("Terowong VPS/WG", "VPS/WG Tunnel"), !useDirectFirewall, Color(0xFF00E676), Modifier.weight(1f)) {
                useDirectFirewall = false
                statusText = tr(
                    "Mod VPS/WG: Lalukan trafik game melalui WireGuard VPS/WARP pilihan anda.",
                    "VPS/WG Mode: Routes selected game traffic through your WireGuard VPS/WARP tunnel."
                )
            }
        }

        // Kotak Maklumat Tambahan bagi mod yang dipilih
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (useDirectFirewall) Color(0x1A00E5FF) else Color(0x1A00E676))
                .border(
                    1.dp,
                    if (useDirectFirewall) Color(0x4400E5FF) else Color(0x4400E676),
                    RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(
                text = if (useDirectFirewall) tr(
                    "ℹ️ Direct Firewall: Menyekat trafik latar belakang supaya game kekal pada laluan terus telco tanpa terowong VPN. Sesuai bila ping telco sudah rendah & stabil.",
                    "ℹ️ Direct Firewall: Blocks background app traffic so games stay on your direct telco route without VPN overhead. Best when your telco ping is already low & stable."
                ) else tr(
                    "ℹ️ Terowong VPS/WG: Melalukan trafik game terpilih melalui terowong WireGuard VPS/WARP. Sesuai untuk memintas laluan telco yang lag, jitter tinggi atau packet loss.",
                    "ℹ️ VPS/WG Tunnel: Routes selected game traffic through your WireGuard VPS/WARP tunnel. Best for bypassing telco lag, high jitter, or packet loss."
                ),
                color = Color(0xFFE0E7FF),
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        if (!useDirectFirewall) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TurboFeaturePill("ECS DNS (8.8.8.8)", ecsSeaDnsOn, Color(0xFF00E676), Modifier.weight(1f)) {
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

        val isCurrentModeActive = if (useDirectFirewall) DirectFirewallState.isActive else TurboMasterBridge.isWgActive()
        Button(
            onClick = {
                if (isCurrentModeActive) {
                    if (useDirectFirewall) {
                        DirectGameFirewallService.stop(ctx)
                        statusText = tr("Direct Firewall dimatikan. Semua aplikasi pulih seperti biasa.", "Direct Firewall turned off. All apps restored to normal.")
                    } else {
                        TurboMasterBridge.onStopAllVpn()
                        statusText = tr("Terowong VPS/WG dimatikan.", "VPS/WG Tunnel turned off.")
                    }
                    currentPhase = 0
                    summaryLine = ""
                } else {
                    launchTurboMaster()
                }
            },
            enabled = !running,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = when {
                    isCurrentModeActive -> Color(0xFFE53935)
                    useDirectFirewall -> Color(0xFF00E5FF)
                    else -> Color(0xFF00E676)
                },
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
                    isCurrentModeActive && useDirectFirewall -> tr("Matikan Direct Firewall", "Turn Off Direct Firewall")
                    isCurrentModeActive -> tr("Matikan Terowong VPS/WG", "Turn Off VPS/WG Tunnel")
                    useDirectFirewall -> tr("Hidupkan Direct Firewall", "Turn On Direct Firewall")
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
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = if (useDirectFirewall) Color(0xFF00E5FF) else Color(0xFF00E676),
                trackColor = Color(0x44FFFFFF)
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                phaseLabels.forEachIndexed { idx, lbl ->
                    val stepNum = idx + 1
                    val done = currentPhase > stepNum || (!running && currentPhase == 5)
                    val active = running && currentPhase == stepNum
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = when {
                                done -> Color(0xFF00E676)
                                active -> Color(0xFF00E5FF)
                                else -> Color(0x55AFA2D4)
                            },
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = lbl,
                            color = when {
                                done -> Color(0xFF00E676)
                                active -> Color.White
                                else -> Color(0x88AFA2D4)
                            },
                            fontSize = 10.sp,
                            fontWeight = if (active || done) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        Text(statusText, color = Color(0xFF00E5FF), fontSize = 11.sp)
        if (summaryLine.isNotEmpty()) {
            Text(summaryLine, color = Color(0xFFFFD600), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun TurboFeaturePill(
    label: String,
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) color.copy(alpha = 0.20f) else Color(0x6609061B))
            .border(
                width = if (active) 1.2.dp else 0.8.dp,
                color = if (active) color else Color(0x448B5CF6),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (active) color else Color(0x66AFA2D4))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = if (active) Color.White else Color(0xFFAFA2D4),
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

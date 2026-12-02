package com.pingboost.app.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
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
import androidx.compose.runtime.LaunchedEffect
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

// Hanya IPv4 rasmi Cloudflare WARP pada port UDP 2408 yang disahkan stabil (elak blackhole internet)
private val safeWarpEndpoints = listOf(
    "162.159.192.1:2408",
    "162.159.193.1:2408",
    "162.159.195.1:2408",
    "188.114.96.1:2408",
    "188.114.97.1:2408"
)

private suspend fun tmProbeTcp(host: String, port: Int, timeoutMs: Int = 650): Long = withContext(Dispatchers.IO) {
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

private suspend fun probeSafeWarpEndpoints(): List<Pair<String, Long>> = coroutineScope {
    safeWarpEndpoints.map { ep ->
        async {
            val host = ep.substringBefore(":")
            val ms = tmProbeTcp(host, 443, 600)
            ep to ms
        }
    }.awaitAll()
        .filter { it.second > 0L }
        .sortedBy { it.second }
        .take(3)
}

private fun tuneWgConfigSafe(
    rawConfig: String,
    fastestDns: String,
    bestEndpoint: String?
): String {
    if (rawConfig.isBlank()) return rawConfig
    var cfg = rawConfig
    if (Regex("""(?im)^\s*DNS\s*=""").containsMatchIn(cfg)) {
        cfg = cfg.replace(Regex("""(?im)^\s*DNS\s*=.*$"""), "DNS = $fastestDns")
    } else if (cfg.contains("[Interface]", ignoreCase = true)) {
        cfg = cfg.replaceFirst(Regex("""(?i)\[Interface\]"""), "[Interface]\nDNS = $fastestDns")
    }
    if (!Regex("""(?im)^\s*MTU\s*=""").containsMatchIn(cfg) && cfg.contains("[Interface]", ignoreCase = true)) {
        cfg = cfg.replaceFirst(Regex("""(?i)\[Interface\]"""), "[Interface]\nMTU = 1280")
    }
    // Hanya kemas kini endpoint WARP IPv4:2408 yang sah jika profil asal ialah WARP
    if (!bestEndpoint.isNullOrBlank() && Regex("""(?im)^\s*Endpoint\s*=""").containsMatchIn(cfg)) {
        val isWarpCfg = cfg.contains("162.159.") || cfg.contains("188.114.") || cfg.contains("engage.cloudflareclient", ignoreCase = true) || cfg.contains("2606:4700:")
        if (isWarpCfg) {
            cfg = cfg.replace(Regex("""(?im)^\s*Endpoint\s*=.*$"""), "Endpoint = $bestEndpoint")
        }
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
    var statusText by remember { mutableStateOf("Tekan 1-Klik untuk imbas Wilayah, ECS DNS, RRC+Dual-Path & sambung VPS/WG dengan selamat.") }
    var summaryLine by remember { mutableStateOf("") }

    var zeroBufferbloatOn by remember { mutableStateOf(false) }
    var ecsSeaDnsOn by remember { mutableStateOf(true) }
    var autoHopOn by remember { mutableStateOf(true) }

    var topBackupEndpoints by remember { mutableStateOf(emptyList<String>()) }
    var activeHopIndex by remember { mutableIntStateOf(0) }
    var activeRegionHost by remember { mutableStateOf("dynamodb.ap-southeast-1.amazonaws.com") }

    val anyActive = TurboMasterBridge.isWgActive() || TurboMasterBridge.isDnsActive()
    val accent = AppAppearanceStore.activeTheme.accent

    // Auto-Hop Failover hanya menggunakan nod IPv4:2408 yang disahkan
    LaunchedEffect(autoHopOn, topBackupEndpoints) {
        if (!autoHopOn || topBackupEndpoints.size < 2) return@LaunchedEffect
        var highPingStreak = 0
        while (true) {
            delay(4000L)
            if (TurboMasterBridge.isWgActive() && !running) {
                val ms = tmProbeTcp(activeRegionHost, 443, 650)
                if (ms < 0L || ms > 85L) highPingStreak++ else highPingStreak = 0
                if (highPingStreak >= 5) {
                    highPingStreak = 0
                    val nextIdx = (activeHopIndex + 1) % topBackupEndpoints.size
                    activeHopIndex = nextIdx
                    val nextEp = topBackupEndpoints[nextIdx]
                    val curCfg = TurboMasterBridge.getWgConfig()
                    val hoppedCfg = tuneWgConfigSafe(curCfg, if (ecsSeaDnsOn) "8.8.8.8, 9.9.9.11" else CustomDnsStore.activePrimary, nextEp)
                    if (hoppedCfg.isNotBlank() && hoppedCfg != curCfg) {
                        TurboMasterBridge.onUpdateWgConfig(hoppedCfg)
                        TurboMasterBridge.onStartWireGuard(hoppedCfg, TurboMasterBridge.getSplitPackages())
                        statusText = "Auto-Hop: Nod ditukar ke $nextEp"
                    }
                }
            } else {
                highPingStreak = 0
            }
        }
    }

    val phaseLabels = listOf(
        "1. Imbas Wilayah & Nod WARP IPv4 Sah",
        "2. Tala ECS DNS, MTU & Split Game",
        "3. Aktifkan RRC+DSCP & Auto Dual-Path",
        "4. Kunci Terowong WireGuard VPS/WG",
        "5. Sahkan Telemetri & Floating HUD"
    )

    fun launchTurboMaster() {
        if (running) return
        val rawCfgCheck = TurboMasterBridge.getWgConfig()
        if (rawCfgCheck.isBlank()) {
            statusText = "Konfigurasi VPS/WARP belum ada. Tekan 'Auto-Setup Penuh 1-Klik' di bawah dahulu."
            return
        }

        running = true
        currentPhase = 1
        summaryLine = ""

        scope.launch {
            try {
                // FASA 1: Imbas Wilayah & Nod WARP IPv4 Sah
                statusText = "Fasa 1/5: Mengimbas Wilayah & nod WARP terpantas..."
                val visibleRegions = RegionCatalogStore.defaultNodes.filter { it.id !in RegionCatalogStore.hiddenIds } + RegionCatalogStore.customNodes

                val regPair = coroutineScope {
                    visibleRegions.map { r -> async { r to tmProbeTcp(r.host, r.port) } }.awaitAll()
                        .filter { it.second > 0L }
                        .minByOrNull { it.second }
                }
                val epList = probeSafeWarpEndpoints()

                val pickedRegion = regPair?.first ?: visibleRegions.firstOrNull()
                val pickedRegionMs = regPair?.second ?: -1L
                if (pickedRegion != null) {
                    activeRegionHost = pickedRegion.host
                    RegionCatalogStore.selectNode(ctx, pickedRegion.id)
                    TurboMasterBridge.onRegionSelected(pickedRegion.name, pickedRegion.host, pickedRegion.port)
                }

                val chosenDnsLine = if (ecsSeaDnsOn) "8.8.8.8, 9.9.9.11" else "1.1.1.1, 1.0.0.1"
                CustomDnsStore.selectPrimary(ctx, if (ecsSeaDnsOn) "8.8.8.8" else "1.1.1.1")

                topBackupEndpoints = epList.map { it.first }
                activeHopIndex = 0
                val bestEpStr = topBackupEndpoints.firstOrNull()

                // FASA 2: Tala Konfigurasi & Split Game
                currentPhase = 2
                statusText = "Fasa 2/5: Menala ECS DNS, MTU 1280 & Split Tunneling..."
                val rawCfg = TurboMasterBridge.getWgConfig()
                val tunedCfg = tuneWgConfigSafe(rawCfg, chosenDnsLine, bestEpStr)
                if (tunedCfg != rawCfg && tunedCfg.isNotBlank()) {
                    TurboMasterBridge.onUpdateWgConfig(tunedCfg)
                }
                val installedGames = detectInstalledGames(ctx, TurboMasterBridge.getCandidateGamePackages())
                val mergedSplit = (TurboMasterBridge.getSplitPackages() + installedGames).toSet()
                if (zeroBufferbloatOn) {
                    TurboMasterBridge.onUpdateSplit(false, mergedSplit)
                } else if (mergedSplit.isNotEmpty()) {
                    TurboMasterBridge.onUpdateSplit(true, mergedSplit)
                }
                delay(180L)

                // FASA 3: RRC+DSCP & Dual-Path
                currentPhase = 3
                statusText = "Fasa 3/5: Mengaktifkan RRC+DSCP & Auto Dual-Path..."
                NetBoostProEngine.startRrcWarmer("", ctx)
                NetBoostProEngine.evaluateAutoDualPath(ctx)
                delay(180L)

                // FASA 4: Kunci Terowong WireGuard Tunggal (tiada pertukaran paksa ke DNS VPN)
                currentPhase = 4
                statusText = "Fasa 4/5: Menyambung terowong WireGuard VPS/WG..."
                if (TurboMasterBridge.isDnsActive()) {
                    TurboMasterBridge.onStopDnsVpn()
                    delay(250L)
                }
                val splitArg = if (zeroBufferbloatOn) emptySet() else mergedSplit
                TurboMasterBridge.onStartWireGuard(tunedCfg, splitArg)
                delay(280L)

                // FASA 5: Floating Ping HUD
                currentPhase = 5
                statusText = "Fasa 5/5: Mengesahkan telemetri & Floating HUD..."
                val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                if (canOverlay) {
                    TurboMasterBridge.onEnableOverlay()
                }
                delay(150L)

                val regTxt = if (pickedRegion != null && pickedRegionMs > 0) "${pickedRegion.name} (${pickedRegionMs}ms)" else "Auto"
                val modeTxt = if (zeroBufferbloatOn) "VPS/WG + Zero-Bufferbloat" else "VPS/WG Split Game"
                summaryLine = "$modeTxt • $regTxt • ${if (ecsSeaDnsOn) "ECS SEA DNS" else "1.1.1.1"}"
                statusText = "TURBO MASTER AKTIF! Internet & terowong game diselaraskan."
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
                Brush.horizontalGradient(listOf(Color(0xFF00E676), accent, Color(0xFFFF1E8A))),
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
                        .background(Color(0x3300E676))
                        .border(1.dp, Color(0xFF00E676), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Bolt, null, tint = Color(0xFF00E676), modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "1-KLIK TURBO MASTER PRO",
                        color = Color(0xFF00E676),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "ECS SEA DNS • Safe IPv4 WARP • Auto-Hop",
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
                    Text("AKTIF", color = Color(0xFF00E676), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        // 3 Pil Suis Pintar (1 Baris Kemas)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TurboFeaturePill("ECS SEA", ecsSeaDnsOn, Color(0xFF00E676), Modifier.weight(1f)) { ecsSeaDnsOn = !ecsSeaDnsOn }
            TurboFeaturePill("Auto-Hop", autoHopOn, Color(0xFFFFD600), Modifier.weight(1f)) { autoHopOn = !autoHopOn }
            TurboFeaturePill("Zero-Bloat", zeroBufferbloatOn, Color(0xFFFF1E8A), Modifier.weight(1f)) {
                zeroBufferbloatOn = !zeroBufferbloatOn
                statusText = if (zeroBufferbloatOn) {
                    "Zero-Bufferbloat ON: Semua trafik dikawal semasa bermain."
                } else {
                    "Zero-Bufferbloat OFF: Mod Split Tunneling (Game sahaja)."
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { launchTurboMaster() },
                enabled = !running,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF00E676),
                    contentColor = Color(0xFF060814)
                ),
                shape = RoundedCornerShape(50)
            ) {
                Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (running) "Menyelaras Fasa $currentPhase/5..." else "Aktifkan Turbo Master (1-Klik)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }

            if (anyActive && !running) {
                Button(
                    onClick = {
                        TurboMasterBridge.onStopAllVpn()
                        currentPhase = 0
                        summaryLine = ""
                        statusText = "Semua terowong dihentikan dengan bersih."
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFF1E8A),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(Icons.Default.Stop, null, modifier = Modifier.size(16.dp))
                }
            }
        }

        if (running || currentPhase > 0) {
            LinearProgressIndicator(
                progress = { (currentPhase / 5f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = Color(0xFF00E676),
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

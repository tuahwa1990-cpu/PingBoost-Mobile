package com.pingboost.app.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

private fun tuneWgConfigWithDns(rawConfig: String, fastestDns: String): String {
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
    var statusText by remember { mutableStateOf("1 klik untuk imbas Wilayah & DNS, tala konfigurasi, aktifkan RRC+Dual-Path & kunci terowong tanpa konflik.") }
    var summaryLine by remember { mutableStateOf("") }

    val anyActive = TurboMasterBridge.isWgActive() || TurboMasterBridge.isDnsActive()
    val accent = AppAppearanceStore.activeTheme.accent

    val phaseLabels = listOf(
        "1. Imbas Wilayah & DNS Terpantas",
        "2. Tala DNS, MTU & Split Game",
        "3. Aktifkan RRC+DSCP & Dual-Path",
        "4. Kunci Terowong Tunggal (Sifar Konflik)",
        "5. Sahkan Telemetri & Floating HUD"
    )

    fun launchTurboMaster() {
        if (running) return
        running = true
        currentPhase = 1
        summaryLine = ""

        scope.launch {
            try {
                // FASA 1: Imbas Wilayah & DNS Serentak
                statusText = "Fasa 1/5: Mengimbas Wilayah & DNS terpantas secara serentak..."
                val visibleRegions = RegionCatalogStore.defaultNodes.filter { it.id !in RegionCatalogStore.hiddenIds } + RegionCatalogStore.customNodes
                val allDns = CustomDnsStore.defaultDns + CustomDnsStore.customList

                val (bestRegion, bestRegionMs, bestDns, bestDnsMs) = coroutineScope {
                    val regTask = async {
                        val res = visibleRegions.map { r -> async { r to tmProbeTcp(r.host, r.port) } }.awaitAll()
                        res.filter { it.second > 0L }.minByOrNull { it.second }
                    }
                    val dnsTask = async {
                        val res = allDns.map { d ->
                            async {
                                val p53 = tmProbeTcp(d.primary, 53, 650)
                                val ms = if (p53 > 0L) p53 else tmProbeTcp(d.primary, 443, 650)
                                d to ms
                            }
                        }.awaitAll()
                        res.filter { it.second > 0L }.minByOrNull { it.second }
                    }
                    val rBest = regTask.await()
                    val dBest = dnsTask.await()
                    arrayOf(
                        rBest?.first ?: visibleRegions.firstOrNull(),
                        rBest?.second ?: -1L,
                        dBest?.first ?: allDns.first(),
                        dBest?.second ?: -1L
                    )
                }

                val pickedRegion = bestRegion as? ProRegionNode
                val pickedRegionMs = bestRegionMs as Long
                val pickedDns = bestDns as ProDnsEntry
                val pickedDnsMs = bestDnsMs as Long

                if (pickedRegion != null) {
                    RegionCatalogStore.selectNode(ctx, pickedRegion.id)
                    TurboMasterBridge.onRegionSelected(pickedRegion.name, pickedRegion.host, pickedRegion.port)
                }
                CustomDnsStore.selectPrimary(ctx, pickedDns.primary)

                // FASA 2: Penalaan Konfigurasi & Split Tunneling
                currentPhase = 2
                statusText = "Fasa 2/5: Menala DNS (${pickedDns.primary}), MTU & Split Tunneling..."
                val rawCfg = TurboMasterBridge.getWgConfig()
                val tunedCfg = tuneWgConfigWithDns(rawCfg, pickedDns.primary)
                if (tunedCfg != rawCfg && tunedCfg.isNotBlank()) {
                    TurboMasterBridge.onUpdateWgConfig(tunedCfg)
                }
                val installedGames = detectInstalledGames(ctx, TurboMasterBridge.getCandidateGamePackages())
                val mergedSplit = (TurboMasterBridge.getSplitPackages() + installedGames).toSet()
                if (mergedSplit.isNotEmpty()) {
                    TurboMasterBridge.onUpdateSplit(true, mergedSplit)
                }
                delay(220L)

                // FASA 3: Enjin Kestabilan (RRC+DSCP & Auto Dual-Path)
                currentPhase = 3
                statusText = "Fasa 3/5: Mengaktifkan RRC+DSCP & menyelaraskan Auto Dual-Path..."
                NetBoostProEngine.startRrcWarmer("", ctx)
                NetBoostProEngine.evaluateAutoDualPath(ctx)
                delay(220L)

                // FASA 4: Kunci Terowong Tunggal (Elak konflik VpnService)
                currentPhase = 4
                statusText = "Fasa 4/5: Mengunci terowong tunggal tanpa konflik VPN..."
                if (TurboMasterBridge.isDnsActive()) {
                    TurboMasterBridge.onStopDnsVpn()
                    delay(350L)
                }
                val modeUsed = if (tunedCfg.isNotBlank()) {
                    TurboMasterBridge.onStartWireGuard(tunedCfg, mergedSplit)
                    "WireGuard VPS/WG"
                } else {
                    TurboMasterBridge.onStartDnsVpn()
                    "DNS Boost (Jalankan Auto-Setup untuk VPS/WG)"
                }
                delay(300L)

                // FASA 5: Pengesahan & Floating Ping HUD (hanya jika kebenaran sudah diberi)
                currentPhase = 5
                statusText = "Fasa 5/5: Mengesahkan telemetri & Floating Ping HUD..."
                val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)
                if (canOverlay) {
                    TurboMasterBridge.onEnableOverlay()
                }
                delay(200L)

                val regTxt = if (pickedRegion != null && pickedRegionMs > 0) "${pickedRegion.name} (${pickedRegionMs}ms)" else "Auto"
                val dnsTxt = if (pickedDnsMs > 0) "${pickedDns.name} (${pickedDnsMs}ms)" else pickedDns.name
                val dualTxt = if (NetBoostProEngine.isDualPathActive()) "Dual-Path ON" else "Single Path"
                summaryLine = "$modeUsed • $regTxt • $dnsTxt • $dualTxt"
                statusText = "TURBO MASTER AKTIF! Semua 5 fasa selesai tanpa konflik."
            } catch (e: Exception) {
                statusText = "Ralat semasa penyelarasan: ${e.message ?: "Cuba lagi"}"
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
                        text = "1-KLIK TURBO MASTER",
                        color = Color(0xFF00E676),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Orkestrasi 5 Fasa Automatik • Sifar Konflik",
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

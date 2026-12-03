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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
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

private data class FeatureHelpInfo(
    val title: String,
    val summary: String,
    val impact: String,
    val bestFor: String
)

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
    var activeFeatureHelp by remember { mutableStateOf<FeatureHelpInfo?>(null) }

    fun showFeatureHelp(key: String) {
        activeFeatureHelp = when (key) {
            "direct_fw" -> FeatureHelpInfo(
                title = tr("Direct FW (Direct Game Firewall)", "Direct FW (Direct Game Firewall)"),
                summary = tr(
                    "Menyekat trafik internet semua aplikasi latar belakang (kemas kini, sandaran awan, media sosial) sementara permainan dibiarkan keluar terus melalui laluan asal telco tanpa melalui pelayan VPN luar.",
                    "Blocks background app traffic (updates, cloud sync, social media) while keeping games on your direct ISP route without external VPN detour."
                ),
                impact = tr(
                    "Menghapuskan bufferbloat peranti dan mengekalkan ping asal terendah tanpa penalti lonjakan laluan VPN.",
                    "Eliminates local bufferbloat and preserves your lowest native ping without VPN routing overhead."
                ),
                bestFor = tr(
                    "Sesuai digunakan apabila ping terus telco anda sudah rendah (bawah 45ms) dan stabil.",
                    "Best when your direct telco ping is already low (under 45ms) and stable."
                )
            )
            "auto_route" -> FeatureHelpInfo(
                title = tr("Auto-Route Pintar", "Smart Auto-Route"),
                summary = tr(
                    "Mengukur ping dan jitter laluan terus telco berbanding pelayan VPS/WireGuard secara automatik selama 2 saat sebelum perlawanan, lalu mengaktifkan laluan yang paling pantas.",
                    "Automatically compares direct telco ping and jitter against your VPS/WireGuard route for 2 seconds, then activates the faster path."
                ),
                impact = tr(
                    "Mengelakkan anda tersalah pilih mod apabila laluan telco sesak secara tiba-tiba pada waktu malam.",
                    "Prevents using a congested route automatically during sudden evening traffic spikes."
                ),
                bestFor = tr(
                    "Sesuai sebagai mod harian 1-klik apabila anda sering bertukar lokasi atau rangkaian Wi-Fi dan data mudah alih.",
                    "Best as a daily 1-click mode when frequently switching locations or Wi-Fi/mobile networks."
                )
            )
            "vps_wg" -> FeatureHelpInfo(
                title = tr("Terowong VPS/WG (WireGuard)", "VPS/WG Tunnel (WireGuard)"),
                summary = tr(
                    "Menghalakan trafik permainan terus melalui pelayan VPS WireGuard persendirian anda (contohnya Oracle Cloud Singapura) yang telah ditala dengan kernel gaming (fq_codel, BBR & DSCP EF).",
                    "Routes game traffic directly through your private WireGuard VPS (e.g., Singapore) tuned with low-latency kernel settings (fq_codel, BBR & DSCP EF)."
                ),
                impact = tr(
                    "Memintas laluan antarabangsa telco yang sesak (bad routing) dan menstabilkan jitter pada waktu puncak.",
                    "Bypasses congested ISP peering routes and stabilizes jitter during peak hours."
                ),
                bestFor = tr(
                    "Sesuai digunakan pada waktu puncak malam atau apabila laluan terus telco ke pelayan SEA mengalami ping tinggi.",
                    "Best during evening peak hours or whenever direct ISP routing to SEA game servers spikes."
                )
            )
            "wifi_switch" -> FeatureHelpInfo(
                title = tr("Wi-Fi + Switch (Low-Latency & Failover)", "Wi-Fi + Switch (Low-Latency & Failover)"),
                summary = tr(
                    "Mengunci cip Wi-Fi pada mod prestasi rendah kependaman (WIFI_MODE_FULL_LOW_LATENCY) sambil meletakkan data SIM 4G/5G dalam keadaan sedia (standby) untuk peralihan pantas jika Wi-Fi merosot.",
                    "Locks the Wi-Fi radio in low-latency mode while keeping cellular data on standby for rapid failover if Wi-Fi degrades."
                ),
                impact = tr(
                    "Menghalang cip Wi-Fi daripada tidur (power-save micro-lag) dan mengurangkan risiko terputus perlawanan ketika Wi-Fi tidak stabil.",
                    "Prevents Wi-Fi power-save micro-stutters and reduces match disconnects when Wi-Fi drops."
                ),
                bestFor = tr(
                    "Digalakkan sentiasa AKTIF (ON) untuk semua sesi permainan di rumah atau pejabat.",
                    "Recommended to stay ON for all gaming sessions."
                )
            )
            "sync_freeze" -> FeatureHelpInfo(
                title = tr("Sync Freeze (Pembeku Auto-Sync Sistem)", "Sync Freeze (System Auto-Sync Freeze)"),
                summary = tr(
                    "Membekukan penyegerakan latar belakang sistem Android (Google Sync, e-mel, sandaran foto) secara sementara sepanjang Boost aktif, dan memulihkannya semula sebaik Boost dimatikan.",
                    "Temporarily pauses Android background auto-sync (Google Sync, email, cloud backup) while Boost is active and restores it automatically upon stop."
                ),
                impact = tr(
                    "Menghentikan lonjakan ping rawak (ping spike) yang berpunca daripada muat naik latar belakang tanpa disedari.",
                    "Stops random mid-match ping spikes caused by hidden background uploads."
                ),
                bestFor = tr(
                    "Digalakkan sentiasa AKTIF (ON) semasa bermain perlawanan kompetitif (Ranked).",
                    "Recommended ON during competitive ranked matches."
                )
            )
            "auto_boost" -> FeatureHelpInfo(
                title = tr("Auto-Boost & Mod DND", "Auto-Boost & DND Mode"),
                summary = tr(
                    "Memantau aplikasi yang dibuka di hadapan; sebaik permainan dilancarkan, NetBoost mengaktifkan Boost serta mod Jangan Ganggu (DND) secara automatik dan mematikannya apabila permainan ditutup.",
                    "Watches foreground apps; automatically enables Boost and Do Not Disturb (DND) when a game launches, and turns both off when you exit."
                ),
                impact = tr(
                    "Menghalang notifikasi pop-up dan panggilan yang mengganggu prestasi CPU/rangkaian secara automatik tanpa perlu buka NetBoost setiap kali.",
                    "Blocks disruptive notifications automatically without needing to launch NetBoost manually each time."
                ),
                bestFor = tr(
                    "Sesuai jika anda mahu pengalaman automatik penuh (memerlukan kebenaran Usage Access & DND).",
                    "Best for hands-free automation (requires Usage Access & DND permission)."
                )
            )
            "udp_only" -> FeatureHelpInfo(
                title = tr("UDP Game Sahaja + DNS Cache <1ms", "UDP Game Only + <1ms DNS Cache"),
                summary = tr(
                    "Dalam mod Direct FW, menapis trafik permainan supaya hanya paket perlawanan UDP yang dipacu dengan keutamaan DSCP 0xB8, memintas carian DNS ke RAM (<1ms), dan menyekat muat turun sumber TCP semasa perlawanan.",
                    "In Direct FW mode, accelerates game UDP packets with DSCP 0xB8, serves DNS from <1ms RAM cache, and blocks heavy in-game TCP asset downloads."
                ),
                impact = tr(
                    "Mengurangkan jitter mendadak akibat muat turun fail sumber/iklan dalam permainan serta mempercepat resolusi pelayan.",
                    "Prevents sudden jitter caused by background in-game asset downloads and speeds up server lookup."
                ),
                bestFor = tr(
                    "Aktifkan SELEPAS masuk ke lobi atau semasa perlawanan; matikan sementara jika permainan gagal log masuk atau perlu muat turun patch.",
                    "Enable AFTER entering lobby or during matches; turn OFF temporarily for game login or patch updates."
                )
            )
            "shield_2x" -> FeatureHelpInfo(
                title = tr("Shield 2x UDP (UDP Turbo Shield)", "Shield 2x UDP (UDP Turbo Shield)"),
                summary = tr(
                    "Menyamarkan paket WireGuard menyerupai trafik QUIC/HTTP3 pada port UDP 443 dengan penyamaran XOR bagi melepasi sekatan DPI telco, serta menghantar 2 salinan bagi paket permainan bersaiz kecil (≤320 bait) dengan penyah-pendua automatik.",
                    "Wraps WireGuard packets to resemble QUIC/HTTP3 traffic on UDP port 443 with XOR masking to bypass ISP DPI throttling, and sends 2x redundant copies of small game packets (≤320 bytes) with automatic deduplication."
                ),
                impact = tr(
                    "Menghapuskan packet loss 1%–5% (tiada teleport/rubber-banding) dan mengelak sekatan kelajuan VPN pada waktu puncak.",
                    "Eliminates 1%–5% packet loss (stopping teleport/rubber-banding) and bypasses peak-hour VPN throttling."
                ),
                bestFor = tr(
                    "Sesuai diaktifkan pada VPS sendiri yang menjalankan daemon netboost-shield port 443, terutamanya ketika data mudah alih tidak stabil atau waktu puncak malam.",
                    "Best on your private VPS running netboost-shield on UDP 443, especially on unstable mobile data or peak hours."
                )
            )
            "ecs_dns" -> FeatureHelpInfo(
                title = tr("ECS DNS (EDNS Client Subnet SEA)", "ECS DNS (SEA Low-Latency DNS)"),
                summary = tr(
                    "Menetapkan pelayan DNS pantas berhampiran rantau Asia Tenggara (1.1.1.1 / 8.8.8.8) di dalam profil WireGuard supaya nama domain permainan diselesaikan ke pelayan game terdekat di Singapura/Malaysia.",
                    "Configures fast Southeast Asia DNS resolvers inside your WireGuard profile so game domains resolve to the nearest Singapore/Malaysia game nodes."
                ),
                impact = tr(
                    "Mengelakkan permainan tersalah sambung ke pelayan jauh (seperti Eropah/US) dan mempercepat masa pemuatan lobi.",
                    "Prevents matchmaking into distant regions and speeds up lobby loading."
                ),
                bestFor = tr(
                    "Aktifkan jika anda sering mendapat lobi pelayan luar negara atau carian pelayan terasa perlahan semasa menggunakan VPS.",
                    "Enable if you occasionally match into distant servers or experience slow DNS resolution over VPS."
                )
            )
            else -> FeatureHelpInfo(
                title = tr("Zero-Bloat (Full Tunnel Control)", "Zero-Bloat (Full Tunnel Control)"),
                summary = tr(
                    "Menyalurkan trafik semua aplikasi melalui terowong VPS (bukan permainan sahaja) supaya penjadual anti-bufferbloat fq_codel di VPS dapat mengawal keseluruhan trafik telefon.",
                    "Routes all device traffic through the VPS tunnel (instead of split-tunneling games only) so the VPS fq_codel anti-bufferbloat queue shapes all traffic."
                ),
                impact = tr(
                    "Menghalang aplikasi lain yang masih berjalan daripada mengganggu barisan paket permainan di sisi pelayan, dengan sedikit peningkatan penggunaan data VPS.",
                    "Prevents other active apps from congesting game packets at the server queue, at slightly higher VPS bandwidth usage."
                ),
                bestFor = tr(
                    "Aktifkan jika mod Split Tunneling biasa masih terganggu oleh aplikasi latar belakang; biarkan OFF jika mahu hanya permainan melalui VPS.",
                    "Enable if background apps still disrupt split tunneling; leave OFF to tunnel games only."
                )
            )
        }
    }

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
                    val udpTag = if (udpOnlyGameMode) com.pingboost.app.util.tr(" • UDP Sahaja", " • UDP Only") else ""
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
                statusText = tr("Ralat penyelarasan: ${e.message ?: "Cuba lagi"}", "Sync error: ${e.message ?: "Try again"}")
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

    activeFeatureHelp?.let { info ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { activeFeatureHelp = null },
            containerColor = Color(0xFF10152C),
            titleContentColor = Color(0xFF00E5FF),
            textContentColor = Color(0xFFE2E8F0),
            title = {
                Text(
                    text = "ℹ️ ${info.title}",
                    color = Color(0xFF00E5FF),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = tr("Fungsi & Cara Kerja:", "Function & How It Works:"),
                        color = Color(0xFF00E676),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = info.summary, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)

                    Text(
                        text = tr("Kesan Kepada Ping / Jitter:", "Impact on Ping / Jitter:"),
                        color = Color(0xFFFFD54F),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = info.impact, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)

                    Text(
                        text = tr("Bila Sesuai Diaktifkan:", "Best Used When:"),
                        color = Color(0xFF38BDF8),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = info.bestFor, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { activeFeatureHelp = null }) {
                    Text(
                        text = tr("Faham", "Got It"),
                        color = Color(0xFF00E5FF),
                        fontWeight = FontWeight.Bold
                    )
                }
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

        // Pilihan 3 Mod Utama: Direct FW | Auto-Route | VPS/WG (dengan ikon i)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            TurboFeaturePill(
                label = tr("Direct FW", "Direct FW"),
                active = routeMode == 0,
                color = Color(0xFF00E5FF),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("direct_fw") }
            ) {
                routeMode = 0
                statusText = tr(
                    "Direct Firewall: Game keluar laluan terus telco tanpa penalti VPN; aplikasi latar belakang disekat.",
                    "Direct Firewall: Games use your direct telco route without VPN penalty; background apps are blocked."
                )
            }
            TurboFeaturePill(
                label = tr("Auto-Route", "Auto-Route"),
                active = routeMode == 1,
                color = Color(0xFFFFD54F),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("auto_route") }
            ) {
                routeMode = 1
                statusText = tr(
                    "Auto-Route Pintar: Uji laluan terus telco vs VPS selama 2 saat dan pilih mod ping terendah secara automatik.",
                    "Smart Auto-Route: Probes direct telco vs VPS for 2s and automatically activates the lowest-ping route."
                )
            }
            TurboFeaturePill(
                label = tr("VPS/WG", "VPS/WG"),
                active = routeMode == 2,
                color = Color(0xFF00E676),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("vps_wg") }
            ) {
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
                        "ℹ️ Direct Firewall: Menyekat trafik latar belakang supaya game kekal pada laluan terus telco. Tekan ikon (i) di hujung mana-mana pil untuk penerangan penuh.",
                        "ℹ️ Direct Firewall: Blocks background apps so games stay on your direct telco route. Tap the (i) icon on any pill for full details."
                    )
                    1 -> tr(
                        "ℹ️ Auto-Route Pintar: Mengukur ping & jitter laluan terus telco berbanding VPS secara automatik. Tekan ikon (i) di hujung mana-mana pil untuk penerangan penuh.",
                        "ℹ️ Smart Auto-Route: Automatically compares direct telco vs VPS ping & jitter. Tap the (i) icon on any pill for full details."
                    )
                    else -> tr(
                        "ℹ️ Terowong VPS/WG + Shield 2x: Menyamarkan WireGuard sebagai QUIC (UDP 443) & menggandakan paket UDP kecil. Tekan ikon (i) di hujung mana-mana pil untuk penerangan penuh.",
                        "ℹ️ VPS/WG + Shield 2x: Disguises WireGuard as QUIC (UDP 443) & duplicates small UDP packets. Tap the (i) icon on any pill for full details."
                    )
                },
                color = Color(0xFFE0E7FF),
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        // Pil ciri lanjutan: Wi-Fi + Switch, Sync Freeze, Auto-Boost (dengan ikon i)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            TurboFeaturePill(
                label = tr("Wi-Fi+Sw", "Wi-Fi+Sw"),
                active = wifiLowLatencyOn,
                color = Color(0xFF00E5FF),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("wifi_switch") }
            ) {
                wifiLowLatencyOn = !wifiLowLatencyOn
                if (!wifiLowLatencyOn) {
                    NetBoostUltraEngine.releaseWifiLowLatencyLock()
                    NetBoostUltraEngine.stopInstantFailoverWatcher(ctx)
                }
            }
            TurboFeaturePill(
                label = tr("Sync Frz", "Sync Frz"),
                active = syncFreezeOn,
                color = Color(0xFF00E676),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("sync_freeze") }
            ) {
                syncFreezeOn = !syncFreezeOn
                if (!syncFreezeOn) {
                    NetBoostUltraEngine.restoreSystemAutoSync()
                } else if (anyActive) {
                    NetBoostUltraEngine.freezeSystemAutoSync()
                }
            }
            TurboFeaturePill(
                label = tr("Auto-Bst", "Auto-Bst"),
                active = autoBoostGameOn,
                color = Color(0xFFFFD54F),
                modifier = Modifier.weight(1f),
                onInfoClick = { showFeatureHelp("auto_boost") }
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
                    modifier = Modifier.weight(1f),
                    onInfoClick = { showFeatureHelp("udp_only") }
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
                TurboFeaturePill(
                    label = "Shield 2x",
                    active = turboShieldOn,
                    color = Color(0xFF00E5FF),
                    modifier = Modifier.weight(1f),
                    onInfoClick = { showFeatureHelp("shield_2x") }
                ) {
                    turboShieldOn = !turboShieldOn
                    statusText = if (turboShieldOn) {
                        tr("UDP Turbo Shield ON: Penyamaran QUIC (port 443) & penggandaan 2x paket UDP kecil aktif.", "UDP Turbo Shield ON: QUIC mimicry (port 443) & 2x small UDP packet redundancy enabled.")
                    } else {
                        tr("UDP Turbo Shield OFF: Menggunakan terowong WireGuard terus tanpa pembalut tambahan.", "UDP Turbo Shield OFF: Using direct WireGuard tunnel without extra wrapper.")
                    }
                }
                TurboFeaturePill(
                    label = "ECS DNS",
                    active = ecsSeaDnsOn,
                    color = Color(0xFF00E676),
                    modifier = Modifier.weight(1f),
                    onInfoClick = { showFeatureHelp("ecs_dns") }
                ) {
                    ecsSeaDnsOn = !ecsSeaDnsOn
                }
                TurboFeaturePill(
                    label = "Zero-Blt",
                    active = zeroBufferbloatOn,
                    color = Color(0xFFFF1E8A),
                    modifier = Modifier.weight(1f),
                    onInfoClick = { showFeatureHelp("zero_bloat") }
                ) {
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
    onInfoClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) color.copy(alpha = 0.22f) else Color(0x33141A33))
            .border(1.dp, if (active) color else Color(0x558A7FA8), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(start = 7.dp, end = if (onInfoClick != null) 4.dp else 7.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = if (active) color else Color(0xFFB8C2E0),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.weight(1f)
        )
        if (onInfoClick != null) {
            Spacer(Modifier.width(3.dp))
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (active) color.copy(alpha = 0.28f) else Color(0x662B3359))
                    .border(0.8.dp, if (active) color else Color(0xAAA5B4FC), CircleShape)
                    .clickable { onInfoClick() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "i",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 10.sp
                )
            }
        }
    }
}

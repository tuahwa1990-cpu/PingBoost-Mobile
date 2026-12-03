package com.pingboost.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.pingboost.app.model.*
import com.pingboost.app.network.PingAnalyzer
import com.pingboost.app.overlay.FloatingPingService
import com.pingboost.app.util.*
import com.pingboost.app.vpn.GameVpnService
import com.pingboost.app.vpn.SplitTunnelMode
import com.pingboost.app.vpn.WireGuardManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BgDark = Color(0x00000000)
private val CardDark = Color(0xB8141034)
private val CardBorder = Color(0xB8141034)
private val AccentRed = Color(0xFFFF1E8A)
private val AccentGreen = Color(0xFF00E676)
private val TextPrimary = Color(0xFFFF1E8A)
private val TextMuted = Color(0xFFD0C4F0)

class MainActivity : ComponentActivity() {
    private lateinit var wgManager: WireGuardManager
    private var pendingStartAction: (() -> Unit)? = null
    private val vpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) pendingStartAction?.invoke()
        pendingStartAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wgManager = WireGuardManager(this)
        setContent {
            com.pingboost.app.license.LicenseGateWrapper {
            NetBoostApp(
                onToggleDnsVpn = { enable, game, dns ->
                    if (enable) startDnsVpn(game, dns) else stopDnsVpn(); try { stopService(Intent(this, com.pingboost.app.net.DirectGameFirewallService::class.java)) } catch (_: Exception) {}
                },
                onToggleWireGuard = { enable, configText, splitPkgs ->
                    if (enable) run {
                        val prefs = getSharedPreferences("netboost_prefs", MODE_PRIVATE)
                        if (!prefs.contains("wg_use_exclude_mode")) {
                            prefs.edit().putBoolean("wg_use_exclude_mode", true).apply()
                        }
                        if (!prefs.contains("wg_bypass_chrome")) {
                            prefs.edit().putBoolean("wg_bypass_chrome", true).apply()
                        }
                        val useExclude = false
                        val bypassChrome = false
                        val mode = if (useExclude) SplitTunnelMode.EXCLUDE_SELECTED else SplitTunnelMode.INCLUDE_SELECTED
                        val pkgs = if (useExclude && bypassChrome) splitPkgs + setOf("com.android.chrome") else splitPkgs
                        startWireGuard(configText, pkgs, mode)
                    } else stopWireGuard()
                },
                onToggleOverlay = { enable, region ->
                    toggleFloatingOverlay(enable, region)
                },
                onToggleAutoReconnect = { enabled ->
                    wgManager.setAutoReconnectEnabled(enabled)
                }
            )
        
            }
        }
    }

    private fun runWithVpnPermission(action: () -> Unit) {
        val prep = VpnService.prepare(this)
        if (prep != null) { pendingStartAction = action; vpnLauncher.launch(prep) } else action()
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

    private fun startWireGuard(configText: String, splitPkgs: Set<String>, mode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED) {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startService(Intent(this, FloatingPingService::class.java).apply {
            action = FloatingPingService.ACTION_START
            putExtra(FloatingPingService.EXTRA_HOST, region.host)
            putExtra(FloatingPingService.EXTRA_PORT, region.port)
        })
    }
}

private suspend fun probeWireGuardEndpoint(
    configText: String,
    gamePkg: String,
    isWgActive: Boolean,
    splitEnabled: Boolean,
    splitPackages: Set<String>
): String {
    if (!isWgActive) {
        return "VPS Down — Game ($gamePkg) not routed through VPS"
    }
    if (splitEnabled && !splitPackages.contains(gamePkg)) {
        return "VPS Active — $gamePkg not selected (Split Games Only)"
    }
    val endpointLine = configText.lines().firstOrNull {
        it.trim().startsWith("Endpoint", ignoreCase = true)
    }
    val rawEndpoint = endpointLine?.substringAfter("=", "")?.trim().orEmpty()
    val hostPort = rawEndpoint.substringBefore(",").trim()
    val host = if (hostPort.startsWith("[")) {
        hostPort.substringAfter("[").substringBefore("]")
    } else {
        hostPort.substringBeforeLast(":", "")
    }
    val port = hostPort.substringAfterLast(":", "2408").toIntOrNull() ?: 2408
    if (host.isEmpty()) {
        return com.pingboost.app.util.tr("VPS Aktif — $gamePkg masuk terowong VPS", "VPS Active — $gamePkg routed via VPS")
    }
    val rttMs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val start = System.nanoTime()
            java.net.Socket().use { sock ->
                sock.soTimeout = 1500
                sock.connect(java.net.InetSocketAddress(host, port), 1500)
            }
            ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        }
    }
    val modeTag = if (splitEnabled) "Selected Games" else "Full Tunnel"
    return if (rttMs != null) {
        com.pingboost.app.util.tr("VPS Aktif — $gamePkg routed to VPS (${rttMs}ms · $modeTag)", "VPS Active — $gamePkg routed to VPS (${rttMs}ms · $modeTag)")
    } else {
        com.pingboost.app.util.tr("VPS Aktif — $gamePkg melalui terowong ($modeTag)", "VPS Active — $gamePkg routed via tunnel ($modeTag)")
    }
}


private fun isCellularActive(context: Context): Boolean {
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    } catch (_: Exception) {
        false
    }
}

@Composable
fun NetBoostApp(
    onToggleDnsVpn: (Boolean, GameItem, DnsOption) -> Unit,
    onToggleWireGuard: (Boolean, String, Set<String>) -> Unit,
    onToggleOverlay: (Boolean, ServerRegion) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit = {}
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("netboost_prefs", Context.MODE_PRIVATE) }

    var tab by remember { mutableIntStateOf(3) }
    var currentLang by remember { mutableStateOf(AppLang.fromCode(prefs.getString("app_lang", "ms"))) }
    currentAppLang = currentLang
    val s = remember(currentLang) { getStrings(currentLang) }

    var selectedGame by remember { mutableStateOf(AppCatalog.defaultGames.first()) }
    var gameRouteResult by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var selectedRegion by remember { mutableStateOf(AppCatalog.serverRegions.first()) }
    var selectedDns by remember { mutableStateOf(AppCatalog.dnsOptions.first()) }
    var wgConfig by remember { mutableStateOf(prefs.getString("wg_config", WireGuardManager.DEFAULT_TEMPLATE) ?: WireGuardManager.DEFAULT_TEMPLATE) }
    var splitEnabled by remember { mutableStateOf(prefs.getBoolean("wg_split_enabled", false)) }
    var autoReconnectEnabled by remember { mutableStateOf(prefs.getBoolean("wg_auto_reconnect", true)) }
    var customPackages by remember { mutableStateOf(prefs.getStringSet("wg_custom_pkgs", emptySet())?.toSet() ?: emptySet()) }
    var splitPackages by remember {
        mutableStateOf(prefs.getStringSet("wg_split_pkgs", setOf("com.mobile.legends")) ?: setOf("com.mobile.legends"))
    }

    val isDnsActive by GameVpnService.isRunning.collectAsState()
    val isWgActive by WireGuardManager.isWgActive.collectAsState()
    val isOverlayActive by FloatingPingService.isRunning.collectAsState()
    val wgError by WireGuardManager.wgError.collectAsState()
    val reconnectStatus by WireGuardManager.reconnectStatus.collectAsState()
    val isAnyVpnActive = isDnsActive || isWgActive

    val analyzer = remember { PingAnalyzer() }
    var ping by remember { mutableLongStateOf(0L) }
    var jitter by remember { mutableLongStateOf(0L) }
    var history by remember { mutableStateOf(listOf<Long>()) }

    LaunchedEffect(selectedRegion, isAnyVpnActive) {
        analyzer.reset()
        while (true) {
            val st = analyzer.measureServer(selectedRegion.host, selectedRegion.port)
            if (st.isReachable) { ping = st.pingMs; jitter = st.jitterMs; history = (history + st.pingMs).takeLast(20) }
            delay(2000L)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(containerColor = Color(0xEB100A26)) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.Home, null) }, label = { Text("Game", fontSize = 10.sp) }, colors = navColors())
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.Public, null) }, label = { Text(s.tabRegions, fontSize = 10.sp) }, colors = navColors())
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Icon(Icons.Default.VpnKey, null) }, label = { Text(com.pingboost.app.util.tr("Utama", "Home", "主页"), fontSize = 10.sp, maxLines = 1, softWrap = false) }, colors = navColors())
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.Speed, null) }, label = { Text(s.tabMonitor, fontSize = 10.sp) }, colors = navColors())
                NavigationBarItem(selected = tab == 4, onClick = { tab = 4 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text(s.tabSettings, fontSize = 10.sp) }, colors = navColors())
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> {
                    com.pingboost.app.ui.GameCatalogStore.init(androidx.compose.ui.platform.LocalContext.current)
                    val allGames0 = (AppCatalog.defaultGames + customPackages.mapIndexed { idx, pkg -> GameItem(id = "custom_${idx + 1}", name = pkg.substringAfterLast('.').ifBlank { pkg }, packageName = pkg, genre = "Custom App", recommendedRegion = "SG") }).distinctBy { it.packageName }.filter { it.packageName !in com.pingboost.app.ui.GameCatalogStore.hiddenPackages }
                    com.pingboost.app.ui.GameLauncherScreen(
                        games = allGames0,
                        isVpnActive = isAnyVpnActive,
                        isWgMode = isWgActive,
                        isOverlayActive = isOverlayActive,
                        ping = ping,
                        jitter = jitter,
                        onBoostAndLaunch = { g ->
                            selectedGame = g
                            if (g.packageName !in splitPackages) {
                                val nextSplit = splitPackages + g.packageName
                                splitPackages = nextSplit
                                prefs.edit().putStringSet("wg_split_pkgs", nextSplit).apply()
                            }
                            if (!isAnyVpnActive) {
                                onToggleDnsVpn(true, g, selectedDns)
                            }
                        },
                        onStop = {
                            onToggleDnsVpn(false, selectedGame, selectedDns)
                            onToggleWireGuard(false, wgConfig, emptySet())
                        },
                        onToggleOverlay = { onToggleOverlay(it, selectedRegion) },
                        onAddCustomPkg = { rawPkg ->
                            val clean = rawPkg.trim()
                            if (clean.contains(".") && clean !in customPackages) {
                                val updated = customPackages + clean
                                customPackages = updated
                                prefs.edit().putStringSet("wg_custom_pkgs", updated.toSet()).apply()
                            }
                        }
                    )
                }
                1 -> com.pingboost.app.ui.RegionsProScreen(
                    isVpnActive = isAnyVpnActive,
                    livePing = ping,
                    liveJitter = jitter,
                    onSelectHostPort = { newName, newHost, newPort ->
                        selectedRegion = selectedRegion.copy(name = newName, host = newHost, port = newPort)
                    }
                )
                2 -> com.pingboost.app.ui.MonitorProScreen(
                    gameName = selectedGame.name,
                    regionName = selectedRegion.name,
                    regionHost = selectedRegion.host,
                    regionPort = selectedRegion.port,
                    isDnsActive = isDnsActive,
                    isWgActive = isWgActive,
                    isOverlayActive = isOverlayActive,
                    ping = ping,
                    jitter = jitter,
                    history = history,
                    onToggleDns = { onToggleDnsVpn(it, selectedGame, selectedDns) },
                    onToggleOverlay = { onToggleOverlay(it, selectedRegion) },
                    onPickDnsPrimary = { primaryIp ->
                        val matched = AppCatalog.dnsOptions.firstOrNull { it.toString().contains(primaryIp) }
                        if (matched != null) {
                            selectedDns = matched
                            if (isDnsActive) onToggleDnsVpn(true, selectedGame, matched)
                        }
                    }
                )
                3 -> {
                    com.pingboost.app.ui.TurboMasterBridge.getWgConfig = { wgConfig }
                    com.pingboost.app.ui.TurboMasterBridge.isWgActive = { isWgActive }
                    com.pingboost.app.ui.TurboMasterBridge.isDnsActive = { isDnsActive }
                    com.pingboost.app.ui.TurboMasterBridge.getSplitPackages = { splitPackages }
                    com.pingboost.app.ui.TurboMasterBridge.getCandidateGamePackages = {
                        (AppCatalog.defaultGames.map { it.packageName } + customPackages).distinct()
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onRegionSelected = { n, h, p ->
                        selectedRegion = selectedRegion.copy(name = n, host = h, port = p)
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onUpdateWgConfig = { newCfg ->
                        wgConfig = newCfg
                        prefs.edit().putString("wg_config", newCfg).apply()
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onUpdateSplit = { en, pkgs ->
                        splitEnabled = en
                        splitPackages = pkgs
                        prefs.edit().putBoolean("wg_split_enabled", en).putStringSet("wg_split_pkgs", pkgs).apply()
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onStopDnsVpn = {
                        onToggleDnsVpn(false, selectedGame, selectedDns)
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onStartDnsVpn = {
                        onToggleDnsVpn(true, selectedGame, selectedDns)
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onStartWireGuard = { cfg, pkgs ->
                        onToggleWireGuard(true, cfg, if (pkgs.isNotEmpty()) pkgs else splitPackages)
                    }
                    val rebindAppCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
                    com.pingboost.app.ui.TurboMasterBridge.onRebindWireGuard = {
                com.pingboost.app.vpn.WireGuardManager(rebindAppCtx).instantEndpointRebind()
            }
            com.pingboost.app.ui.TurboMasterBridge.onStopAllVpn = {
                        onToggleDnsVpn(false, selectedGame, selectedDns)
                        onToggleWireGuard(false, wgConfig, emptySet())
                    }
                    com.pingboost.app.ui.TurboMasterBridge.onEnableOverlay = {
                        if (!isOverlayActive) onToggleOverlay(true, selectedRegion)
                    }
                    WireGuardVpsScreen(
                    s = s, configText = wgConfig, isWgActive = isWgActive, errorMsg = wgError, reconnectStatus = reconnectStatus,
                    autoReconnectEnabled = autoReconnectEnabled,
                    onToggleAutoReconnect = { en ->
                        autoReconnectEnabled = en
                        prefs.edit().putBoolean("wg_auto_reconnect", en).apply()
                        onToggleAutoReconnect(en)
                    },
                    splitEnabled = splitEnabled, splitPackages = splitPackages, games = (AppCatalog.defaultGames + customPackages.mapIndexed { idx, pkg -> GameItem(id = "custom_${idx + 1}", name = pkg.substringAfterLast('.').ifBlank { pkg }, packageName = pkg, genre = "Custom App", recommendedRegion = "SG") }).distinctBy { it.packageName }.filter { it.packageName !in com.pingboost.app.ui.GameCatalogStore.hiddenPackages },
                    onConfigChange = { newText -> wgConfig = newText; prefs.edit().putString("wg_config", newText).apply() },
                    onToggleSplit = { en -> splitEnabled = en; prefs.edit().putBoolean("wg_split_enabled", en).apply() },
                    onAddCustomPkg = { rawPkg ->
                        val clean = rawPkg.trim()
                        if (clean.contains(".")) {
                            val updated = customPackages + clean
                            customPackages = updated
                            prefs.edit().putStringSet("wg_custom_pkgs", updated).apply()
                            if (!splitPackages.contains(clean)) {
                                val next = splitPackages + clean
                                prefs.edit().putStringSet("wg_split_pkgs", next).apply()
                            }
                        }
                    },
                    onTogglePkg = { pkg ->
                        val next = if (splitPackages.contains(pkg)) splitPackages - pkg else splitPackages + pkg
                        splitPackages = next
                        prefs.edit().putStringSet("wg_split_pkgs", next).apply()
                    },
                    onToggleWg = { en -> onToggleWireGuard(en, wgConfig, if (splitEnabled) splitPackages else emptySet()) },
                    gameRouteResult = gameRouteResult,
                    onTestGameRoute = {
                        scope.launch {
                            gameRouteResult = "Checking route for ${selectedGame.packageName}..."
                            gameRouteResult = probeWireGuardEndpoint(
                                configText = wgConfig,
                                gamePkg = selectedGame.packageName,
                                isWgActive = isWgActive,
                                splitEnabled = splitEnabled,
                                splitPackages = splitPackages
                            )
                        }
                    }
                )
                }
                4 -> SettingsScreen(s, currentLang) { newLang -> currentLang = newLang; prefs.edit().putString("app_lang", newLang.code).apply() }
            }
        }
    }
}

@Composable private fun navColors() = NavigationBarItemDefaults.colors(selectedIconColor = Color(0xFF00E5FF), selectedTextColor = Color(0xFF00E5FF), unselectedIconColor = Color(0xFFAFA2D4), unselectedTextColor = Color(0xFFAFA2D4), indicatorColor = Color(0x557C3AED))

@Composable
fun HomeScreen(s: UiStrings, games: List<GameItem>, selectedGame: GameItem, isVpnActive: Boolean, isWgMode: Boolean, ping: Long, onOptimize: (GameItem) -> Unit, onStop: () -> Unit) {
    val ctx = LocalContext.current
    val ram = remember(ctx) { getMemoryUsage(ctx) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row { Text("NET", color = TextPrimary, fontWeight = FontWeight.Black, fontSize = 22.sp); Text("BOOST", color = AccentRed, fontWeight = FontWeight.Black, fontSize = 22.sp) }
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (isVpnActive) Color(0xFF103320) else Color(0xFF2B181D)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    val label = when { isWgMode -> "VPS WG • ${ping}ms"; isVpnActive -> "DNS BOOST • ${ping}ms"; else -> s.standby }
                    Text(label, color = if (isVpnActive) AccentGreen else TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (isVpnActive) {
            item {
                Card(colors = CardDefaults.cardColors(Color(0xFF261016)), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, AccentRed, RoundedCornerShape(16.dp))) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(if (isWgMode) s.activeWg else s.activeDns, color = AccentGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(if (isWgMode) s.fullTunnel else selectedGame.name, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                        Button(onClick = onStop, colors = ButtonDefaults.buttonColors(AccentRed)) { Text(s.stop, color = Color.White) }
                    }
                }
            }
        }
        item { Text(s.myGames, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        items(games) { g ->
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(14.dp))) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2E141B)), contentAlignment = Alignment.Center) { Icon(Icons.Default.SportsEsports, null, tint = AccentRed) }
                        Spacer(Modifier.width(12.dp))
                        Column { Text(g.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp); Text("${g.recommendedRegion} • ${g.genre}", color = TextMuted, fontSize = 12.sp) }
                    }
                    Button(onClick = { onOptimize(g) }, colors = ButtonDefaults.buttonColors(AccentRed), shape = RoundedCornerShape(50)) { Text(s.optimize, color = Color.White, fontSize = 12.sp) }
                }
            }
        }
        item {
            Text(s.deviceMonitor, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard(s.ramMemory, ram, Icons.Default.Memory, Modifier.weight(1f))
                StatCard(s.livePing, if (ping > 0) "${ping} ms" else s.measuring, Icons.Default.Wifi, Modifier.weight(1f))
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
fun WireGuardVpsScreen(
    s: UiStrings, configText: String, isWgActive: Boolean, errorMsg: String?,
    splitEnabled: Boolean, splitPackages: Set<String>, games: List<GameItem>,
    onConfigChange: (String) -> Unit, onToggleSplit: (Boolean) -> Unit,
    onTogglePkg: (String) -> Unit,
    onAddCustomPkg: (String) -> Unit = {}, onToggleWg: (Boolean) -> Unit,
    gameRouteResult: String = "", onTestGameRoute: () -> Unit = {},
    reconnectStatus: String? = null,
    autoReconnectEnabled: Boolean = true,
    onToggleAutoReconnect: (Boolean) -> Unit = {}
) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text(s.vpsTitle, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(s.vpsDesc, color = TextMuted, fontSize = 13.sp)
        }
        item { com.pingboost.app.ui.CyberBoostHeroCard() }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, if (isWgActive) AccentGreen else CardBorder, RoundedCornerShape(16.dp))) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(s.wgStatus, color = TextMuted, fontSize = 12.sp)
                        Text(if (isWgActive) s.connected else s.disconnected, color = if (isWgActive) AccentGreen else TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        if (!reconnectStatus.isNullOrBlank()) {
                            Text(reconnectStatus, color = AccentGreen, fontSize = 12.sp)
                        }
                    }
                    Button(onClick = { onToggleWg(!isWgActive) }, colors = ButtonDefaults.buttonColors(if (isWgActive) Color(0xFF2E141B) else AccentRed)) {
                        Text(if (isWgActive) s.disconnect else s.connectVps, color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
                item { com.pingboost.app.ui.TurboMasterCard() }
                item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTestGameRoute, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B8D4), contentColor = Color(0xFFFFFFFF))
                    ) {
                        Text(tr("Uji Laluan Permainan", "Test Game Route"))
                    }
                    if (gameRouteResult.isNotEmpty()) {
                        Text(gameRouteResult, color = TextPrimary, fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            val appCtx = androidx.compose.ui.platform.LocalContext.current
            val prefs = appCtx.getSharedPreferences("netboost_tuning", android.content.Context.MODE_PRIVATE)
            var selectedMtu by remember { mutableStateOf(prefs.getString("mtu_mode", "Auto") ?: "Auto") }
            var selectedKa by remember { mutableStateOf(prefs.getString("ka_mode", "Auto") ?: "Auto") }
            val mtuKaSyncPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("netboost_tuning", android.content.Context.MODE_PRIVATE)
            androidx.compose.runtime.DisposableEffect(mtuKaSyncPrefs) {
                val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
                    selectedMtu = sp.getString("mtu_mode", "1280") ?: "1280"
                    selectedKa = sp.getString("ka_mode", "15") ?: "15"
                }
                mtuKaSyncPrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { mtuKaSyncPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    var mtuHelpKey by remember { mutableStateOf<String?>(null) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Profil MTU & Keepalive", "MTU & Keepalive Profile"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            com.pingboost.app.ui.InfoPillTag("MTU ⓘ", Color(0xFF00E5FF)) { mtuHelpKey = "mtu" }
                            com.pingboost.app.ui.InfoPillTag("KA ⓘ", Color(0xFF00E676)) { mtuHelpKey = "ka" }
                        }
                    }
                    Text("${com.pingboost.app.util.tr("Aktif", "Active", "已启用")}: MTU=$selectedMtu · KA=$selectedKa", color = TextMuted, fontSize = 12.sp)
                    mtuHelpKey?.let { com.pingboost.app.ui.ProGuideDialog(it) { mtuHelpKey = null } }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("Auto", "1280", "1320", "1380").forEach { m ->
                            Button(onClick = {
                                selectedMtu = m
                                prefs.edit().putString("mtu_mode", m).apply()
                            }) {
                                Text(text = if (m == "Auto") "MTU Auto" else m, fontSize = 10.sp, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Auto", "15", "25", "0").forEach { k ->
                            Button(onClick = {
                                selectedKa = k
                                prefs.edit().putString("ka_mode", k).apply()
                            }) {
                                Text(
                                    if (k == "Auto") "KA Auto" else if (k == "0") "KA Off" else "${k}s",
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            val proCtx = androidx.compose.ui.platform.LocalContext.current
            val proScope = rememberCoroutineScope()
            val proPrefs = proCtx.getSharedPreferences("netboost_tuning", android.content.Context.MODE_PRIVATE)
            var burstLoading by remember { mutableStateOf(false) }
            var burstSummary by remember { mutableStateOf("") }
            var detectedMtu by remember { mutableStateOf<Int?>(null) }
            var scanLoading by remember { mutableStateOf(false) }
            var scanSummary by remember { mutableStateOf("") }
            var rrcActive by remember { mutableStateOf(com.pingboost.app.net.NetBoostProEngine.isRrcWarmerActive()) }
            var dualActive by remember { mutableStateOf(com.pingboost.app.net.NetBoostProEngine.isDualPathActive()) }
            var dualStatus by remember { mutableStateOf(com.pingboost.app.net.NetBoostProEngine.getDualPathStatus()) }
            var autoSetupLoading by remember { mutableStateOf(false) }
            var autoSetupStatus by remember { mutableStateOf("") }
            var mtuKaLoading by remember { mutableStateOf(false) }
            var mtuKaStatus by remember { mutableStateOf("") }
            val applyProConfig: (String) -> Unit = { onConfigChange(it) }
            val saveOptimalMtuKa: (Int, Int) -> Unit = { mtuVal, kaVal ->
                proPrefs.edit()
                    .putString("mtu_mode", mtuVal.toString())
                    .putString("ka_mode", kaVal.toString())
                    .apply()
            }

            androidx.compose.runtime.DisposableEffect(Unit) {
                com.pingboost.app.net.NetBoostProEngine.ensureAutoDualPathWatcher(proCtx, configText)
                com.pingboost.app.net.NetBoostProEngine.setAutoDualPathUiListener { isActiveNow, stText ->
                    dualActive = isActiveNow
                    dualStatus = stText
                }
                onDispose {
                    com.pingboost.app.net.NetBoostProEngine.setAutoDualPathUiListener(null)
                }
            }

            androidx.compose.runtime.LaunchedEffect(configText) {
                com.pingboost.app.net.NetBoostProEngine.updateTrackedConfig(configText)
            }

            androidx.compose.runtime.LaunchedEffect(Unit) {
                // Pastikan lalai awal MTU=1280 dan KA=15 jika masih belum ditetapkan
                if (proPrefs.getString("mtu_mode", "Auto") == "Auto") {
                    saveOptimalMtuKa(1280, 15)
                }
                val alreadyDone = proPrefs.getBoolean("warp_auto_ready_v2", false)
                if (!alreadyDone && com.pingboost.app.net.WarpAutoProvisioner.needsAutoSetup(configText)) {
                    autoSetupLoading = true
                    autoSetupStatus = com.pingboost.app.util.tr("Menjana kunci WARP unik + Auto-MTU + Auto-KA + Dual-Path...", "Generating unique WARP key + Auto-MTU + Auto-KA + Dual-Path...")
                    val res = com.pingboost.app.net.WarpAutoProvisioner.provisionUniqueWarpConfig(proCtx)
                    if (res.success) {
                        saveOptimalMtuKa(res.optimalMtu, res.optimalKa)
                        applyProConfig(res.configText)
                        com.pingboost.app.net.NetBoostProEngine.updateTrackedConfig(res.configText)
                        com.pingboost.app.net.NetBoostProEngine.startRrcWarmer(res.configText, proCtx)
                        rrcActive = true
                        com.pingboost.app.net.NetBoostProEngine.evaluateAutoDualPath(proCtx)
                        proPrefs.edit().putBoolean("warp_auto_ready_v2", true).apply()
                        autoSetupStatus = res.message + com.pingboost.app.util.tr("\n(Konfigurasi .conf & profil dikemas kini automatik)", "\n(.conf configuration & profile updated automatically)")
                    } else {
                        autoSetupStatus = res.message
                    }
                    autoSetupLoading = false
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    var proHelpKey by remember { mutableStateOf<String?>(null) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("NetBoost Pro Engine (P99 · RRC · Dual-Path)", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        com.pingboost.app.ui.InfoCircleBtn(Color(0xFF00E5FF), 24.dp) { proHelpKey = "overview" }
                    }
                    Text(
                        com.pingboost.app.util.tr("DSCP EF (WMM AC_VO) + Anti-Modem Sleep + Wi-Fi/5G Kembar", "DSCP EF (WMM AC_VO) + Anti-Modem Sleep + Dual Wi-Fi/5G"),
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Button(
                        onClick = {
                            if (!autoSetupLoading) {
                                proScope.launch {
                                    autoSetupLoading = true
                                    autoSetupStatus = com.pingboost.app.util.tr("Auto-Setup Penuh: WARP Unik + Endpoint + MTU + KA + Dual-Path...", "Full Auto-Setup: Unique WARP + Endpoint + MTU + KA + Dual-Path...")
                                    val res = com.pingboost.app.net.WarpAutoProvisioner.provisionUniqueWarpConfig(proCtx)
                                    if (res.success) {
                                        saveOptimalMtuKa(res.optimalMtu, res.optimalKa)
                                        applyProConfig(res.configText)
                                        com.pingboost.app.net.NetBoostProEngine.updateTrackedConfig(res.configText)
                                        com.pingboost.app.net.NetBoostProEngine.startRrcWarmer(res.configText, proCtx)
                                        rrcActive = true
                                        com.pingboost.app.net.NetBoostProEngine.evaluateAutoDualPath(proCtx)
                                        proPrefs.edit().putBoolean("warp_auto_ready_v2", true).apply()
                                        autoSetupStatus = res.message + com.pingboost.app.util.tr("\n(Konfigurasi .conf & profil dikemas kini automatik)", "\n(.conf configuration & profile updated automatically)")
                                    } else {
                                        autoSetupStatus = res.message
                                    }
                                    autoSetupLoading = false
                                }
                            }
                        },
                        enabled = !autoSetupLoading,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(AccentGreen)
                    ) {
                        Text(
                            if (autoSetupLoading) com.pingboost.app.util.tr("Menyediakan Auto-Setup Penuh...", "Running Full Auto-Setup...") else com.pingboost.app.util.tr("Auto-Setup Penuh 1-Klik (WARP + MTU + KA)", "1-Click Full Auto-Setup (WARP + MTU + KA)"),
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    } }; com.pingboost.app.ui.InfoCircleBtn(Color(0xFF00E676), 30.dp) { proHelpKey = "auto_setup" } }
                    if (autoSetupStatus.isNotEmpty()) {
                        Text(
                            text = autoSetupStatus,
                            color = AccentGreen,
                            fontSize = 11.sp
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Button(
                        onClick = {
                            if (!mtuKaLoading) {
                                proScope.launch {
                                    mtuKaLoading = true
                                    mtuKaStatus = com.pingboost.app.util.tr("Menguji MTU (1280/1320/1380) & Keepalive terpantas...", "Testing fastest MTU (1280/1320/1380) & Keepalive...")
                                    val tuned = com.pingboost.app.net.NetBoostProEngine.autoTuneMtuAndKeepalive(proCtx, configText)
                                    saveOptimalMtuKa(tuned.optimalMtu, tuned.optimalKa)
                                    if (configText.isNotBlank()) {
                                        val updated = com.pingboost.app.net.NetBoostProEngine.applyMtuAndKaToConfig(
                                            configText,
                                            tuned.optimalMtu,
                                            tuned.optimalKa
                                        )
                                        applyProConfig(updated)
                                    }
                                    com.pingboost.app.net.NetBoostProEngine.evaluateAutoDualPath(proCtx)
                                    mtuKaStatus = tuned.toSummary()
                                    mtuKaLoading = false
                                }
                            }
                        },
                        enabled = !mtuKaLoading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (mtuKaLoading) com.pingboost.app.util.tr("Mengesan MTU & KA Terpantas...", "Detecting Fastest MTU & KA...") else com.pingboost.app.util.tr("Auto-MTU + KA Terpantas (1-Klik)", "Fastest Auto-MTU + KA (1-Click)"),
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    } }; com.pingboost.app.ui.InfoCircleBtn(Color(0xFFA855F7), 30.dp) { proHelpKey = "auto_mtu" } }
                    if (mtuKaStatus.isNotEmpty()) {
                        Text(
                            text = mtuKaStatus,
                            color = AccentGreen,
                            fontSize = 11.sp
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Button(
                        onClick = {
                            if (!burstLoading) {
                                proScope.launch {
                                    burstLoading = true
                                    burstSummary = com.pingboost.app.util.tr("Mengukur Burst-Train P99 & Path-MTU...", "Measuring Burst-Train P99 & Path-MTU...")
                                    val res = com.pingboost.app.net.NetBoostProEngine.runBurstTrainAndMtuProbe(proCtx, configText)
                                    burstSummary = res.toSummary()
                                    detectedMtu = res.optimalMtu
                                    proPrefs.edit().putString("mtu_mode", res.optimalMtu.toString()).apply()
                                    burstLoading = false
                                }
                            }
                        },
                        enabled = !burstLoading,
                        modifier = Modifier.fillMaxWidth()
                    ,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB300), contentColor = Color(0xFF060814))
                    ) {
                        Text(
                            if (burstLoading) "Menguji P99 & MTU..." else "Burst-Train P99 + Auto-MTU",
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    } }; com.pingboost.app.ui.InfoCircleBtn(Color(0xFFFFD54F), 30.dp) { proHelpKey = "burst_p99" } }
                    if (burstSummary.isNotEmpty()) {
                        Text(
                            text = burstSummary + if (detectedMtu != null) com.pingboost.app.util.tr("\n(MTU $detectedMtu disimpan automatik)", "\n(MTU $detectedMtu saved automatically)") else "",
                            color = AccentGreen,
                            fontSize = 11.sp
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Button(
                        onClick = {
                            if (!scanLoading) {
                                proScope.launch {
                                    scanLoading = true
                                    scanSummary = com.pingboost.app.util.tr("Mengimbas 18 Endpoint WARP terpantas...", "Scanning 18 fastest WARP Endpoints...")
                                    val best = com.pingboost.app.net.NetBoostProEngine.scanFastestWarpEndpoint()
                                    if (best != null) {
                                        val updated = com.pingboost.app.net.NetBoostProEngine.replaceEndpoint(configText, best.ip, best.port)
                                        applyProConfig(updated)
                                        scanSummary = best.toSummary() + com.pingboost.app.util.tr("\n(Konfigurasi .conf & profil dikemas kini automatik)", "\n(.conf configuration & profile updated automatically)")
                                    } else {
                                        scanSummary = com.pingboost.app.util.tr("Gagal mengimbas Endpoint WARP. Semak sambungan internet.", "Failed to scan WARP Endpoints. Check your internet connection.")
                                    }
                                    scanLoading = false
                                }
                            }
                        },
                        enabled = !scanLoading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (scanLoading) com.pingboost.app.util.tr("Mengimbas Endpoint WARP...", "Scanning WARP Endpoints...") else com.pingboost.app.util.tr("Auto-Scan Endpoint WARP Terpantas", "Auto-Scan Fastest WARP Endpoint"),
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    } }; com.pingboost.app.ui.InfoCircleBtn(Color(0xFF00E5FF), 30.dp) { proHelpKey = "warp_scan" } }
                    if (scanSummary.isNotEmpty()) {
                        Text(
                            text = scanSummary,
                            color = AccentGreen,
                            fontSize = 11.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = {
                                if (rrcActive) {
                                    com.pingboost.app.net.NetBoostProEngine.stopRrcWarmer()
                                    rrcActive = false
                                } else {
                                    com.pingboost.app.net.NetBoostProEngine.startRrcWarmer(configText, proCtx)
                                    rrcActive = true
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(if (rrcActive) AccentGreen else CardBorder)
                        ) {
                            Text(
                                text = if (rrcActive) "RRC+DSCP: ON" else "RRC+DSCP: OFF",
                                color = if (rrcActive) Color.Black else Color.White,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Button(
                            onClick = {
                                if (dualActive) {
                                    com.pingboost.app.net.NetBoostProEngine.stopDualPath(proCtx)
                                    dualActive = false
                                    dualStatus = com.pingboost.app.util.tr("Dual-Path: Tidak aktif", "Dual-Path: Inactive")
                                } else {
                                    com.pingboost.app.net.NetBoostProEngine.startDualPath(proCtx, configText) { st ->
                                        dualStatus = st
                                    }
                                    dualActive = true
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(if (dualActive) AccentGreen else CardBorder)
                        ) {
                            Text(
                                text = if (dualActive) "Dual-Path: ON" else "Dual-Path: OFF",
                                color = if (dualActive) Color.Black else Color.White,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Text(
                        text = dualStatus,
                        color = if (dualActive) AccentGreen else TextMuted,
                        fontSize = 11.sp
                    )
                
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        com.pingboost.app.ui.InfoPillTag(com.pingboost.app.util.tr("ⓘ Info RRC+DSCP", "ⓘ RRC+DSCP Info"), Color(0xFF00E5FF), Modifier.weight(1f)) { proHelpKey = "rrc_dscp" }
                        com.pingboost.app.ui.InfoPillTag(com.pingboost.app.util.tr("ⓘ Info Dual-Path", "ⓘ Dual-Path Info"), Color(0xFF00E676), Modifier.weight(1f)) { proHelpKey = "dual_path" }
                    }
                    proHelpKey?.let { com.pingboost.app.ui.ProGuideDialog(it) { proHelpKey = null } }
}
            }
        }

        if (!errorMsg.isNullOrBlank()) {
            item {
                Card(colors = CardDefaults.cardColors(Color(0xFF3B1219)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Error: $errorMsg", color = Color(0xFFFF8A80), fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.splitTitle, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(s.splitDesc, color = TextMuted, fontSize = 12.sp)
                        }
                        Switch(checked = splitEnabled, onCheckedChange = onToggleSplit, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentRed))
                    }
                    if (splitEnabled) {
                        val splitCtx = androidx.compose.ui.platform.LocalContext.current
                        androidx.compose.runtime.LaunchedEffect(Unit) {
                            com.pingboost.app.ui.GameCatalogStore.init(splitCtx)
                        }
                        var showAddSplitDialog by remember { mutableStateOf(false) }
                        val visibleSplitGames = games.filter { it.packageName !in com.pingboost.app.ui.GameCatalogStore.hiddenPackages }

                        HorizontalDivider(color = CardBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { showAddSplitDialog = true },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF00E676),
                                    contentColor = Color(0xFF060814)
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                androidx.compose.material3.Icon(
                                    imageVector = androidx.compose.material.icons.Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(tr("Tambah Game", "Add Game"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            if (com.pingboost.app.ui.GameCatalogStore.hiddenPackages.isNotEmpty()) {
                                androidx.compose.material3.OutlinedButton(
                                    onClick = { com.pingboost.app.ui.GameCatalogStore.restoreAll(splitCtx) },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(tr("Pulih", "Restore"), fontSize = 12.sp, color = TextPrimary)
                                }
                            }
                        }

                        visibleSplitGames.forEach { g ->
                            val checked = splitPackages.contains(g.packageName)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onTogglePkg(g.packageName) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { onTogglePkg(g.packageName) },
                                    colors = CheckboxDefaults.colors(checkedColor = AccentRed)
                                )
                                Text(
                                    text = g.name,
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        if (checked) onTogglePkg(g.packageName)
                                        com.pingboost.app.ui.GameCatalogStore.hideGame(splitCtx, g.packageName)
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    androidx.compose.material3.Icon(
                                        imageVector = androidx.compose.material.icons.Icons.Default.Delete,
                                        contentDescription = tr("Hapus", "Remove"),
                                        tint = Color(0xFFFF5252),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        if (showAddSplitDialog) {
                            com.pingboost.app.ui.AddInstalledGameDialog(
                                existingPackages = visibleSplitGames.map { it.packageName }.toSet(),
                                onDismiss = { showAddSplitDialog = false },
                                onSelectPackage = { pkg ->
                                    if (pkg in com.pingboost.app.ui.GameCatalogStore.hiddenPackages) {
                                        val remain = com.pingboost.app.ui.GameCatalogStore.hiddenPackages - pkg
                                        com.pingboost.app.ui.GameCatalogStore.restoreAll(splitCtx)
                                        remain.forEach { com.pingboost.app.ui.GameCatalogStore.hideGame(splitCtx, it) }
                                    }
                                    if (visibleSplitGames.any { it.packageName == pkg }) {
                                        if (!splitPackages.contains(pkg)) onTogglePkg(pkg)
                                    } else {
                                        onAddCustomPkg(pkg)
                                    }
                                    showAddSplitDialog = false
                                }
                            )
                        }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(tr("Sambung Semula Automatik", "Auto Reconnect"), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(tr("Sambung semula WireGuard VPS secara automatik jika terowong terputus", "Automatically reconnect WireGuard VPS if the tunnel drops unexpectedly"), color = TextMuted, fontSize = 12.sp)
                    }
                    Switch(
                        checked = autoReconnectEnabled,
                        onCheckedChange = onToggleAutoReconnect,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentRed)
                    )
                }
            }
        }
        item {
            Text(s.wgConfigLabel, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = configText, onValueChange = onConfigChange,
                modifier = Modifier.fillMaxWidth().height(240.dp),
                textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AccentRed, unfocusedBorderColor = CardBorder, focusedContainerColor = Color(0xFF120B0D), unfocusedContainerColor = Color(0xFF120B0D))
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun SettingsScreen(s: UiStrings, currentLang: AppLang, onSelectLang: (AppLang) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVer = remember(ctx) { AppUpdater.getCurrentVersion(ctx) }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Text(s.settingsTitle, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        item {
            Card(colors = CardDefaults.cardColors(Color(0xD8141036)), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.4.dp, Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFFA855F7), Color(0xFFFF1E8A))), RoundedCornerShape(16.dp))) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(s.updateTitle, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("${s.currentVersion}: v$currentVer", color = TextMuted, fontSize = 12.sp)
                        }
                        Icon(Icons.Default.SystemUpdate, null, tint = Color(0xFF00E5FF))
                    }
                    if (statusText != null) Text(statusText!!, color = if (updateInfo?.hasUpdate == true) AccentGreen else TextMuted, fontSize = 13.sp)
                    val notesToShow = if (updateInfo?.hasUpdate == true && !updateInfo?.releaseNotes.isNullOrBlank()) updateInfo!!.releaseNotes else AppUpdater.notesForVersion(AppUpdater.getCurrentVersion(ctx))
                    val displayVerTag = if (updateInfo?.hasUpdate == true && !updateInfo?.latestVersion.isNullOrBlank()) "v${updateInfo!!.latestVersion}" else "v$currentVer"
                    com.pingboost.app.ui.NeonChangelogBox(displayVerTag, notesToShow)
                    if (isDownloading) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                                color = Color(0xFF00E676),
                                trackColor = Color(0x3300E5FF)
                            )
                            Text("${s.downloading} $progress%", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    isChecking = true; statusText = s.checking
                                    val info = AppUpdater.checkLatestRelease(ctx)
                                    updateInfo = info
                                    statusText = when {
                                        info.error != null -> "${com.pingboost.app.util.tr("Ralat", "Error")}: ${info.error}"
                                        info.hasUpdate -> "${s.updateFound} v${info.latestVersion}"
                                        else -> s.upToDate
                                    }
                                    isChecking = false
                                }
                            },
                            enabled = !isChecking && !isDownloading,
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(50),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF00E5FF),
                                contentColor = Color(0xFF060814),
                                disabledContainerColor = Color(0x6600E5FF),
                                disabledContentColor = Color(0xFF060814)
                            )
                        ) {
                            Text(
                                text = if (isChecking) s.checking else s.checkUpdate,
                                color = Color(0xFF060814),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                maxLines = 2,
                                lineHeight = 14.sp
                            )
                        }
                        if (updateInfo?.hasUpdate == true && !isDownloading) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isDownloading = true; progress = 0
                                        val err = AppUpdater.downloadAndInstall(ctx, updateInfo!!.downloadUrl) { p -> progress = p }
                                        if (err != null) statusText = "${com.pingboost.app.util.tr("Ralat", "Error")}: $err"
                                        isDownloading = false
                                    }
                                },
                                modifier = Modifier.weight(1f).height(46.dp),
                                shape = RoundedCornerShape(50),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF00E676),
                                    contentColor = Color(0xFF060814)
                                )
                            ) {
                                Text(
                                    text = s.downloadInstall,
                                    color = Color(0xFF060814),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    maxLines = 2,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xD8141036), Color(0xD81E1242), Color(0xD80A1F38))
                        )
                    )
                    .border(
                        1.4.dp,
                        Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFFFD600))),
                        RoundedCornerShape(18.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = com.pingboost.app.util.tr("BAHASA APLIKASI", "APP LANGUAGE", "应用语言"),
                    color = Color(0xFF00E5FF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val langDots = listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFFFD600))
                    AppLang.values().forEachIndexed { idx, lang ->
                        val sel = lang == currentLang
                        val dot = langDots[idx % langDots.size]
                        val shortLabel = when (lang.code.lowercase()) {
                            "ms", "my" -> "Melayu"
                            "en" -> "English"
                            else -> "中文"
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) dot.copy(alpha = 0.22f) else Color(0x7709061B))
                                .border(
                                    width = if (sel) 1.4.dp else 0.8.dp,
                                    color = if (sel) dot else Color(0x558B5CF6),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { onSelectLang(lang) }
                                .padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(dot)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = shortLabel,
                                color = if (sel) Color.White else Color(0xFFCBBEE6),
                                fontSize = 11.sp,
                                fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
        item { com.pingboost.app.ui.SettingsAppearanceCard() }
        item { com.pingboost.app.ui.SettingsLicenseDeviceCard() }
        item { com.pingboost.app.ui.SettingsSystemBoostCard() }
        item { com.pingboost.app.ui.SettingsDataResetCard() }
        item { com.pingboost.app.ui.SettingsAboutCard() }
        item { Spacer(Modifier.height(20.dp)) }
}
}

@Composable
fun StatCard(title: String, value: String, icon: ImageVector, modifier: Modifier) {
    Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(14.dp), modifier = modifier.border(1.dp, CardBorder, RoundedCornerShape(14.dp))) {
        Column(Modifier.padding(14.dp)) {
            Icon(icon, null, tint = AccentGreen, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(8.dp)); Text(title, color = TextMuted, fontSize = 12.sp); Text(value, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

@Composable
fun RegionsScreen(s: UiStrings, regions: List<ServerRegion>, selected: ServerRegion, onSelect: (ServerRegion) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text(s.gameRegions, color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        items(regions) { r ->
            val isSel = r.id == selected.id
            Card(colors = CardDefaults.cardColors(if (isSel) Color(0xFF2B1218) else CardDark), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().border(if (isSel) 1.5.dp else 1.dp, if (isSel) AccentRed else CardBorder, RoundedCornerShape(14.dp)).clickable { onSelect(r) }) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column { Text(r.name, color = TextPrimary, fontWeight = FontWeight.Bold); Text("${r.continent} • ${r.host}", color = TextMuted, fontSize = 12.sp) }
                    RadioButton(selected = isSel, onClick = { onSelect(r) }, colors = RadioButtonDefaults.colors(selectedColor = AccentRed))
                }
            }
        }
    }
}

@Composable
fun OptimizationScreen(
    s: UiStrings, game: GameItem, region: ServerRegion, dns: DnsOption, dnsList: List<DnsOption>,
    active: Boolean, overlayActive: Boolean, ping: Long, jitter: Long, history: List<Long>,
    onDns: (DnsOption) -> Unit, onToggle: (Boolean) -> Unit, onToggleOverlay: (Boolean) -> Unit
) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Text(s.optTitle, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column { Text(game.name, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp); Text("Server: ${region.name}", color = TextMuted, fontSize = 12.sp) }
                        Switch(checked = active, onCheckedChange = onToggle, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentRed))
                    }
                    HorizontalDivider(color = CardBorder)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("DNS: ${dns.name} (${dns.primary})", color = TextPrimary, fontSize = 12.sp)
                        Text("MTU: 1400", color = TextMuted, fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.overlayTitle, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(s.overlayDesc, color = TextMuted, fontSize = 12.sp)
                    }
                    Switch(checked = overlayActive, onCheckedChange = onToggleOverlay, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentRed))
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().border(1.dp, CardBorder, RoundedCornerShape(16.dp))) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(s.liveLatency, color = TextPrimary, fontWeight = FontWeight.Bold)
                        Text(if (ping > 0) "${ping} ms" else "-- ms", color = AccentGreen, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(10.dp))
                    Canvas(Modifier.fillMaxWidth().height(100.dp).background(Color(0xFF120B0D), RoundedCornerShape(10.dp))) {
                        if (history.size < 2) return@Canvas
                        val maxV = (history.maxOrNull() ?: 100L).coerceAtLeast(50L).toFloat()
                        val step = size.width / (history.size - 1)
                        val p = Path()
                        history.forEachIndexed { i, v ->
                            val x = i * step
                            val y = size.height - ((v / maxV).coerceIn(0f, 1f) * (size.height - 20f)) - 10f
                            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                        }
                        drawPath(p, color = AccentGreen, style = Stroke(width = 4f, cap = StrokeCap.Round))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Ping: ${ping} MS", color = TextPrimary, fontSize = 13.sp)
                        Text("Jitter: ${jitter} MS", color = TextMuted, fontSize = 13.sp)
                    }
                }
            }
        }
        item { Text(s.customDns, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        items(dnsList) { opt ->
            val sel = opt.primary == dns.primary
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (sel) Color(0xFF2B1218) else CardDark).border(1.dp, if (sel) AccentRed else CardBorder, RoundedCornerShape(12.dp)).clickable { onDns(opt) }.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Column { Text(opt.name, color = TextPrimary, fontWeight = FontWeight.SemiBold); Text("${opt.primary} / ${opt.secondary}", color = TextMuted, fontSize = 12.sp) }
                if (sel) Icon(Icons.Default.CheckCircle, null, tint = AccentRed)
            }
        }
    }
}

private fun getMemoryUsage(context: Context): String = try {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val used = (mi.totalMem - mi.availMem) / 1073741824.0
    val total = mi.totalMem / 1073741824.0
    String.format("%.1f / %.1f GB", used, total)
} catch (_: Exception) { "N/A" }

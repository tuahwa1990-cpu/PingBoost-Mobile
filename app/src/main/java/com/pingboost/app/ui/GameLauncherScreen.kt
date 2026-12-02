package com.pingboost.app.ui

import com.pingboost.app.util.tr

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.model.GameItem
import com.pingboost.app.net.NetBoostProEngine
import kotlinx.coroutines.delay

object GameCatalogStore {
    private const val PREF_NAME = "netboost_game_catalog"
    private const val KEY_HIDDEN = "hidden_game_packages"
    private var initialized = false

    var hiddenPackages by mutableStateOf<Set<String>>(emptySet())
        private set

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        hiddenPackages = prefs.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()
    }

    fun hideGame(context: Context, packageName: String) {
        init(context)
        val updated = hiddenPackages + packageName
        hiddenPackages = updated
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_HIDDEN, updated)
            .apply()
    }

    fun restoreAll(context: Context) {
        init(context)
        hiddenPackages = emptySet()
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HIDDEN)
            .apply()
    }
}

private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? {
    return try {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap.asImageBitmap()
        }
        val w = drawable.intrinsicWidth.coerceIn(48, 128)
        val h = drawable.intrinsicHeight.coerceIn(48, 128)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean {
    return try {
        pm.getApplicationInfo(pkg, 0)
        true
    } catch (_: Exception) {
        false
    }
}

private fun readBatteryTempC(context: Context): Float {
    return try {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 340) ?: 340
        tenths / 10f
    } catch (_: Exception) {
        34.0f
    }
}

private fun readNetworkSummary(context: Context): String {
    if (NetBoostProEngine.isDualPathActive()) return "Wi-Fi + SIM Dual-Path"
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> tr("Wi-Fi Aktif", "Wi-Fi Active")
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> tr("Data SIM 4G/5G", "4G/5G SIM Data")
            else -> tr("Rangkaian Aktif", "Active Network")
        }
    } catch (_: Exception) {
        tr("Rangkaian Aktif", "Active Network")
    }
}

private fun readRamSummary(context: Context): String {
    return try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val usedGb = (mi.totalMem - mi.availMem) / (1024.0 * 1024.0 * 1024.0)
        val totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
        String.format(java.util.Locale.US, "%.1f / %.1f GB", usedGb, totalGb)
    } catch (_: Exception) {
        "—"
    }
}

@Composable
fun GameLauncherScreen(
    games: List<GameItem>,
    isVpnActive: Boolean,
    isWgMode: Boolean,
    isOverlayActive: Boolean,
    ping: Long,
    jitter: Long,
    onBoostAndLaunch: (GameItem) -> Unit,
    onStop: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onAddCustomPkg: (String) -> Unit
) {
    val ctx = LocalContext.current
    val pm = ctx.packageManager
    GameCatalogStore.init(ctx)

    var showAddDialog by remember { mutableStateOf(false) }
    var batteryTemp by remember { mutableStateOf(readBatteryTempC(ctx)) }
    var ramText by remember { mutableStateOf(readRamSummary(ctx)) }
    var netText by remember { mutableStateOf(readNetworkSummary(ctx)) }
    var launchFeedback by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            batteryTemp = readBatteryTempC(ctx)
            ramText = readRamSummary(ctx)
            netText = readNetworkSummary(ctx)
            delay(3000L)
        }
    }

    val visibleGames = remember(games, GameCatalogStore.hiddenPackages) {
        games
            .distinctBy { it.packageName }
            .filter { it.packageName !in GameCatalogStore.hiddenPackages }
            .sortedByDescending { isPackageInstalled(pm, it.packageName) }
    }

    val accentPalette = listOf(
        Color(0xFF00E5FF),
        Color(0xFF00E676),
        Color(0xFFFF1E8A),
        Color(0xFFFFD600),
        Color(0xFFA855F7)
    )

    val pingGrade = when {
        ping <= 0L -> tr("SEDIA", "READY")
        ping < 38L -> "S+"
        ping < 65L -> "S"
        ping < 95L -> "A"
        else -> "B"
    }
    val pingColor = when {
        ping <= 0L -> Color(0xFF00E5FF)
        ping < 40L -> Color(0xFF00E676)
        ping < 80L -> Color(0xFFFFD600)
        else -> Color(0xFFFF5252)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("NET", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp)
                        Text("BOOST", color = Color(0xFFFF1E8A), fontWeight = FontWeight.Black, fontSize = 22.sp)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (isVpnActive) Color(0x3300E676) else Color(0x3300E5FF))
                            .border(1.dp, if (isVpnActive) Color(0xFF00E676) else Color(0xFF00E5FF), RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        val statusTxt = when {
                            isWgMode && ping > 0 -> "VPS WG • ${ping}ms"
                            isVpnActive && ping > 0 -> "BOOST • ${ping}ms"
                            isVpnActive -> tr("BOOST AKTIF", "BOOST ACTIVE")
                            else -> tr("SEDIA", "READY")
                        }
                        Text(
                            text = statusTxt,
                            color = if (isVpnActive) Color(0xFF00E676) else Color(0xFF00E5FF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            // Kad Status Terowong + Kawalan Henti
            if (isVpnActive) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color(0xD80A2E26), Color(0xD8151B3E), Color(0xD80A2838))
                                )
                            )
                            .border(
                                1.5.dp,
                                Brush.horizontalGradient(listOf(Color(0xFF00E676), Color(0xFF00E5FF), Color(0xFFA855F7))),
                                RoundedCornerShape(18.dp)
                            )
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isWgMode) tr("WireGuard VPS Aktif", "WireGuard VPS Active") else tr("Enjin Boost Aktif", "Boost Engine Active"),
                                color = Color(0xFF00E676),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = tr("Penghalaan Permainan • Gred $pingGrade", "Game Routing • Grade $pingGrade"),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Button(
                            onClick = onStop,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF1E8A))
                        ) {
                            Text(tr("Henti", "Stop"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }

            // Gaming Readiness HUD (RAM, Live Ping/Jitter, Suhu Bateri, Rangkaian & Floating Ping)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xCC141034))
                        .border(
                            1.2.dp,
                            Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFFA855F7), Color(0xFFFF1E8A))),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "GAMING READINESS HUD",
                        color = Color(0xFF00E5FF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HudMetricTile(
                            title = "Live Ping",
                            value = if (ping > 0) "${ping}ms (J:${jitter}ms)" else tr("Mengukur...", "Measuring..."),
                            accent = pingColor,
                            modifier = Modifier.weight(1f)
                        )
                        val tempColor = when {
                            batteryTemp >= 42f -> Color(0xFFFF5252)
                            batteryTemp >= 38f -> Color(0xFFFFD600)
                            else -> Color(0xFF00E676)
                        }
                        val tempLabel = when {
                            batteryTemp >= 42f -> tr("Panas", "Hot")
                            batteryTemp >= 38f -> tr("Suam", "Warm")
                            else -> tr("Sejuk", "Cool")
                        }
                        HudMetricTile(
                            title = tr("Suhu Bateri", "Battery Temp"),
                            value = String.format(java.util.Locale.US, "%.1f°C · %s", batteryTemp, tempLabel),
                            accent = tempColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HudMetricTile(
                            title = tr("RAM Peranti", "Device RAM"),
                            value = ramText,
                            accent = Color(0xFFA855F7),
                            modifier = Modifier.weight(1f)
                        )
                        HudMetricTile(
                            title = tr("Rangkaian", "Network"),
                            value = netText,
                            accent = Color(0xFF00E5FF),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x66080518))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Floating Ping HUD", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(tr("Papar bacaan ping terapung semasa bermain", "Show floating ping overlay while gaming"), color = Color(0xFFCBBEE6), fontSize = 10.sp)
                        }
                        Switch(
                            checked = isOverlayActive,
                            onCheckedChange = onToggleOverlay,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = Color(0xFF00E676)
                            )
                        )
                    }
                }
            }

            // Tajuk Senarai Game + Butang Tambah & Pulih
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tr("Permainan Saya (${visibleGames.size})", "My Games (${visibleGames.size})"),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (GameCatalogStore.hiddenPackages.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0x33FFD600))
                                    .border(1.dp, Color(0xFFFFD600), RoundedCornerShape(50))
                                    .clickable { GameCatalogStore.restoreAll(ctx) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Refresh, null, tint = Color(0xFFFFD600), modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("Pulih", "Restore"), color = Color(0xFFFFD600), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x3300E5FF))
                                .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(50))
                                .clickable { showAddDialog = true }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Add, null, tint = Color(0xFF00E5FF), modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(tr("Tambah", "Add"), color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                if (launchFeedback.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(launchFeedback, color = Color(0xFF00E676), fontSize = 11.sp)
                }
            }

            // Senarai Kad Permainan (Ikon Asal + Gred + Boost & Main + Buang)
            items(visibleGames, key = { it.packageName }) { game ->
                val idx = visibleGames.indexOf(game)
                val accent = accentPalette[idx % accentPalette.size]
                val installed = remember(game.packageName) { isPackageInstalled(pm, game.packageName) }
                val iconBmp = remember(game.packageName) {
                    if (installed) {
                        try {
                            drawableToImageBitmap(pm.getApplicationIcon(game.packageName))
                        } catch (_: Exception) {
                            null
                        }
                    } else null
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC141034))
                        .border(1.1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Ikon Asal Game atau Ikon Fallback
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (iconBmp != null) {
                            Image(
                                bitmap = iconBmp,
                                contentDescription = game.name,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        } else {
                            Icon(Icons.Default.Speed, null, tint = accent, modifier = Modifier.size(24.dp))
                        }
                    }

                    Spacer(Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = game.name,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (installed) tr("Terpasang", "Installed") else tr("Belum dipasang", "Not installed"),
                                color = if (installed) Color(0xFF00E676) else Color(0xFFAFA2D4),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "• ${game.recommendedRegion} • ${if (ping > 0) "${ping}ms ($pingGrade)" else pingGrade}",
                                color = pingColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }

                    // Butang Buang Game
                    IconButton(
                        onClick = { GameCatalogStore.hideGame(ctx, game.packageName) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = tr("Buang Game", "Remove Game"),
                            tint = Color(0xFFFF5252),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(Modifier.width(4.dp))

                    // Butang Boost & Main (1-Klik)
                    Button(
                        onClick = {
                            NetBoostProEngine.startRrcWarmer("", ctx)
                            NetBoostProEngine.evaluateAutoDualPath(ctx)
                            onBoostAndLaunch(game)
                            val launchIntent = pm.getLaunchIntentForPackage(game.packageName)
                            if (launchIntent != null) {
                                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                launchFeedback = tr("Boost aktif! Melancarkan ${game.name}...", "Boost active! Launching ${game.name}...")
                                try {
                                    ctx.startActivity(launchIntent)
                                } catch (_: Exception) {}
                            } else {
                                launchFeedback = tr("Boost & penghalaan diaktifkan untuk ${game.name}.", "Boost & routing enabled for ${game.name}.")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = accent),
                        shape = RoundedCornerShape(50)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.Black,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = if (installed) tr("Main", "Play") else "Boost",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }

        // Dialog Tambah Game daripada Aplikasi Terpasang
        if (showAddDialog) {
            AddInstalledGameDialog(
                existingPackages = visibleGames.map { it.packageName }.toSet(),
                onDismiss = { showAddDialog = false },
                onSelectPackage = { pkg ->
                    if (pkg in GameCatalogStore.hiddenPackages) {
                        val remain = GameCatalogStore.hiddenPackages - pkg
                        ctx.applicationContext.getSharedPreferences("netboost_game_catalog", Context.MODE_PRIVATE)
                            .edit().putStringSet("hidden_game_packages", remain).apply()
                        GameCatalogStore.restoreAll(ctx)
                        remain.forEach { GameCatalogStore.hideGame(ctx, it) }
                    }
                    onAddCustomPkg(pkg)
                    showAddDialog = false
                }
            )
        }
    }
}

@Composable
private fun HudMetricTile(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x7709061B))
            .border(0.8.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(title, color = Color(0xFFC7BCE6), fontSize = 10.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = accent, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun AddInstalledGameDialog(
    existingPackages: Set<String>,
    onDismiss: () -> Unit,
    onSelectPackage: (String) -> Unit
) {
    val ctx = LocalContext.current
    val pm = ctx.packageManager
    var showAllApps by remember { mutableStateOf(false) }

    val scannedItems = remember(ctx) {
        val pkgKeywords = listOf(
            "game", "moonton", "mobile.legends", "freefire", "garena", "pubg",
            "tencent.ig", "krafton", "activision", "callofduty", "supercell",
            "roblox", "mojang", "minecraft", "mihoyo", "hoyoverse", "riotgames",
            "levelinfinite", "netease", "netmarble", "gameloft", "konami",
            "ea.gp", "epicgames", "blizzard", "niantic", "nexon", "kurogame",
            "lilith", "yostar", "bandainamco", "capcom", "sega", "ubisoft",
            "nintendo", "miniclip", "innersloth", "kitkagames", "sybo", "kiloo",
            "playrix", "com.king.", "zynga", "rockstargames", "com2us",
            "smilegate", "devsisters", "vng.mlbb", "vng.pubg", "vnggames",
            "dts.freefire", "proximabeta", "carx", "asphalt", "efootball",
            "fifa", "wildrift", "honorofkings", "farlight", "standoff",
            "bloodstrike", "arenabreakout", "deltaforce"
        )
        val labelKeywords = listOf(
            "mobile legends", "mlbb", "free fire", "pubg", "call of duty",
            "codm", "genshin", "honkai", "roblox", "minecraft", "clash",
            "brawl stars", "honor of kings", "efootball", "fc mobile",
            "wild rift", "valorant", "stumble guys", "among us",
            "subway surfers", "asphalt", "wuthering", "blood strike",
            "delta force", "arena breakout", "farlight", "standoff", "chess"
        )

        val appMap = LinkedHashMap<String, android.content.pm.ApplicationInfo>()
        try {
            val mainIntent = android.content.Intent(android.content.Intent.ACTION_MAIN, null).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            }
            pm.queryIntentActivities(mainIntent, 0).forEach { ri ->
                val ai = ri.activityInfo?.applicationInfo
                if (ai != null && ai.packageName != ctx.packageName) {
                    appMap[ai.packageName] = ai
                }
            }
        } catch (_: Exception) {}

        try {
            pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA).forEach { ai ->
                if (ai.packageName != ctx.packageName && pm.getLaunchIntentForPackage(ai.packageName) != null) {
                    appMap.putIfAbsent(ai.packageName, ai)
                }
            }
        } catch (_: Exception) {}

        appMap.values.map { ai ->
            val label = try {
                pm.getApplicationLabel(ai).toString()
            } catch (_: Exception) {
                ai.packageName
            }
            val pkgLow = ai.packageName.lowercase()
            val lblLow = label.lowercase()
            val isCatGame = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME
            @Suppress("DEPRECATION")
            val isFlagGame = (ai.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0
            val isGame = isCatGame || isFlagGame ||
                pkgKeywords.any { pkgLow.contains(it) } ||
                labelKeywords.any { lblLow.contains(it) }
            Triple(label, ai.packageName, isGame)
        }.sortedWith(compareByDescending<Triple<String, String, Boolean>> { it.third }.thenBy { it.first.lowercase() })
    }

    val gamesList = remember(scannedItems) { scannedItems.filter { it.third } }
    val displayList = if (showAllApps) scannedItems else gamesList

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF10152A),
        titleContentColor = Color.White,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = tr("Pilih Game Dalam Telefon", "Select Games on Phone"),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (!showAllApps) Color(0xFF00E676) else Color(0xFF1B2240))
                            .clickable { showAllApps = false }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tr("Game (${gamesList.size})", "Games (${gamesList.size})"),
                            color = if (!showAllApps) Color(0xFF060814) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (showAllApps) Color(0xFF00E5FF) else Color(0xFF1B2240))
                            .clickable { showAllApps = true }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tr("Semua App (${scannedItems.size})", "All Apps (${scannedItems.size})"),
                            color = if (showAllApps) Color(0xFF060814) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        },
        text = {
            if (displayList.isEmpty()) {
                Text(
                    text = tr(
                        "Tiada game dikesan secara automatik. Tekan tab 'Semua App' di atas untuk pilih mana-mana aplikasi.",
                        "No games detected automatically. Tap 'All Apps' above to select any installed app."
                    ),
                    color = Color(0xFFB8C2E0),
                    fontSize = 12.sp
                )
            } else {
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(displayList.size) { idx ->
                        val (appLabel, appPkg, _) = displayList[idx]
                        val alreadyInList = appPkg in existingPackages
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF18203D))
                                .clickable { onSelectPackage(appPkg) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = appLabel,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Text(
                                    text = appPkg,
                                    color = Color(0xFF9AA4C7),
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (alreadyInList) tr("Sedia Ada", "Added") else tr("+ Tambah", "+ Add"),
                                color = if (alreadyInList) Color(0xFF00E676) else Color(0xFF00E5FF),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(tr("Tutup", "Close"), color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun VpsGameManagerCard(games: List<GameItem>) {
    val ctx = LocalContext.current
    GameCatalogStore.init(ctx)
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xB8141034))
            .border(1.dp, Color(0x88FF1E8A), RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr("Urus / Buang Game Tidak Diperlukan", "Manage / Remove Unwanted Games"),
                    color = Color(0xFFFFD600),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = if (expanded) tr("Ketuk ikon sampah untuk buang daripada VPS/WG & tab Game", "Tap trash icon to remove from VPS/WG & Game tab") else tr("Ketuk untuk buang atau pulih senarai game (${games.size} aktif)", "Tap to remove or restore game list (${games.size} active)"),
                    color = Color(0xFFCBBEE6),
                    fontSize = 10.sp
                )
            }
            if (GameCatalogStore.hiddenPackages.isNotEmpty()) {
                Text(
                    text = tr("Pulih Semua", "Restore All"),
                    color = Color(0xFF00E5FF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { GameCatalogStore.restoreAll(ctx) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            games.forEach { g ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x66080518))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = g.name,
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x33FF5252))
                            .clickable { GameCatalogStore.hideGame(ctx, g.packageName) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Delete, null, tint = Color(0xFFFF5252), modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(tr("Buang", "Remove"), color = Color(0xFFFF5252), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

package com.pingboost.app.ui

import com.pingboost.app.util.tr

import android.content.Context
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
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
import kotlin.math.abs
import kotlin.math.roundToLong

data class ProDnsEntry(
    val id: String,
    val name: String,
    val primary: String,
    val secondary: String,
    val isCustom: Boolean = false
)

data class BurstVerdict(
    val minMs: Long,
    val avgMs: Long,
    val p99Ms: Long,
    val jitterMs: Long,
    val lossPct: Int,
    val title: String,
    val detail: String,
    val color: Color
)

object CustomDnsStore {
    private const val PREF_NAME = "netboost_custom_dns"
    private const val KEY_LIST = "custom_dns_entries"
    private const val KEY_ACTIVE = "active_dns_primary"
    private var initialized = false

    val defaultDns = listOf(
        ProDnsEntry("cf", "Cloudflare Gaming", "1.1.1.1", "1.0.0.1"),
        ProDnsEntry("gg", "Google Public DNS", "8.8.8.8", "8.8.4.4"),
        ProDnsEntry("ag", "AdGuard DNS", "94.140.14.14", "94.140.15.15"),
        ProDnsEntry("q9", "Quad9 Secure", "9.9.9.9", "149.112.112.112")
    )

    var customList by mutableStateOf(emptyList<ProDnsEntry>())
        private set
    var activePrimary by mutableStateOf("1.1.1.1")
        private set

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        activePrimary = prefs.getString(KEY_ACTIVE, "1.1.1.1") ?: "1.1.1.1"
        val raw = prefs.getStringSet(KEY_LIST, emptySet()) ?: emptySet()
        customList = raw.mapNotNull { row ->
            val p = row.split("|")
            if (p.size >= 4) ProDnsEntry(p[0], p[1], p[2], p[3], true) else null
        }
    }

    fun selectPrimary(context: Context, primary: String) {
        init(context)
        activePrimary = primary
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACTIVE, primary).apply()
    }

    fun addCustom(context: Context, name: String, primary: String, secondary: String): ProDnsEntry {
        init(context)
        val entry = ProDnsEntry(
            id = "cdns_${System.currentTimeMillis()}",
            name = name.trim().ifBlank { "Custom DNS" },
            primary = primary.trim(),
            secondary = secondary.trim().ifBlank { primary.trim() },
            isCustom = true
        )
        val next = customList + entry
        customList = next
        val encoded = next.map { "${it.id}|${it.name.replace("|", "")}|${it.primary}|${it.secondary}" }.toSet()
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_LIST, encoded).apply()
        return entry
    }
}

private suspend fun probeTcpFast(host: String, port: Int, timeoutMs: Int = 750): Long = withContext(Dispatchers.IO) {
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

private suspend fun probeDnsLatency(ip: String): Long = withContext(Dispatchers.IO) {
    val p53 = probeTcpFast(ip, 53, 700)
    if (p53 > 0L) return@withContext p53
    probeTcpFast(ip, 443, 700)
}

private fun readActiveMtuLabel(context: Context): String {
    val prefNames = listOf("pingboost_prefs", "netboost_prefs", "wg_prefs")
    for (name in prefNames) {
        try {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val cfg = prefs.getString("wg_config", "") ?: ""
            val m = Regex("""MTU\s*=\s*(\d+)""", RegexOption.IGNORE_CASE).find(cfg)
            if (m != null) return m.groupValues[1]
            val mtuInt = prefs.getInt("wg_mtu", 0)
            if (mtuInt in 1200..1500) return mtuInt.toString()
        } catch (_: Exception) {
        }
    }
    return "1280"
}

@Composable
fun MonitorProScreen(
    gameName: String,
    regionName: String,
    regionHost: String,
    regionPort: Int,
    isDnsActive: Boolean,
    isWgActive: Boolean,
    isOverlayActive: Boolean,
    ping: Long,
    jitter: Long,
    history: List<Long>,
    onToggleDns: (Boolean) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onPickDnsPrimary: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    CustomDnsStore.init(ctx)

    var resetIndex by remember { mutableStateOf(0) }
    var burstRunning by remember { mutableStateOf(false) }
    var burstVerdict by remember { mutableStateOf<BurstVerdict?>(null) }
    var dnsScanning by remember { mutableStateOf(false) }
    var dnsPingMap by remember { mutableStateOf(emptyMap<String, Long>()) }
    var dnsBanner by remember { mutableStateOf("") }
    var showAddDns by remember { mutableStateOf(false) }

    val activeMtu = remember(isWgActive, isDnsActive) { readActiveMtuLabel(ctx) }
    val rrcOn = NetBoostProEngine.isRrcWarmerActive()
    val dualOn = NetBoostProEngine.isDualPathActive()

    val visibleHistory = remember(history, resetIndex) {
        if (resetIndex > 0 && history.size > resetIndex) history.drop(resetIndex) else history
    }

    val minPing = visibleHistory.minOrNull() ?: ping
    val avgPing = if (visibleHistory.isNotEmpty()) visibleHistory.average().roundToLong() else ping
    val p99Ping = remember(visibleHistory, ping) {
        if (visibleHistory.isEmpty()) ping
        else {
            val sorted = visibleHistory.sorted()
            val idx = ((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)
            sorted[idx]
        }
    }

    val allDns = remember(CustomDnsStore.customList) {
        CustomDnsStore.defaultDns + CustomDnsStore.customList
    }

    fun runDnsBenchmark(autoSelectFastest: Boolean) {
        if (dnsScanning) return
        dnsScanning = true
        dnsBanner = tr("Menguji kelajuan semua pelayan DNS...", "Testing speed of all DNS servers...")
        scope.launch {
            val res = coroutineScope {
                allDns.map { d -> async { d.primary to probeDnsLatency(d.primary) } }.awaitAll().toMap()
            }
            dnsPingMap = res
            if (autoSelectFastest) {
                val best = allDns
                    .filter { (res[it.primary] ?: -1L) > 0L }
                    .minByOrNull { res[it.primary] ?: Long.MAX_VALUE }
                if (best != null) {
                    CustomDnsStore.selectPrimary(ctx, best.primary)
                    onPickDnsPrimary(best.primary)
                    dnsBanner = tr("DNS terpantas dipilih: ${best.name} (${res[best.primary]}ms)", "Fastest DNS selected: ${best.name} (${res[best.primary]}ms)")
                } else {
                    dnsBanner = tr("Ujian selesai. Tiada DNS bertindak balas.", "Test complete. No DNS responded.")
                }
            } else {
                dnsBanner = tr("Ujian DNS selesai.", "DNS test complete.")
            }
            dnsScanning = false
        }
    }

    fun runBurstTest() {
        if (burstRunning) return
        burstRunning = true
        scope.launch {
            val samples = mutableListOf<Long>()
            val total = 12
            for (i in 0 until total) {
                val ms = probeTcpFast(regionHost, regionPort, 750)
                if (ms > 0L) samples.add(ms)
                delay(380L)
            }
            if (samples.isEmpty()) {
                burstVerdict = BurstVerdict(
                    minMs = 0, avgMs = 0, p99Ms = 0, jitterMs = 0, lossPct = 100,
                    title = tr("TIADA SAMBUNGAN", "NO CONNECTION"),
                    detail = tr("Pelayan wilayah tidak bertindak balas. Semak internet atau tukar wilayah.", "Region server not responding. Check internet or switch region."),
                    color = Color(0xFFFF5252)
                )
            } else {
                val sorted = samples.sorted()
                val minV = sorted.first()
                val avgV = samples.average().roundToLong()
                val p99V = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
                var jSum = 0L
                for (i in 1 until samples.size) jSum += abs(samples[i] - samples[i - 1])
                val jitV = if (samples.size > 1) jSum / (samples.size - 1) else 0L
                val lossV = (((total - samples.size) * 100) / total).coerceIn(0, 100)
                burstVerdict = when {
                    lossV == 0 && avgV < 45L && jitV < 12L -> BurstVerdict(
                        minV, avgV, p99V, jitV, lossV,
                        tr("SEDIA RANKED (S+)", "RANKED READY (S+)"),
                        tr("Laluan sangat stabil tanpa packet loss. Sedia untuk perlawanan kompetitif.", "Very stable route with zero packet loss. Ready for competitive play."),
                        Color(0xFF00E676)
                    )
                    lossV == 0 && avgV < 80L && jitV < 25L -> BurstVerdict(
                        minV, avgV, p99V, jitV, lossV,
                        tr("STABIL (GRED S)", "STABLE (GRADE S)"),
                        tr("Kestabilan baik. Kekalkan RRC+DSCP aktif untuk kurangkan micro-spike.", "Good stability. Keep RRC+DSCP active to reduce micro-spikes."),
                        Color(0xFF00E5FF)
                    )
                    else -> BurstVerdict(
                        minV, avgV, p99V, jitV, lossV,
                        tr("SPIKE DIKESAN · AKTIFKAN VPS/DUAL-PATH", "SPIKE DETECTED · ENABLE VPS/DUAL-PATH"),
                        tr("Jitter atau packet loss tinggi dikesan. Aktifkan Terowong VPS/WG dan Dual-Path.", "High jitter or packet loss detected. Enable VPS/WG Tunnel and Dual-Path."),
                        Color(0xFFFFD600)
                    )
                }
            }
            burstRunning = false
        }
    }

    LaunchedEffect(Unit) {
        if (dnsPingMap.isEmpty()) {
            runDnsBenchmark(autoSelectFastest = false)
        }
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
                Text(
                    text = tr("Pantau & Prestasi Pro", "Monitor & Performance Pro"),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xD8141036), Color(0xD8211244), Color(0xD80B2038))
                            )
                        )
                        .border(
                            1.4.dp,
                            Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFFA855F7), Color(0xFFFF1E8A))),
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(gameName, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr("Wilayah: $regionName", "Region: $regionName"), color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Switch(
                            checked = isDnsActive,
                            onCheckedChange = onToggleDns,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Color(0xFF00E676))
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MonitorBadge(if (isWgActive) "VPS: ON" else "DIRECT", if (isWgActive) Color(0xFF00E676) else Color(0xFFFFD600), Modifier.weight(1f))
                        MonitorBadge("MTU $activeMtu", Color(0xFF00E5FF), Modifier.weight(1f))
                        MonitorBadge(if (rrcOn) "RRC: ON" else "RRC: OFF", if (rrcOn) Color(0xFFA855F7) else Color(0xFFAFA2D4), Modifier.weight(1f))
                        MonitorBadge(if (dualOn) "DUAL: ON" else "SINGLE", if (dualOn) Color(0xFFFF1E8A) else Color(0xFFAFA2D4), Modifier.weight(1f))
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
                            Text("Floating Ping Overlay", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(tr("Papar gelembung ping & jitter di atas game", "Show ping & jitter bubble over games"), color = Color(0xFFCBBEE6), fontSize = 10.sp)
                        }
                        Switch(
                            checked = isOverlayActive,
                            onCheckedChange = onToggleOverlay,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Color(0xFF00E5FF))
                        )
                    }

                    OverlayMetricSelectorRow()
                }
            }

            item {
                val liveColor = when {
                    ping <= 0L -> Color(0xFF00E5FF)
                    ping < 45L -> Color(0xFF00E676)
                    ping < 90L -> Color(0xFFFFD600)
                    else -> Color(0xFFFF5252)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xCC120E2E))
                        .border(1.2.dp, Color(0x8800E5FF), RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("LIVE TELEMETRY OSCILLOSCOPE", color = Color(0xFF00E5FF), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                            Text(if (ping > 0) "$ping ms" else tr("Mengukur...", "Measuring..."), color = liveColor, fontSize = 20.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x33FFD600))
                                .border(1.dp, Color(0xFFFFD600), RoundedCornerShape(50))
                                .clickable {
                                    resetIndex = history.size
                                    burstVerdict = null
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Refresh, null, tint = Color(0xFFFFD600), modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Reset", color = Color(0xFFFFD600), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(115.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x99070416))
                            .border(0.8.dp, Color(0x448B5CF6), RoundedCornerShape(12.dp))
                    ) {
                        val w = size.width
                        val h = size.height
                        val pts = if (visibleHistory.isNotEmpty()) visibleHistory else listOf(ping.coerceAtLeast(1L))
                        val maxVal = (pts.maxOrNull() ?: 100L).coerceAtLeast(120L).toFloat()

                        val y50 = h - (50f / maxVal) * (h * 0.85f) - h * 0.08f
                        val y100 = h - (100f / maxVal) * (h * 0.85f) - h * 0.08f
                        drawLine(Color(0x4400E676), Offset(0f, y50), Offset(w, y50), strokeWidth = 1.5f)
                        drawLine(Color(0x44FFD600), Offset(0f, y100), Offset(w, y100), strokeWidth = 1.5f)

                        if (pts.size >= 2) {
                            val linePath = Path()
                            val fillPath = Path()
                            val stepX = w / (pts.size - 1).coerceAtLeast(1)
                            pts.forEachIndexed { idx, v ->
                                val x = idx * stepX
                                val y = h - (v.toFloat() / maxVal) * (h * 0.85f) - h * 0.08f
                                if (idx == 0) {
                                    linePath.moveTo(x, y)
                                    fillPath.moveTo(x, h)
                                    fillPath.lineTo(x, y)
                                } else {
                                    linePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                                if (idx == pts.lastIndex) {
                                    fillPath.lineTo(x, h)
                                    fillPath.close()
                                }
                            }
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(listOf(liveColor.copy(alpha = 0.35f), Color.Transparent))
                            )
                            drawPath(
                                path = linePath,
                                brush = Brush.horizontalGradient(listOf(Color(0xFF00E5FF), liveColor, Color(0xFFFF1E8A))),
                                style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MetricMiniBox("MIN", "${minPing}ms", Color(0xFF00E676), Modifier.weight(1f))
                        MetricMiniBox("AVG", "${avgPing}ms", Color(0xFF00E5FF), Modifier.weight(1f))
                        MetricMiniBox("P99", "${p99Ping}ms", Color(0xFFFFD600), Modifier.weight(1f))
                        MetricMiniBox("JITTER", "${jitter}ms", Color(0xFFFF1E8A), Modifier.weight(1f))
                    }

                    Button(
                        onClick = { runBurstTest() },
                        enabled = !burstRunning,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = if (burstRunning) tr("Menjalankan Burst Test 5 Saat...", "Running 5s Burst Test...") else tr("Uji Kestabilan 5 Saat (Burst Test)", "5s Stability Test (Burst Test)"),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }

                    burstVerdict?.let { v ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(v.color.copy(alpha = 0.14f))
                                .border(1.2.dp, v.color, RoundedCornerShape(12.dp))
                                .padding(10.dp)
                        ) {
                            Text(v.title, color = v.color, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                            Text(v.detail, color = Color.White, fontSize = 11.sp)
                            Text(
                                text = "Min ${v.minMs}ms · Avg ${v.avgMs}ms · P99 ${v.p99Ms}ms · Jitter ${v.jitterMs}ms · Loss ${v.lossPct}%",
                                color = Color(0xFFDCD3F5),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(tr("Penanda Aras DNS Pro", "DNS Pro Benchmark"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x3300E5FF))
                            .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(50))
                            .clickable { showAddDns = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Add, null, tint = Color(0xFF00E5FF), modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(tr("Tambah DNS", "Add DNS"), color = Color(0xFF00E5FF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { runDnsBenchmark(autoSelectFastest = true) },
                    enabled = !dnsScanning,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = if (dnsScanning) tr("Menguji Kelajuan DNS...", "Testing DNS Speed...") else tr("Uji & Pilih DNS Terpantas (1-Klik)", "Test & Pick Fastest DNS (1-Click)"),
                        color = Color.Black,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                if (dnsBanner.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(dnsBanner, color = Color(0xFF00E5FF), fontSize = 11.sp)
                }
            }

            items(allDns, key = { it.id }) { dns ->
                val isSelected = dns.primary == CustomDnsStore.activePrimary
                val ms = dnsPingMap[dns.primary]
                val msColor = when {
                    ms == null -> Color(0xFFAFA2D4)
                    ms <= 0L -> Color(0xFFFF5252)
                    ms < 30L -> Color(0xFF00E676)
                    ms < 65L -> Color(0xFFFFD600)
                    else -> Color(0xFFFF5252)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) Color(0xD81B1242) else Color(0xB8141034))
                        .border(
                            width = if (isSelected) 1.6.dp else 1.dp,
                            brush = if (isSelected) {
                                Brush.horizontalGradient(listOf(Color(0xFF00E676), Color(0xFF00E5FF), Color(0xFFFF1E8A)))
                            } else {
                                Brush.horizontalGradient(listOf(Color(0x5538BDF8), Color(0x558B5CF6)))
                            },
                            shape = RoundedCornerShape(16.dp)
                        )
                        .clickable {
                            CustomDnsStore.selectPrimary(ctx, dns.primary)
                            onPickDnsPrimary(dns.primary)
                            dnsBanner = tr("DNS aktif ditukar kepada ${dns.name} (${dns.primary})", "Active DNS switched to ${dns.name} (${dns.primary})")
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(dns.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            if (isSelected) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF00E676), modifier = Modifier.size(15.dp))
                            }
                        }
                        Text("${dns.primary} / ${dns.secondary}", color = Color(0xFFAFA2D4), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(
                        text = when {
                            ms == null -> "..."
                            ms <= 0L -> "OFF"
                            else -> "${ms}ms"
                        },
                        color = msColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }

        if (showAddDns) {
            AddCustomDnsDialog(
                onDismiss = { showAddDns = false },
                onAdd = { name, p1, p2 ->
                    val added = CustomDnsStore.addCustom(ctx, name, p1, p2)
                    CustomDnsStore.selectPrimary(ctx, added.primary)
                    onPickDnsPrimary(added.primary)
                    showAddDns = false
                    runDnsBenchmark(autoSelectFastest = false)
                }
            )
        }
    }
}

@Composable
private fun MonitorBadge(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .border(0.9.dp, color.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
    }
}

@Composable
private fun MetricMiniBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x7709061B))
            .border(0.8.dp, color.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = Color(0xFFCBBEE6), fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Text(value, color = color, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun AddCustomDnsDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var primary by remember { mutableStateOf("") }
    var secondary by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC060410))
            .clickable { onDismiss() }
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xF5150F34))
                .border(1.4.dp, Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFFFF1E8A))), RoundedCornerShape(18.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(tr("Tambah DNS Khas", "Add Custom DNS"), color = Color(0xFF00E5FF), fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, null, tint = Color.White)
                }
            }
            DnsInputField(tr("Nama DNS (cth: NextDNS Gaming)", "DNS Name (e.g. NextDNS Gaming)"), name) { name = it }
            DnsInputField(tr("Primary IP (cth: 45.90.28.0)", "Primary IP (e.g. 45.90.28.0)"), primary) { primary = it }
            DnsInputField(tr("Secondary IP (pilihan)", "Secondary IP (optional)"), secondary) { secondary = it }

            Button(
                onClick = { if (primary.isNotBlank()) onAdd(name, primary, secondary) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676))
            ) {
                Text(tr("Simpan & Uji DNS", "Save & Test DNS"), color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun DnsInputField(label: String, value: String, onChange: (String) -> Unit) {
    Column {
        Text(label, color = Color(0xFFCBBEE6), fontSize = 11.sp)
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xAA0A0718), RoundedCornerShape(10.dp))
                .border(1.dp, Color(0x888B5CF6), RoundedCornerShape(10.dp))
                .padding(10.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = TextStyle(color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(Color(0xFF00E5FF)),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

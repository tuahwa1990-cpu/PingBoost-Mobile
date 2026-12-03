package com.pingboost.app.ui

import com.pingboost.app.util.tr

import android.content.Context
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToLong

data class ProRegionNode(
    val id: String,
    val name: String,
    val countryCode: String,
    val zone: String,
    val host: String,
    val port: Int = 443,
    val isCustom: Boolean = false
)

data class RegionProbeStat(
    val avgMs: Long,
    val jitterMs: Long,
    val lossPct: Int,
    val grade: String
)

object RegionCatalogStore {
    private const val PREF_NAME = "netboost_region_catalog"
    private const val KEY_HIDDEN = "hidden_region_ids"
    private const val KEY_CUSTOM = "custom_regions_v1"
    private const val KEY_SELECTED_ID = "selected_region_id"
    private var initialized = false

    val defaultNodes = listOf(
        ProRegionNode("my_kl", "Malaysia KL-01", "MY", "SEA", "dynamodb.ap-southeast-5.amazonaws.com", 443),
        ProRegionNode("sg_hub", "Singapore Game Hub", "SG", "SEA", "dynamodb.ap-southeast-1.amazonaws.com", 443),
        ProRegionNode("id_jkt", "Indonesia Jakarta", "ID", "SEA", "dynamodb.ap-southeast-3.amazonaws.com", 443),
        ProRegionNode("th_bkk", "Thailand Bangkok", "TH", "SEA", "dynamodb.ap-southeast-7.amazonaws.com", 443),
        ProRegionNode("hk_01", "Hong Kong HK-01", "HK", "Asia", "dynamodb.ap-east-1.amazonaws.com", 443),
        ProRegionNode("jp_tyo", "Tokyo JP-02", "JP", "Asia", "dynamodb.ap-northeast-1.amazonaws.com", 443),
        ProRegionNode("au_syd", "Sydney AU-01", "AU", "Global", "dynamodb.ap-southeast-2.amazonaws.com", 443),
        ProRegionNode("eu_fra", "Frankfurt EU-04", "EU", "Global", "dynamodb.eu-central-1.amazonaws.com", 443),
        ProRegionNode("us_sjc", "US West San Jose", "US", "Global", "dynamodb.us-west-1.amazonaws.com", 443)
    )

    var hiddenIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var customNodes by mutableStateOf<List<ProRegionNode>>(emptyList())
        private set
    var selectedNodeId by mutableStateOf("my_kl")
        private set

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        hiddenIds = prefs.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()
        selectedNodeId = prefs.getString(KEY_SELECTED_ID, "my_kl") ?: "my_kl"
        val rawCustom = prefs.getStringSet(KEY_CUSTOM, emptySet()) ?: emptySet()
        customNodes = rawCustom.mapNotNull { entry ->
            val p = entry.split("|")
            if (p.size >= 4) {
                ProRegionNode(
                    id = p[0],
                    name = p[1],
                    countryCode = "CS",
                    zone = "Custom",
                    host = p[2],
                    port = p[3].toIntOrNull() ?: 443,
                    isCustom = true
                )
            } else null
        }
    }

    fun selectNode(context: Context, id: String) {
        init(context)
        selectedNodeId = id
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SELECTED_ID, id).apply()
    }

    fun hideNode(context: Context, id: String) {
        init(context)
        if (id.startsWith("custom_")) {
            val remain = customNodes.filterNot { it.id == id }
            customNodes = remain
            saveCustom(context, remain)
        } else {
            val next = hiddenIds + id
            hiddenIds = next
            context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putStringSet(KEY_HIDDEN, next).apply()
        }
    }

    fun restoreAll(context: Context) {
        init(context)
        hiddenIds = emptySet()
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_HIDDEN).apply()
    }

    fun addCustomNode(context: Context, name: String, host: String, port: Int): ProRegionNode {
        init(context)
        val cleanHost = host.trim()
        val cleanName = name.trim().ifBlank { cleanHost }
        val node = ProRegionNode(
            id = "custom_${System.currentTimeMillis()}",
            name = cleanName,
            countryCode = "CS",
            zone = "Custom",
            host = cleanHost,
            port = port.coerceIn(1, 65535),
            isCustom = true
        )
        val next = customNodes + node
        customNodes = next
        saveCustom(context, next)
        return node
    }

    private fun saveCustom(context: Context, list: List<ProRegionNode>) {
        val encoded = list.map { "${it.id}|${it.name.replace("|", "")}|${it.host.replace("|", "")}|${it.port}" }.toSet()
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_CUSTOM, encoded).apply()
    }
}

private suspend fun probeRegionTcp(host: String, port: Int): RegionProbeStat = withContext(Dispatchers.IO) {
    val samples = mutableListOf<Double>()
    val total = 3
    for (i in 0 until total) {
        val t0 = System.nanoTime()
        try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 850)
            }
            samples.add((System.nanoTime() - t0) / 1_000_000.0)
        } catch (_: Exception) {
        }
    }
    if (samples.isEmpty()) {
        return@withContext RegionProbeStat(avgMs = -1L, jitterMs = 0L, lossPct = 100, grade = "OFF")
    }
    val avg = samples.average().roundToLong().coerceAtLeast(1L)
    var jitSum = 0.0
    for (i in 1 until samples.size) {
        jitSum += abs(samples[i] - samples[i - 1])
    }
    val jitter = if (samples.size > 1) (jitSum / (samples.size - 1)).roundToLong() else 0L
    val loss = (((total - samples.size) * 100) / total).coerceIn(0, 100)
    val grade = when {
        loss > 0 -> "C"
        avg < 35L && jitter < 8L -> "S+"
        avg < 65L && jitter < 15L -> "S"
        avg < 110L -> "A"
        else -> "B"
    }
    RegionProbeStat(avgMs = avg, jitterMs = jitter, lossPct = loss, grade = grade)
}

@Composable
fun RegionsProScreen(
    isVpnActive: Boolean,
    livePing: Long,
    liveJitter: Long,
    onSelectHostPort: (String, String, Int) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    RegionCatalogStore.init(ctx)

    var selectedFilter by remember { mutableStateOf("Semua") }
    var scanning by remember { mutableStateOf(false) }
    var statsMap by remember { mutableStateOf(emptyMap<String, RegionProbeStat>()) }
    var statusBanner by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    val allVisibleNodes = remember(RegionCatalogStore.hiddenIds, RegionCatalogStore.customNodes) {
        RegionCatalogStore.defaultNodes.filter { it.id !in RegionCatalogStore.hiddenIds } +
            RegionCatalogStore.customNodes
    }

    val activeNode = allVisibleNodes.firstOrNull { it.id == RegionCatalogStore.selectedNodeId }
        ?: allVisibleNodes.firstOrNull()
        ?: RegionCatalogStore.defaultNodes.first()

    fun runScan(autoPickFastest: Boolean) {
        if (scanning) return
        scanning = true
        statusBanner = tr("Mengimbas ping semua wilayah secara serentak...", "Scanning all region pings simultaneously...")
        scope.launch {
            val results = coroutineScope {
                allVisibleNodes.map { node ->
                    async { node.id to probeRegionTcp(node.host, node.port) }
                }.awaitAll().toMap()
            }
            statsMap = results
            if (autoPickFastest) {
                val best = allVisibleNodes
                    .filter { (results[it.id]?.avgMs ?: -1L) > 0L }
                    .minByOrNull { results[it.id]?.avgMs ?: Long.MAX_VALUE }
                if (best != null) {
                    val st = results[best.id]!!
                    RegionCatalogStore.selectNode(ctx, best.id)
                    onSelectHostPort(best.name, best.host, best.port)
                    statusBanner = tr("Wilayah terpantas dipilih: ${best.name} (${st.avgMs}ms · Gred ${st.grade})", "Fastest region selected: ${best.name} (${st.avgMs}ms · Grade ${st.grade})")
                } else {
                    statusBanner = tr("Imbasan selesai. Tiada pelayan bertindak balas.", "Scan complete. No servers responded.")
                }
            } else {
                statusBanner = tr("Imbasan selesai untuk ${allVisibleNodes.size} wilayah.", "Scan complete for ${allVisibleNodes.size} regions.")
            }
            scanning = false
        }
    }

    LaunchedEffect(Unit) {
        if (statsMap.isEmpty()) {
            runScan(autoPickFastest = false)
        }
    }

    val filteredNodes = remember(allVisibleNodes, selectedFilter, statsMap) {
        allVisibleNodes
            .filter { selectedFilter == "Semua" || it.zone.equals(selectedFilter, ignoreCase = true) || (selectedFilter == "SEA" && it.isCustom) }
            .sortedBy { node ->
                val ms = statsMap[node.id]?.avgMs ?: 9999L
                if (ms <= 0L) 9998L else ms
            }
    }

    val activeStat = statsMap[activeNode.id]

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tr("Wilayah Pelayan Pro", "Game Regions Pro"),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (RegionCatalogStore.hiddenIds.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0x33FFD600))
                                    .border(1.dp, Color(0xFFFFD600), RoundedCornerShape(50))
                                    .clickable { RegionCatalogStore.restoreAll(ctx) }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Refresh, null, tint = Color(0xFFFFD600), modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(tr("Pulih", "Restore"), color = Color(0xFFFFD600), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x3300E5FF))
                                .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(50))
                                .clickable { showAddDialog = true }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Add, null, tint = Color(0xFF00E5FF), modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(2.dp))
                                Text(tr("Tambah", "Add"), color = Color(0xFF00E5FF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Kad Radar Wilayah Aktif (Hero Telemetry)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xD8121036), Color(0xD8201244), Color(0xD80A233A))
                            )
                        )
                        .border(
                            1.5.dp,
                            Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFFF1E8A))),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x3300E5FF))
                                    .border(1.2.dp, Color(0xFF00E5FF), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = activeNode.countryCode,
                                    color = Color(0xFF00E5FF),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "${com.pingboost.app.util.tr("WILAYAH AKTIF", "ACTIVE REGION")} • ${if (isVpnActive) "VPS/WG" else "DIRECT"}",
                                    color = Color(0xFF00E676),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = activeNode.name,
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val shownPing = if (activeStat != null && activeStat.avgMs > 0) activeStat.avgMs else livePing
                        val shownJit = if (activeStat != null && activeStat.avgMs > 0) activeStat.jitterMs else liveJitter
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = if (shownPing > 0) "${shownPing}ms" else "...",
                                color = Color(0xFF00E676),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Black,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Jitter ${shownJit}ms",
                                color = Color(0xFFCBBEE6),
                                fontSize = 10.sp
                            )
                        }
                    }

                    Button(
                        onClick = { runScan(autoPickFastest = true) },
                        enabled = !scanning,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = if (scanning) tr("Mengimbas Semua Wilayah...", "Scanning All Regions...") else tr("Imbas & Pilih Terpantas (1-Klik)", "Scan & Pick Fastest (1-Click)"),
                            color = Color.Black,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }

                    if (statusBanner.isNotEmpty()) {
                        Text(statusBanner, color = Color(0xFF00E5FF), fontSize = 11.sp)
                    }
                }
            }

            // Penapis Wilayah (Filter Chips)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Semua", "SEA", "Asia", "Global").forEach { tab ->
                        val active = selectedFilter == tab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (active) Color(0xFF7C3AED) else Color(0x99141034))
                                .border(
                                    1.dp,
                                    if (active) Color(0xFF00E5FF) else Color(0x558B5CF6),
                                    RoundedCornerShape(50)
                                )
                                .clickable { selectedFilter = tab }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab,
                                color = if (active) Color.White else Color(0xFFCBBEE6),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Senarai Kad Wilayah
            items(filteredNodes, key = { it.id }) { node ->
                val isSelected = node.id == activeNode.id
                val st = statsMap[node.id]
                val pingColor = when {
                    st == null -> Color(0xFFAFA2D4)
                    st.avgMs <= 0L -> Color(0xFFFF5252)
                    st.avgMs < 40L -> Color(0xFF00E676)
                    st.avgMs < 85L -> Color(0xFFFFD600)
                    else -> Color(0xFFFF5252)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (isSelected) Color(0xD81B1242) else Color(0xB8141034)
                        )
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
                            RegionCatalogStore.selectNode(ctx, node.id)
                            onSelectHostPort(node.name, node.host, node.port)
                            statusBanner = tr("Wilayah ditukar kepada ${node.name}", "Region switched to ${node.name}")
                        }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(pingColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = node.countryCode,
                            color = pingColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Spacer(Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = node.name,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isSelected) {
                                Spacer(Modifier.width(5.dp))
                                Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                            }
                        }
                        Text(
                            text = "${node.zone} • ${node.host}",
                            color = Color(0xFFAFA2D4),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (st != null && st.avgMs > 0L) {
                            Text(
                                text = tr("Gred ${st.grade} • Jitter ${st.jitterMs}ms • Loss ${st.lossPct}%", "Grade ${st.grade} • Jitter ${st.jitterMs}ms • Loss ${st.lossPct}%"),
                                color = pingColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = when {
                                st == null -> "..."
                                st.avgMs <= 0L -> "OFF"
                                else -> "${st.avgMs}ms"
                            },
                            color = pingColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    if (allVisibleNodes.size > 1) {
                        IconButton(
                            onClick = { RegionCatalogStore.hideNode(ctx, node.id) },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Default.Delete, null, tint = Color(0xFFFF5252), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }

        if (showAddDialog) {
            AddCustomRegionDialog(
                onDismiss = { showAddDialog = false },
                onAdd = { name, host, port ->
                    val added = RegionCatalogStore.addCustomNode(ctx, name, host, port)
                    RegionCatalogStore.selectNode(ctx, added.id)
                    onSelectHostPort(added.name, added.host, added.port)
                    showAddDialog = false
                    runScan(autoPickFastest = false)
                }
            )
        }
    }
}

@Composable
private fun AddCustomRegionDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String, Int) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("443") }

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
                Text(tr("Tambah Pelayan Wilayah", "Add Region Server"), color = Color(0xFF00E5FF), fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, null, tint = Color.White)
                }
            }

            RegionInputBox(label = tr("Nama Wilayah (cth: VPS SG Saya)", "Region Name (e.g. My SG VPS)"), value = name, onChange = { name = it })
            RegionInputBox(label = tr("IP / Domain (cth: 188.114.97.1)", "IP / Domain (e.g. 188.114.97.1)"), value = host, onChange = { host = it })
            RegionInputBox(label = tr("Port TCP (lalai 443)", "TCP Port (default 443)"), value = port, onChange = { port = it })

            Button(
                onClick = {
                    if (host.isNotBlank()) {
                        onAdd(name, host, port.toIntOrNull() ?: 443)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676))
            ) {
                Text(tr("Simpan & Pantau", "Save & Monitor"), color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun RegionInputBox(label: String, value: String, onChange: (String) -> Unit) {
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


@Composable
private fun GameServerProbeCard() {
    val scope = rememberCoroutineScope()
    var probing by remember { mutableStateOf(false) }
    var mlbbMs by remember { mutableStateOf(-1L) }
    var ffMs by remember { mutableStateOf(-1L) }
    var pubgMs by remember { mutableStateOf(-1L) }

    suspend fun probeHost(host: String, port: Int): Long = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 900)
            }
            ((System.nanoTime() - t0) / 1_000_000.0).toLong().coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        }
    }

    fun runProbe() {
        if (probing) return
        probing = true
        scope.launch {
            val r1 = async { probeHost("sg-moba.mobilelegends.com", 443).let { if (it > 0) it else probeHost("dynamodb.ap-southeast-1.amazonaws.com", 443) } }
            val r2 = async { probeHost("dl.dir.freefiremobile.com", 443).let { if (it > 0) it else probeHost("dynamodb.ap-southeast-3.amazonaws.com", 443) } }
            val r3 = async { probeHost("igamecj.com", 443).let { if (it > 0) it else probeHost("dynamodb.ap-east-1.amazonaws.com", 443) } }
            mlbbMs = r1.await()
            ffMs = r2.await()
            pubgMs = r3.await()
            probing = false
        }
    }

    LaunchedEffect(Unit) {
        runProbe()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xCC111730))
            .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = tr("PING PELAYAN GAME SEBENAR (SEA)", "LIVE GAME SERVER PING (SEA)"),
                color = Color(0xFF00E5FF),
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
            IconButton(
                onClick = { runProbe() },
                modifier = Modifier.size(26.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = tr("Uji Semula", "Re-probe"),
                    tint = Color(0xFF00E676),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                Triple("MLBB (Moonton)", mlbbMs, Color(0xFF00E676)),
                Triple("Free Fire (Garena)", ffMs, Color(0xFF00E5FF)),
                Triple("PUBG / HoK", pubgMs, Color(0xFFFFD54F))
            ).forEach { (title, ms, col) ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF182040))
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(title, color = Color(0xFFB8C2E0), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = if (probing) "..." else if (ms > 0) "${ms}ms" else "--",
                        color = col,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }
        }
    }
}

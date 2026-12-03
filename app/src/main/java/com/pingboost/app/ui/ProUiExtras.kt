package com.pingboost.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.util.AppLang
import com.pingboost.app.util.AppUpdater
import com.pingboost.app.util.currentAppLang
import com.pingboost.app.util.tr

private fun filterNotesByLang(notesText: String): List<String> {
    val rawLines = notesText.lines()
    val hasMs = rawLines.any { it.contains("[MS]", ignoreCase = true) }
    val hasEn = rawLines.any { it.contains("[EN]", ignoreCase = true) }
    val picked = if (hasMs && hasEn) {
        val wantMs = (currentAppLang == AppLang.MS)
        val out = mutableListOf<String>()
        var sec: String? = null
        for (ln in rawLines) {
            val u = ln.uppercase()
            when {
                u.contains("[MS]") -> sec = "MS"
                u.contains("[EN]") -> sec = "EN"
                else -> if ((wantMs && sec == "MS") || (!wantMs && sec == "EN")) out.add(ln)
            }
        }
        if (out.isNotEmpty()) out else rawLines
    } else rawLines

    return picked
        .map { it.trim().removePrefix("•").removePrefix("-").removePrefix("*").trim() }
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.replace("**", "").replace("`", "").replace("*", "") }
}

@Composable
fun NeonChangelogBox(versionTag: String, notesText: String) {
    val accents = listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFFFD54F), Color(0xFFFF4DA6))
    val lines = filterNotesByLang(notesText)
    var showHistory by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(Color(0xCC0A1633), Color(0xCC1B1038))))
            .border(1.2.dp, Brush.horizontalGradient(listOf(Color(0xFF00E5FF), Color(0xFF00E676), Color(0xFFA855F7))), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(RoundedCornerShape(50)).background(Color(0x3300E5FF)).border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(50)).padding(horizontal = 9.dp, vertical = 3.dp)) {
                Text(tr("✨ APA YANG BAHARU", "✨ WHAT'S NEW", "✨ 更新内容"), color = Color(0xFF00E5FF), fontSize = 10.sp, fontWeight = FontWeight.Black)
            }
            Box(Modifier.clip(RoundedCornerShape(50)).background(Color(0x3300E676)).border(1.dp, Color(0xFF00E676), RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                Text(versionTag, color = Color(0xFF00E676), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        lines.forEachIndexed { idx, clean ->
            val c = accents[idx % accents.size]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 5.dp).size(7.dp).clip(CircleShape).background(c))
                val colon = clean.indexOf(':')
                if (colon in 1..48) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = c, fontWeight = FontWeight.Bold)) { append(clean.substring(0, colon + 1)) }
                            withStyle(SpanStyle(color = Color(0xFFE6EEFF))) { append(clean.substring(colon + 1)) }
                        },
                        fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f)
                    )
                } else {
                    Text(clean, color = Color(0xFFE6EEFF), fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x28A855F7))
                    .border(1.dp, Color(0xFFA855F7), RoundedCornerShape(50))
                    .clickable { showHistory = true }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = tr("📜 Sejarah Versi", "📜 Version History", "📜 版本记录"),
                    color = Color(0xFFE0C3FC),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (showHistory) {
        val versions = listOf("1.3.73", "1.3.72", "1.3.71", "1.3.70", "1.3.69", "1.3.68", "1.3.67")
        AlertDialog(
            onDismissRequest = { showHistory = false },
            containerColor = Color(0xFF10152C),
            title = {
                Text(
                    text = tr("📜 Sejarah Kemas Kini NetBoost", "📜 NetBoost Version History", "📜 NetBoost 版本历史"),
                    color = Color(0xFF00E5FF),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    versions.forEachIndexed { vIdx, ver ->
                        val vColor = accents[vIdx % accents.size]
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x66080E24))
                                .border(1.dp, vColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("v$ver", color = vColor, fontSize = 12.sp, fontWeight = FontWeight.Black)
                            filterNotesByLang(AppUpdater.notesForVersion(ver)).forEach { pt ->
                                Text("• $pt", color = Color(0xFFE2E8F0), fontSize = 11.sp, lineHeight = 16.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistory = false }) {
                    Text(tr("Tutup", "Close", "关闭"), color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
fun InfoCircleBtn(color: Color, sizeDp: Dp = 26.dp, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(sizeDp).clip(CircleShape).background(color.copy(alpha = 0.22f))
            .border(1.dp, color, CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text("i", color = color, fontSize = 12.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
fun InfoPillTag(label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier = modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.16f))
            .border(1.dp, color, RoundedCornerShape(50)).clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ProGuideDialog(key: String, onDismiss: () -> Unit) {
    val (title, desc, impact, best) = when (key) {
        "mtu" -> listOf(
            "MTU (Maximum Transmission Unit)",
            tr("Menentukan saiz maksimum paket data melalui terowong WireGuard. 1280 paling selamat untuk 4G/5G, 1320 seimbang, 1380 pantas untuk Wi-Fi fiber.", "Sets max packet size for WireGuard. 1280 is safest for 4G/5G mobile data, 1320 is balanced, 1380 is optimal for fiber Wi-Fi."),
            tr("Mengelak paket terpecah dua (fragmentation) yang menyebabkan lag mendadak & jitter tinggi.", "Prevents packet fragmentation that causes sudden lag spikes and high jitter."),
            tr("Guna 1280 untuk 4G/5G atau Shield 2x; MTU Auto / 1380 untuk Wi-Fi rumah.", "Use 1280 for 4G/5G or Shield 2x; MTU Auto / 1380 for home Wi-Fi.")
        )
        "ka" -> listOf(
            "Keepalive (PersistentKeepalive / KA)",
            tr("Menghantar denyutan kecil berkala (15s/25s) agar NAT telco tidak memutuskan sesi terowong ketika rehat singkat.", "Sends periodic keepalive pulses (15s/25s) so carrier NAT keeps the WireGuard tunnel alive."),
            tr("Menghalang ping melompat atau terputus sementara pada rangkaian 4G/5G.", "Prevents reconnect pauses and ping jumps on 4G/5G networks."),
            tr("Guna 15s untuk data mudah alih 4G/5G, 25s untuk Wi-Fi, atau KA Auto.", "Use 15s on 4G/5G mobile data, 25s on Wi-Fi, or KA Auto.")
        )
        "auto_setup" -> listOf(
            tr("Auto-Setup Penuh 1-Klik (WARP + MTU + KA)", "1-Click Full Auto-Setup (WARP + MTU + KA)"),
            tr("Menjana kunci Cloudflare WARP unik, mencari endpoint terpantas, serta menetapkan MTU & Keepalive automatik.", "Generates a unique Cloudflare WARP key, finds the fastest endpoint, and sets optimal MTU & Keepalive."),
            tr("Menyediakan profil terowong sedia pakai tanpa tetapan manual.", "Creates a ready-to-use low-latency tunnel without manual setup."),
            tr("Guna jika konfigurasi kosong atau mahu beralih ke WARP percuma.", "Use when config is empty or switching to free WARP.")
        )
        "auto_mtu" -> listOf(
            tr("Auto-MTU + KA Terpantas (1-Klik)", "Fastest Auto-MTU + KA (1-Click)"),
            tr("Menguji saiz MTU (1280/1320/1380) & Keepalive pada rangkaian semasa dan menyimpan profil paling lancar.", "Probes MTU sizes (1280/1320/1380) & Keepalive on your network and saves the smoothest preset."),
            tr("Mengurangkan fragmentasi paket tanpa perlu teka nilai manual.", "Eliminates packet fragmentation without manual guesswork."),
            tr("Jalankan setiap kali bertukar rangkaian (Wi-Fi ↔ 4G/5G).", "Run whenever switching networks (Wi-Fi ↔ 4G/5G).")
        )
        "burst_p99" -> listOf(
            "Burst-Train P99 + Auto-MTU",
            tr("Menghantar deretan paket ujian pantas bagi mengukur kependaman P99 (lonjakan ping terburuk) sambil menyemak MTU.", "Sends rapid packet bursts to measure 99th-percentile latency (P99 worst-case spikes) while checking MTU."),
            tr("Mengesan jitter tersembunyi yang tidak kelihatan pada bacaan ping purata.", "Exposes hidden jitter spikes invisible in average ping readings."),
            tr("Jalankan sebelum masuk perlawanan Ranked.", "Run before Ranked matches to verify route stability.")
        )
        "warp_scan" -> listOf(
            tr("Auto-Scan Endpoint WARP Terpantas", "Auto-Scan Fastest WARP Endpoint"),
            tr("Mengimbas beberapa IP/port Cloudflare WARP dan menukar Endpoint ke nod ping terendah.", "Scans Cloudflare WARP edge IPs/ports and switches Endpoint to the lowest-ping node."),
            tr("Mempercepat laluan WARP apabila nod asal sesak.", "Improves WARP latency during peak congestion."),
            tr("Untuk profil WARP sahaja (abaikan jika kekal menggunakan VPS persendirian).", "For WARP profiles only (skip when using your private VPS).")
        )
        "rrc_dscp" -> listOf(
            "RRC+DSCP (Anti-Modem Sleep & WMM AC_VO)",
            tr("Mengekalkan modem 4G/5G sentiasa aktif (elak RRC idle sleep) & menanda paket dengan keutamaan DSCP EF.", "Keeps your 4G/5G modem awake (no RRC sleep) while prioritizing packets with DSCP EF (AC_VO)."),
            tr("Menghapuskan kelewatan 40ms–120ms apabila modem terjaga di tengah perlawanan.", "Eliminates 40ms–120ms wake-up lag spikes mid-match."),
            tr("Disarankan AKTIF semasa bermain menggunakan 4G/5G atau Wi-Fi WMM.", "Recommended ON for 4G/5G data or WMM Wi-Fi.")
        )
        "dual_path" -> listOf(
            tr("Auto Dual-Path (Wi-Fi + 5G/4G Kembar)", "Auto Dual-Path (Dual Wi-Fi + 5G/4G)"),
            tr("Memantau Wi-Fi & Data SIM serentak untuk menyediakan laluan sokongan segera bila Wi-Fi merosot.", "Monitors Wi-Fi and cellular simultaneously to keep an instant backup path ready."),
            tr("Mengurangkan risiko skrin reconnecting sewaktu isyarat Wi-Fi goyang.", "Reduces sudden reconnecting screens when Wi-Fi fluctuates."),
            tr("Hidupkan Wi-Fi & Data SIM serentak untuk perlindungan automatik.", "Keep both Wi-Fi and Mobile Data ON for automatic protection.")
        )
        else -> listOf(
            "NetBoost Pro Engine (P99 · RRC · Dual-Path)",
            tr("Suite penalaan lanjutan: ujian kestabilan P99, anti-tidur modem RRC+DSCP, imbasan WARP, Auto-MTU & Dual-Path.", "Advanced tuning suite: P99 spike testing, RRC+DSCP anti-modem sleep, WARP scanner, Auto-MTU & Dual-Path."),
            tr("Menurunkan lonjakan ping ekstrem (P99) dan menstabilkan penghantaran paket.", "Lowers extreme P99 lag spikes and stabilizes packet delivery."),
            tr("Tekan ikon (i) di hujung setiap butang untuk panduan khusus.", "Tap the (i) icon next to any button for dedicated guidance.")
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF10152C),
        title = { Text("ℹ️ $title", color = Color(0xFF00E5FF), fontSize = 15.sp, fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Fungsi & Cara Kerja:", "Function & How It Works:"), color = Color(0xFF00E676), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(desc, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)
                Text(tr("Kesan Kepada Ping / Jitter:", "Impact on Ping / Jitter:"), color = Color(0xFFFFD54F), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(impact, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)
                Text(tr("Bila Sesuai Diaktifkan:", "Best Used When:"), color = Color(0xFF38BDF8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(best, color = Color(0xFFE2E8F0), fontSize = 12.sp, lineHeight = 17.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("Faham", "Got It"), color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold) }
        }
    )
}

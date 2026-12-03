package com.pingboost.app.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val latestVersion: String,
    val downloadUrl: String,
    val hasUpdate: Boolean,
    val error: String? = null,
    val releaseNotes: String = ""
)

object AppUpdater {
    private const val API_URL = "https://api.github.com/repos/tuahwa1990-cpu/PingBoost-Mobile/releases/latest"

    fun getCurrentVersion(context: Context): String = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        (info.versionName ?: "1.0.0").removePrefix("v").trim()
    } catch (_: Exception) {
        "1.0.0"
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val lParts = latest.removePrefix("v").trim().split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val cParts = current.removePrefix("v").trim().split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        if (lParts.isEmpty() || cParts.isEmpty()) {
            return latest.removePrefix("v").trim() != current.removePrefix("v").trim()
        }
        val maxLen = maxOf(lParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val lVal = lParts.getOrElse(i) { 0 }
            val cVal = cParts.getOrElse(i) { 0 }
            if (lVal > cVal) return true
            if (lVal < cVal) return false
        }
        return false
    }

    suspend fun checkLatestRelease(context: Context): UpdateInfo = withContext(Dispatchers.IO) {
        val current = getCurrentVersion(context)
        try {
            val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NetBoost-Updater/$current")
                connectTimeout = 10000
                readTimeout = 10000
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return@withContext UpdateInfo(current, "", false, "HTTP $code", notesForVersion(current))
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").removePrefix("v").trim()
            val notes = json.optString("body", "").trim().ifBlank { notesForVersion(tag) }
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.getJSONObject(i)
                    val name = item.optString("name", "")
                    val url = item.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                        apkUrl = url
                        break
                    }
                }
            }
            val hasNew = tag.isNotBlank() && apkUrl.isNotBlank() && isNewerVersion(tag, current)
            UpdateInfo(tag.ifBlank { current }, apkUrl, hasNew, null, notes)
        } catch (e: Exception) {
            UpdateInfo(current, "", false, e.message ?: "Gagal menyemak kemaskini", notesForVersion(current))
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        downloadUrl: String,
        onProgress: (Int) -> Unit
    ): String? = withContext(Dispatchers.IO) {
        if (downloadUrl.isBlank()) {
            return@withContext "URL muat turun APK kosong"
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                withContext(Dispatchers.Main) {
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
                return@withContext "Benarkan Install unknown apps untuk NetBoost, kemudian tekan Download & Install semula."
            }

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "NetBoost-Updater/${getCurrentVersion(context)}")
                connectTimeout = 15000
                readTimeout = 30000
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return@withContext "Gagal memuat turun APK (HTTP $code)"
            }

            val total = conn.contentLength.coerceAtLeast(1)
            val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updateDir, "NetBoost-update.apk")
            var downloaded = 0L

            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                        withContext(Dispatchers.Main) { onProgress(pct) }
                    }
                    output.flush()
                }
            }
            conn.disconnect()

            if (!apkFile.exists() || apkFile.length() < 1024L) {
                return@withContext "Fail APK yang dimuat turun tidak sah atau kosong"
            }

            withContext(Dispatchers.Main) {
                onProgress(100)
                installApk(context, apkFile)
            }
            null
        } catch (e: Exception) {
            e.message ?: "Gagal memuat turun atau memasang APK"
        }
    }

    private fun installApk(context: Context, apkFile: File) {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun notesForVersion(version: String): String = when (version.removePrefix("v").trim()) {
        "1.3.73" -> com.pingboost.app.util.tr(
            "• Penapis Bahasa Nota Kemas Kini: Nota keluaran GitHub kini mengikut bahasa pilihan (Melayu / English) secara automatik tanpa simbol mentah\n• Butang Kemas Kini Dikemaskan: Kontras teks gelap lebih jelas pada Check for Updates & penjajaran tengah kemas pada Download & Install\n• Kad Mengenai Aplikasi (About This App): Paparan versi, nombor binaan, enjin teras & butang salin info peranti\n• Sejarah Versi & Tab Bawah Kemas: Tambah dialog Sejarah Versi dan pendekkan tab tengah kepada Utama/Home",
            "• Auto-Localized Release Notes: GitHub update notes now automatically follow your selected language (English / Malay) with clean formatting\n• Polished Update Buttons: High-contrast dark text on Check for Updates & centered, balanced Download & Install button\n• About This App Card: Detailed app overview, version/build info, core engines & 1-tap Copy Device Info\n• Version History & Clean Nav Bar: Added Version History viewer and shortened center nav label to Home"
        )
        "1.3.72" -> com.pingboost.app.util.tr(
            "• Baiki Sepanduk Atas Cyber Engine: Penyegerakan bahasa automatik supaya status ribon sentiasa mengikut bahasa pilihan\n• Terjemahan Penuh 77 Baki Teks (10 Fail): Skrin lesen & mesej ralat, tab wilayah (Semua/All), paparan Overlay, status WireGuard, Pro Engine & WARP Auto-Setup",
            "• Cyber Engine Top Ribbon Fix: Automatic language sync so the top status banner always matches your selected language\n• Full 77-String Localization (10 Files): License activation & error dialogs, Regions filter (All/Active Region), Overlay preferences, WireGuard, Pro Engine & WARP Auto-Setup statuses"
        )
        "1.3.71" -> com.pingboost.app.util.tr(
            "• Bahasa Penuh (MS/EN/ZH): Terjemahan lengkap bilah lesen, banner Cyber Engine, tab Utama, Pro Engine & nota kemaskini\n• Kotak Kemaskini Neon Berwarna: Lencana versi & poin fitur berwarna kontras menggantikan teks putih biasa\n• Ikon Info (i) MTU & Pro Engine: Penerangan terperinci untuk MTU, Keepalive, Auto-Setup, Burst-Train P99, WARP Scan, RRC+DSCP & Dual-Path",
            "• Full Localization (MS/EN/ZH): Complete translation across license bar, Cyber Engine banner, Home tab, Pro Engine & update notes\n• Colorful Neon Changelog Box: Version badge & color-coded feature highlights replacing plain white text\n• MTU & Pro Engine (i) Info Icons: Detailed guides for MTU, Keepalive, Auto-Setup, Burst-Train P99, WARP Scan, RRC+DSCP & Dual-Path"
        )
        "1.3.70" -> com.pingboost.app.util.tr(
            "• Butang Info (i) Turbo Master: Ikon info pada hujung setiap pil fungsi dengan dialog penerangan terperinci\n• Rekod Kemaskini Lengkap: Senarai ciri baharu & penambahbaikan terperinci pada skrin Tetapan\n• Nota Release Automatik: Penyelarasan automatik RELEASE_NOTES.md dengan GitHub Release",
            "• Turbo Master (i) Info Buttons: Info icon at the edge of every feature pill with detailed explanation dialogs\n• Full In-App Changelog: Detailed list of new features & improvements in Settings\n• Automated Release Notes: Auto-synced RELEASE_NOTES.md with GitHub Releases"
        )
        "1.3.69" -> com.pingboost.app.util.tr(
            "• UDP Turbo Shield (Shield 2x): Penyamaran trafik QUIC/HTTP3 port UDP 443 + XOR anti-DPI telco\n• Penggandaan 2x UDP: Salinan berganda paket kecil (≤320 bait) dengan penyah-pendua automatik\n• Auto-Probe & Anti-Gelung: Sandaran automatik WireGuard jika port 443 tidak dicapai",
            "• UDP Turbo Shield (Shield 2x): QUIC/HTTP3 UDP 443 mimicry + XOR anti-DPI telco bypass\n• 2x UDP Redundancy: Dual transmission for small game packets (≤320B) with auto-dedup\n• Auto-Probe & Anti-Loop: Smart fallback to WireGuard if port 443 is unreachable"
        )
        "1.3.68" -> com.pingboost.app.util.tr(
            "• 5 Enjin Advance: Seamless Switch, Local DNS Cache (<1ms), URGENT_AUDIO, Thermal Guard & Anti-NAT Rebind",
            "• 5 Advance Engines: Seamless Switch, Local DNS Cache (<1ms), URGENT_AUDIO, Thermal Guard & Anti-NAT Rebind"
        )
        "1.3.67" -> com.pingboost.app.util.tr(
            "• 8 Ciri Low-Latency: Wi-Fi Lock, Instant Failover, Auto-Route, Direct Firewall, Auto-Boost DND & Path MTU",
            "• 8 Low-Latency Features: Wi-Fi Lock, Instant Failover, Auto-Route, Direct Firewall, Auto-Boost DND & Path MTU"
        )
        "1.3.58" -> "• Mod Direct Game Firewall baharu: sekat aplikasi latar belakang (anti-bufferbloat) sambil membiarkan permainan ikut laluan terus telco tanpa penalti ping VPN\n• Suis pantas Direct Firewall vs Terowong VPS/WG terus pada kad 1-Klik Turbo Master Pro"
        "1.3.42" -> "• Tab Utama (VPS/WG) kini di tengah bar navigasi sebagai panel utama (Monitor di sebelah kanan)\n• Latar belakang aurora Cyber Neon lut sinar berwarna-warni di semua 5 panel\n• Reaktor Ping Booster bergerak, osiloskop kestabilan & ribon telemetri hidup"
        "1.3.41" -> "• Panel VPS/WG dijadikan paparan utama sebaik sahaja app dibuka\n• Tema baharu Cyber Neon Luxury berwarna-warni dengan latar aurora bergerak pada semua panel\n• Reaktor Ping Booster HUD berputar, radar sonar & graf gelombang kestabilan langsung ketika aktif"
        "1.3.40" -> "• Ikon aplikasi baharu NetBoost bertema futuristik (Meter Ping Neon + Kilat Turbo + Gelombang Isyarat)\n• Sokongan Adaptive Icon & Themed Icon Android moden"
        "1.3.39" -> "• Sistem Lesen Hardware ID (ECDSA P-256) untuk langganan Bulanan & Tahunan\n• Paparan Hardware ID & butang salin terbina dalam aplikasi + status baki hari lesen"
        "1.3.38" -> "• Baiki Auto-ON Dual-Path: kejutkan laluan Data SIM sekunder secara automatik bila Wi-Fi & Data SIM hidup serentak (tanpa perlu Developer Options)"
        "1.3.37" -> "• Auto-ON Dual-Path secara automatik bila Wi-Fi & Data SIM hidup serentak\n• Auto-Setup Penuh 1-Klik (WARP Unik + Endpoint + Auto-MTU 1280/terpantas + Auto-KA 15s/terpantas)\n• Tambah butang Auto-MTU + KA Terpantas (1-Klik)"
        "1.3.36" -> "• Auto-Setup WARP Unik (1-Klik & automatik pada pemasangan baharu)"
        "1.3.35" -> "• Dual-Stack IPv6 Native WARP Auto-Scan (pintas terjemahan 464XLAT/CGNAT telco)\n• OS Low-Latency Lock (PARTIAL_WAKE_LOCK + WIFI_MODE_FULL_LOW_LATENCY + 450ms cDRX)\n• Penimbal soket 32KB anti-bufferbloat + Arbitrator Direct vs VPS"
        "1.3.34" -> "• Tambah Auto-Scan 18 Endpoint WARP Terpantas + bandingan Direct 5G/4G\n• Naik taraf RRC Warmer kepada Adaptive 5G cDRX Pacing (650ms)"
        "1.3.33" -> "• Baiki isu internet terputus apabila Dual-Path & RRC Warmer diaktifkan\n• Guna pemantauan pasif selamat (NOT_VPN) & buang tanda DSCP yang disekat Data SIM"
        "1.3.32" -> "• Enjin NetBoost Pro: Burst-Train P99 + Auto-MTU Probing\n• Cellular RRC-State Warmer + Penandaan DSCP EF (WMM AC_VO)\n• Mod Dual-Path Wi-Fi + 5G Serentak (serasi pelayan relay Go VPS)"
        "1.3.31" -> "• Kemas kini dalam aplikasi lebih stabil dengan semakan versi, User-Agent, & FileProvider\n• Kad MTU & Keepalive kemas sebaris pada tab VPS/WG"
        "1.3.30" -> "• Baiki ralat kompilasi UI & paparkan butang pilihan MTU / Keepalive pada tab VPS/WG\n• Kemas kini nota perubahan v1.3.30"
        "1.3.29" -> "• Papar kad butang pilihan MTU & Keepalive secara terus pada tab VPS/WG\n• Terapkan nilai MTU & Keepalive pilihan pengguna semasa sambungan aktif"
        "1.3.28" -> "• Tambah Smart Bypass apabila laluan langsung lebih pantas daripada endpoint terowong\n• Pilihan profil MTU & Keepalive manual pada tab VPS/WG untuk Wi-Fi & Data"
        "1.3.27" -> "• Ukur RTT Test Game Route menggunakan UDP probe pantas ke endpoint WireGuard\n• Tambah rekod metrik sesi sambungan & nota kemaskini v1.3.27"
        "1.3.26" -> "• Wi-Fi Low-Latency Lock untuk mengurangkan ping spike semasa gaming\n• Auto-MTU & Smart Keepalive dinamik mengikut rangkaian Wi-Fi / Data"
        "1.3.25" -> "• Multi-server failover automatik untuk endpoint WireGuard sandaran\n• Rekod status gagal alih & nota kemaskini v1.3.25 dalam ruangan update"
        "1.3.24" -> "• Tukar rangkaian pantas (Wi-Fi <-> Data) via NetworkCallback\n• Paparan nota perubahan (Apa yang diupdate) pada ruangan update"
        "1.3.23" -> "• Katalog permainan diperluaskan & sokongan aplikasi tersuai (+ App) dalam Split Tunneling"
        "1.3.22" -> "• Statistik bateri (%), suhu (°C), dan isyarat Wi-Fi / 4G-5G pada Floating Overlay"
        else -> com.pingboost.app.util.tr("• Kemas kini kestabilan dan prestasi NetBoost.", "• NetBoost stability and performance improvements.")
    }
}

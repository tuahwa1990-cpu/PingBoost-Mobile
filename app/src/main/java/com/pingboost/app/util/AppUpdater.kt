package com.pingboost.app.util

import android.content.Context
import android.content.Intent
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
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
    } catch (_: Exception) { "1.0.0" }

    suspend fun checkLatestRelease(context: Context): UpdateInfo = withContext(Dispatchers.IO) {
        val current = getCurrentVersion(context)
        try {
            val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                connectTimeout = 8000
                readTimeout = 8000
            }
            if (conn.responseCode != 200) {
                return@withContext UpdateInfo(current, "", false, "HTTP ${conn.responseCode}", notesForVersion(current))
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").removePrefix("v")
            val notes = json.optString("body", "").trim().ifBlank { notesForVersion(tag) }
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.getJSONObject(i)
                    val name = item.optString("name", "")
                    if (name.endsWith(".apk")) {
                        apkUrl = item.optString("browser_download_url", "")
                        break
                    }
                }
            }
            val hasNew = tag.isNotBlank() && tag != current && apkUrl.isNotBlank()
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
        try {
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
            }
            val total = conn.contentLength.coerceAtLeast(1)
            val apkFile = File(context.cacheDir, "NetBoost-update.apk")
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    var downloaded = 0L
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            withContext(Dispatchers.Main) {
                installApk(context, apkFile)
            }
            null
        } catch (e: Exception) {
            e.message ?: "Gagal memuat turun APK"
        }
    }

    private fun installApk(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun notesForVersion(version: String): String = when (version.removePrefix("v")) {
        "1.3.30" -> "• Baiki ralat kompilasi UI & paparkan butang pilihan MTU / Keepalive pada tab VPS/WG\n• Kemas kini nota perubahan v1.3.30"
        "1.3.29" -> "• Papar kad butang pilihan MTU & Keepalive secara terus pada tab VPS/WG\n• Terapkan nilai MTU & Keepalive pilihan pengguna semasa sambungan aktif"
        "1.3.28" -> "• Tambah Smart Bypass apabila laluan langsung lebih pantas daripada endpoint terowong\n• Pilihan profil MTU & Keepalive manual pada tab VPS/WG untuk Wi-Fi & Data"
        "1.3.27" -> "• Ukur RTT Test Game Route menggunakan UDP probe pantas ke endpoint WireGuard\n• Tambah rekod metrik sesi sambungan & nota kemaskini v1.3.27"
        "1.3.26" -> "• Wi-Fi Low-Latency Lock untuk mengurangkan ping spike semasa gaming\n• Auto-MTU & Smart Keepalive dinamik mengikut rangkaian Wi-Fi / Data"
        "1.3.25" -> "• Multi-server failover automatik untuk endpoint WireGuard sandaran\n• Rekod status gagal alih & nota kemaskini v1.3.25 dalam ruangan update"
        "1.3.24" -> "• Tukar rangkaian pantas (Wi-Fi <-> Data) via NetworkCallback\n• Paparan nota perubahan (Apa yang diupdate) pada ruangan update"
        "1.3.23" -> "• Katalog permainan diperluaskan & sokongan aplikasi tersuai (+ App) dalam Split Tunneling"
        "1.3.22" -> "• Statistik bateri (%), suhu (°C), dan isyarat Wi-Fi / 4G-5G pada Floating Overlay"
        else -> "• Kemas kini kestabilan dan prestasi NetBoost."
    }
}

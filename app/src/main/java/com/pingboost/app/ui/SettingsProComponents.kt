package com.pingboost.app.ui

import com.pingboost.app.util.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.license.LicenseManager

@Composable
fun SettingsLicenseDeviceCard() {
    val ctx = LocalContext.current
    val status = remember { LicenseManager.getLicenseStatus(ctx) }
    var copied by remember { mutableStateOf(false) }

    val deviceModel = remember {
        val m = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val d = Build.MODEL
        if (d.startsWith(m, ignoreCase = true)) d else "$m $d"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xD8141036), Color(0xD8211244), Color(0xD80A233A))
                )
            )
            .border(
                1.4.dp,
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
            Text(
                text = tr("PROFIL LESEN & PERANTI", "LICENSE & DEVICE PROFILE"),
                color = Color(0xFF00E5FF),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = tr("${status.planLabel} · Baki ${status.daysRemaining}h", "${status.planLabel} · ${status.daysRemaining}d left"),
                color = Color(0xFF00E676),
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x77080518))
                .border(0.9.dp, Color(0x558B5CF6), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Hardware ID", color = Color(0xFFAFA2D4), fontSize = 10.sp)
                Text(
                    text = status.hardwareId,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x3300E5FF))
                    .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(50))
                    .clickable {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("NetBoost Hardware ID", status.hardwareId))
                        copied = true
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (copied) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) Color(0xFF00E676) else Color(0xFF00E5FF),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (copied) tr("Disalin", "Copied") else tr("Salin", "Copy"),
                    color = if (copied) Color(0xFF00E676) else Color(0xFF00E5FF),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsMiniInfo(tr("Peranti", "Device"), deviceModel, Color(0xFFDCD3F5), Modifier.weight(1.3f))
            SettingsMiniInfo("Android", "v${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})", Color(0xFF00E5FF), Modifier.weight(1f))
        }
    }
}

@Composable
fun SettingsSystemBoostCard() {
    val ctx = LocalContext.current
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    var batteryIgnored by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            } else true
        )
    }
    var actionMsg by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xCC141034))
            .border(
                1.2.dp,
                Brush.horizontalGradient(listOf(Color(0xFFA855F7), Color(0xFF00E5FF), Color(0xFF00E676))),
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = tr("PENGOPTIMUMAN SISTEM & ANTI-KILL", "SYSTEM OPTIMIZATION & ANTI-KILL"),
            color = Color(0xFF00E5FF),
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )

        SettingsActionRow(
            icon = Icons.Default.BatteryChargingFull,
            iconTint = if (batteryIgnored) Color(0xFF00E676) else Color(0xFFFFD600),
            title = tr("Bebas Sekatan Bateri (Latar Belakang)", "Unrestricted Battery (Background)"),
            subtitle = if (batteryIgnored) tr("Aktif · VPS/WG tidak dimatikan oleh sistem", "Active · VPS/WG won't be killed by system") else tr("Ketuk untuk elak Android menutup VPS semasa bermain", "Tap to prevent Android from closing VPS while gaming"),
            badgeText = if (batteryIgnored) tr("AKTIF", "ACTIVE") else tr("TETAPKAN", "SET"),
            badgeColor = if (batteryIgnored) Color(0xFF00E676) else Color(0xFFFFD600),
            onClick = {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        ctx.startActivity(intent)
                        batteryIgnored = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
                        actionMsg = tr("Pilih NetBoost -> Unrestricted / Tidak Dihadkan.", "Select NetBoost -> Unrestricted.")
                    }
                } catch (_: Exception) {
                    actionMsg = tr("Buka Tetapan -> Aplikasi -> NetBoost -> Bateri -> Unrestricted.", "Open Settings -> Apps -> NetBoost -> Battery -> Unrestricted.")
                }
            }
        )

        SettingsActionRow(
            icon = Icons.Default.VpnKey,
            iconTint = Color(0xFF00E5FF),
            title = tr("Tetapan VPN Sistem (Always-On)", "System VPN Settings (Always-On)"),
            subtitle = tr("Kunci sambungan WireGuard NetBoost supaya kekal hidup", "Lock NetBoost WireGuard connection to stay active"),
            badgeText = tr("BUKA", "OPEN"),
            badgeColor = Color(0xFF00E5FF),
            onClick = {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    actionMsg = tr("Tidak dapat membuka Tetapan VPN secara terus.", "Unable to open VPN Settings directly.")
                }
            }
        )

        SettingsActionRow(
            icon = Icons.Default.SettingsEthernet,
            iconTint = Color(0xFFA855F7),
            title = tr("Tetapan Rangkaian & Private DNS", "Network & Private DNS Settings"),
            subtitle = tr("Semak sambungan Wi-Fi / 5G atau Private DNS peranti", "Check Wi-Fi / 5G connection or device Private DNS"),
            badgeText = tr("BUKA", "OPEN"),
            badgeColor = Color(0xFFA855F7),
            onClick = {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    actionMsg = tr("Tidak dapat membuka Tetapan Rangkaian.", "Unable to open Network Settings.")
                }
            }
        )

        SettingsActionRow(
            icon = Icons.Default.DeleteSweep,
            iconTint = Color(0xFFFF1E8A),
            title = tr("Kosongkan Cache Aplikasi", "Clear App Cache"),
            subtitle = tr("Buang fail sementara tanpa memadam lesen atau konfigurasi", "Remove temporary files without deleting license or config"),
            badgeText = tr("BERSIH", "CLEAN"),
            badgeColor = Color(0xFFFF1E8A),
            onClick = {
                try {
                    ctx.cacheDir?.deleteRecursively()
                    ctx.externalCacheDir?.deleteRecursively()
                    actionMsg = tr("Cache NetBoost berjaya dibersihkan.", "NetBoost cache cleared successfully.")
                } catch (_: Exception) {
                    actionMsg = tr("Cache sudah bersih.", "Cache is already clean.")
                }
            }
        )

        if (actionMsg.isNotEmpty()) {
            Text(actionMsg, color = Color(0xFF00E676), fontSize = 11.sp)
        }
    }
}

@Composable
fun SettingsDataResetCard() {
    val ctx = LocalContext.current
    var feedback by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xCC141034))
            .border(1.1.dp, Color(0x66FFD600), RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = tr("PENGURUSAN KATALOG & DATA", "CATALOG & DATA MANAGEMENT"),
            color = Color(0xFFFFD600),
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = tr("Pulihkan semua permainan dan wilayah yang pernah dibuang kepada senarai asal.", "Restore all previously removed games and regions to default."),
            color = Color(0xFFCBBEE6),
            fontSize = 11.sp
        )
        Button(
            onClick = {
                GameCatalogStore.restoreAll(ctx)
                RegionCatalogStore.restoreAll(ctx)
                feedback = tr("Semua senarai Game & Wilayah telah dipulihkan.", "All Game & Region lists have been restored.")
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2B2058)),
            shape = RoundedCornerShape(50)
        ) {
            Icon(Icons.Default.Refresh, null, tint = Color(0xFFFFD600), modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(tr("Pulih Semua Game & Wilayah", "Restore All Games & Regions"), color = Color(0xFFFFD600), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        }
        if (feedback.isNotEmpty()) {
            Text(feedback, color = Color(0xFF00E676), fontSize = 11.sp)
        }
    }
}

@Composable
fun SettingsAboutCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x99100C28))
            .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Security, null, tint = Color(0xFF00E5FF), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text("NetBoost Cyber Engine Pro", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                text = tr("WireGuard VPS • RRC+DSCP • Auto Dual-Path • Lesen ECDSA P-256", "WireGuard VPS • RRC+DSCP • Auto Dual-Path • ECDSA P-256 License"),
                color = Color(0xFFAFA2D4),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun SettingsMiniInfo(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x66080518))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color(0xFFAFA2D4), fontSize = 9.sp)
        Text(value, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x7709061B))
            .border(0.8.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = iconTint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color(0xFFAFA2D4), fontSize = 10.sp, maxLines = 2)
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(badgeColor.copy(alpha = 0.18f))
                .border(0.9.dp, badgeColor, RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(badgeText, color = badgeColor, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
        }
    }
}


@Composable
fun SettingsAppearanceCard() {
    val ctx = LocalContext.current
    AppAppearanceStore.init(ctx)
    val activeThemeId = AppAppearanceStore.themeId
    val activeFontId = AppAppearanceStore.fontId
    val activeScaleId = AppAppearanceStore.scaleId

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
                Brush.horizontalGradient(listOf(AppAppearanceStore.activeTheme.accent, Color(0xFFA855F7), Color(0xFFFF1E8A))),
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = tr("TEMA & GAYA TULISAN", "THEME & FONT STYLE"),
            color = AppAppearanceStore.activeTheme.accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )

        // Pilihan Tema Warna (5 Tema)
        Text(tr("Pilih Tema Latar & Aksen", "Choose Background & Accent Theme"), color = Color(0xFFDCD3F5), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AppAppearanceStore.themes.take(3).forEach { t ->
                val sel = t.id == activeThemeId
                ThemeChipButton(
                    label = t.label,
                    dotColor = t.accent,
                    selected = sel,
                    modifier = Modifier.weight(1f),
                    onClick = { AppAppearanceStore.setTheme(ctx, t.id) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AppAppearanceStore.themes.drop(3).forEach { t ->
                val sel = t.id == activeThemeId
                ThemeChipButton(
                    label = t.label,
                    dotColor = t.accent,
                    selected = sel,
                    modifier = Modifier.weight(1f),
                    onClick = { AppAppearanceStore.setTheme(ctx, t.id) }
                )
            }
        }

        // Pilihan Gaya Tulisan
        Text(tr("Gaya Tulisan (Font)", "Font Style"), color = Color(0xFFDCD3F5), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("sans" to tr("Moden", "Modern"), "mono" to tr("Siber", "Cyber"), "serif" to tr("Klasik", "Classic")).forEach { (id, lbl) ->
                val sel = id == activeFontId
                SimpleOptionPill(
                    label = lbl,
                    selected = sel,
                    accent = AppAppearanceStore.activeTheme.accent,
                    modifier = Modifier.weight(1f),
                    onClick = { AppAppearanceStore.setFont(ctx, id) }
                )
            }
        }

        // Pilihan Saiz Tulisan
        Text(tr("Saiz Tulisan", "Font Size"), color = Color(0xFFDCD3F5), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("small" to tr("Kecil", "Small"), "normal" to "Normal", "large" to tr("Besar", "Large")).forEach { (id, lbl) ->
                val sel = id == activeScaleId
                SimpleOptionPill(
                    label = lbl,
                    selected = sel,
                    accent = Color(0xFF00E676),
                    modifier = Modifier.weight(1f),
                    onClick = { AppAppearanceStore.setScale(ctx, id) }
                )
            }
        }
    }
}

@Composable
private fun ThemeChipButton(
    label: String,
    dotColor: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) dotColor.copy(alpha = 0.22f) else Color(0x7709061B))
            .border(
                width = if (selected) 1.4.dp else 0.8.dp,
                color = if (selected) dotColor else Color(0x558B5CF6),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFCBBEE6),
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SimpleOptionPill(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) accent.copy(alpha = 0.22f) else Color(0x7709061B))
            .border(
                width = if (selected) 1.3.dp else 0.8.dp,
                color = if (selected) accent else Color(0x558B5CF6),
                shape = RoundedCornerShape(50)
            )
            .clickable { onClick() }
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFCBBEE6),
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
        )
    }
}

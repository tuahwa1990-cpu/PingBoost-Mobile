package com.pingboost.app.license

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.ui.CyberLiveBackdrop
import com.pingboost.app.ui.CyberLivePulseRibbon
import com.pingboost.app.ui.CyberSpectrumLine
import com.pingboost.app.ui.MiniCyberEqualizer
import com.pingboost.app.ui.rememberLiveBoostSnapshot

private val CardGlass = Color(0xCC161032)
private val AccentCyanUi = Color(0xFF00E5FF)
private val AccentGreenUi = Color(0xFF00E676)
private val AccentPurpleUi = Color(0xFF8B5CF6)
private val AccentPinkUi = Color(0xFFFF1E8A)
private val AccentRedUi = Color(0xFFFF5252)
private val TextMutedUi = Color(0xFFD2C7EE)

@Composable
fun LicenseGateWrapper(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf(LicenseManager.getLicenseStatus(ctx)) }
    var showLicenseModal by remember { mutableStateOf(false) }
    com.pingboost.app.ui.AppAppearanceStore.init(ctx)
    val liveSnap = rememberLiveBoostSnapshot()

    LaunchedEffect(Unit) {
        LicenseManager.syncNetworkTime(ctx)
        status = LicenseManager.getLicenseStatus(ctx)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Latar aurora bergerak warna-warni di belakang SEMUA tab
        CyberLiveBackdrop(boostActive = liveSnap.anyEngineActive)

        if (!status.isValid) {
            LicenseActivationFullScreen(
                status = status,
                onActivated = { newStatus -> status = newStatus }
            )
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color(0xEB150C33),
                                    Color(0xEB231144),
                                    Color(0xEB0E1E3B)
                                )
                            )
                        )
                        .clickable { showLicenseModal = true }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MiniCyberEqualizer(active = liveSnap.anyEngineActive)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${status.planLabel} · ${com.pingboost.app.util.tr("Baki", "Left", "剩余")} ${status.daysRemaining}${com.pingboost.app.util.tr("h", "d", "天")} (${status.expiryDateText})",
                            color = AccentGreenUi,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = com.pingboost.app.util.tr("ID / Lesen", "ID / License", "ID / 许可"),
                        color = AccentCyanUi,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                }
                CyberSpectrumLine(active = liveSnap.anyEngineActive)
                CyberLivePulseRibbon(snap = liveSnap)
                val curDensity = androidx.compose.ui.platform.LocalDensity.current
                val customDensity = androidx.compose.ui.unit.Density(
                    density = curDensity.density,
                    fontScale = curDensity.fontScale * com.pingboost.app.ui.AppAppearanceStore.activeFontScale
                )
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides customDensity
                ) {
                    androidx.compose.material3.ProvideTextStyle(
                        value = androidx.compose.material3.LocalTextStyle.current.copy(
                            fontFamily = com.pingboost.app.ui.AppAppearanceStore.activeFontFamily
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            content()
                        }
                    }
                }
            }

            if (showLicenseModal) {
                LicenseManageOverlay(
                    status = status,
                    onDismiss = { showLicenseModal = false },
                    onUpdated = { newStatus ->
                        status = newStatus
                        showLicenseModal = false
                    }
                )
            }
        }
    }
}

@Composable
private fun LicenseActivationFullScreen(
    status: LicenseStatus,
    onActivated: (LicenseStatus) -> Unit
) {
    val ctx = LocalContext.current
    var keyInput by remember { mutableStateOf("") }
    var feedbackMsg by remember { mutableStateOf(status.errorMessage) }
    var isError by remember { mutableStateOf(status.errorMessage.isNotEmpty()) }
    var copiedMsg by remember { mutableStateOf("") }

    val cyberBorder = Brush.linearGradient(
        listOf(AccentCyanUi, AccentPurpleUi, AccentPinkUi, AccentGreenUi)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = "NETBOOST PRO",
            color = AccentCyanUi,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = com.pingboost.app.util.tr("Aktivasi Lesen", "License Activation"),
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = com.pingboost.app.util.tr("Hantar Hardware ID di bawah kepada penjual untuk mendapatkan kunci lesen Bulanan atau Tahunan.", "Send the Hardware ID below to the seller to obtain your Monthly or Yearly license key."),
            color = TextMutedUi,
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(18.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CardGlass, RoundedCornerShape(16.dp))
                .border(1.4.dp, cyberBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "HARDWARE ID TELEFON ANDA",
                color = AccentCyanUi,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = status.hardwareId,
                color = AccentGreenUi,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("NetBoost Hardware ID", status.hardwareId))
                    copiedMsg = com.pingboost.app.util.tr("Hardware ID disalin! Hantar kepada penjual sekarang.", "Hardware ID copied! Send it to the seller now.")
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(AccentPurpleUi)
            ) {
                Text(
                    text = com.pingboost.app.util.tr("Salin Hardware ID", "Copy Hardware ID"),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (copiedMsg.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = copiedMsg, color = AccentGreenUi, fontSize = 11.sp)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CardGlass, RoundedCornerShape(16.dp))
                .border(1.4.dp, cyberBorder, RoundedCornerShape(16.dp))
                .padding(16.dp)
        ) {
            Text(
                text = com.pingboost.app.util.tr("AKTIFKAN LESEN", "ACTIVATE LICENSE"),
                color = AccentPinkUi,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xAA0A0718), RoundedCornerShape(10.dp))
                    .border(1.dp, AccentPurpleUi.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                if (keyInput.isEmpty()) {
                    Text(
                        text = com.pingboost.app.util.tr("Tampal kunci lesen (bermula NB1-...) di sini", "Paste license key (starts with NB1-...) here"),
                        color = Color(0xFF7D6F9B),
                        fontSize = 12.sp
                    )
                }
                BasicTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    cursorBrush = SolidColor(AccentCyanUi),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                        if (clip.isNotBlank()) {
                            keyInput = clip.trim()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(Color(0xFF2D2152))
                ) {
                    Text(com.pingboost.app.util.tr("Tampal", "Paste"), color = AccentCyanUi, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = {
                        val res = LicenseManager.activateLicense(ctx, keyInput)
                        if (res.isValid) {
                            onActivated(res)
                        } else {
                            feedbackMsg = res.errorMessage
                            isError = true
                        }
                    },
                    modifier = Modifier.weight(1.6f),
                    colors = ButtonDefaults.buttonColors(AccentGreenUi)
                ) {
                    Text(
                        com.pingboost.app.util.tr("Aktifkan Lesen", "Activate License"),
                        color = Color.Black,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            if (feedbackMsg.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = feedbackMsg,
                    color = if (isError) AccentRedUi else AccentGreenUi,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun LicenseManageOverlay(
    status: LicenseStatus,
    onDismiss: () -> Unit,
    onUpdated: (LicenseStatus) -> Unit
) {
    val ctx = LocalContext.current
    var newKey by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val cyberBorder = Brush.linearGradient(listOf(AccentCyanUi, AccentPurpleUi, AccentPinkUi, AccentGreenUi))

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
                .background(Color(0xF0150F32), RoundedCornerShape(18.dp))
                .border(1.5.dp, cyberBorder, RoundedCornerShape(18.dp))
                .clickable(enabled = false) {}
                .padding(16.dp)
        ) {
            Text(
                text = com.pingboost.app.util.tr("Maklumat Lesen NetBoost", "NetBoost License Info"),
                color = AccentCyanUi,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text("Hardware ID: ${status.hardwareId}", color = AccentGreenUi, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            Text(com.pingboost.app.util.tr("Pelan Aktif: ${status.planLabel}", "Active Plan: ${status.planLabel}"), color = Color.White, fontSize = 12.sp)
            Text(com.pingboost.app.util.tr("Tamat Tempoh: ${status.expiryDateText} (Baki ${status.daysRemaining} hari)", "Expires: ${status.expiryDateText} (${status.daysRemaining} days left)"), color = TextMutedUi, fontSize = 12.sp)

            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("NetBoost Hardware ID", status.hardwareId))
                    msg = "Hardware ID disalin ke papan klip."
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(AccentPurpleUi)
            ) {
                Text(com.pingboost.app.util.tr("Salin Hardware ID", "Copy Hardware ID"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(com.pingboost.app.util.tr("Perbaharui / Tukar Kunci Lesen:", "Renew / Change License Key:"), color = TextMutedUi, fontSize = 11.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xAA0A0718), RoundedCornerShape(8.dp))
                    .border(1.dp, AccentPurpleUi.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(10.dp)
            ) {
                if (newKey.isEmpty()) {
                    Text(com.pingboost.app.util.tr("Tampal kunci lesen baharu (NB1-...)", "Paste new license key (NB1-...)"), color = Color(0xFF7D6F9B), fontSize = 11.sp)
                }
                BasicTextField(
                    value = newKey,
                    onValueChange = { newKey = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(AccentCyanUi),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { onDismiss() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(Color(0xFF2D2152))
                ) {
                    Text(com.pingboost.app.util.tr("Tutup", "Close"), color = Color.White, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        val res = LicenseManager.activateLicense(ctx, newKey)
                        if (res.isValid) {
                            onUpdated(res)
                        } else {
                            msg = res.errorMessage
                        }
                    },
                    modifier = Modifier.weight(1.3f),
                    colors = ButtonDefaults.buttonColors(AccentGreenUi)
                ) {
                    Text("Aktifkan", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
            }

            if (msg.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(msg, color = AccentGreenUi, fontSize = 11.sp)
            }
        }
    }
}

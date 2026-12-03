package com.pingboost.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object OverlayDisplayPrefs {
    private const val PREF = "netboost_overlay_prefs"
    private var loaded = false

    var showPingJitter by mutableStateOf(true)
        private set
    var showTemp by mutableStateOf(false)
        private set
    var showBattery by mutableStateOf(false)
        private set
    var showSignal by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        showPingJitter = p.getBoolean("show_ping_jitter", true)
        showTemp = p.getBoolean("show_temp", false)
        showBattery = p.getBoolean("show_battery", false)
        showSignal = p.getBoolean("show_signal", false)
    }

    fun setOption(context: Context, key: String, value: Boolean) {
        init(context)
        when (key) {
            "ping" -> showPingJitter = value
            "temp" -> showTemp = value
            "battery" -> showBattery = value
            "signal" -> showSignal = value
        }
        val prefKey = when (key) {
            "ping" -> "show_ping_jitter"
            "temp" -> "show_temp"
            "battery" -> "show_battery"
            else -> "show_signal"
        }
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(prefKey, value).apply()
    }
}

@Composable
fun OverlayMetricSelectorRow() {
    val ctx = LocalContext.current
    OverlayDisplayPrefs.init(ctx)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x66080518))
            .border(0.8.dp, Color(0x448B5CF6), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = com.pingboost.app.util.tr("PILIH PAPARAN OVERLAY (JIMAT RUANG SKRIN)", "CHOOSE OVERLAY DISPLAY (SAVE SCREEN SPACE)"),
            color = Color(0xFF00E5FF),
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OverlayChip("Ping & Jitter", OverlayDisplayPrefs.showPingJitter, Color(0xFF00E676), Modifier.weight(1f)) {
                OverlayDisplayPrefs.setOption(ctx, "ping", !OverlayDisplayPrefs.showPingJitter)
            }
            OverlayChip(com.pingboost.app.util.tr("Suhu", "Temp"), OverlayDisplayPrefs.showTemp, Color(0xFFFFD600), Modifier.weight(1f)) {
                OverlayDisplayPrefs.setOption(ctx, "temp", !OverlayDisplayPrefs.showTemp)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OverlayChip(com.pingboost.app.util.tr("Bateri", "Battery"), OverlayDisplayPrefs.showBattery, Color(0xFF00E5FF), Modifier.weight(1f)) {
                OverlayDisplayPrefs.setOption(ctx, "battery", !OverlayDisplayPrefs.showBattery)
            }
            OverlayChip(com.pingboost.app.util.tr("Isyarat", "Signal"), OverlayDisplayPrefs.showSignal, Color(0xFFFF1E8A), Modifier.weight(1f)) {
                OverlayDisplayPrefs.setOption(ctx, "signal", !OverlayDisplayPrefs.showSignal)
            }
        }
    }
}

@Composable
private fun OverlayChip(
    label: String,
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) color.copy(alpha = 0.22f) else Color(0x6609061B))
            .border(
                width = if (active) 1.2.dp else 0.8.dp,
                color = if (active) color else Color(0x448B5CF6),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .width(7.dp)
                .padding(vertical = 3.dp)
                .clip(RoundedCornerShape(50))
                .background(if (active) color else Color(0x66AFA2D4))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = if (active) Color.White else Color(0xFFAFA2D4),
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold
        )
    }
}

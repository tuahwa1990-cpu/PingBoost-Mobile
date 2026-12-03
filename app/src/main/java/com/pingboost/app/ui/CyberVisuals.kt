package com.pingboost.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pingboost.app.net.NetBoostProEngine
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class LiveBoostSnapshot(
    val vpnActive: Boolean = false,
    val rrcActive: Boolean = false,
    val dualActive: Boolean = false
) {
    val anyEngineActive: Boolean get() = vpnActive || rrcActive || dualActive
}

fun checkVpnTunnelActive(context: Context): Boolean {
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        networks.any { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    } catch (_: Exception) {
        false
    }
}

@Composable
fun rememberLiveBoostSnapshot(): LiveBoostSnapshot {
    val ctx = LocalContext.current
    var snap by remember {
        mutableStateOf(
            LiveBoostSnapshot(
                vpnActive = checkVpnTunnelActive(ctx),
                rrcActive = NetBoostProEngine.isRrcWarmerActive(),
                dualActive = NetBoostProEngine.isDualPathActive()
            )
        )
    }
    LaunchedEffect(Unit) {
        while (true) {
            snap = LiveBoostSnapshot(
                vpnActive = checkVpnTunnelActive(ctx),
                rrcActive = NetBoostProEngine.isRrcWarmerActive(),
                dualActive = NetBoostProEngine.isDualPathActive()
            )
            delay(1000L)
        }
    }
    return snap
}

@Composable
fun CyberLiveBackdrop(
    boostActive: Boolean,
    modifier: Modifier = Modifier
) {
    val inf = rememberInfiniteTransition()
    val orbit by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 10000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val stream by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val pulse by inf.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        )
    )

    val theme = AppAppearanceStore.activeTheme
    val glowGain = if (boostActive) 1.45f else 1.05f

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = theme.bgColors
                )
            )
    ) {
        val w = size.width
        val h = size.height
        val speedAngle = if (boostActive) orbit * 2f else orbit

        // Aurora 1: Sian Elektrik
        val c1 = Offset(
            x = w * (0.20f + 0.18f * cos(speedAngle.toDouble()).toFloat()),
            y = h * (0.14f + 0.09f * sin(speedAngle.toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    theme.aurora1.copy(alpha = (0.30f * glowGain * pulse).coerceAtMost(0.52f)),
                    Color.Transparent
                ),
                center = c1,
                radius = w * 0.78f
            ),
            radius = w * 0.78f,
            center = c1
        )

        // Aurora 2: Magenta / Crimson Neon
        val c2 = Offset(
            x = w * (0.84f + 0.14f * sin((speedAngle + 1.3f).toDouble()).toFloat()),
            y = h * (0.32f + 0.12f * cos((speedAngle + 1.3f).toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    theme.aurora2.copy(alpha = (0.28f * glowGain).coerceAtMost(0.48f)),
                    Color.Transparent
                ),
                center = c2,
                radius = w * 0.74f
            ),
            radius = w * 0.74f,
            center = c2
        )

        // Aurora 3: Ungu Elektrik Mewah
        val c3 = Offset(
            x = w * (0.24f + 0.18f * sin((speedAngle + 2.9f).toDouble()).toFloat()),
            y = h * (0.68f + 0.10f * cos((speedAngle + 2.9f).toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    theme.aurora3.copy(alpha = (0.32f * glowGain * pulse).coerceAtMost(0.50f)),
                    Color.Transparent
                ),
                center = c3,
                radius = w * 0.80f
            ),
            radius = w * 0.80f,
            center = c3
        )

        // Aurora 4: Hijau Zamrud (Aktif) / Emas Siber (Sedia)
        val c4 = Offset(
            x = w * (0.80f + 0.14f * cos((speedAngle + 4.4f).toDouble()).toFloat()),
            y = h * (0.82f + 0.08f * sin((speedAngle + 4.4f).toDouble()).toFloat())
        )
        val c4Color = if (boostActive) theme.aurora4 else theme.accent
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    c4Color.copy(alpha = (0.26f * glowGain).coerceAtMost(0.46f)),
                    Color.Transparent
                ),
                center = c4,
                radius = w * 0.70f
            ),
            radius = w * 0.70f,
            center = c4
        )

        // Grid futuristik halus
        val gridAlpha = if (boostActive) 0.09f else 0.045f
        val stepX = w / 6f
        var gx = stepX
        while (gx < w) {
            drawLine(
                color = Color(0xFF00E5FF).copy(alpha = gridAlpha),
                start = Offset(gx, 0f),
                end = Offset(gx, h),
                strokeWidth = 1f
            )
            gx += stepX
        }
        val stepY = h / 12f
        var gy = stepY
        while (gy < h) {
            drawLine(
                color = Color(0xFFA855F7).copy(alpha = gridAlpha * 0.8f),
                start = Offset(0f, gy),
                end = Offset(w, gy),
                strokeWidth = 1f
            )
            gy += stepY
        }

        // Zarah kelajuan neon meluncur naik (pecut 2x bila aktif)
        val particleColors = listOf(
            Color(0xFF00E5FF),
            Color(0xFF00E676),
            Color(0xFFFF2E93),
            Color(0xFFA855F7),
            Color(0xFFFFD600)
        )
        val count = if (boostActive) 22 else 12
        for (i in 0 until count) {
            val seed = (i * 0.163f) % 1f
            val xPos = w * ((i * 0.213f + 0.05f) % 0.92f + 0.04f)
            val progress = (stream * (if (boostActive) 2f else 1f) + seed) % 1f
            val yPos = h * (1f - progress)
            val pColor = particleColors[i % particleColors.size]
            val trailLen = if (boostActive) 44f else 20f
            drawLine(
                brush = Brush.verticalGradient(
                    colors = listOf(pColor.copy(alpha = 0.8f), Color.Transparent),
                    startY = yPos,
                    endY = yPos + trailLen
                ),
                start = Offset(xPos, yPos),
                end = Offset(xPos, yPos + trailLen),
                strokeWidth = if (boostActive) 3.6f else 2.2f,
                cap = StrokeCap.Round
            )
            drawCircle(
                color = pColor.copy(alpha = 0.95f),
                radius = if (boostActive) 3.5f else 2.3f,
                center = Offset(xPos, yPos)
            )
        }
    }
}

@Composable
fun CyberSpectrumLine(active: Boolean, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition()
    val shift by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1600 else 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.8.dp)
    ) {
        val w = size.width
        val xShift = shift * w
        val colors = listOf(
            Color(0xFF00E5FF),
            Color(0xFF8B5CF6),
            Color(0xFFFF1E8A),
            Color(0xFFFFD600),
            Color(0xFF00E676),
            Color(0xFF00E5FF)
        )
        drawRect(
            brush = Brush.linearGradient(
                colors = colors,
                start = Offset(xShift - w, 0f),
                end = Offset(xShift + w, 0f)
            )
        )
    }
}

@Composable
fun MiniCyberEqualizer(active: Boolean) {
    val inf = rememberInfiniteTransition()
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 850 else 2100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val barColors = listOf(
        Color(0xFF00E5FF),
        Color(0xFF00E676),
        Color(0xFFA855F7),
        Color(0xFFFF2E93),
        Color(0xFFFFD600)
    )
    Canvas(modifier = Modifier.width(26.dp).height(14.dp)) {
        val bw = size.width / 9f
        for (i in 0 until 5) {
            val wave = ((sin((phase + i * 1.15f).toDouble()) + 1.0) / 2.0).toFloat()
            val hFrac = if (active) (0.28f + 0.72f * wave) else (0.22f + 0.35f * wave)
            val bh = size.height * hFrac
            val x = i * bw * 1.85f + bw * 0.4f
            drawLine(
                color = barColors[i],
                start = Offset(x, size.height),
                end = Offset(x, size.height - bh),
                strokeWidth = bw * 1.2f,
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * Ribon telemetri animasi bergerak di bahagian atas SEMUA panel aplikasi.
 */
@Composable
fun CyberLivePulseRibbon(snap: LiveBoostSnapshot) {
    val langSyncTick = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(80L)
        langSyncTick.intValue = 1
    }
    checkNotNull(com.pingboost.app.util.currentAppLang.takeIf { langSyncTick.intValue >= 0 })
    val active = snap.vpnActive
    val engineOn = snap.anyEngineActive
    val inf = rememberInfiniteTransition()
    val scan by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1500 else 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    val label = when {
        active && snap.dualActive -> com.pingboost.app.util.tr("TURBO BOOST AKTIF · DUAL-PATH + RRC 450ms", "TURBO BOOST ACTIVE · DUAL-PATH + RRC 450ms")
        active && snap.rrcActive -> com.pingboost.app.util.tr("TURBO BOOST AKTIF · PING & RRC DIKUNCI", "TURBO BOOST ACTIVE · PING & RRC LOCKED")
        active -> com.pingboost.app.util.tr("TEROWONG VPS/WG AKTIF · PING STABIL", "VPS/WG TUNNEL ACTIVE · PING STABILIZED")
        engineOn -> com.pingboost.app.util.tr("ENJIN PRO SEDIA · MOD ANTI-SLEEP AKTIF", "PRO ENGINE READY · ANTI-SLEEP MODE ACTIVE")
        else -> com.pingboost.app.util.tr("NETBOOST CYBER ENGINE · MOD PRESTASI TINGGI", "NETBOOST CYBER ENGINE · HIGH PERFORMANCE MODE")
    }
    val accent = when {
        active -> Color(0xFF00E676)
        engineOn -> Color(0xFF00E5FF)
        else -> Color(0xFFFFD600)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .background(Color(0xAA0C0820))
    ) {
        // Cahaya imbasan laser neon merentasi ribon
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = scan * (w + 180f) - 90f
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = if (active) 0.32f else 0.18f),
                        Color(0xFF00E5FF).copy(alpha = if (active) 0.25f else 0.12f),
                        Color.Transparent
                    ),
                    startX = cx - 90f,
                    endX = cx + 90f
                ),
                size = Size(w, h)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = label,
                    color = accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
            Text(
                text = if (active) "LIVE" else "PRO",
                color = if (active) Color(0xFF00E5FF) else Color(0xFFFF2E93),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

/**
 * Kad Hero Reaktor Booster Ping bergerak di bahagian atas Panel Utama (VPS/WG).
 */
@Composable
fun CyberBoostHeroCard(modifier: Modifier = Modifier) {
    val snap = rememberLiveBoostSnapshot()
    val active = snap.vpnActive
    val engineOn = snap.anyEngineActive

    val inf = rememberInfiniteTransition()
    val spinFast by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val spinSlow by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val radarRipple by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    val borderBrush = Brush.linearGradient(
        colors = if (active) {
            listOf(
                Color(0xFF00E676),
                Color(0xFF00E5FF),
                Color(0xFFA855F7),
                Color(0xFFFFD600),
                Color(0xFFFF1E8A),
                Color(0xFF00E676)
            )
        } else {
            listOf(
                Color(0xFF00E5FF),
                Color(0xFF8B5CF6),
                Color(0xFFFF1E8A),
                Color(0xFFFFB300),
                Color(0xFF00E5FF)
            )
        },
        start = Offset(radarRipple * 420f, 0f),
        end = Offset(radarRipple * 420f + 520f, 260f)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xD6150E36),
                        Color(0xD6261142),
                        Color(0xD60C1E38)
                    )
                )
            )
            .border(1.8.dp, borderBrush, RoundedCornerShape(20.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Reaktor Radar & Speedometer HUD Berputar
            Box(
                modifier = Modifier.size(102.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val maxR = size.minDimension / 2f

                    // Denyutan gelombang radar mengembang
                    val rr = maxR * (0.32f + 0.68f * radarRipple)
                    drawCircle(
                        color = (if (active) Color(0xFF00E676) else Color(0xFF00E5FF))
                            .copy(alpha = (1f - radarRipple) * (if (engineOn) 0.65f else 0.35f)),
                        radius = rr,
                        center = c,
                        style = Stroke(width = 2.8f)
                    )

                    // Cahaya teras neon
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                (if (active) Color(0xFF00E676) else Color(0xFF8B5CF6)).copy(alpha = 0.45f),
                                Color(0xFF00E5FF).copy(alpha = 0.14f),
                                Color.Transparent
                            ),
                            center = c,
                            radius = maxR * 0.9f
                        ),
                        radius = maxR * 0.9f,
                        center = c
                    )

                    // Gelang luar berputar mengikut jam
                    rotate(degrees = if (active) spinFast * 1.5f else spinFast * 0.6f, pivot = c) {
                        val arcRect = Size(maxR * 1.80f, maxR * 1.80f)
                        val tl = Offset(c.x - arcRect.width / 2f, c.y - arcRect.height / 2f)
                        drawArc(
                            brush = Brush.sweepGradient(
                                listOf(
                                    Color(0xFF00E5FF),
                                    Color(0xFF00E676),
                                    Color(0xFFFFD600),
                                    Color(0xFFFF1E8A),
                                    Color(0xFF8B5CF6),
                                    Color(0xFF00E5FF)
                                ),
                                center = c
                            ),
                            startAngle = 0f,
                            sweepAngle = 270f,
                            useCenter = false,
                            topLeft = tl,
                            size = arcRect,
                            style = Stroke(width = 7f, cap = StrokeCap.Round)
                        )
                    }

                    // Gelang dalam berputar lawan jam
                    rotate(degrees = if (active) spinSlow * 1.6f else spinSlow * 0.6f, pivot = c) {
                        val arcRect2 = Size(maxR * 1.34f, maxR * 1.34f)
                        val tl2 = Offset(c.x - arcRect2.width / 2f, c.y - arcRect2.height / 2f)
                        drawArc(
                            color = if (active) Color(0xFF00E5FF) else Color(0xFFFF2E93),
                            startAngle = 15f,
                            sweepAngle = 125f,
                            useCenter = false,
                            topLeft = tl2,
                            size = arcRect2,
                            style = Stroke(width = 4.2f, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = if (active) Color(0xFFFFD600) else Color(0xFF00E676),
                            startAngle = 195f,
                            sweepAngle = 120f,
                            useCenter = false,
                            topLeft = tl2,
                            size = arcRect2,
                            style = Stroke(width = 4.2f, cap = StrokeCap.Round)
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (active) "TURBO" else "BOOST",
                        color = if (active) Color(0xFF00E676) else Color(0xFF00E5FF),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (active) com.pingboost.app.util.tr("AKTIF", "ACTIVE") else com.pingboost.app.util.tr("SEDIA", "READY"),
                        color = Color(0xFFFFD600),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (active) com.pingboost.app.util.tr("NETBOOST TURBO AKTIF", "NETBOOST TURBO ACTIVE") else "NETBOOST PING BOOSTER",
                    color = if (active) Color(0xFF00E676) else Color(0xFF00E5FF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (active) {
                        com.pingboost.app.util.tr("Terowong kelajuan tinggi aktif · Jitter & packet loss diminimumkan", "High-speed tunnel active · Jitter & packet loss minimized")
                    } else {
                        com.pingboost.app.util.tr("Panel Utama VPS/WG · Sedia pecut & stabilkan ping permainan", "Main VPS/WG Panel · Ready to boost & stabilize game ping")
                    },
                    color = Color(0xFFDCD3F5),
                    fontSize = 10.sp,
                    maxLines = 2
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Osiloskop Gelombang Kembar Kestabilan Ping (60fps)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x88070416))
                        .border(0.8.dp, Color(0x4400E5FF), RoundedCornerShape(10.dp))
                ) {
                    val w = size.width
                    val h = size.height
                    val midY = h / 2f
                    val path1 = Path()
                    val path2 = Path()
                    val freq = if (active) 3.5f else 1.9f
                    val amp = if (active) h * 0.35f else h * 0.20f
                    val phaseSpeed = if (active) wavePhase * 2f else wavePhase
                    val steps = 40

                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val x = t * w
                        val env = sin((t * PI).toDouble()).toFloat()
                        val y1 = midY + (
                            sin((t * freq * 2.0 * PI - phaseSpeed).toDouble()).toFloat() * 0.72f +
                                sin((t * freq * 4.5 * PI - phaseSpeed * 1.4f).toDouble()).toFloat() * 0.28f
                            ) * amp * env
                        val y2 = midY + sin((t * freq * 1.6 * PI + phaseSpeed * 1.2f).toDouble()).toFloat() * amp * 0.65f * env
                        if (i == 0) {
                            path1.moveTo(x, y1)
                            path2.moveTo(x, y2)
                        } else {
                            path1.lineTo(x, y1)
                            path2.lineTo(x, y2)
                        }
                    }

                    // Gelombang sekunder magenta-ungu
                    drawPath(
                        path = path2,
                        brush = Brush.horizontalGradient(listOf(Color(0xFFFF1E8A), Color(0xFF8B5CF6), Color(0xFFFFD600))),
                        style = Stroke(width = 2.0f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        alpha = 0.65f
                    )

                    val waveBrush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFFFF1E8A),
                            Color(0xFF00E5FF),
                            Color(0xFF00E676),
                            Color(0xFFFFD600)
                        )
                    )
                    drawPath(
                        path = path1,
                        brush = waveBrush,
                        style = Stroke(width = 7.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        alpha = 0.32f
                    )
                    drawPath(
                        path = path1,
                        brush = waveBrush,
                        style = Stroke(width = 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CyberStatusPill(
                label = if (snap.vpnActive) "VPS: ON" else "VPS: OFF",
                color = if (snap.vpnActive) Color(0xFF00E676) else Color(0xFFFF2E93),
                modifier = Modifier.weight(1f)
            )
            CyberStatusPill(
                label = if (snap.rrcActive) "RRC 450ms" else "RRC: OFF",
                color = if (snap.rrcActive) Color(0xFF00E5FF) else Color(0xFFA855F7),
                modifier = Modifier.weight(1f)
            )
            CyberStatusPill(
                label = if (snap.dualActive) "DUAL: ON" else "DUAL: AUTO",
                color = if (snap.dualActive) Color(0xFFFFD600) else Color(0xFF38BDF8),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CyberStatusPill(
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.18f))
            .border(1.1.dp, color.copy(alpha = 0.78f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(6.5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1
        )
    }
}

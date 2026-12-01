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

/**
 * Latar belakang futuristik berwarna-warni yang sentiasa bergerak di belakang semua panel.
 * Kelajuan & kecerahan meningkat secara dinamik apabila VPS/WG atau enjin aktif.
 */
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
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val stream by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val pulse by inf.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        )
    )

    val glowGain = if (boostActive) 1.35f else 0.9f

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF090617),
                        Color(0xFF120A26),
                        Color(0xFF0A1124),
                        Color(0xFF080714)
                    )
                )
            )
    ) {
        val w = size.width
        val h = size.height
        val speedAngle = if (boostActive) orbit * 2f else orbit

        // 4 Aurora Neon Campur Warna (Sian, Magenta, Ungu Elektrik, Hijau/Emas)
        val c1 = Offset(
            x = w * (0.22f + 0.16f * cos(speedAngle.toDouble()).toFloat()),
            y = h * (0.16f + 0.08f * sin(speedAngle.toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF00E5FF).copy(alpha = (0.22f * glowGain * pulse).coerceAtMost(0.42f)),
                    Color.Transparent
                ),
                center = c1,
                radius = w * 0.72f
            ),
            radius = w * 0.72f,
            center = c1
        )

        val c2 = Offset(
            x = w * (0.82f + 0.14f * sin((speedAngle + 1.4f).toDouble()).toFloat()),
            y = h * (0.36f + 0.12f * cos((speedAngle + 1.4f).toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFFF1E8A).copy(alpha = (0.20f * glowGain).coerceAtMost(0.38f)),
                    Color.Transparent
                ),
                center = c2,
                radius = w * 0.68f
            ),
            radius = w * 0.68f,
            center = c2
        )

        val c3 = Offset(
            x = w * (0.25f + 0.18f * sin((speedAngle + 3.1f).toDouble()).toFloat()),
            y = h * (0.76f + 0.10f * cos((speedAngle + 3.1f).toDouble()).toFloat())
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF7C3AED).copy(alpha = (0.24f * glowGain * pulse).coerceAtMost(0.42f)),
                    Color.Transparent
                ),
                center = c3,
                radius = w * 0.75f
            ),
            radius = w * 0.75f,
            center = c3
        )

        val c4 = Offset(
            x = w * (0.78f + 0.14f * cos((speedAngle + 4.5f).toDouble()).toFloat()),
            y = h * (0.84f + 0.08f * sin((speedAngle + 4.5f).toDouble()).toFloat())
        )
        val c4Color = if (boostActive) Color(0xFF00E676) else Color(0xFFFFB300)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    c4Color.copy(alpha = (0.18f * glowGain).coerceAtMost(0.35f)),
                    Color.Transparent
                ),
                center = c4,
                radius = w * 0.62f
            ),
            radius = w * 0.62f,
            center = c4
        )

        // Garis grid HUD halus
        val gridAlpha = if (boostActive) 0.065f else 0.035f
        val step = w / 7f
        var gx = step
        while (gx < w) {
            drawLine(
                color = Color(0xFF00E5FF).copy(alpha = gridAlpha),
                start = Offset(gx, 0f),
                end = Offset(gx, h),
                strokeWidth = 1f
            )
            gx += step
        }

        // Jalur zarah kelajuan neon bergerak ke atas (lebih laju bila aktif)
        val particleColors = listOf(
            Color(0xFF00E5FF),
            Color(0xFF00E676),
            Color(0xFFFF2E93),
            Color(0xFFA855F7),
            Color(0xFFFFD600)
        )
        val count = if (boostActive) 18 else 10
        for (i in 0 until count) {
            val seed = (i * 0.173f) % 1f
            val xPos = w * ((i * 0.217f + 0.07f) % 0.92f + 0.04f)
            val progress = (stream * (if (boostActive) 2f else 1f) + seed) % 1f
            val yPos = h * (1f - progress)
            val pColor = particleColors[i % particleColors.size]
            val trailLen = if (boostActive) 34f else 16f
            drawLine(
                brush = Brush.verticalGradient(
                    colors = listOf(pColor.copy(alpha = 0.65f), Color.Transparent),
                    startY = yPos,
                    endY = yPos + trailLen
                ),
                start = Offset(xPos, yPos),
                end = Offset(xPos, yPos + trailLen),
                strokeWidth = if (boostActive) 3.2f else 2f,
                cap = StrokeCap.Round
            )
            drawCircle(
                color = pColor.copy(alpha = 0.85f),
                radius = if (boostActive) 3.2f else 2.2f,
                center = Offset(xPos, yPos)
            )
        }
    }
}

/**
 * Jalur spektrum pelangi neon bergerak sebagai pemisah mewah di bahagian atas skrin.
 */
@Composable
fun CyberSpectrumLine(active: Boolean, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition()
    val shift by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1800 else 4000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
    ) {
        val w = size.width
        val xShift = shift * w
        val colors = listOf(
            Color(0xFF00E5FF),
            Color(0xFF8B5CF6),
            Color(0xFFFF1E8A),
            Color(0xFFFFB300),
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

/**
 * Equalizer nadi mini bergerak pada bar status atas.
 */
@Composable
fun MiniCyberEqualizer(active: Boolean) {
    val inf = rememberInfiniteTransition()
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 900 else 2200, easing = LinearEasing),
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
            val hFrac = if (active) (0.28f + 0.72f * wave) else (0.2f + 0.35f * wave)
            val bh = size.height * hFrac
            val x = i * bw * 1.85f + bw * 0.4f
            drawLine(
                color = barColors[i],
                start = Offset(x, size.height),
                end = Offset(x, size.height - bh),
                strokeWidth = bw * 1.15f,
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * Kad Hero Reaktor Booster Ping bergerak di bahagian utama panel VPS/WG.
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
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val spinSlow by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )
    val radarRipple by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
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
                Color(0xFF00E676)
            )
        } else {
            listOf(
                Color(0xFF00E5FF),
                Color(0xFF8B5CF6),
                Color(0xFFFF1E8A),
                Color(0xFFFF9100),
                Color(0xFF00E5FF)
            )
        },
        start = Offset(radarRipple * 400f, 0f),
        end = Offset(radarRipple * 400f + 500f, 260f)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xD8150F2B),
                        Color(0xD81E1036),
                        Color(0xD80D1B2E)
                    )
                )
            )
            .border(1.5.dp, borderBrush, RoundedCornerShape(18.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Reaktor Radar & Speedometer HUD Berputar
            Box(
                modifier = Modifier.size(96.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val maxR = size.minDimension / 2f

                    // Denyutan gelombang radar mengembang
                    if (engineOn) {
                        val rr = maxR * (0.35f + 0.65f * radarRipple)
                        drawCircle(
                            color = (if (active) Color(0xFF00E676) else Color(0xFF00E5FF))
                                .copy(alpha = (1f - radarRipple) * 0.55f),
                            radius = rr,
                            center = c,
                            style = Stroke(width = 2.5f)
                        )
                    }

                    // Cahaya teras neon
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                (if (active) Color(0xFF00E676) else Color(0xFF8B5CF6)).copy(alpha = 0.38f),
                                Color.Transparent
                            ),
                            center = c,
                            radius = maxR * 0.85f
                        ),
                        radius = maxR * 0.85f,
                        center = c
                    )

                    // Gelang luar berputar mengikut jam
                    rotate(degrees = if (active) spinFast * 1.4f else spinFast * 0.5f, pivot = c) {
                        val arcRect = Size(maxR * 1.78f, maxR * 1.78f)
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
                            sweepAngle = 250f,
                            useCenter = false,
                            topLeft = tl,
                            size = arcRect,
                            style = Stroke(width = 6.5f, cap = StrokeCap.Round)
                        )
                    }

                    // Gelang dalam berputar lawan jam
                    rotate(degrees = if (active) spinSlow * 1.5f else spinSlow * 0.5f, pivot = c) {
                        val arcRect2 = Size(maxR * 1.32f, maxR * 1.32f)
                        val tl2 = Offset(c.x - arcRect2.width / 2f, c.y - arcRect2.height / 2f)
                        drawArc(
                            color = if (active) Color(0xFF00E5FF) else Color(0xFFFF2E93),
                            startAngle = 20f,
                            sweepAngle = 120f,
                            useCenter = false,
                            topLeft = tl2,
                            size = arcRect2,
                            style = Stroke(width = 4f, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = if (active) Color(0xFFFFD600) else Color(0xFF00E5FF),
                            startAngle = 200f,
                            sweepAngle = 110f,
                            useCenter = false,
                            topLeft = tl2,
                            size = arcRect2,
                            style = Stroke(width = 4f, cap = StrokeCap.Round)
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (active) "TURBO" else "SEDIA",
                        color = if (active) Color(0xFF00E676) else Color(0xFF00E5FF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (active) "BOOST" else "PING",
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Panel Kanan: Tajuk + Graf Gelombang Stabiliti Ping Bergerak
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (active) "NETBOOST TURBO ENGINE AKTIF" else "NETBOOST PING BOOSTER PRO",
                    color = if (active) Color(0xFF00E676) else Color(0xFF00E5FF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (active) {
                        "Laluan permainan dipercepat · Jitter dikunci rendah"
                    } else {
                        "Panel Utama VPS/WG · Sedia pecut & stabilkan ping"
                    },
                    color = Color(0xFFD0C4E8),
                    fontSize = 10.sp,
                    maxLines = 2
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Graf Gelombang Kestabilan Ping (Bergerak 60fps)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x66080514))
                ) {
                    val w = size.width
                    val h = size.height
                    val midY = h / 2f
                    val path = Path()
                    val freq = if (active) 3.4f else 1.8f
                    val amp = if (active) h * 0.34f else h * 0.18f
                    val phaseSpeed = if (active) wavePhase * 2f else wavePhase
                    val steps = 36

                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val x = t * w
                        val envelope = sin((t * PI).toDouble()).toFloat()
                        val yOffset = (
                            sin((t * freq * 2.0 * PI - phaseSpeed).toDouble()).toFloat() * 0.7f +
                                sin((t * freq * 4.5 * PI - phaseSpeed * 1.4f).toDouble()).toFloat() * 0.3f
                            ) * amp * envelope
                        val y = midY + yOffset
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }

                    val waveBrush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFFFF1E8A),
                            Color(0xFFA855F7),
                            Color(0xFF00E5FF),
                            Color(0xFF00E676),
                            Color(0xFFFFD600)
                        )
                    )
                    // Glow gelombang
                    drawPath(
                        path = path,
                        brush = waveBrush,
                        style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        alpha = 0.28f
                    )
                    // Garis teras gelombang
                    drawPath(
                        path = path,
                        brush = waveBrush,
                        style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Bar Cip Status Berwarna-Warni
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
                color = if (snap.rrcActive) Color(0xFF00E5FF) else Color(0xFF8B5CF6),
                modifier = Modifier.weight(1f)
            )
            CyberStatusPill(
                label = if (snap.dualActive) "DUAL: ON" else "DUAL: AUTO",
                color = if (snap.dualActive) Color(0xFFFFD600) else Color(0xFF7B61FF),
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
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

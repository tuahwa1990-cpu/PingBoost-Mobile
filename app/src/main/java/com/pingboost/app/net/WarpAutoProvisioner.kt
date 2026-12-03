package com.pingboost.app.net

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class WarpProvisionResult(
    val success: Boolean,
    val configText: String = "",
    val endpoint: String = "",
    val avgMs: Double? = null,
    val optimalMtu: Int = 1280,
    val optimalKa: Int = 15,
    val message: String = ""
)

object WarpAutoProvisioner {

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)

    fun needsAutoSetup(configText: String): Boolean {
        if (configText.isBlank()) return true
        val privLine = configText.lines()
            .firstOrNull { it.trim().startsWith("PrivateKey", ignoreCase = true) && it.contains("=") }
            ?: return true
        val keyVal = privLine.substringAfter("=").trim()
        if (keyVal.length < 40) return true
        val upper = keyVal.uppercase(Locale.US)
        val placeholders = listOf("YOUR_", "CHANGE", "PASTE", "MASUKKAN", "EXAMPLE", "<", "PLACEHOLDER")
        return placeholders.any { upper.contains(it) }
    }

    private fun generateX25519KeyPair(): Pair<String, String> {
        val privRaw = ByteArray(32)
        SecureRandom().nextBytes(privRaw)
        privRaw[0] = (privRaw[0].toInt() and 248).toByte()
        privRaw[31] = (privRaw[31].toInt() and 127).toByte()
        privRaw[31] = (privRaw[31].toInt() or 64).toByte()

        val scalar = BigInteger(1, privRaw.reversedArray())
        val x1 = BigInteger.valueOf(9)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = BigInteger.valueOf(9)
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (scalar.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt
            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val sumDaCb = da.add(cb).mod(P)
            val diffDaCb = da.subtract(cb).mod(P)
            x3 = sumDaCb.multiply(sumDaCb).mod(P)
            z3 = x1.multiply(diffDaCb.multiply(diffDaCb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }
        if (swap != 0) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }

        val pubInt = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P)
        val be = pubInt.toByteArray()
        val pubRaw = ByteArray(32)
        var srcIdx = be.size - 1
        var dstIdx = 0
        while (srcIdx >= 0 && dstIdx < 32) {
            pubRaw[dstIdx] = be[srcIdx]
            srcIdx--
            dstIdx++
        }

        val privB64 = Base64.encodeToString(privRaw, Base64.NO_WRAP)
        val pubB64 = Base64.encodeToString(pubRaw, Base64.NO_WRAP)
        return privB64 to pubB64
    }

    suspend fun provisionUniqueWarpConfig(context: Context? = null): WarpProvisionResult = withContext(Dispatchers.IO) {
        try {
            val (privB64, pubB64) = generateX25519KeyPair()

            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            val nowIso = sdf.format(Date())

            val reqBody = JSONObject().apply {
                put("key", pubB64)
                put("install_id", "")
                put("fcm_token", "")
                put("tos", nowIso)
                put("model", "Android")
                put("type", "Android")
                put("locale", "en_US")
            }.toString()

            var respJson: JSONObject? = null
            var lastErr = ""
            val apiVersions = listOf("v0a2158", "v0a2483", "v0a4005")

            for (ver in apiVersions) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL("https://api.cloudflareclient.com/$ver/reg")
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 9000
                        readTimeout = 9000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("User-Agent", "okhttp/3.12.1")
                        setRequestProperty("CF-Client-Version", "a-6.11-2223")
                    }
                    conn.outputStream.use { os ->
                        os.write(reqBody.toByteArray(Charsets.UTF_8))
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        respJson = JSONObject(txt)
                        break
                    } else {
                        lastErr = "HTTP $code"
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: e.javaClass.simpleName
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            }

            if (respJson == null) {
                return@withContext WarpProvisionResult(
                    success = false,
                    message = com.pingboost.app.util.tr("Gagal daftar kunci WARP unik ($lastErr). Semak sambungan internet.", "Failed to register unique WARP key ($lastErr). Check your internet connection.")
                )
            }

            val cfg = respJson.getJSONObject("config")
            val addrV4 = cfg.getJSONObject("interface")
                .getJSONObject("addresses")
                .optString("v4", "172.16.0.2")
            val peer = cfg.getJSONArray("peers").getJSONObject(0)
            val peerPub = peer.getString("public_key")

            val best = NetBoostProEngine.scanFastestWarpEndpoint(ipv4Only = true)
            val endpointHost = best?.ip ?: "188.114.97.1"
            val endpointPort = best?.port ?: 2408

            var optimalMtu = 1280
            var optimalKa = 15
            if (context != null) {
                val tuned = NetBoostProEngine.autoTuneMtuAndKeepalive(
                    context,
                    "Endpoint = $endpointHost:$endpointPort"
                )
                optimalMtu = tuned.optimalMtu
                optimalKa = tuned.optimalKa
            }

            val conf = buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = $privB64")
                appendLine("Address = $addrV4/32")
                appendLine("DNS = 1.1.1.1")
                appendLine("MTU = $optimalMtu")
                appendLine()
                appendLine("[Peer]")
                appendLine("PublicKey = $peerPub")
                appendLine("AllowedIPs = 0.0.0.0/0")
                appendLine("Endpoint = $endpointHost:$endpointPort")
                appendLine("PersistentKeepalive = $optimalKa")
            }

            val msInfo = if (best != null) {
                " (${String.format(Locale.US, "%.1f", best.avgMs)}ms)"
            } else ""
            val dualInfo = if (NetBoostProEngine.hasBothWifiAndSim()) "Auto Dual-Path: ON" else "Dual-Path: Auto-OFF"

            WarpProvisionResult(
                success = true,
                configText = conf,
                endpoint = "$endpointHost:$endpointPort",
                avgMs = best?.avgMs,
                optimalMtu = optimalMtu,
                optimalKa = optimalKa,
                message = com.pingboost.app.util.tr("Siap Penuh: $endpointHost:$endpointPort$msInfo\nMTU=$optimalMtu · KA=${optimalKa}s · RRC=ON · $dualInfo", "Full Setup Ready: $endpointHost:$endpointPort$msInfo\nMTU=$optimalMtu · KA=${optimalKa}s · RRC=ON · $dualInfo")
            )
        } catch (e: Exception) {
            WarpProvisionResult(
                success = false,
                message = com.pingboost.app.util.tr("Ralat Auto-Setup: ${e.message ?: e.javaClass.simpleName}", "Auto-Setup Error: ${e.message ?: e.javaClass.simpleName}")
            )
        }
    }
}

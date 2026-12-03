package com.pingboost.app.license

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class LicenseStatus(
    val isValid: Boolean,
    val hardwareId: String,
    val planCode: String = "",
    val planLabel: String = "",
    val expiryDateText: String = "",
    val daysRemaining: Long = 0L,
    val errorMessage: String = ""
)

object LicenseManager {
    private const val PREF_NAME = "netboost_license_store"
    private const val KEY_LICENSE = "active_license_key"
    private const val KEY_LAST_SEEN = "last_seen_utc_ms"
    private const val CLOCK_GRACE_MS = 2L * 60L * 60L * 1000L

    // Kunci awam ECDSA P-256 sahaja (kunci rahsia hanya wujud dalam Termux penjual)
    private const val PUBLIC_KEY_B64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEJIDgVMWFEmtp4YlQ1vILgQHu7QJ2xSX6ZGZbiiJxfhRDJFJYufdd54ODfbNeB61ADI7pMJ8U3LdmidkpmwwNgg=="

    @SuppressLint("HardwareIds")
    fun getHardwareId(context: Context): String {
        val androidId = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) {
            ""
        }
        val rawFingerprint = listOf(
            androidId,
            Build.MANUFACTURER ?: "",
            Build.MODEL ?: "",
            Build.BOARD ?: "",
            Build.HARDWARE ?: ""
        ).joinToString("|")

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawFingerprint.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02X".format(it) }.take(12)
        return "NB-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}"
    }

    private fun normalizeHwid(hwid: String): String {
        return hwid.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
    }

    private fun decodeBase64Url(input: String): ByteArray {
        val padLen = (4 - (input.length % 4)) % 4
        val padded = input + "=".repeat(padLen)
        return Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP)
    }

    private fun planCodeToLabel(code: String): String {
        return when (code.uppercase(Locale.US)) {
            "M1" -> com.pingboost.app.util.tr("Bulanan (1 Bulan)", "Monthly (1 Month)")
            "M3" -> "3 Bulan"
            "M6" -> "6 Bulan"
            "Y1" -> com.pingboost.app.util.tr("Tahunan (1 Tahun)", "Yearly (1 Year)")
            "TR" -> com.pingboost.app.util.tr("Ujian (Trial)", "Trial")
            else -> if (code.startsWith("C", ignoreCase = true)) {
                com.pingboost.app.util.tr("Khas (${code.drop(1)} Hari)", "Custom (${code.drop(1)} Days)")
            } else {
                "Pro ($code)"
            }
        }
    }

    suspend fun syncNetworkTime(context: Context) = withContext(Dispatchers.IO) {
        val urls = listOf("https://1.1.1.1", "https://www.google.com/generate_204")
        for (u in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                conn.connect()
                val serverDate = conn.date
                if (serverDate > 1700000000000L) {
                    val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    val prev = prefs.getLong(KEY_LAST_SEEN, 0L)
                    if (serverDate > prev) {
                        prefs.edit().putLong(KEY_LAST_SEEN, serverDate).apply()
                    }
                    break
                }
            } catch (_: Exception) {
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
    }

    fun verifyLicenseKey(context: Context, rawKey: String): LicenseStatus {
        val myHwid = getHardwareId(context)
        val clean = rawKey.trim().replace(Regex("\\s+"), "")
        if (clean.isEmpty()) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Sila masukkan kunci lesen untuk mengaktifkan NetBoost.", "Please enter a license key to activate NetBoost.")
            )
        }
        if (!clean.startsWith("NB1-") || !clean.contains(".")) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Format kunci lesen tidak sah. Pastikan salinan lengkap bermula dengan NB1-.", "Invalid license key format. Ensure the full key starts with NB1-.")
            )
        }

        val body = clean.removePrefix("NB1-")
        val dotIdx = body.indexOf('.')
        if (dotIdx <= 0 || dotIdx >= body.length - 1) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Struktur kunci lesen rosak atau tidak lengkap.", "License key structure is corrupted or incomplete.")
            )
        }

        val payloadB64 = body.substring(0, dotIdx)
        val sigB64 = body.substring(dotIdx + 1)

        val payloadBytes: ByteArray
        val sigBytes: ByteArray
        try {
            payloadBytes = decodeBase64Url(payloadB64)
            sigBytes = decodeBase64Url(sigB64)
        } catch (_: Exception) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Kunci lesen tidak dapat dibaca. Semak semula salinan teks.", "Unable to read license key. Please check the copied text.")
            )
        }

        val sigOk = try {
            val pubBytes = Base64.decode(PUBLIC_KEY_B64, Base64.DEFAULT)
            val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pubKey)
            verifier.update(payloadBytes)
            verifier.verify(sigBytes)
        } catch (_: Exception) {
            false
        }

        if (!sigOk) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Tandatangan lesen tidak sah atau telah diubah suai.", "Invalid or tampered license signature.")
            )
        }

        val payloadStr = String(payloadBytes, Charsets.UTF_8)
        val parts = payloadStr.split("|")
        if (parts.size != 4 || parts[0] != "v1") {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Versi lesen tidak disokong.", "Unsupported license version.")
            )
        }

        val licensedHwidNorm = normalizeHwid(parts[1])
        val planCode = parts[2]
        val expYmd = parts[3]

        if (licensedHwidNorm != normalizeHwid(myHwid)) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Lesen ini bukan untuk telefon anda (Hardware ID tidak sepadan).", "This license is not for your device (Hardware ID mismatch).")
            )
        }

        val expUtcMs = try {
            val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = false
            }
            val parsed = sdf.parse(expYmd) ?: throw IllegalArgumentException("Tarikh tidak sah")
            parsed.time + (24L * 60L * 60L * 1000L) - 1L
        } catch (_: Exception) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Tarikh tamat lesen tidak sah.", "Invalid license expiry date.")
            )
        }

        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val lastSeen = prefs.getLong(KEY_LAST_SEEN, 0L)

        if (lastSeen > 0L && nowMs + CLOCK_GRACE_MS < lastSeen) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                errorMessage = com.pingboost.app.util.tr("Tarikh telefon telah diundur. Sila aktifkan tarikh & masa automatik.", "Device clock was rolled back. Please enable automatic date & time.")
            )
        }

        val effectiveNow = maxOf(nowMs, lastSeen)
        if (nowMs > lastSeen) {
            prefs.edit().putLong(KEY_LAST_SEEN, nowMs).apply()
        }

        val dispFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val expDisplay = dispFmt.format(Date(expUtcMs))

        if (effectiveNow > expUtcMs) {
            return LicenseStatus(
                isValid = false,
                hardwareId = myHwid,
                planCode = planCode,
                planLabel = planCodeToLabel(planCode),
                expiryDateText = expDisplay,
                daysRemaining = 0L,
                errorMessage = com.pingboost.app.util.tr("Lesen anda telah tamat tempoh pada $expDisplay. Sila hubungi penjual untuk pembaharuan.", "Your license expired on $expDisplay. Please contact the seller to renew.")
            )
        }

        val remainingMs = expUtcMs - effectiveNow
        val daysLeft = (remainingMs / (24L * 60L * 60L * 1000L)) + 1L

        return LicenseStatus(
            isValid = true,
            hardwareId = myHwid,
            planCode = planCode,
            planLabel = planCodeToLabel(planCode),
            expiryDateText = expDisplay,
            daysRemaining = daysLeft,
            errorMessage = ""
        )
    }

    fun getLicenseStatus(context: Context): LicenseStatus {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val savedKey = prefs.getString(KEY_LICENSE, "") ?: ""
        return verifyLicenseKey(context, savedKey)
    }

    fun activateLicense(context: Context, rawKey: String): LicenseStatus {
        val clean = rawKey.trim().replace(Regex("\\s+"), "")
        val res = verifyLicenseKey(context, clean)
        if (res.isValid) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LICENSE, clean)
                .apply()
        }
        return res
    }
}

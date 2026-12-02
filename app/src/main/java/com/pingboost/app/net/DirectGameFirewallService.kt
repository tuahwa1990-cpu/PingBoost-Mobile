package com.pingboost.app.net

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.FileInputStream
import kotlin.concurrent.thread

object DirectFirewallState {
    var isActive by mutableStateOf(false)
    var whitelistedCount by mutableIntStateOf(0)
}

class DirectGameFirewallService : VpnService() {

    companion object {
        const val ACTION_START = "com.pingboost.app.net.DIRECT_FW_START"
        const val ACTION_STOP = "com.pingboost.app.net.DIRECT_FW_STOP"
        const val EXTRA_ALLOWED_GAMES = "extra_allowed_games"

        fun start(context: Context, allowedGames: Set<String>) {
            val intent = Intent(context, DirectGameFirewallService::class.java).apply {
                action = ACTION_START
                putStringArrayListExtra(EXTRA_ALLOWED_GAMES, ArrayList(allowedGames))
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, DirectGameFirewallService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopFirewall()
            stopSelf()
            return START_NOT_STICKY
        }
        val games = intent?.getStringArrayListExtra(EXTRA_ALLOWED_GAMES)?.toSet() ?: emptySet()
        startFirewall(games)
        return START_STICKY
    }

    private fun startFirewall(allowedGames: Set<String>) {
        stopFirewall()

        val builder = Builder()
            .setSession("NetBoost Direct Game Firewall")
            .setMtu(1280)
            .addAddress("10.255.254.2", 32)
            .addRoute("0.0.0.0", 0)

        // Tangkap IPv6 aplikasi latar belakang supaya tidak bocor semasa bermain
        try {
            builder.addAddress("fd00:db8:254::2", 128)
            builder.addRoute("::", 0)
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Kecualikan NetBoost sendiri supaya bacaan ping, RRC & HUD kekal pada laluan terus
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        // Kecualikan semua permainan terpilih supaya keluar terus melalui telco/Wi-Fi (Direct ~31ms)
        var allowedCount = 0
        for (pkg in allowedGames) {
            if (pkg.isBlank() || pkg == packageName) continue
            try {
                builder.addDisallowedApplication(pkg)
                allowedCount++
            } catch (_: Exception) {
            }
        }

        val pfd = try {
            builder.establish()
        } catch (_: Exception) {
            null
        }

        if (pfd == null) {
            DirectFirewallState.isActive = false
            DirectFirewallState.whitelistedCount = 0
            stopSelf()
            return
        }

        vpnInterface = pfd
        DirectFirewallState.whitelistedCount = allowedCount
        DirectFirewallState.isActive = true

        // Buang paket aplikasi latar belakang secara senyap tanpa membebankan CPU
        drainThread = thread(start = true, isDaemon = true, name = "NetBoostDirectFwDrain") {
            val buf = ByteArray(32768)
            try {
                FileInputStream(pfd.fileDescriptor).use { input ->
                    while (!Thread.currentThread().isInterrupted) {
                        val read = input.read(buf)
                        if (read < 0) break
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun stopFirewall() {
        DirectFirewallState.isActive = false
        DirectFirewallState.whitelistedCount = 0
        drainThread?.interrupt()
        drainThread = null
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
    }

    override fun onRevoke() {
        stopFirewall()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopFirewall()
        super.onDestroy()
    }
}

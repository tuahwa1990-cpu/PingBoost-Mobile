package com.pingboost.app.net

import android.content.Context
import android.content.Intent
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object DirectFirewallState {
    var isActive by mutableStateOf(false)
    var whitelistedCount by mutableIntStateOf(0)
    var udpOnlyActive by mutableStateOf(false)
    var relayedUdpPackets by mutableLongStateOf(0L)
}

class DirectGameFirewallService : VpnService() {

    companion object {
        const val ACTION_START = "com.pingboost.app.net.DIRECT_FW_START"
        const val ACTION_STOP = "com.pingboost.app.net.DIRECT_FW_STOP"
        const val EXTRA_ALLOWED_GAMES = "extra_allowed_games"
        const val EXTRA_UDP_ONLY = "extra_udp_only"

        @Volatile
        private var activeService: DirectGameFirewallService? = null

        fun switchUnderlyingNetwork(network: Network?) {
            val svc = activeService ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                try {
                    svc.setUnderlyingNetworks(if (network != null) arrayOf(network) else null)
                } catch (_: Exception) {
                }
            }
        }

        fun start(context: Context, allowedGames: Set<String>, udpOnly: Boolean = false) {
            val intent = Intent(context, DirectGameFirewallService::class.java).apply {
                action = ACTION_START
                putStringArrayListExtra(EXTRA_ALLOWED_GAMES, ArrayList(allowedGames))
                putExtra(EXTRA_UDP_ONLY, udpOnly)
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
    private var replyThread: Thread? = null

    private data class UdpFlow(
        val channel: DatagramChannel,
        val localPort: Int,
        val remoteIpBytes: ByteArray,
        val remotePort: Int,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopFirewall()
            stopSelf()
            return START_NOT_STICKY
        }
        val games = intent?.getStringArrayListExtra(EXTRA_ALLOWED_GAMES)?.toSet() ?: emptySet()
        val udpOnly = intent?.getBooleanExtra(EXTRA_UDP_ONLY, false) ?: false
        startFirewall(games, udpOnly)
        return START_STICKY
    }

    private fun startFirewall(allowedGames: Set<String>, udpOnly: Boolean) {
        stopFirewall()
        activeService = this

        val mtuVal = NetBoostUltraEngine.discoveredMtu.coerceIn(1280, 1420)
        val builder = Builder()
            .setSession("NetBoost Direct Game Firewall")
            .setMtu(mtuVal)
            .addAddress("10.255.254.2", 32)
            .addRoute("0.0.0.0", 0)

        try {
            builder.addAddress("fd00:db8:254::2", 128)
            builder.addRoute("::", 0)
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        var allowedCount = 0
        if (udpOnly && allowedGames.isNotEmpty()) {
            for (pkg in allowedGames) {
                if (pkg.isBlank() || pkg == packageName) continue
                try {
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                } catch (_: Exception) {
                }
            }
        } else {
            for (pkg in allowedGames) {
                if (pkg.isBlank() || pkg == packageName) continue
                try {
                    builder.addDisallowedApplication(pkg)
                    allowedCount++
                } catch (_: Exception) {
                }
            }
        }

        val pfd = try {
            builder.establish()
        } catch (_: Exception) {
            null
        }

        if (pfd == null) {
            activeService = null
            DirectFirewallState.isActive = false
            DirectFirewallState.whitelistedCount = 0
            DirectFirewallState.udpOnlyActive = false
            stopSelf()
            return
        }

        vpnInterface = pfd
        DirectFirewallState.whitelistedCount = allowedCount
        DirectFirewallState.udpOnlyActive = udpOnly
        DirectFirewallState.relayedUdpPackets = 0L
        DirectFirewallState.isActive = true
        NetBoostUltraEngine.prewarmMatchmakingDns(this)

        if (udpOnly && allowedCount > 0) {
            startUdpOnlyRelay(pfd)
        } else {
            drainThread = thread(start = true, isDaemon = true, name = "NetBoostDirectFwDrain") {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    Thread.currentThread().priority = Thread.MAX_PRIORITY
                } catch (_: Exception) {
                }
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
    }

    private fun startUdpOnlyRelay(pfd: ParcelFileDescriptor) {
        val selector = Selector.open()
        val flows = ConcurrentHashMap<String, UdpFlow>()
        val outStream = FileOutputStream(pfd.fileDescriptor)
        val localTunIp = byteArrayOf(10, 255.toByte(), 254.toByte(), 2)

        fun writeUdpReplyPacket(
            remoteIp: ByteArray,
            remotePort: Int,
            localPort: Int,
            payload: ByteArray,
            payloadLen: Int,
            pktOut: ByteArray,
            ipIdVal: Int
        ) {
            val ipTotalLen = 28 + payloadLen
            val udpTotalLen = 8 + payloadLen
            pktOut[0] = 0x45.toByte()
            pktOut[1] = 0x00
            pktOut[2] = (ipTotalLen shr 8).toByte()
            pktOut[3] = (ipTotalLen and 0xFF).toByte()
            pktOut[4] = (ipIdVal shr 8).toByte()
            pktOut[5] = (ipIdVal and 0xFF).toByte()
            pktOut[6] = 0x40.toByte()
            pktOut[7] = 0x00
            pktOut[8] = 64.toByte()
            pktOut[9] = 17.toByte()
            pktOut[10] = 0
            pktOut[11] = 0
            System.arraycopy(remoteIp, 0, pktOut, 12, 4)
            System.arraycopy(localTunIp, 0, pktOut, 16, 4)

            val csum = computeIpv4Checksum(pktOut, 20)
            pktOut[10] = (csum shr 8).toByte()
            pktOut[11] = (csum and 0xFF).toByte()

            pktOut[20] = (remotePort shr 8).toByte()
            pktOut[21] = (remotePort and 0xFF).toByte()
            pktOut[22] = (localPort shr 8).toByte()
            pktOut[23] = (localPort and 0xFF).toByte()
            pktOut[24] = (udpTotalLen shr 8).toByte()
            pktOut[25] = (udpTotalLen and 0xFF).toByte()
            pktOut[26] = 0
            pktOut[27] = 0

            System.arraycopy(payload, 0, pktOut, 28, payloadLen)
            synchronized(outStream) {
                outStream.write(pktOut, 0, ipTotalLen)
            }
        }

        replyThread = thread(start = true, isDaemon = true, name = "NetBoostUdpReply") {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                Thread.currentThread().priority = Thread.MAX_PRIORITY
            } catch (_: Exception) {
            }
            val rxBuf = ByteBuffer.allocate(4096)
            val rxArr = ByteArray(4096)
            val pktOut = ByteArray(4200)
            var ipId = 1
            try {
                while (!Thread.currentThread().isInterrupted && selector.isOpen) {
                    val ready = selector.select(50L)
                    if (ready <= 0) continue
                    val iter = selector.selectedKeys().iterator()
                    while (iter.hasNext()) {
                        val key = iter.next()
                        iter.remove()
                        if (!key.isValid || !key.isReadable) continue
                        val flow = key.attachment() as? UdpFlow ?: continue
                        rxBuf.clear()
                        flow.channel.receive(rxBuf) ?: continue
                        val payloadLen = rxBuf.position()
                        if (payloadLen <= 0 || payloadLen > 4096) continue
                        flow.lastActiveMs = System.currentTimeMillis()
                        rxBuf.flip()
                        rxBuf.get(rxArr, 0, payloadLen)
                        ipId = (ipId + 1) and 0xFFFF
                        writeUdpReplyPacket(flow.remoteIpBytes, flow.remotePort, flow.localPort, rxArr, payloadLen, pktOut, ipId)
                    }
                }
            } catch (_: Exception) {
            } finally {
                flows.values.forEach { try { it.channel.close() } catch (_: Exception) {} }
                flows.clear()
                try { selector.close() } catch (_: Exception) {}
                try { outStream.close() } catch (_: Exception) {}
            }
        }

        drainThread = thread(start = true, isDaemon = true, name = "NetBoostUdpOutbound") {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                Thread.currentThread().priority = Thread.MAX_PRIORITY
            } catch (_: Exception) {
            }
            val buf = ByteArray(32768)
            val dnsPktOut = ByteArray(1600)
            var dnsIpId = 100
            var lastCleanup = System.currentTimeMillis()
            try {
                FileInputStream(pfd.fileDescriptor).use { input ->
                    while (!Thread.currentThread().isInterrupted) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read < 28) continue
                        val version = (buf[0].toInt() ushr 4) and 0x0F
                        if (version != 4) continue
                        val ihl = (buf[0].toInt() and 0x0F) * 4
                        val proto = buf[9].toInt() and 0xFF
                        if (proto != 17 || read < ihl + 8) continue

                        val srcPort = ((buf[ihl].toInt() and 0xFF) shl 8) or (buf[ihl + 1].toInt() and 0xFF)
                        val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or (buf[ihl + 3].toInt() and 0xFF)
                        val dstIpBytes = byteArrayOf(buf[16], buf[17], buf[18], buf[19])
                        val payloadOffset = ihl + 8
                        val payloadLen = read - payloadOffset
                        if (payloadLen <= 0) continue

                        // Pintas DNS port 53 terus ke Local DNS Proxy (<1ms RAM Cache + SEA Pinning)
                        if (dstPort == 53) {
                            val qCopy = buf.copyOfRange(payloadOffset, payloadOffset + payloadLen)
                            val dnsResp = NetBoostUltraEngine.resolveDnsPacket(qCopy, this@DirectGameFirewallService)
                            if (dnsResp != null && dnsResp.size <= 1500) {
                                dnsIpId = (dnsIpId + 1) and 0xFFFF
                                writeUdpReplyPacket(dstIpBytes, 53, srcPort, dnsResp, dnsResp.size, dnsPktOut, dnsIpId)
                                continue
                            }
                        }

                        val dstIpStr = "${buf[16].toInt() and 0xFF}.${buf[17].toInt() and 0xFF}.${buf[18].toInt() and 0xFF}.${buf[19].toInt() and 0xFF}"
                        val key = "$srcPort->$dstIpStr:$dstPort"

                        var flow = flows[key]
                        if (flow == null) {
                            val ch = DatagramChannel.open()
                            ch.configureBlocking(false)
                            protect(ch.socket())
                            try {
                                ch.socket().trafficClass = 0xB8
                            } catch (_: Exception) {
                            }
                            val newFlow = UdpFlow(ch, srcPort, dstIpBytes, dstPort)
                            ch.register(selector, SelectionKey.OP_READ, newFlow)
                            selector.wakeup()
                            flows[key] = newFlow
                            flow = newFlow
                        }

                        flow.lastActiveMs = System.currentTimeMillis()
                        val sendBuf = ByteBuffer.wrap(buf, payloadOffset, payloadLen)
                        flow.channel.send(sendBuf, InetSocketAddress(InetAddress.getByAddress(dstIpBytes), dstPort))
                        DirectFirewallState.relayedUdpPackets++

                        val now = System.currentTimeMillis()
                        if (now - lastCleanup > 20_000L) {
                            lastCleanup = now
                            val expired = flows.entries.filter { now - it.value.lastActiveMs > 45_000L }
                            for (e in expired) {
                                flows.remove(e.key)
                                try { e.value.channel.close() } catch (_: Exception) {}
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun computeIpv4Checksum(hdr: ByteArray, len: Int): Int {
        var sum = 0
        var i = 0
        while (i < len) {
            val word = ((hdr[i].toInt() and 0xFF) shl 8) or (hdr[i + 1].toInt() and 0xFF)
            sum += word
            if ((sum and 0xFFFF0000.toInt()) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            i += 2
        }
        return sum.inv() and 0xFFFF
    }

    private fun stopFirewall() {
        activeService = null
        DirectFirewallState.isActive = false
        DirectFirewallState.whitelistedCount = 0
        DirectFirewallState.udpOnlyActive = false
        drainThread?.interrupt()
        drainThread = null
        replyThread?.interrupt()
        replyThread = null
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

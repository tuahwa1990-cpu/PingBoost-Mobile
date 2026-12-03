package com.pingboost.app.net

import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

object UdpTurboShieldProxy {
    private const val HDR_LEN = 12
    private const val FLAG_PRIMARY: Byte = 0x01
    private const val FLAG_REDUN: Byte = 0x02
    private const val FLAG_PROBE: Byte = 0x03
    private const val REDUN_MAX_PAYLOAD = 320
    private const val REDUN_DELAY_NANOS = 2_000_000L
    private const val DEDUP_WIN = 1024

    var isRunning by mutableStateOf(false)
        private set
    var localPort by mutableIntStateOf(0)
        private set
    var activeServerHost by mutableStateOf("")
        private set
    var activeServerPort by mutableIntStateOf(443)
        private set
    var dedupSavedCount by mutableLongStateOf(0L)
        private set
    var redunSentCount by mutableLongStateOf(0L)
        private set
    var lastProbeMs by mutableLongStateOf(-1L)
        private set

    private data class RedunPacket(
        val sendAtNanos: Long,
        val data: ByteArray,
        val length: Int
    )

    @Volatile private var runningFlag = false
    @Volatile private var localSock: DatagramSocket? = null
    @Volatile private var remoteSock: DatagramSocket? = null
    @Volatile private var serverAddr: InetSocketAddress? = null
    @Volatile private var wgClientAddr: InetSocketAddress? = null

    private var txThread: Thread? = null
    private var rxThread: Thread? = null
    private var pacerThread: Thread? = null
    private val seqCounter = AtomicInteger(1)
    private val redunQueue = ArrayBlockingQueue<RedunPacket>(256)

    private fun xorMask(data: ByteArray, offset: Int, len: Int, seq: Int) {
        val k0 = ((seq ushr 24) and 0xFF) xor 0xA5
        val k1 = ((seq ushr 16) and 0xFF) xor 0x5A
        val k2 = ((seq ushr 8) and 0xFF) xor 0x3C
        val k3 = (seq and 0xFF) xor 0xC3
        val key = intArrayOf(k0, k1, k2, k3, k0 xor 0x69, k1 xor 0x96, k2 xor 0xF0, k3 xor 0x0F)
        for (i in 0 until len) {
            data[offset + i] = ((data[offset + i].toInt() and 0xFF) xor key[i and 7]).toByte()
        }
    }

    private fun createTunedSocket(localOnly: Boolean): DatagramSocket {
        val sock = if (localOnly) {
            DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        } else {
            DatagramSocket()
        }
        try {
            sock.receiveBufferSize = 4 * 1024 * 1024
            sock.sendBufferSize = 4 * 1024 * 1024
            sock.trafficClass = 0xB8
        } catch (_: Exception) {
        }
        return sock
    }

    suspend fun probeServer(host: String, port: Int = 443, timeoutMs: Int = 900): Long = withContext(Dispatchers.IO) {
        try {
            DatagramSocket().use { s ->
                s.soTimeout = timeoutMs
                val dst = InetSocketAddress(InetAddress.getByName(host), port)
                val probe = byteArrayOf(
                    0x43, 0x8A.toByte(), 0x3F, 0xC1.toByte(), 0x5E,
                    0x00, 0x00, 0x00, 0x01, FLAG_PROBE, 0x00, 0x00
                )
                val t0 = System.nanoTime()
                s.send(DatagramPacket(probe, probe.size, dst))
                val rxBuf = ByteArray(64)
                val rxPkt = DatagramPacket(rxBuf, rxBuf.size)
                s.receive(rxPkt)
                if (rxPkt.length == HDR_LEN && rxBuf[0] == 0x43.toByte() && rxBuf[9] == FLAG_PROBE) {
                    val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                    lastProbeMs = ms
                    ms
                } else {
                    lastProbeMs = -1L
                    -1L
                }
            }
        } catch (_: Exception) {
            lastProbeMs = -1L
            -1L
        }
    }

    fun start(serverHost: String, serverPort: Int = 443): Int {
        stop()
        val resolvedAddr = InetSocketAddress(InetAddress.getByName(serverHost), serverPort)
        val lSock = createTunedSocket(localOnly = true)
        val rSock = createTunedSocket(localOnly = false)

        serverAddr = resolvedAddr
        localSock = lSock
        remoteSock = rSock
        wgClientAddr = null
        activeServerHost = serverHost
        activeServerPort = serverPort
        localPort = lSock.localPort
        dedupSavedCount = 0L
        redunSentCount = 0L
        seqCounter.set(Random.nextInt(1, 0x3FFFFFFF))
        redunQueue.clear()
        runningFlag = true
        isRunning = true

        pacerThread = thread(start = true, isDaemon = true, name = "NetBoostShieldPacer") {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
            }
            while (runningFlag) {
                try {
                    val item = redunQueue.poll(100L, TimeUnit.MILLISECONDS) ?: continue
                    val remNs = item.sendAtNanos - System.nanoTime()
                    if (remNs > 200_000L) {
                        Thread.sleep(remNs / 1_000_000L, (remNs % 1_000_000L).toInt())
                    }
                    val rs = remoteSock ?: continue
                    val dst = serverAddr ?: continue
                    rs.send(DatagramPacket(item.data, item.length, dst))
                    redunSentCount++
                } catch (_: Exception) {
                }
            }
        }

        txThread = thread(start = true, isDaemon = true, name = "NetBoostShieldTx") {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                Thread.currentThread().priority = Thread.MAX_PRIORITY
            } catch (_: Exception) {
            }
            val rxBuf = ByteArray(2048)
            val txBuf = ByteArray(2048)
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)
            while (runningFlag) {
                try {
                    val ls = localSock ?: break
                    rxPkt.setLength(rxBuf.size)
                    ls.receive(rxPkt)
                    val len = rxPkt.length
                    if (len <= 0 || len + HDR_LEN > txBuf.size) continue
                    wgClientAddr = InetSocketAddress(rxPkt.address, rxPkt.port)

                    val seq = seqCounter.incrementAndGet()
                    txBuf[0] = 0x43
                    txBuf[1] = 0x8A.toByte()
                    txBuf[2] = 0x3F
                    txBuf[3] = 0xC1.toByte()
                    txBuf[4] = 0x5E
                    txBuf[5] = (seq ushr 24).toByte()
                    txBuf[6] = (seq ushr 16).toByte()
                    txBuf[7] = (seq ushr 8).toByte()
                    txBuf[8] = seq.toByte()
                    txBuf[9] = FLAG_PRIMARY
                    txBuf[10] = ((len ushr 8) and 0xFF).toByte()
                    txBuf[11] = (len and 0xFF).toByte()
                    System.arraycopy(rxBuf, 0, txBuf, HDR_LEN, len)
                    xorMask(txBuf, HDR_LEN, len, seq)

                    val totalLen = HDR_LEN + len
                    val rs = remoteSock ?: continue
                    val dst = serverAddr ?: continue
                    rs.send(DatagramPacket(txBuf, totalLen, dst))

                    if (len <= REDUN_MAX_PAYLOAD) {
                        val copy = txBuf.copyOf(totalLen)
                        copy[9] = FLAG_REDUN
                        redunQueue.offer(RedunPacket(System.nanoTime() + REDUN_DELAY_NANOS, copy, totalLen))
                    }
                } catch (_: Exception) {
                    if (!runningFlag) break
                }
            }
        }

        rxThread = thread(start = true, isDaemon = true, name = "NetBoostShieldRx") {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                Thread.currentThread().priority = Thread.MAX_PRIORITY
            } catch (_: Exception) {
            }
            val rxBuf = ByteArray(2048)
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)
            val seenSeq = IntArray(DEDUP_WIN)
            val seenMs = LongArray(DEDUP_WIN)
            val seenValid = BooleanArray(DEDUP_WIN)

            while (runningFlag) {
                try {
                    val rs = remoteSock
                    if (rs == null || rs.isClosed) {
                        Thread.sleep(30L)
                        continue
                    }
                    rxPkt.setLength(rxBuf.size)
                    rs.receive(rxPkt)
                    val totalLen = rxPkt.length
                    if (totalLen < HDR_LEN) continue
                    if (rxBuf[0] != 0x43.toByte() || rxBuf[1] != 0x8A.toByte() ||
                        rxBuf[2] != 0x3F.toByte() || rxBuf[3] != 0xC1.toByte() || rxBuf[4] != 0x5E.toByte()
                    ) continue
                    if (rxBuf[9] == FLAG_PROBE) continue

                    val payloadLen = ((rxBuf[10].toInt() and 0xFF) shl 8) or (rxBuf[11].toInt() and 0xFF)
                    if (payloadLen <= 0 || HDR_LEN + payloadLen != totalLen) continue

                    val seq = ((rxBuf[5].toInt() and 0xFF) shl 24) or
                        ((rxBuf[6].toInt() and 0xFF) shl 16) or
                        ((rxBuf[7].toInt() and 0xFF) shl 8) or
                        (rxBuf[8].toInt() and 0xFF)

                    val now = System.currentTimeMillis()
                    val slot = seq and (DEDUP_WIN - 1)
                    if (seenValid[slot] && seenSeq[slot] == seq && (now - seenMs[slot]) < 5000L) {
                        dedupSavedCount++
                        continue
                    }
                    seenValid[slot] = true
                    seenSeq[slot] = seq
                    seenMs[slot] = now

                    xorMask(rxBuf, HDR_LEN, payloadLen, seq)
                    val client = wgClientAddr ?: continue
                    val ls = localSock ?: continue
                    ls.send(DatagramPacket(rxBuf, HDR_LEN, payloadLen, client))
                } catch (_: Exception) {
                    if (!runningFlag) break
                }
            }
        }

        return localPort
    }

    fun rebindUpstream() {
        if (!runningFlag) return
        try {
            val oldSock = remoteSock
            remoteSock = createTunedSocket(localOnly = false)
            try { oldSock?.close() } catch (_: Exception) {}
        } catch (_: Exception) {
        }
    }

    fun stop() {
        runningFlag = false
        isRunning = false
        localPort = 0
        redunQueue.clear()
        try { localSock?.close() } catch (_: Exception) {}
        try { remoteSock?.close() } catch (_: Exception) {}
        localSock = null
        remoteSock = null
        wgClientAddr = null
        txThread?.interrupt()
        rxThread?.interrupt()
        pacerThread?.interrupt()
        txThread = null
        rxThread = null
        pacerThread = null
    }
}

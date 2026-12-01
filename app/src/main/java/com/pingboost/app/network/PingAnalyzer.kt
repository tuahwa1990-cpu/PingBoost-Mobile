package com.pingboost.app.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs

data class NetworkStats(val pingMs: Long, val jitterMs: Long, val isReachable: Boolean)

class PingAnalyzer {
    private var lastPing: Long = 0L
    suspend fun measureServer(host: String, port: Int = 443): NetworkStats = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
            val currentPing = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            val jitter = if (lastPing == 0L) 0L else abs(currentPing - lastPing)
            lastPing = currentPing
            NetworkStats(currentPing, jitter, true)
        } catch (e: Exception) {
            NetworkStats(-1L, 0L, false)
        }
    }
    fun reset() { lastPing = 0L }
}

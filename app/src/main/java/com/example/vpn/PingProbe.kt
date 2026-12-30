package com.example.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Lightweight real TCP RTT probe to measure network latency before/during fake lag shaping.
 */
object PingProbe {
    suspend fun measureTcpRttMs(
        host: String = "1.1.1.1",
        port: Int = 53,
        timeoutMs: Int = 3500
    ): Int? = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            ((System.nanoTime() - start) / 1_000_000L).toInt().coerceAtLeast(1)
        }.getOrNull()
    }
}

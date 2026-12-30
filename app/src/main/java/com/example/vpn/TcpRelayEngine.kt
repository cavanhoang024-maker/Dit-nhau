package com.example.vpn

import android.net.VpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Minimal user-space IPv4 TCP relay using protected SocketChannels so TCP traffic
 * (HTTP/HTTPS/sockets) continues flowing through the local VPN while shaped.
 */
class TcpRelayEngine(
    private val vpnService: VpnService,
    private val scope: CoroutineScope,
    private val emitToTun: (ipv4Packet: ByteArray, info: Ipv4PacketInfo, srcEndpoint: String) -> Unit
) {

    private data class TcpFlowKey(
        val srcIp: String,
        val srcPort: Int,
        val dstIp: String,
        val dstPort: Int
    )

    private data class OutgoingTcpItem(
        val seq: Long,
        val payload: ByteArray?,
        val finFlag: Boolean,
        val infoRef: Ipv4PacketInfo
    )

    private class TcpSession(
        val key: TcpFlowKey,
        val clientIp: ByteArray,
        val serverIp: ByteArray,
        val clientPort: Int,
        val serverPort: Int,
        @Volatile var serverSeq: Long,
        @Volatile var clientAck: Long,
        @Volatile var channel: SocketChannel? = null,
        @Volatile var readerJob: Job? = null,
        @Volatile var closed: Boolean = false,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis(),
        val writeLock: Any = Any(),
        val pendingWrites: ArrayDeque<OutgoingTcpItem> = ArrayDeque(),
        var drainRunning: Boolean = false
    )

    private val sessions = ConcurrentHashMap<TcpFlowKey, TcpSession>()

    fun activeFlowCount(): Int = sessions.size

    fun handleOutgoingPacket(raw: ByteArray, info: Ipv4PacketInfo) {
        val key = TcpFlowKey(
            srcIp = IpPacketUtils.formatIpv4(info.srcIp),
            srcPort = info.srcPort,
            dstIp = IpPacketUtils.formatIpv4(info.dstIp),
            dstPort = info.dstPort
        )
        val isSyn = (info.tcpFlags and Ipv4PacketInfo.TCP_SYN) != 0
        val isFin = (info.tcpFlags and Ipv4PacketInfo.TCP_FIN) != 0
        val isRst = (info.tcpFlags and Ipv4PacketInfo.TCP_RST) != 0
        val isAck = (info.tcpFlags and Ipv4PacketInfo.TCP_ACK) != 0

        if (isRst) {
            closeSession(key)
            return
        }

        if (isSyn && !isAck) {
            sessions[key]?.let { closeSession(it) }
            val initialServerSeq = (Random.nextInt(10000, Int.MAX_VALUE)).toLong()
            val session = TcpSession(
                key = key,
                clientIp = info.srcIp.copyOf(),
                serverIp = info.dstIp.copyOf(),
                clientPort = info.srcPort,
                serverPort = info.dstPort,
                serverSeq = initialServerSeq,
                clientAck = (info.tcpSeq + 1L) and 0xFFFFFFFFL
            )
            sessions[key] = session

            scope.launch(Dispatchers.IO) {
                connectUpstream(session, info)
            }
            return
        }

        val session = sessions[key] ?: return
        session.lastActiveMs = System.currentTimeMillis()

        if (info.payloadLength > 0 || isFin) {
            val payload = if (info.payloadLength > 0) {
                raw.copyOfRange(info.payloadOffset, info.payloadOffset + info.payloadLength)
            } else {
                null
            }
            val shouldLaunchDrain: Boolean
            synchronized(session.writeLock) {
                if (session.closed) return
                // Bound queued writes per session to prevent unbounded memory growth
                if (session.pendingWrites.size < 256) {
                    session.pendingWrites.addLast(OutgoingTcpItem(info.tcpSeq, payload, isFin, info))
                }
                if (!session.drainRunning) {
                    session.drainRunning = true
                    shouldLaunchDrain = true
                } else {
                    shouldLaunchDrain = false
                }
            }
            if (shouldLaunchDrain) {
                scope.launch(Dispatchers.IO) {
                    drainOutgoingWrites(session)
                }
            }
        }
    }

    private fun drainOutgoingWrites(session: TcpSession) {
        while (true) {
            val item: OutgoingTcpItem
            val activeChannel: SocketChannel
            synchronized(session.writeLock) {
                if (session.closed || session.pendingWrites.isEmpty()) {
                    session.drainRunning = false
                    return
                }
                val ch = session.channel
                if (ch == null || !ch.isConnected) {
                    val first = session.pendingWrites.first()
                    if (first.payload == null && first.finFlag) {
                        session.pendingWrites.removeFirst()
                        session.clientAck = (first.seq + 1L) and 0xFFFFFFFFL
                        sendControlPacket(session, Ipv4PacketInfo.TCP_FIN or Ipv4PacketInfo.TCP_ACK, first.infoRef)
                        session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
                        session.drainRunning = false
                        closeSession(session)
                        return
                    }
                    session.drainRunning = false
                    return
                }
                activeChannel = ch
                item = session.pendingWrites.removeFirst()
            }

            synchronized(session.writeLock) {
                if (session.closed) {
                    session.drainRunning = false
                    return
                }
                val payload = item.payload
                val segEnd = (item.seq + (payload?.size?.toLong() ?: 0L)) and 0xFFFFFFFFL
                if (payload != null) {
                    val fromSeq = seqDiff(item.seq, session.clientAck)
                    val diffFromAck = seqDiff(segEnd, session.clientAck)
                    if (fromSeq <= 0 && diffFromAck > 0) {
                        val skip = (-fromSeq).coerceIn(0, payload.size)
                        val newLen = payload.size - skip
                        if (newLen > 0) {
                            runCatching {
                                val buf = ByteBuffer.wrap(payload, skip, newLen)
                                while (buf.hasRemaining() && !session.closed) {
                                    activeChannel.write(buf)
                                }
                                session.clientAck = segEnd
                                sendControlPacket(
                                    session = session,
                                    flags = Ipv4PacketInfo.TCP_ACK,
                                    infoRef = item.infoRef
                                )
                            }.onFailure {
                                session.drainRunning = false
                                sendRstAndClose(session, item.infoRef)
                                return
                            }
                        }
                    } else if (diffFromAck <= 0) {
                        // Duplicate already-ACKed segment: re-ACK without rewriting payload
                        sendControlPacket(
                            session = session,
                            flags = Ipv4PacketInfo.TCP_ACK,
                            infoRef = item.infoRef
                        )
                    }
                }
                if (item.finFlag && !session.closed && seqDiff(segEnd, session.clientAck) <= 0) {
                    session.clientAck = (segEnd + 1L) and 0xFFFFFFFFL
                    sendControlPacket(session, Ipv4PacketInfo.TCP_FIN or Ipv4PacketInfo.TCP_ACK, item.infoRef)
                    session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
                    session.drainRunning = false
                    closeSession(session)
                    return
                }
            }
        }
    }

    /** Wrap-safe signed 32-bit TCP sequence difference (a - b). */
    private fun seqDiff(a: Long, b: Long): Int = ((a - b) and 0xFFFFFFFFL).toInt()

    private fun connectUpstream(session: TcpSession, synInfo: Ipv4PacketInfo) {
        var channel: SocketChannel? = null
        try {
            val ch = SocketChannel.open()
            channel = ch
            if (!vpnService.protect(ch.socket())) {
                runCatching { ch.close() }
                sendRstAndClose(session, synInfo)
                return
            }
            ch.configureBlocking(true)
            ch.socket().tcpNoDelay = true
            ch.socket().keepAlive = true
            ch.socket().connect(InetSocketAddress(synInfo.dstAddress(), session.serverPort), 10_000)

            if (session.closed) {
                runCatching { ch.close() }
                return
            }

            session.channel = ch
            var shouldDrain = false
            synchronized(session.writeLock) {
                if (session.closed) {
                    runCatching { ch.close() }
                    return
                }
                // Send SYN-ACK to client
                val synAckPacket = IpPacketUtils.buildTcpPacket(
                    srcIp = session.serverIp,
                    dstIp = session.clientIp,
                    srcPort = session.serverPort,
                    dstPort = session.clientPort,
                    seqNum = session.serverSeq,
                    ackNum = session.clientAck,
                    flags = Ipv4PacketInfo.TCP_SYN or Ipv4PacketInfo.TCP_ACK
                )
                session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
                val parsed = IpPacketUtils.parseIpv4(synAckPacket, synAckPacket.size)
                if (parsed != null) {
                    emitToTun(synAckPacket, parsed, parsed.srcEndpoint())
                }
                if (session.pendingWrites.isNotEmpty() && !session.drainRunning) {
                    session.drainRunning = true
                    shouldDrain = true
                }
            }
            if (shouldDrain) {
                scope.launch(Dispatchers.IO) { drainOutgoingWrites(session) }
            }

            session.readerJob = scope.launch(Dispatchers.IO) {
                readUpstreamLoop(session, ch)
            }
        } catch (_: Exception) {
            runCatching { channel?.close() }
            sendRstAndClose(session, synInfo)
        }
    }

    private suspend fun readUpstreamLoop(session: TcpSession, channel: SocketChannel) {
        val readBuf = ByteBuffer.allocate(1400)
        try {
            while (scope.isActive && !session.closed && channel.isConnected) {
                readBuf.clear()
                val read = channel.read(readBuf)
                if (read <= 0) {
                    if (read == -1) break
                    delay(10)
                    continue
                }
                session.lastActiveMs = System.currentTimeMillis()
                readBuf.flip()
                val data = ByteArray(read)
                readBuf.get(data)

                synchronized(session.writeLock) {
                    if (session.closed) break
                    val packet = IpPacketUtils.buildTcpPacket(
                        srcIp = session.serverIp,
                        dstIp = session.clientIp,
                        srcPort = session.serverPort,
                        dstPort = session.clientPort,
                        seqNum = session.serverSeq,
                        ackNum = session.clientAck,
                        flags = Ipv4PacketInfo.TCP_PSH or Ipv4PacketInfo.TCP_ACK,
                        payload = data,
                        payloadLength = data.size
                    )
                    session.serverSeq = (session.serverSeq + data.size.toLong()) and 0xFFFFFFFFL
                    val parsed = IpPacketUtils.parseIpv4(packet, packet.size)
                    if (parsed != null) {
                        emitToTun(packet, parsed, parsed.srcEndpoint())
                    }
                }
            }
        } catch (_: Exception) {
            // Upstream closed or reset
        } finally {
            if (!session.closed) {
                synchronized(session.writeLock) {
                    if (!session.closed) {
                        val finPacket = IpPacketUtils.buildTcpPacket(
                            srcIp = session.serverIp,
                            dstIp = session.clientIp,
                            srcPort = session.serverPort,
                            dstPort = session.clientPort,
                            seqNum = session.serverSeq,
                            ackNum = session.clientAck,
                            flags = Ipv4PacketInfo.TCP_FIN or Ipv4PacketInfo.TCP_ACK
                        )
                        val parsed = IpPacketUtils.parseIpv4(finPacket, finPacket.size)
                        if (parsed != null) {
                            emitToTun(finPacket, parsed, parsed.srcEndpoint())
                        }
                        closeSession(session)
                    }
                }
            }
        }
    }

    private fun sendControlPacket(session: TcpSession, flags: Int, infoRef: Ipv4PacketInfo) {
        val pkt = IpPacketUtils.buildTcpPacket(
            srcIp = session.serverIp,
            dstIp = session.clientIp,
            srcPort = session.serverPort,
            dstPort = session.clientPort,
            seqNum = session.serverSeq,
            ackNum = session.clientAck,
            flags = flags
        )
        val parsed = IpPacketUtils.parseIpv4(pkt, pkt.size) ?: infoRef
        emitToTun(pkt, parsed, parsed.srcEndpoint())
    }

    private fun sendRstAndClose(session: TcpSession, infoRef: Ipv4PacketInfo) {
        if (!session.closed) {
            val rst = IpPacketUtils.buildTcpPacket(
                srcIp = session.serverIp,
                dstIp = session.clientIp,
                srcPort = session.serverPort,
                dstPort = session.clientPort,
                seqNum = session.serverSeq,
                ackNum = session.clientAck,
                flags = Ipv4PacketInfo.TCP_RST or Ipv4PacketInfo.TCP_ACK
            )
            val parsed = IpPacketUtils.parseIpv4(rst, rst.size) ?: infoRef
            emitToTun(rst, parsed, parsed.srcEndpoint())
        }
        closeSession(session)
    }

    fun pruneIdle(maxIdleMs: Long = 60_000L) {
        val now = System.currentTimeMillis()
        sessions.values.toList().forEach { session ->
            if (now - session.lastActiveMs > maxIdleMs) {
                closeSession(session)
            }
        }
    }

    private fun closeSession(key: TcpFlowKey) {
        val s = sessions.remove(key) ?: return
        s.closed = true
        s.pendingWrites.clear()
        s.readerJob?.cancel()
        runCatching { s.channel?.close() }
    }

    private fun closeSession(session: TcpSession) {
        sessions.remove(session.key, session)
        session.closed = true
        session.pendingWrites.clear()
        session.readerJob?.cancel()
        runCatching { session.channel?.close() }
    }

    fun closeAll() {
        sessions.values.toList().forEach { closeSession(it) }
    }
}

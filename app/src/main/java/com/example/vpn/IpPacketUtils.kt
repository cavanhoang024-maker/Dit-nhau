package com.example.vpn

import java.net.InetAddress

data class Ipv4PacketInfo(
    val version: Int,
    val ihlBytes: Int,
    val totalLength: Int,
    val protocol: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val payloadOffset: Int,
    val payloadLength: Int,
    val tcpFlags: Int = 0,
    val tcpSeq: Long = 0L,
    val tcpAck: Long = 0L
) {
    val protocolName: String
        get() = when (protocol) {
            PROTO_TCP -> "TCP"
            PROTO_UDP -> "UDP"
            PROTO_ICMP -> "ICMP"
            else -> "IP$protocol"
        }

    fun dstEndpoint(): String {
        val ip = IpPacketUtils.formatIpv4(dstIp)
        return if (protocol == PROTO_TCP || protocol == PROTO_UDP) "$ip:$dstPort" else ip
    }

    fun srcEndpoint(): String {
        val ip = IpPacketUtils.formatIpv4(srcIp)
        return if (protocol == PROTO_TCP || protocol == PROTO_UDP) "$ip:$srcPort" else ip
    }

    fun dstAddress(): InetAddress = InetAddress.getByAddress(dstIp)
    fun srcAddress(): InetAddress = InetAddress.getByAddress(srcIp)

    companion object {
        const val PROTO_ICMP = 1
        const val PROTO_TCP = 6
        const val PROTO_UDP = 17

        const val TCP_FIN = 0x01
        const val TCP_SYN = 0x02
        const val TCP_RST = 0x04
        const val TCP_PSH = 0x08
        const val TCP_ACK = 0x10
    }
}

object IpPacketUtils {

    fun parseIpv4(raw: ByteArray, length: Int): Ipv4PacketInfo? {
        if (length < 20) return null
        val versionAndIhl = raw[0].toInt() and 0xFF
        val version = versionAndIhl ushr 4
        if (version != 4) return null
        val ihlBytes = (versionAndIhl and 0x0F) * 4
        if (ihlBytes < 20 || length < ihlBytes) return null

        val totalLength = readU16(raw, 2).coerceAtMost(length)
        if (totalLength < ihlBytes) return null
        val protocol = raw[9].toInt() and 0xFF
        val srcIp = raw.copyOfRange(12, 16)
        val dstIp = raw.copyOfRange(16, 20)

        var srcPort = 0
        var dstPort = 0
        var payloadOffset = ihlBytes
        var payloadLength = (totalLength - ihlBytes).coerceAtLeast(0)
        var tcpFlags = 0
        var tcpSeq = 0L
        var tcpAck = 0L

        when (protocol) {
            Ipv4PacketInfo.PROTO_UDP -> {
                if (totalLength < ihlBytes + 8) return null
                srcPort = readU16(raw, ihlBytes)
                dstPort = readU16(raw, ihlBytes + 2)
                payloadOffset = ihlBytes + 8
                val udpLen = readU16(raw, ihlBytes + 4)
                payloadLength = (udpLen - 8).coerceIn(0, totalLength - payloadOffset)
            }
            Ipv4PacketInfo.PROTO_TCP -> {
                if (totalLength < ihlBytes + 20) return null
                srcPort = readU16(raw, ihlBytes)
                dstPort = readU16(raw, ihlBytes + 2)
                tcpSeq = readU32(raw, ihlBytes + 4)
                tcpAck = readU32(raw, ihlBytes + 8)
                val dataOffsetBytes = ((raw[ihlBytes + 12].toInt() and 0xF0) ushr 4) * 4
                if (dataOffsetBytes < 20 || totalLength < ihlBytes + dataOffsetBytes) return null
                tcpFlags = raw[ihlBytes + 13].toInt() and 0xFF
                payloadOffset = ihlBytes + dataOffsetBytes
                payloadLength = (totalLength - payloadOffset).coerceAtLeast(0)
            }
        }

        return Ipv4PacketInfo(
            version = version,
            ihlBytes = ihlBytes,
            totalLength = totalLength,
            protocol = protocol,
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            payloadOffset = payloadOffset,
            payloadLength = payloadLength,
            tcpFlags = tcpFlags,
            tcpSeq = tcpSeq,
            tcpAck = tcpAck
        )
    }

    fun buildUdpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray,
        payloadLength: Int
    ): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalLen = ipHeaderLen + udpHeaderLen + payloadLength
        val packet = ByteArray(totalLen)

        // IPv4 Header
        packet[0] = 0x45.toByte()
        packet[1] = 0
        writeU16(packet, 2, totalLen)
        writeU16(packet, 4, (System.nanoTime() and 0xFFFF).toInt())
        writeU16(packet, 6, 0x4000) // DF
        packet[8] = 64 // TTL
        packet[9] = Ipv4PacketInfo.PROTO_UDP.toByte()
        System.arraycopy(srcIp, 0, packet, 12, 4)
        System.arraycopy(dstIp, 0, packet, 16, 4)
        val ipCsum = computeChecksum(packet, 0, ipHeaderLen)
        writeU16(packet, 10, ipCsum)

        // UDP Header
        writeU16(packet, ipHeaderLen, srcPort)
        writeU16(packet, ipHeaderLen + 2, dstPort)
        val udpLen = udpHeaderLen + payloadLength
        writeU16(packet, ipHeaderLen + 4, udpLen)
        System.arraycopy(payload, 0, packet, ipHeaderLen + udpHeaderLen, payloadLength)
        val udpCsum = computeTransportChecksum(
            srcIp = srcIp,
            dstIp = dstIp,
            protocol = Ipv4PacketInfo.PROTO_UDP,
            segment = packet,
            segmentOffset = ipHeaderLen,
            segmentLength = udpLen
        )
        writeU16(packet, ipHeaderLen + 6, if (udpCsum == 0) 0xFFFF else udpCsum)

        return packet
    }

    fun buildTcpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        seqNum: Long,
        ackNum: Long,
        flags: Int,
        windowSize: Int = 65535,
        payload: ByteArray = ByteArray(0),
        payloadLength: Int = 0
    ): ByteArray {
        val ipHeaderLen = 20
        val tcpHeaderLen = 20
        val totalLen = ipHeaderLen + tcpHeaderLen + payloadLength
        val packet = ByteArray(totalLen)

        // IPv4 Header
        packet[0] = 0x45.toByte()
        packet[1] = 0
        writeU16(packet, 2, totalLen)
        writeU16(packet, 4, (System.nanoTime() and 0xFFFF).toInt())
        writeU16(packet, 6, 0x4000) // DF
        packet[8] = 64 // TTL
        packet[9] = Ipv4PacketInfo.PROTO_TCP.toByte()
        System.arraycopy(srcIp, 0, packet, 12, 4)
        System.arraycopy(dstIp, 0, packet, 16, 4)
        val ipCsum = computeChecksum(packet, 0, ipHeaderLen)
        writeU16(packet, 10, ipCsum)

        // TCP Header
        val tcpOff = ipHeaderLen
        writeU16(packet, tcpOff, srcPort)
        writeU16(packet, tcpOff + 2, dstPort)
        writeU32(packet, tcpOff + 4, seqNum)
        writeU32(packet, tcpOff + 8, ackNum)
        packet[tcpOff + 12] = 0x50.toByte() // 5 * 4 = 20 bytes
        packet[tcpOff + 13] = (flags and 0xFF).toByte()
        writeU16(packet, tcpOff + 14, windowSize.coerceIn(0, 65535))
        if (payloadLength > 0) {
            System.arraycopy(payload, 0, packet, tcpOff + tcpHeaderLen, payloadLength)
        }
        val tcpLen = tcpHeaderLen + payloadLength
        val tcpCsum = computeTransportChecksum(
            srcIp = srcIp,
            dstIp = dstIp,
            protocol = Ipv4PacketInfo.PROTO_TCP,
            segment = packet,
            segmentOffset = tcpOff,
            segmentLength = tcpLen
        )
        writeU16(packet, tcpOff + 16, tcpCsum)

        return packet
    }

    fun formatIpv4(ip: ByteArray): String =
        "${ip[0].toInt() and 0xFF}.${ip[1].toInt() and 0xFF}.${ip[2].toInt() and 0xFF}.${ip[3].toInt() and 0xFF}"

    fun readU16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    fun readU32(buf: ByteArray, offset: Int): Long =
        ((buf[offset].toLong() and 0xFFL) shl 24) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 8) or
            (buf[offset + 3].toLong() and 0xFFL)

    fun writeU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (value and 0xFF).toByte()
    }

    fun writeU32(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = ((value ushr 24) and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 3] = (value and 0xFFL).toByte()
    }

    fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += readU16(data, i).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((data[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun computeTransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        segment: ByteArray,
        segmentOffset: Int,
        segmentLength: Int
    ): Int {
        var sum = 0L
        sum += readU16(srcIp, 0).toLong()
        sum += readU16(srcIp, 2).toLong()
        sum += readU16(dstIp, 0).toLong()
        sum += readU16(dstIp, 2).toLong()
        sum += protocol.toLong()
        sum += segmentLength.toLong()

        var i = segmentOffset
        val end = segmentOffset + segmentLength
        while (i + 1 < end) {
            sum += readU16(segment, i).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((segment[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }
}

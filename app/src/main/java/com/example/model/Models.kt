package com.example.model

import androidx.compose.runtime.Immutable

enum class DesyncMode(
    val title: String,
    val shortTitle: String,
    val description: String
) {
    FREEZE_V3(
        title = "Freeze V3 (Giữ UDP RX)",
        shortTitle = "Freeze V3",
        description = "Giữ cố định gói UDP nhận về (payload 50–600 B, mọi cổng trừ DNS 53), không random, xả FIFO khi tắt."
    ),
    GHOST_V3(
        title = "Ghost V3 (Lọc UDP TX)",
        shortTitle = "Ghost V3",
        description = "Bỏ qua cổng/gói nhỏ, drop UDP gửi ra 55–205 B và tùy chọn ngắt nhánh (short-circuit) gói ngoài khoảng."
    ),
    TELE_V3(
        title = "Tele V3 (Giữ TX + Replay)",
        shortTitle = "Tele V3",
        description = "Giữ gói UDP gửi ra (50–600 B) theo FIFO chuẩn, phát lại thích ứng chống vượt gói khi tắt; tùy chọn heuristic."
    ),
    FREEZE(
        title = "Freeze (Giữ RX)",
        shortTitle = "Freeze",
        description = "Chỉ giữ chiều xuống (DOWN/RX) trong hàng đợi, chiều gửi (TX) vẫn thông."
    ),
    TELE(
        title = "Tele (Giữ TX → Xả FIFO)",
        shortTitle = "Tele",
        description = "Giữ toàn bộ chiều gửi (TX) theo FIFO rồi xả dồn khi tắt hoặc hết chu kỳ, RX vẫn thông."
    ),
    LAG_SWITCH(
        title = "Lag Switch (Ngắt / Giữ nhanh)",
        shortTitle = "Lag Switch",
        description = "Bật/tắt ngắt hoặc giữ gói theo chiều chọn (TX/RX/Hai chiều), hỗ trợ tự nhả an toàn và xả FIFO."
    )
}

enum class ProtocolFilter(val label: String) {
    ALL("Tất cả"),
    UDP("UDP"),
    TCP("TCP"),
    ICMP("ICMP")
}

enum class DirectionFilter(val label: String) {
    BOTH("Hai chiều"),
    UPLINK_TX("TX (Gửi)"),
    DOWNLINK_RX("RX (Nhận)")
}

enum class ThrottlePolicy(val label: String) {
    QUEUE_DELAY("Xếp hàng"),
    TAIL_DROP("Tail-Drop"),
    ADAPTIVE_RED("RED")
}

enum class JitterAlgorithm(val label: String) {
    UNIFORM("Đều"),
    GAUSSIAN("Gauss"),
    SPIKE("Xung")
}

enum class ButtonAccent(val label: String, val hex: Long) {
    CYAN("Xanh", 0xFF00E5FF),
    VIOLET("Tím", 0xFFB388FF),
    AMBER("Vàng", 0xFFFFB300),
    CORAL("Đỏ", 0xFFFF4D6D),
    EMERALD("Lục", 0xFF00E676)
}

enum class SplitTunnelMode(val label: String, val description: String) {
    ALL_APPS("Tất cả ứng dụng", "Áp dụng cho toàn bộ lưu lượng thiết bị."),
    ALLOW_LIST("Chỉ app đã chọn", "Chỉ đưa các ứng dụng đã đánh dấu qua VPN."),
    BYPASS_LIST("Loại trừ app đã chọn", "Các ứng dụng đã đánh dấu sẽ đi thẳng.")
}

enum class PacketAction(val label: String) {
    PASS("PASS"),
    DELAY("TRỄ"),
    DESYNC("DESYNC"),
    REORDER("ĐẢO"),
    DROP("MẤT"),
    THROTTLE("BÓP")
}

enum class ShapingReason(val code: String) {
    NONE(""),
    CONFIG_DISABLED("CONFIG_DISABLED"),
    DIRECTION_MISS("DIRECTION_MISS"),
    PROTOCOL_MISS("PROTOCOL_MISS"),
    COMMON_PORT_BYPASS("COMMON_PORT_BYPASS"),
    SMALL_PAYLOAD_BYPASS("SMALL_PAYLOAD_BYPASS"),
    PORT_MISS("PORT_MISS"),
    SIZE_MISS("SIZE_MISS"),
    HEURISTIC_MISS("HEURISTIC_MISS"),
    TELE_RX_HEURISTIC("TELE_RX_HEURISTIC"),
    TELE_MODE_DROP("TELE_MODE_DROP"),
    TELE_MODE_PASS("TELE_MODE_PASS"),
    ENQUEUED("ENQUEUED"),
    HOLD_FIFO("HOLD_FIFO"),
    GHOST_DROP("GHOST_DROP"),
    GHOST_SHORT_CIRCUIT("GHOST_SHORT_CIRCUIT"),
    REPLAY_SUPPRESSED("REPLAY_SUPPRESSED"),
    ANTI_999_SHIELD("ANTI_999_SHIELD"),
    LOSS_DROP("LOSS_DROP"),
    QUEUE_OVERFLOW("QUEUE_OVERFLOW"),
    MANUAL_BURST("MANUAL_BURST"),
    AUTO_OFF("AUTO_OFF"),
    OTHER_EFFECT("OTHER_EFFECT")
}

@Immutable
data class ParameterLimits(
    val maxDelayMs: Int,
    val maxJitterMs: Int,
    val maxLossPercent: Int,
    val minBurstMs: Int,
    val maxBurstMs: Int,
    val maxReorderDepth: Int,
    val minSplitRatio: Float,
    val maxSplitRatio: Float,
    val minMtu: Int,
    val maxBandwidthKbps: Int,
    val maxPacketSizeBytes: Int,
    val isUnlocked: Boolean
) {
    companion object {
        val UNLIMITED = ParameterLimits(
            maxDelayMs = 10000,
            maxJitterMs = 5000,
            maxLossPercent = 100,
            minBurstMs = 50,
            maxBurstMs = 15000,
            maxReorderDepth = 32,
            minSplitRatio = 0.1f,
            maxSplitRatio = 10.0f,
            minMtu = 576,
            maxBandwidthKbps = 50000,
            maxPacketSizeBytes = 65535,
            isUnlocked = true
        )

        val STANDARD = UNLIMITED
    }
}

@Immutable
data class DesyncConfig(
    val enabled: Boolean = true,
    val mode: DesyncMode = DesyncMode.FREEZE_V3,
    // Independent TX / RX traffic shaping
    val baseDelayMs: Int = 0,            // TX delay (ms)
    val rxDelayMs: Int = 0,              // RX delay (ms)
    val jitterMs: Int = 0,               // Random +/- jitter (ms) — ignored for FREEZE_V3
    val jitterAlgorithm: JitterAlgorithm = JitterAlgorithm.UNIFORM,
    val packetLossPercent: Int = 0,      // TX packet loss (%)
    val rxLossPercent: Int = 0,          // RX packet loss (%)
    val gilbertBurstLoss: Boolean = false, // 2-state Markov burst loss — ignored for FREEZE_V3
    // Advanced bandwidth shaping (Two-Rate HTB Token Bucket + PPS caps + Queue policy)
    val bitrateCapBps: Long = 0L,        // TX bandwidth cap (bps)
    val rxBitrateCapBps: Long = 0L,      // RX bandwidth cap (bps)
    val txPpsCap: Int = 0,               // TX packets/sec cap (0 = unlimited)
    val rxPpsCap: Int = 0,               // RX packets/sec cap (0 = unlimited)
    val burstSizeKb: Int = 16,           // Token bucket burst allowance (KB)
    val throttlePolicy: ThrottlePolicy = ThrottlePolicy.QUEUE_DELAY,
    val bandwidthCapKbps: Int = 0,       // Legacy fallback kbps
    // Packet & duplication controls
    val duplicatePercent: Int = 0,
    val duplicateCount: Int = 2,
    val duplicateGapMs: Int = 18,
    val reorderDepth: Int = 0,
    val protocolFilter: ProtocolFilter = ProtocolFilter.ALL,
    val directionFilter: DirectionFilter = DirectionFilter.DOWNLINK_RX,
    val minPacketBytes: Int = 0,
    val maxPacketBytes: Int = 65535,
    // Hold / Cycle behavior
    val continuousHold: Boolean = true,
    val flushOnStop: Boolean = true,
    val burstHoldMs: Int = 1500,
    val burstCooldownMs: Int = 400,
    // Lag Switch configuration (manual or timed hold/drop toggle)
    val lagSwitchDropMode: Boolean = false,
    val lagSwitchAutoOffMs: Int = 0,
    // V3 advanced filtering & replay configuration (Freeze V3 / Ghost V3 / Tele V3)
    val usePayloadLength: Boolean = false,
    val strictSizeBounds: Boolean = false,
    val sizeJitterLo: Int = 0,
    val sizeJitterHi: Int = 0,
    val portRangeEnabled: Boolean = false,
    val portMin: Int = 0,
    val portMax: Int = 65535,
    val secondaryPortRangeEnabled: Boolean = false,
    val secondaryPortMin: Int = 0,
    val secondaryPortMax: Int = 65535,
    val bypassCommonPorts: Boolean = false,
    val bypassRxCommonPorts: Boolean = false,
    val bypassMinPayloadBytes: Int = 0,
    val shortCircuit: Boolean = false,
    val heuristicEnabled: Boolean = false,
    val heuristicByteOffset: Int = 4,
    val heuristicThreshold: Int = 15,
    val teleMode: Int = 0,
    val replayIntervalMs: Int = 0,
    // Anti-999+ Guard (global)
    val anti999Enabled: Boolean = true,
    val anti999MaxHoldMs: Int = 3500,
    val anti999MaxDelayMs: Int = 900,
    val anti999KeepaliveIntervalMs: Int = 1200,
    val anti999RecoveryMs: Int = 400,
    // Global VPN / Isolation (default stackEffects = false so each button runs independently)
    val mtu: Int = 1500,
    val dnsServer: String = "1.1.1.1",
    val bypassLan: Boolean = true,
    val manualBurstMs: Int = 1200,
    val stackEffects: Boolean = false,
    val autoClearCache: Boolean = true,
    val autoClearOnToggle: Boolean = true,
    val autoClearCacheIntervalSec: Int = 30,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.ALL_APPS,
    val selectedPackages: Set<String> = emptySet()
) {
    fun clampedTo(limits: ParameterLimits = ParameterLimits.UNLIMITED): DesyncConfig = copy(
        baseDelayMs = baseDelayMs.coerceIn(0, limits.maxDelayMs),
        rxDelayMs = rxDelayMs.coerceIn(0, limits.maxDelayMs),
        jitterMs = if (mode == DesyncMode.FREEZE_V3) 0 else jitterMs.coerceIn(0, limits.maxJitterMs),
        packetLossPercent = packetLossPercent.coerceIn(0, limits.maxLossPercent),
        rxLossPercent = rxLossPercent.coerceIn(0, limits.maxLossPercent),
        gilbertBurstLoss = if (mode == DesyncMode.FREEZE_V3) false else gilbertBurstLoss,
        duplicatePercent = duplicatePercent.coerceIn(0, 100),
        duplicateCount = duplicateCount.coerceIn(1, 8),
        duplicateGapMs = duplicateGapMs.coerceIn(0, 200),
        burstHoldMs = burstHoldMs.coerceIn(limits.minBurstMs, limits.maxBurstMs),
        burstCooldownMs = burstCooldownMs.coerceIn(0, limits.maxBurstMs),
        reorderDepth = reorderDepth.coerceIn(0, limits.maxReorderDepth),
        mtu = mtu.coerceIn(limits.minMtu, 1500),
        bandwidthCapKbps = bandwidthCapKbps.coerceIn(0, limits.maxBandwidthKbps),
        bitrateCapBps = bitrateCapBps.coerceIn(0L, 50_000_000L),
        rxBitrateCapBps = rxBitrateCapBps.coerceIn(0L, 50_000_000L),
        txPpsCap = txPpsCap.coerceIn(0, 5000),
        rxPpsCap = rxPpsCap.coerceIn(0, 5000),
        burstSizeKb = burstSizeKb.coerceIn(1, 512),
        minPacketBytes = minPacketBytes.coerceIn(0, 1500),
        maxPacketBytes = maxPacketBytes.coerceIn(1, limits.maxPacketSizeBytes),
        lagSwitchAutoOffMs = lagSwitchAutoOffMs.coerceIn(0, 15000),
        strictSizeBounds = if (mode == DesyncMode.FREEZE_V3) false else strictSizeBounds,
        sizeJitterLo = if (mode == DesyncMode.FREEZE_V3) 0 else sizeJitterLo.coerceIn(0, 100),
        sizeJitterHi = if (mode == DesyncMode.FREEZE_V3) 0 else sizeJitterHi.coerceIn(0, 200),
        portMin = portMin.coerceIn(0, 65535),
        portMax = portMax.coerceIn(0, 65535),
        secondaryPortMin = secondaryPortMin.coerceIn(0, 65535),
        secondaryPortMax = secondaryPortMax.coerceIn(0, 65535),
        bypassMinPayloadBytes = bypassMinPayloadBytes.coerceIn(0, 512),
        heuristicByteOffset = heuristicByteOffset.coerceIn(0, 64),
        heuristicThreshold = heuristicThreshold.coerceIn(0, 255),
        teleMode = if (teleMode in setOf(0, 1, 2, 4, 9)) teleMode else 0,
        replayIntervalMs = replayIntervalMs.coerceIn(0, 100),
        anti999MaxHoldMs = anti999MaxHoldMs.coerceIn(800, 12000),
        anti999MaxDelayMs = anti999MaxDelayMs.coerceIn(150, 3000),
        anti999KeepaliveIntervalMs = anti999KeepaliveIntervalMs.coerceIn(400, 4000),
        anti999RecoveryMs = anti999RecoveryMs.coerceIn(0, 2000),
        manualBurstMs = manualBurstMs.coerceIn(50, 15000),
        autoClearCacheIntervalSec = autoClearCacheIntervalSec.coerceIn(10, 300)
    )

    fun effectiveTxCapLabel(): String = formatBitrateShort(bitrateCapBps, bandwidthCapKbps)
    fun effectiveRxCapLabel(): String = formatBitrateShort(rxBitrateCapBps, 0)

    fun compactSummary(): String {
        val holdTag = if (continuousHold) "Giữ liên tục" else "CK ${burstHoldMs}/${burstCooldownMs}ms"
        val lossTag = if (packetLossPercent > 0 || rxLossPercent > 0) {
            val gTag = if (gilbertBurstLoss && mode != DesyncMode.FREEZE_V3) " GE" else ""
            " • Loss $packetLossPercent/$rxLossPercent%$gTag"
        } else {
            ""
        }
        val dupTag = if (duplicatePercent > 0) " • Lặp ${duplicatePercent}%×$duplicateCount" else ""
        val rateParts = buildList {
            if (bitrateCapBps > 0L) add("↑${formatBitrateShort(bitrateCapBps)}")
            if (rxBitrateCapBps > 0L) add("↓${formatBitrateShort(rxBitrateCapBps)}")
            if (txPpsCap > 0) add("↑${txPpsCap}pps")
            if (rxPpsCap > 0) add("↓${rxPpsCap}pps")
        }
        val rateTag = if (rateParts.isNotEmpty()) " • ${rateParts.joinToString(" ")}" else ""
        val delayTag = when {
            baseDelayMs > 0 || rxDelayMs > 0 -> " • ${baseDelayMs}/${rxDelayMs}ms"
            else -> ""
        }
        val protoTag = if (protocolFilter != ProtocolFilter.ALL) " • ${protocolFilter.label}" else ""
        val sizeTag = when {
            minPacketBytes > 0 && maxPacketBytes < 65535 -> " • ${minPacketBytes}-${maxPacketBytes}B"
            minPacketBytes > 0 -> " • ≥${minPacketBytes}B"
            maxPacketBytes < 65535 -> " • ≤${maxPacketBytes}B"
            else -> ""
        }
        val filterTag = "$protoTag$sizeTag"
        val portTag = if (portRangeEnabled) " • Cổng $portMin–$portMax" else " • Mọi cổng"
        return when (mode) {
            DesyncMode.FREEZE_V3 -> {
                val flushTag = if (flushOnStop) "Xả FIFO" else "Xoá khi tắt"
                "UDP RX • Cố định 0 random$portTag$sizeTag • $flushTag$rateTag"
            }
            DesyncMode.GHOST_V3 -> {
                val scTag = if (shortCircuit) " • Ngắt nhánh" else ""
                "UDP TX • Drop$sizeTag$scTag$delayTag$lossTag$rateTag"
            }
            DesyncMode.TELE_V3 -> {
                val dirTag = when (directionFilter) {
                    DirectionFilter.UPLINK_TX -> "UDP TX"
                    DirectionFilter.DOWNLINK_RX -> "UDP RX"
                    DirectionFilter.BOTH -> "UDP 2 chiều"
                }
                val hTag = if (heuristicEnabled) " • b[+$heuristicByteOffset]≤$heuristicThreshold" else ""
                val rTag = if (replayIntervalMs > 0) " • Replay ${replayIntervalMs}ms" else " • Xả nhanh"
                "$dirTag • FIFO$portTag$sizeTag$hTag$rTag$rateTag"
            }
            DesyncMode.FREEZE -> "HOLD RX • TX thông • $holdTag$filterTag$delayTag$lossTag$dupTag$rateTag"
            DesyncMode.TELE -> {
                val tail = if (reorderDepth >= 2) " • Đảo $reorderDepth" else " • FIFO"
                "HOLD TX → Xả • RX thông • $holdTag$tail$filterTag$delayTag$lossTag$dupTag$rateTag"
            }
            DesyncMode.LAG_SWITCH -> {
                val actionTag = if (lagSwitchDropMode) "Ngắt (Drop)" else "Giữ (Hold)"
                val dirTag = when (directionFilter) {
                    DirectionFilter.BOTH -> "TX+RX"
                    DirectionFilter.UPLINK_TX -> "TX"
                    DirectionFilter.DOWNLINK_RX -> "RX"
                }
                val autoTag = if (lagSwitchAutoOffMs > 0) " • Tự nhả ${lagSwitchAutoOffMs}ms" else ""
                "$actionTag $dirTag • $holdTag$autoTag$filterTag$delayTag$lossTag$dupTag$rateTag"
            }
        }
    }
}

fun formatBitrateShort(bitrateCapBps: Long, legacyKBps: Int = 0): String {
    val bps = if (bitrateCapBps > 0L) bitrateCapBps else legacyKBps * 8L * 1024L
    return when {
        bps <= 0L -> "Tắt"
        bps < 1000L -> "$bps bps"
        bps < 1_000_000L -> {
            val kb = bps / 1000.0
            if (bps % 1000L == 0L) "${bps / 1000L} kbps" else String.format(java.util.Locale.US, "%.1f kbps", kb)
        }
        else -> String.format(java.util.Locale.US, "%.2f Mbps", bps / 1_000_000.0)
    }
}

/**
 * Detects pairs of enabled buttons whose direction, protocol, port range, and payload byte window
 * overlap, returning buttonId -> list of overlapping sibling button names.
 */
fun findRuleOverlaps(buttons: List<DesyncButtonItem>): Map<String, List<String>> {
    val enabled = buttons.filter { it.enabled && it.config.enabled }
    if (enabled.size < 2) return emptyMap()
    val result = linkedMapOf<String, MutableList<String>>()
    for (i in 0 until enabled.size) {
        for (j in i + 1 until enabled.size) {
            val a = enabled[i]
            val b = enabled[j]
            if (rulesOverlap(a.config, b.config)) {
                result.getOrPut(a.id) { mutableListOf() }.add(b.name)
                result.getOrPut(b.id) { mutableListOf() }.add(a.name)
            }
        }
    }
    return result
}

private fun rulesOverlap(a: DesyncConfig, b: DesyncConfig): Boolean {
    val dirOverlap = a.directionFilter == DirectionFilter.BOTH ||
        b.directionFilter == DirectionFilter.BOTH ||
        a.directionFilter == b.directionFilter
    if (!dirOverlap) return false

    val protoOverlap = a.protocolFilter == ProtocolFilter.ALL ||
        b.protocolFilter == ProtocolFilter.ALL ||
        a.protocolFilter == b.protocolFilter
    if (!protoOverlap) return false

    val sizeOverlap = maxOf(a.minPacketBytes, b.minPacketBytes) <= minOf(a.maxPacketBytes, b.maxPacketBytes)
    if (!sizeOverlap) return false

    val aRanges = activePortRanges(a)
    val bRanges = activePortRanges(b)
    if (aRanges.isEmpty() || bRanges.isEmpty()) return true
    return aRanges.any { ra -> bRanges.any { rb -> ra.first <= rb.last && rb.first <= ra.last } }
}

private fun activePortRanges(c: DesyncConfig): List<IntRange> = buildList {
    if (c.portRangeEnabled) add(minOf(c.portMin, c.portMax)..maxOf(c.portMin, c.portMax))
    if (c.secondaryPortRangeEnabled) add(minOf(c.secondaryPortMin, c.secondaryPortMax)..maxOf(c.secondaryPortMin, c.secondaryPortMax))
}

@Immutable
data class DesyncButtonItem(
    val id: String,
    val name: String,
    val accent: ButtonAccent = ButtonAccent.CYAN,
    val enabled: Boolean = false,
    val showFloating: Boolean = false,
    val floatX: Int = 48,
    val floatY: Int = 360,
    val floatSizeDp: Int = 58,
    val floatAlpha: Float = 0.90f,
    val config: DesyncConfig
)

@Immutable
data class DesyncProfile(
    val id: String,
    val name: String,
    val subtitle: String,
    val isBuiltIn: Boolean = false,
    val config: DesyncConfig
)

@Immutable
data class PacketLogEntry(
    val id: Long,
    val timestampMs: Long,
    val protocol: String,
    val isOutgoing: Boolean,
    val endpoint: String,
    val sizeBytes: Int,
    val delayAppliedMs: Int,
    val action: PacketAction,
    val ruleName: String = "",
    val payloadBytes: Int = sizeBytes,
    val reasonCode: String = ""
)

@Immutable
data class TelemetrySample(
    val timestampMs: Long,
    val latencyMs: Int,
    val txPps: Int,
    val rxPps: Int,
    val dropped: Boolean,
    val desyncActive: Boolean
)

@Immutable
data class TelemetrySnapshot(
    val isRunning: Boolean = false,
    val isTransitioning: Boolean = false,
    val isBurstActive: Boolean = false,
    val isFreezePhase: Boolean = false,
    val activeRulesCount: Int = 0,
    val connectedSinceMs: Long = 0L,
    val totalTxPackets: Long = 0L,
    val totalRxPackets: Long = 0L,
    val totalTxBytes: Long = 0L,
    val totalRxBytes: Long = 0L,
    val delayedPackets: Long = 0L,
    val desyncedPackets: Long = 0L,
    val reorderedPackets: Long = 0L,
    val droppedPackets: Long = 0L,
    val packetsMatched: Long = 0L,
    val packetsHeld: Long = 0L,
    val packetsPassed: Long = 0L,
    val packetsBypassed: Long = 0L,
    val anti999ProtectedCount: Long = 0L,
    val queueOverflowDropped: Long = 0L,
    val parseFailures: Long = 0L,
    val lastTunReadMs: Long = 0L,
    val lastError: String = "",
    val isIpv4Only: Boolean = true,
    val queuedPackets: Int = 0,
    val currentLatencyMs: Int = 0,
    val currentTxBps: Long = 0L,
    val currentRxBps: Long = 0L,
    val currentTxPps: Int = 0,
    val currentRxPps: Int = 0,
    val activeUdpFlows: Int = 0,
    val activeTcpFlows: Int = 0,
    val capturedUdpRx50to250Count: Long = 0L,
    val lastCacheClearMs: Long = 0L,
    val cacheClearCount: Int = 0,
    val statusMessage: String = "Sẵn sàng",
    val samples: List<TelemetrySample> = emptyList(),
    val recentLogs: List<PacketLogEntry> = emptyList()
)

@Immutable
data class AppInfoItem(
    val packageName: String,
    val label: String,
    val isSelected: Boolean = false
)

object DefaultDesyncButtons {
    fun freezeV3Config(): DesyncConfig = DesyncConfig(
        mode = DesyncMode.FREEZE_V3,
        protocolFilter = ProtocolFilter.UDP,
        directionFilter = DirectionFilter.DOWNLINK_RX,
        usePayloadLength = true,
        strictSizeBounds = false,
        minPacketBytes = 50,
        maxPacketBytes = 600,
        sizeJitterLo = 0,
        sizeJitterHi = 0,
        jitterMs = 0,
        gilbertBurstLoss = false,
        portRangeEnabled = false,
        portMin = 7000,
        portMax = 10000,
        bypassRxCommonPorts = false,
        continuousHold = true,
        flushOnStop = true
    )

    fun ghostV3Config(): DesyncConfig = DesyncConfig(
        mode = DesyncMode.GHOST_V3,
        protocolFilter = ProtocolFilter.UDP,
        directionFilter = DirectionFilter.UPLINK_TX,
        usePayloadLength = true,
        strictSizeBounds = false,
        minPacketBytes = 55,
        maxPacketBytes = 205,
        bypassCommonPorts = true,
        bypassMinPayloadBytes = 45,
        shortCircuit = false,
        continuousHold = true,
        flushOnStop = true
    )

    fun teleV3Config(): DesyncConfig = DesyncConfig(
        mode = DesyncMode.TELE_V3,
        protocolFilter = ProtocolFilter.UDP,
        directionFilter = DirectionFilter.UPLINK_TX,
        usePayloadLength = true,
        strictSizeBounds = false,
        minPacketBytes = 50,
        maxPacketBytes = 600,
        portRangeEnabled = false,
        portMin = 10000,
        portMax = 10030,
        secondaryPortRangeEnabled = false,
        secondaryPortMin = 20000,
        secondaryPortMax = 20030,
        bypassCommonPorts = true,
        bypassRxCommonPorts = false,
        bypassMinPayloadBytes = 0,
        heuristicEnabled = false,
        heuristicByteOffset = 4,
        heuristicThreshold = 15,
        teleMode = 0,
        replayIntervalMs = 8,
        continuousHold = true,
        flushOnStop = true
    )

    fun createDefaults(): List<DesyncButtonItem> = listOf(
        DesyncButtonItem(
            id = "btn_freeze_v3",
            name = "Freeze V3",
            accent = ButtonAccent.CYAN,
            enabled = false,
            showFloating = false,
            floatX = 40,
            floatY = 340,
            config = freezeV3Config()
        ),
        DesyncButtonItem(
            id = "btn_ghost_v3",
            name = "Ghost V3",
            accent = ButtonAccent.VIOLET,
            enabled = false,
            showFloating = false,
            floatX = 40,
            floatY = 540,
            config = ghostV3Config()
        ),
        DesyncButtonItem(
            id = "btn_tele_v3",
            name = "Tele V3",
            accent = ButtonAccent.AMBER,
            enabled = false,
            showFloating = false,
            floatX = 40,
            floatY = 740,
            config = teleV3Config()
        )
    )
}

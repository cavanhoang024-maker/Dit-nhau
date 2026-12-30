package com.example.vpn

import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.JitterAlgorithm
import com.example.model.PacketAction
import com.example.model.ProtocolFilter
import com.example.model.ShapingReason
import com.example.model.ThrottlePolicy
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

data class ShapingDecision(
    val drop: Boolean = false,
    val delayMs: Int = 0,
    val duplicateTimes: Int = 1,
    val duplicateGapMs: Int = 18,
    val holdUntilRuleDisabled: Boolean = false,
    val releaseAtMs: Long = 0L,
    val discardOnRelease: Boolean = false,
    val holdRuleIds: Set<String> = emptySet(),
    val dropRuleIds: Set<String> = emptySet(),
    val ruleId: String = "",
    val ruleName: String = "",
    val reorderBatch: Boolean = false,
    val action: PacketAction = PacketAction.PASS,
    val freezePhase: Boolean = false,
    val keepaliveProtected: Boolean = false,
    val holdOwnDelayMs: Int = 0,
    val holdOwnDuplicateTimes: Int = 1,
    val replayIntervalMs: Int = 0,
    val shortCircuit: Boolean = false,
    val isReplayPacket: Boolean = false,
    val reasonCode: ShapingReason = ShapingReason.NONE,
    val reasonDetail: String = ""
)

/**
 * Advanced, strictly isolated packet shaping engine:
 * - FREEZE_V3: 100% deterministic UDP RX FIFO hold (50–600 B default, all non-53 ports, ZERO randomness).
 * - GHOST_V3: Outbound UDP TX size window drop (55–205 B, core logic preserved unchanged).
 * - TELE_V3: Outbound UDP TX FIFO hold with adaptive replay pacing & optional byte-offset heuristic.
 * - Two-Rate Token Bucket (CIR + Burst KB), independent TX/RX PPS caps, Adaptive RED / Tail-Drop.
 * - Box-Muller Gaussian & periodic Spike jitter (never applied to FREEZE_V3).
 * - Gilbert-Elliott 2-state Markov burst loss (never applied to FREEZE_V3).
 * - Anti-999+ Guard: protects DNS/NTP/DoT + TCP SYN/FIN/RST, keepalive trickle, RTT cap & recovery window.
 */
class PacketShaperEngine {

    private data class TokenBucket(
        var lastRefillMs: Long,
        var tokensBytes: Double
    )

    private data class PpsBucket(
        var lastRefillMs: Long,
        var tokensPkts: Double
    )

    private data class GilbertState(
        var inBadState: Boolean = false
    )

    private val bandwidthBuckets = HashMap<String, TokenBucket>()
    private val ppsBuckets = HashMap<String, PpsBucket>()
    private val gilbertStates = HashMap<String, GilbertState>()
    private val lagSwitchStartedAtMs = HashMap<String, Long>()
    private val recoveryUntilMs = HashMap<String, Long>()
    private val lastKeepaliveSentMs = HashMap<String, Long>()
    private var reorderCounter = 0
    private var spikeCounter = 0

    @Synchronized
    fun evaluateButtons(
        packetSizeBytes: Int,
        protocol: Int,
        isOutgoing: Boolean,
        buttons: List<DesyncButtonItem>,
        manualBurstUntilMs: Long,
        stackEffects: Boolean = false,
        packetInfo: Ipv4PacketInfo? = null,
        rawData: ByteArray? = null,
        nowMs: Long = System.currentTimeMillis(),
        suppressHold: Boolean = false,
        suppressDrop: Boolean = false,
        suppressDropRuleIds: Set<String> = emptySet(),
        suppressHoldRuleIds: Set<String> = emptySet(),
        anti999Enabled: Boolean = false,
        anti999MaxDelayMs: Int = 900,
        anti999KeepaliveIntervalMs: Int = 1200
    ): ShapingDecision {
        val activeButtons = buttons.filter { it.enabled }
        val activeLagSwitchIds = activeButtons
            .filter { it.config.mode == DesyncMode.LAG_SWITCH }
            .mapTo(HashSet()) { it.id }
        lagSwitchStartedAtMs.keys.retainAll(activeLagSwitchIds)

        val remotePort = if (isOutgoing) (packetInfo?.dstPort ?: 0) else (packetInfo?.srcPort ?: 0)
        val payloadLen = packetInfo?.payloadLength ?: packetSizeBytes

        // Anti-999+ control plane shield: always spare DNS (53), NTP (123), DoT (853), and TCP SYN/FIN/RST
        if (anti999Enabled && isAnti999ControlPacket(protocol, remotePort, packetInfo)) {
            return ShapingDecision(
                action = PacketAction.PASS,
                keepaliveProtected = true,
                ruleName = "Anti-999+",
                reasonCode = ShapingReason.ANTI_999_SHIELD,
                reasonDetail = if (protocol == Ipv4PacketInfo.PROTO_TCP) "tcp_ctl" else "port=$remotePort"
            )
        }

        val burstActive = nowMs < manualBurstUntilMs
        if (activeButtons.isEmpty() && !burstActive) {
            return ShapingDecision(action = PacketAction.PASS, reasonCode = ShapingReason.NONE)
        }

        var totalDelayMs = 0
        var extraDuplicates = 0
        var maxDuplicateGapMs = 18
        var primaryAction = PacketAction.PASS
        var freezePhase = false
        var reorderBatch = false
        var anyDrop = false
        var anyHold = false
        var minTimedReleaseAtMs = Long.MAX_VALUE
        var allDiscardOnRelease = true
        val holdRuleIds = LinkedHashSet<String>()
        val dropRuleIds = LinkedHashSet<String>()
        val matchedNames = ArrayList<String>()
        var matchedRuleId = ""
        var primaryReason = ShapingReason.NONE
        var primaryReasonDetail = ""
        var primaryDropRuleId = ""
        var primaryDropRuleName = ""
        var primaryDropReason = ShapingReason.NONE
        var primaryDropDetail = ""
        var bestPassReason = ShapingReason.NONE
        var bestPassDetail = ""
        var bestPassRuleName = ""
        var bestPassRank = -1
        var holdOwnDelayMs = 0
        var holdOwnExtraDup = 0
        var maxReplayIntervalMs = 0
        var anyReplayPacket = false
        var anyKeepaliveProtected = false
        var bestSingleDecision: ShapingDecision? = null
        var bestSingleScore = -1

        // Manual Burst holds packets firmly until burst timer expires
        if (burstActive && !suppressHold) {
            if (stackEffects) {
                anyHold = true
                minTimedReleaseAtMs = minOf(minTimedReleaseAtMs, manualBurstUntilMs)
                allDiscardOnRelease = false
                freezePhase = true
                primaryAction = PacketAction.DESYNC
                primaryReason = ShapingReason.MANUAL_BURST
                matchedNames.add("Burst")
            } else {
                return ShapingDecision(
                    holdUntilRuleDisabled = true,
                    releaseAtMs = manualBurstUntilMs,
                    discardOnRelease = false,
                    delayMs = 0,
                    action = PacketAction.DESYNC,
                    freezePhase = true,
                    ruleName = "Burst",
                    reasonCode = ShapingReason.MANUAL_BURST
                )
            }
        }

        // Priority order: Ghost V3 first so its DROP decisions stay consistent when combined with others
        val orderedButtons = activeButtons.sortedBy { if (it.config.mode == DesyncMode.GHOST_V3) 0 else 1 }

        for (btn in orderedButtons) {
            val inRecovery = anti999Enabled && (recoveryUntilMs[btn.id] ?: 0L) > nowMs
            val rawDecision = evaluateSingle(
                packetSizeBytes = packetSizeBytes,
                protocol = protocol,
                isOutgoing = isOutgoing,
                config = btn.config,
                ruleId = btn.id,
                ruleName = btn.name,
                packetInfo = packetInfo,
                rawData = rawData,
                nowMs = nowMs,
                payloadLen = payloadLen,
                remotePort = remotePort,
                inRecoveryWindow = inRecovery,
                anti999Enabled = anti999Enabled,
                anti999MaxDelayMs = anti999MaxDelayMs,
                anti999KeepaliveIntervalMs = anti999KeepaliveIntervalMs
            )
            val ruleSuppressHold = suppressHold || btn.id in suppressHoldRuleIds
            val ruleSuppressDrop = suppressDrop || btn.id in suppressDropRuleIds

            if (rawDecision.shortCircuit && !ruleSuppressHold && !ruleSuppressDrop && (rawDecision.drop || !stackEffects)) {
                return rawDecision
            }
            if (rawDecision.keepaliveProtected && rawDecision.action == PacketAction.PASS) {
                anyKeepaliveProtected = true
                if (!stackEffects) return rawDecision
            }

            val decision = if (ruleSuppressHold || ruleSuppressDrop) {
                val nextHold = if (ruleSuppressHold) false else rawDecision.holdUntilRuleDisabled
                val nextDrop = if (ruleSuppressDrop) false else rawDecision.drop
                val nextAction = when {
                    ruleSuppressDrop && rawDecision.action == PacketAction.DROP ->
                        if (rawDecision.delayMs > 0) PacketAction.DELAY else PacketAction.PASS
                    ruleSuppressHold && rawDecision.action == PacketAction.DESYNC ->
                        if (rawDecision.delayMs > 0) PacketAction.DELAY
                        else if (rawDecision.duplicateTimes > 1) PacketAction.REORDER
                        else PacketAction.PASS
                    else -> rawDecision.action
                }
                val nextReason = when {
                    ruleSuppressDrop && rawDecision.drop -> ShapingReason.REPLAY_SUPPRESSED
                    ruleSuppressHold && rawDecision.holdUntilRuleDisabled && nextAction == PacketAction.PASS ->
                        ShapingReason.REPLAY_SUPPRESSED
                    else -> rawDecision.reasonCode
                }
                rawDecision.copy(
                    holdUntilRuleDisabled = nextHold,
                    releaseAtMs = if (ruleSuppressHold) 0L else rawDecision.releaseAtMs,
                    holdRuleIds = if (ruleSuppressHold) emptySet() else rawDecision.holdRuleIds,
                    drop = nextDrop,
                    dropRuleIds = if (ruleSuppressDrop) emptySet() else rawDecision.dropRuleIds,
                    action = nextAction,
                    reasonCode = nextReason
                )
            } else {
                rawDecision
            }

            val isEffective = decision.action != PacketAction.PASS ||
                decision.duplicateTimes > 1 ||
                decision.holdUntilRuleDisabled ||
                decision.drop
            if (!isEffective) {
                val rank = passReasonRank(decision.reasonCode)
                if (rank > bestPassRank) {
                    bestPassRank = rank
                    bestPassReason = decision.reasonCode
                    bestPassDetail = decision.reasonDetail
                    bestPassRuleName = decision.ruleName.ifEmpty { btn.name }
                }
                continue
            }

            if (!stackEffects) {
                val score = priority(decision.action) * 10000 +
                    (if (decision.holdUntilRuleDisabled) 5000 else 0) +
                    decision.delayMs +
                    (decision.duplicateTimes - 1) * 500
                if (score > bestSingleScore) {
                    bestSingleScore = score
                    bestSingleDecision = decision
                }
                continue
            }

            totalDelayMs += decision.delayMs
            if (decision.duplicateTimes > 1) {
                extraDuplicates += (decision.duplicateTimes - 1)
                maxDuplicateGapMs = maxOf(maxDuplicateGapMs, decision.duplicateGapMs)
            }
            if (decision.freezePhase) freezePhase = true
            if (decision.reorderBatch) reorderBatch = true
            if (decision.holdUntilRuleDisabled) {
                anyHold = true
                holdRuleIds.add(btn.id)
                holdOwnDelayMs += decision.delayMs
                maxReplayIntervalMs = maxOf(maxReplayIntervalMs, decision.replayIntervalMs)
                if (decision.isReplayPacket) anyReplayPacket = true
                if (decision.duplicateTimes > 1) {
                    holdOwnExtraDup += (decision.duplicateTimes - 1)
                }
                if (decision.releaseAtMs > 0L) {
                    minTimedReleaseAtMs = minOf(minTimedReleaseAtMs, decision.releaseAtMs)
                }
                if (!decision.discardOnRelease) {
                    allDiscardOnRelease = false
                }
            }
            if (decision.drop) {
                if (!anyDrop) {
                    primaryDropRuleId = decision.ruleId.ifEmpty { btn.id }
                    primaryDropRuleName = decision.ruleName.ifEmpty { btn.name }
                    primaryDropReason = decision.reasonCode
                    primaryDropDetail = decision.reasonDetail
                }
                anyDrop = true
                dropRuleIds.add(btn.id)
            }
            matchedNames.add(decision.ruleName.ifEmpty { btn.name })
            matchedRuleId = btn.id
            if (priority(decision.action) > priority(primaryAction)) {
                primaryAction = decision.action
                primaryReason = decision.reasonCode
                primaryReasonDetail = decision.reasonDetail
            }
        }

        if (!stackEffects) {
            return bestSingleDecision ?: ShapingDecision(
                action = PacketAction.PASS,
                keepaliveProtected = anyKeepaliveProtected,
                ruleName = bestPassRuleName,
                reasonCode = bestPassReason,
                reasonDetail = bestPassDetail
            )
        }

        if (matchedNames.isEmpty()) {
            return ShapingDecision(
                action = PacketAction.PASS,
                keepaliveProtected = anyKeepaliveProtected,
                ruleName = bestPassRuleName,
                reasonCode = bestPassReason,
                reasonDetail = bestPassDetail
            )
        }

        // B1 policy: an explicit DROP from any rule (e.g. Ghost V3) must never be cancelled by another rule's HOLD
        val effectiveDrop = anyDrop
        val resolvedAction = if (effectiveDrop) PacketAction.DROP else primaryAction
        val resolvedRuleId = if (effectiveDrop && primaryDropRuleId.isNotEmpty()) primaryDropRuleId else matchedRuleId
        val resolvedRuleName = if (effectiveDrop && primaryDropRuleName.isNotEmpty() && matchedNames.size > 1) {
            "$primaryDropRuleName [${matchedNames.joinToString("+")}]"
        } else {
            matchedNames.joinToString("+")
        }
        val resolvedReason = if (effectiveDrop && primaryDropReason != ShapingReason.NONE) {
            primaryDropReason
        } else {
            primaryReason
        }
        val resolvedDetail = if (effectiveDrop && primaryDropDetail.isNotEmpty()) {
            primaryDropDetail
        } else {
            primaryReasonDetail
        }
        val finalDelay = if (anti999Enabled) {
            totalDelayMs.coerceIn(0, anti999MaxDelayMs.coerceAtLeast(150))
        } else {
            totalDelayMs.coerceAtLeast(0)
        }

        return ShapingDecision(
            drop = effectiveDrop,
            delayMs = finalDelay,
            duplicateTimes = (1 + extraDuplicates).coerceIn(1, 8),
            duplicateGapMs = maxDuplicateGapMs.coerceIn(0, 200),
            holdUntilRuleDisabled = if (effectiveDrop) false else anyHold,
            releaseAtMs = if (effectiveDrop || minTimedReleaseAtMs == Long.MAX_VALUE) 0L else minTimedReleaseAtMs,
            discardOnRelease = !effectiveDrop && anyHold && allDiscardOnRelease,
            holdRuleIds = if (effectiveDrop) emptySet() else holdRuleIds,
            dropRuleIds = dropRuleIds,
            reorderBatch = reorderBatch,
            action = resolvedAction,
            freezePhase = freezePhase,
            keepaliveProtected = anyKeepaliveProtected,
            ruleId = resolvedRuleId,
            ruleName = resolvedRuleName,
            holdOwnDelayMs = holdOwnDelayMs.coerceAtLeast(0),
            holdOwnDuplicateTimes = (1 + holdOwnExtraDup).coerceIn(1, 8),
            replayIntervalMs = maxReplayIntervalMs.coerceIn(0, 100),
            isReplayPacket = if (effectiveDrop) false else anyReplayPacket,
            reasonCode = resolvedReason,
            reasonDetail = resolvedDetail
        )
    }

    private fun evaluateSingle(
        packetSizeBytes: Int,
        protocol: Int,
        isOutgoing: Boolean,
        config: DesyncConfig,
        ruleId: String,
        ruleName: String,
        packetInfo: Ipv4PacketInfo?,
        rawData: ByteArray?,
        nowMs: Long,
        payloadLen: Int,
        remotePort: Int,
        inRecoveryWindow: Boolean,
        anti999Enabled: Boolean,
        anti999MaxDelayMs: Int,
        anti999KeepaliveIntervalMs: Int
    ): ShapingDecision {
        if (!config.enabled) {
            return ShapingDecision(
                action = PacketAction.PASS,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.CONFIG_DISABLED
            )
        }

        when (config.directionFilter) {
            DirectionFilter.UPLINK_TX -> if (!isOutgoing) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.DIRECTION_MISS)
            }
            DirectionFilter.DOWNLINK_RX -> if (isOutgoing) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.DIRECTION_MISS)
            }
            DirectionFilter.BOTH -> Unit
        }

        when (config.protocolFilter) {
            ProtocolFilter.UDP -> if (protocol != Ipv4PacketInfo.PROTO_UDP) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.PROTOCOL_MISS)
            }
            ProtocolFilter.TCP -> if (protocol != Ipv4PacketInfo.PROTO_TCP) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.PROTOCOL_MISS)
            }
            ProtocolFilter.ICMP -> if (protocol != Ipv4PacketInfo.PROTO_ICMP) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.PROTOCOL_MISS)
            }
            ProtocolFilter.ALL -> Unit
        }

        val effectiveLen = if (config.usePayloadLength) payloadLen else packetSizeBytes

        // Always bypass DNS 53 for Freeze V3 so name resolution never stalls
        if (config.mode == DesyncMode.FREEZE_V3 && remotePort == 53) {
            return ShapingDecision(
                action = PacketAction.PASS,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.COMMON_PORT_BYPASS,
                reasonDetail = "port=53"
            )
        }

        val explicitlyTargetedPort =
            inPortRange(remotePort, config.portRangeEnabled, config.portMin, config.portMax) ||
                inPortRange(remotePort, config.secondaryPortRangeEnabled, config.secondaryPortMin, config.secondaryPortMax)
        val applyCommonPortBypass = if (isOutgoing) config.bypassCommonPorts else config.bypassRxCommonPorts
        if (applyCommonPortBypass && isBypassPort(remotePort) && !explicitlyTargetedPort) {
            return ShapingDecision(
                action = PacketAction.PASS,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.COMMON_PORT_BYPASS,
                reasonDetail = "port=$remotePort"
            )
        }
        if (config.bypassMinPayloadBytes > 0 && payloadLen in 1..config.bypassMinPayloadBytes) {
            return ShapingDecision(
                action = PacketAction.PASS,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.SMALL_PAYLOAD_BYPASS,
                reasonDetail = "pl=$payloadLen"
            )
        }

        // GHOST V3: outbound UDP size window drop + optional short-circuit (core logic preserved unchanged)
        if (config.mode == DesyncMode.GHOST_V3) {
            if (!isOutgoing) {
                return ShapingDecision(action = PacketAction.PASS, ruleId = ruleId, ruleName = ruleName, reasonCode = ShapingReason.DIRECTION_MISS)
            }
            val matchedSize = matchesSizeWindow(effectiveLen, config, deterministic = false)
            return if (matchedSize) {
                ShapingDecision(
                    drop = true,
                    dropRuleIds = setOf(ruleId),
                    action = PacketAction.DROP,
                    ruleId = ruleId,
                    ruleName = "$ruleName-DROP",
                    shortCircuit = config.shortCircuit,
                    reasonCode = ShapingReason.GHOST_DROP,
                    reasonDetail = "pl=$effectiveLen"
                )
            } else if (config.shortCircuit) {
                ShapingDecision(
                    drop = false,
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = "$ruleName-SC",
                    shortCircuit = true,
                    reasonCode = ShapingReason.GHOST_SHORT_CIRCUIT,
                    reasonDetail = "pl=$effectiveLen"
                )
            } else {
                ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.SIZE_MISS,
                    reasonDetail = "pl=$effectiveLen"
                )
            }
        }

        // TELE V3: shared byte/port gate + optional heuristic + FIFO enqueue with adaptive replay pacing
        if (config.mode == DesyncMode.TELE_V3) {
            if (remotePort == 17) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.PORT_MISS,
                    reasonDetail = "port=$remotePort"
                )
            }
            if (effectiveLen < config.minPacketBytes.coerceAtLeast(0) || effectiveLen > config.maxPacketBytes) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.SIZE_MISS,
                    reasonDetail = "len=$effectiveLen"
                )
            }
            val inTargetPort = if (!config.portRangeEnabled && !config.secondaryPortRangeEnabled) {
                true
            } else {
                inPortRange(remotePort, config.portRangeEnabled, config.portMin, config.portMax) ||
                    inPortRange(remotePort, config.secondaryPortRangeEnabled, config.secondaryPortMin, config.secondaryPortMax)
            }
            if (!inTargetPort) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.PORT_MISS,
                    reasonDetail = "port=$remotePort"
                )
            }

            // Anti-999+ keepalive trickle for tiny heartbeat packets during TELE hold
            if (anti999Enabled && isOutgoing && shouldAllowKeepalive(ruleId, payloadLen, nowMs, anti999KeepaliveIntervalMs)) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    keepaliveProtected = true,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.ANTI_999_SHIELD,
                    reasonDetail = "ka=${payloadLen}B"
                )
            }

            val heuristicByte = readUnsignedPayloadByte(rawData, packetInfo, config.heuristicByteOffset)
            val isHeuristicMatch = config.heuristicEnabled &&
                heuristicByte != null &&
                heuristicByte <= config.heuristicThreshold.coerceIn(0, 255)
            val heuristicDetail = if (config.heuristicEnabled) {
                "b[+${config.heuristicByteOffset}]=${heuristicByte ?: "na"}"
            } else {
                "heuristic=off"
            }

            if (!isOutgoing) {
                return if (isHeuristicMatch) {
                    ShapingDecision(
                        drop = true,
                        dropRuleIds = setOf(ruleId),
                        action = PacketAction.DROP,
                        ruleId = ruleId,
                        ruleName = "$ruleName-RX",
                        reasonCode = ShapingReason.TELE_RX_HEURISTIC,
                        reasonDetail = heuristicDetail
                    )
                } else {
                    ShapingDecision(
                        action = PacketAction.PASS,
                        ruleId = ruleId,
                        ruleName = ruleName,
                        reasonCode = if (config.heuristicEnabled) ShapingReason.HEURISTIC_MISS else ShapingReason.TELE_MODE_PASS,
                        reasonDetail = heuristicDetail
                    )
                }
            }

            // Optional rate/PPS cap before enqueueing TX
            val bwResult = applyBandwidthAndPps(
                packetSizeBytes = packetSizeBytes,
                isOutgoing = true,
                config = config,
                ruleId = ruleId,
                nowMs = nowMs,
                allowDrop = !inRecoveryWindow
            )
            if (bwResult.drop) {
                return ShapingDecision(
                    drop = true,
                    dropRuleIds = setOf(ruleId),
                    action = PacketAction.DROP,
                    ruleId = ruleId,
                    ruleName = "$ruleName-BW",
                    reasonCode = ShapingReason.LOSS_DROP,
                    reasonDetail = bwResult.detail
                )
            }

            val shouldEnqueue = !config.heuristicEnabled || !isHeuristicMatch
            if (shouldEnqueue) {
                val rel = computeReleaseAtMs(config, nowMs)
                if (config.continuousHold || rel > 0L) {
                    val ownDelay = (config.baseDelayMs.coerceAtLeast(0) + bwResult.extraDelayMs).let {
                        if (anti999Enabled) it.coerceAtMost(anti999MaxDelayMs) else it
                    }
                    return ShapingDecision(
                        drop = false,
                        delayMs = ownDelay,
                        holdUntilRuleDisabled = true,
                        releaseAtMs = rel,
                        discardOnRelease = !config.flushOnStop,
                        holdRuleIds = setOf(ruleId),
                        action = PacketAction.DESYNC,
                        freezePhase = true,
                        ruleId = ruleId,
                        ruleName = "$ruleName-ENQ",
                        holdOwnDelayMs = ownDelay,
                        replayIntervalMs = config.replayIntervalMs.coerceIn(0, 100),
                        isReplayPacket = true,
                        reasonCode = ShapingReason.ENQUEUED,
                        reasonDetail = "port=$remotePort,$heuristicDetail"
                    )
                }
            }

            val modeDrop = if (inRecoveryWindow) false else when (config.teleMode) {
                1, 9, 4 -> true
                2 -> Random.nextInt(100) < 70
                else -> false
            }
            return if (modeDrop) {
                ShapingDecision(
                    drop = true,
                    dropRuleIds = setOf(ruleId),
                    action = PacketAction.DROP,
                    ruleId = ruleId,
                    ruleName = "$ruleName-M${config.teleMode}",
                    reasonCode = ShapingReason.TELE_MODE_DROP,
                    reasonDetail = heuristicDetail
                )
            } else {
                ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = if (config.heuristicEnabled && isHeuristicMatch) ShapingReason.HEURISTIC_MISS else ShapingReason.TELE_MODE_PASS,
                    reasonDetail = heuristicDetail
                )
            }
        }

        // Port range check for FREEZE_V3 and other modes
        if (config.portRangeEnabled) {
            val inPrimary = inPortRange(remotePort, true, config.portMin, config.portMax)
            val inSecondary = inPortRange(remotePort, config.secondaryPortRangeEnabled, config.secondaryPortMin, config.secondaryPortMax)
            if (!inPrimary && !inSecondary) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.PORT_MISS,
                    reasonDetail = "port=$remotePort"
                )
            }
        }

        // FREEZE_V3 is 100% deterministic: fixed inclusive byte window, zero randomness
        val isFreezeV3 = config.mode == DesyncMode.FREEZE_V3
        if (!matchesSizeWindow(effectiveLen, config, deterministic = isFreezeV3)) {
            return ShapingDecision(
                action = PacketAction.PASS,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.SIZE_MISS,
                reasonDetail = "len=$effectiveLen"
            )
        }

        // Check Lag Switch auto-release safety timer
        var lagSwitchAutoOffAtMs = 0L
        if (config.mode == DesyncMode.LAG_SWITCH && config.lagSwitchAutoOffMs > 0) {
            val startedAt = lagSwitchStartedAtMs.getOrPut(ruleId) { nowMs }
            val expiresAt = startedAt + config.lagSwitchAutoOffMs.toLong()
            if (nowMs >= expiresAt) {
                return ShapingDecision(
                    action = PacketAction.PASS,
                    ruleId = ruleId,
                    ruleName = "$ruleName-AUTO",
                    reasonCode = ShapingReason.AUTO_OFF
                )
            }
            lagSwitchAutoOffAtMs = expiresAt
        }

        // Anti-999+ keepalive trickle during hold
        if (anti999Enabled &&
            (config.mode == DesyncMode.FREEZE_V3 || config.mode == DesyncMode.FREEZE || config.mode == DesyncMode.TELE) &&
            shouldAllowKeepalive(ruleId, payloadLen, nowMs, anti999KeepaliveIntervalMs)
        ) {
            return ShapingDecision(
                action = PacketAction.PASS,
                keepaliveProtected = true,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.ANTI_999_SHIELD,
                reasonDetail = "ka=${payloadLen}B"
            )
        }

        // Independent TX / RX loss (suppressed during Anti-999+ recovery window)
        val lossPercent = if (isOutgoing) config.packetLossPercent else config.rxLossPercent
        if (!inRecoveryWindow && lossPercent > 0) {
            val dropped = if (!isFreezeV3 && config.gilbertBurstLoss) {
                evaluateGilbertElliottLoss(ruleId, lossPercent)
            } else {
                Random.nextInt(100) < lossPercent
            }
            if (dropped) {
                return ShapingDecision(
                    drop = true,
                    dropRuleIds = setOf(ruleId),
                    action = PacketAction.DROP,
                    freezePhase = config.mode == DesyncMode.LAG_SWITCH,
                    ruleId = ruleId,
                    ruleName = ruleName,
                    reasonCode = ShapingReason.LOSS_DROP,
                    reasonDetail = if (!isFreezeV3 && config.gilbertBurstLoss) "ge=$lossPercent%" else "loss=$lossPercent%"
                )
            }
        }

        // Independent TX / RX delay + advanced jitter algorithm (ZERO jitter for FREEZE_V3)
        var delay = if (isOutgoing) config.baseDelayMs else config.rxDelayMs
        if (!isFreezeV3 && config.jitterMs > 0) {
            delay += computeJitterMs(config.jitterMs, config.jitterAlgorithm)
        }
        delay = delay.coerceAtLeast(0)

        var action = if (delay > 0) PacketAction.DELAY else PacketAction.PASS
        var reorderBatch = false
        var freezePhase = false
        var hold = false
        var releaseAtMs = 0L
        var discardOnRelease = false

        when (config.mode) {
            DesyncMode.FREEZE_V3, DesyncMode.FREEZE -> {
                if (!isOutgoing) {
                    val rel = computeReleaseAtMs(config, nowMs)
                    if (config.continuousHold || rel > 0L) {
                        hold = true
                        releaseAtMs = rel
                        discardOnRelease = !config.flushOnStop
                        action = PacketAction.DESYNC
                        freezePhase = true
                    }
                }
            }
            DesyncMode.GHOST_V3, DesyncMode.TELE_V3 -> Unit

            DesyncMode.TELE -> {
                if (isOutgoing) {
                    val rel = computeReleaseAtMs(config, nowMs)
                    if (config.continuousHold || rel > 0L) {
                        hold = true
                        releaseAtMs = rel
                        discardOnRelease = !config.flushOnStop
                        action = PacketAction.DESYNC
                        freezePhase = true
                    }
                }
            }

            DesyncMode.LAG_SWITCH -> {
                val cycleRel = computeReleaseAtMs(config, nowMs)
                val inActivePhase = config.continuousHold || cycleRel > 0L
                if (inActivePhase) {
                    if (config.lagSwitchDropMode) {
                        return ShapingDecision(
                            drop = true,
                            dropRuleIds = setOf(ruleId),
                            action = PacketAction.DROP,
                            freezePhase = true,
                            ruleId = ruleId,
                            ruleName = ruleName,
                            reasonCode = ShapingReason.LOSS_DROP
                        )
                    } else {
                        val combinedRelease = when {
                            cycleRel > 0L && lagSwitchAutoOffAtMs > 0L -> minOf(cycleRel, lagSwitchAutoOffAtMs)
                            cycleRel > 0L -> cycleRel
                            lagSwitchAutoOffAtMs > 0L -> lagSwitchAutoOffAtMs
                            else -> 0L
                        }
                        hold = true
                        releaseAtMs = combinedRelease
                        discardOnRelease = !config.flushOnStop
                        action = PacketAction.DESYNC
                        freezePhase = true
                    }
                }
            }
        }

        // Apply optional reorder if user explicitly enabled reorderDepth >= 2
        if (!reorderBatch && config.reorderDepth >= 2) {
            reorderCounter = (reorderCounter + 1) % config.reorderDepth
            delay += (config.reorderDepth - reorderCounter) * 12
            reorderBatch = true
            if (action == PacketAction.PASS || action == PacketAction.DELAY) action = PacketAction.REORDER
        }

        // Advanced Two-Rate Token Bucket (CIR + Burst KB) + independent TX/RX PPS cap + Queue Policy
        val bwResult = applyBandwidthAndPps(
            packetSizeBytes = packetSizeBytes,
            isOutgoing = isOutgoing,
            config = config,
            ruleId = ruleId,
            nowMs = nowMs,
            allowDrop = !inRecoveryWindow && !isFreezeV3
        )
        if (bwResult.drop) {
            return ShapingDecision(
                drop = true,
                dropRuleIds = setOf(ruleId),
                action = PacketAction.DROP,
                ruleId = ruleId,
                ruleName = ruleName,
                reasonCode = ShapingReason.LOSS_DROP,
                reasonDetail = bwResult.detail
            )
        }
        if (bwResult.extraDelayMs > 0) {
            delay += bwResult.extraDelayMs
            if (action == PacketAction.PASS || action == PacketAction.DELAY) {
                action = PacketAction.THROTTLE
            }
        }

        // Duplicate / Fake packet repeat (never for deterministic FREEZE_V3 unless user explicitly asks > 0)
        var duplicateTimes = 1
        if (!isFreezeV3 && config.duplicatePercent > 0 && Random.nextInt(100) < config.duplicatePercent) {
            duplicateTimes = config.duplicateCount.coerceIn(2, 8)
            if (action == PacketAction.PASS) action = PacketAction.REORDER
        }

        val cappedDelay = if (anti999Enabled) {
            delay.coerceIn(0, anti999MaxDelayMs.coerceAtLeast(150))
        } else {
            delay.coerceIn(0, 15000)
        }

        return ShapingDecision(
            drop = false,
            delayMs = cappedDelay,
            duplicateTimes = duplicateTimes,
            duplicateGapMs = config.duplicateGapMs.coerceIn(0, 200),
            holdUntilRuleDisabled = hold,
            releaseAtMs = releaseAtMs,
            discardOnRelease = discardOnRelease,
            holdRuleIds = if (hold) setOf(ruleId) else emptySet(),
            reorderBatch = reorderBatch,
            action = action,
            freezePhase = freezePhase,
            ruleId = ruleId,
            ruleName = ruleName,
            holdOwnDelayMs = if (hold) cappedDelay else 0,
            holdOwnDuplicateTimes = if (hold) duplicateTimes else 1,
            replayIntervalMs = if (hold) config.replayIntervalMs.coerceIn(0, 100) else 0,
            reasonCode = when {
                hold -> ShapingReason.HOLD_FIFO
                action != PacketAction.PASS -> ShapingReason.OTHER_EFFECT
                else -> ShapingReason.NONE
            },
            reasonDetail = if (hold) "port=$remotePort,len=$effectiveLen" else bwResult.detail
        )
    }

    private data class BandwidthResult(
        val drop: Boolean = false,
        val extraDelayMs: Int = 0,
        val detail: String = ""
    )

    private fun applyBandwidthAndPps(
        packetSizeBytes: Int,
        isOutgoing: Boolean,
        config: DesyncConfig,
        ruleId: String,
        nowMs: Long,
        allowDrop: Boolean
    ): BandwidthResult {
        val dir = if (isOutgoing) "tx" else "rx"
        val effectiveBps: Long = if (isOutgoing) {
            when {
                config.bitrateCapBps > 0L -> config.bitrateCapBps
                config.bandwidthCapKbps > 0 -> config.bandwidthCapKbps.toLong() * 8L * 1024L
                else -> 0L
            }
        } else {
            config.rxBitrateCapBps
        }
        val ppsCap = if (isOutgoing) config.txPpsCap else config.rxPpsCap
        val burstBytes = (config.burstSizeKb.coerceIn(1, 512) * 1024.0).coerceAtLeast(packetSizeBytes.toDouble())
        var extraDelay = 0
        var detail = ""

        if (effectiveBps > 0L) {
            val bucketKey = "$dir:$ruleId"
            val bytesPerMs = (effectiveBps / 8.0) / 1000.0
            val bucket = bandwidthBuckets.getOrPut(bucketKey) {
                TokenBucket(lastRefillMs = nowMs, tokensBytes = burstBytes)
            }
            val elapsedMs = (nowMs - bucket.lastRefillMs).coerceAtLeast(0L)
            bucket.lastRefillMs = nowMs
            bucket.tokensBytes = (bucket.tokensBytes + elapsedMs * bytesPerMs).coerceAtMost(burstBytes)

            val deficitBefore = (-bucket.tokensBytes).coerceAtLeast(0.0)
            val fillRatio = (deficitBefore / burstBytes).coerceIn(0.0, 2.0)

            when (config.throttlePolicy) {
                ThrottlePolicy.TAIL_DROP -> {
                    if (allowDrop && bucket.tokensBytes < packetSizeBytes) {
                        return BandwidthResult(drop = true, detail = "tail_drop")
                    }
                    bucket.tokensBytes -= packetSizeBytes
                }
                ThrottlePolicy.ADAPTIVE_RED -> {
                    if (allowDrop && fillRatio > 0.35) {
                        val dropProb = ((fillRatio - 0.35) / 0.65).coerceIn(0.0, 0.85)
                        if (Random.nextDouble() < dropProb) {
                            return BandwidthResult(drop = true, detail = "red_drop")
                        }
                    }
                    bucket.tokensBytes -= packetSizeBytes
                    if (bucket.tokensBytes < 0) {
                        val waitMs = ((-bucket.tokensBytes) / bytesPerMs).roundToInt().coerceIn(4, 4000)
                        extraDelay += (waitMs * 0.85).roundToInt().coerceAtLeast(4)
                        detail = "red_wait=${extraDelay}ms"
                    }
                }
                ThrottlePolicy.QUEUE_DELAY -> {
                    bucket.tokensBytes -= packetSizeBytes
                    if (bucket.tokensBytes < 0) {
                        val waitMs = ((-bucket.tokensBytes) / bytesPerMs).roundToInt().coerceIn(4, 15000)
                        extraDelay += waitMs
                        detail = "bw_wait=${waitMs}ms"
                    }
                }
            }
        }

        if (ppsCap > 0) {
            val ppsKey = "$dir:$ruleId"
            val pktsPerMs = ppsCap / 1000.0
            val ppsBurst = maxOf(2.0, ppsCap * 0.15)
            val pBucket = ppsBuckets.getOrPut(ppsKey) {
                PpsBucket(lastRefillMs = nowMs, tokensPkts = ppsBurst)
            }
            val elapsedMs = (nowMs - pBucket.lastRefillMs).coerceAtLeast(0L)
            pBucket.lastRefillMs = nowMs
            pBucket.tokensPkts = (pBucket.tokensPkts + elapsedMs * pktsPerMs).coerceAtMost(ppsBurst)

            if (config.throttlePolicy == ThrottlePolicy.TAIL_DROP && allowDrop && pBucket.tokensPkts < 1.0) {
                return BandwidthResult(drop = true, detail = "pps_drop")
            }
            pBucket.tokensPkts -= 1.0
            if (pBucket.tokensPkts < 0.0) {
                val ppsWaitMs = ((-pBucket.tokensPkts) / pktsPerMs).roundToInt().coerceIn(2, 5000)
                extraDelay += ppsWaitMs
                detail = if (detail.isEmpty()) "pps=${ppsCap}" else "$detail,pps=${ppsCap}"
            }
        }

        return BandwidthResult(drop = false, extraDelayMs = extraDelay, detail = detail)
    }

    /** Box-Muller Gaussian, Periodic Spike, or Uniform jitter. */
    private fun computeJitterMs(jitterMs: Int, algorithm: JitterAlgorithm): Int = when (algorithm) {
        JitterAlgorithm.UNIFORM -> Random.nextInt(-jitterMs, jitterMs + 1)
        JitterAlgorithm.GAUSSIAN -> {
            val u1 = Random.nextDouble().coerceAtLeast(1e-6)
            val u2 = Random.nextDouble()
            val z = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
            (z * (jitterMs / 2.2)).roundToInt().coerceIn(-jitterMs, jitterMs)
        }
        JitterAlgorithm.SPIKE -> {
            spikeCounter = (spikeCounter + 1) % 6
            if (spikeCounter == 0) jitterMs else Random.nextInt(-jitterMs / 4, jitterMs / 4 + 1)
        }
    }

    /** 2-state Markov burst loss model approximating real mobile radio fades. */
    private fun evaluateGilbertElliottLoss(ruleId: String, targetLossPercent: Int): Boolean {
        val state = gilbertStates.getOrPut(ruleId) { GilbertState() }
        val p = (targetLossPercent / 100.0).coerceIn(0.01, 1.0)
        // Average burst length ~ 3 packets; enter bad state proportionally to target loss rate
        val rGoodToBad = (p / 3.0).coerceIn(0.005, 0.8)
        val rBadToGood = 0.35
        if (state.inBadState) {
            if (Random.nextDouble() < rBadToGood) state.inBadState = false
        } else {
            if (Random.nextDouble() < rGoodToBad) state.inBadState = true
        }
        return state.inBadState
    }

    private fun isAnti999ControlPacket(protocol: Int, remotePort: Int, info: Ipv4PacketInfo?): Boolean {
        if (remotePort == 53 || remotePort == 123 || remotePort == 853) return true
        if (protocol == Ipv4PacketInfo.PROTO_TCP && info != null) {
            val ctlFlags = Ipv4PacketInfo.TCP_SYN or Ipv4PacketInfo.TCP_FIN or Ipv4PacketInfo.TCP_RST
            if ((info.tcpFlags and ctlFlags) != 0) return true
        }
        return false
    }

    private fun shouldAllowKeepalive(
        ruleId: String,
        payloadLen: Int,
        nowMs: Long,
        intervalMs: Int
    ): Boolean {
        if (payloadLen !in 1..64) return false
        val safeInterval = intervalMs.coerceIn(400, 4000).toLong()
        val last = lastKeepaliveSentMs[ruleId] ?: 0L
        return if (nowMs - last >= safeInterval) {
            lastKeepaliveSentMs[ruleId] = nowMs
            true
        } else {
            false
        }
    }

    @Synchronized
    fun markRuleReleased(ruleId: String, recoveryMs: Int, nowMs: Long = System.currentTimeMillis()) {
        if (ruleId.isEmpty() || recoveryMs <= 0) return
        recoveryUntilMs[ruleId] = nowMs + recoveryMs.toLong()
        lastKeepaliveSentMs.remove(ruleId)
    }

    private fun isBypassPort(port: Int): Boolean =
        port == 53 || port == 80 || port == 443 || port in 7000..10005

    private fun inPortRange(port: Int, enabled: Boolean, minPort: Int, maxPort: Int): Boolean {
        if (!enabled) return false
        val lo = minOf(minPort, maxPort)
        val hi = maxOf(minPort, maxPort)
        return port in lo..hi
    }

    private fun matchesSizeWindow(length: Int, config: DesyncConfig, deterministic: Boolean): Boolean {
        val baseLo = config.minPacketBytes
        val baseHi = config.maxPacketBytes
        if (deterministic) {
            return length in baseLo..baseHi
        }
        val jLo = if (config.sizeJitterLo > 0) Random.nextInt(config.sizeJitterLo) else 0
        val jHi = if (config.sizeJitterHi > 0) Random.nextInt(config.sizeJitterHi) else 0
        var lo = baseLo + jLo
        val hi = (baseHi + jHi).coerceAtLeast(1)
        if (config.strictSizeBounds) {
            if (lo >= hi) lo = hi - 1
            return length > lo && length < hi
        }
        return length in lo..hi
    }

    private fun readUnsignedPayloadByte(
        rawData: ByteArray?,
        info: Ipv4PacketInfo?,
        byteOffset: Int
    ): Int? {
        if (rawData == null || info == null) return null
        val idx = info.payloadOffset + byteOffset
        if (byteOffset < 0 || byteOffset >= info.payloadLength || idx < 0 || idx >= rawData.size) {
            return null
        }
        return rawData[idx].toInt() and 0xFF
    }

    private fun passReasonRank(reason: ShapingReason): Int = when (reason) {
        ShapingReason.ANTI_999_SHIELD -> 10
        ShapingReason.CONFIG_DISABLED -> 9
        ShapingReason.COMMON_PORT_BYPASS, ShapingReason.SMALL_PAYLOAD_BYPASS -> 8
        ShapingReason.HEURISTIC_MISS -> 7
        ShapingReason.PORT_MISS -> 6
        ShapingReason.SIZE_MISS -> 5
        ShapingReason.GHOST_SHORT_CIRCUIT -> 4
        ShapingReason.TELE_MODE_PASS -> 3
        ShapingReason.REPLAY_SUPPRESSED -> 3
        ShapingReason.AUTO_OFF -> 2
        ShapingReason.PROTOCOL_MISS -> 1
        ShapingReason.DIRECTION_MISS -> 1
        else -> 0
    }

    private fun computeReleaseAtMs(config: DesyncConfig, nowMs: Long): Long =
        if (config.continuousHold) 0L
        else computeCycleReleaseAtMs(config.burstHoldMs, config.burstCooldownMs, nowMs)

    private fun computeCycleReleaseAtMs(burstHoldMs: Int, burstCooldownMs: Int, nowMs: Long): Long {
        val hold = burstHoldMs.coerceAtLeast(50).toLong()
        val cooldown = burstCooldownMs.coerceAtLeast(0).toLong()
        val cycle = (hold + cooldown).coerceAtLeast(hold)
        val phase = nowMs % cycle
        return if (phase < hold) nowMs + (hold - phase) else 0L
    }

    private fun priority(action: PacketAction): Int = when (action) {
        PacketAction.DROP -> 5
        PacketAction.DESYNC -> 4
        PacketAction.REORDER -> 3
        PacketAction.THROTTLE -> 2
        PacketAction.DELAY -> 1
        PacketAction.PASS -> 0
    }

    @Synchronized
    fun resetRule(ruleId: String) {
        if (ruleId.isEmpty()) return
        bandwidthBuckets.remove("tx:$ruleId")
        bandwidthBuckets.remove("rx:$ruleId")
        ppsBuckets.remove("tx:$ruleId")
        ppsBuckets.remove("rx:$ruleId")
        gilbertStates.remove(ruleId)
        lagSwitchStartedAtMs.remove(ruleId)
        lastKeepaliveSentMs.remove(ruleId)
    }

    @Synchronized
    fun resetRules(ruleIds: Set<String>) {
        ruleIds.forEach { resetRule(it) }
    }

    @Synchronized
    fun pruneInactiveRules(activeIds: Set<String>) {
        lagSwitchStartedAtMs.keys.retainAll(activeIds)
        gilbertStates.keys.retainAll(activeIds)
        lastKeepaliveSentMs.keys.retainAll(activeIds)
        bandwidthBuckets.keys.removeAll { it.substringAfter(':', "") !in activeIds }
        ppsBuckets.keys.removeAll { it.substringAfter(':', "") !in activeIds }
        if (activeIds.isEmpty()) {
            reorderCounter = 0
            spikeCounter = 0
        }
    }

    @Synchronized
    fun reset() {
        bandwidthBuckets.clear()
        ppsBuckets.clear()
        gilbertStates.clear()
        lagSwitchStartedAtMs.clear()
        recoveryUntilMs.clear()
        lastKeepaliveSentMs.clear()
        reorderCounter = 0
        spikeCounter = 0
    }
}

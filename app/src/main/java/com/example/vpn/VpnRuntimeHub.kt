package com.example.vpn

import com.example.model.DefaultDesyncButtons
import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.PacketAction
import com.example.model.PacketLogEntry
import com.example.model.ShapingReason
import com.example.model.TelemetrySample
import com.example.model.TelemetrySnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Shared runtime state between DesyncVpnService and ViewModel/UI.
 */
object VpnRuntimeHub {

    private const val MAX_LOGS = 140
    private const val MAX_SAMPLES = 48

    private val _config = MutableStateFlow(DesyncConfig())
    val config: StateFlow<DesyncConfig> = _config.asStateFlow()

    private val _buttons = MutableStateFlow(DefaultDesyncButtons.createDefaults())
    val buttons: StateFlow<List<DesyncButtonItem>> = _buttons.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    @Volatile
    var manualBurstUntilMs: Long = 0L
        private set

    private val manualFlushToken = AtomicLong(0L)
    private val clearCacheToken = AtomicLong(0L)
    private val configEpoch = AtomicLong(0L)
    private val pendingResetRuleIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val cacheClearCount = AtomicInteger(0)

    @Volatile
    var isHydrated: Boolean = false
        private set

    // EWMA smoothing for live PPS / bps readout
    private var ewmaTxPps = 0.0
    private var ewmaRxPps = 0.0

    fun markHydrated() {
        isHydrated = true
    }

    fun triggerFlushHeldPackets() {
        manualFlushToken.incrementAndGet()
    }

    fun getFlushToken(): Long = manualFlushToken.get()

    fun triggerClearCache() {
        clearCacheToken.incrementAndGet()
        capturedUdpRx50to250.set(0)
        matchedPackets.set(0)
        heldPackets.set(0)
        passedPackets.set(0)
        bypassedPackets.set(0)
        anti999Protected.set(0)
        queueOverflowDropped.set(0)
        parseFailures.set(0)
        clearLogs()
        val now = System.currentTimeMillis()
        val count = cacheClearCount.incrementAndGet()
        _telemetry.update {
            it.copy(
                capturedUdpRx50to250Count = 0L,
                packetsMatched = 0L,
                packetsHeld = 0L,
                packetsPassed = 0L,
                packetsBypassed = 0L,
                anti999ProtectedCount = 0L,
                queueOverflowDropped = 0L,
                parseFailures = 0L,
                lastCacheClearMs = now,
                cacheClearCount = count
            )
        }
    }

    fun recordCacheCleared(trimLogs: Boolean = false) {
        if (trimLogs) {
            synchronized(logsBuffer) {
                while (logsBuffer.size > 40) logsBuffer.removeLast()
            }
            synchronized(samplesBuffer) {
                while (samplesBuffer.size > 24) samplesBuffer.removeFirst()
            }
        }
        val now = System.currentTimeMillis()
        val count = cacheClearCount.incrementAndGet()
        _telemetry.update { it.copy(lastCacheClearMs = now, cacheClearCount = count) }
    }

    fun getClearCacheToken(): Long = clearCacheToken.get()

    fun getConfigEpoch(): Long = configEpoch.get()

    fun consumePendingResetRuleIds(): Set<String> {
        if (pendingResetRuleIds.isEmpty()) return emptySet()
        val snapshot = pendingResetRuleIds.toSet()
        pendingResetRuleIds.removeAll(snapshot)
        return snapshot
    }

    fun markRuleStateChanged(ruleId: String) {
        if (ruleId.isNotEmpty()) pendingResetRuleIds.add(ruleId)
        configEpoch.incrementAndGet()
    }

    private val logIdGen = AtomicLong(1L)
    private val logsBuffer = ArrayDeque<PacketLogEntry>(MAX_LOGS)
    private val samplesBuffer = ArrayDeque<TelemetrySample>(MAX_SAMPLES)

    private val totalTxPackets = AtomicLong(0)
    private val totalRxPackets = AtomicLong(0)
    private val totalTxBytes = AtomicLong(0)
    private val totalRxBytes = AtomicLong(0)
    private val delayedPackets = AtomicLong(0)
    private val desyncedPackets = AtomicLong(0)
    private val reorderedPackets = AtomicLong(0)
    private val droppedPackets = AtomicLong(0)
    private val matchedPackets = AtomicLong(0)
    private val heldPackets = AtomicLong(0)
    private val passedPackets = AtomicLong(0)
    private val bypassedPackets = AtomicLong(0)
    private val anti999Protected = AtomicLong(0)
    private val queueOverflowDropped = AtomicLong(0)
    private val parseFailures = AtomicLong(0)
    private val lastTunReadMs = AtomicLong(0L)
    @Volatile
    private var lastErrorMessage: String = ""
    private val windowTxPackets = AtomicInteger(0)
    private val windowRxPackets = AtomicInteger(0)
    private val windowTxBytes = AtomicLong(0)
    private val windowRxBytes = AtomicLong(0)
    private val windowMaxLatency = AtomicInteger(0)
    private val windowSawDrop = AtomicInteger(0)
    private val windowSawDesync = AtomicInteger(0)
    private val queuedPackets = AtomicInteger(0)
    private val activeUdpFlows = AtomicInteger(0)
    private val activeTcpFlows = AtomicInteger(0)
    private val capturedUdpRx50to250 = AtomicLong(0)

    fun updateConfig(newConfig: DesyncConfig) {
        _config.value = newConfig
        configEpoch.incrementAndGet()
    }

    fun toggleAnti999(): DesyncConfig {
        val next = _config.value.copy(anti999Enabled = !_config.value.anti999Enabled)
        updateConfig(next)
        return next
    }

    fun updateButtons(newButtons: List<DesyncButtonItem>) {
        val prevMap = _buttons.value.associateBy { it.id }
        val nextMap = newButtons.associateBy { it.id }
        prevMap.forEach { (id, prev) ->
            val next = nextMap[id]
            if (next == null || next.enabled != prev.enabled || next.config != prev.config) {
                pendingResetRuleIds.add(id)
            }
        }
        nextMap.forEach { (id, next) ->
            val prev = prevMap[id]
            if (prev == null || next.enabled != prev.enabled || next.config != prev.config) {
                pendingResetRuleIds.add(id)
            }
        }
        _buttons.value = newButtons
        configEpoch.incrementAndGet()
        val count = newButtons.count { it.enabled }
        _telemetry.update { it.copy(activeRulesCount = count) }
    }

    fun mutateButtons(transform: (List<DesyncButtonItem>) -> List<DesyncButtonItem>): List<DesyncButtonItem> {
        synchronized(this) {
            val updated = transform(_buttons.value)
            updateButtons(updated)
            return updated
        }
    }

    fun toggleButtonFromOverlay(buttonId: String) {
        mutateButtons { list ->
            list.map { btn ->
                if (btn.id == buttonId) btn.copy(enabled = !btn.enabled) else btn
            }
        }
    }

    fun moveButtonFloating(buttonId: String, x: Int, y: Int) {
        _buttons.update { list ->
            list.map { btn ->
                if (btn.id == buttonId) btn.copy(floatX = x, floatY = y) else btn
            }
        }
    }

    private val _pendingEditButtonId = MutableStateFlow<String?>(null)
    val pendingEditButtonId: StateFlow<String?> = _pendingEditButtonId.asStateFlow()

    fun requestEditButton(buttonId: String) {
        _pendingEditButtonId.value = buttonId
    }

    fun consumeEditButton() {
        _pendingEditButtonId.value = null
    }

    fun updateSingleButton(updatedButton: DesyncButtonItem) {
        mutateButtons { list ->
            list.map { btn ->
                if (btn.id == updatedButton.id) updatedButton else btn
            }
        }
    }

    fun hideButtonFloating(buttonId: String) {
        _buttons.update { list ->
            list.map { btn ->
                if (btn.id == buttonId) btn.copy(showFloating = false) else btn
            }
        }
    }

    fun isRuleActive(ruleId: String): Boolean {
        if (ruleId.isEmpty()) return false
        return _buttons.value.any { it.id == ruleId && it.enabled }
    }

    fun areAnyRulesActive(ruleIds: Set<String>): Boolean {
        if (ruleIds.isEmpty()) return false
        return _buttons.value.any { it.enabled && it.id in ruleIds }
    }

    fun triggerManualBurst(durationMs: Int = _config.value.manualBurstMs) {
        val now = System.currentTimeMillis()
        manualBurstUntilMs = now + durationMs.coerceIn(50, 15000)
        _telemetry.update { it.copy(isBurstActive = true, isFreezePhase = true) }
    }

    fun cancelManualBurst() {
        manualBurstUntilMs = 0L
        _telemetry.update { it.copy(isBurstActive = false, isFreezePhase = false) }
    }

    fun setTransitioning(transitioning: Boolean) {
        _telemetry.update { it.copy(isTransitioning = transitioning) }
    }

    fun onServiceStarted(statusMessage: String) {
        totalTxPackets.set(0)
        totalRxPackets.set(0)
        totalTxBytes.set(0)
        totalRxBytes.set(0)
        delayedPackets.set(0)
        desyncedPackets.set(0)
        reorderedPackets.set(0)
        droppedPackets.set(0)
        matchedPackets.set(0)
        heldPackets.set(0)
        passedPackets.set(0)
        bypassedPackets.set(0)
        anti999Protected.set(0)
        queueOverflowDropped.set(0)
        parseFailures.set(0)
        lastTunReadMs.set(0L)
        lastErrorMessage = ""
        ewmaTxPps = 0.0
        ewmaRxPps = 0.0
        windowTxPackets.set(0)
        windowRxPackets.set(0)
        windowTxBytes.set(0)
        windowRxBytes.set(0)
        windowMaxLatency.set(0)
        windowSawDrop.set(0)
        windowSawDesync.set(0)
        queuedPackets.set(0)
        capturedUdpRx50to250.set(0)
        synchronized(logsBuffer) { logsBuffer.clear() }
        synchronized(samplesBuffer) { samplesBuffer.clear() }

        _telemetry.value = TelemetrySnapshot(
            isRunning = true,
            isTransitioning = false,
            activeRulesCount = _buttons.value.count { it.enabled },
            connectedSinceMs = System.currentTimeMillis(),
            capturedUdpRx50to250Count = 0L,
            lastCacheClearMs = _telemetry.value.lastCacheClearMs,
            cacheClearCount = cacheClearCount.get(),
            statusMessage = statusMessage,
            lastError = "",
            isIpv4Only = true
        )
    }

    fun onServiceStopped(statusMessage: String = "Đã ngắt VPN", errorMessage: String = "") {
        manualBurstUntilMs = 0L
        queuedPackets.set(0)
        activeUdpFlows.set(0)
        activeTcpFlows.set(0)
        ewmaTxPps = 0.0
        ewmaRxPps = 0.0
        if (errorMessage.isNotEmpty()) {
            lastErrorMessage = errorMessage
        }
        _telemetry.update {
            it.copy(
                isRunning = false,
                isTransitioning = false,
                isBurstActive = false,
                isFreezePhase = false,
                queuedPackets = 0,
                currentTxBps = 0L,
                currentRxBps = 0L,
                currentTxPps = 0,
                currentRxPps = 0,
                currentLatencyMs = 0,
                activeUdpFlows = 0,
                activeTcpFlows = 0,
                lastError = if (errorMessage.isNotEmpty()) errorMessage else it.lastError,
                statusMessage = statusMessage
            )
        }
    }

    fun recordQueueOverflow() {
        queueOverflowDropped.incrementAndGet()
    }

    fun recordAnti999Shield() {
        anti999Protected.incrementAndGet()
    }

    fun recordParseFailure() {
        parseFailures.incrementAndGet()
    }

    fun recordTunRead(nowMs: Long = System.currentTimeMillis()) {
        lastTunReadMs.set(nowMs)
    }

    fun setQueueDepth(depth: Int) {
        queuedPackets.set(depth.coerceAtLeast(0))
    }

    fun setFlowCounts(udpCount: Int, tcpCount: Int) {
        activeUdpFlows.set(udpCount)
        activeTcpFlows.set(tcpCount)
    }

    fun recordPacket(
        protocol: String,
        isOutgoing: Boolean,
        endpoint: String,
        sizeBytes: Int,
        decision: ShapingDecision,
        payloadBytes: Int = sizeBytes
    ) {
        if (isOutgoing) {
            totalTxPackets.incrementAndGet()
            totalTxBytes.addAndGet(sizeBytes.toLong())
            windowTxPackets.incrementAndGet()
            windowTxBytes.addAndGet(sizeBytes.toLong())
        } else {
            totalRxPackets.incrementAndGet()
            totalRxBytes.addAndGet(sizeBytes.toLong())
            windowRxPackets.incrementAndGet()
            windowRxBytes.addAndGet(sizeBytes.toLong())
            if (protocol == "UDP" && payloadBytes in 50..250) {
                capturedUdpRx50to250.incrementAndGet()
            }
        }

        if (decision.holdUntilRuleDisabled) {
            heldPackets.incrementAndGet()
        }
        if (decision.keepaliveProtected || decision.reasonCode == ShapingReason.ANTI_999_SHIELD) {
            anti999Protected.incrementAndGet()
        }
        val isBypassed = decision.reasonCode == ShapingReason.COMMON_PORT_BYPASS ||
            decision.reasonCode == ShapingReason.SMALL_PAYLOAD_BYPASS
        if (isBypassed) {
            bypassedPackets.incrementAndGet()
        }

        when (decision.action) {
            PacketAction.DELAY, PacketAction.THROTTLE -> {
                delayedPackets.incrementAndGet()
                matchedPackets.incrementAndGet()
            }
            PacketAction.DESYNC -> {
                desyncedPackets.incrementAndGet()
                matchedPackets.incrementAndGet()
                windowSawDesync.set(1)
            }
            PacketAction.REORDER -> {
                reorderedPackets.incrementAndGet()
                matchedPackets.incrementAndGet()
                windowSawDesync.set(1)
            }
            PacketAction.DROP -> {
                droppedPackets.incrementAndGet()
                matchedPackets.incrementAndGet()
                windowSawDrop.set(1)
            }
            PacketAction.PASS -> {
                passedPackets.incrementAndGet()
            }
        }

        var prev = windowMaxLatency.get()
        while (decision.delayMs > prev && !windowMaxLatency.compareAndSet(prev, decision.delayMs)) {
            prev = windowMaxLatency.get()
        }

        val reasonText = when {
            decision.reasonCode == ShapingReason.NONE -> ""
            decision.reasonDetail.isNotEmpty() -> "${decision.reasonCode.code}(${decision.reasonDetail})"
            else -> decision.reasonCode.code
        }

        val entry = PacketLogEntry(
            id = logIdGen.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            protocol = protocol,
            isOutgoing = isOutgoing,
            endpoint = endpoint,
            sizeBytes = sizeBytes,
            delayAppliedMs = decision.delayMs,
            action = decision.action,
            ruleName = decision.ruleName,
            payloadBytes = payloadBytes,
            reasonCode = reasonText
        )

        synchronized(logsBuffer) {
            if (logsBuffer.size >= MAX_LOGS) logsBuffer.removeLast()
            logsBuffer.addFirst(entry)
        }
    }

    fun flushTelemetryTick(intervalMs: Long = 450L) {
        val now = System.currentTimeMillis()
        val rawTxPps = (windowTxPackets.getAndSet(0) * 1000.0) / intervalMs.coerceAtLeast(1L)
        val rawRxPps = (windowRxPackets.getAndSet(0) * 1000.0) / intervalMs.coerceAtLeast(1L)
        // EWMA alpha=0.45 for responsive yet smooth live PPS display
        ewmaTxPps = if (rawTxPps == 0.0 && ewmaTxPps < 0.8) 0.0 else (0.45 * rawTxPps + 0.55 * ewmaTxPps)
        ewmaRxPps = if (rawRxPps == 0.0 && ewmaRxPps < 0.8) 0.0 else (0.45 * rawRxPps + 0.55 * ewmaRxPps)
        val txPps = ewmaTxPps.roundToInt()
        val rxPps = ewmaRxPps.roundToInt()
        val txBps = (windowTxBytes.getAndSet(0) * 1000L) / intervalMs.coerceAtLeast(1L)
        val rxBps = (windowRxBytes.getAndSet(0) * 1000L) / intervalMs.coerceAtLeast(1L)
        val maxLat = windowMaxLatency.getAndSet(0)
        val sawDrop = windowSawDrop.getAndSet(0) == 1
        val sawDesync = windowSawDesync.getAndSet(0) == 1
        val burstActive = now < manualBurstUntilMs
        val activeRules = _buttons.value.count { it.enabled }

        val sample = TelemetrySample(
            timestampMs = now,
            latencyMs = maxLat,
            txPps = txPps,
            rxPps = rxPps,
            dropped = sawDrop,
            desyncActive = sawDesync || burstActive
        )

        val samplesCopy: List<TelemetrySample>
        synchronized(samplesBuffer) {
            if (samplesBuffer.size >= MAX_SAMPLES) samplesBuffer.removeFirst()
            samplesBuffer.addLast(sample)
            samplesCopy = samplesBuffer.toList()
        }

        val logsCopy: List<PacketLogEntry>
        synchronized(logsBuffer) {
            logsCopy = logsBuffer.toList()
        }

        _telemetry.update {
            it.copy(
                isBurstActive = burstActive,
                isFreezePhase = burstActive || sawDesync,
                activeRulesCount = activeRules,
                totalTxPackets = totalTxPackets.get(),
                totalRxPackets = totalRxPackets.get(),
                totalTxBytes = totalTxBytes.get(),
                totalRxBytes = totalRxBytes.get(),
                delayedPackets = delayedPackets.get(),
                desyncedPackets = desyncedPackets.get(),
                reorderedPackets = reorderedPackets.get(),
                droppedPackets = droppedPackets.get(),
                packetsMatched = matchedPackets.get(),
                packetsHeld = heldPackets.get(),
                packetsPassed = passedPackets.get(),
                packetsBypassed = bypassedPackets.get(),
                anti999ProtectedCount = anti999Protected.get(),
                queueOverflowDropped = queueOverflowDropped.get(),
                parseFailures = parseFailures.get(),
                lastTunReadMs = lastTunReadMs.get(),
                lastError = lastErrorMessage,
                isIpv4Only = true,
                queuedPackets = queuedPackets.get(),
                currentLatencyMs = maxLat,
                currentTxBps = txBps,
                currentRxBps = rxBps,
                currentTxPps = txPps,
                currentRxPps = rxPps,
                activeUdpFlows = activeUdpFlows.get(),
                activeTcpFlows = activeTcpFlows.get(),
                capturedUdpRx50to250Count = capturedUdpRx50to250.get(),
                samples = samplesCopy,
                recentLogs = logsCopy
            )
        }
    }

    fun clearLogs() {
        synchronized(logsBuffer) { logsBuffer.clear() }
        synchronized(samplesBuffer) { samplesBuffer.clear() }
        _telemetry.update { it.copy(recentLogs = emptyList(), samples = emptyList()) }
    }
}

package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.PreferencesRepository
import com.example.model.DesyncConfig
import com.example.model.SplitTunnelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DesyncVpnService : VpnService() {

    private val serviceLock = Any()
    private val vpnSessionId = AtomicLong(0L)

    @Volatile
    private var serviceScope: CoroutineScope? = null

    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null

    @Volatile
    private var tunOutput: FileOutputStream? = null
    private val tunWriteLock = Any()

    private val shaper = PacketShaperEngine()
    private val inFlightScheduled = AtomicInteger(0)

    @Volatile
    private var tcpRelay: TcpRelayEngine? = null

    private data class HeldPacket(
        val sessionId: Long,
        val clearCacheToken: Long,
        val holdRuleIds: Set<String>,
        val isOutgoing: Boolean,
        val data: ByteArray,
        val info: Ipv4PacketInfo,
        val heldAtMs: Long,
        val releaseAtMs: Long,
        val postReleaseDelayMs: Int,
        val postReleaseDuplicates: Int,
        val duplicateGapMs: Int,
        val discardOnRelease: Boolean,
        val ownHoldDelayMs: Int = 0,
        val ownHoldDuplicates: Int = 1,
        val replayIntervalMs: Int = 0,
        val isReplayPacket: Boolean = false
    )

    private val heldQueueLock = Any()
    private val heldPackets = ConcurrentLinkedQueue<HeldPacket>()
    private val heldCount = AtomicInteger(0)
    private val heldBytes = AtomicLong(0L)
    private var lastSeenFlushToken = 0L
    private var lastSeenClearCacheToken = 0L
    private var lastSeenConfigEpoch = -1L
    private var lastAutoCacheClearMs = 0L
    private var lastOverflowLogMs = 0L
    private var lastTtlLogMs = 0L
    private var lastWriteErrLogMs = 0L
    @Volatile
    private var txReplayGuardUntilMs = 0L

    private data class UdpFlowKey(
        val srcIp: String,
        val srcPort: Int,
        val dstIp: String,
        val dstPort: Int
    )

    private class UdpFlow(
        val sessionId: Long,
        val key: UdpFlowKey,
        val channel: DatagramChannel,
        val clientIp: ByteArray,
        val clientPort: Int,
        val serverIp: ByteArray,
        val serverPort: Int,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis(),
        @Volatile var readerJob: Job? = null
    )

    private val udpFlows = ConcurrentHashMap<UdpFlowKey, UdpFlow>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_CLEAR_CACHE -> {
                if (vpnSessionId.get() > 0L && serviceScope != null) {
                    val alreadyCountedByUi = lastSeenClearCacheToken != VpnRuntimeHub.getClearCacheToken()
                    lastSeenClearCacheToken = VpnRuntimeHub.getClearCacheToken()
                    clearRuntimeCache(
                        fullReset = true,
                        clearDiskCache = !alreadyCountedByUi,
                        recordCounter = !alreadyCountedByUi
                    )
                }
                return START_STICKY
            }
            ACTION_BURST -> {
                VpnRuntimeHub.triggerManualBurst()
                updateNotification()
                return START_STICKY
            }
            else -> {
                startVpn()
                return START_STICKY
            }
        }
    }

    private fun startVpn() {
        val startSession: Long
        val pfd: ParcelFileDescriptor
        val scope: CoroutineScope
        val config: DesyncConfig

        synchronized(serviceLock) {
            VpnRuntimeHub.setTransitioning(true)
            stopVpnInternalLocked(updateHub = false, clearDiskCache = VpnRuntimeHub.config.value.autoClearOnToggle)
            createNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            if (!VpnRuntimeHub.isHydrated) {
                runCatching {
                    val repo = PreferencesRepository(applicationContext)
                    runBlocking {
                        VpnRuntimeHub.updateConfig(repo.globalConfigFlow.first())
                        VpnRuntimeHub.updateButtons(repo.buttonsFlow.first())
                        repo.markCore3ModesMigrated()
                    }
                    VpnRuntimeHub.markHydrated()
                }
            }

            config = VpnRuntimeHub.config.value
            val candidateDns = config.dnsServer.trim()
            val primaryDns = if (isValidIpv4Literal(candidateDns)) candidateDns else "1.1.1.1"
            val fallbackDns = if (primaryDns == "8.8.8.8") "1.1.1.1" else "8.8.8.8"

            val established = try {
                val builder = Builder()
                    .setSession(getString(R.string.app_name))
                    .setMtu(config.mtu.coerceIn(576, 1500))
                    .setBlocking(true)
                    .addAddress(VPN_ADDRESS, 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(primaryDns)
                    .addDnsServer(fallbackDns)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    builder.setMetered(false)
                }

                // Route IPv4 cleanly through TUN
                applySplitTunnel(builder, config)
                builder.establish()
            } catch (e: Exception) {
                val msg = "Lỗi TUN: ${e.message ?: "Thiếu quyền"}"
                VpnRuntimeHub.onServiceStopped(statusMessage = msg, errorMessage = msg)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            if (established == null) {
                VpnRuntimeHub.onServiceStopped("Quyền VPN bị từ chối")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            startSession = vpnSessionId.incrementAndGet()
            pfd = established
            tunInterface = pfd
            tunOutput = FileOutputStream(pfd.fileDescriptor)
            shaper.reset()
            inFlightScheduled.set(0)
            txReplayGuardUntilMs = 0L
            clearHeldQueue()
            lastSeenFlushToken = VpnRuntimeHub.getFlushToken()
            lastSeenClearCacheToken = VpnRuntimeHub.getClearCacheToken()
            lastSeenConfigEpoch = VpnRuntimeHub.getConfigEpoch()
            VpnRuntimeHub.consumePendingResetRuleIds()
            lastAutoCacheClearMs = System.currentTimeMillis()

            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            serviceScope = scope

            tcpRelay = TcpRelayEngine(
                vpnService = this,
                scope = scope,
                emitToTun = { packet, info, srcEndpoint ->
                    if (vpnSessionId.get() == startSession) {
                        scheduleTunWrite(startSession, packet, info, srcEndpoint, isOutgoing = false)
                    }
                }
            )
        }

        VpnRuntimeHub.onServiceStarted("Đang chạy • MTU ${config.mtu}")

        // TUN packet reader
        scope.launch { runTunReader(startSession, pfd) }

        // Fast sync loop: monitors button toggles, clear-cache requests, and hold flush pacing
        scope.launch {
            while (isActive && vpnSessionId.get() == startSession) {
                syncRuntimeStateIfChanged(startSession)
                flushReleasedHeldPackets(startSession)
                delay(30L)
            }
        }

        // Telemetry, flow cleanup & periodic auto cache-clear loop
        scope.launch {
            var tick = 0
            while (isActive && vpnSessionId.get() == startSession) {
                delay(450L)
                if (vpnSessionId.get() != startSession) break
                val liveCfg = VpnRuntimeHub.config.value
                VpnRuntimeHub.setQueueDepth(inFlightScheduled.get() + heldCount.get())
                VpnRuntimeHub.setFlowCounts(udpFlows.size, tcpRelay?.activeFlowCount() ?: 0)
                VpnRuntimeHub.flushTelemetryTick(450L)
                tick++

                val now = System.currentTimeMillis()
                if (liveCfg.autoClearCache) {
                    val intervalMs = liveCfg.autoClearCacheIntervalSec.coerceIn(10, 300) * 1000L
                    if (now - lastAutoCacheClearMs >= intervalMs) {
                        lastAutoCacheClearMs = now
                        clearRuntimeCache(fullReset = false, clearDiskCache = true)
                    }
                } else if (tick % 24 == 0) {
                    pruneIdleUdpFlows()
                    tcpRelay?.pruneIdle()
                }
            }
        }
    }

    private fun syncRuntimeStateIfChanged(sessionId: Long) {
        if (vpnSessionId.get() != sessionId) return

        val clearToken = VpnRuntimeHub.getClearCacheToken()
        if (clearToken != lastSeenClearCacheToken) {
            lastSeenClearCacheToken = clearToken
            clearRuntimeCache(fullReset = true, clearDiskCache = false, recordCounter = false)
        }

        val epoch = VpnRuntimeHub.getConfigEpoch()
        if (epoch != lastSeenConfigEpoch) {
            lastSeenConfigEpoch = epoch
            val changedIds = VpnRuntimeHub.consumePendingResetRuleIds()
            val activeIds = VpnRuntimeHub.buttons.value
                .filter { it.enabled }
                .mapTo(HashSet()) { it.id }

            // Always reset changed rule timers/buckets and open Anti-999+ recovery window on disable
            if (changedIds.isNotEmpty()) {
                val liveCfg = VpnRuntimeHub.config.value
                changedIds.forEach { id ->
                    if (id !in activeIds && liveCfg.anti999Enabled) {
                        shaper.markRuleReleased(id, liveCfg.anti999RecoveryMs)
                    }
                }
                shaper.resetRules(changedIds)
            }
            shaper.pruneInactiveRules(activeIds)
            if (VpnRuntimeHub.config.value.autoClearOnToggle && activeIds.isEmpty()) {
                pruneIdleUdpFlows(maxIdleMs = 20_000L)
                tcpRelay?.pruneIdle(maxIdleMs = 30_000L)
            }
            runCatching { updateNotification() }
        }
    }

    private fun clearRuntimeCache(
        fullReset: Boolean,
        clearDiskCache: Boolean,
        recordCounter: Boolean = true
    ) {
        val activeIds = VpnRuntimeHub.buttons.value
            .filter { it.enabled }
            .mapTo(HashSet()) { it.id }

        if (fullReset) {
            shaper.reset()
            clearHeldQueue()
            udpFlows.keys.toList().forEach { closeUdpFlow(it) }
            tcpRelay?.closeAll()
            inFlightScheduled.set(0)
        } else {
            shaper.pruneInactiveRules(activeIds)
            pruneOrphanedHeldPackets()
            pruneIdleUdpFlows(maxIdleMs = 15_000L)
            tcpRelay?.pruneIdle(maxIdleMs = 25_000L)
        }

        if (clearDiskCache) {
            clearAppTempCacheDir()
        }

        if (recordCounter) {
            VpnRuntimeHub.recordCacheCleared(trimLogs = !fullReset)
        }
    }

    private fun isValidIpv4Literal(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
        }
    }

    private fun pruneOrphanedHeldPackets() {
        synchronized(heldQueueLock) {
            if (heldPackets.isEmpty()) return
            val now = System.currentTimeMillis()
            val keep = ArrayList<HeldPacket>()
            var pkt = heldPackets.poll()
            while (pkt != null) {
                heldCount.decrementAndGet()
                heldBytes.addAndGet(-pkt.data.size.toLong())
                val sessionValid = pkt.sessionId == vpnSessionId.get()
                val ruleStillActive = pkt.holdRuleIds.isNotEmpty() && VpnRuntimeHub.areAnyRulesActive(pkt.holdRuleIds)
                val isManualBurst = pkt.holdRuleIds.isEmpty() && pkt.releaseAtMs > now && VpnRuntimeHub.manualBurstUntilMs > now
                val freshEnough = (now - pkt.heldAtMs) < MAX_LOCK_HOLD_MS
                if (!freshEnough && now - lastTtlLogMs > 5_000L) {
                    lastTtlLogMs = now
                    android.util.Log.w("DesyncVpnService", "Held packet expired after MAX_LOCK_HOLD_MS=${MAX_LOCK_HOLD_MS}ms")
                }
                if (sessionValid && freshEnough && (ruleStillActive || isManualBurst)) {
                    keep.add(pkt)
                }
                pkt = heldPackets.poll()
            }
            keep.forEach {
                heldPackets.add(it)
                heldCount.incrementAndGet()
                heldBytes.addAndGet(it.data.size.toLong())
            }
        }
    }

    private fun clearHeldQueue() {
        synchronized(heldQueueLock) {
            heldPackets.clear()
            heldCount.set(0)
            heldBytes.set(0L)
        }
    }

    private fun clearAppTempCacheDir() {
        runCatching {
            val dir = cacheDir ?: return@runCatching
            dir.listFiles()?.forEach { child ->
                if (child.name != "datastore") {
                    deleteRecursivelySafe(child)
                }
            }
        }
    }

    private fun deleteRecursivelySafe(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursivelySafe(it) }
        }
        runCatching { file.delete() }
    }

    private fun flushReleasedHeldPackets(sessionId: Long) {
        if (vpnSessionId.get() != sessionId) return
        val forceFlushAll: Boolean
        val toRelease = ArrayList<HeldPacket>()
        val liveCfg = VpnRuntimeHub.config.value
        val maxHoldCapMs = if (liveCfg.anti999Enabled) {
            liveCfg.anti999MaxHoldMs.coerceIn(800, 12000).toLong()
        } else {
            MAX_LOCK_HOLD_MS
        }
        synchronized(heldQueueLock) {
            if (heldPackets.isEmpty()) return
            val now = System.currentTimeMillis()
            val currentFlushToken = VpnRuntimeHub.getFlushToken()
            forceFlushAll = currentFlushToken != lastSeenFlushToken
            if (forceFlushAll) lastSeenFlushToken = currentFlushToken
            val currentCacheToken = VpnRuntimeHub.getClearCacheToken()
            val reQueue = ArrayList<HeldPacket>()
            var pkt = heldPackets.poll()
            while (pkt != null) {
                heldCount.decrementAndGet()
                heldBytes.addAndGet(-pkt.data.size.toLong())

                if (pkt.sessionId != sessionId || pkt.clearCacheToken != currentCacheToken) {
                    pkt = heldPackets.poll()
                    continue
                }

                val ruleStillActive = pkt.holdRuleIds.isNotEmpty() && VpnRuntimeHub.areAnyRulesActive(pkt.holdRuleIds)
                val cycleStillHolding = pkt.releaseAtMs > 0L && now < pkt.releaseAtMs
                val isManualBurst = pkt.holdRuleIds.isEmpty() && pkt.releaseAtMs > 0L

                val expiredTtl = now - pkt.heldAtMs >= MAX_LOCK_HOLD_MS
                val hitAnti999Cap = liveCfg.anti999Enabled && (now - pkt.heldAtMs >= maxHoldCapMs)
                if (expiredTtl && now - lastTtlLogMs > 5_000L) {
                    lastTtlLogMs = now
                    android.util.Log.w(
                        "DesyncVpnService",
                        "TTL reached (${MAX_LOCK_HOLD_MS}ms); ${if (pkt.discardOnRelease) "discarding" else "flushing"} held packet"
                    )
                }

                val keepHolding = when {
                    forceFlushAll -> false
                    expiredTtl -> false
                    hitAnti999Cap -> false
                    isManualBurst -> now < pkt.releaseAtMs && VpnRuntimeHub.manualBurstUntilMs > now
                    !ruleStillActive -> false
                    pkt.releaseAtMs > 0L -> cycleStillHolding
                    else -> true
                }

                if (keepHolding) {
                    reQueue.add(pkt)
                } else if (hitAnti999Cap || forceFlushAll || !pkt.discardOnRelease) {
                    if (hitAnti999Cap) {
                        VpnRuntimeHub.recordAnti999Shield()
                        pkt.holdRuleIds.forEach { id -> shaper.markRuleReleased(id, liveCfg.anti999RecoveryMs, now) }
                    }
                    toRelease.add(pkt)
                }
                pkt = heldPackets.poll()
            }
            reQueue.forEach {
                heldPackets.add(it)
                heldCount.incrementAndGet()
                heldBytes.addAndGet(it.data.size.toLong())
            }
        }
        if (toRelease.isNotEmpty()) {
            // Adaptive FIFO replay pacing: bound total drain time <= 450ms and guard live TX from overtaking replay tail
            val batchSize = toRelease.size
            val maxRawSpacing = toRelease.maxOf { it.replayIntervalMs }.coerceIn(0, 100)
            val adaptiveSpacingMs = when {
                forceFlushAll || maxRawSpacing <= 0 -> 0L
                maxRawSpacing.toLong() * batchSize <= MAX_REPLAY_DRAIN_MS -> maxRawSpacing.toLong()
                else -> (MAX_REPLAY_DRAIN_MS / batchSize.coerceAtLeast(1)).coerceAtLeast(1L)
            }
            val nowMs = System.currentTimeMillis()
            val hasTxReplay = toRelease.any { it.isOutgoing && it.isReplayPacket }
            if (hasTxReplay && adaptiveSpacingMs > 0L) {
                txReplayGuardUntilMs = maxOf(txReplayGuardUntilMs, nowMs + (adaptiveSpacingMs * batchSize) + 20L)
            }
            var cumulativeReplayMs = 0L
            for (released in toRelease) {
                if (vpnSessionId.get() != sessionId) break
                emitReleasedPacket(
                    sessionId = sessionId,
                    pkt = released,
                    forceFlushAll = forceFlushAll,
                    replayOffsetMs = cumulativeReplayMs
                )
                if (released.replayIntervalMs > 0 && adaptiveSpacingMs > 0L) {
                    cumulativeReplayMs += adaptiveSpacingMs
                }
            }
        }
    }

    private fun emitReleasedPacket(
        sessionId: Long,
        pkt: HeldPacket,
        forceFlushAll: Boolean,
        replayOffsetMs: Long = 0L
    ) {
        if (vpnSessionId.get() != sessionId) return
        val cfg = VpnRuntimeHub.config.value
        val buttons = VpnRuntimeHub.buttons.value
        val now = System.currentTimeMillis()
        val clearTokenAtSchedule = VpnRuntimeHub.getClearCacheToken()

        // B2: Re-evaluate currently active buttons. For replay packets, suppress HOLD globally
        // (avoid re-enqueue loops) but suppress DROP ONLY for the originating hold rule(s)
        // so independent rules like GHOST V3 still apply cleanly.
        val liveDecision = shaper.evaluateButtons(
            packetSizeBytes = pkt.info.totalLength,
            protocol = pkt.info.protocol,
            isOutgoing = pkt.isOutgoing,
            buttons = buttons,
            manualBurstUntilMs = VpnRuntimeHub.manualBurstUntilMs,
            stackEffects = cfg.stackEffects,
            packetInfo = pkt.info,
            rawData = pkt.data,
            nowMs = now,
            suppressHold = true,
            suppressDrop = forceFlushAll,
            suppressDropRuleIds = if (!forceFlushAll && pkt.isReplayPacket) pkt.holdRuleIds else emptySet(),
            anti999Enabled = cfg.anti999Enabled,
            anti999MaxDelayMs = cfg.anti999MaxDelayMs,
            anti999KeepaliveIntervalMs = cfg.anti999KeepaliveIntervalMs
        )

        if (!forceFlushAll && liveDecision.drop) {
            VpnRuntimeHub.recordPacket(
                protocol = pkt.info.protocolName,
                isOutgoing = pkt.isOutgoing,
                endpoint = if (pkt.isOutgoing) pkt.info.dstEndpoint() else pkt.info.srcEndpoint(),
                sizeBytes = pkt.info.totalLength,
                decision = liveDecision,
                payloadBytes = pkt.info.payloadLength
            )
            return
        }

        val holdRuleStillActive = pkt.holdRuleIds.isNotEmpty() && VpnRuntimeHub.areAnyRulesActive(pkt.holdRuleIds)
        val rawDelay: Int
        val rawCopies: Int
        val rawGapMs: Int

        if (cfg.stackEffects) {
            if (holdRuleStillActive || forceFlushAll) {
                rawDelay = liveDecision.delayMs
                rawCopies = liveDecision.duplicateTimes
                rawGapMs = liveDecision.duplicateGapMs
            } else {
                rawDelay = pkt.ownHoldDelayMs + liveDecision.delayMs
                rawCopies = 1 + (pkt.ownHoldDuplicates - 1).coerceAtLeast(0) + (liveDecision.duplicateTimes - 1).coerceAtLeast(0)
                rawGapMs = maxOf(pkt.duplicateGapMs, liveDecision.duplicateGapMs)
            }
        } else {
            val hasLiveEffect = liveDecision.delayMs > 0 || liveDecision.duplicateTimes > 1
            if (hasLiveEffect) {
                rawDelay = liveDecision.delayMs
                rawCopies = liveDecision.duplicateTimes
                rawGapMs = liveDecision.duplicateGapMs
            } else {
                rawDelay = pkt.postReleaseDelayMs
                rawCopies = pkt.postReleaseDuplicates
                rawGapMs = pkt.duplicateGapMs
            }
        }

        val copies = rawCopies.coerceIn(1, 8)
        val extraDelay = rawDelay.coerceAtLeast(0)
        val gapMs = rawGapMs.coerceIn(0, 200).toLong()
        val totalBaseDelayMs = extraDelay.toLong() + replayOffsetMs.coerceAtLeast(0L)

        if (totalBaseDelayMs > 0L || copies > 1) {
            val scope = serviceScope ?: return
            inFlightScheduled.addAndGet(copies)
            for (i in 0 until copies) {
                val staggerMs = totalBaseDelayMs + (i * gapMs)
                scope.launch {
                    try {
                        if (staggerMs > 0L) delay(staggerMs)
                        if (vpnSessionId.get() != sessionId || VpnRuntimeHub.getClearCacheToken() != clearTokenAtSchedule) {
                            return@launch
                        }
                        if (pkt.isOutgoing) forwardOutgoing(sessionId, pkt.data, pkt.info) else writeTun(sessionId, pkt.data)
                    } finally {
                        inFlightScheduled.decrementAndGet()
                    }
                }
            }
        } else {
            if (pkt.isOutgoing) forwardOutgoing(sessionId, pkt.data, pkt.info) else writeTun(sessionId, pkt.data)
        }
    }

    private fun enqueueHeldPacket(
        sessionId: Long,
        decision: ShapingDecision,
        isOutgoing: Boolean,
        data: ByteArray,
        info: Ipv4PacketInfo
    ) {
        if (vpnSessionId.get() != sessionId) return
        val ruleIds = decision.holdRuleIds.ifEmpty {
            if (decision.ruleId.isNotEmpty()) setOf(decision.ruleId) else emptySet()
        }
        synchronized(heldQueueLock) {
            if (vpnSessionId.get() != sessionId) return
            while (heldCount.get() >= MAX_HELD_PACKETS || heldBytes.get() + data.size > MAX_HELD_BYTES) {
                val dropped = heldPackets.poll() ?: break
                heldCount.decrementAndGet()
                heldBytes.addAndGet(-dropped.data.size.toLong())
                VpnRuntimeHub.recordQueueOverflow()
                val now = System.currentTimeMillis()
                if (now - lastOverflowLogMs > 2_000L) {
                    lastOverflowLogMs = now
                    android.util.Log.w(
                        "DesyncVpnService",
                        "QUEUE_OVERFLOW: dropped oldest held packet (count=${heldCount.get()}, bytes=${heldBytes.get()})"
                    )
                }
            }
            heldPackets.add(
                HeldPacket(
                    sessionId = sessionId,
                    clearCacheToken = VpnRuntimeHub.getClearCacheToken(),
                    holdRuleIds = ruleIds,
                    isOutgoing = isOutgoing,
                    data = data,
                    info = info,
                    heldAtMs = System.currentTimeMillis(),
                    releaseAtMs = decision.releaseAtMs,
                    postReleaseDelayMs = decision.delayMs,
                    postReleaseDuplicates = decision.duplicateTimes,
                    duplicateGapMs = decision.duplicateGapMs,
                    discardOnRelease = decision.discardOnRelease,
                    ownHoldDelayMs = decision.holdOwnDelayMs,
                    ownHoldDuplicates = decision.holdOwnDuplicateTimes,
                    replayIntervalMs = decision.replayIntervalMs,
                    isReplayPacket = decision.isReplayPacket
                )
            )
            heldCount.incrementAndGet()
            heldBytes.addAndGet(data.size.toLong())
        }
    }

    private fun applySplitTunnel(builder: Builder, config: DesyncConfig) {
        when (config.splitTunnelMode) {
            SplitTunnelMode.ALL_APPS -> {
                runCatching { builder.addDisallowedApplication(packageName) }
            }
            SplitTunnelMode.ALLOW_LIST -> {
                val allowed = config.selectedPackages - packageName
                if (allowed.isEmpty()) {
                    runCatching { builder.addDisallowedApplication(packageName) }
                } else {
                    allowed.forEach { pkg -> runCatching { builder.addAllowedApplication(pkg) } }
                }
            }
            SplitTunnelMode.BYPASS_LIST -> {
                runCatching { builder.addDisallowedApplication(packageName) }
                config.selectedPackages.forEach { pkg ->
                    if (pkg != packageName) runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
        }
    }

    private suspend fun runTunReader(sessionId: Long, pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val buffer = ByteArray(65535)
        var fatalError: String? = null
        try {
            while (serviceScope?.isActive == true && vpnSessionId.get() == sessionId) {
                val read = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (isTransientIoError(e) && vpnSessionId.get() == sessionId) {
                        delay(5L)
                        continue
                    }
                    if (vpnSessionId.get() == sessionId) {
                        fatalError = e.message ?: "Mất luồng đọc TUN"
                    }
                    break
                }
                if (read <= 0) {
                    delay(2L)
                    continue
                }
                if (vpnSessionId.get() != sessionId) break
                VpnRuntimeHub.recordTunRead(System.currentTimeMillis())

                val info = IpPacketUtils.parseIpv4(buffer, read)
                if (info == null) {
                    VpnRuntimeHub.recordParseFailure()
                    continue
                }
                val cfg = VpnRuntimeHub.config.value
                val buttons = VpnRuntimeHub.buttons.value
                val decision = shaper.evaluateButtons(
                    packetSizeBytes = info.totalLength,
                    protocol = info.protocol,
                    isOutgoing = true,
                    buttons = buttons,
                    manualBurstUntilMs = VpnRuntimeHub.manualBurstUntilMs,
                    stackEffects = cfg.stackEffects,
                    packetInfo = info,
                    rawData = buffer,
                    anti999Enabled = cfg.anti999Enabled,
                    anti999MaxDelayMs = cfg.anti999MaxDelayMs,
                    anti999KeepaliveIntervalMs = cfg.anti999KeepaliveIntervalMs
                )

                VpnRuntimeHub.recordPacket(
                    protocol = info.protocolName,
                    isOutgoing = true,
                    endpoint = info.dstEndpoint(),
                    sizeBytes = info.totalLength,
                    decision = decision,
                    payloadBytes = info.payloadLength
                )

                if (decision.drop) continue

                val copy = buffer.copyOfRange(0, read)
                when {
                    decision.holdUntilRuleDisabled -> {
                        enqueueHeldPacket(sessionId = sessionId, decision = decision, isOutgoing = true, data = copy, info = info)
                    }
                    decision.delayMs > 0 || decision.duplicateTimes > 1 -> {
                        val scope = serviceScope ?: continue
                        val clearTokenAtSchedule = VpnRuntimeHub.getClearCacheToken()
                        val copies = decision.duplicateTimes.coerceIn(1, 8)
                        val gapMs = decision.duplicateGapMs.coerceIn(0, 200).toLong()
                        inFlightScheduled.addAndGet(copies)
                        for (i in 0 until copies) {
                            val staggerMs = decision.delayMs.toLong() + (i * gapMs)
                            scope.launch {
                                try {
                                    if (staggerMs > 0L) delay(staggerMs)
                                    if (vpnSessionId.get() != sessionId || VpnRuntimeHub.getClearCacheToken() != clearTokenAtSchedule) {
                                        return@launch
                                    }
                                    forwardOutgoing(sessionId, copy, info)
                                } finally {
                                    inFlightScheduled.decrementAndGet()
                                }
                            }
                        }
                    }
                    else -> {
                        val replayGuardWaitMs = (txReplayGuardUntilMs - System.currentTimeMillis()).coerceIn(0L, 450L)
                        if (info.protocol == Ipv4PacketInfo.PROTO_UDP && replayGuardWaitMs > 0L && !decision.keepaliveProtected) {
                            val scope = serviceScope ?: continue
                            val clearTokenAtSchedule = VpnRuntimeHub.getClearCacheToken()
                            inFlightScheduled.incrementAndGet()
                            scope.launch {
                                try {
                                    delay(replayGuardWaitMs)
                                    if (vpnSessionId.get() != sessionId || VpnRuntimeHub.getClearCacheToken() != clearTokenAtSchedule) {
                                        return@launch
                                    }
                                    forwardOutgoing(sessionId, copy, info)
                                } finally {
                                    inFlightScheduled.decrementAndGet()
                                }
                            }
                        } else {
                            forwardOutgoing(sessionId, copy, info)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (vpnSessionId.get() == sessionId) {
                fatalError = e.message ?: "Lỗi luồng VPN"
            }
        } finally {
            if (fatalError != null && vpnSessionId.get() == sessionId) {
                val msg = "Lỗi VPN: $fatalError"
                android.util.Log.e("DesyncVpnService", msg)
                synchronized(serviceLock) {
                    if (vpnSessionId.get() == sessionId) {
                        stopVpnInternalLocked(updateHub = false, clearDiskCache = false)
                    }
                }
                VpnRuntimeHub.onServiceStopped(statusMessage = msg, errorMessage = msg)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun forwardOutgoing(sessionId: Long, raw: ByteArray, info: Ipv4PacketInfo) {
        if (vpnSessionId.get() != sessionId) return
        when (info.protocol) {
            Ipv4PacketInfo.PROTO_UDP -> handleUdpOutgoing(sessionId, raw, info)
            Ipv4PacketInfo.PROTO_TCP -> tcpRelay?.handleOutgoingPacket(raw, info)
            else -> Unit
        }
    }

    private fun handleUdpOutgoing(sessionId: Long, raw: ByteArray, info: Ipv4PacketInfo) {
        if (vpnSessionId.get() != sessionId) return
        val key = UdpFlowKey(
            srcIp = IpPacketUtils.formatIpv4(info.srcIp),
            srcPort = info.srcPort,
            dstIp = IpPacketUtils.formatIpv4(info.dstIp),
            dstPort = info.dstPort
        )
        var flow = udpFlows[key]
        if (flow == null || flow.sessionId != sessionId) {
            val ch = runCatching {
                val opened = DatagramChannel.open()
                if (!protect(opened.socket())) {
                    runCatching { opened.close() }
                    return@runCatching null
                }
                runCatching { opened.socket().receiveBufferSize = 4 * 1024 * 1024 }
                runCatching { opened.socket().sendBufferSize = 2 * 1024 * 1024 }
                runCatching { opened.socket().trafficClass = 24 }
                opened.configureBlocking(true)
                opened.connect(InetSocketAddress(info.dstAddress(), info.dstPort))
                opened
            }.getOrNull() ?: return

            if (vpnSessionId.get() != sessionId) {
                runCatching { ch.close() }
                return
            }

            val candidate = UdpFlow(
                sessionId = sessionId,
                key = key,
                channel = ch,
                clientIp = info.srcIp.copyOf(),
                clientPort = info.srcPort,
                serverIp = info.dstIp.copyOf(),
                serverPort = info.dstPort
            )
            val raced = udpFlows.putIfAbsent(key, candidate)
            if (raced != null && raced.sessionId == sessionId) {
                runCatching { ch.close() }
                flow = raced
            } else {
                if (raced != null) {
                    udpFlows[key] = candidate
                    raced.readerJob?.cancel()
                    runCatching { raced.channel.close() }
                }
                candidate.readerJob = serviceScope?.launch(Dispatchers.IO) {
                    readUdpResponses(candidate)
                }
                flow = candidate
            }
        }

        flow.lastActiveMs = System.currentTimeMillis()
        if (info.payloadLength > 0) {
            runCatching {
                val payload = ByteBuffer.wrap(raw, info.payloadOffset, info.payloadLength)
                flow.channel.write(payload)
            }.onFailure {
                if (udpFlows[key] === flow) closeUdpFlow(key)
            }
        }
    }

    private suspend fun readUdpResponses(flow: UdpFlow) {
        val buf = ByteArray(65535)
        val bb = ByteBuffer.wrap(buf)
        try {
            while (serviceScope?.isActive == true && vpnSessionId.get() == flow.sessionId && flow.channel.isOpen) {
                bb.clear()
                val read = try {
                    flow.channel.read(bb)
                } catch (e: IOException) {
                    if (isTransientIoError(e) && vpnSessionId.get() == flow.sessionId && flow.channel.isOpen) {
                        delay(5L)
                        continue
                    }
                    throw e
                }
                if (read <= 0) {
                    delay(10)
                    continue
                }
                if (vpnSessionId.get() != flow.sessionId) break
                flow.lastActiveMs = System.currentTimeMillis()
                val packet = IpPacketUtils.buildUdpPacket(
                    srcIp = flow.serverIp,
                    dstIp = flow.clientIp,
                    srcPort = flow.serverPort,
                    dstPort = flow.clientPort,
                    payload = buf,
                    payloadLength = read
                )
                val info = IpPacketUtils.parseIpv4(packet, packet.size) ?: continue
                scheduleTunWrite(flow.sessionId, packet, info, info.srcEndpoint(), isOutgoing = false)
            }
        } catch (_: Exception) {
            // Closed
        } finally {
            if (udpFlows[flow.key] === flow) {
                closeUdpFlow(flow.key)
            }
        }
    }

    private fun isTransientIoError(e: Throwable): Boolean {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause is ErrnoException) {
                return cause.errno == OsConstants.EAGAIN ||
                    cause.errno == OsConstants.EINTR
            }
            val msg = cause.message
            if (msg != null && (msg.contains("EAGAIN") || msg.contains("Try again") || msg.contains("EINTR"))) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    private fun scheduleTunWrite(
        sessionId: Long,
        packet: ByteArray,
        info: Ipv4PacketInfo,
        endpoint: String,
        isOutgoing: Boolean
    ) {
        if (vpnSessionId.get() != sessionId) return
        val cfg = VpnRuntimeHub.config.value
        val buttons = VpnRuntimeHub.buttons.value
        val decision = shaper.evaluateButtons(
            packetSizeBytes = info.totalLength,
            protocol = info.protocol,
            isOutgoing = isOutgoing,
            buttons = buttons,
            manualBurstUntilMs = VpnRuntimeHub.manualBurstUntilMs,
            stackEffects = cfg.stackEffects,
            packetInfo = info,
            rawData = packet,
            anti999Enabled = cfg.anti999Enabled,
            anti999MaxDelayMs = cfg.anti999MaxDelayMs,
            anti999KeepaliveIntervalMs = cfg.anti999KeepaliveIntervalMs
        )
        VpnRuntimeHub.recordPacket(
            protocol = info.protocolName,
            isOutgoing = isOutgoing,
            endpoint = endpoint,
            sizeBytes = info.totalLength,
            decision = decision,
            payloadBytes = info.payloadLength
        )
        if (decision.drop) return

        when {
            decision.holdUntilRuleDisabled -> {
                enqueueHeldPacket(sessionId = sessionId, decision = decision, isOutgoing = false, data = packet, info = info)
            }
            decision.delayMs > 0 || decision.duplicateTimes > 1 -> {
                val scope = serviceScope ?: return
                val clearTokenAtSchedule = VpnRuntimeHub.getClearCacheToken()
                val copies = decision.duplicateTimes.coerceIn(1, 8)
                val gapMs = decision.duplicateGapMs.coerceIn(0, 200).toLong()
                inFlightScheduled.addAndGet(copies)
                for (i in 0 until copies) {
                    val staggerMs = decision.delayMs.toLong() + (i * gapMs)
                    scope.launch {
                        try {
                            if (staggerMs > 0L) delay(staggerMs)
                            if (vpnSessionId.get() != sessionId || VpnRuntimeHub.getClearCacheToken() != clearTokenAtSchedule) {
                                return@launch
                            }
                            writeTun(sessionId, packet)
                        } finally {
                            inFlightScheduled.decrementAndGet()
                        }
                    }
                }
            }
            else -> writeTun(sessionId, packet)
        }
    }

    private fun writeTun(sessionId: Long, packet: ByteArray) {
        if (vpnSessionId.get() != sessionId) return
        synchronized(tunWriteLock) {
            if (vpnSessionId.get() != sessionId) return
            runCatching { tunOutput?.write(packet) }.onFailure { err ->
                val now = System.currentTimeMillis()
                if (now - lastWriteErrLogMs > 5_000L) {
                    lastWriteErrLogMs = now
                    android.util.Log.w("DesyncVpnService", "TUN write failed: ${err.message}")
                }
            }
        }
    }

    private fun pruneIdleUdpFlows(maxIdleMs: Long = 60_000L) {
        val now = System.currentTimeMillis()
        val heldFlowKeys = HashSet<UdpFlowKey>()
        heldPackets.forEach { pkt ->
            if (pkt.info.protocol == Ipv4PacketInfo.PROTO_UDP) {
                val srcIp = IpPacketUtils.formatIpv4(pkt.info.srcIp)
                val dstIp = IpPacketUtils.formatIpv4(pkt.info.dstIp)
                val key = if (pkt.isOutgoing) {
                    UdpFlowKey(srcIp, pkt.info.srcPort, dstIp, pkt.info.dstPort)
                } else {
                    UdpFlowKey(dstIp, pkt.info.dstPort, srcIp, pkt.info.srcPort)
                }
                heldFlowKeys.add(key)
            }
        }
        udpFlows.entries.forEach { (key, flow) ->
            if (key !in heldFlowKeys && now - flow.lastActiveMs > maxIdleMs) {
                closeUdpFlow(key)
            }
        }
    }

    private fun closeUdpFlow(key: UdpFlowKey) {
        val flow = udpFlows.remove(key) ?: return
        flow.readerJob?.cancel()
        runCatching { flow.channel.close() }
    }

    private fun stopVpn() {
        synchronized(serviceLock) {
            stopVpnInternalLocked(updateHub = true, clearDiskCache = VpnRuntimeHub.config.value.autoClearOnToggle)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopVpnInternalLocked(updateHub: Boolean, clearDiskCache: Boolean) {
        // Invalidate current session first so all in-flight coroutines stop immediately
        vpnSessionId.incrementAndGet()
        serviceScope?.cancel()
        serviceScope = null
        clearHeldQueue()
        inFlightScheduled.set(0)
        txReplayGuardUntilMs = 0L
        shaper.reset()
        tcpRelay?.closeAll()
        tcpRelay = null
        udpFlows.keys.toList().forEach { closeUdpFlow(it) }
        synchronized(tunWriteLock) {
            runCatching { tunOutput?.close() }
            tunOutput = null
        }
        runCatching { tunInterface?.close() }
        tunInterface = null
        if (clearDiskCache) {
            clearAppTempCacheDir()
            VpnRuntimeHub.recordCacheCleared(trimLogs = true)
        }
        if (updateHub) {
            VpnRuntimeHub.onServiceStopped()
        }
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        synchronized(serviceLock) {
            val hadActiveSession = serviceScope != null || tunInterface != null
            stopVpnInternalLocked(updateHub = hadActiveSession, clearDiskCache = VpnRuntimeHub.config.value.autoClearOnToggle)
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DesyncVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val clearIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, DesyncVpnService::class.java).apply { action = ACTION_CLEAR_CACHE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val burstIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DesyncVpnService::class.java).apply { action = ACTION_BURST },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val activeNames = VpnRuntimeHub.buttons.value.filter { it.enabled }.joinToString("+") { it.name }
        val contentText = if (activeNames.isBlank()) "Không có nút bật • Truyền thẳng" else "Đang bật: $activeNames"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.vpn_notification_burst), burstIntent)
            .addAction(0, "Xoá đệm", clearIntent)
            .addAction(0, getString(R.string.vpn_notification_stop), stopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        const val ACTION_START = "com.example.vpn.ACTION_START"
        const val ACTION_STOP = "com.example.vpn.ACTION_STOP"
        const val ACTION_BURST = "com.example.vpn.ACTION_BURST"
        const val ACTION_CLEAR_CACHE = "com.example.vpn.ACTION_CLEAR_CACHE"
        private const val CHANNEL_ID = "desync_vpn_channel"
        private const val NOTIFICATION_ID = 4201
        private const val VPN_ADDRESS = "10.88.0.2"
        private const val MAX_HELD_PACKETS = 2000
        private const val MAX_HELD_BYTES = 4_000_000L
        private const val MAX_LOCK_HOLD_MS = 300_000L
        private const val MAX_REPLAY_DRAIN_MS = 450L
    }
}

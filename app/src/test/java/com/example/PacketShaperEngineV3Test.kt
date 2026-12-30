package com.example

import com.example.model.DefaultDesyncButtons
import com.example.model.DesyncButtonItem
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.JitterAlgorithm
import com.example.model.PacketAction
import com.example.model.ProtocolFilter
import com.example.model.ShapingReason
import com.example.model.ThrottlePolicy
import com.example.model.findRuleOverlaps
import com.example.vpn.IpPacketUtils
import com.example.vpn.Ipv4PacketInfo
import com.example.vpn.PacketShaperEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketShaperEngineV3Test {

    private data class BuiltPacket(val raw: ByteArray, val info: Ipv4PacketInfo)

    private fun buildUdp(
        srcPort: Int,
        dstPort: Int,
        payloadLength: Int,
        byteAtOffset4: Int = 20
    ): BuiltPacket {
        val payload = ByteArray(payloadLength) { 0x42 }
        if (payloadLength > 4) {
            payload[4] = byteAtOffset4.toByte()
        }
        val raw = IpPacketUtils.buildUdpPacket(
            srcIp = byteArrayOf(10, 88, 0, 2),
            dstIp = byteArrayOf(198.toByte(), 51, 100, 10),
            srcPort = srcPort,
            dstPort = dstPort,
            payload = payload,
            payloadLength = payloadLength
        )
        val info = IpPacketUtils.parseIpv4(raw, raw.size)
        assertNotNull("Expected valid IPv4 UDP packet", info)
        return BuiltPacket(raw, info!!)
    }

    private fun buildTcpInfo(
        srcPort: Int,
        dstPort: Int,
        payloadLength: Int,
        tcpFlags: Int
    ): Ipv4PacketInfo = Ipv4PacketInfo(
        version = 4,
        ihlBytes = 20,
        totalLength = 40 + payloadLength,
        protocol = Ipv4PacketInfo.PROTO_TCP,
        srcIp = byteArrayOf(10, 88, 0, 2),
        dstIp = byteArrayOf(198.toByte(), 51, 100, 10),
        srcPort = srcPort,
        dstPort = dstPort,
        payloadOffset = 40,
        payloadLength = payloadLength,
        tcpFlags = tcpFlags
    )

    private fun freezeButton(): DesyncButtonItem =
        DefaultDesyncButtons.createDefaults().first { it.id == "btn_freeze_v3" }.copy(enabled = true)

    private fun ghostButton(): DesyncButtonItem =
        DefaultDesyncButtons.createDefaults().first { it.id == "btn_ghost_v3" }.copy(enabled = true)

    private fun teleButton(
        teleMode: Int = 0,
        direction: DirectionFilter = DirectionFilter.UPLINK_TX,
        heuristicEnabled: Boolean = false,
        portRangeEnabled: Boolean = false,
        secondaryPortRangeEnabled: Boolean = false
    ): DesyncButtonItem {
        val base = DefaultDesyncButtons.createDefaults().first { it.id == "btn_tele_v3" }
        return base.copy(
            enabled = true,
            config = base.config.copy(
                teleMode = teleMode,
                directionFilter = direction,
                heuristicEnabled = heuristicEnabled,
                portRangeEnabled = portRangeEnabled,
                secondaryPortRangeEnabled = secondaryPortRangeEnabled
            )
        )
    }

    @Test
    fun payloadLength_excludesIpv4AndUdpHeaders() {
        val pkt = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 100)
        assertEquals(100, pkt.info.payloadLength)
        assertEquals(128, pkt.info.totalLength)
    }

    @Test
    fun freezeV3_isDeterministicZeroRandomOnAllNonDnsPorts() {
        val engine = PacketShaperEngine()
        val freeze = freezeButton()
        assertFalse(freeze.config.portRangeEnabled)
        assertEquals(0, freeze.config.sizeJitterLo)
        assertEquals(0, freeze.config.sizeJitterHi)
        assertEquals(0, freeze.config.jitterMs)
        assertFalse(freeze.config.strictSizeBounds)
        assertFalse(freeze.config.gilbertBurstLoss)

        // Even if noisy random fields are injected, FREEZE_V3 MUST lock them out.
        val noisyFreeze = freeze.copy(
            config = freeze.config.copy(
                sizeJitterLo = 30,
                sizeJitterHi = 80,
                strictSizeBounds = true,
                jitterMs = 250,
                jitterAlgorithm = JitterAlgorithm.GAUSSIAN,
                gilbertBurstLoss = true,
                packetLossPercent = 0,
                rxLossPercent = 0
            )
        )
        val buttons = listOf(noisyFreeze)

        // Outside bounds: 49 B & 601 B always PASS
        val p49 = buildUdp(srcPort = 12345, dstPort = 50000, payloadLength = 49)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(p49.info.totalLength, p49.info.protocol, false, buttons, 0L, false, p49.info, p49.raw).reasonCode)

        val p601 = buildUdp(srcPort = 12345, dstPort = 50000, payloadLength = 601)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(p601.info.totalLength, p601.info.protocol, false, buttons, 0L, false, p601.info, p601.raw).reasonCode)

        // Exact inclusive bounds 50..600 on arbitrary non-53 port (e.g. 12345) always HOLD with 0 delay
        val p50 = buildUdp(srcPort = 12345, dstPort = 50000, payloadLength = 50)
        repeat(30) {
            val d50 = engine.evaluateButtons(p50.info.totalLength, p50.info.protocol, false, buttons, 0L, false, p50.info, p50.raw)
            assertEquals(PacketAction.DESYNC, d50.action)
            assertTrue(d50.holdUntilRuleDisabled)
            assertEquals(0, d50.delayMs)
            assertEquals(ShapingReason.HOLD_FIFO, d50.reasonCode)
        }

        val p600 = buildUdp(srcPort = 27015, dstPort = 50000, payloadLength = 600)
        val d600 = engine.evaluateButtons(p600.info.totalLength, p600.info.protocol, false, buttons, 0L, false, p600.info, p600.raw)
        assertEquals(PacketAction.DESYNC, d600.action)
        assertTrue(d600.holdUntilRuleDisabled)
        assertEquals(0, d600.delayMs)

        // DNS 53 is always bypassed so name resolution never stalls
        val dnsPkt = buildUdp(srcPort = 53, dstPort = 50000, payloadLength = 120)
        val dDns = engine.evaluateButtons(dnsPkt.info.totalLength, dnsPkt.info.protocol, false, buttons, 0L, false, dnsPkt.info, dnsPkt.raw)
        assertEquals(PacketAction.PASS, dDns.action)
        assertEquals(ShapingReason.COMMON_PORT_BYPASS, dDns.reasonCode)
    }

    @Test
    fun teleV3_defaultIsTxAllPortsWithHeuristicDisabled() {
        val engine = PacketShaperEngine()
        val tele = teleButton()
        assertEquals(DirectionFilter.UPLINK_TX, tele.config.directionFilter)
        assertFalse(tele.config.portRangeEnabled)
        assertFalse(tele.config.secondaryPortRangeEnabled)
        assertFalse(tele.config.heuristicEnabled)

        val buttons = listOf(tele)

        // RX ignored under default UPLINK_TX
        val rxPkt = buildUdp(srcPort = 10010, dstPort = 50000, payloadLength = 120, byteAtOffset4 = 5)
        assertEquals(ShapingReason.DIRECTION_MISS, engine.evaluateButtons(rxPkt.info.totalLength, rxPkt.info.protocol, false, buttons, 0L, false, rxPkt.info, rxPkt.raw).reasonCode)

        // TX on arbitrary port with low byte[+4] is still ENQUEUED because heuristicEnabled = false
        val txArbitrary = buildUdp(srcPort = 50000, dstPort = 27015, payloadLength = 120, byteAtOffset4 = 3)
        val dTx = engine.evaluateButtons(txArbitrary.info.totalLength, txArbitrary.info.protocol, true, buttons, 0L, false, txArbitrary.info, txArbitrary.raw)
        assertTrue(dTx.holdUntilRuleDisabled)
        assertTrue(dTx.isReplayPacket)
        assertEquals(ShapingReason.ENQUEUED, dTx.reasonCode)

        // Bounds enforced: 49 B & 601 B pass
        val tx49 = buildUdp(srcPort = 50000, dstPort = 27015, payloadLength = 49)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(tx49.info.totalLength, tx49.info.protocol, true, buttons, 0L, false, tx49.info, tx49.raw).reasonCode)
        val tx601 = buildUdp(srcPort = 50000, dstPort = 27015, payloadLength = 601)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(tx601.info.totalLength, tx601.info.protocol, true, buttons, 0L, false, tx601.info, tx601.raw).reasonCode)
    }

    @Test
    fun ghostV3_regressionRemainsUnchanged() {
        val engine = PacketShaperEngine()
        val ghost = ghostButton()
        assertEquals(55, ghost.config.minPacketBytes)
        assertEquals(205, ghost.config.maxPacketBytes)
        assertTrue(ghost.config.bypassCommonPorts)
        assertEquals(45, ghost.config.bypassMinPayloadBytes)
        assertFalse(ghost.config.shortCircuit)

        val buttons = listOf(ghost)

        val p54 = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 54)
        assertEquals(PacketAction.PASS, engine.evaluateButtons(p54.info.totalLength, p54.info.protocol, true, buttons, 0L, true, p54.info, p54.raw).action)

        val p55 = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 55)
        val d55 = engine.evaluateButtons(p55.info.totalLength, p55.info.protocol, true, buttons, 0L, true, p55.info, p55.raw)
        assertTrue(d55.drop)
        assertEquals(ShapingReason.GHOST_DROP, d55.reasonCode)

        val p205 = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 205)
        assertTrue(engine.evaluateButtons(p205.info.totalLength, p205.info.protocol, true, buttons, 0L, true, p205.info, p205.raw).drop)

        val p206 = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 206)
        assertEquals(PacketAction.PASS, engine.evaluateButtons(p206.info.totalLength, p206.info.protocol, true, buttons, 0L, true, p206.info, p206.raw).action)

        val bypassPort = buildUdp(srcPort = 50000, dstPort = 8000, payloadLength = 100)
        val dBypassPort = engine.evaluateButtons(bypassPort.info.totalLength, bypassPort.info.protocol, true, buttons, 0L, true, bypassPort.info, bypassPort.raw)
        assertEquals(PacketAction.PASS, dBypassPort.action)
        assertEquals(ShapingReason.COMMON_PORT_BYPASS, dBypassPort.reasonCode)

        val bypassSmall = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 45)
        val dBypassSmall = engine.evaluateButtons(bypassSmall.info.totalLength, bypassSmall.info.protocol, true, buttons, 0L, true, bypassSmall.info, bypassSmall.raw)
        assertEquals(PacketAction.PASS, dBypassSmall.action)
        assertEquals(ShapingReason.SMALL_PAYLOAD_BYPASS, dBypassSmall.reasonCode)
    }

    @Test
    fun b1_ghostDropOverridesTeleHoldWhenStackedAndIsolated() {
        val engine = PacketShaperEngine()
        val pkt = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 100, byteAtOffset4 = 20)
        val tele = teleButton(heuristicEnabled = true, portRangeEnabled = true, secondaryPortRangeEnabled = true)

        val alone = engine.evaluateButtons(pkt.info.totalLength, pkt.info.protocol, true, listOf(ghostButton()), 0L, true, pkt.info, pkt.raw)
        val stacked = engine.evaluateButtons(pkt.info.totalLength, pkt.info.protocol, true, listOf(ghostButton(), tele), 0L, true, pkt.info, pkt.raw)
        val isolated = engine.evaluateButtons(pkt.info.totalLength, pkt.info.protocol, true, listOf(ghostButton(), tele), 0L, false, pkt.info, pkt.raw)

        assertTrue(alone.drop)
        assertTrue(stacked.drop)
        assertFalse(stacked.holdUntilRuleDisabled)
        assertFalse(stacked.isReplayPacket)
        assertEquals(PacketAction.DROP, stacked.action)
        assertEquals(ShapingReason.GHOST_DROP, stacked.reasonCode)

        assertTrue(isolated.drop)
        assertEquals(ShapingReason.GHOST_DROP, isolated.reasonCode)
    }

    @Test
    fun b2_replaySuppressesOnlyOriginatingTeleRuleNotGhost() {
        val engine = PacketShaperEngine()
        val ghost = ghostButton()
        val teleM1 = teleButton(
            teleMode = 1,
            heuristicEnabled = true,
            portRangeEnabled = true,
            secondaryPortRangeEnabled = true
        )

        val teleOnlyPkt = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 250, byteAtOffset4 = 10)
        val suppressedTele = engine.evaluateButtons(
            packetSizeBytes = teleOnlyPkt.info.totalLength,
            protocol = teleOnlyPkt.info.protocol,
            isOutgoing = true,
            buttons = listOf(ghost, teleM1),
            manualBurstUntilMs = 0L,
            stackEffects = true,
            packetInfo = teleOnlyPkt.info,
            rawData = teleOnlyPkt.raw,
            suppressHold = true,
            suppressDrop = false,
            suppressDropRuleIds = setOf(teleM1.id)
        )
        assertFalse(suppressedTele.drop)
        assertEquals(PacketAction.PASS, suppressedTele.action)

        val ghostMatchPkt = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 100, byteAtOffset4 = 10)
        val decision = engine.evaluateButtons(
            packetSizeBytes = ghostMatchPkt.info.totalLength,
            protocol = ghostMatchPkt.info.protocol,
            isOutgoing = true,
            buttons = listOf(ghost, teleM1),
            manualBurstUntilMs = 0L,
            stackEffects = true,
            packetInfo = ghostMatchPkt.info,
            rawData = ghostMatchPkt.raw,
            suppressHold = true,
            suppressDrop = false,
            suppressDropRuleIds = setOf(teleM1.id)
        )
        assertTrue(decision.drop)
        assertEquals(ShapingReason.GHOST_DROP, decision.reasonCode)
    }

    @Test
    fun b3_teleHeuristicModeEnforces50to600AndPortRangeOnBothRxAndTx() {
        val engine = PacketShaperEngine()
        val buttons = listOf(
            teleButton(
                teleMode = 0,
                direction = DirectionFilter.BOTH,
                heuristicEnabled = true,
                portRangeEnabled = true,
                secondaryPortRangeEnabled = true
            )
        )

        val rx49 = buildUdp(srcPort = 10010, dstPort = 50000, payloadLength = 49, byteAtOffset4 = 5)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(rx49.info.totalLength, rx49.info.protocol, false, buttons, 0L, true, rx49.info, rx49.raw).reasonCode)

        val rx601 = buildUdp(srcPort = 10010, dstPort = 50000, payloadLength = 601, byteAtOffset4 = 5)
        assertEquals(ShapingReason.SIZE_MISS, engine.evaluateButtons(rx601.info.totalLength, rx601.info.protocol, false, buttons, 0L, true, rx601.info, rx601.raw).reasonCode)

        val rxWrongPort = buildUdp(srcPort = 12345, dstPort = 50000, payloadLength = 100, byteAtOffset4 = 5)
        assertEquals(ShapingReason.PORT_MISS, engine.evaluateButtons(rxWrongPort.info.totalLength, rxWrongPort.info.protocol, false, buttons, 0L, true, rxWrongPort.info, rxWrongPort.raw).reasonCode)

        val rx50Match = buildUdp(srcPort = 10002, dstPort = 50000, payloadLength = 50, byteAtOffset4 = 5)
        val dRx50 = engine.evaluateButtons(rx50Match.info.totalLength, rx50Match.info.protocol, false, buttons, 0L, true, rx50Match.info, rx50Match.raw)
        assertTrue(dRx50.drop)
        assertEquals(ShapingReason.TELE_RX_HEURISTIC, dRx50.reasonCode)

        val rx600Match = buildUdp(srcPort = 20010, dstPort = 50000, payloadLength = 600, byteAtOffset4 = 15)
        assertTrue(engine.evaluateButtons(rx600Match.info.totalLength, rx600Match.info.protocol, false, buttons, 0L, true, rx600Match.info, rx600Match.raw).drop)

        val tx50 = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 50, byteAtOffset4 = 20)
        val dTx50 = engine.evaluateButtons(tx50.info.totalLength, tx50.info.protocol, true, buttons, 0L, true, tx50.info, tx50.raw)
        assertTrue(dTx50.holdUntilRuleDisabled)
        assertTrue(dTx50.isReplayPacket)
        assertEquals(ShapingReason.ENQUEUED, dTx50.reasonCode)

        val txHeuristicMiss = buildUdp(srcPort = 50000, dstPort = 10010, payloadLength = 100, byteAtOffset4 = 15)
        val dMiss = engine.evaluateButtons(txHeuristicMiss.info.totalLength, txHeuristicMiss.info.protocol, true, buttons, 0L, true, txHeuristicMiss.info, txHeuristicMiss.raw)
        assertEquals(PacketAction.PASS, dMiss.action)
        assertEquals(ShapingReason.HEURISTIC_MISS, dMiss.reasonCode)
    }

    @Test
    fun b4_separateTxAndRxBypassPorts() {
        val engine = PacketShaperEngine()
        val teleBase = teleButton(direction = DirectionFilter.BOTH, heuristicEnabled = true)
        val teleWithRxBypass = teleBase.copy(
            config = teleBase.config.copy(
                portRangeEnabled = false,
                secondaryPortRangeEnabled = false,
                bypassCommonPorts = false,
                bypassRxCommonPorts = true
            )
        )
        val rxOn8000 = buildUdp(srcPort = 8000, dstPort = 50000, payloadLength = 100, byteAtOffset4 = 5)
        val dBypass = engine.evaluateButtons(rxOn8000.info.totalLength, rxOn8000.info.protocol, false, listOf(teleWithRxBypass), 0L, true, rxOn8000.info, rxOn8000.raw)
        assertEquals(PacketAction.PASS, dBypass.action)
        assertEquals(ShapingReason.COMMON_PORT_BYPASS, dBypass.reasonCode)

        val teleWithoutRxBypass = teleWithRxBypass.copy(config = teleWithRxBypass.config.copy(bypassRxCommonPorts = false))
        val dDrop = engine.evaluateButtons(rxOn8000.info.totalLength, rxOn8000.info.protocol, false, listOf(teleWithoutRxBypass), 0L, true, rxOn8000.info, rxOn8000.raw)
        assertTrue(dDrop.drop)
        assertEquals(ShapingReason.TELE_RX_HEURISTIC, dDrop.reasonCode)
    }

    @Test
    fun anti999_protectsControlPlaneKeepaliveRttCapAndRecovery() {
        val engine = PacketShaperEngine()
        val freeze = freezeButton()
        val tele = teleButton()

        // 1. DNS (53), NTP (123), DoT (853) spared
        for (port in listOf(53, 123, 853)) {
            val ctl = buildUdp(srcPort = 50000, dstPort = port, payloadLength = 120)
            val d = engine.evaluateButtons(
                ctl.info.totalLength, ctl.info.protocol, true, listOf(tele), 0L, false, ctl.info, ctl.raw,
                nowMs = 1000L, anti999Enabled = true
            )
            assertEquals(PacketAction.PASS, d.action)
            assertTrue(d.keepaliveProtected)
            assertEquals(ShapingReason.ANTI_999_SHIELD, d.reasonCode)
        }

        // 2. TCP SYN / FIN / RST spared
        for (flag in listOf(Ipv4PacketInfo.TCP_SYN, Ipv4PacketInfo.TCP_FIN, Ipv4PacketInfo.TCP_RST)) {
            val tcpInfo = buildTcpInfo(srcPort = 50000, dstPort = 443, payloadLength = 0, tcpFlags = flag)
            val d = engine.evaluateButtons(
                tcpInfo.totalLength, tcpInfo.protocol, true, listOf(tele), 0L, false, tcpInfo, null,
                nowMs = 1000L, anti999Enabled = true
            )
            assertEquals(PacketAction.PASS, d.action)
            assertTrue(d.keepaliveProtected)
            assertEquals(ShapingReason.ANTI_999_SHIELD, d.reasonCode)
        }

        // 3. Keepalive trickle lets small 50–64 B packets pass once per interval while holding subsequent ones
        val smallPkt = buildUdp(srcPort = 27015, dstPort = 50000, payloadLength = 60)
        val first = engine.evaluateButtons(
            smallPkt.info.totalLength, smallPkt.info.protocol, false, listOf(freeze), 0L, false, smallPkt.info, smallPkt.raw,
            nowMs = 5000L, anti999Enabled = true, anti999KeepaliveIntervalMs = 1200
        )
        assertEquals(PacketAction.PASS, first.action)
        assertTrue(first.keepaliveProtected)
        assertEquals(ShapingReason.ANTI_999_SHIELD, first.reasonCode)

        val secondSoon = engine.evaluateButtons(
            smallPkt.info.totalLength, smallPkt.info.protocol, false, listOf(freeze), 0L, false, smallPkt.info, smallPkt.raw,
            nowMs = 5500L, anti999Enabled = true, anti999KeepaliveIntervalMs = 1200
        )
        assertTrue(secondSoon.holdUntilRuleDisabled)

        val thirdAfterInterval = engine.evaluateButtons(
            smallPkt.info.totalLength, smallPkt.info.protocol, false, listOf(freeze), 0L, false, smallPkt.info, smallPkt.raw,
            nowMs = 6300L, anti999Enabled = true, anti999KeepaliveIntervalMs = 1200
        )
        assertTrue(thirdAfterInterval.keepaliveProtected)

        // 4. RTT cap clips delayMs to anti999MaxDelayMs
        val highDelayTele = tele.copy(config = tele.config.copy(baseDelayMs = 2500))
        val bigPkt = buildUdp(srcPort = 50000, dstPort = 27015, payloadLength = 200)
        val capped = engine.evaluateButtons(
            bigPkt.info.totalLength, bigPkt.info.protocol, true, listOf(highDelayTele), 0L, false, bigPkt.info, bigPkt.raw,
            nowMs = 7000L, anti999Enabled = true, anti999MaxDelayMs = 800
        )
        assertEquals(800, capped.delayMs)

        // 5. Recovery window suppresses TAIL_DROP right after rule release
        val dropTele = tele.copy(
            config = tele.config.copy(
                continuousHold = false,
                burstHoldMs = 1000,
                burstCooldownMs = 0,
                teleMode = 1,
                heuristicEnabled = false,
                txPpsCap = 1,
                throttlePolicy = ThrottlePolicy.TAIL_DROP
            )
        )
        engine.markRuleReleased(dropTele.id, recoveryMs = 500, nowMs = 8000L)
        repeat(4) { i ->
            val rec = engine.evaluateButtons(
                bigPkt.info.totalLength, bigPkt.info.protocol, true, listOf(dropTele), 0L, false, bigPkt.info, bigPkt.raw,
                nowMs = 8050L + i * 20L, anti999Enabled = true
            )
            assertFalse("Expected recovery window to suppress drops", rec.drop)
        }
    }

    @Test
    fun bandwidthAndPpsCaps_applyTailDropAndQueueDelay() {
        val engine = PacketShaperEngine()
        val ppsBtn = DesyncButtonItem(
            id = "btn_pps_test",
            name = "PPS Cap",
            enabled = true,
            config = DefaultDesyncButtons.teleV3Config().copy(
                mode = DesyncMode.LAG_SWITCH,
                continuousHold = false,
                burstHoldMs = 0,
                directionFilter = DirectionFilter.UPLINK_TX,
                protocolFilter = ProtocolFilter.UDP,
                txPpsCap = 10,
                throttlePolicy = ThrottlePolicy.TAIL_DROP,
                bitrateCapBps = 8_000L,
                burstSizeKb = 1,
                minPacketBytes = 0,
                maxPacketBytes = 65535
            )
        )
        val pkt = buildUdp(srcPort = 50000, dstPort = 27015, payloadLength = 400)
        // Drain initial 1 KB burst rapidly and confirm TAIL_DROP triggers
        var sawDrop = false
        for (i in 0..5) {
            val d = engine.evaluateButtons(
                pkt.info.totalLength, pkt.info.protocol, true, listOf(ppsBtn), 0L, false, pkt.info, pkt.raw,
                nowMs = 10_000L + i
            )
            if (d.drop && d.reasonCode == ShapingReason.LOSS_DROP) {
                sawDrop = true
                break
            }
        }
        assertTrue("Expected TAIL_DROP once burst budget is exhausted", sawDrop)

        // With QUEUE_DELAY policy, exceeding burst delays rather than drops
        val queueBtn = ppsBtn.copy(
            id = "btn_queue_test",
            config = ppsBtn.config.copy(throttlePolicy = ThrottlePolicy.QUEUE_DELAY)
        )
        var sawThrottleDelay = false
        for (i in 0..5) {
            val d = engine.evaluateButtons(
                pkt.info.totalLength, pkt.info.protocol, true, listOf(queueBtn), 0L, false, pkt.info, pkt.raw,
                nowMs = 12_000L + i
            )
            assertFalse("QUEUE_DELAY must not drop packets", d.drop)
            if (d.action == PacketAction.THROTTLE && d.delayMs > 0) {
                sawThrottleDelay = true
            }
        }
        assertTrue("Expected THROTTLE delay once token bucket runs negative", sawThrottleDelay)
    }

    @Test
    fun ruleOverlaps_separatesRxAndTxWhileDetectingSharedTxRanges() {
        val freeze = freezeButton()
        val ghost = ghostButton()
        val tele = teleButton()

        // Freeze (RX) + Ghost (TX) never overlap
        assertTrue(findRuleOverlaps(listOf(freeze, ghost)).isEmpty())

        // Ghost (TX 55–205 B) + Tele (TX 50–600 B, all ports) overlap
        val overlaps = findRuleOverlaps(listOf(freeze, ghost, tele))
        assertTrue(overlaps[ghost.id]?.contains(tele.name) == true)
        assertTrue(overlaps[tele.id]?.contains(ghost.name) == true)
        assertFalse(overlaps.containsKey(freeze.id))
    }

    @Test
    fun d3_buttonOnWithConfigDisabledReportsConfigDisabledReason() {
        val engine = PacketShaperEngine()
        val disabledInner = freezeButton().let { it.copy(config = it.config.copy(enabled = false)) }
        val pkt = buildUdp(srcPort = 8000, dstPort = 50000, payloadLength = 120)
        val decision = engine.evaluateButtons(pkt.info.totalLength, pkt.info.protocol, false, listOf(disabledInner), 0L, true, pkt.info, pkt.raw)
        assertEquals(PacketAction.PASS, decision.action)
        assertEquals(ShapingReason.CONFIG_DISABLED, decision.reasonCode)
    }
}

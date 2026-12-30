package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.PowerOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.PacketAction
import com.example.model.PacketLogEntry
import com.example.ui.MainUiState
import com.example.ui.components.LatencyOscilloscope
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytesShort
import com.example.ui.theme.MonoLogStyle
import com.example.ui.theme.PulseAmber
import com.example.ui.theme.ShizukuViolet
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class PanelTab { NONE, GRAPH, LOGS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    uiState: MainUiState,
    onToggleVpn: () -> Unit,
    onTriggerBurst: () -> Unit,
    onCancelBurst: () -> Unit,
    onForceFlushQueue: () -> Unit,
    onSelectBurstDuration: (Int) -> Unit,
    onApplyQuickLag: (delayMs: Int, lossPercent: Int, duplicatePercent: Int) -> Unit,
    onApplyUdpRx50to250: () -> Unit,
    onMeasurePing: () -> Unit,
    onToggleButton: (String) -> Unit,
    onDisableAllButtons: () -> Unit,
    onToggleStackEffects: () -> Unit,
    onToggleAnti999: () -> Unit,
    onClearCache: () -> Unit,
    onOpenButtonsTab: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val telemetry = uiState.telemetry
    val buttons = uiState.buttons

    var activePanel by remember { mutableStateOf(PanelTab.NONE) }
    var logFilter by remember { mutableStateOf<PacketAction?>(null) }
    var udpRx50to250Only by remember { mutableStateOf(false) }

    val burstSteps = remember { listOf(500, 1200, 2500, 5000) }
    val udpRxPresetActive = buttons.any { it.id == "btn_udp_rx_50_250" && it.enabled }
    val filteredLogs = remember(telemetry.recentLogs, logFilter, udpRx50to250Only) {
        telemetry.recentLogs
            .asSequence()
            .filter { !udpRx50to250Only || (it.protocol == "UDP" && !it.isOutgoing && it.payloadBytes in 50..250) }
            .filter { logFilter == null || it.action == logFilter }
            .take(25)
            .toList()
    }
    val activeButtons = remember(buttons) { buttons.filter { it.enabled } }
    val activeCount = activeButtons.size

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Ultra-compact VPN & Telemetry Bar
            item {
                val vpnColor by animateColorAsState(
                    targetValue = when {
                        telemetry.isBurstActive -> PulseAmber
                        telemetry.isRunning -> SignalCyan
                        else -> MaterialTheme.colorScheme.outline
                    },
                    label = "vpn_accent"
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        width = if (telemetry.isRunning) 1.3.dp else 1.dp,
                        color = if (telemetry.isRunning) vpnColor.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(vpnColor.copy(alpha = if (telemetry.isRunning) 0.22f else 0.12f))
                                    .clickable(enabled = !telemetry.isTransitioning, onClick = onToggleVpn)
                                    .testTag("vpn_power_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PowerSettingsNew,
                                    contentDescription = stringResource(R.string.cd_vpn_toggle),
                                    tint = if (telemetry.isRunning) vpnColor else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(24.dp)
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                val activeNames = buttons.filter { it.enabled }.map { it.name }
                                val stackSummary = when {
                                    activeNames.isEmpty() -> "$activeCount nút"
                                    uiState.config.stackEffects && activeNames.size > 1 ->
                                        "Cộng dồn (${activeNames.size}): ${activeNames.joinToString("+")}"
                                    else -> activeNames.first()
                                }
                                Text(
                                    text = when {
                                        telemetry.isTransitioning -> "Đang chuyển đổi VPN..."
                                        telemetry.isRunning -> {
                                            val ovf = if (telemetry.queueOverflowDropped > 0L) " • Tràn ${telemetry.queueOverflowDropped}" else ""
                                            "ON (IPv4) • $stackSummary • ${telemetry.queuedPackets} giữ$ovf • ${telemetry.currentLatencyMs}ms"
                                        }
                                        telemetry.lastError.isNotEmpty() -> telemetry.lastError
                                        else -> "Tắt • IPv4 • $stackSummary"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        telemetry.isRunning -> vpnColor
                                        telemetry.lastError.isNotEmpty() -> SignalCoral
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            StatusPill(
                                label = when {
                                    uiState.isPinging -> "…"
                                    uiState.measuredPingMs != null -> "${uiState.measuredPingMs}ms"
                                    else -> "Ping"
                                },
                                color = when {
                                    uiState.measuredPingMs == null -> SignalCyan
                                    uiState.measuredPingMs >= 250 -> SignalCoral
                                    uiState.measuredPingMs >= 100 -> PulseAmber
                                    else -> SignalEmerald
                                },
                                onClick = onMeasurePing,
                                modifier = Modifier.testTag("measure_ping_pill")
                            )

                            val antiOn = uiState.config.anti999Enabled
                            StatusPill(
                                label = if (antiOn) "999+ ON" else "999+ OFF",
                                color = if (antiOn) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = onToggleAnti999,
                                modifier = Modifier.testTag("dashboard_anti999_pill")
                            )
                        }

                        // Compact stats + live PPS + Burst trigger (tap duration chip to cycle)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "↑${formatBytesShort(telemetry.currentTxBps)} (${telemetry.currentTxPps}p)",
                                style = MonoLogStyle,
                                color = SignalEmerald,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "↓${formatBytesShort(telemetry.currentRxBps)} (${telemetry.currentRxPps}p)",
                                style = MonoLogStyle,
                                color = SignalCyan,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "✕${telemetry.droppedPackets}",
                                style = MonoLogStyle,
                                color = SignalCoral,
                                maxLines = 1,
                                modifier = Modifier.weight(0.5f)
                            )

                            if (telemetry.isRunning && telemetry.queuedPackets > 0) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = SignalCyan.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, SignalCyan.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onForceFlushQueue)
                                        .testTag("flush_queue_button")
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "Xả ${telemetry.queuedPackets}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = SignalCyan,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 9.dp)
                                        )
                                    }
                                }
                            }

                            val durationLabel = if (uiState.config.manualBurstMs % 1000 == 0) {
                                "${uiState.config.manualBurstMs / 1000}s"
                            } else {
                                "${uiState.config.manualBurstMs}ms"
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val idx = burstSteps.indexOf(uiState.config.manualBurstMs)
                                        onSelectBurstDuration(burstSteps[(idx + 1) % burstSteps.size])
                                    }
                                    .testTag("cycle_burst_duration")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = durationLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PulseAmber,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                                    )
                                }
                            }

                            if (telemetry.isBurstActive) {
                                Button(
                                    onClick = onCancelBurst,
                                    colors = ButtonDefaults.buttonColors(containerColor = SignalCoral, contentColor = Color.White),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("cancel_burst_button")
                                ) {
                                    Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Dừng", style = MaterialTheme.typography.labelLarge)
                                }
                            } else {
                                Button(
                                    onClick = onTriggerBurst,
                                    enabled = telemetry.isRunning,
                                    colors = ButtonDefaults.buttonColors(containerColor = PulseAmber, contentColor = Color(0xFF281900)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("trigger_burst_button")
                                ) {
                                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Lag", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

            // 2. Single Compact Strip: Stack + Clear Cache + Quick Fake-Lag Presets
            item {
                val stackOn = uiState.config.stackEffects
                val quickItems = listOf(
                    QuickLagChip("150ms", 150, 0, 0),
                    QuickLagChip("300ms", 300, 0, 0),
                    QuickLagChip("600ms", 600, 0, 0),
                    QuickLagChip("1s", 1000, 0, 0),
                    QuickLagChip("Loss 20%", 200, 20, 0),
                    QuickLagChip("Fake 40%", 80, 0, 40)
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item(key = "stack_chip") {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (stackOn) SignalCyan.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, if (stackOn) SignalCyan.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onToggleStackEffects)
                                .testTag("toggle_stack_effects")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Layers,
                                    contentDescription = "Cộng dồn hiệu ứng",
                                    tint = if (stackOn) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (stackOn) "Cộng dồn" else "Độc lập",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (stackOn) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    item(key = "clear_cache_chip") {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, PulseAmber.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onClearCache)
                                .testTag("clear_cache_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CleaningServices,
                                    contentDescription = "Xoá bộ nhớ đệm",
                                    tint = PulseAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Xoá đệm",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = PulseAmber
                                )
                            }
                        }
                    }
                    item(key = "udp_rx_50_250_chip") {
                        val badgeLabel = if (telemetry.capturedUdpRx50to250Count > 0L) {
                            "UDP↓ 50-250B (${telemetry.capturedUdpRx50to250Count})"
                        } else {
                            "UDP↓ 50-250B"
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (udpRxPresetActive) ShizukuViolet.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (udpRxPresetActive) ShizukuViolet else ShizukuViolet.copy(alpha = 0.55f)
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onApplyUdpRx50to250)
                                .testTag("preset_udp_rx_50_250")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (udpRxPresetActive) ShizukuViolet else ShizukuViolet.copy(alpha = 0.5f))
                                )
                                Text(
                                    text = badgeLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (udpRxPresetActive) ShizukuViolet else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    item(key = "divider_dot") {
                        Box(
                            modifier = Modifier
                                .size(3.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.outline)
                        )
                    }
                    items(quickItems, key = { it.label }) { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onApplyQuickLag(item.delayMs, item.loss, item.dup) }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Compact Buttons Summary Card (full controls live in dedicated "Nút" tab)
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (activeCount > 0) SignalCyan.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = if (activeCount > 0) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Nút & Cấu hình",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (activeCount > 0) {
                                        "$activeCount/${buttons.size} nút đang bật"
                                    } else {
                                        "${buttons.size} nút • Đang tắt hết"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (activeCount > 0) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (activeCount > 0) {
                                IconButton(
                                    onClick = onDisableAllButtons,
                                    modifier = Modifier.testTag("dashboard_disable_all_buttons")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerOff,
                                        contentDescription = "Tắt tất cả nút",
                                        tint = SignalCoral,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SignalCyan.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, SignalCyan.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onOpenButtonsTab)
                                    .testTag("open_buttons_tab_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Mở tab Nút",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SignalCyan
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                        contentDescription = null,
                                        tint = SignalCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        if (activeButtons.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                activeButtons.forEach { btn ->
                                    val accent = Color(btn.accent.hex)
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = accent.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onToggleButton(btn.id) }
                                            .testTag("active_chip_${btn.id}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(accent)
                                            )
                                            Text(
                                                text = "${btn.name} • Tắt",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = accent,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 5. Combined Compact Drawer Bar (Graph | Log)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DrawerToggleChip(
                        label = "Đồ thị",
                        icon = Icons.Rounded.ShowChart,
                        selected = activePanel == PanelTab.GRAPH,
                        onClick = {
                            activePanel = if (activePanel == PanelTab.GRAPH) PanelTab.NONE else PanelTab.GRAPH
                        },
                        modifier = Modifier.weight(1f)
                    )
                    DrawerToggleChip(
                        label = "Nhật ký (${telemetry.recentLogs.size})",
                        icon = Icons.Rounded.List,
                        selected = activePanel == PanelTab.LOGS,
                        onClick = {
                            activePanel = if (activePanel == PanelTab.LOGS) PanelTab.NONE else PanelTab.LOGS
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                AnimatedVisibility(visible = activePanel != PanelTab.NONE) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        when (activePanel) {
                            PanelTab.GRAPH -> {
                                LatencyOscilloscope(
                                    samples = telemetry.samples,
                                    isRunning = telemetry.isRunning,
                                    maxScaleMs = 2000,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                            PanelTab.LOGS -> {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        LazyRow(
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            item {
                                                FilterChip(
                                                    selected = logFilter == null && !udpRx50to250Only,
                                                    onClick = {
                                                        logFilter = null
                                                        udpRx50to250Only = false
                                                    },
                                                    label = { Text("Tất cả") }
                                                )
                                            }
                                            item {
                                                FilterChip(
                                                    selected = udpRx50to250Only,
                                                    onClick = { udpRx50to250Only = !udpRx50to250Only },
                                                    label = { Text("UDP↓ 50-250B (${telemetry.capturedUdpRx50to250Count})") },
                                                    modifier = Modifier.testTag("filter_udp_rx_50_250")
                                                )
                                            }
                                            items(listOf(PacketAction.DESYNC, PacketAction.DELAY, PacketAction.DROP)) { act ->
                                                FilterChip(
                                                    selected = logFilter == act,
                                                    onClick = { logFilter = if (logFilter == act) null else act },
                                                    label = { Text(act.label) }
                                                )
                                            }
                                        }
                                        if (telemetry.recentLogs.isNotEmpty()) {
                                            IconButton(onClick = onClearLogs) {
                                                Icon(
                                                    Icons.Rounded.DeleteSweep,
                                                    contentDescription = stringResource(R.string.cd_clear_logs),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text("Khớp: ${telemetry.packetsMatched}", style = MonoLogStyle, color = PulseAmber)
                                        Text("Giữ: ${telemetry.packetsHeld}", style = MonoLogStyle, color = SignalCyan)
                                        Text("Pass: ${telemetry.packetsPassed}", style = MonoLogStyle, color = SignalEmerald)
                                        Text("Bypass: ${telemetry.packetsBypassed}", style = MonoLogStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (telemetry.anti999ProtectedCount > 0L) {
                                            Text("999+: ${telemetry.anti999ProtectedCount}", style = MonoLogStyle, color = SignalEmerald, fontWeight = FontWeight.Bold)
                                        }
                                        if (telemetry.queueOverflowDropped > 0L) {
                                            Text("Tràn Q: ${telemetry.queueOverflowDropped}", style = MonoLogStyle, color = SignalCoral, fontWeight = FontWeight.Bold)
                                        }
                                        if (telemetry.parseFailures > 0L) {
                                            Text("Parse lỗi: ${telemetry.parseFailures}", style = MonoLogStyle, color = SignalCoral)
                                        }
                                        Text("IPv4-only", style = MonoLogStyle, color = ShizukuViolet)
                                    }
                                    if (filteredLogs.isEmpty()) {
                                        Text(
                                            text = if (telemetry.isRunning) "Chưa có gói phù hợp..." else "Bật VPN để xem gói tin.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(4.dp)
                                        )
                                    } else {
                                        filteredLogs.forEach { CompactLogRow(it) }
                                    }
                                }
                            }
                            PanelTab.NONE -> Unit
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(6.dp)) }
        }
    }
}

private data class QuickLagChip(
    val label: String,
    val delayMs: Int,
    val loss: Int,
    val dup: Int
)

@Composable
private fun DrawerToggleChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) SignalCyan.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (selected) SignalCyan else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CompactLogRow(entry: PacketLogEntry) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val timeStr = remember(entry.timestampMs) { formatter.format(Date(entry.timestampMs)) }
    val actionColor = when (entry.action) {
        PacketAction.DROP -> SignalCoral
        PacketAction.DESYNC -> PulseAmber
        PacketAction.REORDER -> ShizukuViolet
        PacketAction.THROTTLE -> PulseAmber
        PacketAction.DELAY -> SignalCyan
        PacketAction.PASS -> SignalEmerald
    }
    val isUdpRx50to250 = !entry.isOutgoing && entry.protocol == "UDP" && entry.payloadBytes in 50..250
    val byteLabel = if (entry.payloadBytes != entry.sizeBytes) {
        "PL ${entry.payloadBytes}/IP ${entry.sizeBytes}B"
    } else {
        "${entry.sizeBytes}B"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isUdpRx50to250) ShizukuViolet.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surfaceContainerLowest
            )
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "${entry.protocol}${if (entry.isOutgoing) "↑" else "↓"}",
                style = MonoLogStyle,
                color = if (entry.isOutgoing) SignalEmerald else if (isUdpRx50to250) ShizukuViolet else SignalCyan,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = entry.endpoint,
                style = MonoLogStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = byteLabel,
                style = MonoLogStyle,
                color = if (isUdpRx50to250) ShizukuViolet else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (isUdpRx50to250) FontWeight.Bold else FontWeight.Normal
            )
            if (entry.delayAppliedMs > 0) {
                Text(text = "+${entry.delayAppliedMs}ms", style = MonoLogStyle, color = PulseAmber)
            }
            Text(text = entry.action.label, style = MonoLogStyle, color = actionColor, fontWeight = FontWeight.Bold)
            Text(text = timeStr, style = MonoLogStyle, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
        }
        if (entry.ruleName.isNotEmpty() || entry.reasonCode.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (entry.ruleName.isNotEmpty()) {
                    Text(
                        text = entry.ruleName,
                        style = MonoLogStyle,
                        color = ShizukuViolet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (entry.reasonCode.isNotEmpty()) {
                    Text(
                        text = entry.reasonCode,
                        style = MonoLogStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

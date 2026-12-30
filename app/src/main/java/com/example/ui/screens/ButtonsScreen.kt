package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PowerOff
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.ProtocolFilter
import com.example.model.findRuleOverlaps
import com.example.model.formatBitrateShort
import com.example.ui.MainUiState
import com.example.ui.components.ButtonEditorSheet
import com.example.ui.theme.PulseAmber
import com.example.ui.theme.ShizukuViolet
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.vpn.VpnRuntimeHub

@Composable
fun ButtonsScreen(
    uiState: MainUiState,
    newButtonFactory: () -> DesyncButtonItem,
    onToggleButton: (String) -> Unit,
    onToggleButtonFloating: (String) -> Unit,
    onToggleAllFloating: () -> Unit,
    onDisableAllButtons: () -> Unit,
    onToggleStackEffects: () -> Unit,
    onApplyUdpRx50to250: () -> Unit,
    onForceFlushQueue: () -> Unit,
    onSaveButton: (DesyncButtonItem) -> Unit,
    onDuplicateButton: (String) -> Unit,
    onDeleteButton: (String) -> Unit,
    onResetDefaultButtons: () -> Unit,
    modifier: Modifier = Modifier
) {
    val buttons = uiState.buttons
    val telemetry = uiState.telemetry
    val activeCount = buttons.count { it.enabled }
    val floatingCount = buttons.count { it.showFloating }
    val stackOn = uiState.config.stackEffects
    val udpRxPresetActive = buttons.any { it.id == "btn_udp_rx_50_250" && it.enabled }
    val overlapsMap = remember(buttons) { findRuleOverlaps(buttons) }

    var editingButton by remember { mutableStateOf<DesyncButtonItem?>(null) }
    var editingExisting by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    // Open editor automatically when long-pressing a floating overlay bubble
    val pendingEditId by VpnRuntimeHub.pendingEditButtonId.collectAsState()
    LaunchedEffect(pendingEditId, buttons) {
        val id = pendingEditId ?: return@LaunchedEffect
        val target = buttons.firstOrNull { it.id == id }
        if (target != null) {
            editingExisting = true
            editingButton = target
        }
        VpnRuntimeHub.consumeEditButton()
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header card with summary and quick management actions
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Nút & Cấu hình",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${buttons.size} nút • $activeCount bật • $floatingCount nổi",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (activeCount > 0) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            val anyFloating = floatingCount > 0
                            IconButton(
                                onClick = onToggleAllFloating,
                                modifier = Modifier.testTag("toggle_all_floating")
                            ) {
                                Icon(
                                    imageVector = if (anyFloating) Icons.Rounded.LayersClear else Icons.Rounded.Layers,
                                    contentDescription = if (anyFloating) "Ẩn hết nút nổi" else "Hiện hết nút nổi",
                                    tint = if (anyFloating) SignalCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            if (activeCount > 0) {
                                IconButton(
                                    onClick = onDisableAllButtons,
                                    modifier = Modifier.testTag("disable_all_buttons")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerOff,
                                        contentDescription = "Tắt tất cả nút",
                                        tint = SignalCoral,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showResetConfirm = true },
                                modifier = Modifier.testTag("reset_buttons_icon")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = "Khôi phục mặc định Freeze V3 / Ghost V3 / Tele V3",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SignalCyan.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, SignalCyan.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        editingExisting = false
                                        editingButton = newButtonFactory()
                                    }
                                    .testTag("add_button_action")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = SignalCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Thêm",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = SignalCyan
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Chạm thẻ để bật/tắt nhanh. Nhấn \"Chỉnh cấu hình\" hoặc giữ lâu để sửa mọi thông số.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val statusColor = if (telemetry.isRunning) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = statusColor.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
                            ) {
                                Text(
                                    text = if (telemetry.isRunning) "VPN ON" else "VPN Tắt",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Text(
                                text = "${telemetry.queuedPackets} giữ • ${telemetry.droppedPackets} drop",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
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
                                        .testTag("buttons_flush_queue_button")
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            text = "Xả ${telemetry.queuedPackets}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = SignalCyan,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Global interaction controls strip relevant to buttons
            item {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item(key = "buttons_stack_chip") {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (stackOn) SignalCyan.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (stackOn) SignalCyan.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onToggleStackEffects)
                                .testTag("buttons_toggle_stack_effects")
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

                    item(key = "buttons_udp_rx_chip") {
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
                                .testTag("buttons_preset_udp_rx_50_250")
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
                }
            }

            // Button config cards
            items(buttons, key = { it.id }) { btn ->
                ButtonConfigCard(
                    button = btn,
                    overlappingNames = overlapsMap[btn.id].orEmpty(),
                    onToggle = { onToggleButton(btn.id) },
                    onToggleFloating = { onToggleButtonFloating(btn.id) },
                    onEdit = {
                        editingExisting = true
                        editingButton = btn
                    },
                    onDuplicate = { onDuplicateButton(btn.id) },
                    onDelete = { onDeleteButton(btn.id) }
                )
            }

            if (buttons.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Chưa có nút nào",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Nhấn \"+ Thêm\" hoặc biểu tượng khôi phục để tạo Freeze / Tele / Lag Switch.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    editingButton?.let { btn ->
        ButtonEditorSheet(
            initialButton = btn,
            isExisting = editingExisting,
            onDismiss = { editingButton = null },
            onSave = onSaveButton,
            onDuplicate = if (editingExisting) { { onDuplicateButton(btn.id) } } else null,
            onDelete = if (editingExisting) { { onDeleteButton(btn.id) } } else null
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Khôi phục 3 chế độ V3 mặc định?") },
            text = {
                Text("Danh sách nút hiện tại sẽ được thay bằng 3 chế độ V3: Freeze V3, Ghost V3 và Tele V3 (giữ nguyên toàn bộ thông số để bạn tùy chỉnh).")
            },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    onResetDefaultButtons()
                }) {
                    Text("Khôi phục", color = SignalCoral, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Hủy")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ButtonConfigCard(
    button: DesyncButtonItem,
    overlappingNames: List<String>,
    onToggle: () -> Unit,
    onToggleFloating: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val accent = Color(button.accent.hex)
    val bgColor by animateColorAsState(
        targetValue = if (button.enabled) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainer,
        label = "btn_card_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (button.enabled) accent else MaterialTheme.colorScheme.outlineVariant,
        label = "btn_card_border"
    )
    val badges = remember(button.config) { buildConfigBadges(button.config) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = BorderStroke(if (button.enabled) 1.4.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onToggle,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onEdit()
                }
            )
            .testTag("button_card_${button.id}")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top title + mode + ON/OFF switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val modeIcon = when (button.config.mode) {
                    DesyncMode.FREEZE_V3, DesyncMode.FREEZE -> Icons.Rounded.AcUnit
                    DesyncMode.GHOST_V3 -> Icons.Rounded.VisibilityOff
                    DesyncMode.TELE_V3, DesyncMode.TELE -> Icons.Rounded.Bolt
                    DesyncMode.LAG_SWITCH -> Icons.Rounded.PauseCircle
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = if (button.enabled) 0.24f else 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = button.config.mode.shortTitle,
                        tint = if (button.enabled) accent else accent.copy(alpha = 0.8f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = button.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (button.enabled) accent else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = button.config.mode.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = button.enabled,
                    onCheckedChange = { onToggle() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF070C14),
                        checkedTrackColor = accent
                    ),
                    modifier = Modifier.testTag("toggle_${button.id}")
                )
            }

            // Config summary chips
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (overlappingNames.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = PulseAmber.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, PulseAmber.copy(alpha = 0.65f))
                    ) {
                        Text(
                            text = "Trùng vùng: ${overlappingNames.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = PulseAmber,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                if (button.enabled && !button.config.enabled) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = SignalCoral.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, SignalCoral.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = "Config đang TẮT",
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalCoral,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                badges.forEach { badge ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badge.tint.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, badge.tint.copy(alpha = 0.32f))
                    ) {
                        Text(
                            text = badge.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = badge.tint,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            // Bottom action row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onToggleFloating,
                    modifier = Modifier.testTag("float_${button.id}")
                ) {
                    Icon(
                        imageVector = if (button.showFloating) Icons.Rounded.Layers else Icons.Rounded.LayersClear,
                        contentDescription = if (button.showFloating) "Ẩn nút nổi ${button.name}" else "Hiện nút nổi ${button.name}",
                        tint = if (button.showFloating) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onDuplicate,
                    modifier = Modifier.testTag("duplicate_${button.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Nhân bản ${button.name}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_${button.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Xóa ${button.name}",
                        tint = SignalCoral.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onEdit)
                        .testTag("edit_${button.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Chỉnh cấu hình",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                }
            }
        }
    }
}

private data class ConfigBadge(
    val label: String,
    val tint: Color
)

private fun buildConfigBadges(cfg: DesyncConfig): List<ConfigBadge> {
    val list = mutableListOf<ConfigBadge>()
    when (cfg.mode) {
        DesyncMode.FREEZE_V3 -> list += ConfigBadge("UDP RX • 0 random", SignalCyan)
        DesyncMode.GHOST_V3 -> list += ConfigBadge("UDP TX • Drop", ShizukuViolet)
        DesyncMode.TELE_V3 -> {
            val dir = when (cfg.directionFilter) {
                DirectionFilter.UPLINK_TX -> "TX"
                DirectionFilter.DOWNLINK_RX -> "RX"
                DirectionFilter.BOTH -> "2 chiều"
            }
            list += ConfigBadge("$dir • FIFO Replay", PulseAmber)
        }
        DesyncMode.FREEZE -> list += ConfigBadge("Giữ RX • TX thông", SignalCyan)
        DesyncMode.TELE -> list += ConfigBadge("Giữ TX • RX thông", PulseAmber)
        DesyncMode.LAG_SWITCH -> {
            val action = if (cfg.lagSwitchDropMode) "Ngắt (Drop)" else "Giữ (Hold)"
            val dir = when (cfg.directionFilter) {
                DirectionFilter.BOTH -> "TX+RX"
                DirectionFilter.UPLINK_TX -> "TX"
                DirectionFilter.DOWNLINK_RX -> "RX"
            }
            list += ConfigBadge("$action $dir", PulseAmber)
        }
    }

    if (cfg.portRangeEnabled) {
        list += ConfigBadge("Cổng ${cfg.portMin}–${cfg.portMax}", SignalCyan)
    } else if (cfg.mode == DesyncMode.FREEZE_V3 || cfg.mode == DesyncMode.TELE_V3) {
        list += ConfigBadge("Mọi cổng (trừ 53)", SignalEmerald)
    }
    if (cfg.secondaryPortRangeEnabled) {
        list += ConfigBadge("Cổng ${cfg.secondaryPortMin}–${cfg.secondaryPortMax}", SignalCyan)
    }
    if (cfg.mode != DesyncMode.FREEZE_V3 && (cfg.sizeJitterLo > 0 || cfg.sizeJitterHi > 0)) {
        list += ConfigBadge("+r(${cfg.sizeJitterLo}/${cfg.sizeJitterHi})", ShizukuViolet)
    }
    if (cfg.mode != DesyncMode.FREEZE_V3 && cfg.strictSizeBounds) {
        list += ConfigBadge("Biên strict", ShizukuViolet)
    }
    if (cfg.shortCircuit && cfg.mode == DesyncMode.GHOST_V3) {
        list += ConfigBadge("Ngắt nhánh", SignalCoral)
    }
    if (cfg.bypassCommonPorts) {
        list += ConfigBadge("Bỏ qua TX 53/80/443/7k–10k", SignalEmerald)
    }
    if (cfg.bypassRxCommonPorts) {
        list += ConfigBadge("Bỏ qua RX 53/80/443/7k–10k", SignalEmerald)
    }
    if (cfg.bypassMinPayloadBytes > 0) {
        list += ConfigBadge("Bỏ qua ≤${cfg.bypassMinPayloadBytes}B", SignalEmerald)
    }
    if (cfg.heuristicEnabled) {
        list += ConfigBadge("b[+${cfg.heuristicByteOffset}]≤${cfg.heuristicThreshold}", PulseAmber)
    }
    if (cfg.replayIntervalMs > 0) {
        list += ConfigBadge("Replay ${cfg.replayIntervalMs}ms", PulseAmber)
    }

    list += if (cfg.continuousHold) {
        ConfigBadge("Giữ liên tục", SignalEmerald)
    } else {
        ConfigBadge("CK ${cfg.burstHoldMs}/${cfg.burstCooldownMs}ms", SignalEmerald)
    }

    if (cfg.protocolFilter != ProtocolFilter.ALL &&
        cfg.mode != DesyncMode.FREEZE_V3 &&
        cfg.mode != DesyncMode.GHOST_V3
    ) {
        list += ConfigBadge(cfg.protocolFilter.label, ShizukuViolet)
    }

    val sizePrefix = if (cfg.usePayloadLength) "PL " else ""
    val sizeLabel = when {
        cfg.minPacketBytes > 0 && cfg.maxPacketBytes < 65535 -> "${sizePrefix}${cfg.minPacketBytes}–${cfg.maxPacketBytes} B"
        cfg.minPacketBytes > 0 -> "${sizePrefix}≥${cfg.minPacketBytes} B"
        cfg.maxPacketBytes < 65535 -> "${sizePrefix}≤${cfg.maxPacketBytes} B"
        else -> null
    }
    if (sizeLabel != null) {
        list += ConfigBadge(sizeLabel, ShizukuViolet)
    }

    if (cfg.baseDelayMs > 0 || cfg.rxDelayMs > 0) {
        list += ConfigBadge("Trễ ${cfg.baseDelayMs}/${cfg.rxDelayMs}ms", SignalCyan)
    }

    if (cfg.jitterMs > 0) {
        list += ConfigBadge("Jitter ±${cfg.jitterMs}ms", SignalCyan)
    }

    if (cfg.packetLossPercent > 0 || cfg.rxLossPercent > 0) {
        list += ConfigBadge("Loss ${cfg.packetLossPercent}/${cfg.rxLossPercent}%", SignalCoral)
    }

    if (cfg.duplicatePercent > 0) {
        list += ConfigBadge("Lặp ${cfg.duplicatePercent}%×${cfg.duplicateCount}", PulseAmber)
    }

    if (cfg.reorderDepth >= 2) {
        list += ConfigBadge("Đảo ${cfg.reorderDepth}", ShizukuViolet)
    }

    if (cfg.bitrateCapBps > 0L) {
        list += ConfigBadge("↑${formatBitrateShort(cfg.bitrateCapBps)}", SignalEmerald)
    }

    if (cfg.rxBitrateCapBps > 0L) {
        list += ConfigBadge("↓${formatBitrateShort(cfg.rxBitrateCapBps)}", SignalCyan)
    }

    if (cfg.txPpsCap > 0 || cfg.rxPpsCap > 0) {
        list += ConfigBadge("PPS ${cfg.txPpsCap}/${cfg.rxPpsCap}", PulseAmber)
    }

    if (cfg.mode != DesyncMode.FREEZE_V3 && cfg.gilbertBurstLoss && (cfg.packetLossPercent > 0 || cfg.rxLossPercent > 0)) {
        list += ConfigBadge("Gilbert-Elliott", SignalCoral)
    }

    if (cfg.mode == DesyncMode.LAG_SWITCH && cfg.lagSwitchAutoOffMs > 0) {
        list += ConfigBadge("Tự nhả ${cfg.lagSwitchAutoOffMs}ms", PulseAmber)
    }

    return list
}

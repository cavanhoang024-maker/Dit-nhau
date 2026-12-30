package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.model.ButtonAccent
import com.example.model.DefaultDesyncButtons
import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.JitterAlgorithm
import com.example.model.ParameterLimits
import com.example.model.ProtocolFilter
import com.example.model.ThrottlePolicy
import com.example.model.formatBitrateShort
import com.example.ui.theme.PulseAmber
import com.example.ui.theme.ShizukuViolet
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ButtonEditorSheet(
    initialButton: DesyncButtonItem,
    isExisting: Boolean,
    onDismiss: () -> Unit,
    onSave: (DesyncButtonItem) -> Unit,
    onDuplicate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draft by remember(initialButton.id) { mutableStateOf(initialButton) }
    var pendingPresetMode by remember { mutableStateOf<DesyncMode?>(null) }
    val cfg = draft.config
    val accentColor = Color(draft.accent.hex)
    val limits = ParameterLimits.UNLIMITED

    pendingPresetMode?.let { targetMode ->
        AlertDialog(
            onDismissRequest = { pendingPresetMode = null },
            title = { Text("Nạp preset ${targetMode.shortTitle}?") },
            text = {
                Text("Chọn chế độ ${targetMode.shortTitle} sẽ thay toàn bộ cấu hình hiện tại (dải cổng, byte, heuristic, MODE...) bằng mặc định của chế độ này.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val nextCfg = when (targetMode) {
                            DesyncMode.FREEZE_V3 -> DefaultDesyncButtons.freezeV3Config()
                            DesyncMode.GHOST_V3 -> DefaultDesyncButtons.ghostV3Config()
                            DesyncMode.TELE_V3 -> DefaultDesyncButtons.teleV3Config()
                            else -> cfg.copy(mode = targetMode)
                        }
                        draft = draft.copy(config = nextCfg)
                        pendingPresetMode = null
                    }
                ) {
                    Text("Áp dụng preset")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPresetMode = null }) {
                    Text("Hủy")
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Sheet Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isExisting) "Chỉnh sửa: ${initialButton.name}" else "Tạo nút mới",
                    style = MaterialTheme.typography.titleLarge,
                    color = accentColor,
                    modifier = Modifier.weight(1f)
                )
                if (isExisting && onDuplicate != null) {
                    IconButton(onClick = { onDuplicate(); onDismiss() }) {
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = "Nhân bản nút",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (isExisting && onDelete != null) {
                    IconButton(
                        onClick = { onDelete(); onDismiss() },
                        modifier = Modifier.testTag("editor_delete_button")
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Xóa nút",
                            tint = SignalCoral
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Name & Color Accent
                item {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { draft = draft.copy(name = it) },
                        label = { Text("Tên nút") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_name_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Màu",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ButtonAccent.entries.forEach { colorOption ->
                            val c = Color(colorOption.hex)
                            val selected = draft.accent == colorOption
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { draft = draft.copy(accent = colorOption) },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(c.copy(alpha = if (selected) 1f else 0.45f))
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) Color.White else Color.Transparent,
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = colorOption.label,
                                            tint = Color(0xFF070C14),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Mode Selector: V3 modes prominently + Classic modes below
                item {
                    val v3Modes = listOf(DesyncMode.FREEZE_V3, DesyncMode.GHOST_V3, DesyncMode.TELE_V3)
                    val classicModes = listOf(DesyncMode.FREEZE, DesyncMode.TELE, DesyncMode.LAG_SWITCH)

                    Text("Chế độ V3 nâng cao", style = MaterialTheme.typography.titleSmall, color = SignalCyan)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        v3Modes.forEach { mode ->
                            val selected = cfg.mode == mode
                            val modeColor = when (mode) {
                                DesyncMode.FREEZE_V3 -> SignalCyan
                                DesyncMode.GHOST_V3 -> ShizukuViolet
                                DesyncMode.TELE_V3 -> PulseAmber
                                else -> SignalCyan
                            }
                            val modeIcon = when (mode) {
                                DesyncMode.FREEZE_V3 -> Icons.Rounded.AcUnit
                                DesyncMode.GHOST_V3 -> Icons.Rounded.VisibilityOff
                                DesyncMode.TELE_V3 -> Icons.Rounded.Bolt
                                else -> Icons.Rounded.Bolt
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) modeColor.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) modeColor else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (cfg.mode != mode) {
                                            pendingPresetMode = mode
                                        }
                                    }
                                    .testTag("editor_mode_${mode.name.lowercase()}")
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = modeIcon,
                                        contentDescription = mode.shortTitle,
                                        tint = if (selected) modeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = mode.shortTitle,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) modeColor else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Chế độ cổ điển", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        classicModes.forEach { mode ->
                            val selected = cfg.mode == mode
                            val modeColor = when (mode) {
                                DesyncMode.FREEZE -> SignalCyan
                                DesyncMode.TELE -> PulseAmber
                                else -> SignalCoral
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) modeColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (selected) 1.4.dp else 1.dp,
                                    color = if (selected) modeColor else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val updated = when (mode) {
                                            DesyncMode.FREEZE -> cfg.copy(
                                                mode = mode,
                                                directionFilter = DirectionFilter.DOWNLINK_RX,
                                                usePayloadLength = false,
                                                strictSizeBounds = false,
                                                portRangeEnabled = false,
                                                secondaryPortRangeEnabled = false,
                                                bypassCommonPorts = false,
                                                shortCircuit = false,
                                                heuristicEnabled = false,
                                                flushOnStop = true
                                            )
                                            DesyncMode.TELE -> cfg.copy(
                                                mode = mode,
                                                directionFilter = DirectionFilter.UPLINK_TX,
                                                usePayloadLength = false,
                                                strictSizeBounds = false,
                                                portRangeEnabled = false,
                                                secondaryPortRangeEnabled = false,
                                                bypassCommonPorts = false,
                                                shortCircuit = false,
                                                heuristicEnabled = false,
                                                flushOnStop = true
                                            )
                                            else -> cfg.copy(
                                                mode = mode,
                                                usePayloadLength = false,
                                                strictSizeBounds = false,
                                                portRangeEnabled = false,
                                                secondaryPortRangeEnabled = false,
                                                bypassCommonPorts = false,
                                                shortCircuit = false,
                                                heuristicEnabled = false,
                                                flushOnStop = true
                                            )
                                        }
                                        draft = draft.copy(config = updated)
                                    }
                                    .testTag("editor_mode_${mode.name.lowercase()}")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = mode.shortTitle,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) modeColor else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = cfg.mode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!cfg.enabled) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SignalCoral.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, SignalCoral.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "config.enabled đang TẮT — rule sẽ PASS dù nút ON",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalCoral,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = cfg.enabled,
                                    onCheckedChange = { draft = draft.copy(config = cfg.copy(enabled = it)) },
                                    modifier = Modifier.testTag("editor_config_enabled_switch")
                                )
                            }
                        }
                    }
                }

                // V3 Dedicated Configuration Panel
                if (cfg.mode == DesyncMode.FREEZE_V3 || cfg.mode == DesyncMode.GHOST_V3 || cfg.mode == DesyncMode.TELE_V3) {
                    item {
                        V3ConfigEditorCard(
                            cfg = cfg,
                            onChange = { next -> draft = draft.copy(config = next) }
                        )
                    }
                }

                // Hold & Release behavior
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Giữ liên tục khi bật nút", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = if (cfg.continuousHold) "Giữ chắc tới khi tắt nút hoặc bấm Xả" else "Chạy theo chu kỳ Giữ / Nghỉ tự động",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = cfg.continuousHold,
                                    onCheckedChange = { draft = draft.copy(config = cfg.copy(continuousHold = it)) },
                                    modifier = Modifier.testTag("editor_continuous_switch")
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Xả gói khi tắt nút", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = if (cfg.flushOnStop) "Đẩy toàn bộ gói đang giữ theo thứ tự" else "Hủy bỏ gói cũ khi tắt (không nhả đợt)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = cfg.flushOnStop,
                                    onCheckedChange = { draft = draft.copy(config = cfg.copy(flushOnStop = it)) },
                                    modifier = Modifier.testTag("editor_flush_on_stop_switch")
                                )
                            }
                            if (cfg.mode == DesyncMode.LAG_SWITCH) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Ngắt (Drop) thay vì Giữ (Hold)", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = if (cfg.lagSwitchDropMode) "Ngắt bỏ trực tiếp gói khi bật công tắc" else "Giữ gói trong hàng đợi và xả FIFO khi tắt",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = cfg.lagSwitchDropMode,
                                        onCheckedChange = { draft = draft.copy(config = cfg.copy(lagSwitchDropMode = it)) },
                                        modifier = Modifier.testTag("editor_lag_switch_drop_mode")
                                    )
                                }
                                PrecisionSliderRow(
                                    title = "Tự nhả an toàn (Auto-off)",
                                    valueText = if (cfg.lagSwitchAutoOffMs <= 0) "Thủ công" else "${cfg.lagSwitchAutoOffMs} ms",
                                    value = cfg.lagSwitchAutoOffMs.toFloat(),
                                    valueRange = 0f..15000f,
                                    step = 500f,
                                    accent = SignalCoral,
                                    onValueChange = { draft = draft.copy(config = cfg.copy(lagSwitchAutoOffMs = it.roundToInt())) }
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val autoSteps = listOf(
                                        "Thủ công" to 0,
                                        "1s" to 1000,
                                        "2s" to 2000,
                                        "3s" to 3000,
                                        "5s" to 5000,
                                        "8s" to 8000
                                    )
                                    items(autoSteps, key = { it.first }) { (label, ms) ->
                                        FilterChip(
                                            selected = cfg.lagSwitchAutoOffMs == ms,
                                            onClick = { draft = draft.copy(config = cfg.copy(lagSwitchAutoOffMs = ms)) },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                            }
                            if (!cfg.continuousHold) {
                                PrecisionSliderRow(
                                    title = "Thời gian giữ (Hold)",
                                    valueText = "${cfg.burstHoldMs} ms",
                                    value = cfg.burstHoldMs.toFloat(),
                                    valueRange = limits.minBurstMs.toFloat()..limits.maxBurstMs.toFloat(),
                                    step = 50f,
                                    accent = PulseAmber,
                                    onValueChange = { draft = draft.copy(config = cfg.copy(burstHoldMs = it.roundToInt())) }
                                )
                                PrecisionSliderRow(
                                    title = "Khoảng nghỉ xả (Cooldown)",
                                    valueText = "${cfg.burstCooldownMs} ms",
                                    value = cfg.burstCooldownMs.toFloat(),
                                    valueRange = 0f..limits.maxBurstMs.toFloat(),
                                    step = 50f,
                                    accent = SignalEmerald,
                                    onValueChange = { draft = draft.copy(config = cfg.copy(burstCooldownMs = it.roundToInt())) }
                                )
                            }
                        }
                    }
                }

                // SECTION 1: Traffic Shaping (Lưu lượng truy cập TX / RX)
                item {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Lưu lượng truy cập (TX / RX)",
                        style = MaterialTheme.typography.titleSmall,
                        color = SignalCyan
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    PrecisionSliderRow(
                        title = "Độ trễ gửi lên (TX Delay)",
                        valueText = "${cfg.baseDelayMs} ms",
                        value = cfg.baseDelayMs.toFloat(),
                        valueRange = 0f..limits.maxDelayMs.toFloat(),
                        step = 50f,
                        accent = SignalEmerald,
                        onValueChange = { draft = draft.copy(config = cfg.copy(baseDelayMs = it.roundToInt())) }
                    )
                    PrecisionSliderRow(
                        title = "Độ trễ nhận về (RX Delay)",
                        valueText = "${cfg.rxDelayMs} ms",
                        value = cfg.rxDelayMs.toFloat(),
                        valueRange = 0f..limits.maxDelayMs.toFloat(),
                        step = 50f,
                        accent = SignalCyan,
                        onValueChange = { draft = draft.copy(config = cfg.copy(rxDelayMs = it.roundToInt())) }
                    )
                    if (cfg.mode != DesyncMode.FREEZE_V3) {
                        PrecisionSliderRow(
                            title = "Rung lắc ngẫu nhiên (Jitter)",
                            valueText = "±${cfg.jitterMs} ms",
                            value = cfg.jitterMs.toFloat(),
                            valueRange = 0f..limits.maxJitterMs.toFloat(),
                            step = 25f,
                            accent = PulseAmber,
                            onValueChange = { draft = draft.copy(config = cfg.copy(jitterMs = it.roundToInt())) }
                        )
                        if (cfg.jitterMs > 0) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(JitterAlgorithm.entries, key = { it.name }) { algo ->
                                    FilterChip(
                                        selected = cfg.jitterAlgorithm == algo,
                                        onClick = { draft = draft.copy(config = cfg.copy(jitterAlgorithm = algo)) },
                                        label = { Text("Jitter ${algo.label}") }
                                    )
                                }
                            }
                        }
                    }
                    PrecisionSliderRow(
                        title = "Mất gói gửi lên (TX Loss)",
                        valueText = "${cfg.packetLossPercent}%",
                        value = cfg.packetLossPercent.toFloat(),
                        valueRange = 0f..100f,
                        step = 1f,
                        accent = SignalCoral,
                        onValueChange = { draft = draft.copy(config = cfg.copy(packetLossPercent = it.roundToInt())) }
                    )
                    PrecisionSliderRow(
                        title = "Mất gói nhận về (RX Loss)",
                        valueText = "${cfg.rxLossPercent}%",
                        value = cfg.rxLossPercent.toFloat(),
                        valueRange = 0f..100f,
                        step = 1f,
                        accent = ShizukuViolet,
                        onValueChange = { draft = draft.copy(config = cfg.copy(rxLossPercent = it.roundToInt())) }
                    )
                    if (cfg.mode != DesyncMode.FREEZE_V3 && (cfg.packetLossPercent > 0 || cfg.rxLossPercent > 0)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Mất gói cụm (Gilbert-Elliott)", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "Mô phỏng rớt gói theo đợt giống sóng di động thật",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = cfg.gilbertBurstLoss,
                                onCheckedChange = { draft = draft.copy(config = cfg.copy(gilbertBurstLoss = it)) },
                                modifier = Modifier.testTag("editor_gilbert_loss_switch")
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    BitrateCapEditorCard(
                        title = "Băng thông TX (Gửi lên)",
                        keyPrefix = "${initialButton.id}_tx",
                        bitrateBps = cfg.bitrateCapBps,
                        legacyKbps = cfg.bandwidthCapKbps,
                        accentColor = SignalEmerald,
                        onChange = { bps ->
                            draft = draft.copy(config = cfg.copy(bitrateCapBps = bps, bandwidthCapKbps = 0))
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    BitrateCapEditorCard(
                        title = "Băng thông RX (Nhận về)",
                        keyPrefix = "${initialButton.id}_rx",
                        bitrateBps = cfg.rxBitrateCapBps,
                        legacyKbps = 0,
                        accentColor = SignalCyan,
                        onChange = { bps ->
                            draft = draft.copy(config = cfg.copy(rxBitrateCapBps = bps))
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    PrecisionSliderRow(
                        title = "Giới hạn gói/giây TX (PPS)",
                        valueText = if (cfg.txPpsCap <= 0) "Không giới hạn" else "${cfg.txPpsCap} pps",
                        value = cfg.txPpsCap.toFloat(),
                        valueRange = 0f..500f,
                        step = 5f,
                        accent = SignalEmerald,
                        onValueChange = { draft = draft.copy(config = cfg.copy(txPpsCap = it.roundToInt())) }
                    )
                    PrecisionSliderRow(
                        title = "Giới hạn gói/giây RX (PPS)",
                        valueText = if (cfg.rxPpsCap <= 0) "Không giới hạn" else "${cfg.rxPpsCap} pps",
                        value = cfg.rxPpsCap.toFloat(),
                        valueRange = 0f..500f,
                        step = 5f,
                        accent = SignalCyan,
                        onValueChange = { draft = draft.copy(config = cfg.copy(rxPpsCap = it.roundToInt())) }
                    )
                    PrecisionSliderRow(
                        title = "Bộ đệm bùng băng thông (Burst)",
                        valueText = "${cfg.burstSizeKb} KB",
                        value = cfg.burstSizeKb.toFloat(),
                        valueRange = 1f..256f,
                        step = 1f,
                        accent = PulseAmber,
                        onValueChange = { draft = draft.copy(config = cfg.copy(burstSizeKb = it.roundToInt())) }
                    )
                    Text("Chính sách hàng đợi (Queue Policy)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ThrottlePolicy.entries, key = { it.name }) { pol ->
                            FilterChip(
                                selected = cfg.throttlePolicy == pol,
                                onClick = { draft = draft.copy(config = cfg.copy(throttlePolicy = pol)) },
                                label = { Text(pol.label) },
                                modifier = Modifier.testTag("editor_policy_${pol.name.lowercase()}")
                            )
                        }
                    }
                }

                // SECTION 2: Packet & Fake Packet Controls
                item {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Gói Packet & Gói Fake",
                        style = MaterialTheme.typography.titleSmall,
                        color = PulseAmber
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Giao thức", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ProtocolFilter.entries) { p ->
                            FilterChip(
                                selected = cfg.protocolFilter == p,
                                onClick = { draft = draft.copy(config = cfg.copy(protocolFilter = p)) },
                                label = { Text(p.label) }
                            )
                        }
                    }
                    Text("Chiều áp dụng", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DirectionFilter.entries) { d ->
                            FilterChip(
                                selected = cfg.directionFilter == d,
                                onClick = { draft = draft.copy(config = cfg.copy(directionFilter = d)) },
                                label = { Text(d.label) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    PrecisionSliderRow(
                        title = "Nhân bản / Gói Fake (%)",
                        valueText = "${cfg.duplicatePercent}%",
                        value = cfg.duplicatePercent.toFloat(),
                        valueRange = 0f..100f,
                        step = 5f,
                        accent = SignalEmerald,
                        onValueChange = { draft = draft.copy(config = cfg.copy(duplicatePercent = it.roundToInt())) }
                    )
                    if (cfg.duplicatePercent > 0) {
                        PrecisionSliderRow(
                            title = "Số bản lặp mỗi gói",
                            valueText = "×${cfg.duplicateCount}",
                            value = cfg.duplicateCount.toFloat(),
                            valueRange = 2f..8f,
                            step = 1f,
                            accent = SignalEmerald,
                            onValueChange = { draft = draft.copy(config = cfg.copy(duplicateCount = it.roundToInt())) }
                        )
                        PrecisionSliderRow(
                            title = "Giãn cách giữa bản lặp",
                            valueText = "${cfg.duplicateGapMs} ms",
                            value = cfg.duplicateGapMs.toFloat(),
                            valueRange = 0f..200f,
                            step = 2f,
                            accent = PulseAmber,
                            onValueChange = { draft = draft.copy(config = cfg.copy(duplicateGapMs = it.roundToInt())) }
                        )
                    }
                    PrecisionSliderRow(
                        title = "Đảo thứ tự gói (Reorder)",
                        valueText = "${cfg.reorderDepth} pkt",
                        value = cfg.reorderDepth.toFloat(),
                        valueRange = 0f..limits.maxReorderDepth.toFloat(),
                        step = 1f,
                        accent = ShizukuViolet,
                        onValueChange = { draft = draft.copy(config = cfg.copy(reorderDepth = it.roundToInt())) }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Preset lọc kích thước gói (Byte)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 2.dp)
                    ) {
                        val sizePresets = listOf(
                            Triple("Tất cả", 0, 65535),
                            Triple("50–250 B", 50, 250),
                            Triple("64–512 B", 64, 512),
                            Triple("1–128 B", 1, 128)
                        )
                        items(sizePresets) { (label, minB, maxB) ->
                            val selected = cfg.minPacketBytes == minB && cfg.maxPacketBytes == maxB
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    draft = draft.copy(
                                        config = cfg.copy(
                                            minPacketBytes = minB,
                                            maxPacketBytes = maxB
                                        )
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("byte_preset_${minB}_${maxB}")
                            )
                        }
                    }
                    PrecisionSliderRow(
                        title = "Cỡ gói tối thiểu (Lọc Byte)",
                        valueText = "${cfg.minPacketBytes} B",
                        value = cfg.minPacketBytes.toFloat(),
                        valueRange = 0f..1500f,
                        step = 1f,
                        accent = MaterialTheme.colorScheme.primary,
                        onValueChange = {
                            val minV = it.roundToInt()
                            val nextMax = if (cfg.maxPacketBytes < minV) minV.coerceAtLeast(1) else cfg.maxPacketBytes
                            draft = draft.copy(config = cfg.copy(minPacketBytes = minV, maxPacketBytes = nextMax))
                        }
                    )
                    PrecisionSliderRow(
                        title = "Cỡ gói tối đa (Lọc Byte)",
                        valueText = if (cfg.maxPacketBytes >= 1500) "Tất cả" else "${cfg.maxPacketBytes} B",
                        value = cfg.maxPacketBytes.coerceIn(1, 1500).toFloat(),
                        valueRange = 1f..1500f,
                        step = 1f,
                        accent = MaterialTheme.colorScheme.primary,
                        onValueChange = {
                            val v = it.roundToInt()
                            val maxV = if (v >= 1500) 65535 else v
                            val nextMin = if (cfg.minPacketBytes > maxV) maxV else cfg.minPacketBytes
                            draft = draft.copy(config = cfg.copy(minPacketBytes = nextMin, maxPacketBytes = maxV))
                        }
                    )
                }

                // Floating Overlay bubble settings
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(
                            1.dp,
                            if (draft.showFloating) accentColor.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Nút nổi riêng biệt (Floating)", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "Chạm bật/tắt • Kéo di chuyển • Ấn giữ chỉnh nhanh",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = draft.showFloating,
                                    onCheckedChange = { draft = draft.copy(showFloating = it) },
                                    modifier = Modifier.testTag("editor_floating_switch")
                                )
                            }
                            if (draft.showFloating) {
                                PrecisionSliderRow(
                                    title = "Cỡ nút nổi",
                                    valueText = "${draft.floatSizeDp} dp",
                                    value = draft.floatSizeDp.toFloat(),
                                    valueRange = 42f..96f,
                                    step = 4f,
                                    accent = accentColor,
                                    onValueChange = { draft = draft.copy(floatSizeDp = it.roundToInt()) }
                                )
                                PrecisionSliderRow(
                                    title = "Độ trong suốt",
                                    valueText = "${(draft.floatAlpha * 100).roundToInt()}%",
                                    value = draft.floatAlpha,
                                    valueRange = 0.35f..1.0f,
                                    step = 0.05f,
                                    accent = accentColor,
                                    onValueChange = { draft = draft.copy(floatAlpha = it) }
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Save / Cancel Bar
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Đóng")
                }
                Button(
                    onClick = {
                        onSave(draft)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = Color(0xFF070C14)
                    ),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(48.dp)
                        .testTag("editor_save_button")
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Lưu cấu hình", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun BitrateCapEditorCard(
    title: String,
    keyPrefix: String,
    bitrateBps: Long,
    legacyKbps: Int,
    accentColor: Color,
    onChange: (Long) -> Unit
) {
    var rateUnit by remember(keyPrefix) { mutableStateOf(RateUnit.KBPS) }
    var rateText by remember(keyPrefix, rateUnit) {
        val initialVal = fromBps(bitrateBps, rateUnit)
        mutableStateOf(if (bitrateBps == 0L) "" else formatInputVal(initialVal))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = formatBitrateShort(bitrateBps, legacyKbps),
                    style = MaterialTheme.typography.labelLarge,
                    color = accentColor,
                    fontWeight = FontWeight.Bold
                )
            }
            val presets = listOf(
                "Tắt" to 0L,
                "512 bps" to 512L,
                "2 kbps" to 2_000L,
                "8 kbps" to 8_000L,
                "32 kbps" to 32_000L,
                "128 kbps" to 128_000L,
                "512 kbps" to 512_000L,
                "1 Mbps" to 1_000_000L
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(presets, key = { it.first }) { (label, bps) ->
                    FilterChip(
                        selected = bitrateBps == bps && (bps > 0L || legacyKbps == 0),
                        onClick = {
                            onChange(bps)
                            rateText = if (bps == 0L) "" else formatInputVal(fromBps(bps, rateUnit))
                        },
                        label = { Text(label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { raw ->
                        rateText = raw
                        val num = raw.replace(',', '.').toDoubleOrNull()
                        if (num != null && num >= 0.0) {
                            onChange(toBps(num, rateUnit).coerceIn(0L, 50_000_000L))
                        } else if (raw.isBlank()) {
                            onChange(0L)
                        }
                    },
                    label = { Text("Tự nhập") },
                    placeholder = { Text("0 = Tắt") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_bitrate_${keyPrefix}")
                )
                FilterChip(
                    selected = true,
                    onClick = {
                        val units = RateUnit.entries
                        rateUnit = units[(units.indexOf(rateUnit) + 1) % units.size]
                    },
                    label = { Text(rateUnit.label) },
                    modifier = Modifier.testTag("editor_bitrate_unit_${keyPrefix}")
                )
            }
        }
    }
}

private enum class RateUnit(val label: String, val bpsFactor: Double) {
    BPS("bps", 1.0),
    KBPS("kbps", 1000.0),
    BYTE_S("B/s", 8.0),
    KB_S("KB/s", 8192.0)
}

private fun toBps(value: Double, unit: RateUnit): Long = (value * unit.bpsFactor).toLong().coerceAtLeast(0L)

private fun fromBps(bps: Long, unit: RateUnit): Double = bps.toDouble() / unit.bpsFactor

private fun formatInputVal(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString()
    else String.format(java.util.Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

@Composable
private fun V3ConfigEditorCard(
    cfg: DesyncConfig,
    onChange: (DesyncConfig) -> Unit
) {
    val accent = when (cfg.mode) {
        DesyncMode.FREEZE_V3 -> SignalCyan
        DesyncMode.GHOST_V3 -> ShizukuViolet
        DesyncMode.TELE_V3 -> PulseAmber
        else -> SignalCyan
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cấu hình nâng cao ${cfg.mode.shortTitle}",
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        val preset = when (cfg.mode) {
                            DesyncMode.FREEZE_V3 -> DefaultDesyncButtons.freezeV3Config()
                            DesyncMode.GHOST_V3 -> DefaultDesyncButtons.ghostV3Config()
                            DesyncMode.TELE_V3 -> DefaultDesyncButtons.teleV3Config()
                            else -> cfg
                        }
                        onChange(preset)
                    },
                    label = { Text("Chuẩn V3") },
                    modifier = Modifier.testTag("editor_v3_reset_preset")
                )
            }

            // Live formula preview so user immediately sees exact active rule logic
            val formulaText = remember(cfg) {
                val lenUnit = if (cfg.usePayloadLength) "PL" else "IP"
                when (cfg.mode) {
                    DesyncMode.FREEZE_V3 -> {
                        val p = if (cfg.portRangeEnabled) "Cổng ${cfg.portMin}–${cfg.portMax} • " else "Mọi cổng (trừ 53) • "
                        val r = if (cfg.replayIntervalMs > 0) " • Xả ${cfg.replayIntervalMs}ms/gói" else " • Xả FIFO ngay"
                        "UDP RX • $p${cfg.minPacketBytes}≤$lenUnit≤${cfg.maxPacketBytes} (cố định, 0 random) → Giữ$r"
                    }
                    DesyncMode.GHOST_V3 -> {
                        val bp = buildList {
                            if (cfg.bypassCommonPorts) add("53/80/443/7k–10k")
                            if (cfg.bypassMinPayloadBytes > 0) add("≤${cfg.bypassMinPayloadBytes}B")
                        }.joinToString(" & ")
                        val bpText = if (bp.isNotEmpty()) "Bỏ qua $bp • " else ""
                        val sc = if (cfg.shortCircuit) "Ngắt nhánh (bỏ qua Tele)" else "Độc lập"
                        "${bpText}UDP TX ${cfg.minPacketBytes}≤$lenUnit≤${cfg.maxPacketBytes} → DROP • Ngoài khoảng: $sc"
                    }
                    DesyncMode.TELE_V3 -> {
                        val dir = when (cfg.directionFilter) {
                            DirectionFilter.UPLINK_TX -> "TX"
                            DirectionFilter.DOWNLINK_RX -> "RX"
                            DirectionFilter.BOTH -> "2 chiều"
                        }
                        val h = if (cfg.heuristicEnabled) "b[+${cfg.heuristicByteOffset}]≤${cfg.heuristicThreshold}" else "tắt heuristic"
                        val p1 = if (cfg.portRangeEnabled) "${cfg.portMin}–${cfg.portMax}" else ""
                        val p2 = if (cfg.secondaryPortRangeEnabled) "${cfg.secondaryPortMin}–${cfg.secondaryPortMax}" else ""
                        val ports = listOf(p1, p2).filter { it.isNotEmpty() }.joinToString(" / ").ifEmpty { "mọi cổng" }
                        val rp = if (cfg.replayIntervalMs > 0) "${cfg.replayIntervalMs}ms/gói (thích ứng)" else "xả ngay"
                        "UDP $dir • $ports • ${cfg.minPacketBytes}≤$lenUnit≤${cfg.maxPacketBytes} • $h → FIFO Replay $rp"
                    }
                    else -> ""
                }
            }
            if (formulaText.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = accent.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = formulaText,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            // Payload-length & strict-bounds switches
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Đo theo độ dài UDP payload", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (cfg.usePayloadLength) "Không tính header IP/UDP" else "Tính toàn bộ IPv4 packet",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = cfg.usePayloadLength,
                    onCheckedChange = { onChange(cfg.copy(usePayloadLength = it)) },
                    modifier = Modifier.testTag("editor_v3_use_payload")
                )
            }

            if (cfg.mode == DesyncMode.FREEZE_V3) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SignalEmerald.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, SignalEmerald.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Freeze V3 cố định 100%, không có random biên hay jitter. Mọi cổng UDP RX (trừ DNS 53) được giữ ổn định cho tới khi tắt nút.",
                        style = MaterialTheme.typography.labelSmall,
                        color = SignalEmerald,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (cfg.mode == DesyncMode.GHOST_V3) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ngắt nhánh (Short-circuit)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Gói ngoài khoảng forward ngay, bỏ qua Jitter/Tele phía sau",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = cfg.shortCircuit,
                        onCheckedChange = { onChange(cfg.copy(shortCircuit = it)) },
                        modifier = Modifier.testTag("editor_v3_short_circuit")
                    )
                }
            }

            if (cfg.mode == DesyncMode.GHOST_V3 || cfg.mode == DesyncMode.TELE_V3) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bỏ qua cổng TX 53/80/443 & 7000–10005", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Áp dụng cho gói gửi đi (trừ dải cổng mục tiêu của nút)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = cfg.bypassCommonPorts,
                        onCheckedChange = { onChange(cfg.copy(bypassCommonPorts = it)) },
                        modifier = Modifier.testTag("editor_v3_bypass_ports")
                    )
                }
                if (cfg.mode == DesyncMode.TELE_V3) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Bỏ qua cổng RX 53/80/443 & 7000–10005", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Tắt mặc định để không chặn nhánh Tele RX heuristic",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = cfg.bypassRxCommonPorts,
                            onCheckedChange = { onChange(cfg.copy(bypassRxCommonPorts = it)) },
                            modifier = Modifier.testTag("editor_v3_bypass_rx_ports")
                        )
                    }
                }
                PrecisionSliderRow(
                    title = "Bỏ qua payload nhỏ (1..N B)",
                    valueText = if (cfg.bypassMinPayloadBytes <= 0) "Tắt" else "≤${cfg.bypassMinPayloadBytes} B",
                    value = cfg.bypassMinPayloadBytes.toFloat(),
                    valueRange = 0f..120f,
                    step = 5f,
                    accent = SignalEmerald,
                    onValueChange = { onChange(cfg.copy(bypassMinPayloadBytes = it.roundToInt())) }
                )
            }

            // Port Range 1 + Quick Presets (Freeze V3 / Tele V3)
            if (cfg.mode == DesyncMode.FREEZE_V3 || cfg.mode == DesyncMode.TELE_V3) {
                Text("Preset dải cổng nhanh", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = !cfg.portRangeEnabled,
                            onClick = { onChange(cfg.copy(portRangeEnabled = false, secondaryPortRangeEnabled = false)) },
                            label = { Text("Mọi cổng") }
                        )
                    }
                    val portPresets = listOf(
                        Triple("7000–10000", 7000, 10000),
                        Triple("10000–10030", 10000, 10030),
                        Triple("20000–20030", 20000, 20030)
                    )
                    items(portPresets, key = { it.first }) { (label, minP, maxP) ->
                        FilterChip(
                            selected = cfg.portRangeEnabled && cfg.portMin == minP && cfg.portMax == maxP,
                            onClick = {
                                onChange(cfg.copy(portRangeEnabled = true, portMin = minP, portMax = maxP))
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Lọc dải cổng remote #1", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = cfg.portRangeEnabled,
                        onCheckedChange = { onChange(cfg.copy(portRangeEnabled = it)) },
                        modifier = Modifier.testTag("editor_v3_port1_switch")
                    )
                }
                if (cfg.portRangeEnabled) {
                    PortRangeInputsRow(
                        minPort = cfg.portMin,
                        maxPort = cfg.portMax,
                        tagPrefix = "editor_v3_port1",
                        onChange = { minP, maxP -> onChange(cfg.copy(portMin = minP, portMax = maxP)) }
                    )
                }
            }

            // Tele V3 specific controls: Port Range #2, Heuristic byte[+offset] <= threshold, MODE
            if (cfg.mode == DesyncMode.TELE_V3) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Lọc dải cổng enqueue #2", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = cfg.secondaryPortRangeEnabled,
                        onCheckedChange = { onChange(cfg.copy(secondaryPortRangeEnabled = it)) },
                        modifier = Modifier.testTag("editor_v3_port2_switch")
                    )
                }
                if (cfg.secondaryPortRangeEnabled) {
                    PortRangeInputsRow(
                        minPort = cfg.secondaryPortMin,
                        maxPort = cfg.secondaryPortMax,
                        tagPrefix = "editor_v3_port2",
                        onChange = { minP, maxP ->
                            onChange(cfg.copy(secondaryPortMin = minP, secondaryPortMax = maxP))
                        }
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Text("MODE xử lý TX (Tele V3)", style = MaterialTheme.typography.labelLarge, color = PulseAmber)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val modes = listOf(
                        1 to "M1 (Drop)",
                        2 to "M2 (70%)",
                        4 to "M4 (Drop)",
                        9 to "M9 (Drop)",
                        0 to "Pass"
                    )
                    items(modes, key = { it.first }) { (code, label) ->
                        FilterChip(
                            selected = cfg.teleMode == code,
                            onClick = { onChange(cfg.copy(teleMode = code)) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("editor_v3_tele_mode_$code")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Heuristic byte[offset]", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "true khi byte ≤ ngưỡng (RX drop, TX không enqueue)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = cfg.heuristicEnabled,
                        onCheckedChange = { onChange(cfg.copy(heuristicEnabled = it)) },
                        modifier = Modifier.testTag("editor_v3_heuristic_switch")
                    )
                }
                if (cfg.heuristicEnabled) {
                    PrecisionSliderRow(
                        title = "Vị trí byte (offset từ đầu UDP payload)",
                        valueText = "+${cfg.heuristicByteOffset}",
                        value = cfg.heuristicByteOffset.toFloat(),
                        valueRange = 0f..32f,
                        step = 1f,
                        accent = PulseAmber,
                        onValueChange = { onChange(cfg.copy(heuristicByteOffset = it.roundToInt())) }
                    )
                    PrecisionSliderRow(
                        title = "Ngưỡng so sánh (unsigned ≤)",
                        valueText = "≤ ${cfg.heuristicThreshold}",
                        value = cfg.heuristicThreshold.toFloat(),
                        valueRange = 0f..255f,
                        step = 1f,
                        accent = PulseAmber,
                        onValueChange = { onChange(cfg.copy(heuristicThreshold = it.roundToInt())) }
                    )
                }
            }

            // Shared Replay / Flush pacing for Freeze V3 & Tele V3
            if (cfg.mode == DesyncMode.FREEZE_V3 || cfg.mode == DesyncMode.TELE_V3) {
                PrecisionSliderRow(
                    title = if (cfg.mode == DesyncMode.TELE_V3) "Nhịp phát lại khi tắt (Replay interval)" else "Nhịp xả khi tắt (Smooth flush)",
                    valueText = if (cfg.replayIntervalMs <= 0) "Xả ngay" else "${cfg.replayIntervalMs} ms/gói",
                    value = cfg.replayIntervalMs.toFloat(),
                    valueRange = 0f..50f,
                    step = 2f,
                    accent = SignalCyan,
                    onValueChange = { onChange(cfg.copy(replayIntervalMs = it.roundToInt())) }
                )
            }
        }
    }
}

@Composable
private fun PortRangeInputsRow(
    minPort: Int,
    maxPort: Int,
    tagPrefix: String,
    onChange: (Int, Int) -> Unit
) {
    var minText by remember(tagPrefix) { mutableStateOf(minPort.toString()) }
    var maxText by remember(tagPrefix) { mutableStateOf(maxPort.toString()) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = minText,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(5)
                minText = digits
                val v = digits.toIntOrNull()?.coerceIn(0, 65535) ?: 0
                onChange(v, maxPort)
            },
            label = { Text("Từ cổng") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .weight(1f)
                .testTag("${tagPrefix}_min")
        )
        OutlinedTextField(
            value = maxText,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(5)
                maxText = digits
                val v = digits.toIntOrNull()?.coerceIn(0, 65535) ?: 65535
                onChange(minPort, v)
            },
            label = { Text("Đến cổng") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .weight(1f)
                .testTag("${tagPrefix}_max")
        )
    }
}


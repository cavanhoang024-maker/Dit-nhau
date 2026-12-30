package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.DesyncConfig
import com.example.model.SplitTunnelMode
import com.example.ui.MainUiState
import com.example.ui.components.PrecisionSliderRow
import com.example.ui.components.StatusPill
import com.example.ui.theme.PulseAmber
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
    uiState: MainUiState,
    onUpdateConfig: ((DesyncConfig) -> DesyncConfig) -> Unit,
    onToggleApp: (String) -> Unit,
    onClearSelected: () -> Unit,
    onRefreshApps: () -> Unit,
    onClearCache: () -> Unit,
    onToggleAutoClearCache: () -> Unit,
    onToggleAutoClearOnToggle: () -> Unit,
    onSelectAutoClearIntervalSec: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val cfg = uiState.config
    var query by remember { mutableStateOf("") }

    val filtered = remember(uiState.installedApps, query) {
        val q = query.trim().lowercase()
        val list = if (q.isEmpty()) uiState.installedApps else {
            uiState.installedApps.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        list.sortedByDescending { it.isSelected }
    }

    val modeShort = listOf(
        SplitTunnelMode.ALL_APPS to "Tất cả",
        SplitTunnelMode.ALLOW_LIST to "Chỉ chọn",
        SplitTunnelMode.BYPASS_LIST to "Loại trừ"
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Cài đặt", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = "Desync v1.0 • Anti-999+ • Split-Tunnel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (cfg.selectedPackages.isNotEmpty()) {
                            StatusPill(
                                label = "Bỏ (${cfg.selectedPackages.size})",
                                color = SignalCoral,
                                onClick = onClearSelected,
                                modifier = Modifier.testTag("clear_selected_apps_pill")
                            )
                        } else {
                            StatusPill(label = "0 chọn", color = SignalCyan)
                        }
                        IconButton(onClick = onRefreshApps, modifier = Modifier.testTag("refresh_apps_button")) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Làm mới", tint = SignalCyan, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            // Anti-999+ Guard Configuration Card
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (cfg.anti999Enabled) SignalEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shield,
                                    contentDescription = "Anti-999+",
                                    tint = if (cfg.anti999Enabled) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = "Anti-999+ (Chống lỗi mạng game)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (cfg.anti999Enabled) {
                                            "Đã bảo vệ ${uiState.telemetry.anti999ProtectedCount} gói điều khiển & keepalive"
                                        } else {
                                            "Đang tắt — có thể bị timeout 999+ khi giữ lâu"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (cfg.anti999Enabled) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = cfg.anti999Enabled,
                                onCheckedChange = { enabled -> onUpdateConfig { it.copy(anti999Enabled = enabled) } },
                                modifier = Modifier.testTag("switch_anti_999")
                            )
                        }

                        if (cfg.anti999Enabled) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            PrecisionSliderRow(
                                title = "Giữ tối đa trước khi tự xả",
                                valueText = "${cfg.anti999MaxHoldMs} ms",
                                value = cfg.anti999MaxHoldMs.toFloat(),
                                valueRange = 800f..12000f,
                                step = 200f,
                                accent = SignalEmerald,
                                onValueChange = { v -> onUpdateConfig { it.copy(anti999MaxHoldMs = v.roundToInt()) } },
                                testTag = "slider_anti999_max_hold"
                            )
                            PrecisionSliderRow(
                                title = "Trần độ trễ an toàn (RTT cap)",
                                valueText = "${cfg.anti999MaxDelayMs} ms",
                                value = cfg.anti999MaxDelayMs.toFloat(),
                                valueRange = 150f..3000f,
                                step = 50f,
                                accent = SignalCyan,
                                onValueChange = { v -> onUpdateConfig { it.copy(anti999MaxDelayMs = v.roundToInt()) } },
                                testTag = "slider_anti999_max_delay"
                            )
                            PrecisionSliderRow(
                                title = "Nhịp gói keepalive nhỏ (≤64B)",
                                valueText = "${cfg.anti999KeepaliveIntervalMs} ms",
                                value = cfg.anti999KeepaliveIntervalMs.toFloat(),
                                valueRange = 400f..4000f,
                                step = 100f,
                                accent = PulseAmber,
                                onValueChange = { v -> onUpdateConfig { it.copy(anti999KeepaliveIntervalMs = v.roundToInt()) } },
                                testTag = "slider_anti999_keepalive"
                            )
                            PrecisionSliderRow(
                                title = "Thời gian hồi phục sau khi xả",
                                valueText = "${cfg.anti999RecoveryMs} ms",
                                value = cfg.anti999RecoveryMs.toFloat(),
                                valueRange = 0f..2000f,
                                step = 50f,
                                accent = SignalEmerald,
                                onValueChange = { v -> onUpdateConfig { it.copy(anti999RecoveryMs = v.roundToInt()) } },
                                testTag = "slider_anti999_recovery"
                            )
                        }
                    }
                }
            }

            // Network DNS & MTU Card
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Mạng VPN (DNS & MTU)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        val dnsOptions = listOf("1.1.1.1" to "Cloudflare", "8.8.8.8" to "Google", "9.9.9.9" to "Quad9")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(dnsOptions, key = { it.first }) { (ip, label) ->
                                FilterChip(
                                    selected = cfg.dnsServer == ip,
                                    onClick = { onUpdateConfig { it.copy(dnsServer = ip) } },
                                    label = { Text("$label ($ip)") }
                                )
                            }
                        }
                        val mtuOptions = listOf(1280, 1400, 1450, 1500)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(mtuOptions, key = { it }) { m ->
                                FilterChip(
                                    selected = cfg.mtu == m,
                                    onClick = { onUpdateConfig { it.copy(mtu = m) } },
                                    label = { Text("MTU $m") }
                                )
                            }
                        }
                    }
                }
            }

            // Auto Cache Clear Card
            item {
                val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                val lastClearedLabel = remember(uiState.telemetry.lastCacheClearMs, uiState.telemetry.cacheClearCount) {
                    if (uiState.telemetry.lastCacheClearMs <= 0L) {
                        "Chưa xoá lần nào"
                    } else {
                        "Đã xoá ${uiState.telemetry.cacheClearCount} lần • gần nhất ${timeFmt.format(Date(uiState.telemetry.lastCacheClearMs))}"
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Tự xoá bộ nhớ đệm định kỳ", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Dọn gói treo, bộ đếm cũ, luồng idle & file tạm",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = cfg.autoClearCache,
                                onCheckedChange = { onToggleAutoClearCache() },
                                modifier = Modifier.testTag("switch_auto_clear_cache")
                            )
                        }

                        if (cfg.autoClearCache) {
                            val steps = listOf(15, 30, 60, 120, 300)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(steps, key = { it }) { sec ->
                                    val label = if (sec >= 60) "${sec / 60} phút" else "${sec}s"
                                    FilterChip(
                                        selected = cfg.autoClearCacheIntervalSec == sec,
                                        onClick = { onSelectAutoClearIntervalSec(sec) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Tự làm sạch khi bật/tắt nút & VPN", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Tránh kẹt nút hoặc lệch trạng thái khi chuyển nhanh",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = cfg.autoClearOnToggle,
                                onCheckedChange = { onToggleAutoClearOnToggle() },
                                modifier = Modifier.testTag("switch_auto_clear_on_toggle")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = lastClearedLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (cfg.autoClearCache || cfg.autoClearOnToggle) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = onClearCache,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PulseAmber.copy(alpha = 0.2f),
                                    contentColor = PulseAmber
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("button_clear_cache_now")
                            ) {
                                Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(6.dp))
                                Text("Xoá ngay", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // Split Tunnel Section
            item {
                Text("Chọn ứng dụng qua VPN", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(4.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modeShort.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = modeShort.size),
                            selected = cfg.splitTunnelMode == mode,
                            onClick = { onUpdateConfig { it.copy(splitTunnelMode = mode) } },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Tìm ứng dụng...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.cd_search_apps), modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.cd_clear_search), modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_apps_input")
                )
            }

            if (uiState.isLoadingApps) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = SignalCyan, modifier = Modifier.size(28.dp))
                    }
                }
            } else {
                items(filtered, key = { it.packageName }) { app ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (app.isSelected) SignalCyan.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, if (app.isSelected) SignalCyan.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleApp(app.packageName) }
                            .testTag("app_item_${app.packageName}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Checkbox(
                                checked = app.isSelected,
                                onCheckedChange = { onToggleApp(app.packageName) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

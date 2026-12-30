package com.example.ui

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PreferencesRepository
import com.example.model.AppInfoItem
import com.example.model.ButtonAccent
import com.example.model.DefaultDesyncButtons
import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.ParameterLimits
import com.example.model.TelemetrySnapshot
import com.example.vpn.DesyncVpnService
import com.example.vpn.VpnRuntimeHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class MainUiState(
    val config: DesyncConfig = DesyncConfig(),
    val buttons: List<DesyncButtonItem> = DefaultDesyncButtons.createDefaults(),
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val limits: ParameterLimits = ParameterLimits.UNLIMITED,
    val installedApps: List<AppInfoItem> = emptyList(),
    val isLoadingApps: Boolean = false,
    val measuredPingMs: Int? = null,
    val isPinging: Boolean = false,
    val snackMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = PreferencesRepository(application)
    private val persistMutex = Mutex()
    @Volatile
    private var lastVpnToggleMs = 0L

    private val _globalConfig = MutableStateFlow(VpnRuntimeHub.config.value)
    private val _buttons = MutableStateFlow(VpnRuntimeHub.buttons.value)
    private val _installedApps = MutableStateFlow<List<AppInfoItem>>(emptyList())
    private val _isLoadingApps = MutableStateFlow(false)
    private val _measuredPingMs = MutableStateFlow<Int?>(null)
    private val _isPinging = MutableStateFlow(false)
    private val _snackMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<MainUiState> = combine(
        _globalConfig,
        _buttons,
        VpnRuntimeHub.telemetry,
        combine(_installedApps, _isLoadingApps) { a, l -> a to l },
        combine(_measuredPingMs, _isPinging, _snackMessage) { p, ip, s -> Triple(p, ip, s) }
    ) { cfg, btns, telemetry, appsPair, pingTriple ->
        MainUiState(
            config = cfg,
            buttons = btns,
            telemetry = telemetry,
            limits = ParameterLimits.UNLIMITED,
            installedApps = appsPair.first.map { item ->
                item.copy(isSelected = item.packageName in cfg.selectedPackages)
            },
            isLoadingApps = appsPair.second,
            measuredPingMs = pingTriple.first,
            isPinging = pingTriple.second,
            snackMessage = pingTriple.third
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = MainUiState()
    )

    init {
        viewModelScope.launch {
            if (!VpnRuntimeHub.isHydrated) {
                val loadedCfg = prefsRepo.globalConfigFlow.first()
                _globalConfig.value = loadedCfg
                VpnRuntimeHub.updateConfig(loadedCfg)

                val loadedButtons = prefsRepo.buttonsFlow.first()
                _buttons.value = loadedButtons
                VpnRuntimeHub.updateButtons(loadedButtons)
                saveButtonsSerialized(loadedButtons)
                prefsRepo.markCore3ModesMigrated()
                VpnRuntimeHub.markHydrated()
            } else {
                _globalConfig.value = VpnRuntimeHub.config.value
                _buttons.value = VpnRuntimeHub.buttons.value
            }

            launch {
                VpnRuntimeHub.config.collect { liveCfg ->
                    if (_globalConfig.value != liveCfg) {
                        _globalConfig.value = liveCfg
                    }
                }
            }
            launch {
                VpnRuntimeHub.buttons.collect { liveList ->
                    if (_buttons.value != liveList) {
                        _buttons.value = liveList
                        saveButtonsSerialized(liveList)
                    }
                }
            }
        }
        loadLaunchableApps()
    }

    fun updateGlobalConfig(transform: (DesyncConfig) -> DesyncConfig) {
        val updated = transform(VpnRuntimeHub.config.value).clampedTo(ParameterLimits.UNLIMITED)
        _globalConfig.value = updated
        VpnRuntimeHub.updateConfig(updated)
        viewModelScope.launch {
            persistMutex.withLock {
                prefsRepo.saveGlobalConfig(updated)
            }
        }
    }

    fun toggleButton(buttonId: String) {
        var toggledTarget: DesyncButtonItem? = null
        val updated = VpnRuntimeHub.mutateButtons { list ->
            list.map { btn ->
                if (btn.id == buttonId) {
                    val next = btn.copy(enabled = !btn.enabled)
                    toggledTarget = next
                    next
                } else {
                    btn
                }
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        val target = toggledTarget
        if (target != null && target.enabled && !target.config.enabled) {
            emitSnack("${target.name}: Nút đang bật nhưng config.enabled đang tắt (BUTTON_ON_CONFIG_DISABLED)")
        }
    }

    fun disableAllButtons() {
        val updated = VpnRuntimeHub.mutateButtons { list ->
            list.map { it.copy(enabled = false) }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        emitSnack("Đã tắt tất cả nút.")
    }

    fun saveButton(item: DesyncButtonItem) {
        val clean = item.copy(
            name = item.name.trim().ifBlank { "Nút mới" },
            config = item.config.clampedTo(ParameterLimits.UNLIMITED)
        )
        var existed = false
        val updated = VpnRuntimeHub.mutateButtons { current ->
            existed = current.any { it.id == clean.id }
            if (existed) {
                current.map { if (it.id == clean.id) clean else it }
            } else {
                current + clean
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        emitSnack(if (existed) "Đã lưu \"${clean.name}\"" else "Đã tạo nút \"${clean.name}\"")
    }

    fun duplicateButton(buttonId: String) {
        var copiedName: String? = null
        val updated = VpnRuntimeHub.mutateButtons { current ->
            val target = current.firstOrNull { it.id == buttonId } ?: return@mutateButtons current
            copiedName = target.name
            val copy = target.copy(
                id = "btn_${UUID.randomUUID()}",
                name = "${target.name} (bản sao)",
                enabled = false
            )
            current + copy
        }
        if (copiedName != null) {
            _buttons.value = updated
            saveButtonsAsync(updated)
            emitSnack("Đã nhân bản \"$copiedName\"")
        }
    }

    fun deleteButton(buttonId: String) {
        var deletedName: String? = null
        val updated = VpnRuntimeHub.mutateButtons { current ->
            val target = current.firstOrNull { it.id == buttonId } ?: return@mutateButtons current
            deletedName = target.name
            current.filterNot { it.id == buttonId }
        }
        if (deletedName != null) {
            _buttons.value = updated
            saveButtonsAsync(updated)
            emitSnack("Đã xóa nút \"$deletedName\"")
        }
    }

    fun resetDefaultButtons() {
        val defaults = DefaultDesyncButtons.createDefaults()
        val updated = VpnRuntimeHub.mutateButtons { defaults }
        _buttons.value = updated
        saveButtonsAsync(updated)
        emitSnack("Đã khôi phục 3 chế độ V3: Freeze V3, Ghost V3, Tele V3")
    }

    fun newEmptyButton(): DesyncButtonItem = DesyncButtonItem(
        id = "btn_${UUID.randomUUID()}",
        name = "Desync ${VpnRuntimeHub.buttons.value.size + 1}",
        accent = ButtonAccent.entries[VpnRuntimeHub.buttons.value.size % ButtonAccent.entries.size],
        enabled = false,
        config = DesyncConfig()
    )

    fun toggleButtonFloating(buttonId: String): Boolean {
        val app = getApplication<Application>()
        val target = VpnRuntimeHub.buttons.value.firstOrNull { it.id == buttonId } ?: return true
        val enable = !target.showFloating
        if (enable && !android.provider.Settings.canDrawOverlays(app)) {
            return false
        }
        val updated = VpnRuntimeHub.mutateButtons { list ->
            list.map { btn ->
                if (btn.id == buttonId) btn.copy(showFloating = enable) else btn
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        syncOverlayService()
        emitSnack(if (enable) "Đã hiện nút nổi \"${target.name}\"" else "Đã ẩn nút nổi \"${target.name}\"")
        return true
    }

    fun toggleAllFloating(): Boolean {
        val app = getApplication<Application>()
        val anyShown = VpnRuntimeHub.buttons.value.any { it.showFloating }
        if (!anyShown && !android.provider.Settings.canDrawOverlays(app)) {
            return false
        }
        val updated = VpnRuntimeHub.mutateButtons { list ->
            list.mapIndexed { idx, btn ->
                btn.copy(
                    showFloating = !anyShown,
                    floatY = if (!anyShown && btn.floatY <= 0) 320 + idx * 170 else btn.floatY
                )
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        syncOverlayService()
        emitSnack(if (!anyShown) "Đã hiện tất cả nút nổi" else "Đã ẩn tất cả nút nổi")
        return true
    }

    fun syncOverlayService() {
        val app = getApplication<Application>()
        val anyFloating = VpnRuntimeHub.buttons.value.any { it.showFloating }
        val intent = Intent(app, com.example.vpn.FloatingOverlayService::class.java)
        if (anyFloating && android.provider.Settings.canDrawOverlays(app)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
        } else {
            runCatching { app.stopService(intent) }
        }
    }

    private fun saveButtonsAsync(updated: List<DesyncButtonItem>) {
        viewModelScope.launch {
            saveButtonsSerialized(updated)
        }
        if (updated.any { it.showFloating }) syncOverlayService()
    }

    private suspend fun saveButtonsSerialized(updated: List<DesyncButtonItem>) {
        persistMutex.withLock {
            prefsRepo.saveButtons(updated)
        }
    }

    private fun persistButtons(updated: List<DesyncButtonItem>) {
        val committed = VpnRuntimeHub.mutateButtons { updated }
        _buttons.value = committed
        saveButtonsAsync(committed)
    }

    fun toggleAppSelection(packageName: String) {
        updateGlobalConfig { cfg ->
            val next = cfg.selectedPackages.toMutableSet()
            if (!next.add(packageName)) next.remove(packageName)
            cfg.copy(selectedPackages = next)
        }
    }

    fun loadLaunchableApps() {
        viewModelScope.launch {
            _isLoadingApps.value = true
            val list = withContext(Dispatchers.IO) {
                val pm = getApplication<Application>().packageManager
                val selfPkg = getApplication<Application>().packageName
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(intent, 0)
                resolved.mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == selfPkg) return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                    AppInfoItem(packageName = pkg, label = label)
                }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label.lowercase() }
            }
            _installedApps.value = list
            _isLoadingApps.value = false
        }
    }

    fun startVpnService() {
        val now = System.currentTimeMillis()
        if (now - lastVpnToggleMs < 500L) return
        lastVpnToggleMs = now

        val app = getApplication<Application>()
        VpnRuntimeHub.setTransitioning(true)
        viewModelScope.launch {
            if (!VpnRuntimeHub.isHydrated) {
                val loadedCfg = prefsRepo.globalConfigFlow.first()
                val loadedBtns = prefsRepo.buttonsFlow.first()
                _globalConfig.value = loadedCfg
                _buttons.value = loadedBtns
                VpnRuntimeHub.updateConfig(loadedCfg)
                VpnRuntimeHub.updateButtons(loadedBtns)
                VpnRuntimeHub.markHydrated()
            } else {
                VpnRuntimeHub.updateConfig(VpnRuntimeHub.config.value)
                VpnRuntimeHub.updateButtons(VpnRuntimeHub.buttons.value)
            }
            val intent = Intent(app, DesyncVpnService::class.java).apply {
                action = DesyncVpnService.ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            }.onFailure {
                VpnRuntimeHub.setTransitioning(false)
                emitSnack("Không thể khởi động VPN: ${it.message ?: "Lỗi hệ thống"}")
            }
        }
    }

    fun stopVpnService() {
        val now = System.currentTimeMillis()
        if (now - lastVpnToggleMs < 500L) return
        lastVpnToggleMs = now

        val app = getApplication<Application>()
        VpnRuntimeHub.setTransitioning(true)
        val intent = Intent(app, DesyncVpnService::class.java).apply {
            action = DesyncVpnService.ACTION_STOP
        }
        runCatching {
            app.startService(intent)
        }.onFailure {
            VpnRuntimeHub.setTransitioning(false)
        }
    }

    fun clearCacheNow() {
        VpnRuntimeHub.triggerClearCache()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val dir = getApplication<Application>().cacheDir ?: return@runCatching
                dir.listFiles()?.forEach { child ->
                    if (child.name != "datastore") deleteRecursivelySafe(child)
                }
            }
        }
        val app = getApplication<Application>()
        if (VpnRuntimeHub.telemetry.value.isRunning) {
            runCatching {
                app.startService(
                    Intent(app, DesyncVpnService::class.java).apply {
                        action = DesyncVpnService.ACTION_CLEAR_CACHE
                    }
                )
            }
        }
        emitSnack("Đã xoá bộ nhớ đệm, hàng đợi cũ & làm mới trạng thái.")
    }

    private fun deleteRecursivelySafe(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursivelySafe(it) }
        }
        runCatching { file.delete() }
    }

    fun toggleAutoClearCache() {
        val next = !VpnRuntimeHub.config.value.autoClearCache
        updateGlobalConfig { it.copy(autoClearCache = next) }
        emitSnack(
            if (next) "Đã bật tự xoá bộ nhớ đệm (${VpnRuntimeHub.config.value.autoClearCacheIntervalSec}s/lần)"
            else "Đã tắt tự xoá bộ nhớ đệm định kỳ"
        )
    }

    fun toggleAutoClearOnToggle() {
        val next = !VpnRuntimeHub.config.value.autoClearOnToggle
        updateGlobalConfig { it.copy(autoClearOnToggle = next) }
        emitSnack(
            if (next) "Tự làm sạch bộ đệm mỗi khi bật/tắt nút & VPN"
            else "Đã tắt tự làm sạch khi bật/tắt"
        )
    }

    fun setAutoClearCacheIntervalSec(seconds: Int) {
        val clean = seconds.coerceIn(10, 300)
        updateGlobalConfig { it.copy(autoClearCacheIntervalSec = clean) }
        emitSnack("Chu kỳ tự xoá đệm: ${clean}s")
    }

    fun setManualBurstMs(durationMs: Int) {
        updateGlobalConfig { it.copy(manualBurstMs = durationMs.coerceIn(100, 15000)) }
    }

    fun toggleAnti999() {
        val next = VpnRuntimeHub.toggleAnti999()
        _globalConfig.value = next
        viewModelScope.launch {
            persistMutex.withLock {
                prefsRepo.saveGlobalConfig(next)
            }
        }
        emitSnack(
            if (next.anti999Enabled) "Đã bật Anti-999+ (bảo vệ kết nối & giữ nhịp game)"
            else "Đã tắt Anti-999+ (giữ/trễ tối đa không giới hạn bảo vệ)"
        )
    }

    fun toggleStackEffects() {
        val next = !VpnRuntimeHub.config.value.stackEffects
        updateGlobalConfig { it.copy(stackEffects = next) }
        emitSnack(
            if (next) "Đã bật Cộng dồn hiệu ứng giữa các nút"
            else "Chế độ Độc lập (mỗi nút hoạt động riêng biệt)"
        )
    }

    fun applyQuickLag(delayMs: Int, lossPercent: Int = 0, duplicatePercent: Int = 0) {
        val title = when {
            duplicatePercent > 0 -> "Fake ${duplicatePercent}%"
            lossPercent > 0 -> "Lag ${delayMs}ms • Loss ${lossPercent}%"
            else -> "Lag ${delayMs}ms"
        }
        val quickBtn = DesyncButtonItem(
            id = "btn_quick_lag",
            name = title,
            accent = if (lossPercent > 0) ButtonAccent.CORAL else ButtonAccent.EMERALD,
            enabled = true,
            config = DesyncConfig(
                mode = com.example.model.DesyncMode.LAG_SWITCH,
                baseDelayMs = delayMs,
                rxDelayMs = delayMs,
                jitterMs = (delayMs / 5).coerceAtMost(200),
                packetLossPercent = lossPercent,
                rxLossPercent = lossPercent,
                duplicatePercent = duplicatePercent,
                duplicateCount = 2,
                duplicateGapMs = 18,
                directionFilter = com.example.model.DirectionFilter.BOTH,
                continuousHold = false,
                burstHoldMs = delayMs.coerceAtLeast(150),
                burstCooldownMs = 300,
                flushOnStop = true,
                lagSwitchDropMode = false,
                lagSwitchAutoOffMs = 0
            )
        )
        val updated = VpnRuntimeHub.mutateButtons { current ->
            val existingIdx = current.indexOfFirst { it.id == "btn_quick_lag" }
            if (existingIdx >= 0) {
                current.toMutableList().apply { set(existingIdx, quickBtn) }
            } else {
                listOf(quickBtn) + current
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        emitSnack("Đã bật giả trễ: $title")
    }

    fun applyUdpRx50to250Preset() {
        var nowEnabled = true
        var created = false
        val updated = VpnRuntimeHub.mutateButtons { current ->
            val existingIdx = current.indexOfFirst { it.id == "btn_udp_rx_50_250" }
            if (existingIdx >= 0) {
                val existing = current[existingIdx]
                nowEnabled = !existing.enabled
                current.toMutableList().apply {
                    set(existingIdx, existing.copy(enabled = nowEnabled))
                }
            } else {
                created = true
                nowEnabled = true
                val presetBtn = DesyncButtonItem(
                    id = "btn_udp_rx_50_250",
                    name = "UDP↓ 50-250B",
                    accent = ButtonAccent.VIOLET,
                    enabled = true,
                    config = DesyncConfig(
                        mode = com.example.model.DesyncMode.FREEZE,
                        protocolFilter = com.example.model.ProtocolFilter.UDP,
                        directionFilter = com.example.model.DirectionFilter.DOWNLINK_RX,
                        minPacketBytes = 50,
                        maxPacketBytes = 250,
                        continuousHold = true,
                        flushOnStop = true
                    )
                )
                listOf(presetBtn) + current
            }
        }
        _buttons.value = updated
        saveButtonsAsync(updated)
        emitSnack(
            when {
                created -> "Đã tạo & bật bắt gói UDP inbound 50–250 B"
                nowEnabled -> "Đã bật bắt gói UDP inbound 50–250 B"
                else -> "Đã tắt nút UDP↓ 50-250B"
            }
        )
    }

    fun measurePing() {
        if (_isPinging.value) return
        viewModelScope.launch {
            _isPinging.value = true
            val host = _globalConfig.value.dnsServer.ifBlank { "1.1.1.1" }
            val rtt = com.example.vpn.PingProbe.measureTcpRttMs(host = host, port = 53)
            _measuredPingMs.value = rtt
            _isPinging.value = false
            if (rtt == null) {
                emitSnack("Không đo được ping tới $host")
            }
        }
    }

    fun triggerManualBurst() {
        if (!VpnRuntimeHub.telemetry.value.isRunning) {
            emitSnack("Hãy bật VPN trước.")
            return
        }
        val duration = _globalConfig.value.manualBurstMs
        VpnRuntimeHub.triggerManualBurst(duration)
    }

    fun cancelManualBurst() {
        VpnRuntimeHub.cancelManualBurst()
    }

    fun forceFlushQueue() {
        VpnRuntimeHub.triggerFlushHeldPackets()
        emitSnack("Đã xả toàn bộ gói đang giữ.")
    }

    fun clearSelectedApps() {
        updateGlobalConfig { it.copy(selectedPackages = emptySet()) }
        emitSnack("Đã bỏ chọn tất cả ứng dụng.")
    }

    fun clearLogs() {
        VpnRuntimeHub.clearLogs()
    }

    fun consumeSnack() {
        _snackMessage.value = null
    }

    private fun emitSnack(msg: String) {
        _snackMessage.value = msg
    }
}

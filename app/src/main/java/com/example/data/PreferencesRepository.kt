package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.ButtonAccent
import com.example.model.DefaultDesyncButtons
import com.example.model.DesyncButtonItem
import com.example.model.DesyncConfig
import com.example.model.DesyncMode
import com.example.model.DirectionFilter
import com.example.model.JitterAlgorithm
import com.example.model.ProtocolFilter
import com.example.model.SplitTunnelMode
import com.example.model.ThrottlePolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private val Context.desyncDataStore: DataStore<Preferences> by preferencesDataStore(name = "desync_vpn_prefs")

class PreferencesRepository(private val context: Context) {

    private val writeMutex = Mutex()

    private object Keys {
        val ACTIVE_CONFIG = stringPreferencesKey("active_config_json")
        val CUSTOM_BUTTONS = stringPreferencesKey("custom_buttons_json")
        val CORE_3MODES_MIGRATED = booleanPreferencesKey("v3_3modes_migrated_v12")
        val V3_POLICY_MIGRATED_V2 = booleanPreferencesKey("v3_policy_migrated_v2")
        val V4_UPGRADE_MIGRATED = booleanPreferencesKey("desync_v4_upgrade_migrated")
    }

    val globalConfigFlow: Flow<DesyncConfig> = context.desyncDataStore.data.map { prefs ->
        val raw = prefs[Keys.ACTIVE_CONFIG]
        val upgraded = prefs[Keys.V4_UPGRADE_MIGRATED] == true
        val decoded = if (raw.isNullOrBlank()) DesyncConfig() else decodeConfig(raw)
        if (!upgraded && !raw.isNullOrBlank()) {
            // Switch legacy default stackEffects=true to isolated mode once while keeping user settings intact
            decoded.copy(stackEffects = false, anti999Enabled = true)
        } else {
            decoded
        }
    }

    val buttonsFlow: Flow<List<DesyncButtonItem>> = context.desyncDataStore.data.map { prefs ->
        val raw = prefs[Keys.CUSTOM_BUTTONS]
        val policyMigrated = prefs[Keys.V3_POLICY_MIGRATED_V2] == true
        val upgraded = prefs[Keys.V4_UPGRADE_MIGRATED] == true
        val decoded = if (raw.isNullOrBlank()) emptyList() else decodeButtons(raw)
        if (decoded.isEmpty()) {
            DefaultDesyncButtons.createDefaults()
        } else {
            var current = if (!policyMigrated) migrateV3PolicyDefaults(decoded) else decoded
            if (!upgraded) current = migrateV4UpgradeDefaults(current)
            current
        }
    }

    private fun migrateV3PolicyDefaults(buttons: List<DesyncButtonItem>): List<DesyncButtonItem> =
        buttons.map { btn ->
            val cfg = btn.config
            when {
                btn.id == "btn_freeze_v3" &&
                    cfg.mode == DesyncMode.FREEZE_V3 &&
                    cfg.minPacketBytes == 20 &&
                    cfg.maxPacketBytes == 450 &&
                    cfg.strictSizeBounds &&
                    cfg.sizeJitterLo == 10 &&
                    cfg.sizeJitterHi == 50 -> {
                    btn.copy(
                        config = cfg.copy(
                            usePayloadLength = true,
                            strictSizeBounds = false,
                            minPacketBytes = 50,
                            maxPacketBytes = 600,
                            sizeJitterLo = 0,
                            sizeJitterHi = 0
                        )
                    )
                }
                btn.id == "btn_tele_v3" &&
                    cfg.mode == DesyncMode.TELE_V3 &&
                    cfg.minPacketBytes == 25 &&
                    cfg.maxPacketBytes == 65535 -> {
                    btn.copy(
                        config = cfg.copy(
                            usePayloadLength = true,
                            strictSizeBounds = false,
                            minPacketBytes = 50,
                            maxPacketBytes = 600,
                            bypassRxCommonPorts = false,
                            bypassMinPayloadBytes = if (cfg.bypassMinPayloadBytes == 45) 0 else cfg.bypassMinPayloadBytes
                        )
                    )
                }
                else -> btn
            }
        }

    /**
     * One-time upgrade for built-in Freeze V3 (remove restrictive port lock & randomness)
     * and Tele V3 (fix narrow port/heuristic/bidirectional defaults). Never touches Ghost V3.
     */
    private fun migrateV4UpgradeDefaults(buttons: List<DesyncButtonItem>): List<DesyncButtonItem> =
        buttons.map { btn ->
            val cfg = btn.config
            when {
                btn.id == "btn_freeze_v3" && cfg.mode == DesyncMode.FREEZE_V3 -> {
                    val wasLegacyPortLock = cfg.portRangeEnabled && cfg.portMin == 7000 && cfg.portMax == 10000
                    btn.copy(
                        config = cfg.copy(
                            usePayloadLength = true,
                            strictSizeBounds = false,
                            sizeJitterLo = 0,
                            sizeJitterHi = 0,
                            jitterMs = 0,
                            gilbertBurstLoss = false,
                            portRangeEnabled = if (wasLegacyPortLock) false else cfg.portRangeEnabled,
                            bypassRxCommonPorts = false
                        )
                    )
                }
                btn.id == "btn_tele_v3" && cfg.mode == DesyncMode.TELE_V3 -> {
                    val wasLegacyPorts = cfg.portRangeEnabled &&
                        cfg.portMin == 10000 && cfg.portMax == 10030 &&
                        cfg.secondaryPortRangeEnabled && cfg.secondaryPortMin == 20000 && cfg.secondaryPortMax == 20030
                    btn.copy(
                        config = cfg.copy(
                            directionFilter = if (cfg.directionFilter == DirectionFilter.BOTH) DirectionFilter.UPLINK_TX else cfg.directionFilter,
                            portRangeEnabled = if (wasLegacyPorts) false else cfg.portRangeEnabled,
                            secondaryPortRangeEnabled = if (wasLegacyPorts) false else cfg.secondaryPortRangeEnabled,
                            heuristicEnabled = if (wasLegacyPorts && cfg.heuristicByteOffset == 4 && cfg.heuristicThreshold == 15) false else cfg.heuristicEnabled,
                            replayIntervalMs = if (cfg.replayIntervalMs == 10) 8 else cfg.replayIntervalMs
                        )
                    )
                }
                else -> btn
            }
        }

    suspend fun markCore3ModesMigrated() {
        writeMutex.withLock {
            context.desyncDataStore.edit { prefs ->
                prefs[Keys.CORE_3MODES_MIGRATED] = true
                prefs[Keys.V3_POLICY_MIGRATED_V2] = true
                prefs[Keys.V4_UPGRADE_MIGRATED] = true
            }
        }
    }

    suspend fun saveGlobalConfig(config: DesyncConfig) {
        val encoded = encodeConfig(config).toString()
        writeMutex.withLock {
            context.desyncDataStore.edit { prefs ->
                prefs[Keys.V4_UPGRADE_MIGRATED] = true
                prefs[Keys.ACTIVE_CONFIG] = encoded
            }
        }
    }

    suspend fun saveButtons(buttons: List<DesyncButtonItem>) {
        val array = JSONArray()
        buttons.forEach { btn ->
            val obj = JSONObject().apply {
                put("id", btn.id)
                put("name", btn.name)
                put("accent", btn.accent.name)
                put("enabled", btn.enabled)
                put("showFloating", btn.showFloating)
                put("floatX", btn.floatX)
                put("floatY", btn.floatY)
                put("floatSizeDp", btn.floatSizeDp)
                put("floatAlpha", btn.floatAlpha.toDouble())
                put("config", encodeConfig(btn.config))
            }
            array.put(obj)
        }
        val encoded = array.toString()
        writeMutex.withLock {
            context.desyncDataStore.edit { prefs ->
                prefs[Keys.CORE_3MODES_MIGRATED] = true
                prefs[Keys.V3_POLICY_MIGRATED_V2] = true
                prefs[Keys.V4_UPGRADE_MIGRATED] = true
                prefs[Keys.CUSTOM_BUTTONS] = encoded
            }
        }
    }

    private fun encodeConfig(config: DesyncConfig): JSONObject = JSONObject().apply {
        put("enabled", config.enabled)
        put("mode", config.mode.name)
        put("baseDelayMs", config.baseDelayMs)
        put("rxDelayMs", config.rxDelayMs)
        put("jitterMs", config.jitterMs)
        put("jitterAlgorithm", config.jitterAlgorithm.name)
        put("packetLossPercent", config.packetLossPercent)
        put("rxLossPercent", config.rxLossPercent)
        put("gilbertBurstLoss", config.gilbertBurstLoss)
        put("bitrateCapBps", config.bitrateCapBps)
        put("rxBitrateCapBps", config.rxBitrateCapBps)
        put("txPpsCap", config.txPpsCap)
        put("rxPpsCap", config.rxPpsCap)
        put("burstSizeKb", config.burstSizeKb)
        put("throttlePolicy", config.throttlePolicy.name)
        put("bandwidthCapKbps", config.bandwidthCapKbps)
        put("duplicatePercent", config.duplicatePercent)
        put("duplicateCount", config.duplicateCount)
        put("duplicateGapMs", config.duplicateGapMs)
        put("reorderDepth", config.reorderDepth)
        put("protocolFilter", config.protocolFilter.name)
        put("directionFilter", config.directionFilter.name)
        put("minPacketBytes", config.minPacketBytes)
        put("maxPacketBytes", config.maxPacketBytes)
        put("continuousHold", config.continuousHold)
        put("flushOnStop", config.flushOnStop)
        put("lagSwitchDropMode", config.lagSwitchDropMode)
        put("lagSwitchAutoOffMs", config.lagSwitchAutoOffMs)
        put("usePayloadLength", config.usePayloadLength)
        put("strictSizeBounds", config.strictSizeBounds)
        put("sizeJitterLo", config.sizeJitterLo)
        put("sizeJitterHi", config.sizeJitterHi)
        put("portRangeEnabled", config.portRangeEnabled)
        put("portMin", config.portMin)
        put("portMax", config.portMax)
        put("secondaryPortRangeEnabled", config.secondaryPortRangeEnabled)
        put("secondaryPortMin", config.secondaryPortMin)
        put("secondaryPortMax", config.secondaryPortMax)
        put("bypassCommonPorts", config.bypassCommonPorts)
        put("bypassRxCommonPorts", config.bypassRxCommonPorts)
        put("bypassMinPayloadBytes", config.bypassMinPayloadBytes)
        put("shortCircuit", config.shortCircuit)
        put("heuristicEnabled", config.heuristicEnabled)
        put("heuristicByteOffset", config.heuristicByteOffset)
        put("heuristicThreshold", config.heuristicThreshold)
        put("teleMode", config.teleMode)
        put("replayIntervalMs", config.replayIntervalMs)
        put("burstHoldMs", config.burstHoldMs)
        put("burstCooldownMs", config.burstCooldownMs)
        put("anti999Enabled", config.anti999Enabled)
        put("anti999MaxHoldMs", config.anti999MaxHoldMs)
        put("anti999MaxDelayMs", config.anti999MaxDelayMs)
        put("anti999KeepaliveIntervalMs", config.anti999KeepaliveIntervalMs)
        put("anti999RecoveryMs", config.anti999RecoveryMs)
        put("mtu", config.mtu)
        put("dnsServer", config.dnsServer)
        put("bypassLan", config.bypassLan)
        put("manualBurstMs", config.manualBurstMs)
        put("stackEffects", config.stackEffects)
        put("autoClearCache", config.autoClearCache)
        put("autoClearOnToggle", config.autoClearOnToggle)
        put("autoClearCacheIntervalSec", config.autoClearCacheIntervalSec)
        put("splitTunnelMode", config.splitTunnelMode.name)
        val pkgArr = JSONArray()
        config.selectedPackages.forEach { pkgArr.put(it) }
        put("selectedPackages", pkgArr)
    }

    private fun decodeConfig(raw: String): DesyncConfig = runCatching {
        decodeConfigJson(JSONObject(raw))
    }.getOrDefault(DesyncConfig())

    private fun decodeConfigJson(obj: JSONObject): DesyncConfig {
        val packages = mutableSetOf<String>()
        val pkgArr = obj.optJSONArray("selectedPackages")
        if (pkgArr != null) {
            for (i in 0 until pkgArr.length()) {
                val p = pkgArr.optString(i)
                if (p.isNotBlank()) packages.add(p)
            }
        }
        val mode = when (val rawMode = obj.optString("mode")) {
            "FREEZE_V3" -> DesyncMode.FREEZE_V3
            "GHOST_V3" -> DesyncMode.GHOST_V3
            "TELE_V3" -> DesyncMode.TELE_V3
            "FREEZE", "FREEZE_V2", "BURST_FREEZE", "EXTREME_COMBO" -> DesyncMode.FREEZE
            "TELE", "OUT_OF_ORDER", "SPLIT_LAG", "DUPLICATE", "RANDOM_JITTER" -> DesyncMode.TELE
            "LAG_SWITCH", "GHOST", "GHOST_V2", "DROP_ECHO" -> DesyncMode.LAG_SWITCH
            else -> enumValueOrDefault(rawMode, DesyncMode.FREEZE_V3)
        }
        val isFreezeV3 = mode == DesyncMode.FREEZE_V3
        return DesyncConfig(
            enabled = obj.optBoolean("enabled", true),
            mode = mode,
            baseDelayMs = obj.optInt("baseDelayMs", 0),
            rxDelayMs = obj.optInt("rxDelayMs", 0),
            jitterMs = if (isFreezeV3) 0 else obj.optInt("jitterMs", 0),
            jitterAlgorithm = enumValueOrDefault(obj.optString("jitterAlgorithm"), JitterAlgorithm.UNIFORM),
            packetLossPercent = obj.optInt("packetLossPercent", 0),
            rxLossPercent = obj.optInt("rxLossPercent", 0),
            gilbertBurstLoss = if (isFreezeV3) false else obj.optBoolean("gilbertBurstLoss", false),
            bitrateCapBps = obj.optLong("bitrateCapBps", 0L),
            rxBitrateCapBps = obj.optLong("rxBitrateCapBps", 0L),
            txPpsCap = obj.optInt("txPpsCap", 0),
            rxPpsCap = obj.optInt("rxPpsCap", 0),
            burstSizeKb = obj.optInt("burstSizeKb", 16),
            throttlePolicy = enumValueOrDefault(obj.optString("throttlePolicy"), ThrottlePolicy.QUEUE_DELAY),
            bandwidthCapKbps = obj.optInt("bandwidthCapKbps", 0),
            duplicatePercent = obj.optInt("duplicatePercent", 0),
            duplicateCount = obj.optInt("duplicateCount", 2),
            duplicateGapMs = obj.optInt("duplicateGapMs", 18),
            reorderDepth = obj.optInt("reorderDepth", 0),
            protocolFilter = enumValueOrDefault(obj.optString("protocolFilter"), ProtocolFilter.ALL),
            directionFilter = enumValueOrDefault(
                obj.optString("directionFilter"),
                when (mode) {
                    DesyncMode.FREEZE_V3, DesyncMode.FREEZE -> DirectionFilter.DOWNLINK_RX
                    DesyncMode.GHOST_V3, DesyncMode.TELE_V3, DesyncMode.TELE -> DirectionFilter.UPLINK_TX
                    DesyncMode.LAG_SWITCH -> DirectionFilter.BOTH
                }
            ),
            minPacketBytes = obj.optInt("minPacketBytes", 0),
            maxPacketBytes = obj.optInt("maxPacketBytes", 65535),
            continuousHold = obj.optBoolean("continuousHold", true),
            flushOnStop = obj.optBoolean("flushOnStop", true),
            lagSwitchDropMode = obj.optBoolean("lagSwitchDropMode", false),
            lagSwitchAutoOffMs = obj.optInt("lagSwitchAutoOffMs", 0),
            usePayloadLength = obj.optBoolean("usePayloadLength", false),
            strictSizeBounds = if (isFreezeV3) false else obj.optBoolean("strictSizeBounds", false),
            sizeJitterLo = if (isFreezeV3) 0 else obj.optInt("sizeJitterLo", 0),
            sizeJitterHi = if (isFreezeV3) 0 else obj.optInt("sizeJitterHi", 0),
            portRangeEnabled = obj.optBoolean("portRangeEnabled", false),
            portMin = obj.optInt("portMin", 0),
            portMax = obj.optInt("portMax", 65535),
            secondaryPortRangeEnabled = obj.optBoolean("secondaryPortRangeEnabled", false),
            secondaryPortMin = obj.optInt("secondaryPortMin", 0),
            secondaryPortMax = obj.optInt("secondaryPortMax", 65535),
            bypassCommonPorts = obj.optBoolean("bypassCommonPorts", false),
            bypassRxCommonPorts = obj.optBoolean("bypassRxCommonPorts", false),
            bypassMinPayloadBytes = obj.optInt("bypassMinPayloadBytes", 0),
            shortCircuit = obj.optBoolean("shortCircuit", false),
            heuristicEnabled = obj.optBoolean("heuristicEnabled", false),
            heuristicByteOffset = obj.optInt("heuristicByteOffset", 4),
            heuristicThreshold = obj.optInt("heuristicThreshold", 15),
            teleMode = obj.optInt("teleMode", 0),
            replayIntervalMs = obj.optInt("replayIntervalMs", 0),
            burstHoldMs = obj.optInt("burstHoldMs", 1500),
            burstCooldownMs = obj.optInt("burstCooldownMs", 400),
            anti999Enabled = obj.optBoolean("anti999Enabled", true),
            anti999MaxHoldMs = obj.optInt("anti999MaxHoldMs", 3500),
            anti999MaxDelayMs = obj.optInt("anti999MaxDelayMs", 900),
            anti999KeepaliveIntervalMs = obj.optInt("anti999KeepaliveIntervalMs", 1200),
            anti999RecoveryMs = obj.optInt("anti999RecoveryMs", 400),
            mtu = obj.optInt("mtu", 1500),
            dnsServer = obj.optString("dnsServer", "1.1.1.1").ifBlank { "1.1.1.1" },
            bypassLan = obj.optBoolean("bypassLan", true),
            manualBurstMs = obj.optInt("manualBurstMs", 1200),
            stackEffects = obj.optBoolean("stackEffects", false),
            autoClearCache = obj.optBoolean("autoClearCache", true),
            autoClearOnToggle = obj.optBoolean("autoClearOnToggle", true),
            autoClearCacheIntervalSec = obj.optInt("autoClearCacheIntervalSec", 30),
            splitTunnelMode = enumValueOrDefault(obj.optString("splitTunnelMode"), SplitTunnelMode.ALL_APPS),
            selectedPackages = packages
        )
    }

    private fun decodeButtons(raw: String): List<DesyncButtonItem> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val cfgObj = obj.optJSONObject("config") ?: continue
                add(
                    DesyncButtonItem(
                        id = obj.optString("id").ifBlank { "btn_restored_$i" },
                        name = obj.optString("name", "Nút ${i + 1}"),
                        accent = enumValueOrDefault(obj.optString("accent"), ButtonAccent.CYAN),
                        enabled = obj.optBoolean("enabled", false),
                        showFloating = obj.optBoolean("showFloating", false),
                        floatX = obj.optInt("floatX", 48 + i * 28),
                        floatY = obj.optInt("floatY", 360 + i * 160),
                        floatSizeDp = obj.optInt("floatSizeDp", 58).coerceIn(42, 96),
                        floatAlpha = obj.optDouble("floatAlpha", 0.90).toFloat().coerceIn(0.3f, 1.0f),
                        config = decodeConfigJson(cfgObj)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private inline fun <reified T : Enum<T>> enumValueOrDefault(name: String, default: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(default)
}

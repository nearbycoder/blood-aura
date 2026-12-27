package com.bloodaura.core.connectivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Hardware and policy limits for the Aura peripheral hub. */
object BluetoothHubLimits {
    const val MAX_PAIRED_PERIPHERALS: Int = 8
    const val MAX_SIMULTANEOUS_CONNECTIONS: Int = 4
    const val LOW_BATTERY_THRESHOLD_PERCENT: Int = 15
    const val GAMING_MAX_LATENCY_MS: Int = 30
    const val HIGH_LATENCY_WARNING_THRESHOLD_MS: Int = 150
}

/** Usage mode that drives per-mode peripheral auto-connect and audio routing. */
enum class HubMode(
    val label: String,
    val isGaming: Boolean = false,
    val isPrivate: Boolean = false,
) {
    HYPER_GAMING("Hyper Gaming", isGaming = true),
    COMMAND_CENTER("Command Center"),
    MEDIA("Media"),
    AIRPLANE("Airplane", isPrivate = true),
    PUBLIC_PRIVACY("Public Privacy", isPrivate = true),
    STANDBY("Standby"),
}

/** Supported Bluetooth audio codecs with typical end-to-end latency and quality tiers. */
enum class BluetoothCodec(
    val label: String,
    val typicalLatencyMs: Int,
    val qualityRank: Int,
) {
    LE_AUDIO_LC3("LE Audio LC3", 20, 3),
    APTX_ADAPTIVE("aptX Adaptive", 60, 4),
    LDAC("LDAC", 90, 5),
    AAC("AAC", 180, 2),
    SBC("SBC", 220, 1);

    /** True when the codec fits the gaming latency budget (<= 30 ms). */
    val isLowLatency: Boolean
        get() = typicalLatencyMs <= BluetoothHubLimits.GAMING_MAX_LATENCY_MS

    /** True when the codec exceeds the high-latency warning budget (> 150 ms). */
    val isHighLatency: Boolean
        get() = typicalLatencyMs > BluetoothHubLimits.HIGH_LATENCY_WARNING_THRESHOLD_MS

    companion object {
        /** Codecs that satisfy the low-latency gaming budget with default thresholds. */
        val LOW_LATENCY: List<BluetoothCodec> = entries.filter { it.isLowLatency }

        /** Codecs that trigger a gaming latency warning with default thresholds. */
        val HIGH_LATENCY: List<BluetoothCodec> = entries.filter { it.isHighLatency }
    }
}

/** Peripheral classes managed by the hub. */
enum class PeripheralCategory(
    val label: String,
    val supportsAudioRouting: Boolean,
    val defaultAutoConnectModes: Set<HubMode>,
) {
    AUDIO_HEADPHONES(
        label = "Audio Headphones / Earbuds",
        supportsAudioRouting = true,
        defaultAutoConnectModes = setOf(HubMode.MEDIA, HubMode.AIRPLANE, HubMode.PUBLIC_PRIVACY),
    ),
    GAMEPAD(
        label = "Gamepad",
        supportsAudioRouting = false,
        defaultAutoConnectModes = setOf(HubMode.HYPER_GAMING),
    ),
    KEYBOARD(
        label = "Keyboard",
        supportsAudioRouting = false,
        defaultAutoConnectModes = setOf(HubMode.COMMAND_CENTER),
    ),
    MOUSE_TRACKPAD(
        label = "Mouse / Trackpad",
        supportsAudioRouting = false,
        defaultAutoConnectModes = setOf(HubMode.COMMAND_CENTER),
    ),
    SMARTWATCH(
        label = "Smartwatch",
        supportsAudioRouting = false,
        defaultAutoConnectModes = setOf(HubMode.COMMAND_CENTER, HubMode.MEDIA),
    ),
    FITNESS_SENSOR(
        label = "Fitness Sensor",
        supportsAudioRouting = false,
        defaultAutoConnectModes = setOf(HubMode.HYPER_GAMING, HubMode.MEDIA),
    );

    val isAudioCategory: Boolean
        get() = this == AUDIO_HEADPHONES

    companion object {
        fun forWire(raw: String?): PeripheralCategory? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.name.lowercase() == normalized }
        }
    }
}

/**
 * Resolves the default per-mode auto-connect list for a peripheral. LE Audio LC3
 * earbuds additionally auto-wake in Hyper Gaming because they fit the 30 ms budget.
 */
fun defaultAutoConnectModes(category: PeripheralCategory, codec: BluetoothCodec? = null): Set<HubMode> {
    val base = category.defaultAutoConnectModes
    return if (category == PeripheralCategory.AUDIO_HEADPHONES && codec == BluetoothCodec.LE_AUDIO_LC3) {
        base + HubMode.HYPER_GAMING
    } else {
        base
    }
}

/** A paired peripheral known to the hub. */
data class PairedPeripheral(
    val id: String,
    val displayName: String,
    val category: PeripheralCategory,
    val codec: BluetoothCodec? = if (category == PeripheralCategory.AUDIO_HEADPHONES) BluetoothCodec.SBC else null,
    val batteryPercent: Int = 100,
    val supportsNoiseCancellation: Boolean = false,
    val connected: Boolean = false,
    val autoConnectModes: Set<HubMode> = defaultAutoConnectModes(category, codec),
) {
    init {
        require(id.isNotBlank()) { "Peripheral id must not be blank" }
        require(displayName.isNotBlank()) { "Peripheral displayName must not be blank" }
        require(batteryPercent in 0..100) { "Battery percent must be in 0..100" }
        require(category == PeripheralCategory.AUDIO_HEADPHONES || codec == null) {
            "Only audio peripherals may declare an audio codec"
        }
        require(category != PeripheralCategory.AUDIO_HEADPHONES || codec != null) {
            "Audio peripherals must declare a Bluetooth codec"
        }
        require(!supportsNoiseCancellation || category == PeripheralCategory.AUDIO_HEADPHONES) {
            "Only audio peripherals may advertise noise cancellation"
        }
    }

    val isAudioPeripheral: Boolean
        get() = category == PeripheralCategory.AUDIO_HEADPHONES

    val latencyMs: Int?
        get() = codec?.typicalLatencyMs

    val isLowBattery: Boolean
        get() = batteryPercent <= BluetoothHubLimits.LOW_BATTERY_THRESHOLD_PERCENT
}

/** Where system audio is currently rendered. */
enum class AudioRouteTarget {
    BOSE_OPEN_EAR,
    BLUETOOTH_EARBUDS,
}

/** Why the router selected the active target. */
enum class AudioRouteReason(val description: String) {
    GAMING_LOW_LATENCY_BLUETOOTH("Low-latency headphones selected for Hyper Gaming"),
    GAMING_BOSE_OPEN_EAR("Bose Open-Ear Spatial Speakers selected for Hyper Gaming"),
    PRIVACY_NOISE_CANCELLING_EARBUDS("Noise-cancelling Bluetooth earbuds selected for privacy"),
    PRIVACY_EARBUDS("Bluetooth earbuds selected for privacy"),
    BEST_CONNECTED_EARBUDS("Best connected Bluetooth earbuds selected"),
    BOSE_DEFAULT("Bose Open-Ear Spatial Speakers active"),
    NO_EARBUDS_CONNECTED("No Bluetooth earbuds connected; using Bose Open-Ear"),
    MANUAL_OVERRIDE_BOSE("Manual override: Bose Open-Ear Spatial Speakers"),
    MANUAL_OVERRIDE_BLUETOOTH("Manual override: Bluetooth earbuds"),
    FALLBACK_BOSE_ON_DISCONNECT("Earbuds disconnected; fell back to Bose Open-Ear"),
}

/** Structured warning categories emitted by routing and battery monitors. */
enum class HubWarningType {
    HIGH_LATENCY_EARBUDS_IN_GAMING,
    PRIVACY_EARBUDS_WITHOUT_ANC,
    LOW_BATTERY,
    EARBUD_DISCONNECTED_FALLBACK,
}

/** A human-readable warning together with machine-readable context. */
data class HubWarning(
    val type: HubWarningType,
    val message: String,
    val peripheralId: String? = null,
    val codec: BluetoothCodec? = null,
    val latencyMs: Int? = null,
    val batteryPercent: Int? = null,
)

/** Manual audio override pinning either Bose Open-Ear or a specific earbud. */
data class ManualAudioOverride(
    val target: AudioRouteTarget,
    val peripheralId: String? = null,
) {
    init {
        require(target == AudioRouteTarget.BOSE_OPEN_EAR || !peripheralId.isNullOrBlank()) {
            "Bluetooth manual override requires a peripheral id"
        }
    }
}

/** Complete snapshot of the intelligent audio router decision. */
data class AudioRouteDecision(
    val target: AudioRouteTarget = AudioRouteTarget.BOSE_OPEN_EAR,
    val peripheralId: String? = null,
    val codec: BluetoothCodec? = null,
    val latencyMs: Int? = null,
    val boseVolumePercent: Int = 100,
    val bluetoothVolumePercent: Int = 0,
    val reason: AudioRouteReason = AudioRouteReason.BOSE_DEFAULT,
    val warnings: List<HubWarning> = emptyList(),
    val isManualOverride: Boolean = false,
) {
    init {
        require(boseVolumePercent in 0..100) { "Bose volume must be in 0..100" }
        require(bluetoothVolumePercent in 0..100) { "Bluetooth volume must be in 0..100" }
    }

    val isBose: Boolean
        get() = target == AudioRouteTarget.BOSE_OPEN_EAR

    val isBluetooth: Boolean
        get() = target == AudioRouteTarget.BLUETOOTH_EARBUDS

    val isLowLatencyBluetooth: Boolean
        get() = isBluetooth && latencyMs != null &&
            latencyMs <= BluetoothHubLimits.GAMING_MAX_LATENCY_MS
}

/** Configurable hub limits and thresholds. */
data class BluetoothHubConfig(
    val maxPairedPeripherals: Int = BluetoothHubLimits.MAX_PAIRED_PERIPHERALS,
    val maxSimultaneousConnections: Int = BluetoothHubLimits.MAX_SIMULTANEOUS_CONNECTIONS,
    val lowBatteryThresholdPercent: Int = BluetoothHubLimits.LOW_BATTERY_THRESHOLD_PERCENT,
    val gamingMaxLatencyMs: Int = BluetoothHubLimits.GAMING_MAX_LATENCY_MS,
    val highLatencyWarningThresholdMs: Int = BluetoothHubLimits.HIGH_LATENCY_WARNING_THRESHOLD_MS,
) {
    init {
        require(maxPairedPeripherals > 0) { "maxPairedPeripherals must be positive" }
        require(maxSimultaneousConnections > 0) { "maxSimultaneousConnections must be positive" }
        require(maxSimultaneousConnections <= maxPairedPeripherals) {
            "maxSimultaneousConnections cannot exceed maxPairedPeripherals"
        }
        require(lowBatteryThresholdPercent in 0..100) { "lowBatteryThresholdPercent must be in 0..100" }
        require(gamingMaxLatencyMs > 0) { "gamingMaxLatencyMs must be positive" }
        require(highLatencyWarningThresholdMs > 0) { "highLatencyWarningThresholdMs must be positive" }
    }
}

/** Immutable snapshot exposed through [BluetoothPeripheralHub.state]. */
data class BluetoothHubState(
    val peripherals: List<PairedPeripheral> = emptyList(),
    val mode: HubMode = HubMode.COMMAND_CENTER,
    val audioRoute: AudioRouteDecision = AudioRouteDecision(),
    val manualAudioOverride: ManualAudioOverride? = null,
    val fallbackToBose: Boolean = false,
    val warnings: List<HubWarning> = emptyList(),
    val activeConnectionCount: Int = peripherals.count { it.connected },
    val connectedPeripheralIds: Set<String> = peripherals.filter { it.connected }.map { it.id }.toSet(),
    val lowBatteryPeripheralIds: Set<String> = peripherals
        .filter { it.batteryPercent <= BluetoothHubLimits.LOW_BATTERY_THRESHOLD_PERCENT }
        .map { it.id }
        .toSet(),
    val maxPairedPeripherals: Int = BluetoothHubLimits.MAX_PAIRED_PERIPHERALS,
    val maxSimultaneousConnections: Int = BluetoothHubLimits.MAX_SIMULTANEOUS_CONNECTIONS,
) {
    val pairedCount: Int
        get() = peripherals.size

    val activeConnections: Int
        get() = activeConnectionCount

    val connectedPeripherals: List<PairedPeripheral>
        get() = peripherals.filter { it.connected }

    val lowBatteryPeripherals: List<PairedPeripheral>
        get() = peripherals.filter { it.id in lowBatteryPeripheralIds }

    val hasLowBattery: Boolean
        get() = lowBatteryPeripheralIds.isNotEmpty()

    val remainingConnectionSlots: Int
        get() = (maxSimultaneousConnections - activeConnectionCount).coerceAtLeast(0)

    val remainingPairingSlots: Int
        get() = (maxPairedPeripherals - pairedCount).coerceAtLeast(0)

    val activeAudioPeripheral: PairedPeripheral?
        get() = audioRoute.peripheralId?.let(::peripheral)

    fun peripheral(id: String): PairedPeripheral? = peripherals.firstOrNull { it.id == id }

    fun connectedPeripherals(category: PeripheralCategory): List<PairedPeripheral> =
        peripherals.filter { it.connected && it.category == category }

    fun isConnected(id: String): Boolean = peripherals.any { it.id == id && it.connected }

    fun hasWarning(type: HubWarningType): Boolean = warnings.any { it.type == type }

    fun warningsOfType(type: HubWarningType): List<HubWarning> = warnings.filter { it.type == type }
}

/** Outcomes of connect/disconnect requests. */
enum class ConnectionResult {
    CONNECTED,
    DISCONNECTED,
    ALREADY_CONNECTED,
    NOT_CONNECTED,
    NOT_PAIRED,
    CAPACITY_REACHED,
}

/**
 * Pure audio routing policy. Chooses between the built-in Bose Open-Ear Spatial
 * Speakers and connected Bluetooth earbuds based on mode, codec latency and ANC.
 */
object AudioRoutePolicy {

    /**
     * Selects the best connected audio peripheral for a mode (used for manual
     * overrides and auto routing). Returns null when none are connected.
     */
    fun selectBestEarbuds(
        connectedAudio: List<PairedPeripheral>,
        mode: HubMode,
        config: BluetoothHubConfig = BluetoothHubConfig(),
    ): PairedPeripheral? {
        val candidates = connectedAudio.filter { it.connected && it.isAudioPeripheral }
        if (candidates.isEmpty()) return null
        if (mode.isGaming) {
            val lowLatency = candidates.filter {
                (it.codec?.typicalLatencyMs ?: Int.MAX_VALUE) <= config.gamingMaxLatencyMs
            }
            if (lowLatency.isNotEmpty()) {
                return lowLatency.sortedWith(
                    compareBy<PairedPeripheral> { it.codec?.typicalLatencyMs ?: Int.MAX_VALUE }
                        .thenByDescending { it.batteryPercent }
                        .thenBy { it.id },
                ).first()
            }
        }
        if (mode.isPrivate) {
            return candidates.sortedWith(
                compareByDescending<PairedPeripheral> { it.supportsNoiseCancellation }
                    .thenByDescending { it.codec?.qualityRank ?: 0 }
                    .thenByDescending { it.batteryPercent }
                    .thenBy { it.id },
            ).first()
        }
        return candidates.sortedWith(
            compareByDescending<PairedPeripheral> { it.codec?.qualityRank ?: 0 }
                .thenByDescending { it.batteryPercent }
                .thenBy { it.id },
        ).first()
    }

    /** Evaluates the full routing decision for the supplied peripherals and mode. */
    fun evaluate(
        peripherals: List<PairedPeripheral>,
        mode: HubMode,
        manualOverride: ManualAudioOverride? = null,
        config: BluetoothHubConfig = BluetoothHubConfig(),
    ): AudioRouteDecision {
        val connectedAudio = peripherals.filter { it.connected && it.isAudioPeripheral }
        val gamingHighLatencyWarnings = if (mode.isGaming) {
            connectedAudio
                .filter { (it.codec?.typicalLatencyMs ?: 0) > config.highLatencyWarningThresholdMs }
                .map { peripheral ->
                    val codec = peripheral.codec!!
                    HubWarning(
                        type = HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING,
                        message = "${peripheral.displayName} (${codec.label}, ~${codec.typicalLatencyMs} ms) " +
                            "exceeds the ${config.highLatencyWarningThresholdMs} ms gaming latency budget.",
                        peripheralId = peripheral.id,
                        codec = codec,
                        latencyMs = codec.typicalLatencyMs,
                    )
                }
        } else {
            emptyList()
        }

        fun boseDecision(
            reason: AudioRouteReason,
            warnings: List<HubWarning> = gamingHighLatencyWarnings,
            isManualOverride: Boolean = false,
        ): AudioRouteDecision = AudioRouteDecision(
            target = AudioRouteTarget.BOSE_OPEN_EAR,
            peripheralId = null,
            codec = null,
            latencyMs = null,
            boseVolumePercent = 100,
            bluetoothVolumePercent = 0,
            reason = reason,
            warnings = warnings.distinct(),
            isManualOverride = isManualOverride,
        )

        fun bluetoothDecision(
            peripheral: PairedPeripheral,
            reason: AudioRouteReason,
            isManualOverride: Boolean,
            warnings: List<HubWarning>,
        ): AudioRouteDecision = AudioRouteDecision(
            target = AudioRouteTarget.BLUETOOTH_EARBUDS,
            peripheralId = peripheral.id,
            codec = peripheral.codec,
            latencyMs = peripheral.codec?.typicalLatencyMs,
            boseVolumePercent = 0,
            bluetoothVolumePercent = 100,
            reason = reason,
            warnings = warnings.distinct(),
            isManualOverride = isManualOverride,
        )

        if (manualOverride != null) {
            if (manualOverride.target == AudioRouteTarget.BOSE_OPEN_EAR) {
                return boseDecision(
                    reason = AudioRouteReason.MANUAL_OVERRIDE_BOSE,
                    isManualOverride = true,
                )
            }
            val pinned = manualOverride.peripheralId?.let { id ->
                connectedAudio.firstOrNull { it.id == id }
            } ?: selectBestEarbuds(connectedAudio, mode, config)
            if (pinned == null) {
                return boseDecision(
                    reason = AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT,
                    warnings = gamingHighLatencyWarnings,
                )
            }
            val warnings = buildList {
                addAll(gamingHighLatencyWarnings)
                if (mode.isPrivate && !pinned.supportsNoiseCancellation) {
                    add(privacyAncWarning(pinned))
                }
            }
            return bluetoothDecision(
                peripheral = pinned,
                reason = AudioRouteReason.MANUAL_OVERRIDE_BLUETOOTH,
                isManualOverride = true,
                warnings = warnings,
            )
        }

        if (mode.isGaming) {
            val lowLatency = connectedAudio.filter {
                (it.codec?.typicalLatencyMs ?: Int.MAX_VALUE) <= config.gamingMaxLatencyMs
            }
            if (lowLatency.isNotEmpty()) {
                val selected = lowLatency.sortedWith(
                    compareBy<PairedPeripheral> { it.codec?.typicalLatencyMs ?: Int.MAX_VALUE }
                        .thenByDescending { it.batteryPercent }
                        .thenBy { it.id },
                ).first()
                return bluetoothDecision(
                    peripheral = selected,
                    reason = AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH,
                    isManualOverride = false,
                    warnings = gamingHighLatencyWarnings,
                )
            }
            return boseDecision(
                reason = AudioRouteReason.GAMING_BOSE_OPEN_EAR,
                warnings = gamingHighLatencyWarnings,
            )
        }

        if (mode.isPrivate) {
            if (connectedAudio.isEmpty()) {
                return boseDecision(reason = AudioRouteReason.NO_EARBUDS_CONNECTED, warnings = emptyList())
            }
            val selected = selectBestEarbuds(connectedAudio, mode, config)!!
            val warnings = if (selected.supportsNoiseCancellation) {
                emptyList()
            } else {
                listOf(privacyAncWarning(selected))
            }
            return bluetoothDecision(
                peripheral = selected,
                reason = if (selected.supportsNoiseCancellation) {
                    AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS
                } else {
                    AudioRouteReason.PRIVACY_EARBUDS
                },
                isManualOverride = false,
                warnings = warnings,
            )
        }

        if (connectedAudio.isEmpty()) {
            return boseDecision(reason = AudioRouteReason.BOSE_DEFAULT, warnings = emptyList())
        }
        val selected = selectBestEarbuds(connectedAudio, mode, config)!!
        return bluetoothDecision(
            peripheral = selected,
            reason = AudioRouteReason.BEST_CONNECTED_EARBUDS,
            isManualOverride = false,
            warnings = emptyList(),
        )
    }

    private fun privacyAncWarning(peripheral: PairedPeripheral): HubWarning = HubWarning(
        type = HubWarningType.PRIVACY_EARBUDS_WITHOUT_ANC,
        message = "${peripheral.displayName} does not support active noise cancellation.",
        peripheralId = peripheral.id,
        codec = peripheral.codec,
        latencyMs = peripheral.codec?.typicalLatencyMs,
    )
}

/**
 * Multi-device Bluetooth audio and peripheral auto-switcher for XREAL Aura.
 *
 * Tracks up to [BluetoothHubLimits.MAX_PAIRED_PERIPHERALS] paired devices and
 * [BluetoothHubLimits.MAX_SIMULTANEOUS_CONNECTIONS] simultaneous connections,
 * auto-connects per-mode peripherals, monitors battery warnings and routes
 * audio between the Bose Open-Ear Spatial Speakers and Bluetooth earbuds with
 * instant manual override and Bose fallback on disconnect.
 */
class BluetoothPeripheralHub(
    val config: BluetoothHubConfig = BluetoothHubConfig(),
) {
    private val lock = Any()
    private val peripherals = mutableListOf<PairedPeripheral>()
    private var mode: HubMode = HubMode.COMMAND_CENTER
    private var manualOverride: ManualAudioOverride? = null
    private var fallbackToBose: Boolean = false

    private val _state = MutableStateFlow(buildStateLocked())
    val state: StateFlow<BluetoothHubState> = _state

    /** Synchronous accessor for the latest snapshot. */
    val currentState: BluetoothHubState
        get() = _state.value

    /** Pairs a new peripheral. Rejects duplicate ids and over-capacity requests. */
    fun pair(peripheral: PairedPeripheral): Boolean {
        return synchronized(lock) {
            if (peripherals.any { it.id == peripheral.id }) return@synchronized false
            if (peripherals.size >= config.maxPairedPeripherals) return@synchronized false
            peripherals.add(peripheral.copy(connected = false))
            publishLocked()
            true
        }
    }

    /** Removes a paired peripheral, falling back to Bose if it was routing audio. */
    fun unpair(id: String): Boolean {
        return synchronized(lock) {
            val index = peripherals.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized false
            val previousRoute = _state.value.audioRoute
            val removed = peripherals.removeAt(index)
            if (removed.connected && removed.isAudioPeripheral) {
                handleAudioLossLocked(removed.id, previousRoute)
            }
            publishLocked()
            true
        }
    }

    /** Connects a paired peripheral if capacity allows. */
    fun connect(id: String): ConnectionResult {
        return synchronized(lock) {
            val index = peripherals.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized ConnectionResult.NOT_PAIRED
            val peripheral = peripherals[index]
            if (peripheral.connected) return@synchronized ConnectionResult.ALREADY_CONNECTED
            if (peripherals.count { it.connected } >= config.maxSimultaneousConnections) {
                return@synchronized ConnectionResult.CAPACITY_REACHED
            }
            peripherals[index] = peripheral.copy(connected = true)
            if (peripheral.isAudioPeripheral) {
                fallbackToBose = false
            }
            publishLocked()
            ConnectionResult.CONNECTED
        }
    }

    /** Disconnects a paired peripheral, triggering Bose fallback on routed audio loss. */
    fun disconnect(id: String): ConnectionResult {
        return synchronized(lock) {
            val index = peripherals.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized ConnectionResult.NOT_PAIRED
            val peripheral = peripherals[index]
            if (!peripheral.connected) return@synchronized ConnectionResult.NOT_CONNECTED
            val previousRoute = _state.value.audioRoute
            peripherals[index] = peripheral.copy(connected = false)
            if (peripheral.isAudioPeripheral) {
                handleAudioLossLocked(peripheral.id, previousRoute)
            }
            publishLocked()
            ConnectionResult.DISCONNECTED
        }
    }

    /** Disconnects all active peripherals and returns how many were disconnected. */
    fun disconnectAll(): Int {
        return synchronized(lock) {
            val previousRoute = _state.value.audioRoute
            val active = peripherals.filter { it.connected }
            if (active.isEmpty()) return@synchronized 0
            for (index in peripherals.indices) {
                if (peripherals[index].connected) {
                    peripherals[index] = peripherals[index].copy(connected = false)
                }
            }
            active.filter { it.isAudioPeripheral }.forEach { lost ->
                handleAudioLossLocked(lost.id, previousRoute)
            }
            publishLocked()
            active.size
        }
    }

    /** Switches mode and auto-connects peripherals whose auto-connect list includes it. */
    fun applyMode(newMode: HubMode): List<String> {
        return synchronized(lock) {
            mode = newMode
            fallbackToBose = false
            val matching = peripherals
                .mapIndexed { index, peripheral -> index to peripheral }
                .filter { (_, peripheral) -> !peripheral.connected && newMode in peripheral.autoConnectModes }
                .sortedWith(
                    compareBy<Pair<Int, PairedPeripheral>> { it.second.category.ordinal }
                        .thenBy { it.first },
                )
            val newlyConnected = mutableListOf<String>()
            for ((index, peripheral) in matching) {
                if (peripherals.count { it.connected } >= config.maxSimultaneousConnections) break
                peripherals[index] = peripherals[index].copy(connected = true)
                newlyConnected.add(peripheral.id)
            }
            publishLocked()
            newlyConnected
        }
    }

    /** Alias for [applyMode] matching UI terminology. */
    fun setMode(newMode: HubMode): List<String> = applyMode(newMode)

    /** Updates a peripheral's battery percentage and re-evaluates low-battery warnings. */
    fun updateBatteryLevel(id: String, percent: Int): Boolean {
        require(percent in 0..100) { "Battery percent must be in 0..100" }
        return synchronized(lock) {
            val index = peripherals.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized false
            peripherals[index] = peripherals[index].copy(batteryPercent = percent)
            publishLocked()
            true
        }
    }

    /** Updates the negotiated audio codec for a paired audio peripheral. */
    fun updateCodec(id: String, codec: BluetoothCodec): Boolean {
        return synchronized(lock) {
            val index = peripherals.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized false
            val peripheral = peripherals[index]
            if (!peripheral.isAudioPeripheral) return@synchronized false
            peripherals[index] = peripheral.copy(codec = codec)
            publishLocked()
            true
        }
    }

    /**
     * Pins audio to Bose Open-Ear or to a connected Bluetooth peripheral.
     * For Bluetooth with a null [peripheralId], the best connected earbud is pinned.
     */
    fun overrideAudioRoute(
        target: AudioRouteTarget,
        peripheralId: String? = null,
    ): Boolean {
        return synchronized(lock) {
            when (target) {
                AudioRouteTarget.BOSE_OPEN_EAR -> {
                    manualOverride = ManualAudioOverride(AudioRouteTarget.BOSE_OPEN_EAR, null)
                    fallbackToBose = false
                    publishLocked()
                    true
                }
                AudioRouteTarget.BLUETOOTH_EARBUDS -> {
                    val connectedAudio = peripherals.filter { it.connected && it.isAudioPeripheral }
                    if (connectedAudio.isEmpty()) return@synchronized false
                    val resolved = if (peripheralId != null) {
                        connectedAudio.firstOrNull { it.id == peripheralId }
                    } else {
                        AudioRoutePolicy.selectBestEarbuds(connectedAudio, mode, config)
                    } ?: return@synchronized false
                    manualOverride = ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS, resolved.id)
                    fallbackToBose = false
                    publishLocked()
                    true
                }
            }
        }
    }

    /** Clears any manual override and fallback lock, returning to automatic routing. */
    fun clearAudioOverride() {
        synchronized(lock) {
            manualOverride = null
            fallbackToBose = false
            publishLocked()
        }
    }

    /** Returns a paired peripheral snapshot by id. */
    fun peripheral(id: String): PairedPeripheral? = _state.value.peripheral(id)

    private fun handleAudioLossLocked(lostId: String, previousRoute: AudioRouteDecision) {
        val manualBluetooth = manualOverride?.target == AudioRouteTarget.BLUETOOTH_EARBUDS
        val manualPinnedToLost = manualBluetooth && manualOverride?.peripheralId == lostId
        val manualImplicitLost = manualBluetooth && manualOverride?.peripheralId == null &&
            previousRoute.target == AudioRouteTarget.BLUETOOTH_EARBUDS &&
            previousRoute.peripheralId == lostId
        val routedLost = previousRoute.target == AudioRouteTarget.BLUETOOTH_EARBUDS &&
            previousRoute.peripheralId == lostId
        if (manualPinnedToLost || manualImplicitLost) {
            manualOverride = null
        }
        if (routedLost || manualPinnedToLost || manualImplicitLost) {
            fallbackToBose = true
        }
    }

    private fun buildStateLocked(): BluetoothHubState {
        val decision = computeDecisionLocked()
        val lowBattery = peripherals.filter {
            it.batteryPercent <= config.lowBatteryThresholdPercent
        }
        val lowBatteryWarnings = lowBattery.map { peripheral ->
            HubWarning(
                type = HubWarningType.LOW_BATTERY,
                message = "${peripheral.displayName} battery is low (${peripheral.batteryPercent}%).",
                peripheralId = peripheral.id,
                batteryPercent = peripheral.batteryPercent,
            )
        }
        val warnings = buildList {
            addAll(decision.warnings)
            addAll(lowBatteryWarnings)
            if (fallbackToBose) {
                add(
                    HubWarning(
                        type = HubWarningType.EARBUD_DISCONNECTED_FALLBACK,
                        message = "Bluetooth earbuds disconnected; fell back to Bose Open-Ear Spatial Speakers.",
                    ),
                )
            }
        }.distinct()
        return BluetoothHubState(
            peripherals = peripherals.toList(),
            mode = mode,
            audioRoute = decision,
            manualAudioOverride = manualOverride,
            fallbackToBose = fallbackToBose,
            warnings = warnings,
            activeConnectionCount = peripherals.count { it.connected },
            connectedPeripheralIds = peripherals.filter { it.connected }.map { it.id }.toSet(),
            lowBatteryPeripheralIds = lowBattery.map { it.id }.toSet(),
            maxPairedPeripherals = config.maxPairedPeripherals,
            maxSimultaneousConnections = config.maxSimultaneousConnections,
        )
    }

    private fun computeDecisionLocked(): AudioRouteDecision {
        val base = AudioRoutePolicy.evaluate(
            peripherals = peripherals.toList(),
            mode = mode,
            manualOverride = manualOverride,
            config = config,
        )
        if (fallbackToBose && manualOverride == null) {
            return base.copy(
                target = AudioRouteTarget.BOSE_OPEN_EAR,
                peripheralId = null,
                codec = null,
                latencyMs = null,
                boseVolumePercent = 100,
                bluetoothVolumePercent = 0,
                reason = AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT,
                warnings = base.warnings.filter {
                    it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING
                },
                isManualOverride = false,
            )
        }
        return base
    }

    private fun publishLocked() {
        _state.value = buildStateLocked()
    }
}

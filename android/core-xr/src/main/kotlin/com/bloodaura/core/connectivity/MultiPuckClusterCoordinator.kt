package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// ── Roles & wire enums ──────────────────────────────────────────────────────

/** Role of a headset inside a local multi-puck demo or classroom cluster. */
@Serializable
enum class ClusterRole {
    /** The single authoritative headset that issues synchronized broadcasts. */
    HOST,

    /** A headset that receives broadcasts and reports heartbeat / battery / thermal. */
    FOLLOWER,
}

/** Synchronized broadcast commands fanned out from the host to online followers. */
@Serializable
enum class ClusterBroadcastType {
    /** Loads the same Blood XR world on every follower. */
    SYNC_WORLD,

    /** Switches every follower to the same [AuraMode]. */
    SYNC_MODE,

    /** Sets the electrochromic dimming level (and optional auto flag) fleet-wide. */
    SYNC_DIMMING,

    /** Locks or unlocks kiosk mode for classroom / showcase deployments. */
    KIOSK_LOCK,
}

/** Convenience aliases used by some call sites. */
typealias BroadcastCommandType = ClusterBroadcastType
typealias ClusterCommandType = ClusterBroadcastType

/**
 * Android-style thermal pressure reported by a headset's battery/SoC sensors.
 * [severity] orders the states; [UNKNOWN] is excluded from ordering and
 * aggregate maximums.
 */
@Serializable
enum class ClusterThermalStatus(val severity: Int) {
    UNKNOWN(-1),
    NOMINAL(0),
    LIGHT(1),
    MODERATE(2),
    SEVERE(3),
    CRITICAL(4),
    EMERGENCY(5),
    SHUTDOWN(6);

    /** True when the headset is at or above [MODERATE] thermal throttling. */
    val isThrottled: Boolean get() = severity >= MODERATE.severity

    /** True when the headset is at or above [CRITICAL] thermal pressure. */
    val isCriticalOrWorse: Boolean get() = severity >= CRITICAL.severity

    companion object {
        /** Highest known status (ignores [UNKNOWN]); returns null when none are known. */
        fun highest(statuses: Iterable<ClusterThermalStatus>): ClusterThermalStatus? =
            statuses.filter { it != UNKNOWN }.maxByOrNull { it.severity }
    }
}

// ── Serializable models ─────────────────────────────────────────────────────

/**
 * One XREAL Aura headset's presence, role, last-applied experience state and
 * telemetry. All fields are present in [ClusterFleetSnapshot].
 */
@Serializable
data class ClusterMemberSnapshot(
    val deviceId: String,
    val displayName: String,
    val lanAddress: String,
    val role: ClusterRole,
    val isOnline: Boolean,
    val joinedAtMs: Long,
    val lastHeartbeatAtMs: Long,
    val offlineSinceMs: Long? = null,
    val heartbeatCount: Long = 0,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val batteryTemperatureC: Double? = null,
    val thermalStatus: ClusterThermalStatus = ClusterThermalStatus.UNKNOWN,
    val activeMode: AuraMode? = null,
    val dimmingLevel: Int? = null,
    val dimmingAuto: Boolean = false,
    val kioskLocked: Boolean = false,
    val activeWorldId: String? = null,
    val lastAppliedCommandSequence: Long = 0,
    val pendingCommandCount: Int = 0,
)

/**
 * A versioned, host-issued broadcast command. Payload fields are validated
 * against [type] by [validate].
 */
@Serializable
data class ClusterBroadcastCommand(
    val commandId: String,
    val sequence: Long,
    val type: ClusterBroadcastType,
    val issuedByDeviceId: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long? = null,
    val worldId: String? = null,
    val worldUrl: String? = null,
    val mode: AuraMode? = null,
    val dimmingLevel: Int? = null,
    val dimmingAuto: Boolean = false,
    val kioskLocked: Boolean? = null,
) {
    /** True when this command has a coherent payload for its [type]. */
    fun isValid(): Boolean = runCatching { validate() }.isSuccess

    /**
     * Throws [IllegalArgumentException] when metadata or payload do not match
     * [type]. Unrelated payload fields are rejected so a command can never be
     * interpreted differently by two headsets.
     */
    fun validate() {
        require(commandId.isNotBlank()) { "commandId must not be blank" }
        require(sequence > 0L) { "sequence must be positive" }
        require(issuedByDeviceId.isNotBlank()) { "issuedByDeviceId must not be blank" }
        require(issuedAtMs >= 0L) { "issuedAtMs must not be negative" }
        if (expiresAtMs != null) {
            require(expiresAtMs >= issuedAtMs) { "expiresAtMs must not precede issuedAtMs" }
        }
        when (type) {
            ClusterBroadcastType.SYNC_WORLD -> validateSyncWorld()
            ClusterBroadcastType.SYNC_MODE -> {
                require(worldId == null && worldUrl == null) {
                    "SYNC_MODE must not carry a world payload"
                }
                require(mode != null) { "SYNC_MODE requires a mode" }
                require(dimmingLevel == null && !dimmingAuto) {
                    "SYNC_MODE must not carry a dimming payload"
                }
                require(kioskLocked == null) { "SYNC_MODE must not carry kioskLocked" }
            }

            ClusterBroadcastType.SYNC_DIMMING -> {
                require(worldId == null && worldUrl == null) {
                    "SYNC_DIMMING must not carry a world payload"
                }
                require(mode == null) { "SYNC_DIMMING must not carry a mode" }
                val level = dimmingLevel
                require(level != null) { "SYNC_DIMMING requires dimmingLevel" }
                require(level in MultiPuckClusterCoordinator.MIN_DIMMING_LEVEL..MultiPuckClusterCoordinator.MAX_DIMMING_LEVEL) {
                    "dimmingLevel must be in ${MultiPuckClusterCoordinator.MIN_DIMMING_LEVEL}..${MultiPuckClusterCoordinator.MAX_DIMMING_LEVEL}"
                }
                require(kioskLocked == null) { "SYNC_DIMMING must not carry kioskLocked" }
            }

            ClusterBroadcastType.KIOSK_LOCK -> {
                require(worldId == null && worldUrl == null) {
                    "KIOSK_LOCK must not carry a world payload"
                }
                require(mode == null) { "KIOSK_LOCK must not carry a mode" }
                require(dimmingLevel == null && !dimmingAuto) {
                    "KIOSK_LOCK must not carry a dimming payload"
                }
                require(kioskLocked != null) { "KIOSK_LOCK requires kioskLocked" }
            }
        }
    }

    private fun validateSyncWorld() {
        val id = worldId
        require(!id.isNullOrBlank()) { "SYNC_WORLD requires a worldId" }
        require(id.length <= MultiPuckClusterCoordinator.MAX_WORLD_ID_LENGTH) {
            "worldId is too long"
        }
        require(id == id.trim() && id.none { it.isISOControl() }) {
            "worldId must be a clean identifier"
        }
        if (worldUrl != null) {
            require(worldUrl.isNotBlank()) { "worldUrl must not be blank when provided" }
            require(worldUrl.length <= MultiPuckClusterCoordinator.MAX_WORLD_URL_LENGTH) {
                "worldUrl is too long"
            }
            require(worldUrl == worldUrl.trim() && worldUrl.none { it.isWhitespace() || it.isISOControl() }) {
                "worldUrl must not contain whitespace or control characters"
            }
        }
        require(mode == null) { "SYNC_WORLD must not carry a mode" }
        require(dimmingLevel == null && !dimmingAuto) {
            "SYNC_WORLD must not carry a dimming payload"
        }
        require(kioskLocked == null) { "SYNC_WORLD must not carry kioskLocked" }
    }
}

/** Result of fanning a command out to the currently online followers. */
@Serializable
data class ClusterBroadcastReceipt(
    val command: ClusterBroadcastCommand,
    val deliveredDeviceIds: List<String> = emptyList(),
    val skippedOfflineDeviceIds: List<String> = emptyList(),
) {
    val deliveredCount: Int get() = deliveredDeviceIds.size
    val skippedOfflineCount: Int get() = skippedOfflineDeviceIds.size
    val totalFollowerCount: Int get() = deliveredCount + skippedOfflineCount
    val wasDeliveredToAnyTarget: Boolean get() = deliveredDeviceIds.isNotEmpty()
}

/** Fleet-wide battery roll-up over online headsets with a reported percentage. */
@Serializable
data class FleetBatteryRollup(
    val reportingCount: Int = 0,
    val averagePercent: Double? = null,
    val minPercent: Int? = null,
    val maxPercent: Int? = null,
    val lowBatteryCount: Int = 0,
    val criticalBatteryCount: Int = 0,
    val chargingCount: Int = 0,
) {
    val hasLowBattery: Boolean get() = lowBatteryCount > 0
    val hasCriticalBattery: Boolean get() = criticalBatteryCount > 0
}

/** Fleet-wide thermal roll-up over all online headsets. */
@Serializable
data class FleetThermalRollup(
    /** Number of online headsets included (each has a thermal status, possibly [ClusterThermalStatus.UNKNOWN]). */
    val reportingCount: Int = 0,
    val nominalCount: Int = 0,
    val lightCount: Int = 0,
    val moderateCount: Int = 0,
    val severeCount: Int = 0,
    val criticalCount: Int = 0,
    val emergencyCount: Int = 0,
    val shutdownCount: Int = 0,
    val unknownCount: Int = 0,
    val throttledCount: Int = 0,
    val criticalOrWorseCount: Int = 0,
    val temperatureReportingCount: Int = 0,
    val averageTemperatureC: Double? = null,
    val maxTemperatureC: Double? = null,
    val highestStatus: ClusterThermalStatus? = null,
    val statusCounts: Map<ClusterThermalStatus, Int> = emptyMap(),
) {
    /** Number of online headsets with a known (non-[ClusterThermalStatus.UNKNOWN]) status. */
    val knownStatusCount: Int get() = reportingCount - unknownCount
    val hasThrottling: Boolean get() = throttledCount > 0
    val hasCriticalThermalPressure: Boolean get() = criticalOrWorseCount > 0
}

/**
 * Complete, serializable view of the multi-puck fleet at a point in time.
 * [members] carries per-headset battery/thermal readings while [batteryRollup]
 * and [thermalRollup] aggregate the fleet.
 *
 * Battery averages and low-battery counters only include online headsets with
 * a reported battery percentage; offline headsets keep their last known
 * telemetry in [members] but are excluded from fleet aggregates. Thermal
 * averages likewise only include online headsets that reported a temperature.
 */
@Serializable
data class ClusterFleetSnapshot(
    val clusterId: String,
    val generatedAtMs: Long,
    val hostDeviceId: String? = null,
    val maxMembers: Int,
    val memberCount: Int,
    val onlineCount: Int,
    val offlineCount: Int,
    val hostCount: Int,
    val followerCount: Int,
    val kioskLockedCount: Int,
    val totalPendingCommandCount: Int,
    val lastCommandSequence: Long,
    val members: List<ClusterMemberSnapshot>,
    val batteryRollup: FleetBatteryRollup,
    val thermalRollup: FleetThermalRollup,
) {
    val hasHost: Boolean get() = hostDeviceId != null
    val isFleetFullyOnline: Boolean get() = memberCount > 0 && offlineCount == 0
    val averageBatteryPercent: Double? get() = batteryRollup.averagePercent
    val minBatteryPercent: Int? get() = batteryRollup.minPercent
    val maxBatteryPercent: Int? get() = batteryRollup.maxPercent
    val lowBatteryCount: Int get() = batteryRollup.lowBatteryCount
    val criticalBatteryCount: Int get() = batteryRollup.criticalBatteryCount
    val chargingCount: Int get() = batteryRollup.chargingCount
    val throttledThermalCount: Int get() = thermalRollup.throttledCount
    val criticalThermalCount: Int get() = thermalRollup.criticalOrWorseCount
    val averageBatteryTemperatureC: Double? get() = thermalRollup.averageTemperatureC
    val maxBatteryTemperatureC: Double? get() = thermalRollup.maxTemperatureC
    val highestThermalStatus: ClusterThermalStatus? get() = thermalRollup.highestStatus

    /** Looks up one headset in this snapshot. */
    fun member(deviceId: String): ClusterMemberSnapshot? =
        members.firstOrNull { it.deviceId == deviceId }
}

/**
 * Coordinates up to [MAX_HEADSETS] (16) XREAL Aura headsets on a single
 * RFC-1918 local Wi-Fi LAN for synchronized demos, classrooms and multiplayer
 * showcases.
 *
 * Core behaviors:
 *  - Host/follower role assignment with a single authoritative host. Only the
 *    online host can broadcast; host transfer is explicit.
 *  - Synchronized broadcasts ([broadcastSyncWorld], [broadcastSyncMode],
 *    [broadcastSyncDimming], [broadcastKioskLock]) fan out to online followers,
 *    skip offline ones, and wait in each target's pending queue until
 *    [acknowledgeCommand] applies them (idempotently, with a TTL).
 *  - Heartbeat liveness with automatic offline marking once a member's
 *    heartbeat is strictly older than [heartbeatTimeoutMs]. Every
 *    snapshot/query/mutation re-evaluates liveness before reporting.
 *  - Fleet battery/thermal roll-ups exposed through [fleetSnapshot],
 *    [snapshot] and the serializable [ClusterFleetSnapshot].
 *  - RFC-1918 LAN enforcement via the shared [LanPeerGuard] (10/8, 172.16/12,
 *    192.168/16 plus loopback 127.0.0.1 for single-device tests).
 *
 * @param clusterId stable identifier for the demo/classroom cluster.
 * @param localDeviceId device ID of the headset running this coordinator.
 * @param now injectable clock in epoch milliseconds (defaults to wall clock).
 * @param maxMembers maximum registered members, capped at [MAX_HEADSETS].
 * @param heartbeatTimeoutMs lease duration before a silent member goes offline.
 * @param commandTtlMs broadcast command validity window from issue time.
 * @param commandHistoryLimit number of recent commands retained for auditing.
 */
class MultiPuckClusterCoordinator(
    clusterId: String,
    localDeviceId: String,
    private val now: () -> Long = System::currentTimeMillis,
    maxMembers: Int = MAX_HEADSETS,
    val heartbeatTimeoutMs: Long = DEFAULT_HEARTBEAT_TIMEOUT_MS,
    val commandTtlMs: Long = DEFAULT_COMMAND_TTL_MS,
    val commandHistoryLimit: Int = DEFAULT_COMMAND_HISTORY_LIMIT,
) {
    /** Trimmed cluster identifier. */
    val clusterId: String = clusterId.trim()

    /** Trimmed local device identifier. */
    val localDeviceId: String = localDeviceId.trim()

    /** Maximum number of registered headsets, never more than [MAX_HEADSETS]. */
    val maxMembers: Int = maxMembers

    private val members = LinkedHashMap<String, MutableMember>()
    private val commandHistory = ArrayDeque<ClusterBroadcastCommand>()
    private var lastCommandSequence: Long = 0L
    private var lastBroadcastAtMs: Long? = null

    private val _fleetSnapshot = MutableStateFlow(buildSnapshot(now()))

    init {
        require(this.clusterId.isNotEmpty()) { "clusterId must not be blank" }
        require(this.clusterId.length <= MAX_CLUSTER_ID_LENGTH) {
            "clusterId must be at most $MAX_CLUSTER_ID_LENGTH characters"
        }
        require(this.localDeviceId.isNotEmpty()) { "localDeviceId must not be blank" }
        require(this.localDeviceId.length <= MAX_DEVICE_ID_LENGTH) {
            "localDeviceId must be at most $MAX_DEVICE_ID_LENGTH characters"
        }
        require(maxMembers in 1..MAX_HEADSETS) {
            "maxMembers must be in 1..$MAX_HEADSETS"
        }
        require(heartbeatTimeoutMs > 0L) { "heartbeatTimeoutMs must be positive" }
        require(commandTtlMs > 0L) { "commandTtlMs must be positive" }
        require(commandHistoryLimit > 0) { "commandHistoryLimit must be positive" }
    }

    /** Deterministic-clock convenience constructor (fixed clock, useful in tests). */
    constructor(
        clusterId: String,
        localDeviceId: String,
        nowMs: Long,
    ) : this(
        clusterId = clusterId,
        localDeviceId = localDeviceId,
        now = { nowMs },
    )

    /** Current device hosting the cluster, or null when no host is registered. */
    val hostDeviceId: String?
        get() = members.values.firstOrNull { it.role == ClusterRole.HOST }?.deviceId

    /** True when [localDeviceId] is the registered cluster host. */
    val isLocalDeviceHost: Boolean
        get() = hostDeviceId == localDeviceId

    /** Reactive fleet snapshot updated after every mutation and liveness sweep. */
    val fleetSnapshot: StateFlow<ClusterFleetSnapshot> = _fleetSnapshot.asStateFlow()

    // ── Registration & role assignment ──────────────────────────────────────

    /** Registers the cluster's single host. Fails if a host already exists. */
    fun registerHost(
        deviceId: String,
        displayName: String,
        lanAddress: String,
        batteryPercent: Int? = null,
        isCharging: Boolean = false,
        batteryTemperatureC: Double? = null,
        thermalStatus: ClusterThermalStatus = ClusterThermalStatus.UNKNOWN,
        atMs: Long = now(),
    ): ClusterMemberSnapshot = registerMember(
        deviceId = deviceId,
        displayName = displayName,
        lanAddress = lanAddress,
        role = ClusterRole.HOST,
        batteryPercent = batteryPercent,
        isCharging = isCharging,
        batteryTemperatureC = batteryTemperatureC,
        thermalStatus = thermalStatus,
        atMs = atMs,
    )

    /** Registers a follower headset. Fails if the cluster is at capacity. */
    fun registerFollower(
        deviceId: String,
        displayName: String,
        lanAddress: String,
        batteryPercent: Int? = null,
        isCharging: Boolean = false,
        batteryTemperatureC: Double? = null,
        thermalStatus: ClusterThermalStatus = ClusterThermalStatus.UNKNOWN,
        atMs: Long = now(),
    ): ClusterMemberSnapshot = registerMember(
        deviceId = deviceId,
        displayName = displayName,
        lanAddress = lanAddress,
        role = ClusterRole.FOLLOWER,
        batteryPercent = batteryPercent,
        isCharging = isCharging,
        batteryTemperatureC = batteryTemperatureC,
        thermalStatus = thermalStatus,
        atMs = atMs,
    )

    /**
     * Registers a headset with an explicit [role]. At most one [ClusterRole.HOST]
     * may exist; at most [maxMembers] (and never more than 16) headsets may be
     * registered. The LAN address must be RFC-1918 (or loopback) and unique.
     * New members start online with a heartbeat lease starting at [atMs].
     */
    @Synchronized
    fun registerMember(
        deviceId: String,
        displayName: String,
        lanAddress: String,
        role: ClusterRole = ClusterRole.FOLLOWER,
        batteryPercent: Int? = null,
        isCharging: Boolean = false,
        batteryTemperatureC: Double? = null,
        thermalStatus: ClusterThermalStatus = ClusterThermalStatus.UNKNOWN,
        atMs: Long = now(),
    ): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val name = normalizeRequired(displayName, "displayName", MAX_DISPLAY_NAME_LENGTH)
        val address = LanPeerGuard.requireLanAddress(lanAddress)
        validateTelemetry(batteryPercent, batteryTemperatureC)

        require(!members.containsKey(id)) { "Device $id is already registered in cluster $clusterId" }
        require(members.values.none { it.lanAddress == address }) {
            "LAN address $address is already assigned to another headset"
        }
        if (role == ClusterRole.HOST) {
            val existingHost = hostDeviceId
            check(existingHost == null) {
                "Cluster $clusterId already has host $existingHost; use transferHost()"
            }
        }
        check(members.size < maxMembers) {
            "Cluster $clusterId is full (max $maxMembers headsets)"
        }

        markOffline(atMs)
        val member = MutableMember(
            deviceId = id,
            displayName = name,
            lanAddress = address,
            role = role,
            joinedAtMs = atMs,
            lastHeartbeatAtMs = atMs,
            isOnline = true,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            batteryTemperatureC = batteryTemperatureC,
            thermalStatus = thermalStatus,
        )
        members[id] = member
        publish(atMs)
        return member.toSnapshot()
    }

    /**
     * Transfers host authority to another registered, currently online headset.
     * The previous host, if any, is demoted to [ClusterRole.FOLLOWER]. Pending
     * commands queued on the promoted headset are discarded since it is now the
     * command issuer rather than a receiver.
     */
    @Synchronized
    fun transferHost(newHostDeviceId: String, atMs: Long = now()): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(newHostDeviceId, "newHostDeviceId", MAX_DEVICE_ID_LENGTH)
        val target = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        markOffline(atMs)
        if (target.role == ClusterRole.HOST) {
            publish(atMs)
            return target.toSnapshot()
        }
        check(target.isOnline) {
            "Cannot transfer host to offline headset $id; wait for a heartbeat first"
        }
        members.values.firstOrNull { it.role == ClusterRole.HOST }?.role = ClusterRole.FOLLOWER
        target.role = ClusterRole.HOST
        target.pendingCommands.clear()
        publish(atMs)
        return target.toSnapshot()
    }

    /**
     * Assigns [role] to a registered headset. Assigning [ClusterRole.HOST]
     * delegates to [transferHost]. Demoting the sitting host is rejected; use
     * [transferHost] so the cluster never loses its issuer accidentally.
     */
    @Synchronized
    fun assignRole(deviceId: String, role: ClusterRole, atMs: Long = now()): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val member = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        return when (role) {
            ClusterRole.HOST -> transferHost(id, atMs)
            ClusterRole.FOLLOWER -> {
                markOffline(atMs)
                check(member.role != ClusterRole.HOST) {
                    "Cannot demote the current host $id; call transferHost() instead"
                }
                publish(atMs)
                member.toSnapshot()
            }
        }
    }

    /**
     * Removes a headset from the cluster. The sitting host can only be removed
     * when it is the last remaining member; otherwise transfer host first.
     */
    @Synchronized
    fun removeMember(deviceId: String, atMs: Long = now()): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val member = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        markOffline(atMs)
        check(!(member.role == ClusterRole.HOST && members.size > 1)) {
            "Transfer host before removing $id from cluster $clusterId"
        }
        members.remove(id)
        publish(atMs)
        return member.toSnapshot()
    }

    /** Alias for [removeMember]. */
    fun unregisterMember(deviceId: String, atMs: Long = now()): ClusterMemberSnapshot =
        removeMember(deviceId, atMs)

    // ── Heartbeat liveness ──────────────────────────────────────────────────

    /**
     * Records a heartbeat from [deviceId], refreshes its telemetry, and revives
     * it if it had been marked offline. Null telemetry arguments leave the
     * previously reported value untouched. A heartbeat timestamp older than
     * the member's last heartbeat is rejected as a stale replay.
     */
    @Synchronized
    fun heartbeat(
        deviceId: String,
        batteryPercent: Int? = null,
        isCharging: Boolean? = null,
        batteryTemperatureC: Double? = null,
        thermalStatus: ClusterThermalStatus? = null,
        activeMode: AuraMode? = null,
        dimmingLevel: Int? = null,
        dimmingAuto: Boolean? = null,
        kioskLocked: Boolean? = null,
        activeWorldId: String? = null,
        atMs: Long = now(),
    ): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val member = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        validateTelemetry(batteryPercent, batteryTemperatureC)
        if (dimmingLevel != null) {
            require(dimmingLevel in MIN_DIMMING_LEVEL..MAX_DIMMING_LEVEL) {
                "dimmingLevel must be in $MIN_DIMMING_LEVEL..$MAX_DIMMING_LEVEL"
            }
        }
        val normalizedWorld = activeWorldId?.let {
            normalizeRequired(it, "activeWorldId", MAX_WORLD_ID_LENGTH)
        }
        require(atMs >= member.lastHeartbeatAtMs) {
            "Stale heartbeat for $id at ${atMs}ms (last heartbeat was ${member.lastHeartbeatAtMs}ms)"
        }

        markOffline(atMs)
        member.isOnline = true
        member.offlineSinceMs = null
        member.lastHeartbeatAtMs = atMs
        member.heartbeatCount += 1L
        if (batteryPercent != null) member.batteryPercent = batteryPercent
        if (isCharging != null) member.isCharging = isCharging
        if (batteryTemperatureC != null) member.batteryTemperatureC = batteryTemperatureC
        if (thermalStatus != null) member.thermalStatus = thermalStatus
        if (activeMode != null) member.activeMode = activeMode
        if (dimmingLevel != null) {
            member.dimmingLevel = dimmingLevel
            member.dimmingAuto = dimmingAuto ?: false
        } else if (dimmingAuto != null) {
            member.dimmingAuto = dimmingAuto
        }
        if (kioskLocked != null) member.kioskLocked = kioskLocked
        if (normalizedWorld != null) member.activeWorldId = normalizedWorld

        publish(atMs)
        return member.toSnapshot()
    }

    /**
     * Marks every online member whose heartbeat lease has expired as offline.
     * A member is timed out when `nowMs - lastHeartbeatAtMs > heartbeatTimeoutMs`.
     * Returns the IDs newly transitioned to offline in registration order.
     */
    @Synchronized
    fun refreshLiveness(nowMs: Long = now()): List<String> {
        checkTimestamp(nowMs)
        val newlyOffline = markOffline(nowMs)
        publish(nowMs)
        return newlyOffline
    }

    // ── Synchronized broadcast commands ─────────────────────────────────────

    /** Broadcasts [ClusterBroadcastType.SYNC_WORLD] with a required world ID. */
    fun broadcastSyncWorld(
        worldId: String,
        worldUrl: String? = null,
        issuedByDeviceId: String? = null,
        atMs: Long = now(),
    ): ClusterBroadcastReceipt = broadcast(
        type = ClusterBroadcastType.SYNC_WORLD,
        worldId = worldId,
        worldUrl = worldUrl,
        issuedByDeviceId = issuedByDeviceId,
        atMs = atMs,
    )

    /** Broadcasts [ClusterBroadcastType.SYNC_MODE] for an [AuraMode]. */
    fun broadcastSyncMode(
        mode: AuraMode,
        issuedByDeviceId: String? = null,
        atMs: Long = now(),
    ): ClusterBroadcastReceipt = broadcast(
        type = ClusterBroadcastType.SYNC_MODE,
        mode = mode,
        issuedByDeviceId = issuedByDeviceId,
        atMs = atMs,
    )

    /**
     * Broadcasts [ClusterBroadcastType.SYNC_DIMMING] with an electrochromic
     * dimming [level] in 0..5 and optional ambient-auto flag.
     */
    fun broadcastSyncDimming(
        level: Int,
        auto: Boolean = false,
        issuedByDeviceId: String? = null,
        atMs: Long = now(),
    ): ClusterBroadcastReceipt = broadcast(
        type = ClusterBroadcastType.SYNC_DIMMING,
        dimmingLevel = level,
        dimmingAuto = auto,
        issuedByDeviceId = issuedByDeviceId,
        atMs = atMs,
    )

    /** Broadcasts [ClusterBroadcastType.KIOSK_LOCK] to lock/unlock followers. */
    fun broadcastKioskLock(
        locked: Boolean,
        issuedByDeviceId: String? = null,
        atMs: Long = now(),
    ): ClusterBroadcastReceipt = broadcast(
        type = ClusterBroadcastType.KIOSK_LOCK,
        kioskLocked = locked,
        issuedByDeviceId = issuedByDeviceId,
        atMs = atMs,
    )

    /**
     * Generic broadcast entry point. Only the currently online host (default
     * [hostDeviceId], or [issuedByDeviceId]) can issue commands.
     *
     * Online followers receive the command in their pending queue; offline
     * followers are skipped and listed in
     * [ClusterBroadcastReceipt.skippedOfflineDeviceIds]. The command is appended
     * to the bounded history and assigned the next monotonic sequence number.
     *
     * @throws IllegalStateException when no host exists, the issuer is not the
     *   host, or the host is offline.
     * @throws IllegalArgumentException when payload fields are invalid for
     *   [type] or [atMs] moves backwards relative to the previous broadcast.
     */
    @Synchronized
    fun broadcast(
        type: ClusterBroadcastType,
        worldId: String? = null,
        worldUrl: String? = null,
        mode: AuraMode? = null,
        dimmingLevel: Int? = null,
        dimmingAuto: Boolean = false,
        kioskLocked: Boolean? = null,
        issuedByDeviceId: String? = null,
        atMs: Long = now(),
    ): ClusterBroadcastReceipt {
        checkTimestamp(atMs)
        val issuerId = normalizeRequired(
            issuedByDeviceId ?: hostDeviceId
                ?: throw IllegalStateException("Cluster $clusterId has no host to issue broadcasts"),
            "issuedByDeviceId",
            MAX_DEVICE_ID_LENGTH,
        )
        val issuer = members[issuerId]
            ?: throw IllegalArgumentException("Unknown issuing headset: $issuerId")
        check(issuer.role == ClusterRole.HOST) {
            "Only the cluster host can broadcast commands (issuer $issuerId is ${issuer.role})"
        }
        lastBroadcastAtMs?.let { previous ->
            require(atMs >= previous) {
                "Broadcast timestamp $atMs ms moved backwards (previous was $previous ms)"
            }
        }
        val nextSequence = lastCommandSequence + 1L
        val command = ClusterBroadcastCommand(
            commandId = "$clusterId-$nextSequence",
            sequence = nextSequence,
            type = type,
            issuedByDeviceId = issuerId,
            issuedAtMs = atMs,
            expiresAtMs = atMs + commandTtlMs,
            worldId = worldId?.trim(),
            worldUrl = worldUrl?.trim(),
            mode = mode,
            dimmingLevel = dimmingLevel,
            dimmingAuto = dimmingAuto,
            kioskLocked = kioskLocked,
        )
        try {
            command.validate()
        } catch (error: IllegalArgumentException) {
            // Liveness may have changed while checking the issuer; keep the
            // observable state consistent even though the command is rejected.
            publish(atMs)
            throw error
        }

        markOffline(atMs)
        check(issuer.isOnline) {
            "Host $issuerId is offline and cannot broadcast; wait for a heartbeat first"
        }

        val delivered = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (member in members.values) {
            if (member.deviceId == issuerId) continue
            if (member.isOnline) {
                member.pendingCommands.add(command)
                delivered += member.deviceId
            } else {
                skipped += member.deviceId
            }
        }

        commandHistory.addLast(command)
        while (commandHistory.size > commandHistoryLimit) {
            commandHistory.removeFirst()
        }
        lastCommandSequence = nextSequence
        lastBroadcastAtMs = atMs
        publish(atMs)

        return ClusterBroadcastReceipt(
            command = command,
            deliveredDeviceIds = delivered.toList(),
            skippedOfflineDeviceIds = skipped.toList(),
        )
    }

    /**
     * Acknowledges and applies [commandId] on [deviceId]. The state change is
     * atomic per command and matches the command type. Re-acknowledging an
     * already applied command is idempotent and returns the current member
     * snapshot without changing state.
     *
     * @throws IllegalStateException if the member is offline, is the issuer,
     *   never received the command, or the command TTL has elapsed.
     */
    @Synchronized
    fun acknowledgeCommand(
        deviceId: String,
        commandId: String,
        atMs: Long = now(),
    ): ClusterMemberSnapshot {
        checkTimestamp(atMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val cid = normalizeRequired(commandId, "commandId", MAX_DEVICE_ID_LENGTH * 2)
        val member = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        val command = findCommand(cid) ?: throw IllegalArgumentException("Unknown command: $cid")

        markOffline(atMs)
        check(member.isOnline) { "Headset $id is offline and cannot acknowledge commands" }
        check(command.issuedByDeviceId != id) {
            "Host $id cannot acknowledge its own broadcast ${command.commandId}"
        }
        val pendingIndex = member.pendingCommands.indexOfFirst { it.commandId == cid }
        if (pendingIndex < 0) {
            publish(atMs)
            if (member.lastAppliedCommandSequence >= command.sequence) {
                return member.toSnapshot()
            }
            throw IllegalStateException("Command $cid was not delivered to headset $id")
        }
        val expiresAt = command.expiresAtMs
        if (expiresAt != null && atMs > expiresAt) {
            member.pendingCommands.removeAt(pendingIndex)
            publish(atMs)
            throw IllegalStateException(
                "Command $cid expired at ${expiresAt}ms before acknowledgement at ${atMs}ms",
            )
        }

        member.pendingCommands.removeAt(pendingIndex)
        when (command.type) {
            ClusterBroadcastType.SYNC_WORLD -> {
                member.activeWorldId = command.worldId
            }

            ClusterBroadcastType.SYNC_MODE -> {
                member.activeMode = command.mode
            }

            ClusterBroadcastType.SYNC_DIMMING -> {
                member.dimmingLevel = command.dimmingLevel
                member.dimmingAuto = command.dimmingAuto
            }

            ClusterBroadcastType.KIOSK_LOCK -> {
                member.kioskLocked = command.kioskLocked == true
            }
        }
        member.lastAppliedCommandSequence =
            maxOf(member.lastAppliedCommandSequence, command.sequence)
        publish(atMs)
        return member.toSnapshot()
    }

    // ── Read-only accessors ─────────────────────────────────────────────────

    /** Refreshes liveness at [nowMs], updates [fleetSnapshot] and returns it. */
    @Synchronized
    fun snapshot(nowMs: Long = now()): ClusterFleetSnapshot {
        checkTimestamp(nowMs)
        markOffline(nowMs)
        publish(nowMs)
        return _fleetSnapshot.value
    }

    /** Returns one headset's current snapshot after refreshing liveness. */
    @Synchronized
    fun member(deviceId: String, nowMs: Long = now()): ClusterMemberSnapshot? {
        checkTimestamp(nowMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        markOffline(nowMs)
        return members[id]?.toSnapshot()
    }

    /** Returns all member snapshots in registration order after refreshing liveness. */
    @Synchronized
    fun members(nowMs: Long = now()): List<ClusterMemberSnapshot> {
        checkTimestamp(nowMs)
        markOffline(nowMs)
        return members.values.map { it.toSnapshot() }
    }

    /** Number of registered headsets (online and offline). */
    @Synchronized
    fun memberCount(): Int = members.size

    /** Returns a copy of the retained command history, oldest first. */
    @Synchronized
    fun commandHistory(): List<ClusterBroadcastCommand> = commandHistory.toList()

    /** Returns the most recent broadcast command, if any. */
    @Synchronized
    fun latestCommand(): ClusterBroadcastCommand? = commandHistory.lastOrNull()

    /** Returns a command by ID from history or any member's pending queue. */
    @Synchronized
    fun command(commandId: String): ClusterBroadcastCommand? {
        val id = commandId.trim()
        if (id.isEmpty()) return null
        return findCommand(id)
    }

    /**
     * Returns the commands still pending acknowledgement on [deviceId], oldest
     * first, after refreshing liveness. Throws [IllegalArgumentException] for
     * an unknown headset.
     */
    @Synchronized
    fun pendingCommands(deviceId: String, nowMs: Long = now()): List<ClusterBroadcastCommand> {
        checkTimestamp(nowMs)
        val id = normalizeRequired(deviceId, "deviceId", MAX_DEVICE_ID_LENGTH)
        val member = members[id] ?: throw IllegalArgumentException("Unknown headset: $id")
        markOffline(nowMs)
        return member.pendingCommands.toList()
    }

    /** Serializes [snapshot] with the coordinator's canonical JSON settings. */
    fun encodeFleetSnapshot(snapshot: ClusterFleetSnapshot = snapshot()): String =
        json.encodeToString(ClusterFleetSnapshot.serializer(), snapshot)

    // ── Internal state ──────────────────────────────────────────────────────

    private fun markOffline(nowMs: Long): List<String> {
        val newlyOffline = ArrayList<String>()
        for (member in members.values) {
            if (!member.isOnline) continue
            if (nowMs - member.lastHeartbeatAtMs > heartbeatTimeoutMs) {
                member.isOnline = false
                // Logical instant the heartbeat lease expired.
                member.offlineSinceMs = member.lastHeartbeatAtMs + heartbeatTimeoutMs
                newlyOffline += member.deviceId
            }
        }
        return newlyOffline
    }

    private fun publish(nowMs: Long) {
        _fleetSnapshot.value = buildSnapshot(nowMs)
    }

    private fun buildSnapshot(generatedAtMs: Long): ClusterFleetSnapshot {
        val ordered = members.values.map { it.toSnapshot() }
        val onlineMembers = members.values.filter { it.isOnline }

        // Battery roll-up: online members with a reported percentage.
        val batteryReadings = onlineMembers.mapNotNull { it.batteryPercent }
        val batteryRollup = if (batteryReadings.isEmpty()) {
            FleetBatteryRollup(
                reportingCount = 0,
                chargingCount = onlineMembers.count { it.isCharging },
            )
        } else {
            FleetBatteryRollup(
                reportingCount = batteryReadings.size,
                averagePercent = batteryReadings.average(),
                minPercent = batteryReadings.min(),
                maxPercent = batteryReadings.max(),
                lowBatteryCount = batteryReadings.count { it <= LOW_BATTERY_PERCENT },
                criticalBatteryCount = batteryReadings.count { it <= CRITICAL_BATTERY_PERCENT },
                chargingCount = onlineMembers.count { it.isCharging },
            )
        }

        // Thermal roll-up: every online member contributes a status; only
        // reported temperatures contribute to the temperature aggregates.
        val statusCounts = LinkedHashMap<ClusterThermalStatus, Int>()
        for (status in ClusterThermalStatus.entries) {
            statusCounts[status] = onlineMembers.count { it.thermalStatus == status }
        }
        val temperatures = onlineMembers.mapNotNull { it.batteryTemperatureC }
        val highestStatus = ClusterThermalStatus.highest(onlineMembers.map { it.thermalStatus })
        val thermalRollup = FleetThermalRollup(
            reportingCount = onlineMembers.size,
            nominalCount = statusCounts[ClusterThermalStatus.NOMINAL] ?: 0,
            lightCount = statusCounts[ClusterThermalStatus.LIGHT] ?: 0,
            moderateCount = statusCounts[ClusterThermalStatus.MODERATE] ?: 0,
            severeCount = statusCounts[ClusterThermalStatus.SEVERE] ?: 0,
            criticalCount = statusCounts[ClusterThermalStatus.CRITICAL] ?: 0,
            emergencyCount = statusCounts[ClusterThermalStatus.EMERGENCY] ?: 0,
            shutdownCount = statusCounts[ClusterThermalStatus.SHUTDOWN] ?: 0,
            unknownCount = statusCounts[ClusterThermalStatus.UNKNOWN] ?: 0,
            throttledCount = onlineMembers.count { it.thermalStatus.isThrottled },
            criticalOrWorseCount = onlineMembers.count { it.thermalStatus.isCriticalOrWorse },
            temperatureReportingCount = temperatures.size,
            averageTemperatureC = if (temperatures.isEmpty()) null else temperatures.average(),
            maxTemperatureC = temperatures.maxOrNull(),
            highestStatus = highestStatus,
            statusCounts = statusCounts.toMap(),
        )

        val hostId = hostDeviceId
        val hostCount = ordered.count { it.role == ClusterRole.HOST }
        return ClusterFleetSnapshot(
            clusterId = clusterId,
            generatedAtMs = generatedAtMs,
            hostDeviceId = hostId,
            maxMembers = maxMembers,
            memberCount = ordered.size,
            onlineCount = onlineMembers.size,
            offlineCount = ordered.size - onlineMembers.size,
            hostCount = hostCount,
            followerCount = ordered.size - hostCount,
            kioskLockedCount = ordered.count { it.kioskLocked },
            totalPendingCommandCount = ordered.sumOf { it.pendingCommandCount },
            lastCommandSequence = lastCommandSequence,
            members = ordered,
            batteryRollup = batteryRollup,
            thermalRollup = thermalRollup,
        )
    }

    private fun findCommand(commandId: String): ClusterBroadcastCommand? {
        commandHistory.firstOrNull { it.commandId == commandId }?.let { return it }
        for (member in members.values) {
            member.pendingCommands.firstOrNull { it.commandId == commandId }?.let { return it }
        }
        return null
    }

    private fun validateTelemetry(batteryPercent: Int?, batteryTemperatureC: Double?) {
        if (batteryPercent != null) {
            require(batteryPercent in 0..100) { "batteryPercent must be in 0..100" }
        }
        if (batteryTemperatureC != null) {
            require(batteryTemperatureC.isFinite()) { "batteryTemperatureC must be finite" }
            require(batteryTemperatureC in MIN_BATTERY_TEMPERATURE_C..MAX_BATTERY_TEMPERATURE_C) {
                "batteryTemperatureC must be in $MIN_BATTERY_TEMPERATURE_C..$MAX_BATTERY_TEMPERATURE_C"
            }
        }
    }

    private fun normalizeRequired(raw: String, field: String, maxLength: Int): String {
        val normalized = raw.trim()
        require(normalized.isNotEmpty()) { "$field must not be blank" }
        require(normalized.length <= maxLength) {
            "$field must be at most $maxLength characters"
        }
        require(normalized.none { it.isISOControl() }) {
            "$field must not contain control characters"
        }
        return normalized
    }

    private fun checkTimestamp(atMs: Long) {
        require(atMs >= 0L) { "Timestamp must not be negative: $atMs" }
    }

    private class MutableMember(
        val deviceId: String,
        var displayName: String,
        var lanAddress: String,
        var role: ClusterRole,
        val joinedAtMs: Long,
        var lastHeartbeatAtMs: Long,
        var isOnline: Boolean,
        var offlineSinceMs: Long? = null,
        var heartbeatCount: Long = 0L,
        var batteryPercent: Int? = null,
        var isCharging: Boolean = false,
        var batteryTemperatureC: Double? = null,
        var thermalStatus: ClusterThermalStatus = ClusterThermalStatus.UNKNOWN,
        var activeMode: AuraMode? = null,
        var dimmingLevel: Int? = null,
        var dimmingAuto: Boolean = false,
        var kioskLocked: Boolean = false,
        var activeWorldId: String? = null,
        var lastAppliedCommandSequence: Long = 0L,
        val pendingCommands: MutableList<ClusterBroadcastCommand> = ArrayList(),
    ) {
        fun toSnapshot(): ClusterMemberSnapshot = ClusterMemberSnapshot(
            deviceId = deviceId,
            displayName = displayName,
            lanAddress = lanAddress,
            role = role,
            isOnline = isOnline,
            joinedAtMs = joinedAtMs,
            lastHeartbeatAtMs = lastHeartbeatAtMs,
            offlineSinceMs = offlineSinceMs,
            heartbeatCount = heartbeatCount,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            batteryTemperatureC = batteryTemperatureC,
            thermalStatus = thermalStatus,
            activeMode = activeMode,
            dimmingLevel = dimmingLevel,
            dimmingAuto = dimmingAuto,
            kioskLocked = kioskLocked,
            activeWorldId = activeWorldId,
            lastAppliedCommandSequence = lastAppliedCommandSequence,
            pendingCommandCount = pendingCommands.size,
        )
    }

    companion object {
        /** Hard cap: a cluster coordinates at most 16 XREAL Aura headsets. */
        const val MAX_HEADSETS: Int = 16

        /** Alias for [MAX_HEADSETS]. */
        const val MAX_MEMBERS: Int = MAX_HEADSETS

        /** Default heartbeat lease before a silent headset is marked offline. */
        const val DEFAULT_HEARTBEAT_TIMEOUT_MS: Long = 15_000L

        /** Suggested heartbeat cadence for headsets on a crowded Wi-Fi LAN. */
        const val RECOMMENDED_HEARTBEAT_INTERVAL_MS: Long = 5_000L

        /** Default time-to-live for a broadcast awaiting acknowledgement. */
        const val DEFAULT_COMMAND_TTL_MS: Long = 30_000L

        /** Default number of broadcast commands retained for auditing. */
        const val DEFAULT_COMMAND_HISTORY_LIMIT: Int = 128

        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 5

        /** Headsets at or below this battery percentage are low-battery. */
        const val LOW_BATTERY_PERCENT: Int = 20

        /** Headsets at or below this battery percentage are critical-battery. */
        const val CRITICAL_BATTERY_PERCENT: Int = 10

        const val MIN_BATTERY_TEMPERATURE_C: Double = -40.0
        const val MAX_BATTERY_TEMPERATURE_C: Double = 125.0

        const val MAX_CLUSTER_ID_LENGTH: Int = 64
        const val MAX_DEVICE_ID_LENGTH: Int = 64
        const val MAX_DISPLAY_NAME_LENGTH: Int = 80
        const val MAX_WORLD_ID_LENGTH: Int = 128
        const val MAX_WORLD_URL_LENGTH: Int = 2048

        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        /** Decodes a [ClusterFleetSnapshot] previously serialized by this coordinator. */
        fun decodeFleetSnapshot(raw: String): ClusterFleetSnapshot =
            json.decodeFromString(ClusterFleetSnapshot.serializer(), raw)

        /** Encodes any [ClusterFleetSnapshot] using the canonical JSON settings. */
        fun encodeSnapshot(snapshot: ClusterFleetSnapshot): String =
            json.encodeToString(ClusterFleetSnapshot.serializer(), snapshot)
    }
}

package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.pow

/**
 * High-level wear lifecycle of the XREAL Aura glasses.
 *
 * ```
 * WORN_ACTIVE -> REMOVING_DEBOUNCE -> DOFFED_STANDBY -> DEEP_SLEEP -> TETHER_DISCONNECTED
 *       ^                |                  |                |                 |
 *       +-- put back ----+------------------+----------------+-----------------+
 *                                (350 ms proximityNear hold)
 * ```
 */
enum class WearState {
    WORN_ACTIVE,
    REMOVING_DEBOUNCE,
    DOFFED_STANDBY,
    DEEP_SLEEP,
    TETHER_DISCONNECTED,
}

/** USB-C link health between the glasses and the Blood Aura compute puck. */
enum class TetherHealth {
    HEALTHY,
    DEGRADED,
    UNSTABLE,
    DISCONNECTED,
}

/** BLE RSSI distance bands used by Find-My-Puck. */
enum class RssiBand {
    /** Less than 1 m — puck is right next to the user. */
    IMMEDIATE,

    /** 1 m – 4 m — puck is in the same room. */
    NEAR,

    /** More than 4 m — puck is in another room / far away. */
    FAR,
}

/** Snapshot of the workspace captured on doff or an unexpected tether tug. */
data class AuraWorkspaceCheckpoint(
    val sessionId: String,
    val capturedAtMs: Long,
    val windowPoses: Map<String, SpatialPose>,
    val dimmingLevel: Int,
    val activeWindowId: String?,
    val wasWorn: Boolean,
    val emergency: Boolean,
)

/**
 * Observable wear/tether/find-my state exposed by [AuraWearStateManager].
 */
data class AuraWearState(
    val wearState: WearState = WearState.WORN_ACTIVE,
    val microOledOn: Boolean = true,
    val panelsPaused: Boolean = false,
    val dimmingLevel: Int = 2,
    val savedDimmingLevel: Int = 2,
    val windowPoses: Map<String, SpatialPose> = emptyMap(),
    val savedWindowPoses: Map<String, SpatialPose> = emptyMap(),
    val activeWindowId: String? = null,
    val savedActiveWindowId: String? = null,
    val sessionId: String = "session-default",
    val proximityNear: Boolean = true,
    val locked: Boolean = false,
    val pendingBiometricReauth: Boolean = false,
    val tetherConnected: Boolean = true,
    val tetherHealth: TetherHealth = TetherHealth.HEALTHY,
    val tetherVoltageMv: Int? = null,
    val tetherNegotiationComplete: Boolean? = null,
    val emergencyCheckpoint: AuraWorkspaceCheckpoint? = null,
    val disconnectedAtMs: Long? = null,
    val checkpointRestorableUntilMs: Long? = null,
    val removalStartedAtMs: Long? = null,
    val standbySinceMs: Long? = null,
    val deepSleepSinceMs: Long? = null,
    val lastActiveAtMs: Long = 0L,
    val burnIn: OledBurnInState = OledBurnInState(),
    val findMyBeacon: FindMyBeaconState = FindMyBeaconState(),
    val updatedAtMs: Long = 0L,
) {
    val isAwake: Boolean get() = wearState == WearState.WORN_ACTIVE

    val isOnHead: Boolean get() = wearState == WearState.WORN_ACTIVE && proximityNear

    /** True when the puck can still resume the interrupted session. */
    fun canResumeAt(nowMs: Long): Boolean {
        if (wearState != WearState.TETHER_DISCONNECTED) return false
        val until = checkpointRestorableUntilMs ?: return false
        return nowMs <= until
    }
}

/** Events emitted synchronously for audio, UI and power-policy consumers. */
sealed class AuraWearEvent {
    data class StateChanged(val from: WearState, val to: WearState, val atMs: Long) : AuraWearEvent()
    data class MicroOledPowerChanged(val on: Boolean, val atMs: Long) : AuraWearEvent()
    data class WorkspaceCheckpointSaved(val checkpoint: AuraWorkspaceCheckpoint) : AuraWearEvent()
    data class SessionRestored(
        val checkpoint: AuraWorkspaceCheckpoint,
        val restoredWorn: Boolean,
        val atMs: Long,
        val lockElapsed: Boolean,
    ) : AuraWearEvent()
    data class BiometricReauthRequired(val atMs: Long) : AuraWearEvent()
    data class BiometricReauthConfirmed(val atMs: Long) : AuraWearEvent()
    data class OledDriftEmitted(
        val driftX: Int,
        val driftY: Int,
        val sequence: Int,
        val atMs: Long,
    ) : AuraWearEvent()
    data class OledScreensaverChanged(val active: Boolean, val atMs: Long) : AuraWearEvent()
    data class TetherHealthChanged(
        val health: TetherHealth,
        val voltageMv: Int,
        val negotiationComplete: Boolean,
        val atMs: Long,
    ) : AuraWearEvent()
    data class TetherEmergencyDetach(
        val checkpoint: AuraWorkspaceCheckpoint,
        val atMs: Long,
        val reconnectDeadlineMs: Long,
    ) : AuraWearEvent()
    data class TetherConnected(val atMs: Long, val voltageMv: Int) : AuraWearEvent()
    data class FindMyStarted(val band: RssiBand, val rssiDbm: Int, val atMs: Long) : AuraWearEvent()
    data class FindMyChimeTriggered(
        val band: RssiBand,
        val escalationLevel: Int,
        val chimeCount: Int,
        val atMs: Long,
    ) : AuraWearEvent()
    data class FindMyStopped(val atMs: Long) : AuraWearEvent()
}

// ─────────────────────────────────────────────────────────────────────────────
// OLED burn-in protection
// ─────────────────────────────────────────────────────────────────────────────

/** Observable state of the Sony Micro-OLED burn-in guard. */
data class OledBurnInState(
    val panelOn: Boolean = true,
    val driftX: Int = 0,
    val driftY: Int = 0,
    val driftSequence: Int = 0,
    val totalDriftEvents: Int = 0,
    val staticUptimeMs: Long = 0L,
    val lastFrameAtMs: Long = 0L,
    val screensaverActive: Boolean = false,
    val screensaverDimFactor: Float = 1f,
    val deskStationarySinceMs: Long? = null,
    val deskStationaryDurationMs: Long = 0L,
)

/**
 * Protects the dual Sony Micro-OLED panels from burn-in.
 *
 *  - Tracks continuous static-UI uptime (HUD elements pinned in space).
 *  - Emits subtle orbital pixel drift within ±2 px every 60 s of static
 *    content, invisible to the wearer but enough to exercise sub-pixels.
 *  - Activates a dim screensaver when the glasses sit stationary on a desk
 *    with the proximity sensor occluded.
 */
class OledBurnInGuard(
    driftIntervalMs: Long = DEFAULT_DRIFT_INTERVAL_MS,
    screensaverDelayMs: Long = DEFAULT_SCREENSAVER_DELAY_MS,
    screensaverDimFactor: Float = DEFAULT_SCREENSAVER_DIM_FACTOR,
) {
    private val driftIntervalMs: Long = driftIntervalMs.coerceAtLeast(1L)
    private val screensaverDelayMs: Long = screensaverDelayMs.coerceAtLeast(0L)
    private val screensaverDimFactor: Float = screensaverDimFactor.coerceIn(0.01f, 1f)

    private val _state = MutableStateFlow(OledBurnInState())
    val state: StateFlow<OledBurnInState> = _state

    private var staticStartedAtMs: Long? = null
    private var nextDriftAtMs: Long? = null
    private var lastFrameAtMs: Long? = null
    private var stationarySinceMs: Long? = null

    val driftX: Int get() = _state.value.driftX
    val driftY: Int get() = _state.value.driftY
    val screensaverActive: Boolean get() = _state.value.screensaverActive

    /**
     * Feeds one rendered presentation frame.
     *
     * @param staticUi true when the presented scene is a static UI (HUD, menu,
     *   pinned panel) that keeps pixels lit in the same place.
     * @param panelOn false when the Micro-OLED is powered off / in standby.
     */
    fun onFrame(nowMs: Long, staticUi: Boolean, panelOn: Boolean = true) {
        val cur = _state.value
        if (!panelOn) {
            resetStaticTracking()
            lastFrameAtMs = nowMs
            _state.value = cur.copy(
                panelOn = false,
                driftX = 0,
                driftY = 0,
                driftSequence = 0,
                staticUptimeMs = 0L,
                lastFrameAtMs = nowMs,
            )
            return
        }
        val backwards = lastFrameAtMs != null && nowMs < lastFrameAtMs!!
        if (!staticUi || backwards) {
            resetStaticTracking()
            lastFrameAtMs = nowMs
            _state.value = cur.copy(
                panelOn = true,
                driftX = 0,
                driftY = 0,
                driftSequence = 0,
                staticUptimeMs = 0L,
                lastFrameAtMs = nowMs,
            )
            return
        }
        if (staticStartedAtMs == null) {
            staticStartedAtMs = nowMs
            nextDriftAtMs = nowMs + driftIntervalMs
        }
        lastFrameAtMs = nowMs
        val started = staticStartedAtMs!!
        var sequence = cur.driftSequence
        var total = cur.totalDriftEvents
        var next = nextDriftAtMs ?: (started + driftIntervalMs)
        var safety = 0
        while (nowMs >= next && safety < MAX_CATCH_UP_DRIFTS) {
            sequence += 1
            total += 1
            next += driftIntervalMs
            safety += 1
        }
        nextDriftAtMs = next
        val (dx, dy) = orbitOffset(sequence)
        _state.value = cur.copy(
            panelOn = true,
            driftX = if (sequence == 0) 0 else dx,
            driftY = if (sequence == 0) 0 else dy,
            driftSequence = sequence,
            totalDriftEvents = total,
            staticUptimeMs = (nowMs - started).coerceAtLeast(0L),
            lastFrameAtMs = nowMs,
        )
    }

    /**
     * Reports whether the glasses are stationary on a desk and whether the
     * proximity sensor is occluded. Both must hold for [screensaverDelayMs]
     * before the dim screensaver engages.
     */
    fun onStationary(nowMs: Long, stationary: Boolean, sensorOccluded: Boolean) {
        val cur = _state.value
        val condition = stationary && sensorOccluded
        if (!condition) {
            stationarySinceMs = null
            if (cur.screensaverActive || cur.deskStationarySinceMs != null || cur.deskStationaryDurationMs != 0L) {
                _state.value = cur.copy(
                    screensaverActive = false,
                    screensaverDimFactor = 1f,
                    deskStationarySinceMs = null,
                    deskStationaryDurationMs = 0L,
                )
            }
            return
        }
        val existing = stationarySinceMs
        if (existing == null || nowMs < existing) stationarySinceMs = nowMs
        val since = stationarySinceMs!!
        val elapsed = (nowMs - since).coerceAtLeast(0L)
        val active = elapsed >= screensaverDelayMs
        _state.value = cur.copy(
            screensaverActive = active,
            screensaverDimFactor = if (active) screensaverDimFactor else 1f,
            deskStationarySinceMs = since,
            deskStationaryDurationMs = elapsed,
        )
    }

    /** Notifies the guard when the Micro-OLED panel is powered on or off. */
    fun onPanelPowerChanged(panelOn: Boolean, nowMs: Long) {
        val cur = _state.value
        if (!panelOn) {
            resetStaticTracking()
            lastFrameAtMs = nowMs
            _state.value = cur.copy(
                panelOn = false,
                driftX = 0,
                driftY = 0,
                driftSequence = 0,
                staticUptimeMs = 0L,
                lastFrameAtMs = nowMs,
            )
            return
        }
        if (!cur.panelOn) {
            resetStaticTracking()
            lastFrameAtMs = null
            _state.value = cur.copy(
                panelOn = true,
                driftX = 0,
                driftY = 0,
                driftSequence = 0,
                staticUptimeMs = 0L,
                lastFrameAtMs = nowMs,
            )
        }
    }

    /** Resets all burn-in tracking (panel power state returns to on). */
    fun reset() {
        resetStaticTracking()
        lastFrameAtMs = null
        stationarySinceMs = null
        _state.value = OledBurnInState()
    }

    private fun resetStaticTracking() {
        staticStartedAtMs = null
        nextDriftAtMs = null
    }

    companion object {
        const val DEFAULT_DRIFT_INTERVAL_MS: Long = 60_000L
        const val DEFAULT_SCREENSAVER_DELAY_MS: Long = 30_000L
        const val DEFAULT_SCREENSAVER_DIM_FACTOR: Float = 0.12f
        const val MAX_DRIFT_PX: Int = 2
        private const val MAX_CATCH_UP_DRIFTS: Int = 100_000

        /**
         * Orbital sub-pixel drift path, 8 points around a radius-2 px circle.
         * Every coordinate stays within ±2 px.
         */
        val ORBIT_OFFSETS: List<Pair<Int, Int>> = listOf(
            2 to 0,
            1 to 1,
            0 to 2,
            -1 to 1,
            -2 to 0,
            -1 to -1,
            0 to -2,
            1 to -1,
        )

        /** Returns the drift offset for a 1-based drift [sequence] (0 = centred). */
        fun orbitOffset(sequence: Int): Pair<Int, Int> {
            if (sequence <= 0) return 0 to 0
            return ORBIT_OFFSETS[(sequence - 1) % ORBIT_OFFSETS.size]
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Find-My-Puck acoustic beacon
// ─────────────────────────────────────────────────────────────────────────────

/** Observable state of the Find-My-Puck / glasses beacon. */
data class FindMyBeaconState(
    val active: Boolean = false,
    val rssiDbm: Int? = null,
    val band: RssiBand? = null,
    val estimatedDistanceMeters: Float = 0f,
    val escalationLevel: Int = 0,
    val chimeIntervalMs: Long = 0L,
    val chimeCount: Int = 0,
    val toneHz: Int = 0,
    val volumeLevel: Float = 0f,
    val startedAtMs: Long? = null,
    val nextChimeAtMs: Long? = null,
)

/**
 * Escalating Bose/Puck acoustic chime beacon driven by BLE RSSI distance
 * bands:
 *
 *  - [RssiBand.IMMEDIATE] < 1 m
 *  - [RssiBand.NEAR] 1 – 4 m
 *  - [RssiBand.FAR] > 4 m
 *
 * As the search continues the chime escalates (louder and faster) up to
 * [MAX_ESCALATION] steps.
 */
class FindMyPuckBeacon(
    private val txPowerAt1mDbm: Float = TX_POWER_AT_1M_DBM,
    private val pathLossExponent: Float = PATH_LOSS_EXPONENT,
) {
    private val _state = MutableStateFlow(FindMyBeaconState())
    val state: StateFlow<FindMyBeaconState> = _state

    val active: Boolean get() = _state.value.active

    /** Starts the beacon at [nowMs] with the first BLE [rssiDbm] reading. */
    fun start(nowMs: Long, rssiDbm: Int): FindMyBeaconState {
        val band = bandForRssi(rssiDbm, txPowerAt1mDbm, pathLossExponent)
        val interval = intervalFor(band, 0)
        val next = _state.value.copy(
            active = true,
            rssiDbm = rssiDbm,
            band = band,
            estimatedDistanceMeters = estimateDistanceMeters(rssiDbm, txPowerAt1mDbm, pathLossExponent),
            escalationLevel = 0,
            chimeIntervalMs = interval,
            chimeCount = 1,
            toneHz = toneFor(band),
            volumeLevel = volumeFor(band, 0),
            startedAtMs = nowMs,
            nextChimeAtMs = nowMs + interval,
        )
        _state.value = next
        return next
    }

    /**
     * Updates the RSSI reading and advances escalation/chime scheduling to
     * [nowMs].
     */
    fun update(nowMs: Long, rssiDbm: Int): FindMyBeaconState {
        val cur = _state.value
        if (!cur.active) return cur
        val band = bandForRssi(rssiDbm, txPowerAt1mDbm, pathLossExponent)
        val started = cur.startedAtMs ?: nowMs
        val elapsed = (nowMs - started).coerceAtLeast(0L)
        val escalation = ((elapsed / ESCALATION_STEP_MS).toInt()).coerceIn(0, MAX_ESCALATION)
        val interval = intervalFor(band, escalation)
        var chimeCount = cur.chimeCount
        var next = cur.nextChimeAtMs ?: nowMs
        var safety = 0
        while (nowMs >= next && safety < MAX_CHIMES_PER_UPDATE) {
            chimeCount += 1
            next += interval
            safety += 1
        }
        val updated = cur.copy(
            rssiDbm = rssiDbm,
            band = band,
            estimatedDistanceMeters = estimateDistanceMeters(rssiDbm, txPowerAt1mDbm, pathLossExponent),
            escalationLevel = escalation,
            chimeIntervalMs = interval,
            chimeCount = chimeCount,
            toneHz = toneFor(band),
            volumeLevel = volumeFor(band, escalation),
            nextChimeAtMs = next,
        )
        _state.value = updated
        return updated
    }

    /** Silences the beacon and clears its transient state. */
    fun stop() {
        _state.value = FindMyBeaconState()
    }

    companion object {
        const val TX_POWER_AT_1M_DBM: Float = -59f
        const val PATH_LOSS_EXPONENT: Float = 2f
        const val IMMEDIATE_MAX_DISTANCE_METERS: Float = 1f
        const val NEAR_MAX_DISTANCE_METERS: Float = 4f
        const val ESCALATION_STEP_MS: Long = 5_000L
        const val MAX_ESCALATION: Int = 3
        private const val MAX_CHIMES_PER_UPDATE: Int = 64

        /** Log-distance path-loss estimate in meters for a BLE [rssiDbm]. */
        fun estimateDistanceMeters(
            rssiDbm: Int,
            txPowerAt1mDbm: Float = TX_POWER_AT_1M_DBM,
            pathLossExponent: Float = PATH_LOSS_EXPONENT,
        ): Float {
            val n = pathLossExponent.coerceAtLeast(0.5f)
            val exponent = (txPowerAt1mDbm - rssiDbm.toFloat()) / (10f * n)
            return 10.0.pow(exponent.toDouble()).toFloat().coerceIn(0.05f, 1_000f)
        }

        /** Maps a BLE RSSI reading to a distance band (<1 m, 1–4 m, >4 m). */
        fun bandForRssi(
            rssiDbm: Int,
            txPowerAt1mDbm: Float = TX_POWER_AT_1M_DBM,
            pathLossExponent: Float = PATH_LOSS_EXPONENT,
        ): RssiBand {
            val distance = estimateDistanceMeters(rssiDbm, txPowerAt1mDbm, pathLossExponent)
            return when {
                distance < IMMEDIATE_MAX_DISTANCE_METERS -> RssiBand.IMMEDIATE
                distance <= NEAR_MAX_DISTANCE_METERS -> RssiBand.NEAR
                else -> RssiBand.FAR
            }
        }

        /** Base chime cadence per band (ms). */
        fun baseIntervalFor(band: RssiBand): Long = when (band) {
            RssiBand.IMMEDIATE -> 1_800L
            RssiBand.NEAR -> 1_200L
            RssiBand.FAR -> 700L
        }

        /** Chime cadence after time-based escalation (ms). */
        fun intervalFor(band: RssiBand, escalationLevel: Int): Long {
            val level = escalationLevel.coerceIn(0, MAX_ESCALATION)
            return (baseIntervalFor(band) - level * 160L).coerceAtLeast(250L)
        }

        /** Distinct chime pitch per band (Hz). */
        fun toneFor(band: RssiBand): Int = when (band) {
            RssiBand.IMMEDIATE -> 660
            RssiBand.NEAR -> 880
            RssiBand.FAR -> 1_100
        }

        /** Chime loudness 0..1 escalating with band urgency and elapsed time. */
        fun volumeFor(band: RssiBand, escalationLevel: Int): Float {
            val base = when (band) {
                RssiBand.IMMEDIATE -> 0.35f
                RssiBand.NEAR -> 0.6f
                RssiBand.FAR -> 0.85f
            }
            val level = escalationLevel.coerceIn(0, MAX_ESCALATION)
            return (base + level * 0.05f).coerceAtMost(1f)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Wear / tether / proximity manager
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Glasses-off auto-sleep, tether-cable detach guard and compute-puck proximity
 * manager for XREAL Aura.
 *
 * State machine:
 * ```
 * WORN_ACTIVE
 *   └─ proximity far for 1.5 s ──> DOFFED_STANDBY (panels paused, Micro-OLED off)
 *        └─ idle for 5 min ──────> DEEP_SLEEP
 *             └─ USB-C unplug ───> TETHER_DISCONNECTED
 * proximity near held 350 ms from DOFFED_STANDBY / DEEP_SLEEP ──> WORN_ACTIVE
 * USB-C replug within 15 min ──> restores exact session and returns to WORN_ACTIVE
 * ```
 *
 * All time inputs are monotonic milliseconds supplied by the caller (for
 * example `SystemClock.elapsedRealtime()` on device), which keeps the manager
 * deterministic and unit-testable.
 */
class AuraWearStateManager(
    removalDebounceMs: Long = DEFAULT_REMOVAL_DEBOUNCE_MS,
    wearDebounceMs: Long = DEFAULT_WEAR_DEBOUNCE_MS,
    deepSleepIdleMs: Long = DEFAULT_DEEP_SLEEP_IDLE_MS,
    autoLockTimeoutMs: Long = DEFAULT_AUTO_LOCK_TIMEOUT_MS,
    reconnectWindowMs: Long = DEFAULT_RECONNECT_WINDOW_MS,
    initialWindowPoses: Map<String, SpatialPose> = emptyMap(),
    initialDimmingLevel: Int = 2,
    initialSessionId: String = "session-default",
    val burnInGuard: OledBurnInGuard = OledBurnInGuard(),
    val findMyBeacon: FindMyPuckBeacon = FindMyPuckBeacon(),
    private val onEvent: (AuraWearEvent) -> Unit = {},
) {
    private val removalDebounce: Long = removalDebounceMs.coerceAtLeast(0L)
    private val wearDebounce: Long = wearDebounceMs.coerceAtLeast(0L)
    private val deepSleepIdle: Long = deepSleepIdleMs.coerceAtLeast(0L)
    private val autoLockTimeout: Long = autoLockTimeoutMs.coerceAtLeast(0L)
    private val reconnectWindow: Long = reconnectWindowMs.coerceAtLeast(0L)

    private val initialDimming = initialDimmingLevel.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)

    private val _state = MutableStateFlow(
        AuraWearState(
            wearState = WearState.WORN_ACTIVE,
            microOledOn = true,
            panelsPaused = false,
            dimmingLevel = initialDimming,
            savedDimmingLevel = initialDimming,
            windowPoses = initialWindowPoses.toMap(),
            savedWindowPoses = initialWindowPoses.toMap(),
            savedActiveWindowId = null,
            sessionId = initialSessionId,
            proximityNear = true,
            tetherConnected = true,
            tetherHealth = TetherHealth.HEALTHY,
            burnIn = burnInGuard.state.value,
            findMyBeacon = findMyBeacon.state.value,
        ),
    )

    /** Primary observable state of the manager. */
    val state: StateFlow<AuraWearState> = _state

    /** Alias for [state] for callers that prefer an explicit name. */
    val wearState: StateFlow<AuraWearState> get() = _state

    val current: AuraWearState get() = _state.value

    private var onHeadSinceMs: Long? = null
    private var disconnectCheckpoint: AuraWorkspaceCheckpoint? = null

    /** The checkpoint captured on the most recent cable detach, if any. */
    val pendingCheckpoint: AuraWorkspaceCheckpoint? get() = disconnectCheckpoint

    // ── Proximity sensor & wear state machine ──────────────────────────────

    /**
     * Feeds a proximity sensor sample.
     *
     * Near → far starts the 1.5 s removal debounce. Near samples held for
     * 350 ms wake the glasses from standby/deep sleep.
     */
    fun onProximity(nowMs: Long, proximityNear: Boolean) {
        if (nowMs < 0L) return
        val st = _state.value
        if (proximityNear) {
            when (st.wearState) {
                WearState.WORN_ACTIVE -> {
                    onHeadSinceMs = null
                    update(nowMs) {
                        it.copy(
                            proximityNear = true,
                            lastActiveAtMs = if (it.locked) it.lastActiveAtMs else nowMs,
                        )
                    }
                }

                WearState.REMOVING_DEBOUNCE -> {
                    onHeadSinceMs = null
                    update(nowMs) {
                        it.copy(
                            wearState = WearState.WORN_ACTIVE,
                            proximityNear = true,
                            removalStartedAtMs = null,
                            microOledOn = true,
                            panelsPaused = false,
                            lastActiveAtMs = if (it.locked) it.lastActiveAtMs else nowMs,
                        )
                    }
                    emit(AuraWearEvent.StateChanged(WearState.REMOVING_DEBOUNCE, WearState.WORN_ACTIVE, nowMs))
                }

                WearState.DOFFED_STANDBY,
                WearState.DEEP_SLEEP,
                -> {
                    if (onHeadSinceMs == null) onHeadSinceMs = nowMs
                    val since = onHeadSinceMs!!
                    update(nowMs) { it.copy(proximityNear = true) }
                    if (nowMs - since >= wearDebounce) wake(nowMs)
                }

                WearState.TETHER_DISCONNECTED -> {
                    if (onHeadSinceMs == null) onHeadSinceMs = nowMs
                    update(nowMs) { it.copy(proximityNear = true) }
                }
            }
        } else {
            onHeadSinceMs = null
            when (st.wearState) {
                WearState.WORN_ACTIVE -> {
                    update(nowMs) {
                        it.copy(
                            wearState = WearState.REMOVING_DEBOUNCE,
                            proximityNear = false,
                            removalStartedAtMs = nowMs,
                            lastActiveAtMs = nowMs,
                        )
                    }
                    emit(AuraWearEvent.StateChanged(WearState.WORN_ACTIVE, WearState.REMOVING_DEBOUNCE, nowMs))
                }

                else -> update(nowMs) { it.copy(proximityNear = false) }
            }
        }
    }

    /** Alias for [onProximity]. */
    fun onProximitySample(nowMs: Long, proximityNear: Boolean) = onProximity(nowMs, proximityNear)

    /**
     * Advances all time-based transitions: removal debounce, deep sleep,
     * auto-lock, proximity wake hold and Find-My escalation/chimes.
     */
    fun tick(nowMs: Long) {
        if (nowMs < 0L) return

        var st = _state.value
        if (st.wearState == WearState.WORN_ACTIVE) {
            update(nowMs) {
                it.copy(lastActiveAtMs = if (it.locked) it.lastActiveAtMs else nowMs)
            }
        }

        st = _state.value
        if (st.wearState == WearState.REMOVING_DEBOUNCE) {
            val removalStart = st.removalStartedAtMs ?: nowMs
            if (nowMs - removalStart >= removalDebounce) {
                val logicalDoffAt = removalStart + removalDebounce
                enterDoffedStandby(nowMs, logicalDoffAt)
            }
        }

        st = _state.value
        if (st.wearState == WearState.DOFFED_STANDBY) {
            val since = st.standbySinceMs ?: nowMs
            if (nowMs - since >= deepSleepIdle) enterDeepSleep(nowMs)
        }

        st = _state.value
        if (st.wearState != WearState.WORN_ACTIVE &&
            !st.locked &&
            nowMs - st.lastActiveAtMs >= autoLockTimeout
        ) {
            update(nowMs) { it.copy(locked = true, pendingBiometricReauth = true) }
            emit(AuraWearEvent.BiometricReauthRequired(nowMs))
        }

        st = _state.value
        val heldSince = onHeadSinceMs
        if (heldSince != null &&
            st.proximityNear &&
            (st.wearState == WearState.DOFFED_STANDBY || st.wearState == WearState.DEEP_SLEEP) &&
            nowMs - heldSince >= wearDebounce
        ) {
            wake(nowMs)
        }

        tickFindMy(nowMs)
        syncBurnIn()

        if (_state.value.updatedAtMs != nowMs) {
            update(nowMs) { it }
        }
    }

    /** Records explicit user activity while worn, refreshing auto-lock idle time. */
    fun recordUserActivity(nowMs: Long) {
        val st = _state.value
        if (st.wearState == WearState.WORN_ACTIVE && !st.locked) {
            update(nowMs) { it.copy(lastActiveAtMs = nowMs) }
        }
    }

    /** Clears the biometric re-auth prompt after successful authentication. */
    fun confirmBiometricReauth(nowMs: Long) {
        val st = _state.value
        if (!st.locked && !st.pendingBiometricReauth) return
        update(nowMs) {
            it.copy(
                locked = false,
                pendingBiometricReauth = false,
                lastActiveAtMs = nowMs,
            )
        }
        emit(AuraWearEvent.BiometricReauthConfirmed(nowMs))
    }

    // ── Workspace pose / dimming updates ───────────────────────────────────

    fun updateWindowPoses(poses: Map<String, SpatialPose>, nowMs: Long = _state.value.updatedAtMs) {
        update(nowMs) {
            it.copy(windowPoses = poses.toMap(), savedWindowPoses = it.savedWindowPoses)
        }
    }

    fun setWindowPose(
        windowId: String,
        pose: SpatialPose,
        nowMs: Long = _state.value.updatedAtMs,
    ) {
        update(nowMs) {
            it.copy(windowPoses = it.windowPoses + (windowId to pose))
        }
    }

    fun removeWindowPose(windowId: String, nowMs: Long = _state.value.updatedAtMs) {
        update(nowMs) {
            it.copy(windowPoses = it.windowPoses - windowId)
        }
    }

    fun setActiveWindow(windowId: String?, nowMs: Long = _state.value.updatedAtMs) {
        update(nowMs) { it.copy(activeWindowId = windowId) }
    }

    fun setDimmingLevel(level: Int, nowMs: Long = _state.value.updatedAtMs) {
        update(nowMs) { it.copy(dimmingLevel = level.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)) }
    }

    fun setSessionId(sessionId: String, nowMs: Long = _state.value.updatedAtMs) {
        update(nowMs) { it.copy(sessionId = sessionId) }
    }

    // ── OLED burn-in protection ────────────────────────────────────────────

    /** Feeds a presentation frame to the burn-in guard (only while OLED is on). */
    fun onPresentationFrame(nowMs: Long, staticUi: Boolean = true) {
        val st = _state.value
        val panelOn = st.microOledOn && !st.panelsPaused
        val before = burnInGuard.state.value
        burnInGuard.onFrame(nowMs, staticUi, panelOn)
        val after = burnInGuard.state.value
        update(nowMs) { it.copy(burnIn = after) }
        val delta = after.totalDriftEvents - before.totalDriftEvents
        if (delta > 0) {
            for (i in 0 until delta) {
                val sequence = before.driftSequence + i + 1
                val (dx, dy) = OledBurnInGuard.orbitOffset(sequence)
                emit(AuraWearEvent.OledDriftEmitted(dx, dy, sequence, nowMs))
            }
        }
    }

    /** Feeds desk-stationary + sensor-occlusion telemetry to the guard. */
    fun onDeskStationary(nowMs: Long, stationary: Boolean, sensorOccluded: Boolean) {
        val before = burnInGuard.state.value
        burnInGuard.onStationary(nowMs, stationary, sensorOccluded)
        val after = burnInGuard.state.value
        update(nowMs) { it.copy(burnIn = after) }
        if (after.screensaverActive != before.screensaverActive) {
            emit(AuraWearEvent.OledScreensaverChanged(after.screensaverActive, nowMs))
        }
    }

    private fun syncBurnIn() {
        val guardState = burnInGuard.state.value
        if (_state.value.burnIn != guardState) {
            update(_state.value.updatedAtMs) { it.copy(burnIn = guardState) }
        }
    }

    // ── Tether USB-C health & detach recovery ──────────────────────────────

    /**
     * Updates USB-C link telemetry while the tether is attached.
     * Returns the classified [TetherHealth].
     */
    fun onTetherTelemetry(nowMs: Long, voltageMv: Int, negotiationComplete: Boolean): TetherHealth {
        val st = _state.value
        if (!st.tetherConnected || st.wearState == WearState.TETHER_DISCONNECTED) {
            return st.tetherHealth
        }
        val health = classifyTetherHealth(voltageMv, negotiationComplete)
        val changed = health != st.tetherHealth ||
            voltageMv != st.tetherVoltageMv ||
            negotiationComplete != st.tetherNegotiationComplete
        if (changed) {
            update(nowMs) {
                it.copy(
                    tetherHealth = health,
                    tetherVoltageMv = voltageMv,
                    tetherNegotiationComplete = negotiationComplete,
                )
            }
        } else {
            update(nowMs) { it }
        }
        if (health != st.tetherHealth) {
            emit(AuraWearEvent.TetherHealthChanged(health, voltageMv, negotiationComplete, nowMs))
        }
        return health
    }

    /**
     * Handles a USB-C cable detach.
     *
     * An unexpected detach ([expected] = false) captures an emergency
     * workspace checkpoint and extends the 15-minute session resume window.
     */
    fun onTetherDetached(nowMs: Long, expected: Boolean = false) {
        val st = _state.value
        if (st.wearState == WearState.TETHER_DISCONNECTED) return
        val from = st.wearState
        val wasWorn = from == WearState.WORN_ACTIVE || from == WearState.REMOVING_DEBOUNCE
        val checkpoint = AuraWorkspaceCheckpoint(
            sessionId = st.sessionId,
            capturedAtMs = nowMs,
            windowPoses = st.windowPoses.toMap(),
            dimmingLevel = st.dimmingLevel,
            activeWindowId = st.activeWindowId,
            wasWorn = wasWorn,
            emergency = !expected,
        )
        disconnectCheckpoint = checkpoint
        onHeadSinceMs = null
        burnInGuard.onPanelPowerChanged(false, nowMs)
        val wasOledOn = st.microOledOn
        val deadline = nowMs + reconnectWindow
        update(nowMs) {
            it.copy(
                wearState = WearState.TETHER_DISCONNECTED,
                microOledOn = false,
                panelsPaused = true,
                tetherConnected = false,
                tetherHealth = TetherHealth.DISCONNECTED,
                tetherNegotiationComplete = false,
                savedWindowPoses = checkpoint.windowPoses,
                savedDimmingLevel = checkpoint.dimmingLevel,
                savedActiveWindowId = checkpoint.activeWindowId,
                emergencyCheckpoint = if (!expected) checkpoint else it.emergencyCheckpoint,
                disconnectedAtMs = nowMs,
                checkpointRestorableUntilMs = deadline,
                removalStartedAtMs = null,
                standbySinceMs = null,
                deepSleepSinceMs = null,
                lastActiveAtMs = if (from == WearState.WORN_ACTIVE) nowMs else it.lastActiveAtMs,
                burnIn = burnInGuard.state.value,
            )
        }
        emit(AuraWearEvent.StateChanged(from, WearState.TETHER_DISCONNECTED, nowMs))
        if (wasOledOn) emit(AuraWearEvent.MicroOledPowerChanged(false, nowMs))
        if (!expected) {
            emit(AuraWearEvent.WorkspaceCheckpointSaved(checkpoint))
            emit(AuraWearEvent.TetherEmergencyDetach(checkpoint, nowMs, deadline))
        }
    }

    /**
     * Handles a USB-C cable attach.
     *
     * If the cable was detached and re-attached within the reconnect window
     * (15 min by default), the exact session checkpoint is restored and, when
     * the glasses were being worn, the Micro-OLED wakes back to WORN_ACTIVE.
     * Otherwise the glasses settle in DOFFED_STANDBY with the checkpoint
     * discarded.
     */
    fun onTetherAttached(
        nowMs: Long,
        voltageMv: Int = DEFAULT_USB_C_NOMINAL_MV,
        negotiationComplete: Boolean = true,
    ): TetherHealth {
        val health = classifyTetherHealth(voltageMv, negotiationComplete)
        val st = _state.value
        if (st.wearState != WearState.TETHER_DISCONNECTED) {
            update(nowMs) {
                it.copy(
                    tetherConnected = true,
                    tetherHealth = health,
                    tetherVoltageMv = voltageMv,
                    tetherNegotiationComplete = negotiationComplete,
                )
            }
            emit(AuraWearEvent.TetherConnected(nowMs, voltageMv))
            return health
        }

        val checkpoint = disconnectCheckpoint
        val detachedAt = st.disconnectedAtMs
        val withinWindow = detachedAt != null &&
            nowMs >= detachedAt &&
            nowMs - detachedAt <= reconnectWindow

        if (checkpoint != null && withinWindow) {
            val lockElapsed = nowMs - st.lastActiveAtMs >= autoLockTimeout
            val shouldLock = st.locked || lockElapsed
            val wasPending = st.pendingBiometricReauth
            disconnectCheckpoint = null
            onHeadSinceMs = null
            burnInGuard.onPanelPowerChanged(true, nowMs)
            update(nowMs) {
                it.copy(
                    wearState = WearState.WORN_ACTIVE,
                    microOledOn = true,
                    panelsPaused = false,
                    proximityNear = true,
                    tetherConnected = true,
                    tetherHealth = health,
                    tetherVoltageMv = voltageMv,
                    tetherNegotiationComplete = negotiationComplete,
                    windowPoses = checkpoint.windowPoses.toMap(),
                    dimmingLevel = checkpoint.dimmingLevel,
                    activeWindowId = checkpoint.activeWindowId,
                    sessionId = checkpoint.sessionId,
                    savedWindowPoses = checkpoint.windowPoses.toMap(),
                    savedDimmingLevel = checkpoint.dimmingLevel,
                    savedActiveWindowId = checkpoint.activeWindowId,
                    emergencyCheckpoint = null,
                    disconnectedAtMs = null,
                    checkpointRestorableUntilMs = null,
                    removalStartedAtMs = null,
                    standbySinceMs = null,
                    deepSleepSinceMs = null,
                    locked = shouldLock,
                    pendingBiometricReauth = wasPending || lockElapsed,
                    lastActiveAtMs = if (shouldLock) it.lastActiveAtMs else nowMs,
                    burnIn = burnInGuard.state.value,
                )
            }
            emit(AuraWearEvent.StateChanged(WearState.TETHER_DISCONNECTED, WearState.WORN_ACTIVE, nowMs))
            emit(AuraWearEvent.MicroOledPowerChanged(true, nowMs))
            emit(AuraWearEvent.TetherConnected(nowMs, voltageMv))
            emit(AuraWearEvent.SessionRestored(checkpoint, true, nowMs, lockElapsed))
            if (lockElapsed && !st.locked) emit(AuraWearEvent.BiometricReauthRequired(nowMs))
            return health
        }

        // Window expired (or no checkpoint): do not resume the old session.
        disconnectCheckpoint = null
        onHeadSinceMs = null
        update(nowMs) {
            it.copy(
                wearState = WearState.DOFFED_STANDBY,
                microOledOn = false,
                panelsPaused = true,
                proximityNear = false,
                tetherConnected = true,
                tetherHealth = health,
                tetherVoltageMv = voltageMv,
                tetherNegotiationComplete = negotiationComplete,
                emergencyCheckpoint = null,
                disconnectedAtMs = null,
                checkpointRestorableUntilMs = null,
                savedWindowPoses = emptyMap(),
                savedActiveWindowId = null,
                removalStartedAtMs = null,
                standbySinceMs = nowMs,
                deepSleepSinceMs = null,
                burnIn = burnInGuard.state.value,
            )
        }
        emit(AuraWearEvent.StateChanged(WearState.TETHER_DISCONNECTED, WearState.DOFFED_STANDBY, nowMs))
        emit(AuraWearEvent.TetherConnected(nowMs, voltageMv))
        return health
    }

    /** True when the detached session can still be resumed at [nowMs]. */
    fun canResumeSession(nowMs: Long): Boolean {
        val st = _state.value
        val detachedAt = st.disconnectedAtMs ?: return false
        return st.wearState == WearState.TETHER_DISCONNECTED &&
            disconnectCheckpoint != null &&
            nowMs >= detachedAt &&
            nowMs - detachedAt <= reconnectWindow
    }

    // ── Find-My-Puck / glasses acoustic chime ──────────────────────────────

    /** Starts the escalating Find-My chime beacon. */
    fun startFindMyPuck(nowMs: Long, rssiDbm: Int) {
        val beacon = findMyBeacon.start(nowMs, rssiDbm)
        update(nowMs) { it.copy(findMyBeacon = beacon) }
        beacon.band?.let { emit(AuraWearEvent.FindMyStarted(it, rssiDbm, nowMs)) }
        beacon.band?.let {
            if (beacon.chimeCount > 0) {
                emit(AuraWearEvent.FindMyChimeTriggered(it, beacon.escalationLevel, beacon.chimeCount, nowMs))
            }
        }
    }

    /** Updates the beacon with a fresh BLE RSSI scan result. */
    fun updateFindMyRssi(nowMs: Long, rssiDbm: Int) {
        val before = findMyBeacon.state.value
        if (!before.active) return
        val after = findMyBeacon.update(nowMs, rssiDbm)
        update(nowMs) { it.copy(findMyBeacon = after) }
        if (after.chimeCount > before.chimeCount) {
            after.band?.let {
                emit(AuraWearEvent.FindMyChimeTriggered(it, after.escalationLevel, after.chimeCount, nowMs))
            }
        }
    }

    /** Stops the Find-My beacon. */
    fun stopFindMyPuck(nowMs: Long) {
        if (!findMyBeacon.state.value.active) return
        findMyBeacon.stop()
        update(nowMs) { it.copy(findMyBeacon = findMyBeacon.state.value) }
        emit(AuraWearEvent.FindMyStopped(nowMs))
    }

    private fun tickFindMy(nowMs: Long) {
        val before = findMyBeacon.state.value
        if (!before.active) return
        val rssi = before.rssiDbm ?: return
        val after = findMyBeacon.update(nowMs, rssi)
        update(nowMs) { it.copy(findMyBeacon = after) }
        if (after.chimeCount > before.chimeCount) {
            after.band?.let {
                emit(AuraWearEvent.FindMyChimeTriggered(it, after.escalationLevel, after.chimeCount, nowMs))
            }
        }
    }

    // ── Internal transitions ───────────────────────────────────────────────

    private fun enterDoffedStandby(nowMs: Long, logicalDoffAtMs: Long) {
        val st = _state.value
        val from = st.wearState
        burnInGuard.onPanelPowerChanged(false, nowMs)
        update(nowMs) {
            it.copy(
                wearState = WearState.DOFFED_STANDBY,
                microOledOn = false,
                panelsPaused = true,
                savedWindowPoses = it.windowPoses.toMap(),
                savedDimmingLevel = it.dimmingLevel,
                savedActiveWindowId = it.activeWindowId,
                removalStartedAtMs = null,
                standbySinceMs = logicalDoffAtMs,
                deepSleepSinceMs = null,
                burnIn = burnInGuard.state.value,
            )
        }
        emit(AuraWearEvent.StateChanged(from, WearState.DOFFED_STANDBY, nowMs))
        emit(AuraWearEvent.MicroOledPowerChanged(false, nowMs))
    }

    private fun enterDeepSleep(nowMs: Long) {
        val st = _state.value
        val from = st.wearState
        update(nowMs) {
            it.copy(
                wearState = WearState.DEEP_SLEEP,
                microOledOn = false,
                panelsPaused = true,
                deepSleepSinceMs = nowMs,
            )
        }
        emit(AuraWearEvent.StateChanged(from, WearState.DEEP_SLEEP, nowMs))
    }

    private fun wake(nowMs: Long) {
        val st = _state.value
        if (st.wearState != WearState.DOFFED_STANDBY && st.wearState != WearState.DEEP_SLEEP) return
        val from = st.wearState
        val lockElapsed = nowMs - st.lastActiveAtMs >= autoLockTimeout
        val shouldLock = st.locked || lockElapsed
        val restorePoses = if (st.savedWindowPoses.isNotEmpty()) st.savedWindowPoses else st.windowPoses
        val restoreDimming = st.savedDimmingLevel
        val restoreActive = st.savedActiveWindowId ?: st.activeWindowId
        val wasLocked = st.locked
        val wasPending = st.pendingBiometricReauth
        onHeadSinceMs = null
        burnInGuard.onPanelPowerChanged(true, nowMs)
        update(nowMs) {
            it.copy(
                wearState = WearState.WORN_ACTIVE,
                microOledOn = true,
                panelsPaused = false,
                proximityNear = true,
                windowPoses = restorePoses.toMap(),
                dimmingLevel = restoreDimming,
                activeWindowId = restoreActive,
                locked = shouldLock,
                pendingBiometricReauth = wasPending || lockElapsed,
                removalStartedAtMs = null,
                standbySinceMs = null,
                deepSleepSinceMs = null,
                lastActiveAtMs = if (shouldLock) it.lastActiveAtMs else nowMs,
                burnIn = burnInGuard.state.value,
            )
        }
        emit(AuraWearEvent.StateChanged(from, WearState.WORN_ACTIVE, nowMs))
        emit(AuraWearEvent.MicroOledPowerChanged(true, nowMs))
        if (lockElapsed && !wasLocked) emit(AuraWearEvent.BiometricReauthRequired(nowMs))
    }

    private fun update(nowMs: Long, transform: (AuraWearState) -> AuraWearState) {
        _state.value = transform(_state.value).copy(updatedAtMs = nowMs)
    }

    private fun emit(event: AuraWearEvent) {
        onEvent(event)
    }

    companion object {
        const val DEFAULT_REMOVAL_DEBOUNCE_MS: Long = 1_500L
        const val DEFAULT_WEAR_DEBOUNCE_MS: Long = 350L
        const val DEFAULT_DEEP_SLEEP_IDLE_MS: Long = 5 * 60 * 1000L
        const val DEFAULT_AUTO_LOCK_TIMEOUT_MS: Long = 5 * 60 * 1000L
        const val DEFAULT_RECONNECT_WINDOW_MS: Long = 15 * 60 * 1000L
        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = 5

        /** USB-C PD voltage bounds considered safe for the compute puck link. */
        const val USB_C_VOLTAGE_MIN_MV: Int = 4_500
        const val USB_C_VOLTAGE_MAX_MV: Int = 21_000
        const val DEFAULT_USB_C_NOMINAL_MV: Int = 15_000

        /** Classifies USB-C link health from voltage and PD negotiation state. */
        fun classifyTetherHealth(voltageMv: Int, negotiationComplete: Boolean): TetherHealth = when {
            voltageMv < USB_C_VOLTAGE_MIN_MV || voltageMv > USB_C_VOLTAGE_MAX_MV -> TetherHealth.UNSTABLE
            !negotiationComplete -> TetherHealth.DEGRADED
            else -> TetherHealth.HEALTHY
        }
    }
}

package com.bloodaura.app

import com.bloodaura.core.connectivity.BeamHandoffStatus
import com.bloodaura.core.connectivity.BeamPayloadKind
import com.bloodaura.core.connectivity.BeamRiskLevel
import com.bloodaura.core.connectivity.SpatialBeamHandoffEngine
import com.bloodaura.core.hardware.AuraWearStateManager
import com.bloodaura.core.hardware.ComputePuckPowerGovernor
import com.bloodaura.core.hardware.PowerProfile
import com.bloodaura.core.hardware.WearState
import com.bloodaura.core.optics.AmbientLuxDimmerEngine
import com.bloodaura.core.optics.AmbientLuxMode
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.security.AuraUserProfile
import com.bloodaura.core.security.BiometricLockState
import com.bloodaura.core.security.MultiUserBiometricVault
import com.bloodaura.core.security.UserProfileRole
import com.bloodaura.core.travel.TravelHorizonStabilizer
import com.bloodaura.core.travel.TravelVehicleMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Verdict produced for the most recent inbound spatial beam payload.
 *
 * [routedCommands] is populated only when the handoff engine classified the
 * payload as [BeamHandoffStatus.READY]. Payloads that need confirmation stay
 * unrouted until the user confirms them, and blocked payloads never produce
 * commands.
 */
data class BeamVerdict(
    val entryId: String,
    val allowed: Boolean,
    val riskLevel: BeamRiskLevel,
    val requiresConfirmation: Boolean,
    val handoffStatus: BeamHandoffStatus,
    val payloadKind: BeamPayloadKind,
    val routedCommands: List<AuraCommand> = emptyList(),
    val reasons: List<String> = emptyList(),
)

/**
 * Unified observable summary of the XREAL Aura everyday-wear ecosystem:
 * active profile/lock state, wear state, ambient-lux dimming recommendation,
 * travel stabilizer mode with power profile recommendation, and the most
 * recent beam security verdict.
 */
data class EcosystemSnapshot(
    val activeUserRole: UserProfileRole = UserProfileRole.OWNER,
    val activeUserId: String = AuraUserProfile.DEFAULT_OWNER_ID,
    val guestSessionActive: Boolean = false,
    val guestWipeCount: Int = 0,
    val lockState: BiometricLockState = BiometricLockState.LOCKED,
    val wearState: WearState = WearState.WORN_ACTIVE,
    val isOnHead: Boolean = true,
    val microOledOn: Boolean = true,
    val dimmingMode: AmbientLuxMode = AmbientLuxMode.AR_WALKING_SAFE,
    val ambientLux: Double = 10.0,
    val recommendedDimmingLevel: Int = 0,
    val recommendedOledNits: Float = 40f,
    val currentDimmingLevel: Int = 0,
    val currentOledNits: Float = 40f,
    val travelMode: TravelVehicleMode = TravelVehicleMode.STATIONARY_6DOF,
    val recommendedPowerProfile: PowerProfile = PowerProfile.BALANCED_90HZ,
    val activePowerProfile: PowerProfile = PowerProfile.BALANCED_90HZ,
    val effectiveRefreshHz: Int = 90,
    val lastBeamVerdict: BeamVerdict? = null,
)

/**
 * Coordinates the everyday-wear hardware/ecosystem reactions of XREAL Aura:
 *
 * - Wear/proximity transitions flow through [AuraWearStateManager]; when the
 *   glasses enter standby/deep sleep or lose their tether, the active guest
 *   session is wiped and locked through [MultiUserBiometricVault].
 * - Ambient illuminance samples drive [AmbientLuxDimmerEngine] for the
 *   electrochromic lens level and Micro-OLED brightness recommendation.
 * - Travel mode selection applies the [TravelHorizonStabilizer] preset and
 *   recommends/applies an endurance-oriented [PowerProfile] on
 *   [ComputePuckPowerGovernor].
 * - Inbound beam payloads are parsed and validated by
 *   [SpatialBeamHandoffEngine]; dangerous schemes are blocked while safe URLs
 *   and `bloodaura://` deep links are routed to spatial commands.
 */
class AuraEcosystemCoordinator(
    ownerProfile: AuraUserProfile = AuraUserProfile(
        userId = AuraUserProfile.DEFAULT_OWNER_ID,
        displayName = "Owner",
        role = UserProfileRole.OWNER,
    ),
    val wearStateManager: AuraWearStateManager = AuraWearStateManager(),
    val biometricVault: MultiUserBiometricVault = MultiUserBiometricVault(ownerProfile),
    val ambientLuxDimmer: AmbientLuxDimmerEngine = AmbientLuxDimmerEngine(),
    val travelStabilizer: TravelHorizonStabilizer = TravelHorizonStabilizer(
        TravelVehicleMode.STATIONARY_6DOF,
    ),
    val powerGovernor: ComputePuckPowerGovernor = ComputePuckPowerGovernor(),
    val beamHandoffEngine: SpatialBeamHandoffEngine = SpatialBeamHandoffEngine(),
) {
    private val _state = MutableStateFlow(buildSnapshot())
    val state: StateFlow<EcosystemSnapshot> = _state

    init {
        refreshSnapshot()
    }

    /**
     * Feeds a proximity/wear change to [AuraWearStateManager] and advances its
     * debounce/deep-sleep clock to [nowMs].
     *
     * Once the wear state machine has actually doffed the glasses
     * (`DOFFED_STANDBY`, `DEEP_SLEEP` or `TETHER_DISCONNECTED`), the vault is
     * notified via [MultiUserBiometricVault.onGlassesRemoved], which locks the
     * puck and wipes any active guest demo session.
     */
    fun onGlassesWearChanged(nowMs: Long, proximityNear: Boolean): EcosystemSnapshot {
        wearStateManager.onProximity(nowMs, proximityNear)
        wearStateManager.tick(nowMs)
        val wear = wearStateManager.state.value
        if (isDoffed(wear.wearState)) {
            biometricVault.onGlassesRemoved()
        }
        return refreshSnapshot()
    }

    /**
     * Applies an ambient illuminance sample (lux) at [nowMs] to the automatic
     * dimmer and updates the recommended lens interval/brightness snapshot.
     */
    fun onAmbientLuxUpdated(lux: Double, nowMs: Long): EcosystemSnapshot {
        ambientLuxDimmer.onAmbientLuxSample(ambientLux = lux, timestampMillis = nowMs)
        return refreshSnapshot()
    }

    /**
     * Applies the stabilizer preset for [mode] and recommends/applies the
     * matching endurance power profile on the compute puck governor.
     */
    fun onTravelModeSelected(mode: TravelVehicleMode): EcosystemSnapshot {
        travelStabilizer.setMode(mode)
        powerGovernor.setProfile(recommendedPowerProfileFor(mode))
        return refreshSnapshot()
    }

    /**
     * Parses, validates and routes a raw inbound beam payload.
     *
     * Dangerous schemes (`javascript:`, `data:`, `file:`, …) and malformed or
     * lookalike/phishing URLs are gated by [SpatialBeamHandoffEngine]: blocked
     * entries return an empty command list and confirmation-gated entries are
     * not auto-routed. Safe web URLs and `bloodaura://` deep links are mapped
     * to spatial [AuraCommand]s.
     */
    fun onBeamPayloadReceived(rawPayload: String): BeamVerdict {
        val entry = beamHandoffEngine.submit(rawPayload)
        val commands = if (entry.status == BeamHandoffStatus.READY) {
            entry.commands
        } else {
            emptyList()
        }
        val verdict = BeamVerdict(
            entryId = entry.id,
            allowed = entry.assessment.allowed,
            riskLevel = entry.assessment.riskLevel,
            requiresConfirmation = entry.assessment.requiresConfirmation ||
                entry.status == BeamHandoffStatus.PENDING_CONFIRMATION,
            handoffStatus = entry.status,
            payloadKind = entry.payload.kind,
            routedCommands = commands,
            reasons = entry.assessment.reasons,
        )
        _state.value = buildSnapshot(lastBeamVerdict = verdict)
        return verdict
    }

    /**
     * Confirms a pending beam entry and returns its routed commands once the
     * user has explicitly approved it. Returns an empty list when the entry is
     * missing, blocked, already consumed, or still awaiting confirmation.
     */
    fun confirmBeamPayload(entryId: String): List<AuraCommand> {
        val commands = beamHandoffEngine.confirmAndConsume(entryId)
        refreshSnapshot()
        return commands
    }

    /** Recomputes and publishes the snapshot from the underlying components. */
    fun refreshSnapshot(): EcosystemSnapshot {
        val snapshot = buildSnapshot(lastBeamVerdict = _state.value.lastBeamVerdict)
        _state.value = snapshot
        return snapshot
    }

    private fun buildSnapshot(lastBeamVerdict: BeamVerdict? = null): EcosystemSnapshot {
        val vault = biometricVault.state.value
        val wear = wearStateManager.state.value
        val lux = ambientLuxDimmer.currentState
        val travelMode = travelStabilizer.mode
        val power = powerGovernor.state.value
        return EcosystemSnapshot(
            activeUserRole = vault.activeProfile.role,
            activeUserId = vault.activeProfile.userId,
            guestSessionActive = vault.guestSession != null,
            guestWipeCount = vault.guestWipeCount,
            lockState = vault.lockState,
            wearState = wear.wearState,
            isOnHead = wear.isOnHead,
            microOledOn = wear.microOledOn,
            dimmingMode = lux.mode,
            ambientLux = lux.ambientLux,
            recommendedDimmingLevel = lux.targetElectrochromicLevel,
            recommendedOledNits = lux.targetOledBrightnessNits,
            currentDimmingLevel = lux.electrochromicLevel,
            currentOledNits = lux.oledBrightnessNits,
            travelMode = travelMode,
            recommendedPowerProfile = recommendedPowerProfileFor(travelMode),
            activePowerProfile = power.profile,
            effectiveRefreshHz = power.effectiveRefreshHz,
            lastBeamVerdict = lastBeamVerdict,
        )
    }

    private fun isDoffed(wearState: WearState): Boolean = when (wearState) {
        WearState.WORN_ACTIVE,
        WearState.REMOVING_DEBOUNCE,
        -> false

        WearState.DOFFED_STANDBY,
        WearState.DEEP_SLEEP,
        WearState.TETHER_DISCONNECTED,
        -> true
    }

    companion object {
        /** Recommended puck power profile for a travel vehicle context. */
        fun recommendedPowerProfileFor(mode: TravelVehicleMode): PowerProfile = when (mode) {
            TravelVehicleMode.STATIONARY_6DOF -> PowerProfile.BALANCED_90HZ
            TravelVehicleMode.AIRPLANE_CABIN -> PowerProfile.FLIGHT_SAVER
            TravelVehicleMode.HIGH_SPEED_TRAIN,
            TravelVehicleMode.CAR_PASSENGER,
            -> PowerProfile.ENDURANCE_72HZ

            TravelVehicleMode.CUSTOM -> PowerProfile.BALANCED_90HZ
        }
    }
}

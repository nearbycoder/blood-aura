package com.bloodaura.app

import com.bloodaura.core.connectivity.BeamHandoffStatus
import com.bloodaura.core.connectivity.BeamPayloadKind
import com.bloodaura.core.connectivity.BeamRiskLevel
import com.bloodaura.core.hardware.PowerProfile
import com.bloodaura.core.hardware.WearState
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.security.AuraUserProfile
import com.bloodaura.core.security.BiometricLockState
import com.bloodaura.core.security.LockReason
import com.bloodaura.core.security.MultiUserBiometricVault
import com.bloodaura.core.security.UserProfileRole
import com.bloodaura.core.travel.TravelVehicleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraEcosystemCoordinatorTest {

    private fun ownerProfile() = AuraUserProfile(
        userId = "owner",
        displayName = "Owner",
        role = UserProfileRole.OWNER,
    )

    private fun unlockedVault(): MultiUserBiometricVault {
        val vault = MultiUserBiometricVault(ownerProfile())
        assertTrue(vault.beginBiometricUnlock())
        assertTrue(vault.completeBiometricUnlock(true))
        return vault
    }

    @Test
    fun guestSessionIsWipedWhenGlassesAreDoffed() {
        val vault = unlockedVault()
        val coordinator = AuraEcosystemCoordinator(
            ownerProfile = ownerProfile(),
            biometricVault = vault,
        )

        assertTrue(vault.startGuestDemo())
        assertTrue(vault.recordGuestBrowserTab("Private bank tab"))
        assertTrue(vault.pushGuestClipboard("secret token"))
        assertNotNull(vault.state.value.guestSession)
        coordinator.refreshSnapshot()
        assertTrue(coordinator.state.value.guestSessionActive)
        assertEquals(UserProfileRole.GUEST_DEMO, coordinator.state.value.activeUserRole)
        assertEquals(0, coordinator.state.value.guestWipeCount)

        // Proximity far only begins the removal debounce; the guest session and
        // owner vault stay untouched until the glasses actually doff.
        val removing = coordinator.onGlassesWearChanged(nowMs = 0L, proximityNear = false)
        assertEquals(WearState.REMOVING_DEBOUNCE, removing.wearState)
        assertTrue(removing.guestSessionActive)
        assertNotNull(vault.state.value.guestSession)
        assertEquals(BiometricLockState.UNLOCKED, vault.state.value.lockState)

        // Advancing past the 1.5 s removal debounce enters DOFFED_STANDBY and
        // triggers the guest auto-wipe plus instant vault lock.
        val doffed = coordinator.onGlassesWearChanged(nowMs = 2_000L, proximityNear = false)
        assertEquals(WearState.DOFFED_STANDBY, doffed.wearState)
        assertFalse(doffed.isOnHead)
        assertFalse(doffed.microOledOn)
        assertFalse(doffed.guestSessionActive)
        assertEquals(1, doffed.guestWipeCount)
        assertEquals(BiometricLockState.LOCKED, doffed.lockState)

        assertNull(vault.state.value.guestSession)
        assertEquals(1, vault.state.value.guestWipeCount)
        assertEquals(BiometricLockState.LOCKED, vault.state.value.lockState)
        assertEquals(LockReason.GLASSES_REMOVED, vault.state.value.lastLockReason)
    }

    @Test
    fun brightSunlightRaisesRecommendedElectrochromicAndOledLevels() {
        val coordinator = AuraEcosystemCoordinator()
        val baseline = coordinator.state.value

        // Direct midday sun (100 000 lux) in the default AR-walking-safe mode:
        // electrochromic dimming rises to its level-2 safety cap and the
        // Micro-OLED target boosts to the 1 050-nit ceiling.
        val firstSample = coordinator.onAmbientLuxUpdated(lux = 100_000.0, nowMs = 0L)
        assertEquals(100_000.0, firstSample.ambientLux, 1e-3)
        assertEquals(2, firstSample.recommendedDimmingLevel)
        assertEquals(1050f, firstSample.recommendedOledNits, 0.01f)
        assertTrue(
            firstSample.recommendedDimmingLevel > baseline.recommendedDimmingLevel,
        )
        assertTrue(
            firstSample.recommendedOledNits > baseline.recommendedOledNits,
        )

        // After the 1.2 s continuous-dwell window the committed lens level and
        // ramped OLED output also converge on the bright-sun target.
        val settled = coordinator.onAmbientLuxUpdated(lux = 100_000.0, nowMs = 2_000L)
        assertEquals(2, settled.currentDimmingLevel)
        assertTrue(settled.currentOledNits > 1000f)
        assertTrue(settled.currentOledNits >= baseline.currentOledNits)
        assertEquals(2, coordinator.ambientLuxDimmer.currentState.electrochromicLevel)
    }

    @Test
    fun dangerousJavascriptBeamIsRejectedWhileBloodAuraDeepLinkIsRouted() {
        val coordinator = AuraEcosystemCoordinator()

        val blocked = coordinator.onBeamPayloadReceived("javascript:alert(document.cookie)")
        assertFalse(blocked.allowed)
        assertEquals(BeamRiskLevel.BLOCKED, blocked.riskLevel)
        assertEquals(BeamHandoffStatus.BLOCKED, blocked.handoffStatus)
        assertTrue(blocked.routedCommands.isEmpty())
        assertTrue(blocked.reasons.any { it.contains("javascript:", ignoreCase = true) })
        assertEquals(blocked, coordinator.state.value.lastBeamVerdict)
        assertFalse(coordinator.state.value.lastBeamVerdict?.allowed ?: true)

        val deepLink = coordinator.onBeamPayloadReceived("bloodaura://mode/imax_cinema")
        assertTrue(deepLink.allowed)
        assertEquals(BeamPayloadKind.BLOOD_AURA_DEEPLINK, deepLink.payloadKind)
        assertEquals(BeamRiskLevel.SAFE, deepLink.riskLevel)
        assertEquals(BeamHandoffStatus.READY, deepLink.handoffStatus)
        assertFalse(deepLink.requiresConfirmation)
        assertEquals(1, deepLink.routedCommands.size)
        val command = deepLink.routedCommands.single()
        assertTrue(command is SwitchModeCommand)
        assertEquals(AuraMode.IMAX_CINEMA, (command as SwitchModeCommand).mode)
        assertEquals(deepLink, coordinator.state.value.lastBeamVerdict)

        val safeUrl = coordinator.onBeamPayloadReceived(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        assertTrue(safeUrl.allowed)
        assertEquals(BeamPayloadKind.WEB_URL, safeUrl.payloadKind)
        assertEquals(BeamHandoffStatus.READY, safeUrl.handoffStatus)
        assertTrue(safeUrl.routedCommands.isNotEmpty())

        // Lookalike phishing domain requires explicit confirmation and is not
        // auto-routed, even though the validator does not hard-block it.
        val phishing = coordinator.onBeamPayloadReceived(
            "https://youtub3.com/watch?v=dQw4w9WgXcQ",
        )
        assertTrue(phishing.allowed)
        assertEquals(BeamRiskLevel.WARNING, phishing.riskLevel)
        assertTrue(phishing.requiresConfirmation)
        assertEquals(BeamHandoffStatus.PENDING_CONFIRMATION, phishing.handoffStatus)
        assertTrue(phishing.routedCommands.isEmpty())
    }

    @Test
    fun travelModeSelectionCoordinatesStabilizerAndEndurancePowerProfile() {
        val coordinator = AuraEcosystemCoordinator()

        val airplane = coordinator.onTravelModeSelected(TravelVehicleMode.AIRPLANE_CABIN)
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN, airplane.travelMode)
        assertEquals(TravelVehicleMode.AIRPLANE_CABIN, coordinator.travelStabilizer.mode)
        assertEquals(PowerProfile.FLIGHT_SAVER, airplane.recommendedPowerProfile)
        assertEquals(PowerProfile.FLIGHT_SAVER, airplane.activePowerProfile)
        assertEquals(PowerProfile.FLIGHT_SAVER, coordinator.powerGovernor.state.value.profile)
        assertEquals(72, airplane.effectiveRefreshHz)
        assertEquals(1.0, coordinator.travelStabilizer.config.horizonLockStrength, 1e-6)

        val train = coordinator.onTravelModeSelected(TravelVehicleMode.HIGH_SPEED_TRAIN)
        assertEquals(TravelVehicleMode.HIGH_SPEED_TRAIN, train.travelMode)
        assertEquals(TravelVehicleMode.HIGH_SPEED_TRAIN, coordinator.travelStabilizer.mode)
        assertEquals(PowerProfile.ENDURANCE_72HZ, train.recommendedPowerProfile)
        assertEquals(PowerProfile.ENDURANCE_72HZ, coordinator.powerGovernor.state.value.profile)
        assertEquals(0.90, coordinator.travelStabilizer.config.horizonLockStrength, 1e-6)

        val stationary = coordinator.onTravelModeSelected(TravelVehicleMode.STATIONARY_6DOF)
        assertEquals(TravelVehicleMode.STATIONARY_6DOF, stationary.travelMode)
        assertEquals(PowerProfile.BALANCED_90HZ, stationary.recommendedPowerProfile)
        assertEquals(PowerProfile.BALANCED_90HZ, coordinator.powerGovernor.state.value.profile)
        assertEquals(0.0, coordinator.travelStabilizer.config.horizonLockStrength, 1e-6)
        assertEquals(90, stationary.effectiveRefreshHz)
        assertEquals(stationary, coordinator.state.value)
    }
}

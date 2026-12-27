package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.SpatialPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AuraWearStateManagerTest {

    private val events = mutableListOf<AuraWearEvent>()

    private fun newManager(
        removalDebounceMs: Long = AuraWearStateManager.DEFAULT_REMOVAL_DEBOUNCE_MS,
        wearDebounceMs: Long = AuraWearStateManager.DEFAULT_WEAR_DEBOUNCE_MS,
        deepSleepIdleMs: Long = AuraWearStateManager.DEFAULT_DEEP_SLEEP_IDLE_MS,
        autoLockTimeoutMs: Long = AuraWearStateManager.DEFAULT_AUTO_LOCK_TIMEOUT_MS,
        reconnectWindowMs: Long = AuraWearStateManager.DEFAULT_RECONNECT_WINDOW_MS,
        initialWindowPoses: Map<String, SpatialPose> = emptyMap(),
        initialDimmingLevel: Int = 2,
        initialSessionId: String = "session-test",
        burnInGuard: OledBurnInGuard = OledBurnInGuard(),
        findMyBeacon: FindMyPuckBeacon = FindMyPuckBeacon(),
    ): AuraWearStateManager = AuraWearStateManager(
        removalDebounceMs = removalDebounceMs,
        wearDebounceMs = wearDebounceMs,
        deepSleepIdleMs = deepSleepIdleMs,
        autoLockTimeoutMs = autoLockTimeoutMs,
        reconnectWindowMs = reconnectWindowMs,
        initialWindowPoses = initialWindowPoses,
        initialDimmingLevel = initialDimmingLevel,
        initialSessionId = initialSessionId,
        burnInGuard = burnInGuard,
        findMyBeacon = findMyBeacon,
        onEvent = { events += it },
    )

    private fun pose(x: Float, y: Float = 0f, z: Float = 2.1f): SpatialPose =
        SpatialPose(x = x, y = y, z = z, widthMeters = 0.68f)

    private fun AuraWearStateManager.doffAt(nowMs: Long = 0L) {
        onProximity(nowMs, false)
        tick(nowMs + AuraWearStateManager.DEFAULT_REMOVAL_DEBOUNCE_MS)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Initial state & wear state machine
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun initialState_isWornActiveWithMicroOledOn() {
        val mgr = newManager()
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertTrue(st.proximityNear)
        assertTrue(st.isAwake)
        assertTrue(st.isOnHead)
        assertFalse(st.locked)
        assertFalse(st.pendingBiometricReauth)
        assertTrue(st.tetherConnected)
        assertEquals(TetherHealth.HEALTHY, st.tetherHealth)
        assertEquals(2, st.dimmingLevel)
        assertTrue(mgr.wearState.value == st)
    }

    @Test
    fun proximityFar_startsRemovalDebounceButKeepsOledOn() {
        val mgr = newManager()
        mgr.onProximity(1_000L, false)
        val st = mgr.state.value
        assertEquals(WearState.REMOVING_DEBOUNCE, st.wearState)
        assertEquals(1_000L, st.removalStartedAtMs)
        assertFalse(st.proximityNear)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertTrue(events.any { it is AuraWearEvent.StateChanged && it.from == WearState.WORN_ACTIVE && it.to == WearState.REMOVING_DEBOUNCE })
    }

    @Test
    fun removalDebounce_requiresFull1500ms() {
        val mgr = newManager()
        mgr.onProximity(0L, false)
        mgr.tick(1_499L)
        assertEquals(WearState.REMOVING_DEBOUNCE, mgr.state.value.wearState)
        mgr.tick(1_500L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
    }

    @Test
    fun doffedStandby_turnsOffMicroOledAndPausesPanels() {
        val mgr = newManager()
        mgr.doffAt(0L)
        val st = mgr.state.value
        assertEquals(WearState.DOFFED_STANDBY, st.wearState)
        assertFalse(st.microOledOn)
        assertTrue(st.panelsPaused)
        assertEquals(1_500L, st.standbySinceMs)
        assertTrue(events.any { it is AuraWearEvent.MicroOledPowerChanged && !it.on && it.atMs == 1_500L })
    }

    @Test
    fun doffedStandby_logicalTimestampUsesRemovalStartPlusDebounce() {
        val mgr = newManager()
        mgr.onProximity(1_000L, false)
        mgr.tick(9_000L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        assertEquals(2_500L, mgr.state.value.standbySinceMs)
    }

    @Test
    fun proximityReturn_duringRemovalDebounceCancelsDoff() {
        val mgr = newManager()
        mgr.onProximity(1_000L, false)
        mgr.onProximity(2_000L, true)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertNull(st.removalStartedAtMs)
        mgr.tick(5_000L)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
        assertTrue(events.any { it is AuraWearEvent.StateChanged && it.from == WearState.REMOVING_DEBOUNCE && it.to == WearState.WORN_ACTIVE })
    }

    @Test
    fun doffedStandby_entersDeepSleepAfterConfigured5Minutes() {
        val mgr = newManager(deepSleepIdleMs = 300_000L, autoLockTimeoutMs = 1_000_000L)
        mgr.onProximity(0L, false)
        mgr.tick(1_500L)
        mgr.tick(301_499L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(301_500L)
        val st = mgr.state.value
        assertEquals(WearState.DEEP_SLEEP, st.wearState)
        assertEquals(301_500L, st.deepSleepSinceMs)
        assertFalse(st.microOledOn)
        assertTrue(st.panelsPaused)
        assertTrue(events.any { it is AuraWearEvent.StateChanged && it.from == WearState.DOFFED_STANDBY && it.to == WearState.DEEP_SLEEP })
    }

    @Test
    fun deepSleepDelay_isConfigurable() {
        val mgr = newManager(deepSleepIdleMs = 10_000L, autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.tick(1_500L + 9_999L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(1_500L + 10_000L)
        assertEquals(WearState.DEEP_SLEEP, mgr.state.value.wearState)
    }

    @Test
    fun singleLargeTick_cascadesThroughDoffToDeepSleep() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.onProximity(0L, false)
        mgr.tick(1_500L + 300_000L)
        assertEquals(WearState.DEEP_SLEEP, mgr.state.value.wearState)
    }

    @Test
    fun wearWake_requiresProximityNearHeldFor350ms() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.tick(20_000L) // deep-sleep idle is 5m, stays DOFFED_STANDBY
        mgr.onProximity(20_000L, true)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(20_349L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(20_350L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertTrue(st.proximityNear)
        assertTrue(events.any { it is AuraWearEvent.MicroOledPowerChanged && it.on })
    }

    @Test
    fun wearWake_canCompleteOnSecondNearSampleWithoutTick() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.onProximity(20_000L, true)
        mgr.onProximity(20_350L, true)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
    }

    @Test
    fun wearWake_shortNearThenFarRestartsDebounce() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.onProximity(20_000L, true)
        mgr.tick(20_200L)
        mgr.onProximity(20_200L, false)
        mgr.tick(20_350L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.onProximity(21_000L, true)
        mgr.tick(21_349L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(21_350L)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
    }

    @Test
    fun wakeFromDeepSleep_turnsMicroOledBackOn() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.tick(400_000L)
        assertEquals(WearState.DEEP_SLEEP, mgr.state.value.wearState)
        mgr.onProximity(400_000L, true)
        mgr.tick(400_350L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertNull(st.deepSleepSinceMs)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Snapshot & restore on doff/wake
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun doff_capturesWindowPosesSnapshot() {
        val poses = mapOf("mail" to pose(-0.4f, 0.1f), "media" to pose(0.5f, -0.1f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        assertEquals(poses, mgr.state.value.savedWindowPoses)
        assertEquals(poses, mgr.state.value.windowPoses)
    }

    @Test
    fun doff_capturesDimmingLevelAndActiveWindow() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.setDimmingLevel(4)
        mgr.setActiveWindow("media")
        mgr.doffAt(0L)
        assertEquals(4, mgr.state.value.savedDimmingLevel)
        assertEquals("media", mgr.state.value.savedActiveWindowId)
    }

    @Test
    fun wake_restoresExactWindowPosesEvenIfChangedWhileOff() {
        val poses = mapOf("mail" to pose(-0.4f, 0.1f), "media" to pose(0.5f, -0.1f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.updateWindowPoses(mapOf("stale" to pose(2f, 2f)))
        mgr.onProximity(20_000L, true)
        mgr.tick(20_350L)
        assertEquals(poses, mgr.state.value.windowPoses)
    }

    @Test
    fun wake_restoresExactDimmingLevelAndActiveWindow() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.setDimmingLevel(5)
        mgr.setActiveWindow("cinema")
        mgr.doffAt(0L)
        mgr.setDimmingLevel(1)
        mgr.setActiveWindow("other")
        mgr.onProximity(20_000L, true)
        mgr.tick(20_350L)
        assertEquals(5, mgr.state.value.dimmingLevel)
        assertEquals("cinema", mgr.state.value.activeWindowId)
    }

    @Test
    fun windowPoseMutations_areDefensiveCopies() {
        val source = mutableMapOf("a" to pose(0.1f))
        val mgr = newManager(initialWindowPoses = source)
        source["b"] = pose(0.2f)
        assertEquals(setOf("a"), mgr.state.value.windowPoses.keys)
        mgr.setWindowPose("c", pose(0.3f))
        mgr.removeWindowPose("a")
        assertEquals(setOf("c"), mgr.state.value.windowPoses.keys)
    }

    @Test
    fun setDimmingLevel_clampsToValidRange() {
        val mgr = newManager()
        mgr.setDimmingLevel(99)
        assertEquals(5, mgr.state.value.dimmingLevel)
        mgr.setDimmingLevel(-4)
        assertEquals(0, mgr.state.value.dimmingLevel)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Auto-lock & biometric re-auth
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun wakeWithinAutoLockTimeout_doesNotRequireBiometricReauth() {
        val mgr = newManager(autoLockTimeoutMs = 60_000L)
        mgr.doffAt(0L)
        mgr.onProximity(50_000L, true)
        mgr.tick(50_350L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertFalse(st.locked)
        assertFalse(st.pendingBiometricReauth)
        assertFalse(events.any { it is AuraWearEvent.BiometricReauthRequired })
    }

    @Test
    fun wakeAfterAutoLockTimeout_triggersBiometricReauth() {
        val mgr = newManager(autoLockTimeoutMs = 60_000L)
        mgr.doffAt(0L)
        mgr.onProximity(70_000L, true)
        mgr.tick(70_350L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.locked)
        assertTrue(st.pendingBiometricReauth)
        assertTrue(events.any { it is AuraWearEvent.BiometricReauthRequired && it.atMs == 70_350L })
    }

    @Test
    fun tickWhileStandby_locksAfterTimeout() {
        val mgr = newManager(autoLockTimeoutMs = 10_000L)
        mgr.doffAt(0L)
        mgr.tick(9_999L)
        assertFalse(mgr.state.value.locked)
        mgr.tick(10_000L)
        assertTrue(mgr.state.value.locked)
        assertTrue(mgr.state.value.pendingBiometricReauth)
        assertTrue(events.any { it is AuraWearEvent.BiometricReauthRequired })
    }

    @Test
    fun confirmBiometricReauth_clearsLockAndRefreshesActivity() {
        val mgr = newManager(autoLockTimeoutMs = 60_000L)
        mgr.doffAt(0L)
        mgr.onProximity(70_000L, true)
        mgr.tick(70_350L)
        assertTrue(mgr.state.value.pendingBiometricReauth)
        mgr.confirmBiometricReauth(71_000L)
        val st = mgr.state.value
        assertFalse(st.locked)
        assertFalse(st.pendingBiometricReauth)
        assertEquals(71_000L, st.lastActiveAtMs)
        assertTrue(events.any { it is AuraWearEvent.BiometricReauthConfirmed })
    }

    @Test
    fun confirmBiometricReauth_whenNotLocked_isNoOp() {
        val mgr = newManager()
        mgr.confirmBiometricReauth(1_000L)
        assertFalse(events.any { it is AuraWearEvent.BiometricReauthConfirmed })
    }

    @Test
    fun activeTick_refreshesLastActiveAndNeverLocksWornGlasses() {
        val mgr = newManager(autoLockTimeoutMs = 1_000L)
        mgr.tick(5_000L)
        mgr.tick(50_000L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertEquals(50_000L, st.lastActiveAtMs)
        assertFalse(st.locked)
        assertFalse(events.any { it is AuraWearEvent.BiometricReauthRequired })
    }

    // ───────────────────────────────────────────────────────────────────────
    // Tether USB-C health & detach recovery
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun classifyTetherHealth_handlesVoltageAndNegotiation() {
        assertEquals(TetherHealth.HEALTHY, AuraWearStateManager.classifyTetherHealth(15_000, true))
        assertEquals(TetherHealth.DEGRADED, AuraWearStateManager.classifyTetherHealth(15_000, false))
        assertEquals(TetherHealth.UNSTABLE, AuraWearStateManager.classifyTetherHealth(4_499, true))
        assertEquals(TetherHealth.UNSTABLE, AuraWearStateManager.classifyTetherHealth(21_001, true))
        assertEquals(TetherHealth.UNSTABLE, AuraWearStateManager.classifyTetherHealth(0, true))
    }

    @Test
    fun tetherTelemetry_updatesHealthAndEmitsOnlyOnTransition() {
        val mgr = newManager()
        assertEquals(TetherHealth.HEALTHY, mgr.onTetherTelemetry(100L, 15_000, true))
        assertEquals(15_000, mgr.state.value.tetherVoltageMv)
        assertEquals(TetherHealth.HEALTHY, mgr.onTetherTelemetry(200L, 15_000, true))
        assertFalse(events.any { it is AuraWearEvent.TetherHealthChanged })
        assertEquals(TetherHealth.DEGRADED, mgr.onTetherTelemetry(300L, 15_000, false))
        assertEquals(TetherHealth.UNSTABLE, mgr.onTetherTelemetry(400L, 3_000, true))
        val healthEvents = events.filterIsInstance<AuraWearEvent.TetherHealthChanged>()
        assertEquals(2, healthEvents.size)
        assertEquals(TetherHealth.DEGRADED, healthEvents[0].health)
        assertEquals(TetherHealth.UNSTABLE, healthEvents[1].health)
    }

    @Test
    fun tetherTelemetry_ignoredWhileDisconnected() {
        val mgr = newManager()
        mgr.onTetherDetached(1_000L)
        assertEquals(TetherHealth.DISCONNECTED, mgr.onTetherTelemetry(2_000L, 15_000, true))
        assertEquals(TetherHealth.DISCONNECTED, mgr.state.value.tetherHealth)
    }

    @Test
    fun unexpectedTetherDetach_savesEmergencyCheckpoint() {
        val poses = mapOf("mail" to pose(-0.4f, 0.1f), "media" to pose(0.5f, -0.1f))
        val mgr = newManager(initialWindowPoses = poses, initialDimmingLevel = 4)
        mgr.setActiveWindow("media")
        mgr.setSessionId("sess-42")
        mgr.onTetherDetached(1_000L, expected = false)
        val st = mgr.state.value
        assertEquals(WearState.TETHER_DISCONNECTED, st.wearState)
        assertFalse(st.microOledOn)
        assertTrue(st.panelsPaused)
        assertFalse(st.tetherConnected)
        assertEquals(TetherHealth.DISCONNECTED, st.tetherHealth)
        assertEquals(1_000L, st.disconnectedAtMs)
        assertEquals(1_000L + 15 * 60 * 1000L, st.checkpointRestorableUntilMs)
        val cp = st.emergencyCheckpoint
        assertNotNull(cp)
        cp!!
        assertTrue(cp.emergency)
        assertEquals("sess-42", cp.sessionId)
        assertEquals(poses, cp.windowPoses)
        assertEquals(4, cp.dimmingLevel)
        assertEquals("media", cp.activeWindowId)
        assertTrue(cp.wasWorn)
        assertTrue(events.any { it is AuraWearEvent.WorkspaceCheckpointSaved })
        assertTrue(events.any { it is AuraWearEvent.TetherEmergencyDetach && it.atMs == 1_000L })
    }

    @Test
    fun expectedTetherDetach_doesNotRaiseEmergencyCheckpoint() {
        val mgr = newManager()
        mgr.onTetherDetached(1_000L, expected = true)
        val st = mgr.state.value
        assertEquals(WearState.TETHER_DISCONNECTED, st.wearState)
        assertNull(st.emergencyCheckpoint)
        assertFalse(events.any { it is AuraWearEvent.WorkspaceCheckpointSaved })
        assertFalse(events.any { it is AuraWearEvent.TetherEmergencyDetach })
        assertNotNull(mgr.pendingCheckpoint)
    }

    @Test
    fun tetherReattachWithin15Minutes_restoresExactSession() {
        val poses = mapOf("mail" to pose(-0.4f, 0.1f), "media" to pose(0.5f, -0.1f))
        val mgr = newManager(
            initialWindowPoses = poses,
            initialDimmingLevel = 3,
            initialSessionId = "sess-9",
            autoLockTimeoutMs = 1_000_000L,
        )
        mgr.setActiveWindow("media")
        mgr.onTetherDetached(1_000L)
        mgr.updateWindowPoses(emptyMap())
        mgr.setDimmingLevel(0)
        mgr.onTetherAttached(1_000L + 5 * 60 * 1000L, 15_000, true)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertTrue(st.tetherConnected)
        assertEquals(TetherHealth.HEALTHY, st.tetherHealth)
        assertEquals(poses, st.windowPoses)
        assertEquals(3, st.dimmingLevel)
        assertEquals("media", st.activeWindowId)
        assertEquals("sess-9", st.sessionId)
        assertNull(st.emergencyCheckpoint)
        assertNull(st.disconnectedAtMs)
        assertFalse(st.locked)
        assertTrue(events.any { it is AuraWearEvent.SessionRestored && it.restoredWorn && !it.lockElapsed })
        assertTrue(events.any { it is AuraWearEvent.MicroOledPowerChanged && it.on })
    }

    @Test
    fun tetherReattachAtExactly15Minutes_stillRestores() {
        val poses = mapOf("a" to pose(0.1f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 1_000_000L)
        mgr.onTetherDetached(0L)
        mgr.onTetherAttached(900_000L)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
        assertEquals(poses, mgr.state.value.windowPoses)
        assertTrue(events.any { it is AuraWearEvent.SessionRestored })
    }

    @Test
    fun tetherReattachAfter15Minutes_doesNotRestoreSession() {
        val poses = mapOf("a" to pose(0.1f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 1_000_000L)
        mgr.onTetherDetached(0L)
        mgr.onTetherAttached(900_001L)
        val st = mgr.state.value
        assertEquals(WearState.DOFFED_STANDBY, st.wearState)
        assertFalse(st.microOledOn)
        assertTrue(st.panelsPaused)
        assertTrue(st.tetherConnected)
        assertNull(st.emergencyCheckpoint)
        assertNull(st.disconnectedAtMs)
        assertTrue(st.savedWindowPoses.isEmpty())
        assertFalse(events.any { it is AuraWearEvent.SessionRestored })
        assertTrue(events.any { it is AuraWearEvent.TetherConnected })
    }

    @Test
    fun tetherReattachAfterLockTimeout_stillRestoresButRequiresBiometric() {
        val poses = mapOf("a" to pose(0.1f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 60_000L)
        mgr.onTetherDetached(1_000L)
        mgr.onTetherAttached(120_000L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertEquals(poses, st.windowPoses)
        assertTrue(st.locked)
        assertTrue(st.pendingBiometricReauth)
        assertTrue(events.any { it is AuraWearEvent.SessionRestored && it.lockElapsed })
        assertTrue(events.any { it is AuraWearEvent.BiometricReauthRequired })
    }

    @Test
    fun canResumeSession_honorsReconnectWindow() {
        val mgr = newManager()
        assertFalse(mgr.canResumeSession(0L))
        mgr.onTetherDetached(1_000L)
        assertTrue(mgr.canResumeSession(1_000L))
        assertTrue(mgr.canResumeSession(900_999L))
        assertTrue(mgr.canResumeSession(901_000L))
        assertFalse(mgr.canResumeSession(901_001L))
        assertFalse(mgr.canResumeSession(500L))
    }

    @Test
    fun detachWhileDoffed_reattachRestoresSessionAndWakes() {
        val poses = mapOf("a" to pose(0.2f, 0.3f))
        val mgr = newManager(initialWindowPoses = poses, autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.onTetherDetached(5_000L, expected = true)
        assertTrue(mgr.state.value.emergencyCheckpoint == null)
        mgr.onTetherAttached(6_000L)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertTrue(st.microOledOn)
        assertEquals(poses, st.windowPoses)
        assertTrue(events.any { it is AuraWearEvent.SessionRestored && it.restoredWorn })
        assertTrue(events.any { it is AuraWearEvent.MicroOledPowerChanged && it.on })
    }

    @Test
    fun doubleDetach_isIdempotent() {
        val mgr = newManager()
        mgr.onTetherDetached(1_000L)
        mgr.onTetherDetached(2_000L)
        assertEquals(1_000L, mgr.state.value.disconnectedAtMs)
        assertEquals(1, events.count { it is AuraWearEvent.TetherEmergencyDetach })
    }

    @Test
    fun tetherAttachWhileAlreadyConnected_updatesHealthAndEmitsConnected() {
        val mgr = newManager()
        assertEquals(TetherHealth.DEGRADED, mgr.onTetherAttached(500L, 15_000, false))
        val st = mgr.state.value
        assertTrue(st.tetherConnected)
        assertEquals(TetherHealth.DEGRADED, st.tetherHealth)
        assertEquals(15_000, st.tetherVoltageMv)
        assertFalse(st.tetherNegotiationComplete!!)
        assertTrue(events.any { it is AuraWearEvent.TetherConnected })
    }

    // ───────────────────────────────────────────────────────────────────────
    // OLED burn-in guard
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun burnInGuard_noDriftBefore60Seconds() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        guard.onFrame(59_999L, staticUi = true)
        val st = guard.state.value
        assertEquals(0, st.driftX)
        assertEquals(0, st.driftY)
        assertEquals(0, st.driftSequence)
        assertEquals(0, st.totalDriftEvents)
        assertEquals(59_999L, st.staticUptimeMs)
    }

    @Test
    fun burnInGuard_emitsOrbitalDriftAt60SecondsWithin2Px() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        guard.onFrame(60_000L, staticUi = true)
        val st = guard.state.value
        assertEquals(1, st.driftSequence)
        assertEquals(1, st.totalDriftEvents)
        assertEquals(2, st.driftX)
        assertEquals(0, st.driftY)
        assertTrue(abs(st.driftX) <= OledBurnInGuard.MAX_DRIFT_PX)
        assertTrue(abs(st.driftY) <= OledBurnInGuard.MAX_DRIFT_PX)
        assertEquals(60_000L, st.staticUptimeMs)
    }

    @Test
    fun burnInGuard_orbitStaysWithin2PxAndCycles() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        for (i in 1..17) {
            guard.onFrame(i * 60_000L, staticUi = true)
            val st = guard.state.value
            assertTrue(abs(st.driftX) <= 2)
            assertTrue(abs(st.driftY) <= 2)
            assertFalse(st.driftX == 0 && st.driftY == 0)
        }
        val st = guard.state.value
        assertEquals(17, st.totalDriftEvents)
        assertEquals(17, st.driftSequence)
        // 17th offset wraps to ORBIT[(17-1) % 8] == ORBIT[0].
        assertEquals(OledBurnInGuard.ORBIT_OFFSETS[0], st.driftX to st.driftY)
        assertEquals(8, OledBurnInGuard.ORBIT_OFFSETS.toSet().size)
    }

    @Test
    fun burnInGuard_catchesUpMultipleIntervalsInOneFrame() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        guard.onFrame(180_000L, staticUi = true)
        val st = guard.state.value
        assertEquals(3, st.totalDriftEvents)
        assertEquals(3, st.driftSequence)
        assertEquals(OledBurnInGuard.orbitOffset(3), st.driftX to st.driftY)
    }

    @Test
    fun burnInGuard_staticContentBreakResetsDriftAndUptime() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        guard.onFrame(60_000L, staticUi = true)
        assertEquals(1, guard.state.value.totalDriftEvents)
        guard.onFrame(60_100L, staticUi = false)
        val reset = guard.state.value
        assertEquals(0, reset.driftX)
        assertEquals(0, reset.driftY)
        assertEquals(0, reset.driftSequence)
        assertEquals(0L, reset.staticUptimeMs)
        assertEquals(1, reset.totalDriftEvents)
        guard.onFrame(120_000L, staticUi = true)
        assertEquals(0L, guard.state.value.staticUptimeMs)
        guard.onFrame(180_000L, staticUi = true)
        assertEquals(1, guard.state.value.driftSequence)
        assertEquals(2, guard.state.value.totalDriftEvents)
    }

    @Test
    fun burnInGuard_panelOffResetsDriftButKeepsCumulativeCount() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, staticUi = true)
        guard.onFrame(60_000L, staticUi = true)
        guard.onFrame(61_000L, staticUi = true, panelOn = false)
        val off = guard.state.value
        assertFalse(off.panelOn)
        assertEquals(0, off.driftX)
        assertEquals(0, off.driftSequence)
        assertEquals(0L, off.staticUptimeMs)
        assertEquals(1, off.totalDriftEvents)
        guard.onFrame(62_000L, staticUi = true, panelOn = true)
        assertEquals(0L, guard.state.value.staticUptimeMs)
        guard.onFrame(122_000L, staticUi = true, panelOn = true)
        assertEquals(1, guard.state.value.driftSequence)
        assertEquals(2, guard.state.value.totalDriftEvents)
    }

    @Test
    fun burnInGuard_orbitalOffsetBoundaries() {
        assertEquals(0 to 0, OledBurnInGuard.orbitOffset(0))
        assertEquals(0 to 0, OledBurnInGuard.orbitOffset(-5))
        assertEquals(2 to 0, OledBurnInGuard.orbitOffset(1))
        assertEquals(2 to 0, OledBurnInGuard.orbitOffset(9))
    }

    @Test
    fun burnInGuard_deskScreensaverRequiresStationaryAndOccluded() {
        val guard = OledBurnInGuard(screensaverDelayMs = 30_000L)
        guard.onStationary(0L, stationary = true, sensorOccluded = false)
        guard.onStationary(40_000L, stationary = true, sensorOccluded = false)
        assertFalse(guard.screensaverActive)
        guard.onStationary(41_000L, stationary = false, sensorOccluded = true)
        guard.onStationary(50_000L, stationary = false, sensorOccluded = true)
        assertFalse(guard.screensaverActive)
    }

    @Test
    fun burnInGuard_screensaverEngagesAfterDelayOnDesk() {
        val guard = OledBurnInGuard(screensaverDelayMs = 30_000L)
        guard.onStationary(0L, stationary = true, sensorOccluded = true)
        guard.onStationary(29_999L, stationary = true, sensorOccluded = true)
        assertFalse(guard.screensaverActive)
        assertEquals(1f, guard.state.value.screensaverDimFactor, 0.0001f)
        guard.onStationary(30_000L, stationary = true, sensorOccluded = true)
        val st = guard.state.value
        assertTrue(st.screensaverActive)
        assertTrue(st.screensaverDimFactor < 0.5f)
        assertEquals(0L, st.deskStationarySinceMs)
        assertEquals(30_000L, st.deskStationaryDurationMs)
    }

    @Test
    fun burnInGuard_screensaverClearsWhenMovementResumes() {
        val guard = OledBurnInGuard(screensaverDelayMs = 30_000L)
        guard.onStationary(0L, true, true)
        guard.onStationary(30_000L, true, true)
        assertTrue(guard.screensaverActive)
        guard.onStationary(31_000L, stationary = false, sensorOccluded = true)
        val st = guard.state.value
        assertFalse(st.screensaverActive)
        assertEquals(1f, st.screensaverDimFactor, 0.0001f)
        assertNull(st.deskStationarySinceMs)
        assertEquals(0L, st.deskStationaryDurationMs)
    }

    @Test
    fun burnInGuard_resetRestoresDefaults() {
        val guard = OledBurnInGuard()
        guard.onFrame(0L, true)
        guard.onFrame(60_000L, true)
        guard.onStationary(0L, true, true)
        guard.onStationary(60_000L, true, true)
        guard.reset()
        val st = guard.state.value
        assertTrue(st.panelOn)
        assertEquals(0, st.totalDriftEvents)
        assertFalse(st.screensaverActive)
        assertEquals(1f, st.screensaverDimFactor, 0.0001f)
    }

    @Test
    fun manager_presentationFrameDrivesBurnInAndEmitsDrift() {
        val mgr = newManager()
        mgr.onPresentationFrame(0L, staticUi = true)
        mgr.onPresentationFrame(59_000L, staticUi = true)
        assertFalse(events.any { it is AuraWearEvent.OledDriftEmitted })
        mgr.onPresentationFrame(60_000L, staticUi = true)
        val st = mgr.state.value
        assertEquals(2, st.burnIn.driftX)
        assertEquals(0, st.burnIn.driftY)
        assertEquals(1, st.burnIn.totalDriftEvents)
        assertTrue(events.any { it is AuraWearEvent.OledDriftEmitted && it.sequence == 1 && it.driftX == 2 && it.driftY == 0 })
    }

    @Test
    fun manager_presentationFrameIsIgnoredWhileOledOff() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.doffAt(0L)
        mgr.onPresentationFrame(2_000L, staticUi = true)
        mgr.onPresentationFrame(62_000L, staticUi = true)
        val st = mgr.state.value
        assertEquals(0, st.burnIn.totalDriftEvents)
        assertEquals(0, st.burnIn.driftX)
        assertFalse(st.burnIn.panelOn)
        assertFalse(events.any { it is AuraWearEvent.OledDriftEmitted })
    }

    @Test
    fun manager_deskStationaryActivatesScreensaverAndEmitsEvent() {
        val mgr = newManager(burnInGuard = OledBurnInGuard(screensaverDelayMs = 30_000L))
        mgr.onDeskStationary(0L, stationary = true, sensorOccluded = true)
        assertFalse(mgr.state.value.burnIn.screensaverActive)
        mgr.onDeskStationary(30_000L, stationary = true, sensorOccluded = true)
        assertTrue(mgr.state.value.burnIn.screensaverActive)
        assertTrue(events.any { it is AuraWearEvent.OledScreensaverChanged && it.active })
        mgr.onDeskStationary(31_000L, stationary = false, sensorOccluded = true)
        assertFalse(mgr.state.value.burnIn.screensaverActive)
        assertTrue(events.any { it is AuraWearEvent.OledScreensaverChanged && !it.active })
    }

    // ───────────────────────────────────────────────────────────────────────
    // Find-My-Puck acoustic chime
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun findMy_rssiDistanceBandsAndEstimate() {
        val dImmediate = FindMyPuckBeacon.estimateDistanceMeters(-50)
        val dNear = FindMyPuckBeacon.estimateDistanceMeters(-65)
        val dFar = FindMyPuckBeacon.estimateDistanceMeters(-80)
        assertTrue(dImmediate < 1f)
        assertTrue(dNear in 1f..4f)
        assertTrue(dFar > 4f)
        assertTrue(dImmediate < dNear && dNear < dFar)
        assertEquals(RssiBand.IMMEDIATE, FindMyPuckBeacon.bandForRssi(-58))
        assertEquals(RssiBand.NEAR, FindMyPuckBeacon.bandForRssi(-59))
        assertEquals(RssiBand.NEAR, FindMyPuckBeacon.bandForRssi(-71))
        assertEquals(RssiBand.FAR, FindMyPuckBeacon.bandForRssi(-72))
        assertEquals(RssiBand.FAR, FindMyPuckBeacon.bandForRssi(-100))
    }

    @Test
    fun findMy_startSetsImmediateChimeAndBand() {
        val beacon = FindMyPuckBeacon()
        val st = beacon.start(1_000L, -50)
        assertTrue(st.active)
        assertTrue(beacon.active)
        assertEquals(RssiBand.IMMEDIATE, st.band)
        assertEquals(-50, st.rssiDbm)
        assertEquals(0, st.escalationLevel)
        assertEquals(1, st.chimeCount)
        assertEquals(1_800L, st.chimeIntervalMs)
        assertEquals(660, st.toneHz)
        assertEquals(0.35f, st.volumeLevel, 0.0001f)
        assertEquals(1_000L, st.startedAtMs)
        assertEquals(2_800L, st.nextChimeAtMs)
        assertTrue(st.estimatedDistanceMeters < 1f)
    }

    @Test
    fun findMy_updateSchedulesChimesAtBandInterval() {
        val beacon = FindMyPuckBeacon()
        beacon.start(0L, -50) // IMMEDIATE, 1800 ms interval
        var st = beacon.update(1_799L, -50)
        assertEquals(1, st.chimeCount)
        st = beacon.update(1_800L, -50)
        assertEquals(2, st.chimeCount)
        assertEquals(3_600L, st.nextChimeAtMs)
        st = beacon.update(3_600L, -50)
        assertEquals(3, st.chimeCount)
    }

    @Test
    fun findMy_escalatesVolumeAndCadenceOverTime() {
        val beacon = FindMyPuckBeacon()
        val start = beacon.start(0L, -80) // FAR
        assertEquals(RssiBand.FAR, start.band)
        assertEquals(700L, start.chimeIntervalMs)
        assertEquals(0.85f, start.volumeLevel, 0.0001f)

        val level1 = beacon.update(5_000L, -80)
        assertEquals(1, level1.escalationLevel)
        assertEquals(540L, level1.chimeIntervalMs)
        assertEquals(0.90f, level1.volumeLevel, 0.0001f)

        val level2 = beacon.update(10_000L, -80)
        assertEquals(2, level2.escalationLevel)
        assertEquals(380L, level2.chimeIntervalMs)
        assertEquals(0.95f, level2.volumeLevel, 0.0001f)

        val level3 = beacon.update(20_000L, -80)
        assertEquals(3, level3.escalationLevel)
        assertEquals(250L, level3.chimeIntervalMs)
        assertEquals(1.0f, level3.volumeLevel, 0.0001f)
        // Clamped at MAX_ESCALATION.
        assertEquals(3, beacon.update(60_000L, -80).escalationLevel)
    }

    @Test
    fun findMy_rssiUpdateChangesBandAndDistance() {
        val beacon = FindMyPuckBeacon()
        beacon.start(0L, -90)
        assertEquals(RssiBand.FAR, beacon.state.value.band)
        val near = beacon.update(100L, -65)
        assertEquals(RssiBand.NEAR, near.band)
        assertTrue(near.estimatedDistanceMeters in 1f..4f)
        val immediate = beacon.update(200L, -50)
        assertEquals(RssiBand.IMMEDIATE, immediate.band)
        assertTrue(immediate.estimatedDistanceMeters < 1f)
    }

    @Test
    fun findMy_stopClearsStateAndIgnoresFurtherUpdates() {
        val beacon = FindMyPuckBeacon()
        beacon.start(0L, -50)
        beacon.stop()
        val stopped = beacon.state.value
        assertFalse(stopped.active)
        assertNull(stopped.band)
        assertNull(stopped.rssiDbm)
        assertEquals(0, stopped.chimeCount)
        // Updates after stop are no-ops.
        val after = beacon.update(5_000L, -50)
        assertFalse(after.active)
        assertEquals(0, after.chimeCount)
    }

    @Test
    fun manager_findMyBeaconLifecycleEmitsEvents() {
        val mgr = newManager()
        mgr.startFindMyPuck(0L, -65)
        var st = mgr.state.value
        assertTrue(st.findMyBeacon.active)
        assertEquals(RssiBand.NEAR, st.findMyBeacon.band)
        assertEquals(1, st.findMyBeacon.chimeCount)
        assertTrue(events.any { it is AuraWearEvent.FindMyStarted && it.band == RssiBand.NEAR })
        assertTrue(events.any { it is AuraWearEvent.FindMyChimeTriggered && it.chimeCount == 1 })

        mgr.tick(1_200L)
        st = mgr.state.value
        assertEquals(2, st.findMyBeacon.chimeCount)
        assertTrue(events.any { it is AuraWearEvent.FindMyChimeTriggered && it.chimeCount == 2 })
    }

    @Test
    fun manager_updateFindMyRssiAndTickEscalates() {
        val mgr = newManager()
        mgr.startFindMyPuck(0L, -80)
        assertEquals(RssiBand.FAR, mgr.state.value.findMyBeacon.band)
        mgr.updateFindMyRssi(5_000L, -50)
        val st = mgr.state.value
        assertEquals(RssiBand.IMMEDIATE, st.findMyBeacon.band)
        assertEquals(1, st.findMyBeacon.escalationLevel)
        assertEquals(1_640L, st.findMyBeacon.chimeIntervalMs)
    }

    @Test
    fun manager_stopFindMyPuckClearsStateAndEmitsOnce() {
        val mgr = newManager()
        mgr.stopFindMyPuck(100L) // inactive: no event
        assertFalse(events.any { it is AuraWearEvent.FindMyStopped })
        mgr.startFindMyPuck(0L, -50)
        mgr.stopFindMyPuck(500L)
        val st = mgr.state.value
        assertFalse(st.findMyBeacon.active)
        assertNull(st.findMyBeacon.band)
        assertEquals(1, events.count { it is AuraWearEvent.FindMyStopped })
    }

    @Test
    fun manager_updateFindMyRssiWhenInactive_isNoOp() {
        val mgr = newManager()
        mgr.updateFindMyRssi(1_000L, -50)
        assertFalse(mgr.state.value.findMyBeacon.active)
        assertFalse(events.any { it is AuraWearEvent.FindMyChimeTriggered })
    }

    // ───────────────────────────────────────────────────────────────────────
    // Cross-feature integration
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun fullLifecycle_doffDeepSleepTetherDetachAndResume() {
        val poses = mapOf("hud" to pose(0f, 0.2f, 2.0f))
        val mgr = newManager(
            initialWindowPoses = poses,
            initialDimmingLevel = 4,
            autoLockTimeoutMs = 2_000_000L,
        )
        mgr.setActiveWindow("hud")

        // Doff at t=0 -> standby at 1.5s -> deep sleep at 301.5s.
        mgr.onProximity(0L, false)
        mgr.tick(1_500L)
        assertEquals(WearState.DOFFED_STANDBY, mgr.state.value.wearState)
        mgr.tick(301_500L)
        assertEquals(WearState.DEEP_SLEEP, mgr.state.value.wearState)

        // Unexpected cable tug at t=400s saves checkpoint and enters disconnected.
        mgr.onTetherDetached(400_000L, expected = false)
        assertEquals(WearState.TETHER_DISCONNECTED, mgr.state.value.wearState)
        assertNotNull(mgr.state.value.emergencyCheckpoint)

        // Replug 10 minutes later restores the exact workspace and wakes.
        mgr.onTetherAttached(1_000_000L, 15_000, true)
        val st = mgr.state.value
        assertEquals(WearState.WORN_ACTIVE, st.wearState)
        assertEquals(poses, st.windowPoses)
        assertEquals(4, st.dimmingLevel)
        assertEquals("hud", st.activeWindowId)
        assertTrue(st.microOledOn)
        assertFalse(st.panelsPaused)
        assertFalse(st.locked)
    }

    @Test
    fun fullLifecycle_doffWakeRestoresSessionThenOledDriftProtects() {
        val poses = mapOf("hud" to pose(0f, 0.2f, 2.0f))
        val mgr = newManager(initialWindowPoses = poses, initialDimmingLevel = 3)
        mgr.doffAt(0L)
        mgr.onProximity(10_000L, true)
        mgr.tick(10_350L)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
        assertEquals(poses, mgr.state.value.windowPoses)
        assertEquals(3, mgr.state.value.dimmingLevel)

        // Static HUD for 2 minutes emits two subtle drift events.
        mgr.onPresentationFrame(10_350L, staticUi = true)
        mgr.onPresentationFrame(70_350L, staticUi = true)
        mgr.onPresentationFrame(130_350L, staticUi = true)
        assertEquals(2, mgr.state.value.burnIn.totalDriftEvents)
        assertTrue(events.count { it is AuraWearEvent.OledDriftEmitted } == 2)
    }

    @Test
    fun doffDuringBurnIn_resetsGuardPanelPower() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.onPresentationFrame(0L, staticUi = true)
        mgr.onPresentationFrame(60_000L, staticUi = true)
        assertEquals(1, mgr.state.value.burnIn.totalDriftEvents)
        mgr.onProximity(70_000L, false)
        mgr.tick(71_500L)
        val st = mgr.state.value
        assertEquals(WearState.DOFFED_STANDBY, st.wearState)
        assertFalse(st.burnIn.panelOn)
        assertEquals(0, st.burnIn.driftX)
        assertEquals(0, st.burnIn.driftSequence)
    }

    @Test
    fun proximityNearWhileDisconnected_doesNotWakeUntilTetherAttached() {
        val mgr = newManager(autoLockTimeoutMs = 1_000_000L)
        mgr.onTetherDetached(1_000L)
        mgr.onProximity(2_000L, true)
        mgr.tick(5_000L)
        assertEquals(WearState.TETHER_DISCONNECTED, mgr.state.value.wearState)
        mgr.onTetherAttached(6_000L)
        assertEquals(WearState.WORN_ACTIVE, mgr.state.value.wearState)
    }

    @Test
    fun recordUserActivity_refreshesLockClockWhileWorn() {
        val mgr = newManager(autoLockTimeoutMs = 50_000L)
        mgr.recordUserActivity(40_000L)
        assertEquals(40_000L, mgr.state.value.lastActiveAtMs)
        mgr.doffAt(40_000L + 1_000L)
        // Removal started at 41_000, doff at 42_500; timeout is measured from last activity.
        mgr.tick(95_000L)
        // 95_000 - 41_000 = 54_000 > 50_000 => locked.
        assertTrue(mgr.state.value.locked)
    }
}

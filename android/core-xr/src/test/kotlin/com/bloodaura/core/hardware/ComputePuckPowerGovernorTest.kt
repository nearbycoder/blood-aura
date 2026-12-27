package com.bloodaura.core.hardware

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ComputePuckPowerGovernorTest {

    private val eps = 0.0005f

    private fun performanceGovernor(limit: Boolean = false): ComputePuckPowerGovernor =
        ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PERFORMANCE_120HZ,
            chargeLimitEnabled = limit,
        )

    // ───────────────────────────────────────────────────────────────────────
    // Hardware constants
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun batteryConstantsMatchXrealAuraSpec() {
        assertEquals(4_455, PuckPowerModel.BATTERY_MAH)
        assertEquals(34.84f, PuckPowerModel.BATTERY_WH, eps)
        assertEquals(2, PuckPowerModel.CELL_COUNT)
        assertEquals(57f, PuckPowerModel.MAX_PD_WATTS, eps)
    }

    @Test
    fun profilesExposeFiveDistinctModes() {
        assertEquals(5, PowerProfile.entries.size)
        assertEquals(120, PowerProfile.PERFORMANCE_120HZ.refreshHz)
        assertEquals(90, PowerProfile.BALANCED_90HZ.refreshHz)
        assertEquals(72, PowerProfile.ENDURANCE_72HZ.refreshHz)
        assertEquals(72, PowerProfile.FLIGHT_SAVER.refreshHz)
        assertEquals(120, PowerProfile.PASS_THROUGH_CHARGING.refreshHz)
        assertTrue(PowerProfile.FLIGHT_SAVER.brightnessCap < PowerProfile.ENDURANCE_72HZ.brightnessCap)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Component draw model
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun remainingWhScalesWithBatteryPercent() {
        assertEquals(34.84f, PuckPowerModel.remainingWh(100f), eps)
        assertEquals(17.42f, PuckPowerModel.remainingWh(50f), eps)
        assertEquals(0f, PuckPowerModel.remainingWh(0f), eps)
    }

    @Test
    fun remainingWhClampsOutOfRangePercent() {
        assertEquals(34.84f, PuckPowerModel.remainingWh(150f), eps)
        assertEquals(0f, PuckPowerModel.remainingWh(-20f), eps)
        assertEquals(0f, PuckPowerModel.remainingWh(Float.NaN), eps)
    }

    @Test
    fun tintMicrowattsScaleWithLevelAndClamp() {
        assertEquals(0f, PuckPowerModel.tintMicrowatts(0), eps)
        assertEquals(150f, PuckPowerModel.tintMicrowatts(1), eps)
        assertEquals(750f, PuckPowerModel.tintMicrowatts(5), eps)
        assertEquals(750f, PuckPowerModel.tintMicrowatts(99), eps)
        assertEquals(0f, PuckPowerModel.tintMicrowatts(-4), eps)
    }

    @Test
    fun tintWattsAreDerivedFromMicrowatts() {
        val estimate = PuckPowerModel.estimate(PuckPowerInput(tintLevel = 4))
        val expectedMicrowatts = 4 * PuckPowerModel.TINT_MICROWATTS_PER_LEVEL
        assertEquals(expectedMicrowatts / 1_000_000f, estimate.tintWatts, 1e-9f)
        assertTrue(estimate.tintWatts < 0.01f)
    }

    @Test
    fun displayDrawScalesWithRefreshRate() {
        val at72 = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 72, brightnessFraction = 0.6f)).displayWatts
        val at90 = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 90, brightnessFraction = 0.6f)).displayWatts
        val at120 = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 120, brightnessFraction = 0.6f)).displayWatts
        assertTrue(at72 < at90)
        assertTrue(at90 < at120)
    }

    @Test
    fun displayDrawScalesWithBrightness() {
        val dim = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 90, brightnessFraction = 0.2f)).displayWatts
        val bright = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 90, brightnessFraction = 0.9f)).displayWatts
        assertTrue(dim < bright)
    }

    @Test
    fun displayDrawAtFullLoadMatchesPanelPeak() {
        val display = PuckPowerModel.estimate(
            PuckPowerInput(refreshHz = 120, brightnessFraction = 1f),
        ).displayWatts
        assertEquals(PuckPowerModel.PANEL_PEAK_WATTS, display, eps)
    }

    @Test
    fun estimateTotalEqualsComponentSum() {
        val estimate = PuckPowerModel.estimate(
            PuckPowerInput(
                refreshHz = 120,
                brightnessFraction = 0.8f,
                tintLevel = 5,
                activeApps = 7,
                neuTtsActive = true,
                whisperActive = true,
                wifiEnabled = true,
                btEnabled = true,
                npuLoad = 0.9f,
                cpuLoad = 0.7f,
                gpuLoad = 0.6f,
                x1sActive = true,
            ),
        )
        val sum = estimate.displayWatts + estimate.tintWatts + estimate.x1sWatts +
            estimate.cpuWatts + estimate.gpuWatts + estimate.npuWatts +
            estimate.appsWatts + estimate.voiceWatts + estimate.wifiWatts + estimate.btWatts
        assertEquals(sum, estimate.totalWatts, eps)
    }

    @Test
    fun activeAppsClampToAtLeastOne() {
        val none = PuckPowerModel.estimate(PuckPowerInput(activeApps = 0))
        val one = PuckPowerModel.estimate(PuckPowerInput(activeApps = 1))
        assertEquals(0f, none.appsWatts, eps)
        assertEquals(one.appsWatts, none.appsWatts, eps)
        assertEquals(one.totalWatts, none.totalWatts, eps)
    }

    @Test
    fun activeAppsClampToSixteen() {
        val sixteen = PuckPowerModel.estimate(PuckPowerInput(activeApps = 16))
        val over = PuckPowerModel.estimate(PuckPowerInput(activeApps = 64))
        assertEquals(sixteen.appsWatts, over.appsWatts, eps)
        assertEquals(15 * PuckPowerModel.APP_SLOT_WATTS, sixteen.appsWatts, eps)
    }

    @Test
    fun moreActiveAppsIncreaseDraw() {
        val one = PuckPowerModel.estimate(PuckPowerInput(activeApps = 1)).totalWatts
        val four = PuckPowerModel.estimate(PuckPowerInput(activeApps = 4)).totalWatts
        val twelve = PuckPowerModel.estimate(PuckPowerInput(activeApps = 12)).totalWatts
        assertTrue(one < four)
        assertTrue(four < twelve)
    }

    @Test
    fun neuTtsAddsVoiceDraw() {
        val idle = PuckPowerModel.estimate(PuckPowerInput(neuTtsActive = false))
        val active = PuckPowerModel.estimate(PuckPowerInput(neuTtsActive = true))
        assertEquals(PuckPowerModel.NEUTTS_ACTIVE_WATTS, active.voiceWatts, eps)
        assertEquals(PuckPowerModel.NEUTTS_ACTIVE_WATTS, active.totalWatts - idle.totalWatts, eps)
    }

    @Test
    fun whisperAddsVoiceDraw() {
        val idle = PuckPowerModel.estimate(PuckPowerInput(whisperActive = false))
        val active = PuckPowerModel.estimate(PuckPowerInput(whisperActive = true))
        assertEquals(PuckPowerModel.WHISPER_ACTIVE_WATTS, active.voiceWatts, eps)
        assertEquals(PuckPowerModel.WHISPER_ACTIVE_WATTS, active.totalWatts - idle.totalWatts, eps)
    }

    @Test
    fun neuTtsAndWhisperStack() {
        val both = PuckPowerModel.estimate(PuckPowerInput(neuTtsActive = true, whisperActive = true))
        assertEquals(
            PuckPowerModel.NEUTTS_ACTIVE_WATTS + PuckPowerModel.WHISPER_ACTIVE_WATTS,
            both.voiceWatts,
            eps,
        )
    }

    @Test
    fun wifiRadioDrawTogglesOff() {
        val on = PuckPowerModel.estimate(PuckPowerInput(wifiEnabled = true))
        val off = PuckPowerModel.estimate(PuckPowerInput(wifiEnabled = false))
        assertEquals(0f, off.wifiWatts, eps)
        assertEquals(PuckPowerModel.WIFI_ACTIVE_WATTS, on.wifiWatts, eps)
        assertEquals(PuckPowerModel.WIFI_ACTIVE_WATTS, on.totalWatts - off.totalWatts, eps)
    }

    @Test
    fun bluetoothRadioDrawTogglesOff() {
        val on = PuckPowerModel.estimate(PuckPowerInput(btEnabled = true))
        val off = PuckPowerModel.estimate(PuckPowerInput(btEnabled = false))
        assertEquals(0f, off.btWatts, eps)
        assertEquals(PuckPowerModel.BT_ACTIVE_WATTS, on.btWatts, eps)
    }

    @Test
    fun x1sCoprocessorActiveVsStandby() {
        val active = PuckPowerModel.estimate(PuckPowerInput(x1sActive = true))
        val standby = PuckPowerModel.estimate(PuckPowerInput(x1sActive = false))
        assertEquals(PuckPowerModel.X1S_ACTIVE_WATTS, active.x1sWatts, eps)
        assertEquals(PuckPowerModel.X1S_STANDBY_WATTS, standby.x1sWatts, eps)
        assertTrue(active.totalWatts > standby.totalWatts)
    }

    @Test
    fun npuLoadScalesBetweenIdleAndPeak() {
        val idle = PuckPowerModel.estimate(PuckPowerInput(npuLoad = 0f))
        val full = PuckPowerModel.estimate(PuckPowerInput(npuLoad = 1f))
        assertEquals(PuckPowerModel.NPU_IDLE_WATTS, idle.npuWatts, eps)
        assertEquals(PuckPowerModel.NPU_IDLE_WATTS + PuckPowerModel.NPU_PEAK_WATTS, full.npuWatts, eps)
    }

    @Test
    fun cpuAndGpuLoadsIncreaseDraw() {
        val light = PuckPowerModel.estimate(PuckPowerInput(cpuLoad = 0.1f, gpuLoad = 0.1f))
        val heavy = PuckPowerModel.estimate(PuckPowerInput(cpuLoad = 0.9f, gpuLoad = 0.9f))
        assertTrue(heavy.cpuWatts > light.cpuWatts)
        assertTrue(heavy.gpuWatts > light.gpuWatts)
    }

    @Test
    fun heavyFullLoadConfigDrawsMoreThanFlightSaverConfig() {
        val heavy = PuckPowerModel.estimate(
            PuckPowerInput(
                refreshHz = 120,
                brightnessFraction = 1f,
                activeApps = 12,
                neuTtsActive = true,
                whisperActive = true,
                npuLoad = 1f,
                cpuLoad = 0.8f,
                gpuLoad = 0.8f,
            ),
        )
        val saver = PuckPowerModel.estimate(
            PuckPowerInput(
                refreshHz = 72,
                brightnessFraction = 0.5f,
                activeApps = 1,
                wifiEnabled = false,
                btEnabled = false,
                npuLoad = 0.1f,
                cpuLoad = 0.1f,
                gpuLoad = 0.1f,
            ),
        )
        assertTrue(heavy.totalWatts > saver.totalWatts * 1.5f)
    }

    @Test
    fun estimateSanitizesNaNAndOutOfRangeInputs() {
        val estimate = PuckPowerModel.estimate(
            PuckPowerInput(
                refreshHz = 9_999,
                brightnessFraction = Float.NaN,
                cpuLoad = 5f,
                gpuLoad = -2f,
                npuLoad = Float.NaN,
            ),
        )
        assertTrue(estimate.totalWatts > 0f)
        assertTrue(estimate.displayWatts.isFinite())
        assertEquals(PuckPowerModel.CPU_IDLE_WATTS + PuckPowerModel.CPU_PEAK_WATTS, estimate.cpuWatts, eps)
        assertEquals(PuckPowerModel.GPU_IDLE_WATTS, estimate.gpuWatts, eps)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Runtime model
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun remainingMinutesExactUsesWhOverWattsTimesSixty() {
        val exact = PuckPowerModel.remainingMinutesExact(17.42f, 5f)
        assertEquals(17.42f / 5f * 60f, exact, 0.01f)
        assertEquals(209.04f, exact, 0.05f)
    }

    @Test
    fun remainingMinutesRoundsUp() {
        assertEquals(210, PuckPowerModel.remainingMinutes(17.42f, 5f))
        assertEquals(60, PuckPowerModel.remainingMinutes(1f, 1f))
        assertEquals(61, PuckPowerModel.remainingMinutes(1.01f, 1f))
    }

    @Test
    fun remainingMinutesZeroForInvalidInputs() {
        assertEquals(0, PuckPowerModel.remainingMinutes(0f, 5f))
        assertEquals(0, PuckPowerModel.remainingMinutes(10f, 0f))
        assertEquals(0, PuckPowerModel.remainingMinutes(10f, -1f))
        assertEquals(0, PuckPowerModel.remainingMinutes(Float.NaN, 5f))
    }

    @Test
    fun runtimeDecreasesAsAppsIncrease() {
        val input = PuckPowerInput(refreshHz = 120, brightnessFraction = 0.8f)
        val one = PuckPowerModel.remainingMinutes(
            PuckPowerModel.remainingWh(100f),
            PuckPowerModel.estimate(input.copy(activeApps = 1)).totalWatts,
        )
        val ten = PuckPowerModel.remainingMinutes(
            PuckPowerModel.remainingWh(100f),
            PuckPowerModel.estimate(input.copy(activeApps = 10)).totalWatts,
        )
        assertTrue(ten < one)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Charge-time model (CC / CV taper)
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun chargePowerFractionIsConstantCurrentBelowEighty() {
        assertEquals(1f, PuckPowerModel.chargePowerFractionAt(0f), eps)
        assertEquals(1f, PuckPowerModel.chargePowerFractionAt(50f), eps)
        assertEquals(1f, PuckPowerModel.chargePowerFractionAt(80f), eps)
        assertEquals(1f, PuckPowerModel.chargePowerFractionAt(Float.NaN), eps)
    }

    @Test
    fun chargePowerFractionTapersAboveEighty() {
        assertEquals(0.6f, PuckPowerModel.chargePowerFractionAt(90f), eps)
        assertEquals(0.2f, PuckPowerModel.chargePowerFractionAt(100f), eps)
        assertEquals(0.2f, PuckPowerModel.chargePowerFractionAt(150f), eps)
        assertTrue(
            PuckPowerModel.chargePowerFractionAt(85f) >
                PuckPowerModel.chargePowerFractionAt(95f),
        )
    }

    @Test
    fun chargeToEightyMatchesClosedFormAt57Watts() {
        val exact = PuckPowerModel.chargeMinutesExact(0f, 80f, 57f, 0f)
        assertNotNull(exact)
        val expected = (34.84f * 0.8f) / (57f * 0.92f) * 60f
        assertEquals(expected, exact!!, 0.05f)
        assertEquals(32, PuckPowerModel.chargeMinutes(0, 80, 57f, 0f))
    }

    @Test
    fun chargeToHundredIsSlowerThanChargeToEighty() {
        val to80 = PuckPowerModel.chargeMinutesExact(0f, 80f, 57f, 0f)!!
        val to100 = PuckPowerModel.chargeMinutesExact(0f, 100f, 57f, 0f)!!
        assertTrue(to100 > to80)
        assertTrue(to100 - to80 > 10f) // CV taper tail
    }

    @Test
    fun cvTailEightyToHundredMatchesTaperIntegral() {
        val tail = PuckPowerModel.chargeMinutesExact(80f, 100f, 57f, 0f)!!
        val input = 57f * 0.92f
        val integral = 1.25f * kotlin.math.ln(5f) // ∫0..1 du/(1-0.8u)
        val expected = (34.84f * 0.2f / input) * integral * 60f
        assertEquals(expected, tail, 0.2f)
    }

    @Test
    fun chargingSlowsAboveEightyPercent() {
        val below = PuckPowerModel.chargeMinutesExact(79f, 80f, 57f, 0f)!!
        val above = PuckPowerModel.chargeMinutesExact(80f, 81f, 57f, 0f)!!
        assertTrue(above > below)
    }

    @Test
    fun higherWattageChargerChargesFaster() {
        val fast = PuckPowerModel.chargeMinutesExact(10f, 80f, 57f, 0f)!!
        val slow = PuckPowerModel.chargeMinutesExact(10f, 80f, 20f, 0f)!!
        assertTrue(fast < slow)
    }

    @Test
    fun chargerAbove57WattsIsClamped() {
        val at57 = PuckPowerModel.chargeMinutes(10, 80, 57f, 0f)
        val at120 = PuckPowerModel.chargeMinutes(10, 80, 120f, 0f)
        assertEquals(at57, at120)
    }

    @Test
    fun systemDrawSlowsCharging() {
        val idle = PuckPowerModel.chargeMinutesExact(20f, 80f, 57f, 0f)!!
        val busy = PuckPowerModel.chargeMinutesExact(20f, 80f, 57f, 8f)!!
        assertTrue(busy > idle)
    }

    @Test
    fun chargeMinutesReturnsNullWithoutCharger() {
        assertNull(PuckPowerModel.chargeMinutes(20, 80, 0f, 0f))
        assertNull(PuckPowerModel.chargeMinutesExact(20f, 80f, -5f, 0f))
        assertNull(PuckPowerModel.chargeMinutesExact(20f, 80f, Float.NaN, 0f))
    }

    @Test
    fun chargeMinutesReturnsZeroWhenAlreadyAtOrAboveTarget() {
        assertEquals(0f, PuckPowerModel.chargeMinutesExact(80f, 80f, 57f, 0f)!!, eps)
        assertEquals(0f, PuckPowerModel.chargeMinutesExact(90f, 80f, 57f, 0f)!!, eps)
        assertEquals(0, PuckPowerModel.chargeMinutes(100, 100, 57f, 0f))
    }

    @Test
    fun chargeStallsWhenSystemDrawExceedsCvTailPower() {
        // 20 W charger → 18.4 W input; at 100 % only 20 % (3.68 W) remains for the battery.
        assertNull(PuckPowerModel.chargeMinutesExact(50f, 100f, 20f, 5f))
        // Same charger can still reach 80 % in CC mode.
        assertNotNull(PuckPowerModel.chargeMinutesExact(50f, 80f, 20f, 5f))
    }

    @Test
    fun chargeClampsPercentInputs() {
        val clamped = PuckPowerModel.chargeMinutesExact(150f, 80f, 57f, 0f)
        assertEquals(0f, clamped!!, eps)
        val full = PuckPowerModel.chargeMinutesExact(-10f, 200f, 57f, 0f)!!
        assertTrue(full > 0f)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Governor: profiles and effective refresh / brightness
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun defaultStateIsBalancedAtNinetyHz() {
        val governor = ComputePuckPowerGovernor()
        val state = governor.state.value
        assertEquals(PowerProfile.BALANCED_90HZ, state.profile)
        assertEquals(90, state.effectiveRefreshHz)
        assertEquals(ThermalBand.NOMINAL, state.thermalBand)
        assertEquals(1f, state.brightnessCap, eps)
        assertTrue(state.totalWatts > 0f)
        assertTrue(state.predictedRuntimeMinutes > 0)
    }

    @Test
    fun performanceProfileUnlocks120Hz() {
        val state = performanceGovernor().state.value
        assertEquals(120, state.effectiveRefreshHz)
        assertEquals(PowerProfile.PERFORMANCE_120HZ, state.profile)
        assertEquals(120, PowerProfile.PERFORMANCE_120HZ.refreshHz)
    }

    @Test
    fun enduranceProfileCaps72HzAndBrightness() {
        val governor = ComputePuckPowerGovernor(initialProfile = PowerProfile.ENDURANCE_72HZ)
        val state = governor.state.value
        assertEquals(72, state.effectiveRefreshHz)
        assertEquals(0.85f, state.brightnessCap, eps)
    }

    @Test
    fun flightSaverMaximizesRuntime() {
        val telemetry = PuckTelemetry(batteryPercent = 80, brightnessFraction = 1f, activeApps = 4)
        val balanced = ComputePuckPowerGovernor(initialProfile = PowerProfile.BALANCED_90HZ)
        balanced.update(telemetry)
        val saver = ComputePuckPowerGovernor(initialProfile = PowerProfile.FLIGHT_SAVER)
        saver.update(telemetry)
        assertEquals(72, saver.state.value.effectiveRefreshHz)
        assertEquals(0.55f, saver.state.value.brightnessCap, eps)
        assertEquals(0.55f, saver.state.value.effectiveBrightness, eps)
        assertTrue(saver.state.value.predictedRuntimeMinutes > balanced.state.value.predictedRuntimeMinutes)
        assertTrue(saver.state.value.totalWatts < balanced.state.value.totalWatts)
    }

    @Test
    fun setProfileUpdatesEffectiveRefresh() {
        val governor = ComputePuckPowerGovernor(initialProfile = PowerProfile.BALANCED_90HZ)
        governor.setProfile(PowerProfile.ENDURANCE_72HZ)
        assertEquals(72, governor.state.value.effectiveRefreshHz)
        governor.setProfile(PowerProfile.PERFORMANCE_120HZ)
        assertEquals(120, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun effectiveBrightnessIsCappedByGovernor() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(brightnessFraction = 1f))
        assertEquals(1f, governor.state.value.effectiveBrightness, eps)
        governor.setProfile(PowerProfile.FLIGHT_SAVER)
        assertEquals(0.55f, governor.state.value.effectiveBrightness, eps)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Governor: thermal step-down + hysteresis
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun warmSocTempSteps120DownTo90AndRaisesThermalAlert() {
        val governor = performanceGovernor()
        val alerts = governor.update(PuckTelemetry(socTempC = 46f, skinTempC = 30f))
        val state = governor.state.value
        assertEquals(ThermalBand.WARM, state.thermalBand)
        assertEquals(90, state.effectiveRefreshHz)
        assertEquals(0.85f, state.brightnessCap, eps)
        assertTrue(alerts.contains(PowerAlert.THERMAL_THROTTLE))
    }

    @Test
    fun hotSocTempStepsDownTo72AndCapsBrightness() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 54f, skinTempC = 30f))
        val state = governor.state.value
        assertEquals(ThermalBand.HOT, state.thermalBand)
        assertEquals(72, state.effectiveRefreshHz)
        assertEquals(0.70f, state.brightnessCap, eps)
        assertTrue(state.alerts.contains(PowerAlert.THERMAL_THROTTLE))
    }

    @Test
    fun criticalSocTempHolds72AndCapsBrightnessFiftyPercent() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 61f, skinTempC = 30f))
        val state = governor.state.value
        assertEquals(ThermalBand.CRITICAL, state.thermalBand)
        assertEquals(72, state.effectiveRefreshHz)
        assertEquals(0.50f, state.brightnessCap, eps)
    }

    @Test
    fun skinTemperatureAloneCanTriggerWarmBand() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 35f, skinTempC = 40f))
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)
        assertEquals(90, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun skinTemperatureAloneCanTriggerHotBand() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 35f, skinTempC = 44f))
        assertEquals(ThermalBand.HOT, governor.state.value.thermalBand)
        assertEquals(72, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun justBelowWarmThresholdStaysNominal() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 45.9f, skinTempC = 39.9f))
        assertEquals(ThermalBand.NOMINAL, governor.state.value.thermalBand)
        assertEquals(120, governor.state.value.effectiveRefreshHz)
        assertFalse(governor.state.value.alerts.contains(PowerAlert.THERMAL_THROTTLE))
    }

    @Test
    fun warmBandHysteresisPreventsRefreshOscillation() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 46f, skinTempC = 30f))
        assertEquals(90, governor.state.value.effectiveRefreshHz)

        // Drops into the deadband: no escalation back to 120 Hz yet.
        governor.update(PuckTelemetry(socTempC = 44f, skinTempC = 36f))
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)
        assertEquals(90, governor.state.value.effectiveRefreshHz)

        // Still above exit thresholds.
        governor.update(PuckTelemetry(socTempC = 42.5f, skinTempC = 36f))
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)

        // Clears both exit thresholds (42 C / 37 C).
        governor.update(PuckTelemetry(socTempC = 41f, skinTempC = 36f))
        assertEquals(ThermalBand.NOMINAL, governor.state.value.thermalBand)
        assertEquals(120, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun coolingStepsDownOneThermalBandPerUpdate() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 62f, skinTempC = 35f))
        assertEquals(ThermalBand.CRITICAL, governor.state.value.thermalBand)

        governor.update(PuckTelemetry(socTempC = 56f, skinTempC = 35f))
        assertEquals(ThermalBand.HOT, governor.state.value.thermalBand)

        governor.update(PuckTelemetry(socTempC = 48f, skinTempC = 35f))
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)

        governor.update(PuckTelemetry(socTempC = 40f, skinTempC = 35f))
        assertEquals(ThermalBand.NOMINAL, governor.state.value.thermalBand)
        assertEquals(120, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun criticalBandDoesNotDropWhileAboveExitThreshold() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 62f, skinTempC = 35f))
        governor.update(PuckTelemetry(socTempC = 58f, skinTempC = 35f))
        assertEquals(ThermalBand.CRITICAL, governor.state.value.thermalBand)
        governor.update(PuckTelemetry(socTempC = 56.5f, skinTempC = 35f))
        assertEquals(ThermalBand.HOT, governor.state.value.thermalBand)
    }

    @Test
    fun initialHotTelemetryStartsInThrottledBand() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PERFORMANCE_120HZ,
            initialTelemetry = PuckTelemetry(socTempC = 65f, skinTempC = 48f),
        )
        val state = governor.state.value
        assertEquals(ThermalBand.CRITICAL, state.thermalBand)
        assertEquals(72, state.effectiveRefreshHz)
        assertTrue(state.alerts.contains(PowerAlert.THERMAL_THROTTLE))
    }

    @Test
    fun setProfilePreservesThermalHysteresis() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 47f, skinTempC = 30f))
        governor.setProfile(PowerProfile.ENDURANCE_72HZ)
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)
        governor.setProfile(PowerProfile.PERFORMANCE_120HZ)
        assertEquals(ThermalBand.WARM, governor.state.value.thermalBand)
        assertEquals(90, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun thermalBrightnessCapFeedsPowerEstimate() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 47f, skinTempC = 30f, brightnessFraction = 1f))
        val state = governor.state.value
        assertEquals(0.85f, state.effectiveBrightness, eps)
        val expected = PuckPowerModel.estimate(
            PuckPowerInput(
                refreshHz = 90,
                brightnessFraction = 0.85f,
                tintLevel = state.telemetry.tintLevel,
                activeApps = state.telemetry.activeApps,
                neuTtsActive = state.telemetry.neuTtsActive,
                whisperActive = state.telemetry.whisperActive,
                wifiEnabled = state.telemetry.wifiEnabled,
                btEnabled = state.telemetry.btEnabled,
                npuLoad = state.telemetry.npuLoad,
                cpuLoad = state.telemetry.cpuLoad,
                gpuLoad = state.telemetry.gpuLoad,
                x1sActive = state.telemetry.x1sActive,
            ),
        )
        assertEquals(expected.totalWatts, state.totalWatts, eps)
    }

    @Test
    fun naNTemperatureAndBrightnessAreSanitized() {
        val governor = performanceGovernor()
        governor.update(
            PuckTelemetry(
                socTempC = Float.NaN,
                skinTempC = Float.NaN,
                brightnessFraction = Float.NaN,
            ),
        )
        val state = governor.state.value
        assertEquals(ThermalBand.NOMINAL, state.thermalBand)
        assertEquals(0f, state.effectiveBrightness, eps)
        assertTrue(state.totalWatts > 0f)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Governor: battery thresholds & alerts
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun lowBatteryCapsRefreshAt90AndRaisesLow20() {
        val governor = performanceGovernor()
        val alerts = governor.update(PuckTelemetry(batteryPercent = 20, charging = false))
        val state = governor.state.value
        assertEquals(90, state.effectiveRefreshHz)
        assertEquals(0.80f, state.brightnessCap, eps)
        assertTrue(alerts.contains(PowerAlert.LOW_20))
        assertFalse(alerts.contains(PowerAlert.CRITICAL_10))
    }

    @Test
    fun batteryAt21PercentHasNoLowAlert() {
        val governor = performanceGovernor()
        val alerts = governor.update(PuckTelemetry(batteryPercent = 21, charging = false))
        assertEquals(120, governor.state.value.effectiveRefreshHz)
        assertFalse(alerts.contains(PowerAlert.LOW_20))
        assertFalse(alerts.contains(PowerAlert.CRITICAL_10))
    }

    @Test
    fun criticalBatteryCapsAt72AndRaisesBothAlerts() {
        val governor = performanceGovernor()
        val alerts = governor.update(PuckTelemetry(batteryPercent = 10, charging = false))
        val state = governor.state.value
        assertEquals(72, state.effectiveRefreshHz)
        assertEquals(0.60f, state.brightnessCap, eps)
        assertTrue(alerts.contains(PowerAlert.LOW_20))
        assertTrue(alerts.contains(PowerAlert.CRITICAL_10))
    }

    @Test
    fun chargingLowBatteryKeepsProfileRefresh() {
        val governor = performanceGovernor()
        val alerts = governor.update(
            PuckTelemetry(
                batteryPercent = 10,
                charging = true,
                chargerWatts = 57f,
            ),
        )
        val state = governor.state.value
        assertEquals(120, state.effectiveRefreshHz)
        assertEquals(1f, state.brightnessCap, eps)
        assertTrue(alerts.contains(PowerAlert.CRITICAL_10))
        assertTrue(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
    }

    @Test
    fun alertsAreOrderedStructuredAndMirroredInState() {
        val governor = performanceGovernor()
        val alerts = governor.update(
            PuckTelemetry(
                batteryPercent = 8,
                socTempC = 47f,
                skinTempC = 30f,
                charging = true,
                chargerWatts = 57f,
            ),
        )
        assertEquals(
            listOf(
                PowerAlert.LOW_20,
                PowerAlert.CRITICAL_10,
                PowerAlert.THERMAL_THROTTLE,
                PowerAlert.FAST_CHARGE_ACTIVE,
            ),
            alerts,
        )
        assertEquals(alerts, governor.state.value.alerts)
        assertEquals(alerts, governor.currentAlerts())
        assertEquals(alerts, governor.onTelemetry(governor.state.value.telemetry))
        assertEquals(PowerAlertSeverity.CRITICAL, PowerAlert.CRITICAL_10.severity)
        assertEquals(PowerAlertSeverity.INFO, PowerAlert.FAST_CHARGE_ACTIVE.severity)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Governor: charging, PD & pass-through
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun fastChargerRaisesFastChargeAlertAndChargeEtas() {
        val governor = performanceGovernor()
        val alerts = governor.update(
            PuckTelemetry(batteryPercent = 50, charging = true, chargerWatts = 57f),
        )
        val state = governor.state.value
        assertTrue(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
        assertFalse(alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
        assertTrue((state.chargeTo80Minutes ?: 0) > 0)
        assertTrue((state.chargeTo100Minutes ?: 0) > (state.chargeTo80Minutes ?: 0))
        assertEquals(120, state.effectiveRefreshHz)
    }

    @Test
    fun moderateChargerDoesNotRaiseFastChargeAlert() {
        val governor = ComputePuckPowerGovernor(initialProfile = PowerProfile.BALANCED_90HZ)
        val alerts = governor.update(
            PuckTelemetry(batteryPercent = 50, charging = true, chargerWatts = 30f),
        )
        assertFalse(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
        assertFalse(alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
        assertNotNull(governor.state.value.chargeTo80Minutes)
    }

    @Test
    fun underpoweredCableCaps120HzAndRaisesAlert() {
        val governor = performanceGovernor()
        val alerts = governor.update(
            PuckTelemetry(batteryPercent = 60, charging = true, chargerWatts = 15f),
        )
        val state = governor.state.value
        assertEquals(90, state.effectiveRefreshHz)
        assertTrue(alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
        assertFalse(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
    }

    @Test
    fun chargerAtExactly20WattsIsNotUnderpowered() {
        val governor = performanceGovernor()
        val alerts = governor.update(
            PuckTelemetry(batteryPercent = 60, charging = true, chargerWatts = 20f),
        )
        assertEquals(120, governor.state.value.effectiveRefreshHz)
        assertFalse(alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
    }

    @Test
    fun passThroughProfileBypassesBatteryAt57WattsAndUnlocks120Hz() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PASS_THROUGH_CHARGING,
        )
        val alerts = governor.update(
            PuckTelemetry(batteryPercent = 55, charging = true, chargerWatts = 57f),
        )
        val state = governor.state.value
        assertTrue(state.chargeBypassActive)
        assertEquals(120, state.effectiveRefreshHz)
        assertTrue(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
    }

    @Test
    fun passThroughProfileFallsBackTo90HzWhenUnplugged() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PASS_THROUGH_CHARGING,
        )
        val state = governor.state.value
        assertFalse(state.chargeBypassActive)
        assertEquals(90, state.effectiveRefreshHz)
        assertNull(state.chargeTo80Minutes)
        assertNull(state.chargeTo100Minutes)
    }

    @Test
    fun passThroughProfileRequiresFastChargerForBypass() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PASS_THROUGH_CHARGING,
        )
        governor.update(PuckTelemetry(charging = true, chargerWatts = 30f))
        assertFalse(governor.state.value.chargeBypassActive)
        assertEquals(90, governor.state.value.effectiveRefreshHz)

        governor.update(PuckTelemetry(charging = true, chargerWatts = 45f))
        assertTrue(governor.state.value.chargeBypassActive)
        assertEquals(120, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun passThroughProfileWithWeakCableRaisesUnderpowered() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PASS_THROUGH_CHARGING,
        )
        val alerts = governor.update(PuckTelemetry(charging = true, chargerWatts = 12f))
        assertFalse(governor.state.value.chargeBypassActive)
        assertTrue(alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
        assertFalse(alerts.contains(PowerAlert.FAST_CHARGE_ACTIVE))
    }

    @Test
    fun thermalBandStillThrottlesPassThroughCharging() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.PASS_THROUGH_CHARGING,
        )
        governor.update(
            PuckTelemetry(charging = true, chargerWatts = 57f, socTempC = 55f),
        )
        val state = governor.state.value
        assertTrue(state.chargeBypassActive)
        assertEquals(ThermalBand.HOT, state.thermalBand)
        assertEquals(72, state.effectiveRefreshHz)
    }

    @Test
    fun chargeEtasAreNullWhenNotCharging() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(batteryPercent = 40, charging = false, chargerWatts = 0f))
        assertNull(governor.state.value.chargeTo80Minutes)
        assertNull(governor.state.value.chargeTo100Minutes)
    }

    @Test
    fun chargingAtFullBatteryReturnsZeroEtas() {
        val governor = performanceGovernor()
        governor.update(
            PuckTelemetry(batteryPercent = 100, charging = true, chargerWatts = 57f),
        )
        assertEquals(0, governor.state.value.chargeTo80Minutes)
        assertEquals(0, governor.state.value.chargeTo100Minutes)
    }

    @Test
    fun underpoweredChargerCannotOffsetHeavyLoadSoEtaIsNull() {
        val governor = performanceGovernor()
        governor.update(
            PuckTelemetry(
                batteryPercent = 40,
                charging = true,
                chargerWatts = 5f,
                brightnessFraction = 1f,
                activeApps = 12,
            ),
        )
        assertNull(governor.state.value.chargeTo80Minutes)
        assertNull(governor.state.value.chargeTo100Minutes)
        assertTrue(governor.state.value.alerts.contains(PowerAlert.CABLE_UNDERPOWERED))
    }

    // ───────────────────────────────────────────────────────────────────────
    // Governor: 80 % charge limit
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun chargeLimitHoldsAtEightyPercent() {
        val governor = performanceGovernor(limit = true)
        governor.update(PuckTelemetry(batteryPercent = 80, charging = true, chargerWatts = 57f))
        val state = governor.state.value
        assertTrue(state.chargeLimitEnabled)
        assertEquals(80, state.chargeLimitPercent)
        assertTrue(state.chargeLimitReached)
        assertNull(state.chargeTo100Minutes)
        assertEquals(0, state.chargeTo80Minutes)
    }

    @Test
    fun chargeLimitDoesNotBlockBelowEighty() {
        val governor = performanceGovernor(limit = true)
        governor.update(PuckTelemetry(batteryPercent = 60, charging = true, chargerWatts = 57f))
        val state = governor.state.value
        assertFalse(state.chargeLimitReached)
        assertTrue((state.chargeTo80Minutes ?: 0) > 0)
        assertNull(state.chargeTo100Minutes)
    }

    @Test
    fun togglingChargeLimitRecomputesState() {
        val governor = performanceGovernor(limit = false)
        governor.update(PuckTelemetry(batteryPercent = 90, charging = true, chargerWatts = 57f))
        assertFalse(governor.state.value.chargeLimitEnabled)
        assertEquals(100, governor.state.value.chargeLimitPercent)
        assertFalse(governor.state.value.chargeLimitReached)
        assertNotNull(governor.state.value.chargeTo100Minutes)

        governor.setChargeLimit(true)
        val limited = governor.state.value
        assertTrue(limited.chargeLimitEnabled)
        assertEquals(80, limited.chargeLimitPercent)
        assertTrue(limited.chargeLimitReached)
        assertNull(limited.chargeTo100Minutes)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Serialization & misc
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun powerStateSerializationRoundTripPreservesFields() {
        val governor = ComputePuckPowerGovernor(
            initialProfile = PowerProfile.FLIGHT_SAVER,
            chargeLimitEnabled = true,
        )
        governor.update(
            PuckTelemetry(
                batteryPercent = 12,
                socTempC = 47f,
                skinTempC = 41f,
                charging = true,
                chargerWatts = 57f,
                activeApps = 6,
                neuTtsActive = true,
            ),
        )
        val original = governor.state.value
        val encoded = Json.encodeToString(original)
        val decoded = Json.decodeFromString<PuckPowerState>(encoded)
        assertEquals(original, decoded)
        assertEquals(PowerProfile.FLIGHT_SAVER, decoded.profile)
        assertEquals(ThermalBand.WARM, decoded.thermalBand)
        assertEquals(original.alerts, decoded.alerts)
    }

    @Test
    fun powerProfileEnumSerializesByName() {
        val json = Json.encodeToString(PowerProfile.PASS_THROUGH_CHARGING)
        assertEquals("\"PASS_THROUGH_CHARGING\"", json)
        assertEquals(
            PowerProfile.PASS_THROUGH_CHARGING,
            Json.decodeFromString<PowerProfile>(json),
        )
    }

    @Test
    fun telemetrySerializationRoundTrip() {
        val telemetry = PuckTelemetry(
            batteryPercent = 42,
            socTempC = 49.5f,
            skinTempC = 41.5f,
            charging = true,
            chargerWatts = 57f,
            brightnessFraction = 0.75f,
            tintLevel = 4,
            activeApps = 9,
            neuTtsActive = true,
            whisperActive = true,
        )
        val decoded = Json.decodeFromString<PuckTelemetry>(Json.encodeToString(telemetry))
        assertEquals(telemetry, decoded)
    }

    @Test
    fun governorRemainsStableAcrossRepeatedUpdates() {
        val governor = performanceGovernor()
        val telemetry = PuckTelemetry(batteryPercent = 70, socTempC = 37f, skinTempC = 31f)
        repeat(50) {
            val alerts = governor.update(telemetry)
            assertEquals(120, governor.state.value.effectiveRefreshHz)
            assertTrue(alerts.isEmpty())
        }
        val first = governor.state.value
        governor.update(telemetry)
        assertEquals(first, governor.state.value)
    }

    @Test
    fun runtimeMinutesTracksBatteryAndLoadChanges() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(batteryPercent = 90, socTempC = 35f, skinTempC = 30f))
        val high = governor.state.value.predictedRuntimeMinutes
        governor.update(PuckTelemetry(batteryPercent = 30, socTempC = 35f, skinTempC = 30f))
        val low = governor.state.value.predictedRuntimeMinutes
        assertTrue(low < high)
        val expectedLow = PuckPowerModel.remainingMinutes(
            governor.state.value.remainingWh,
            governor.state.value.totalWatts,
        )
        assertEquals(expectedLow, low)
    }

    @Test
    fun extremeTemperaturesAreClampedSafely() {
        val governor = performanceGovernor()
        governor.update(PuckTelemetry(socTempC = 999f, skinTempC = 999f))
        assertEquals(ThermalBand.CRITICAL, governor.state.value.thermalBand)
        assertEquals(120f, governor.state.value.socTempC, eps)
        assertEquals(72, governor.state.value.effectiveRefreshHz)
    }

    @Test
    fun estimatedTotalWattsIsConsistentWithAbsoluteDifference() {
        val a = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 120, brightnessFraction = 0.9f))
        val b = PuckPowerModel.estimate(PuckPowerInput(refreshHz = 72, brightnessFraction = 0.4f))
        assertTrue(abs(a.totalWatts - b.totalWatts) > 1f)
        assertEquals(a.totalWatts - b.totalWatts, abs(a.totalWatts - b.totalWatts), eps)
    }
}

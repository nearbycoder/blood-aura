package com.bloodaura.workspace.widgets

import com.bloodaura.core.protocol.AuraMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class SpatialWidgetRegistryTest {

    private fun registry(
        initialWidgets: List<SpatialWidgetState>? = emptyList(),
        initialDevices: List<SmartHomeDevice> = emptyList(),
        initialTelemetry: PuckTelemetrySnapshot = PuckTelemetrySnapshot(),
        initialAutoDimming: Boolean = false,
        clock: () -> Long = { 1_000L },
    ): SpatialWidgetRegistry = SpatialWidgetRegistry(
        initialWidgets = initialWidgets,
        initialTelemetry = initialTelemetry,
        initialDevices = initialDevices,
        initialAutoDimming = initialAutoDimming,
        clock = clock,
        idGenerator = { kind, index -> "${kind.wire}-${index + 1}" },
    )

    private fun jsonObjectOf(body: String) = Json.parseToJsonElement(body).jsonObject

    // ── Battery estimator physics ────────────────────────────────────────────

    @Test
    fun batteryConstants_matchXrealAuraHardwareSpec() {
        assertEquals(4455, PuckTelemetrySnapshot.BATTERY_CAPACITY_MAH)
        assertEquals(4455, AuraBatteryEstimator.BATTERY_CAPACITY_MAH)
        assertEquals(34.84f, PuckTelemetrySnapshot.BATTERY_ENERGY_WH, 0.001f)
        assertEquals(34.84f, AuraBatteryEstimator.BATTERY_ENERGY_WH, 0.001f)
        assertEquals(57f, PuckTelemetrySnapshot.MAX_CHARGE_WATTS, 0.001f)
        assertEquals(57f, AuraBatteryEstimator.MAX_CHARGE_WATTS, 0.001f)

        // 4,455 mAh at the documented 34.84 Wh pack equals ~7.82 V nominal.
        val derivedVoltage = PuckTelemetrySnapshot.BATTERY_ENERGY_WH / (PuckTelemetrySnapshot.BATTERY_CAPACITY_MAH / 1000f)
        assertEquals(7.82f, derivedVoltage, 0.01f)
        assertEquals(derivedVoltage, PuckTelemetrySnapshot.NOMINAL_VOLTAGE_V, 0.01f)
        val wh = (PuckTelemetrySnapshot.BATTERY_CAPACITY_MAH / 1000f) * PuckTelemetrySnapshot.NOMINAL_VOLTAGE_V
        assertEquals(34.84f, wh, 0.1f)
    }

    @Test
    fun batteryEstimator_refreshRateScalesDrainAndRuntime() {
        val base = BatteryDrainInputs(
            refreshRateHz = 90,
            brightnessPercent = 80,
            dimmingLevel = 2,
            activePanels = 1,
            neuttsUsage = NeuttsUsage.OFF,
        )
        val e72 = AuraBatteryEstimator.estimate(base.copy(refreshRateHz = 72))
        val e90 = AuraBatteryEstimator.estimate(base)
        val e120 = AuraBatteryEstimator.estimate(base.copy(refreshRateHz = 120))

        assertEquals(72, e72.effectiveRefreshHz)
        assertEquals(90, e90.effectiveRefreshHz)
        assertEquals(120, e120.effectiveRefreshHz)

        assertTrue(e72.drainWatts < e90.drainWatts)
        assertTrue(e90.drainWatts < e120.drainWatts)
        assertTrue(e72.hoursRemaining > e90.hoursRemaining)
        assertTrue(e90.hoursRemaining > e120.hoursRemaining)

        // Refresh factor applies to both the micro-OLED panels and panel compositor.
        assertEquals(0.82f / 1.0f, e72.displayWatts / e90.displayWatts, 1e-4f)
        assertEquals(1.32f / 1.0f, e120.displayWatts / e90.displayWatts, 1e-4f)
        assertEquals(0.82f, e72.panelWatts / e90.panelWatts, 1e-4f)
        assertEquals(1.32f, e120.panelWatts / e90.panelWatts, 1e-4f)

        // Exact 90 Hz / 80% / dim 2 / 1 panel / TTS off physics at 34.84 Wh.
        assertEquals(2.4f, e90.baselineWatts, 1e-4f)
        assertEquals(5.8f * 0.86f * 0.90f, e90.displayWatts, 1e-4f)
        assertEquals(0.42f, e90.panelWatts, 1e-4f)
        assertEquals(0f, e90.neuttsWatts, 1e-4f)
        assertEquals(7.3092f, e90.drainWatts, 1e-3f)
        assertEquals(34.84f, e90.remainingWh, 1e-4f)
        assertEquals(34.84f / 7.3092f, e90.hoursRemaining, 1e-3f)
        assertEquals((e90.hoursRemaining * 60f).roundToInt(), e90.minutesRemaining)

        // Realistic XREAL Aura runtime envelope at 100% battery.
        assertEquals(5.42f, e72.hoursRemaining, 0.02f)
        assertEquals(4.77f, e90.hoursRemaining, 0.02f)
        assertEquals(3.92f, e120.hoursRemaining, 0.02f)
        assertTrue(e72.hoursRemaining in 4.5f..6.5f)
        assertTrue(e90.hoursRemaining in 4.0f..5.5f)
        assertTrue(e120.hoursRemaining in 3.2f..4.5f)
    }

    @Test
    fun batteryEstimator_brightnessDimmingPanelsAndNeuttsAreMonotonic() {
        val base = BatteryDrainInputs(90, 80, 2, 1, NeuttsUsage.OFF)

        // Brightness: higher panel luminance draws more power (dim 0 to isolate brightness).
        val brightBase = base.copy(dimmingLevel = 0)
        val b0 = AuraBatteryEstimator.estimate(brightBase.copy(brightnessPercent = 0))
        val b50 = AuraBatteryEstimator.estimate(brightBase.copy(brightnessPercent = 50))
        val b100 = AuraBatteryEstimator.estimate(brightBase.copy(brightnessPercent = 100))
        assertTrue(b0.drainWatts < b50.drainWatts && b50.drainWatts < b100.drainWatts)
        assertTrue(b0.hoursRemaining > b50.hoursRemaining && b50.hoursRemaining > b100.hoursRemaining)
        assertEquals(0.30f, b0.displayWatts / 5.8f, 1e-4f)
        assertEquals(0.65f, b50.displayWatts / 5.8f, 1e-4f)
        assertEquals(1.0f, b100.displayWatts / 5.8f, 1e-4f)

        // Electrochromic dimming: darker tint = less emitted additive light.
        val dims = (0..5).map { level -> AuraBatteryEstimator.estimate(base.copy(dimmingLevel = level)) }
        for (i in 0 until dims.lastIndex) {
            assertTrue("dim $i vs ${i + 1}", dims[i].drainWatts > dims[i + 1].drainWatts)
            assertTrue(dims[i].hoursRemaining < dims[i + 1].hoursRemaining)
        }
        assertEquals(5.8f * 0.86f, dims[0].displayWatts, 1e-4f)
        assertEquals(5.8f * 0.86f * 0.75f, dims[5].displayWatts, 1e-4f)

        // Active panel count: each surface adds 0.42 W at 90 Hz.
        val p0 = AuraBatteryEstimator.estimate(base.copy(activePanels = 0))
        val p1 = AuraBatteryEstimator.estimate(base.copy(activePanels = 1))
        val p4 = AuraBatteryEstimator.estimate(base.copy(activePanels = 4))
        assertEquals(0f, p0.panelWatts, 1e-4f)
        assertEquals(0.42f, p1.panelWatts, 1e-4f)
        assertEquals(1.68f, p4.panelWatts, 1e-4f)
        assertTrue(p0.drainWatts < p1.drainWatts && p1.drainWatts < p4.drainWatts)
        assertTrue(p0.hoursRemaining > p1.hoursRemaining && p1.hoursRemaining > p4.hoursRemaining)
        // 12-panel hardware ceiling.
        val p12 = AuraBatteryEstimator.estimate(base.copy(activePanels = 12))
        val p99 = AuraBatteryEstimator.estimate(base.copy(activePanels = 99))
        assertEquals(12, AuraBatteryEstimator.normalizeInputs(base.copy(activePanels = 99)).activePanels)
        assertEquals(p12.drainWatts, p99.drainWatts, 1e-4f)

        // NeuTTS Mini 1 local voice usage.
        val usages = NeuttsUsage.entries
        val estimates = usages.map { AuraBatteryEstimator.estimate(base.copy(neuttsUsage = it)) }
        for (i in 0 until estimates.lastIndex) {
            assertTrue(usages[i].averageWatts < usages[i + 1].averageWatts)
            assertTrue(estimates[i].drainWatts < estimates[i + 1].drainWatts)
            assertTrue(estimates[i].hoursRemaining > estimates[i + 1].hoursRemaining)
        }
        assertEquals(NeuttsUsage.SPEAKING.averageWatts, estimates[usages.indexOf(NeuttsUsage.SPEAKING)].neuttsWatts, 1e-5f)
        assertEquals(NeuttsUsage.CLONING.averageWatts, estimates.last().neuttsWatts, 1e-5f)
    }

    @Test
    fun batteryEstimator_clampsInputsAndBatteryPercentage() {
        // Nearest supported panel mode (72 / 90 / 120 Hz).
        assertEquals(72, AuraBatteryEstimator.normalizeRefreshRate(72))
        assertEquals(90, AuraBatteryEstimator.normalizeRefreshRate(90))
        assertEquals(120, AuraBatteryEstimator.normalizeRefreshRate(120))
        assertEquals(72, AuraBatteryEstimator.normalizeRefreshRate(60))
        assertEquals(72, AuraBatteryEstimator.normalizeRefreshRate(0))
        assertEquals(72, AuraBatteryEstimator.normalizeRefreshRate(-120))
        assertEquals(90, AuraBatteryEstimator.normalizeRefreshRate(100))
        assertEquals(120, AuraBatteryEstimator.normalizeRefreshRate(144))
        assertEquals(120, AuraBatteryEstimator.normalizeRefreshRate(1000))

        val wild = AuraBatteryEstimator.normalizeInputs(
            BatteryDrainInputs(
                refreshRateHz = 300,
                brightnessPercent = 250,
                dimmingLevel = 99,
                activePanels = 999,
                neuttsUsage = NeuttsUsage.SPEAKING,
            ),
        )
        assertEquals(120, wild.refreshRateHz)
        assertEquals(100, wild.brightnessPercent)
        assertEquals(5, wild.dimmingLevel)
        assertEquals(12, wild.activePanels)

        val low = AuraBatteryEstimator.normalizeInputs(
            BatteryDrainInputs(
                refreshRateHz = -1,
                brightnessPercent = -20,
                dimmingLevel = -4,
                activePanels = -8,
                neuttsUsage = NeuttsUsage.OFF,
            ),
        )
        assertEquals(72, low.refreshRateHz)
        assertEquals(0, low.brightnessPercent)
        assertEquals(0, low.dimmingLevel)
        assertEquals(0, low.activePanels)

        val base = BatteryDrainInputs(90, 80, 2, 1, NeuttsUsage.OFF)
        val full = AuraBatteryEstimator.estimate(base, batteryPct = 100)
        val half = AuraBatteryEstimator.estimate(base, batteryPct = 50)
        val over = AuraBatteryEstimator.estimate(base, batteryPct = 150)
        val empty = AuraBatteryEstimator.estimate(base, batteryPct = 0)
        val negative = AuraBatteryEstimator.estimate(base, batteryPct = -20)

        assertEquals(34.84f, full.remainingWh, 1e-4f)
        assertEquals(17.42f, half.remainingWh, 1e-4f)
        assertEquals(full.hoursRemaining / 2f, half.hoursRemaining, 1e-4f)
        assertEquals(full.minutesRemaining / 2, half.minutesRemaining)
        assertEquals(100, over.batteryPct)
        assertEquals(full.hoursRemaining, over.hoursRemaining, 1e-4f)
        assertEquals(0, empty.batteryPct)
        assertEquals(0f, empty.remainingWh, 1e-5f)
        assertEquals(0f, empty.hoursRemaining, 1e-5f)
        assertEquals(0, empty.minutesRemaining)
        assertTrue(empty.isDepleted)
        assertEquals(0, negative.batteryPct)
        assertEquals(0f, negative.hoursRemaining, 1e-5f)

        // Runtime formatting.
        assertEquals("0m", BatteryRuntimeEstimate.formatHoursMinutes(0f))
        assertEquals("0m", BatteryRuntimeEstimate.formatHoursMinutes(-2f))
        assertEquals("0m", BatteryRuntimeEstimate.formatHoursMinutes(Float.NaN))
        assertEquals("45m", BatteryRuntimeEstimate.formatHoursMinutes(0.75f))
        assertEquals("1h 30m", BatteryRuntimeEstimate.formatHoursMinutes(1.5f))
        assertEquals("4h 46m", full.formattedRuntime)
    }

    @Test
    fun batteryEstimator_realisticPowerSaverVsMaxWorkloadEnvelope() {
        val saver = AuraBatteryEstimator.estimate(
            BatteryDrainInputs(
                refreshRateHz = 72,
                brightnessPercent = 20,
                dimmingLevel = 5,
                activePanels = 0,
                neuttsUsage = NeuttsUsage.OFF,
            ),
            batteryPct = 100,
        )
        val maxed = AuraBatteryEstimator.estimate(
            BatteryDrainInputs(
                refreshRateHz = 120,
                brightnessPercent = 100,
                dimmingLevel = 0,
                activePanels = 6,
                neuttsUsage = NeuttsUsage.CLONING,
            ),
            batteryPct = 100,
        )

        // 72 Hz / dim 5 power-saver should last most of a workday.
        assertEquals(8.78f, saver.hoursRemaining, 0.05f)
        assertTrue(saver.hoursRemaining in 7.5f..11f)
        // 120 Hz / 1050-nit display / 6 panels / local voice cloning is heavy.
        assertEquals(15.2324f, maxed.drainWatts, 1e-3f)
        assertEquals(2.287f, maxed.hoursRemaining, 0.02f)
        assertTrue(maxed.hoursRemaining in 1.8f..3.0f)
        assertTrue(maxed.hoursRemaining < saver.hoursRemaining / 3f)
        // Breakdown components always sum to the total drain.
        listOf(saver, maxed).forEach { e ->
            assertEquals(e.baselineWatts + e.displayWatts + e.panelWatts + e.neuttsWatts, e.drainWatts, 1e-4f)
        }
    }

    @Test
    fun batteryEstimator_breakdownFactorsAndSumAreConsistent() {
        val inputs = BatteryDrainInputs(
            refreshRateHz = 120,
            brightnessPercent = 100,
            dimmingLevel = 0,
            activePanels = 4,
            neuttsUsage = NeuttsUsage.SPEAKING,
        )
        val breakdown = AuraBatteryEstimator.breakdown(inputs)
        assertEquals(120, breakdown.effectiveRefreshHz)
        assertEquals(1.32f, breakdown.refreshFactor, 1e-5f)
        assertEquals(1.0f, breakdown.brightnessFactor, 1e-5f)
        assertEquals(1.0f, breakdown.dimmingFactor, 1e-5f)
        assertEquals(4, breakdown.activePanels)
        assertEquals(NeuttsUsage.SPEAKING, breakdown.neuttsUsage)
        assertEquals(2.4f, breakdown.baselineWatts, 1e-5f)
        assertEquals(5.8f * 1.32f, breakdown.displayWatts, 1e-4f)
        assertEquals(4 * 0.42f * 1.32f, breakdown.panelWatts, 1e-4f)
        assertEquals(1.35f, breakdown.neuttsWatts, 1e-5f)
        assertEquals(
            breakdown.baselineWatts + breakdown.displayWatts + breakdown.panelWatts + breakdown.neuttsWatts,
            breakdown.totalWatts,
            1e-4f,
        )
        assertTrue(breakdown.totalWatts >= AuraBatteryEstimator.MIN_DRAIN_WATTS)

        val outOfBounds = AuraBatteryEstimator.breakdown(
            BatteryDrainInputs(300, 250, 99, 99, NeuttsUsage.OFF),
        )
        assertEquals(120, outOfBounds.effectiveRefreshHz)
        assertEquals(12, outOfBounds.activePanels)
        assertEquals(1.0f, outOfBounds.brightnessFactor, 1e-5f)
        assertEquals(0.75f, outOfBounds.dimmingFactor, 1e-5f)
    }

    // ── Registry battery + telemetry integration ─────────────────────────────

    @Test
    fun registry_estimatesRuntimeFromLiveInputsAndTelemetry() {
        val reg = registry(initialTelemetry = PuckTelemetrySnapshot(batteryPct = 80))
        val initialExpected = AuraBatteryEstimator.hoursRemaining(
            refreshRateHz = 90,
            brightnessPercent = 80,
            dimmingLevel = 2,
            activePanels = 1,
            neuttsUsage = NeuttsUsage.OFF,
            batteryPct = 80,
        )
        assertEquals(initialExpected, reg.telemetry.value.estimatedHoursLeft, 1e-4f)
        assertEquals(1, reg.powerInputs.value.activePanels)
        assertEquals(2, reg.powerInputs.value.dimmingLevel)
        assertEquals(80, reg.telemetry.value.batteryPct)

        val after120 = reg.setRefreshRate(120)
        assertEquals(120, after120.effectiveRefreshHz)
        assertEquals(120, reg.powerInputs.value.refreshRateHz)
        assertEquals(after120.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)
        assertTrue(after120.hoursRemaining < initialExpected)

        val afterBrightness = reg.setBrightnessPercent(30)
        assertEquals(30, reg.powerInputs.value.brightnessPercent)
        assertTrue(afterBrightness.drainWatts < after120.drainWatts)
        assertEquals(afterBrightness.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)

        val afterPanels = reg.setActivePanels(4)
        assertEquals(4, reg.powerInputs.value.activePanels)
        assertEquals(4, reg.telemetry.value.activePanels)
        assertTrue(afterPanels.drainWatts > afterBrightness.drainWatts)
        assertEquals(afterPanels.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)

        val afterTts = reg.setNeuttsUsage(NeuttsUsage.SPEAKING)
        assertEquals(NeuttsUsage.SPEAKING, reg.powerInputs.value.neuttsUsage)
        assertEquals(afterPanels.drainWatts + NeuttsUsage.SPEAKING.averageWatts, afterTts.drainWatts, 1e-4f)
        assertEquals(afterTts.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)

        val afterDim = reg.setDimmingLevel(5)
        assertEquals(5, reg.dimmer.level)
        assertEquals(5, reg.powerInputs.value.dimmingLevel)
        assertTrue(afterDim.drainWatts < afterTts.drainWatts)
        // Higher electrochromic tint reduces emitted display power -> longer runtime.
        assertTrue(afterDim.hoursRemaining > afterTts.hoursRemaining)
        assertEquals(afterDim.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)
        assertEquals(afterDim.hoursRemaining, reg.estimatedHoursLeft(), 1e-4f)

        // Unsupported / out-of-range inputs are normalized through the registry.
        val coercedRefresh = reg.setRefreshRate(60)
        assertEquals(72, coercedRefresh.effectiveRefreshHz)
        assertEquals(72, reg.powerInputs.value.refreshRateHz)
        reg.setBrightnessPercent(250)
        assertEquals(100, reg.powerInputs.value.brightnessPercent)
        reg.setActivePanels(-3)
        assertEquals(0, reg.powerInputs.value.activePanels)
        assertEquals(0, reg.telemetry.value.activePanels)
        reg.setActivePanels(50)
        assertEquals(12, reg.powerInputs.value.activePanels)
        assertEquals(12, reg.telemetry.value.activePanels)
        reg.setDimmingLevel(-9)
        assertEquals(0, reg.dimmer.level)
        assertEquals(0, reg.powerInputs.value.dimmingLevel)
        reg.setDimmingLevel(99)
        assertEquals(5, reg.dimmer.level)
        assertEquals(5, reg.powerInputs.value.dimmingLevel)
    }

    @Test
    fun registry_applyPowerInputsSyncsDimmerAndEstimate() {
        val reg = registry(initialTelemetry = PuckTelemetrySnapshot(batteryPct = 64))
        val estimate = reg.applyPowerInputs(
            BatteryDrainInputs(
                refreshRateHz = 72,
                brightnessPercent = 40,
                dimmingLevel = 4,
                activePanels = 2,
                neuttsUsage = NeuttsUsage.LISTENING,
            ),
        )
        assertEquals(72, estimate.effectiveRefreshHz)
        assertEquals(4, reg.dimmer.level)
        assertEquals(4, reg.powerInputs.value.dimmingLevel)
        assertEquals(2, reg.telemetry.value.activePanels)
        assertEquals(64, reg.telemetry.value.batteryPct)
        assertEquals(estimate.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)
        assertEquals(estimate.hoursRemaining, reg.estimateBatteryRuntime().hoursRemaining, 1e-4f)

        // Explicit estimate overrides do not mutate stored inputs.
        val custom = reg.estimateBatteryRuntime(
            batteryPct = 100,
            inputs = BatteryDrainInputs(120, 100, 0, 12, NeuttsUsage.CLONING),
        )
        assertEquals(100, custom.batteryPct)
        assertEquals(12 * 0.42f * 1.32f, custom.panelWatts, 1e-3f)
        assertEquals(72, reg.powerInputs.value.refreshRateHz)
        assertEquals(64, reg.telemetry.value.batteryPct)
    }

    @Test
    fun registry_ambientLuxAutoDimmerDrivesDimmerAndBatteryEstimate() {
        val reg = registry()
        assertNull(reg.ambientLux.value)
        assertEquals(2, reg.dimmer.level)
        assertFalse(reg.dimmer.auto)

        // Manual mode: lux updates the recommendation without changing the level.
        assertEquals(2, reg.onAmbientLuxChanged(200f))
        assertEquals(200f, reg.ambientLux.value!!, 0.001f)
        assertEquals(2, reg.dimmer.level)
        assertFalse(reg.dimmer.auto)
        assertEquals(2, reg.dimmer.state.value.recommendedAutoLevel)
        assertEquals(2, reg.powerInputs.value.dimmingLevel)

        assertEquals(2, reg.onAmbientLuxChanged(5_000f))
        assertEquals(4, reg.dimmer.state.value.recommendedAutoLevel)
        assertEquals(2, reg.dimmer.level)
        assertEquals(2, reg.powerInputs.value.dimmingLevel)

        // Enabling auto uses the last known lux (5,000 lx -> level 4).
        val runtimeAtDim2 = reg.estimateBatteryRuntime().hoursRemaining
        assertEquals(4, reg.setAutoDimming(true))
        assertTrue(reg.dimmer.auto)
        assertEquals(4, reg.dimmer.level)
        assertEquals(4, reg.powerInputs.value.dimmingLevel)
        val runtimeAtDim4 = reg.estimateBatteryRuntime().hoursRemaining
        assertTrue(runtimeAtDim4 > runtimeAtDim2)
        assertEquals(runtimeAtDim4, reg.telemetry.value.estimatedHoursLeft, 1e-4f)

        // Auto follows new sensor readings immediately.
        assertEquals(0, reg.onAmbientLuxChanged(10f))
        assertEquals(0, reg.dimmer.level)
        assertEquals(0, reg.powerInputs.value.dimmingLevel)
        assertTrue(reg.estimateBatteryRuntime().hoursRemaining < runtimeAtDim4)

        // Leaving auto freezes the current level; manual changes work again.
        assertEquals(0, reg.setAutoDimming(false))
        assertFalse(reg.dimmer.auto)
        val manual = reg.setDimmingLevel(3)
        assertEquals(3, reg.dimmer.level)
        assertEquals(3, reg.powerInputs.value.dimmingLevel)
        assertEquals(manual.hoursRemaining, reg.telemetry.value.estimatedHoursLeft, 1e-4f)

        // NaN / negative lux sanitizes to 0 lx without corrupting state.
        assertEquals(3, reg.onAmbientLuxChanged(Float.NaN))
        assertEquals(0f, reg.ambientLux.value!!, 0.0001f)
        assertEquals(3, reg.onAmbientLuxChanged(-500f))
        assertEquals(0f, reg.ambientLux.value!!, 0.0001f)
        assertEquals(3, reg.dimmer.level)

        // Mode presets drive the dimmer + battery estimate together.
        assertEquals(5, reg.applyModePreset(AuraMode.IMAX_CINEMA))
        assertEquals(5, reg.dimmer.level)
        assertEquals(5, reg.powerInputs.value.dimmingLevel)
        assertEquals(4, reg.applyModePreset(AuraMode.HYPER_GAMING))
        assertEquals(4, reg.powerInputs.value.dimmingLevel)
        assertFalse(reg.dimmer.auto)
    }

    // ── Widget placement / pinning / state flow ──────────────────────────────

    @Test
    fun registry_seedsAllSixDefaultWidgetsWithErgonomicPlacements() {
        val reg = SpatialWidgetRegistry(initialDevices = emptyList(), clock = { 2_000L })
        val widgets = reg.widgets.value
        assertEquals(6, widgets.size)
        assertEquals(SpatialWidgetKind.entries.toSet(), widgets.map { it.kind }.toSet())
        assertEquals(6, widgets.map { it.id }.toSet().size)
        assertEquals(setOf("widget-world_clock", "widget-puck_telemetry", "widget-ambient_lux_dimmer", "widget-bose_now_playing", "widget-dev_status_ticker", "widget-smart_home_lights"), widgets.map { it.id }.toSet())
        assertTrue(widgets.all { it.addedAtMillis == 2_000L && it.updatedAtMillis == 2_000L })
        assertTrue(widgets.all { it.visible && !it.pinned && it.opacity == 1f && it.scale == 1f })

        val byKind = widgets.associateBy { it.kind }
        assertEquals(
            WidgetPlacement.Hud(corner = HudCorner.TOP_START, marginDp = 10, slot = 0),
            byKind.getValue(SpatialWidgetKind.WORLD_CLOCK).placement,
        )
        assertEquals(
            WidgetPlacement.Hud(corner = HudCorner.TOP_END, marginDp = 10, slot = 0),
            byKind.getValue(SpatialWidgetKind.PUCK_TELEMETRY).placement,
        )
        assertEquals(
            WidgetPlacement.Hud(corner = HudCorner.BOTTOM_START, marginDp = 12, slot = 1),
            byKind.getValue(SpatialWidgetKind.AMBIENT_LUX_DIMMER).placement,
        )
        assertEquals(
            WidgetPlacement.DockAttached(slot = 0, edge = DockEdge.BOTTOM),
            byKind.getValue(SpatialWidgetKind.BOSE_NOW_PLAYING).placement,
        )
        assertEquals(
            WidgetPlacement.Hud(corner = HudCorner.BOTTOM_END, marginDp = 10, slot = 1),
            byKind.getValue(SpatialWidgetKind.DEV_STATUS_TICKER).placement,
        )
        assertEquals(
            WidgetPlacement.WorldPinned(
                anchorId = "room-wall",
                xMeters = 0.55f,
                yMeters = 0.15f,
                zMeters = 1.6f,
                yawDeg = 0f,
                pitchDeg = 0f,
            ),
            byKind.getValue(SpatialWidgetKind.SMART_HOME_LIGHTS).placement,
        )

        assertEquals(4, reg.hudWidgets.size)
        assertEquals(1, reg.worldPinnedWidgets.size)
        assertEquals(1, reg.dockAttachedWidgets.size)
        assertEquals(
            listOf(SpatialWidgetKind.WORLD_CLOCK),
            reg.widgetsAtCorner(HudCorner.TOP_START).map { it.kind },
        )
        assertEquals(
            listOf(SpatialWidgetKind.PUCK_TELEMETRY),
            reg.widgetsAtCorner(HudCorner.TOP_END).map { it.kind },
        )
        assertEquals(
            listOf(SpatialWidgetKind.AMBIENT_LUX_DIMMER),
            reg.widgetsAtCorner(HudCorner.BOTTOM_START).map { it.kind },
        )
        assertEquals(
            listOf(SpatialWidgetKind.DEV_STATUS_TICKER),
            reg.widgetsAtCorner(HudCorner.BOTTOM_END).map { it.kind },
        )
        assertEquals(reg.widgets.value, reg.state.value)
        assertEquals(reg.widgets.value, reg.snapshot())
    }

    @Test
    fun registry_addWidget_assignsUniqueIdsAndUpdatesStateFlow() {
        val reg = registry()
        val first = reg.addWidget(SpatialWidgetKind.WORLD_CLOCK)
        assertEquals("world_clock-1", first.id)
        assertEquals("World Clock", first.title)
        assertEquals(SpatialWidgetKind.WORLD_CLOCK.defaultPlacement, first.placement)
        assertEquals(1_000L, first.addedAtMillis)
        assertEquals(1_000L, first.updatedAtMillis)
        assertFalse(first.pinned)
        assertEquals(listOf(first), reg.widgets.value)

        val second = reg.addWidget(SpatialWidgetKind.WORLD_CLOCK, title = "  Tokyo  ")
        assertEquals("world_clock-2", second.id)
        assertEquals("Tokyo", second.title)
        assertNotEquals(first.id, second.id)
        assertEquals(2, reg.widgets.value.size)

        val custom = reg.addWidget(
            kind = SpatialWidgetKind.BOSE_NOW_PLAYING,
            placement = WidgetPlacement.Hud(HudCorner.TOP_END, 8, 3),
            title = "Bose",
            pinned = true,
            visible = false,
            id = " custom-bose ",
        )
        assertEquals("custom-bose", custom.id)
        assertTrue(custom.pinned)
        assertFalse(custom.visible)
        assertEquals(WidgetPlacement.Hud(HudCorner.TOP_END, 8, 3), custom.placement)
        assertEquals(3, reg.widgets.value.size)

        // Duplicate explicit ids fall back to a generated unique id.
        val duplicate = reg.addWidget(SpatialWidgetKind.PUCK_TELEMETRY, id = "custom-bose")
        assertNotEquals("custom-bose", duplicate.id)
        assertEquals(4, reg.widgets.value.size)
        assertEquals(4, reg.widgets.value.map { it.id }.toSet().size)

        // Blank titles normalize to the kind default; blank explicit ids generate.
        val blank = reg.addWidget(SpatialWidgetKind.DEV_STATUS_TICKER, title = "   ", id = "   ")
        assertEquals("Dev Status Ticker", blank.title)
        assertTrue(blank.id.isNotBlank())
        assertEquals(5, reg.widgets.value.size)

        assertEquals(first, reg.widgetById("world_clock-1"))
        assertEquals(first, reg.widgetById(" world_clock-1 "))
        assertEquals(first, reg.widgetByKind(SpatialWidgetKind.WORLD_CLOCK))
        assertNull(reg.widgetById("missing"))
    }

    @Test
    fun registry_removeWidgetsAndClear() {
        val reg = registry()
        val clock1 = reg.addWidget(SpatialWidgetKind.WORLD_CLOCK)
        val puck = reg.addWidget(SpatialWidgetKind.PUCK_TELEMETRY)
        val clock2 = reg.addWidget(SpatialWidgetKind.WORLD_CLOCK)

        assertNull(reg.removeWidget("missing"))
        assertEquals(3, reg.widgets.value.size)

        assertEquals(clock1, reg.removeWidget(clock1.id))
        assertEquals(listOf(puck, clock2), reg.widgets.value)
        assertNull(reg.removeWidget(clock1.id))

        val removedKind = reg.removeWidgetsByKind(SpatialWidgetKind.WORLD_CLOCK)
        assertEquals(listOf(clock2), removedKind)
        assertEquals(listOf(puck), reg.widgets.value)
        assertTrue(reg.removeWidgetsByKind(SpatialWidgetKind.WORLD_CLOCK).isEmpty())

        val cleared = reg.clearWidgets()
        assertEquals(listOf(puck), cleared)
        assertTrue(reg.widgets.value.isEmpty())
        assertTrue(reg.clearWidgets().isEmpty())
    }

    @Test
    fun registry_pinUnpinAndRepositionWidget() {
        val reg = registry()
        val widget = reg.addWidget(SpatialWidgetKind.BOSE_NOW_PLAYING)

        val moved = reg.repositionWidget(
            widget.id,
            WidgetPlacement.Hud(corner = HudCorner.BOTTOM_END, marginDp = 14, slot = 2),
        )!!
        assertEquals(WidgetPlacement.Hud(HudCorner.BOTTOM_END, 14, 2), moved.placement)
        assertFalse(moved.pinned)
        assertTrue(moved.isHud)
        assertFalse(moved.isDockAttached)

        val pinned = reg.pinWidget(widget.id)!!
        assertTrue(pinned.pinned)
        assertEquals(moved.placement, pinned.placement)

        val worldPin = reg.pinWidget(
            widget.id,
            placement = WidgetPlacement.WorldPinned(
                anchorId = "desk",
                xMeters = 0.2f,
                yMeters = 0.1f,
                zMeters = 1.2f,
                yawDeg = -10f,
                pitchDeg = 5f,
            ),
        )!!
        assertTrue(worldPin.pinned)
        assertTrue(worldPin.isWorldPinned)
        val worldPlacement = worldPin.placement as WidgetPlacement.WorldPinned
        assertEquals("desk", worldPlacement.anchorId)
        assertEquals(0.2f, worldPlacement.xMeters, 1e-5f)
        assertEquals(1.2f, worldPlacement.zMeters, 1e-5f)
        assertEquals(-10f, worldPlacement.yawDeg, 1e-5f)

        val unpinned = reg.unpinWidget(widget.id)!!
        assertFalse(unpinned.pinned)
        assertTrue(unpinned.placement.isWorldPinned)

        assertNull(reg.pinWidget("missing"))
        assertNull(reg.unpinWidget("missing"))
        assertNull(reg.repositionWidget("missing", WidgetPlacement.Hud()))

        // Repositioning helper clamps margins/slots.
        val hud = reg.moveWidgetToHud(widget.id, HudCorner.TOP_END, marginDp = 999, slot = -5)!!
        assertEquals(WidgetPlacement.Hud(HudCorner.TOP_END, 64, 0), hud.placement)
        val dock = reg.attachWidgetToDock(widget.id, slot = -3, edge = DockEdge.LEFT)!!
        assertEquals(WidgetPlacement.DockAttached(0, DockEdge.LEFT), dock.placement)
    }

    @Test
    fun registry_pinWidgetToWorldClampsOutOfRangeCoordinates() {
        val reg = registry()
        val widget = reg.addWidget(SpatialWidgetKind.DEV_STATUS_TICKER)

        val pinned = reg.pinWidgetToWorld(
            id = widget.id,
            xMeters = 99f,
            yMeters = -99f,
            zMeters = 0f,
            anchorId = "   ",
            yawDeg = 999f,
            pitchDeg = -999f,
        )!!
        assertTrue(pinned.pinned)
        val placement = pinned.placement as WidgetPlacement.WorldPinned
        assertEquals("world-pin", placement.anchorId)
        assertEquals(4f, placement.xMeters, 1e-5f)
        assertEquals(-2f, placement.yMeters, 1e-5f)
        assertEquals(0.5f, placement.zMeters, 1e-5f)
        assertEquals(180f, placement.yawDeg, 1e-5f)
        assertEquals(-90f, placement.pitchDeg, 1e-5f)

        val far = reg.pinWidgetToWorld(
            id = widget.id,
            xMeters = -99f,
            yMeters = 99f,
            zMeters = 99f,
            anchorId = "far-wall",
            yawDeg = -999f,
            pitchDeg = 999f,
        )!!.placement as WidgetPlacement.WorldPinned
        assertEquals("far-wall", far.anchorId)
        assertEquals(-4f, far.xMeters, 1e-5f)
        assertEquals(2f, far.yMeters, 1e-5f)
        assertEquals(5f, far.zMeters, 1e-5f)
        assertEquals(-180f, far.yawDeg, 1e-5f)
        assertEquals(90f, far.pitchDeg, 1e-5f)

        val nonFinite = reg.pinWidgetToWorld(
            id = widget.id,
            xMeters = Float.NaN,
            yMeters = Float.POSITIVE_INFINITY,
            zMeters = Float.NaN,
            yawDeg = Float.NaN,
            pitchDeg = Float.NEGATIVE_INFINITY,
        )!!.placement as WidgetPlacement.WorldPinned
        assertEquals(0f, nonFinite.xMeters, 1e-5f)
        assertEquals(0f, nonFinite.yMeters, 1e-5f)
        assertEquals(1.8f, nonFinite.zMeters, 1e-5f)
        assertEquals(0f, nonFinite.yawDeg, 1e-5f)
        assertEquals(0f, nonFinite.pitchDeg, 1e-5f)
    }

    @Test
    fun registry_recenterMovesOnlyUnpinnedUnlessIncluded() {
        var now = 1_000L
        val reg = registry(clock = { now })
        val clockWidget = reg.addWidget(SpatialWidgetKind.WORLD_CLOCK)
        reg.repositionWidget(clockWidget.id, WidgetPlacement.Hud(HudCorner.BOTTOM_END, 5, 2))
        val puckWidget = reg.addWidget(SpatialWidgetKind.PUCK_TELEMETRY)
        reg.repositionWidget(
            puckWidget.id,
            WidgetPlacement.WorldPinned(anchorId = "wall", xMeters = 1f, yMeters = 0f, zMeters = 1f),
        )
        reg.pinWidget(puckWidget.id)
        val boseWidget = reg.addWidget(SpatialWidgetKind.BOSE_NOW_PLAYING)
        reg.repositionWidget(boseWidget.id, WidgetPlacement.Hud(HudCorner.TOP_START, 4, 0))

        now = 2_000L
        // Clock + Bose are unpinned and reset; pinned Puck stays world-locked.
        assertEquals(2, reg.recenterWidgets())
        assertEquals(SpatialWidgetKind.WORLD_CLOCK.defaultPlacement, reg.widgetById(clockWidget.id)!!.placement)
        assertEquals(SpatialWidgetKind.BOSE_NOW_PLAYING.defaultPlacement, reg.widgetById(boseWidget.id)!!.placement)
        assertEquals(2_000L, reg.widgetById(clockWidget.id)!!.updatedAtMillis)
        assertEquals(2_000L, reg.widgetById(boseWidget.id)!!.updatedAtMillis)
        val pinnedPuck = reg.widgetById(puckWidget.id)!!
        assertTrue(pinnedPuck.pinned)
        assertTrue(pinnedPuck.placement.isWorldPinned)
        assertEquals("wall", (pinnedPuck.placement as WidgetPlacement.WorldPinned).anchorId)
        assertEquals(1_000L, pinnedPuck.updatedAtMillis)

        // Nothing left to move while pinned.
        assertEquals(0, reg.recenterWidgets())

        // includePinned also resets pinned widgets but keeps their pin flag.
        now = 3_000L
        assertEquals(1, reg.recenterWidgets(includePinned = true))
        val resetPuck = reg.widgetById(puckWidget.id)!!
        assertEquals(SpatialWidgetKind.PUCK_TELEMETRY.defaultPlacement, resetPuck.placement)
        assertTrue(resetPuck.pinned)
        assertEquals(3_000L, resetPuck.updatedAtMillis)
        assertEquals(0, reg.recenterWidgets(includePinned = true))

        val empty = registry()
        assertEquals(0, empty.recenterWidgets())
    }

    @Test
    fun registry_widgetVisibilityOpacityAndScaleAreNormalized() {
        val reg = registry()
        val widget = reg.addWidget(SpatialWidgetKind.DEV_STATUS_TICKER)

        assertFalse(reg.setWidgetVisible(widget.id, false)!!.visible)
        assertTrue(reg.setWidgetVisible(widget.id, true)!!.visible)

        assertEquals(SpatialWidgetState.MIN_OPACITY, reg.setWidgetOpacity(widget.id, -2f)!!.opacity, 1e-5f)
        assertEquals(SpatialWidgetState.MIN_OPACITY, reg.setWidgetOpacity(widget.id, 0f)!!.opacity, 1e-5f)
        assertEquals(0.45f, reg.setWidgetOpacity(widget.id, 0.45f)!!.opacity, 1e-5f)
        assertEquals(1f, reg.setWidgetOpacity(widget.id, 5f)!!.opacity, 1e-5f)
        assertEquals(1f, reg.setWidgetOpacity(widget.id, Float.NaN)!!.opacity, 1e-5f)

        assertEquals(SpatialWidgetState.MIN_SCALE, reg.setWidgetScale(widget.id, 0.01f)!!.scale, 1e-5f)
        assertEquals(1.4f, reg.setWidgetScale(widget.id, 1.4f)!!.scale, 1e-5f)
        assertEquals(SpatialWidgetState.MAX_SCALE, reg.setWidgetScale(widget.id, 99f)!!.scale, 1e-5f)
        assertEquals(1f, reg.setWidgetScale(widget.id, Float.NaN)!!.scale, 1e-5f)

        assertNull(reg.setWidgetVisible("missing", false))
        assertNull(reg.setWidgetOpacity("missing", 0.5f))
        assertNull(reg.setWidgetScale("missing", 1f))
    }

    @Test
    fun widgetPlacement_modelsAndDefaultsAreConsistent() {
        val world = WidgetPlacement.WorldPinned(
            anchorId = "desk",
            xMeters = 1.2f,
            yMeters = -0.3f,
            zMeters = 2.4f,
            yawDeg = -15f,
            pitchDeg = 8f,
        )
        val pose = world.toSpatialPose(widthMeters = 0.3f, aspectRatio = 3.5f, curveDeg = 12f)!!
        assertEquals(1.2f, pose.x, 1e-5f)
        assertEquals(-0.3f, pose.y, 1e-5f)
        assertEquals(2.4f, pose.z, 1e-5f)
        assertEquals(-15f, pose.yawDeg, 1e-5f)
        assertEquals(8f, pose.pitchDeg, 1e-5f)
        assertEquals(0.3f, pose.widthMeters, 1e-5f)
        assertEquals(3.5f, pose.aspectRatio, 1e-5f)
        assertEquals(12f, pose.curveDeg, 1e-5f)
        assertNull(WidgetPlacement.Hud().toSpatialPose())
        assertNull(WidgetPlacement.DockAttached().toSpatialPose())

        assertTrue(WidgetPlacement.Hud().isHud)
        assertFalse(WidgetPlacement.Hud().isWorldPinned)
        assertTrue(world.isWorldPinned)
        assertTrue(WidgetPlacement.DockAttached().isDockAttached)
        assertTrue(WidgetPlacement.Hud().label.contains("HUD"))
        assertTrue(world.label.contains("desk"))
        assertTrue(WidgetPlacement.DockAttached().label.contains("DOCK"))

        for (kind in SpatialWidgetKind.entries) {
            assertEquals(kind, SpatialWidgetKind.fromWire(kind.wire))
            assertEquals(kind, SpatialWidgetKind.fromWire(kind.name))
            assertEquals(kind, SpatialWidgetKind.fromWire(kind.wire.replace('_', '-')))
            assertEquals(kind.defaultTitle, kind.label)
            assertNotNull(kind.defaultPlacement)
        }
        assertNull(SpatialWidgetKind.fromWire("nope"))
        assertNull(SpatialWidgetKind.fromWire(null))
        assertEquals(6, SpatialWidgetKind.entries.size)

        assertEquals(HudCorner.TOP_END, HudCorner.fromWire("top-end"))
        assertEquals(HudCorner.BOTTOM_START, HudCorner.fromWire("BOTTOM_START"))
        assertNull(HudCorner.fromWire("middle"))

        val nowPlaying = NowPlayingSnapshot(positionSec = 50.0, durationSec = 200.0)
        assertEquals(0.25f, nowPlaying.progress, 1e-5f)
        assertEquals(0f, NowPlayingSnapshot(positionSec = 50.0, durationSec = 0.0).progress, 1e-5f)
        assertEquals(1f, NowPlayingSnapshot(positionSec = 999.0, durationSec = 100.0).progress, 1e-5f)
        assertEquals(0f, NowPlayingSnapshot(positionSec = Double.NaN, durationSec = 100.0).progress, 1e-5f)
    }

    // ── Home Assistant REST + toggle state ───────────────────────────────────

    private fun sampleHomeDevices(): List<SmartHomeDevice> = listOf(
        SmartHomeDevice.light(
            entityId = "light.living_room",
            name = "Living Room",
            room = "Lounge",
            isOn = true,
            brightnessPct = 65,
            color = SmartHomeColor.WARM_WHITE,
        ),
        SmartHomeDevice.light(
            entityId = "light.desk_lamp",
            name = "Desk Lamp",
            room = "Studio",
            isOn = false,
            brightnessPct = 80,
            color = SmartHomeColor.COOL_WHITE,
        ),
        SmartHomeDevice.light(
            entityId = "light.cinema_strip",
            name = "Cinema Strip",
            room = "Theater",
            isOn = true,
            brightnessPct = 40,
            color = SmartHomeColor.CRIMSON_GLOW,
        ),
        SmartHomeDevice.scene(entityId = "scene.movie_night", name = "Movie Night", room = "Theater"),
        SmartHomeDevice.scene(entityId = "scene.focus_mode", name = "Focus Mode", room = "Studio"),
    )

    @Test
    fun registry_toggleLight_flipsStateAndBuildsServiceRequests() {
        val reg = registry(initialDevices = sampleHomeDevices())
        assertTrue(reg.smartHomeDeviceById("light.living_room")!!.isOn)

        // Turning off emits light.turn_off with entity_id only and no auth header.
        val offReq = reg.toggleSmartHomeDevice("light.living_room")!!
        assertEquals("POST", offReq.method)
        assertEquals("/api/services/light/turn_off", offReq.path)
        assertEquals("application/json", offReq.headers["Content-Type"])
        assertFalse(offReq.headers.containsKey("Authorization"))
        val offJson = jsonObjectOf(offReq.body)
        assertEquals("light.living_room", offJson["entity_id"]!!.jsonPrimitive.content)
        assertNull(offJson["brightness"])
        assertNull(offJson["rgb_color"])
        val offState = reg.smartHomeDeviceById("light.living_room")!!
        assertFalse(offState.isOn)
        assertEquals(65, offState.brightnessPct) // preserves brightness for next power-on
        assertFalse(reg.smartHomeDeviceById("light.desk_lamp")!!.isOn)

        // Turning back on emits light.turn_on with brightness 0..255 + RGB + Bearer token.
        val onReq = reg.toggleSmartHomeDevice("light.living_room", accessToken = "ha-secret")!!
        assertEquals("POST", onReq.method)
        assertEquals("/api/services/light/turn_on", onReq.path)
        assertEquals("Bearer ha-secret", onReq.headers["Authorization"])
        assertEquals("application/json", onReq.headers["Accept"])
        val onJson = jsonObjectOf(onReq.body)
        assertEquals("light.living_room", onJson["entity_id"]!!.jsonPrimitive.content)
        assertEquals(166, onJson["brightness"]!!.jsonPrimitive.int)
        assertEquals(
            listOf(255, 214, 170),
            onJson["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int },
        )
        val onState = reg.smartHomeDeviceById("light.living_room")!!
        assertTrue(onState.isOn)
        assertEquals(65, onState.brightnessPct)

        // Unknown entities are ignored safely.
        assertNull(reg.toggleSmartHomeDevice("light.missing"))
        assertEquals(5, reg.smartHomeDevices.value.size)

        // Explicit set on/off is deterministic and turns a 0%-brightness light back on at 100%.
        reg.upsertSmartHomeDevice(
            SmartHomeDevice.light("light.dark", name = "Dark", isOn = false, brightnessPct = 0),
        )
        val onDark = reg.setSmartHomeDeviceOn("light.dark", true)!!
        assertEquals("/api/services/light/turn_on", onDark.path)
        assertEquals(100, reg.smartHomeDeviceById("light.dark")!!.brightnessPct)
        assertEquals(255, jsonObjectOf(onDark.body)["brightness"]!!.jsonPrimitive.int)
        assertNull(reg.setSmartHomeDeviceOn("light.missing", true))
    }

    @Test
    fun registry_setSmartHomeBrightnessAndColorUpdateStateAndPayload() {
        val reg = registry(initialDevices = sampleHomeDevices())

        val fifty = reg.setSmartHomeBrightness("light.desk_lamp", 50, accessToken = "tok")!!
        assertEquals("POST", fifty.method)
        assertEquals("/api/services/light/turn_on", fifty.path)
        assertEquals("Bearer tok", fifty.headers["Authorization"])
        val fiftyJson = jsonObjectOf(fifty.body)
        assertEquals("light.desk_lamp", fiftyJson["entity_id"]!!.jsonPrimitive.content)
        assertEquals(128, fiftyJson["brightness"]!!.jsonPrimitive.int)
        assertEquals(
            listOf(214, 232, 255),
            fiftyJson["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int },
        )
        val lamp = reg.smartHomeDeviceById("light.desk_lamp")!!
        assertTrue(lamp.isOn)
        assertEquals(50, lamp.brightnessPct)
        assertEquals(128, lamp.brightness255)

        // Zero brightness switches the light off and emits turn_off.
        val zero = reg.setSmartHomeBrightness("light.desk_lamp", 0)!!
        assertEquals("/api/services/light/turn_off", zero.path)
        assertNull(jsonObjectOf(zero.body)["brightness"])
        assertFalse(reg.smartHomeDeviceById("light.desk_lamp")!!.isOn)
        assertEquals(0, reg.smartHomeDeviceById("light.desk_lamp")!!.brightnessPct)

        // Clamping high / low brightness.
        val max = reg.setSmartHomeBrightness("light.desk_lamp", 150)!!
        assertEquals(100, reg.smartHomeDeviceById("light.desk_lamp")!!.brightnessPct)
        assertEquals(255, jsonObjectOf(max.body)["brightness"]!!.jsonPrimitive.int)
        val low = reg.setSmartHomeBrightness("light.desk_lamp", -10)!!
        assertEquals("/api/services/light/turn_off", low.path)
        assertEquals(0, reg.smartHomeDeviceById("light.desk_lamp")!!.brightnessPct)

        // Unknown / non-dimmable entities return null.
        assertNull(reg.setSmartHomeBrightness("light.missing", 50))
        assertNull(reg.setSmartHomeBrightness("scene.movie_night", 50))

        // Color update on an on-light emits turn_on with clamped RGB.
        val colored = reg.setSmartHomeColor(
            entityId = "light.cinema_strip",
            color = SmartHomeColor(red = 300, green = -5, blue = 120),
            accessToken = "tok",
        )!!
        assertEquals("/api/services/light/turn_on", colored.path)
        val coloredJson = jsonObjectOf(colored.body)
        assertEquals(
            listOf(255, 0, 120),
            coloredJson["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int },
        )
        assertEquals(102, coloredJson["brightness"]!!.jsonPrimitive.int)
        val strip = reg.smartHomeDeviceById("light.cinema_strip")!!
        assertEquals(SmartHomeColor(255, 0, 120), strip.color)
        assertEquals("#FF0078", strip.colorHex)

        // Color update on an off-light is stored locally but emits no request.
        reg.setSmartHomeDeviceOn("light.cinema_strip", false)
        assertNull(reg.setSmartHomeColor("light.cinema_strip", SmartHomeColor(10, 20, 30)))
        val storedColor = reg.smartHomeDeviceById("light.cinema_strip")!!
        assertEquals(SmartHomeColor(10, 20, 30), storedColor.color)
        assertFalse(storedColor.isOn)

        // Non-color entities reject color changes.
        assertNull(reg.setSmartHomeColor("scene.movie_night", SmartHomeColor(1, 2, 3)))
        assertNull(reg.setSmartHomeColor("light.missing", SmartHomeColor(1, 2, 3)))

        // Switch entities do not accept brightness/color requests.
        reg.upsertSmartHomeDevice(
            SmartHomeDevice(entityId = "switch.fan", name = "Fan", domain = SmartHomeDomain.SWITCH, isOn = false),
        )
        assertFalse(reg.smartHomeDeviceById("switch.fan")!!.supportsBrightness)
        assertFalse(reg.smartHomeDeviceById("switch.fan")!!.supportsColor)
        assertNull(reg.setSmartHomeBrightness("switch.fan", 50))
        assertNull(reg.setSmartHomeColor("switch.fan", SmartHomeColor(1, 2, 3)))
        val fanOn = reg.setSmartHomeDeviceOn("switch.fan", true, accessToken = "tok")!!
        assertEquals("/api/services/switch/turn_on", fanOn.path)
        val fanJson = jsonObjectOf(fanOn.body)
        assertEquals("switch.fan", fanJson["entity_id"]!!.jsonPrimitive.content)
        assertNull(fanJson["brightness"])
        assertNull(fanJson["rgb_color"])
        val fanOff = reg.setSmartHomeDeviceOn("switch.fan", false)!!
        assertEquals("/api/services/switch/turn_off", fanOff.path)
    }

    @Test
    fun registry_scenesActivateExclusivelyAndBuildScenePayloads() {
        val reg = registry(initialDevices = sampleHomeDevices())
        assertFalse(reg.smartHomeDeviceById("scene.movie_night")!!.isOn)

        // Toggling a scene always triggers scene.turn_on.
        val movieReq = reg.toggleSmartHomeDevice("scene.movie_night", accessToken = "tok")!!
        assertEquals("POST", movieReq.method)
        assertEquals("/api/services/scene/turn_on", movieReq.path)
        assertEquals("Bearer tok", movieReq.headers["Authorization"])
        val movieJson = jsonObjectOf(movieReq.body)
        assertEquals("scene.movie_night", movieJson["entity_id"]!!.jsonPrimitive.content)
        assertNull(movieJson["brightness"])
        assertNull(movieJson["rgb_color"])
        assertTrue(reg.smartHomeDeviceById("scene.movie_night")!!.isOn)
        assertFalse(reg.smartHomeDeviceById("scene.focus_mode")!!.isOn)

        // Activating another scene deactivates sibling scenes locally and supports transition.
        val focusReq = reg.activateSmartHomeScene(
            entityId = "scene.focus_mode",
            accessToken = "tok",
            transitionSec = 2.5f,
        )!!
        assertEquals("/api/services/scene/turn_on", focusReq.path)
        val focusJson = jsonObjectOf(focusReq.body)
        assertEquals("scene.focus_mode", focusJson["entity_id"]!!.jsonPrimitive.content)
        assertEquals(2.5, focusJson["transition"]!!.jsonPrimitive.double, 1e-4)
        assertFalse(reg.smartHomeDeviceById("scene.movie_night")!!.isOn)
        assertTrue(reg.smartHomeDeviceById("scene.focus_mode")!!.isOn)

        // Toggling the already-on scene re-triggers it without double state.
        val retrigger = reg.toggleSmartHomeDevice("scene.movie_night")!!
        assertEquals("/api/services/scene/turn_on", retrigger.path)
        assertTrue(reg.smartHomeDeviceById("scene.movie_night")!!.isOn)
        assertFalse(reg.smartHomeDeviceById("scene.focus_mode")!!.isOn)

        // Scenes cannot be turned off via service call; local off is allowed.
        assertNull(reg.setSmartHomeDeviceOn("scene.movie_night", false))
        assertFalse(reg.smartHomeDeviceById("scene.movie_night")!!.isOn)
        // Activating a non-scene returns null and leaves lights untouched.
        assertNull(reg.activateSmartHomeScene("light.living_room"))
        assertNull(reg.activateSmartHomeScene("scene.missing"))
        assertTrue(reg.smartHomeDeviceById("light.living_room")!!.isOn)

        // Request builder mirrors the same routing without mutating state.
        val light = reg.smartHomeDeviceById("light.living_room")!!
        val scene = reg.smartHomeDeviceById("scene.movie_night")!!
        assertEquals("/api/services/scene/turn_on", reg.buildSmartHomeRequest(scene, turnOn = true).path)
        assertEquals("/api/services/light/turn_on", reg.buildSmartHomeRequest(light, turnOn = true).path)
        assertEquals("/api/services/light/turn_off", reg.buildSmartHomeRequest(light, turnOn = false).path)
    }

    @Test
    fun homeAssistantPayloadBuilder_headersPathsAndJsonShape() {
        val noAuth = HomeAssistantRestPayloads.headers(null)
        assertEquals("application/json", noAuth["Content-Type"])
        assertEquals("application/json", noAuth["Accept"])
        assertFalse(noAuth.containsKey("Authorization"))
        assertFalse(HomeAssistantRestPayloads.headers("   ").containsKey("Authorization"))
        assertEquals("Bearer tok", HomeAssistantRestPayloads.headers("  tok ").getValue("Authorization"))

        assertEquals("/api/services/light/turn_on", HomeAssistantRestPayloads.servicePath(" Light ", " TURN_ON "))
        assertEquals("/api/states/light.kitchen", HomeAssistantRestPayloads.statePath(" light.kitchen "))

        val light = SmartHomeDevice.light("light.kitchen", name = "Kitchen", brightnessPct = 50)
        val payload = HomeAssistantRestPayloads.turnOnPayload(
            device = light,
            brightnessPct = 50,
            color = SmartHomeColor(1, 2, 3),
            transitionSec = 0f, // non-positive transition is omitted
        )
        val parsed = jsonObjectOf(payload)
        assertEquals("light.kitchen", parsed["entity_id"]!!.jsonPrimitive.content)
        assertEquals(128, parsed["brightness"]!!.jsonPrimitive.int)
        assertEquals(listOf(1, 2, 3), parsed["rgb_color"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertNull(parsed["transition"])

        val transitionPayload = jsonObjectOf(
            HomeAssistantRestPayloads.turnOnPayload(light, transitionSec = 1.25f),
        )
        assertEquals(1.25, transitionPayload["transition"]!!.jsonPrimitive.double, 1e-5)

        val switch = SmartHomeDevice(
            entityId = "switch.fan",
            name = "Fan",
            domain = SmartHomeDomain.SWITCH,
            isOn = true,
            brightnessPct = 70,
            supportsColor = true,
        )
        val switchReq = HomeAssistantRestPayloads.turnOnRequest(
            device = switch,
            accessToken = "tok",
            transitionSec = 1.5f,
        )
        assertEquals("POST", switchReq.method)
        assertEquals("/api/services/switch/turn_on", switchReq.path)
        assertEquals("Bearer tok", switchReq.headers["Authorization"])
        val switchJson = jsonObjectOf(switchReq.body)
        assertEquals("switch.fan", switchJson["entity_id"]!!.jsonPrimitive.content)
        assertEquals(1.5, switchJson["transition"]!!.jsonPrimitive.double, 1e-5)
        assertNull(switchJson["brightness"])
        assertNull(switchJson["rgb_color"])

        // turnOffRequest infers domain from entity_id when not supplied.
        assertEquals("/api/services/light/turn_off", HomeAssistantRestPayloads.turnOffRequest("light.kitchen").path)
        assertEquals("/api/services/switch/turn_off", HomeAssistantRestPayloads.turnOffRequest("switch.fan").path)
        assertEquals("/api/services/light/turn_off", HomeAssistantRestPayloads.turnOffRequest("light.kitchen", domain = " LIGHT ").path)

        val sceneReq = HomeAssistantRestPayloads.sceneTurnOnRequest("scene.movie_night", "tok", 2.5f)
        assertEquals("/api/services/scene/turn_on", sceneReq.path)
        assertEquals("Bearer tok", sceneReq.headers["Authorization"])
        val sceneJson = jsonObjectOf(sceneReq.body)
        assertEquals("scene.movie_night", sceneJson["entity_id"]!!.jsonPrimitive.content)
        assertEquals(2.5, sceneJson["transition"]!!.jsonPrimitive.double, 1e-5)

        assertEquals(
            """{"entity_id":"light.kitchen"}""",
            HomeAssistantRestPayloads.turnOffPayload(" light.kitchen "),
        )
    }

    @Test
    fun smartHomeDevice_sanitizesBoundsAndMetadata() {
        // Brightness 0..255 conversion.
        assertEquals(0, SmartHomeDevice.brightnessPctTo255(0))
        assertEquals(0, SmartHomeDevice.brightnessPctTo255(-10))
        assertEquals(3, SmartHomeDevice.brightnessPctTo255(1))
        assertEquals(128, SmartHomeDevice.brightnessPctTo255(50))
        assertEquals(166, SmartHomeDevice.brightnessPctTo255(65))
        assertEquals(204, SmartHomeDevice.brightnessPctTo255(80))
        assertEquals(255, SmartHomeDevice.brightnessPctTo255(100))
        assertEquals(255, SmartHomeDevice.brightnessPctTo255(300))

        val raw = SmartHomeDevice(
            entityId = "  light.kitchen  ",
            name = "   ",
            room = "  Kitchen ",
            isOn = true,
            brightnessPct = 250,
            color = SmartHomeColor(red = -10, green = 300, blue = 128),
        ).sanitized()
        assertEquals("light.kitchen", raw.entityId)
        assertEquals("kitchen", raw.name)
        assertEquals("Kitchen", raw.room)
        assertEquals(100, raw.brightnessPct)
        assertEquals(255, raw.brightness255)
        assertEquals(SmartHomeColor(0, 255, 128), raw.color)
        assertTrue(raw.supportsColor)
        assertTrue(raw.supportsBrightness)
        assertFalse(raw.isScene)
        assertEquals("kitchen · Kitchen", raw.displayName)

        val low = SmartHomeDevice(entityId = "lamp", brightnessPct = -10, name = "Lamp").sanitized()
        assertEquals("lamp", low.entityId)
        assertEquals("Lamp", low.name)
        assertEquals(0, low.brightnessPct)
        assertEquals(0, low.brightness255)
        assertEquals(SmartHomeDomain.LIGHT, low.domain)
        assertEquals("Lamp", low.displayName)

        val derivedName = SmartHomeDevice(entityId = "desk_light", name = "  ").sanitized()
        assertEquals("desk light", derivedName.name)

        // Domain helpers.
        assertEquals(SmartHomeDomain.LIGHT, SmartHomeDomain.fromEntityId("light.kitchen"))
        assertEquals(SmartHomeDomain.SCENE, SmartHomeDomain.fromEntityId("scene.movie_night"))
        assertEquals(SmartHomeDomain.SWITCH, SmartHomeDomain.fromEntityId("switch.fan"))
        assertEquals(SmartHomeDomain.LIGHT, SmartHomeDomain.fromEntityId("sensor.temperature"))
        assertEquals(SmartHomeDomain.SCENE, SmartHomeDomain.fromWire("SCENE"))
        assertNull(SmartHomeDomain.fromWire(null))
        assertNull(SmartHomeDomain.fromWire("automation"))
        assertTrue(SmartHomeDomain.LIGHT.supportsBrightness)
        assertTrue(SmartHomeDomain.LIGHT.supportsColor)
        assertFalse(SmartHomeDomain.SCENE.supportsBrightness)
        assertFalse(SmartHomeDomain.SCENE.supportsColor)
        assertFalse(SmartHomeDomain.SWITCH.supportsBrightness)
        assertFalse(SmartHomeDomain.SWITCH.supportsColor)

        // Color conversion + clamping.
        val crimson = SmartHomeColor(red = 255, green = 59, blue = 92)
        assertEquals("#FF3B5C", crimson.hex)
        assertEquals(listOf(255, 59, 92), crimson.toRgb255())
        assertEquals(crimson, SmartHomeColor.fromHex("#FF3B5C"))
        assertEquals(crimson, SmartHomeColor.fromHex("ff3b5c"))
        assertEquals(SmartHomeColor(56, 189, 248), SmartHomeColor.fromHex("#38bdf8"))
        assertNull(SmartHomeColor.fromHex("#FFF"))
        assertNull(SmartHomeColor.fromHex("zzzzzz"))
        assertNull(SmartHomeColor.fromHex(""))
        assertEquals(SmartHomeColor(0, 255, 255), SmartHomeColor(-5, 300, 255).sanitized())
        assertEquals("#00FFFF", SmartHomeColor(-5, 300, 255).hex)

        // Light / scene factories + seeded palette.
        val light = SmartHomeDevice.light(
            entityId = "light.library",
            isOn = true,
            brightnessPct = 120,
            color = SmartHomeColor.COOL_WHITE,
        )
        assertEquals("library", light.name)
        assertEquals(SmartHomeDomain.LIGHT, light.domain)
        assertEquals(100, light.brightnessPct)
        assertTrue(light.supportsColor)

        val scene = SmartHomeDevice.scene("scene.reading", "Reading", "Library")
        assertEquals("Reading", scene.name)
        assertEquals(SmartHomeDomain.SCENE, scene.domain)
        assertTrue(scene.isScene)
        assertFalse(scene.supportsBrightness)
        assertFalse(scene.supportsColor)
        assertFalse(scene.supportsColor)

        assertEquals(5, SmartHomeDevice.DEFAULT_ROOM_LIGHTS.size)
        assertEquals(5, SmartHomeDevice.DEFAULT_ROOM_LIGHTS.map { it.entityId }.toSet().size)
        assertEquals(3, SmartHomeDevice.DEFAULT_ROOM_LIGHTS.count { it.domain == SmartHomeDomain.LIGHT })
        assertEquals(2, SmartHomeDevice.DEFAULT_ROOM_LIGHTS.count { it.domain == SmartHomeDomain.SCENE })
        assertTrue(SmartHomeDevice.DEFAULT_ROOM_LIGHTS.filter { it.domain == SmartHomeDomain.LIGHT }.all { it.supportsColor })
    }

    @Test
    fun registry_setAndUpsertSmartHomeDevicesNormalizesInput() {
        val reg = registry(initialDevices = emptyList())
        val loaded = reg.setSmartHomeDevices(
            listOf(
                SmartHomeDevice(entityId = " light.a ", name = "A", brightnessPct = 150),
                SmartHomeDevice(entityId = "   ", name = "Blank"),
                SmartHomeDevice.scene("scene.x", "Scene X"),
            ),
        )
        assertEquals(2, loaded.size)
        assertEquals(listOf("light.a", "scene.x"), loaded.map { it.entityId })
        assertEquals(100, loaded.first().brightnessPct)
        assertEquals(loaded, reg.smartHomeDevices.value)

        val upserted = reg.upsertSmartHomeDevice(
            SmartHomeDevice.light("light.a", name = "Kitchen", isOn = true, brightnessPct = 30),
        )
        assertTrue(upserted.isOn)
        assertEquals(2, reg.smartHomeDevices.value.size)
        assertTrue(reg.smartHomeDeviceById(" light.a ")!!.isOn)
        assertEquals("Kitchen", reg.smartHomeDeviceById("light.a")!!.name)

        reg.upsertSmartHomeDevice(SmartHomeDevice.scene("scene.y", "Scene Y"))
        assertEquals(3, reg.smartHomeDevices.value.size)

        val blank = reg.upsertSmartHomeDevice(SmartHomeDevice(entityId = "   "))
        assertEquals("", blank.entityId)
        assertEquals(3, reg.smartHomeDevices.value.size)
        assertNull(reg.smartHomeDeviceById("missing"))
    }

    // ── Puck telemetry bounds ────────────────────────────────────────────────

    @Test
    fun puckTelemetry_sanitizedClampsAllSensorBounds() {
        val high = PuckTelemetrySnapshot(
            batteryPct = 150,
            wattsCharging = 99f,
            thermalState = PuckThermalState.CRITICAL,
            ramUsedGb = 32f,
            activePanels = 99,
            x1sTempC = 500f,
            estimatedHoursLeft = 999f,
        ).sanitized()
        assertEquals(100, high.batteryPct)
        assertEquals(57f, high.wattsCharging, 1e-5f)
        assertEquals(57, high.wattsCharging.toInt())
        assertEquals(PuckThermalState.CRITICAL, high.thermalState)
        assertEquals(16f, high.ramUsedGb, 1e-5f)
        assertEquals(12, high.activePanels)
        assertEquals(110f, high.x1sTempC, 1e-5f)
        assertEquals(24f, high.estimatedHoursLeft, 1e-5f)

        val low = PuckTelemetrySnapshot(
            batteryPct = -20,
            wattsCharging = -5f,
            thermalState = PuckThermalState.HOT,
            ramUsedGb = -1f,
            activePanels = -3,
            x1sTempC = -500f,
            estimatedHoursLeft = -10f,
        ).sanitized()
        assertEquals(0, low.batteryPct)
        assertEquals(0f, low.wattsCharging, 1e-5f)
        assertEquals(PuckThermalState.HOT, low.thermalState)
        assertEquals(0f, low.ramUsedGb, 1e-5f)
        assertEquals(0, low.activePanels)
        assertEquals(-20f, low.x1sTempC, 1e-5f)
        assertEquals(0f, low.estimatedHoursLeft, 1e-5f)

        val nonFinite = PuckTelemetrySnapshot(
            batteryPct = 50,
            wattsCharging = Float.NaN,
            ramUsedGb = Float.POSITIVE_INFINITY,
            x1sTempC = Float.NaN,
            estimatedHoursLeft = Float.NEGATIVE_INFINITY,
        ).sanitized()
        assertEquals(50, nonFinite.batteryPct)
        assertEquals(0f, nonFinite.wattsCharging, 1e-5f)
        assertEquals(0f, nonFinite.ramUsedGb, 1e-5f)
        assertEquals(PuckTelemetrySnapshot.DEFAULT_X1S_TEMP_C, nonFinite.x1sTempC, 1e-5f)
        assertEquals(0f, nonFinite.estimatedHoursLeft, 1e-5f)

        val valid = PuckTelemetrySnapshot(
            batteryPct = 64,
            wattsCharging = 28.5f,
            thermalState = PuckThermalState.WARM,
            ramUsedGb = 7.5f,
            activePanels = 4,
            x1sTempC = 51f,
            estimatedHoursLeft = 4.2f,
        )
        assertEquals(valid, valid.sanitized())
        assertEquals(0.64f, valid.batteryFraction, 1e-5f)
        assertTrue(valid.isCharging)
        assertFalse(valid.isFull)
        assertEquals(50, valid.chargingPercentOfMax)
        assertEquals(7.5f / 16f, valid.ramFraction, 1e-5f)

        assertTrue(PuckTelemetrySnapshot(wattsCharging = 57f).isCharging)
        assertEquals(100, PuckTelemetrySnapshot(wattsCharging = 57f).chargingPercentOfMax)
        assertFalse(PuckTelemetrySnapshot(wattsCharging = 0.5f).isCharging)
        assertTrue(PuckTelemetrySnapshot(wattsCharging = 0.51f).isCharging)
        assertFalse(PuckTelemetrySnapshot(wattsCharging = -4f, batteryPct = 100).isCharging)
        assertTrue(PuckTelemetrySnapshot(batteryPct = 100).isFull)
        assertEquals(0, PuckTelemetrySnapshot(wattsCharging = -4f).chargingPercentOfMax)
    }

    @Test
    fun puckThermalState_thresholdsAndFactories() {
        assertEquals(PuckThermalState.NOMINAL, PuckThermalState.fromCelsius(Float.NaN))
        assertEquals(PuckThermalState.NOMINAL, PuckThermalState.fromCelsius(-40f))
        assertEquals(PuckThermalState.NOMINAL, PuckThermalState.fromCelsius(44.9f))
        assertEquals(PuckThermalState.WARM, PuckThermalState.fromCelsius(45f))
        assertEquals(PuckThermalState.WARM, PuckThermalState.fromCelsius(59.9f))
        assertEquals(PuckThermalState.HOT, PuckThermalState.fromCelsius(60f))
        assertEquals(PuckThermalState.HOT, PuckThermalState.fromCelsius(74.9f))
        assertEquals(PuckThermalState.CRITICAL, PuckThermalState.fromCelsius(75f))
        assertEquals(PuckThermalState.CRITICAL, PuckThermalState.fromCelsius(120f))

        assertEquals(PuckThermalState.WARM, PuckThermalState.fromWire("warm"))
        assertEquals(PuckThermalState.HOT, PuckThermalState.fromWire("HOT"))
        assertEquals(PuckThermalState.CRITICAL, PuckThermalState.fromWire("critical"))
        assertEquals(PuckThermalState.NOMINAL, PuckThermalState.fromWire("unknown"))
        assertEquals(PuckThermalState.NOMINAL, PuckThermalState.fromWire(null))

        val sensors = PuckTelemetrySnapshot.fromSensors(
            batteryPct = 120,
            wattsCharging = 80f,
            x1sTempC = 66f,
            ramUsedGb = 20f,
            activePanels = 99,
            estimatedHoursLeft = -5f,
        )
        assertEquals(100, sensors.batteryPct)
        assertEquals(57f, sensors.wattsCharging, 1e-5f)
        assertEquals(PuckThermalState.HOT, sensors.thermalState)
        assertEquals(16f, sensors.ramUsedGb, 1e-5f)
        assertEquals(12, sensors.activePanels)
        assertEquals(66f, sensors.x1sTempC, 1e-5f)
        assertEquals(0f, sensors.estimatedHoursLeft, 1e-5f)

        val coolSensors = PuckTelemetrySnapshot.fromSensors(batteryPct = 50, x1sTempC = 22f)
        assertEquals(PuckThermalState.NOMINAL, coolSensors.thermalState)
        assertEquals(1, coolSensors.activePanels)
    }

    @Test
    fun registry_updatePuckTelemetryClampsAndRecomputesRuntime() {
        val reg = registry()

        val polluted = reg.updatePuckTelemetry(
            PuckTelemetrySnapshot(
                batteryPct = 250,
                wattsCharging = 99f,
                thermalState = PuckThermalState.HOT,
                ramUsedGb = 40f,
                activePanels = 50,
                x1sTempC = 999f,
                estimatedHoursLeft = 0f,
            ),
        )
        assertEquals(100, polluted.batteryPct)
        assertEquals(57f, polluted.wattsCharging, 1e-5f)
        assertEquals(PuckThermalState.HOT, polluted.thermalState)
        assertEquals(16f, polluted.ramUsedGb, 1e-5f)
        assertEquals(12, polluted.activePanels)
        assertEquals(110f, polluted.x1sTempC, 1e-5f)
        assertEquals(12, reg.powerInputs.value.activePanels)
        assertEquals(
            AuraBatteryEstimator.estimate(reg.powerInputs.value, batteryPct = 100).hoursRemaining,
            polluted.estimatedHoursLeft,
            1e-4f,
        )
        assertEquals(polluted, reg.telemetry.value)
        assertEquals(polluted, reg.puckTelemetry.value)
        // Runtime is computed even while 57W PD is connected.
        assertTrue(polluted.estimatedHoursLeft > 0f)

        val full = reg.updatePuckTelemetry(
            PuckTelemetrySnapshot(batteryPct = 100, activePanels = 2, x1sTempC = 40f),
        )
        val half = reg.updatePuckTelemetry(
            PuckTelemetrySnapshot(batteryPct = 50, activePanels = 2, x1sTempC = 40f),
        )
        assertEquals(2, reg.powerInputs.value.activePanels)
        assertEquals(full.estimatedHoursLeft / 2f, half.estimatedHoursLeft, 1e-4f)
        // Same inputs -> identical drain wattage, runtime scales linearly with battery %.
        assertEquals(
            AuraBatteryEstimator.estimate(reg.powerInputs.value, 100).drainWatts,
            AuraBatteryEstimator.estimate(reg.powerInputs.value, 50).drainWatts,
            1e-5f,
        )

        // Sensor helper derives thermal state and respects clamped bounds.
        val sensors = reg.updatePuckSensors(
            batteryPct = -5,
            wattsCharging = -8f,
            x1sTempC = 66f,
            ramUsedGb = 99f,
            activePanels = 99,
        )
        assertEquals(0, sensors.batteryPct)
        assertEquals(0f, sensors.wattsCharging, 1e-5f)
        assertEquals(PuckThermalState.HOT, sensors.thermalState)
        assertEquals(16f, sensors.ramUsedGb, 1e-5f)
        assertEquals(12, sensors.activePanels)
        assertEquals(0f, sensors.estimatedHoursLeft, 1e-5f)
        assertEquals(12, reg.powerInputs.value.activePanels)
    }
}

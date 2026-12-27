package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.min

/**
 * Operating profiles for the XREAL Aura compute puck.
 *
 *  - [PERFORMANCE_120HZ]: full 120 Hz panel refresh for Hyper Gaming / DP-In.
 *  - [BALANCED_90HZ]: default Command Center experience at 90 Hz.
 *  - [ENDURANCE_72HZ]: reduced refresh + slight brightness ceiling for longer sessions.
 *  - [FLIGHT_SAVER]: aggressive brightness ceiling at 72 Hz for maximum long-haul runtime.
 *  - [PASS_THROUGH_CHARGING]: when connected to a 57 W USB-C PD adapter the puck
 *    runs directly off adapter power, bypassing battery wear and unlocking sustained 120 Hz.
 */
@Serializable
enum class PowerProfile(
    val label: String,
    val refreshHz: Int,
    val brightnessCap: Float,
) {
    PERFORMANCE_120HZ(label = "Performance 120 Hz", refreshHz = 120, brightnessCap = 1.00f),
    BALANCED_90HZ(label = "Balanced 90 Hz", refreshHz = 90, brightnessCap = 1.00f),
    ENDURANCE_72HZ(label = "Endurance 72 Hz", refreshHz = 72, brightnessCap = 0.85f),
    FLIGHT_SAVER(label = "Flight Saver", refreshHz = 72, brightnessCap = 0.55f),
    PASS_THROUGH_CHARGING(label = "Pass-Through Charging", refreshHz = 120, brightnessCap = 1.00f),
}

/** Thermal hysteresis bands. Escalation is immediate; recovery steps down one band at a time. */
@Serializable
enum class ThermalBand(
    val label: String,
    val maxRefreshHz: Int,
    val brightnessCap: Float,
) {
    NOMINAL(label = "Nominal", maxRefreshHz = 120, brightnessCap = 1.00f),
    WARM(label = "Warm", maxRefreshHz = 90, brightnessCap = 0.85f),
    HOT(label = "Hot", maxRefreshHz = 72, brightnessCap = 0.70f),
    CRITICAL(label = "Critical", maxRefreshHz = 72, brightnessCap = 0.50f),
}

/** Severity attached to every structured power alert. */
@Serializable
enum class PowerAlertSeverity { INFO, WARNING, CRITICAL }

/** Structured alerts emitted by [ComputePuckPowerGovernor]. */
@Serializable
enum class PowerAlert(val severity: PowerAlertSeverity) {
    /** Battery at or below 20 %. */
    LOW_20(PowerAlertSeverity.WARNING),

    /** Battery at or below 10 %. */
    CRITICAL_10(PowerAlertSeverity.CRITICAL),

    /** Thermal governor has stepped down refresh rate / brightness. */
    THERMAL_THROTTLE(PowerAlertSeverity.WARNING),

    /** A 57 W-class USB-C PD charger is actively fast-charging the puck. */
    FAST_CHARGE_ACTIVE(PowerAlertSeverity.INFO),

    /** Charger is below 20 W and cannot sustain 120 Hz refresh. */
    CABLE_UNDERPOWERED(PowerAlertSeverity.WARNING),
}

/**
 * Complete set of inputs used by [PuckPowerModel.estimate] to compute the
 * instantaneous component power draw of the compute puck.
 */
@Serializable
data class PuckPowerInput(
    val refreshHz: Int = 90,
    /** 0..1 fraction of the 1050-nit peak panel luminance. */
    val brightnessFraction: Float = 0.6f,
    /** Electrochromic film level 0..5. */
    val tintLevel: Int = 2,
    /** Concurrent active spatial apps, clamped to 1..16 by the model. */
    val activeApps: Int = 1,
    /** NeuTTS Mini 1 on-device speech synthesis active. */
    val neuTtsActive: Boolean = false,
    /** Whisper on-device speech recognition active. */
    val whisperActive: Boolean = false,
    val wifiEnabled: Boolean = true,
    val btEnabled: Boolean = true,
    /** Snapdragon Reality Elite 48 TOPS NPU load 0..1. */
    val npuLoad: Float = 0.25f,
    val cpuLoad: Float = 0.25f,
    val gpuLoad: Float = 0.25f,
    /** X1S co-processor active (vs standby). */
    val x1sActive: Boolean = true,
)

/** Per-component watt breakdown produced by [PuckPowerModel.estimate]. */
@Serializable
data class PuckPowerEstimate(
    val displayWatts: Float = 0f,
    val tintWatts: Float = 0f,
    val x1sWatts: Float = 0f,
    val cpuWatts: Float = 0f,
    val gpuWatts: Float = 0f,
    val npuWatts: Float = 0f,
    val appsWatts: Float = 0f,
    val voiceWatts: Float = 0f,
    val wifiWatts: Float = 0f,
    val btWatts: Float = 0f,
    val totalWatts: Float = 0f,
)

/**
 * Exact Watt-hour runtime and 57 W USB-C PD charge-time model for the XREAL Aura
 * compute puck's 4,455 mAh / 34.84 Wh dual-cell battery.
 */
object PuckPowerModel {
    // ── Battery & PD hardware constants ─────────────────────────────────────
    const val BATTERY_MAH: Int = 4_455
    const val BATTERY_WH: Float = 34.84f
    const val CELL_COUNT: Int = 2
    const val MAX_PD_WATTS: Float = 57f
    const val CHARGE_EFFICIENCY: Float = 0.92f
    const val CV_TAPER_START_PERCENT: Int = 80
    /** Battery power at 100 % SOC relative to the constant-current rate. */
    const val CV_END_POWER_FRACTION: Float = 0.20f
    const val FAST_CHARGE_MIN_WATTS: Float = 45f
    const val UNDERPOWERED_CHARGER_WATTS: Float = 20f

    // ── Component draw constants ────────────────────────────────────────────
    const val MIN_REFRESH_HZ: Int = 72
    const val MAX_REFRESH_HZ: Int = 120
    const val MIN_TRACKED_APPS: Int = 1
    const val MAX_TRACKED_APPS: Int = 16

    const val PANEL_PEAK_WATTS: Float = 4.20f
    const val PANEL_STANDBY_WATTS: Float = 0.45f
    const val TINT_MICROWATTS_PER_LEVEL: Float = 150f
    const val MAX_TINT_LEVEL: Int = 5
    const val X1S_ACTIVE_WATTS: Float = 0.35f
    const val X1S_STANDBY_WATTS: Float = 0.05f
    const val CPU_IDLE_WATTS: Float = 0.45f
    const val CPU_PEAK_WATTS: Float = 2.60f
    const val GPU_IDLE_WATTS: Float = 0.30f
    const val GPU_PEAK_WATTS: Float = 3.40f
    const val NPU_IDLE_WATTS: Float = 0.15f
    const val NPU_PEAK_WATTS: Float = 4.50f
    const val APP_SLOT_WATTS: Float = 0.22f
    const val NEUTTS_ACTIVE_WATTS: Float = 0.85f
    const val WHISPER_ACTIVE_WATTS: Float = 1.25f
    const val WIFI_ACTIVE_WATTS: Float = 0.42f
    const val BT_ACTIVE_WATTS: Float = 0.05f

    private const val CHARGE_INTEGRATION_STEP_PERCENT: Float = 0.25f
    private const val MIN_CHARGE_POWER_WATTS: Float = 0.01f

    /** Electrochromic tint draw in microwatts for level 0..5. */
    fun tintMicrowatts(tintLevel: Int): Float =
        tintLevel.coerceIn(0, MAX_TINT_LEVEL) * TINT_MICROWATTS_PER_LEVEL

    /** Remaining battery energy in Wh for a state of charge in percent. */
    fun remainingWh(batteryPercent: Float): Float {
        val percent = sanitizePercent(batteryPercent)
        return BATTERY_WH * percent / 100f
    }

    /** Instantaneous component draw and total wattage for [inputs]. */
    fun estimate(inputs: PuckPowerInput): PuckPowerEstimate {
        val hz = inputs.refreshHz.coerceIn(MIN_REFRESH_HZ, MAX_REFRESH_HZ)
        val brightness = sanitizeFraction(inputs.brightnessFraction)
        val hzNorm = hz.toFloat() / MAX_REFRESH_HZ.toFloat()

        // Dual 1920x1200 Micro-OLED panels: standby term scales with refresh,
        // luminance term scales with both brightness and refresh rate.
        val displayWatts = PANEL_STANDBY_WATTS * hzNorm +
            (PANEL_PEAK_WATTS - PANEL_STANDBY_WATTS) * brightness *
            (0.45f + 0.55f * hzNorm)

        val tintWatts = tintMicrowatts(inputs.tintLevel) / 1_000_000f
        val x1sWatts = if (inputs.x1sActive) X1S_ACTIVE_WATTS else X1S_STANDBY_WATTS

        val cpuWatts = CPU_IDLE_WATTS + sanitizeFraction(inputs.cpuLoad) * CPU_PEAK_WATTS
        val gpuWatts = GPU_IDLE_WATTS + sanitizeFraction(inputs.gpuLoad) * GPU_PEAK_WATTS
        val npuWatts = NPU_IDLE_WATTS + sanitizeFraction(inputs.npuLoad) * NPU_PEAK_WATTS

        val appCount = inputs.activeApps.coerceIn(MIN_TRACKED_APPS, MAX_TRACKED_APPS)
        val appsWatts = (appCount - MIN_TRACKED_APPS) * APP_SLOT_WATTS

        var voiceWatts = 0f
        if (inputs.neuTtsActive) voiceWatts += NEUTTS_ACTIVE_WATTS
        if (inputs.whisperActive) voiceWatts += WHISPER_ACTIVE_WATTS

        val wifiWatts = if (inputs.wifiEnabled) WIFI_ACTIVE_WATTS else 0f
        val btWatts = if (inputs.btEnabled) BT_ACTIVE_WATTS else 0f

        val total = displayWatts + tintWatts + x1sWatts + cpuWatts + gpuWatts +
            npuWatts + appsWatts + voiceWatts + wifiWatts + btWatts

        return PuckPowerEstimate(
            displayWatts = displayWatts,
            tintWatts = tintWatts,
            x1sWatts = x1sWatts,
            cpuWatts = cpuWatts,
            gpuWatts = gpuWatts,
            npuWatts = npuWatts,
            appsWatts = appsWatts,
            voiceWatts = voiceWatts,
            wifiWatts = wifiWatts,
            btWatts = btWatts,
            totalWatts = total,
        )
    }

    /** Exact runtime formula: `remainingWh / totalWatts * 60`. */
    fun remainingMinutesExact(remainingWh: Float, totalWatts: Float): Float {
        if (remainingWh.isNaN() || totalWatts.isNaN()) return 0f
        if (remainingWh <= 0f || totalWatts <= 0f) return 0f
        return (remainingWh / totalWatts) * 60f
    }

    /** Whole-minute runtime estimate, rounded up to remain conservative. */
    fun remainingMinutes(remainingWh: Float, totalWatts: Float): Int =
        ceil(remainingMinutesExact(remainingWh, totalWatts).toDouble()).toInt().coerceAtLeast(0)

    /**
     * Relative charge power at a given state of charge.
     * Constant-current (1.0) up to 80 %, then linearly tapers to
     * [CV_END_POWER_FRACTION] at 100 % to model CC/CV behavior.
     */
    fun chargePowerFractionAt(batteryPercent: Float): Float {
        if (batteryPercent.isNaN() || batteryPercent <= CV_TAPER_START_PERCENT.toFloat()) return 1f
        val span = (100f - CV_TAPER_START_PERCENT.toFloat()).coerceAtLeast(1f)
        val t = ((batteryPercent - CV_TAPER_START_PERCENT.toFloat()) / span).coerceIn(0f, 1f)
        return 1f - t * (1f - CV_END_POWER_FRACTION)
    }

    /**
     * Exact charge duration in minutes for [currentPercent] → [targetPercent]
     * using numerical integration of the CC/CV taper above 80 %. The charger
     * input is clamped to 57 W and derated by [CHARGE_EFFICIENCY]; [systemDrawWatts]
     * is consumed first so heavy workloads slow charging. Returns `null` when
     * the charger cannot make progress (missing charger, or system draw equals or
     * exceeds available power before reaching the target).
     */
    fun chargeMinutesExact(
        currentPercent: Float,
        targetPercent: Float,
        chargerWatts: Float,
        systemDrawWatts: Float = 0f,
    ): Float? {
        val current = sanitizePercent(currentPercent)
        val target = sanitizePercent(targetPercent)
        if (target <= current) return 0f
        if (chargerWatts.isNaN() || chargerWatts <= 0f) return null

        val inputWatts = min(chargerWatts, MAX_PD_WATTS) * CHARGE_EFFICIENCY
        val draw = if (systemDrawWatts.isNaN()) 0f else systemDrawWatts.coerceAtLeast(0f)

        var percent = current
        var minutes = 0.0
        while (percent < target - 1e-4f) {
            val next = min(percent + CHARGE_INTEGRATION_STEP_PERCENT, target)
            val midpoint = (percent + next) / 2f
            val batteryPower = inputWatts * chargePowerFractionAt(midpoint) - draw
            if (batteryPower <= MIN_CHARGE_POWER_WATTS) return null
            val deltaFraction = (next - percent) / 100f
            val energyWh = BATTERY_WH * deltaFraction
            minutes += (energyWh / batteryPower) * 60.0
            percent = next
        }
        return minutes.toFloat()
    }

    /** Whole-minute charge ETA (rounded up), or `null` when charging cannot proceed. */
    fun chargeMinutes(
        currentPercent: Int,
        targetPercent: Int,
        chargerWatts: Float,
        systemDrawWatts: Float = 0f,
    ): Int? {
        val exact = chargeMinutesExact(
            currentPercent = currentPercent.toFloat(),
            targetPercent = targetPercent.toFloat(),
            chargerWatts = chargerWatts,
            systemDrawWatts = systemDrawWatts,
        ) ?: return null
        return ceil(exact.toDouble()).toInt().coerceAtLeast(0)
    }

    private fun sanitizePercent(value: Float): Float {
        if (value.isNaN()) return 0f
        return value.coerceIn(0f, 100f)
    }

    private fun sanitizeFraction(value: Float): Float {
        if (value.isNaN()) return 0f
        return value.coerceIn(0f, 1f)
    }
}

/**
 * Latest telemetry snapshot reported by the compute puck's power/thermal
 * sensors. [PuckTelemetry] is serializable so it can be logged or replayed.
 */
@Serializable
data class PuckTelemetry(
    val batteryPercent: Int = 80,
    val socTempC: Float = 35f,
    val skinTempC: Float = 30f,
    val charging: Boolean = false,
    val chargerWatts: Float = 0f,
    val brightnessFraction: Float = 0.6f,
    val tintLevel: Int = 2,
    val activeApps: Int = 1,
    val neuTtsActive: Boolean = false,
    val whisperActive: Boolean = false,
    val wifiEnabled: Boolean = true,
    val btEnabled: Boolean = true,
    val npuLoad: Float = 0.25f,
    val cpuLoad: Float = 0.25f,
    val gpuLoad: Float = 0.25f,
    val x1sActive: Boolean = true,
)

/** Fully resolved governor state exposed through [ComputePuckPowerGovernor.state]. */
@Serializable
data class PuckPowerState(
    val profile: PowerProfile = PowerProfile.BALANCED_90HZ,
    val effectiveRefreshHz: Int = 90,
    val brightnessCap: Float = 1f,
    val effectiveBrightness: Float = 0.6f,
    val thermalBand: ThermalBand = ThermalBand.NOMINAL,
    val batteryPercent: Int = 80,
    val remainingWh: Float = 0f,
    val socTempC: Float = 35f,
    val skinTempC: Float = 30f,
    val charging: Boolean = false,
    val chargerWatts: Float = 0f,
    val chargeLimitEnabled: Boolean = false,
    val chargeLimitPercent: Int = 100,
    val chargeLimitReached: Boolean = false,
    val chargeBypassActive: Boolean = false,
    val totalWatts: Float = 0f,
    val drawEstimate: PuckPowerEstimate = PuckPowerEstimate(),
    val predictedRuntimeMinutes: Int = 0,
    val chargeTo80Minutes: Int? = null,
    val chargeTo100Minutes: Int? = null,
    val alerts: List<PowerAlert> = emptyList(),
    val telemetry: PuckTelemetry = PuckTelemetry(),
)

/**
 * Predictive thermal & battery step-down governor for the XREAL Aura compute puck.
 *
 * Combines:
 *  - Thermal hysteresis bands (SoC + skin temperature) stepping the 120 / 90 / 72 Hz
 *    refresh ladder down with brightness caps, and stepping back up only after the
 *    exit thresholds are cleared to prevent refresh oscillation.
 *  - Battery low/critical caps (90 Hz ≤ 20 %, 72 Hz ≤ 10 %) when running on battery.
 *  - Charger awareness: under-20 W cables cap 120 Hz and raise [PowerAlert.CABLE_UNDERPOWERED];
 *    45 W+ PD chargers raise [PowerAlert.FAST_CHARGE_ACTIVE]; [PowerProfile.PASS_THROUGH_CHARGING]
 *    bypasses the battery and unlocks 120 Hz on 57 W PD.
 *  - Optional 80 % battery-health charge limit.
 *  - Exact runtime and charge ETA prediction via [PuckPowerModel].
 */
class ComputePuckPowerGovernor(
    initialProfile: PowerProfile = PowerProfile.BALANCED_90HZ,
    initialTelemetry: PuckTelemetry = PuckTelemetry(),
    chargeLimitEnabled: Boolean = false,
) {
    private val _state: MutableStateFlow<PuckPowerState>
    val state: StateFlow<PuckPowerState> get() = _state

    init {
        val initialBand = nextThermalBand(ThermalBand.NOMINAL, initialTelemetry)
        _state = MutableStateFlow(
            evaluate(
                profile = initialProfile,
                telemetry = initialTelemetry,
                chargeLimitEnabled = chargeLimitEnabled,
                thermalBand = initialBand,
            ),
        )
    }

    /** Switches operating profile while preserving thermal hysteresis state. */
    fun setProfile(profile: PowerProfile): PuckPowerState {
        val current = _state.value
        val next = evaluate(profile, current.telemetry, current.chargeLimitEnabled, current.thermalBand)
        _state.value = next
        return next
    }

    /** Enables/disables the 80 % battery-health charge limit. */
    fun setChargeLimit(enabled: Boolean): PuckPowerState {
        val current = _state.value
        val next = evaluate(current.profile, current.telemetry, enabled, current.thermalBand)
        _state.value = next
        return next
    }

    /** Feeds a new telemetry snapshot and returns the active structured alerts. */
    fun update(telemetry: PuckTelemetry): List<PowerAlert> {
        val current = _state.value
        val band = nextThermalBand(current.thermalBand, telemetry)
        val next = evaluate(current.profile, telemetry, current.chargeLimitEnabled, band)
        _state.value = next
        return next.alerts
    }

    /** Alias for [update] emphasizing the alert emission result. */
    fun onTelemetry(telemetry: PuckTelemetry): List<PowerAlert> = update(telemetry)

    /** Convenience accessor for the currently active alerts. */
    fun currentAlerts(): List<PowerAlert> = _state.value.alerts

    private fun evaluate(
        profile: PowerProfile,
        telemetry: PuckTelemetry,
        chargeLimitEnabled: Boolean,
        thermalBand: ThermalBand,
    ): PuckPowerState {
        val battery = telemetry.batteryPercent.coerceIn(0, 100)
        val charging = telemetry.charging
        val chargerWatts = if (telemetry.chargerWatts.isNaN()) {
            0f
        } else {
            telemetry.chargerWatts.coerceAtLeast(0f)
        }

        val fastCharge = charging && chargerWatts >= PuckPowerModel.FAST_CHARGE_MIN_WATTS
        val passThroughBypass = profile == PowerProfile.PASS_THROUGH_CHARGING && fastCharge
        val underpowered = charging && chargerWatts < PuckPowerModel.UNDERPOWERED_CHARGER_WATTS

        val requestedHz = when (profile) {
            PowerProfile.PASS_THROUGH_CHARGING -> if (passThroughBypass) 120 else 90
            else -> profile.refreshHz
        }
        var hz = min(requestedHz, thermalBand.maxRefreshHz)
        if (underpowered) hz = min(hz, 90)
        if (!charging) {
            if (battery <= CRITICAL_BATTERY_PERCENT) {
                hz = min(hz, 72)
            } else if (battery <= LOW_BATTERY_PERCENT) {
                hz = min(hz, 90)
            }
        }

        var brightnessCap = min(profile.brightnessCap, thermalBand.brightnessCap)
        if (!charging) {
            if (battery <= CRITICAL_BATTERY_PERCENT) {
                brightnessCap = min(brightnessCap, CRITICAL_BATTERY_BRIGHTNESS_CAP)
            } else if (battery <= LOW_BATTERY_PERCENT) {
                brightnessCap = min(brightnessCap, LOW_BATTERY_BRIGHTNESS_CAP)
            }
        }

        val chargeLimitPercent = if (chargeLimitEnabled) CHARGE_LIMIT_PERCENT else 100
        val chargeLimitReached = chargeLimitEnabled && charging && battery >= CHARGE_LIMIT_PERCENT

        val effectiveBrightness = sanitizeFraction(telemetry.brightnessFraction)
            .coerceAtMost(brightnessCap)

        val drawInput = PuckPowerInput(
            refreshHz = hz,
            brightnessFraction = effectiveBrightness,
            tintLevel = telemetry.tintLevel,
            activeApps = telemetry.activeApps,
            neuTtsActive = telemetry.neuTtsActive,
            whisperActive = telemetry.whisperActive,
            wifiEnabled = telemetry.wifiEnabled,
            btEnabled = telemetry.btEnabled,
            npuLoad = telemetry.npuLoad,
            cpuLoad = telemetry.cpuLoad,
            gpuLoad = telemetry.gpuLoad,
            x1sActive = telemetry.x1sActive,
        )
        val estimate = PuckPowerModel.estimate(drawInput)
        val remainingWh = PuckPowerModel.remainingWh(battery.toFloat())
        val runtimeMinutes = PuckPowerModel.remainingMinutes(remainingWh, estimate.totalWatts)

        val chargeTo80Minutes: Int? = if (charging && chargerWatts > 0f) {
            if (battery >= CV_TARGET_PERCENT) {
                0
            } else {
                PuckPowerModel.chargeMinutes(
                    currentPercent = battery,
                    targetPercent = CV_TARGET_PERCENT,
                    chargerWatts = chargerWatts,
                    systemDrawWatts = estimate.totalWatts,
                )
            }
        } else {
            null
        }

        val chargeTo100Minutes: Int? = if (charging && chargerWatts > 0f && !chargeLimitEnabled) {
            if (battery >= 100) {
                0
            } else {
                PuckPowerModel.chargeMinutes(
                    currentPercent = battery,
                    targetPercent = 100,
                    chargerWatts = chargerWatts,
                    systemDrawWatts = estimate.totalWatts,
                )
            }
        } else {
            null
        }

        val alerts = ArrayList<PowerAlert>(5)
        if (battery <= LOW_BATTERY_PERCENT) alerts.add(PowerAlert.LOW_20)
        if (battery <= CRITICAL_BATTERY_PERCENT) alerts.add(PowerAlert.CRITICAL_10)
        if (thermalBand != ThermalBand.NOMINAL) alerts.add(PowerAlert.THERMAL_THROTTLE)
        if (fastCharge) alerts.add(PowerAlert.FAST_CHARGE_ACTIVE)
        if (underpowered) alerts.add(PowerAlert.CABLE_UNDERPOWERED)

        return PuckPowerState(
            profile = profile,
            effectiveRefreshHz = hz.coerceIn(
                PuckPowerModel.MIN_REFRESH_HZ,
                PuckPowerModel.MAX_REFRESH_HZ,
            ),
            brightnessCap = brightnessCap,
            effectiveBrightness = effectiveBrightness,
            thermalBand = thermalBand,
            batteryPercent = battery,
            remainingWh = remainingWh,
            socTempC = sanitizeTemp(telemetry.socTempC),
            skinTempC = sanitizeTemp(telemetry.skinTempC),
            charging = charging,
            chargerWatts = chargerWatts,
            chargeLimitEnabled = chargeLimitEnabled,
            chargeLimitPercent = chargeLimitPercent,
            chargeLimitReached = chargeLimitReached,
            chargeBypassActive = passThroughBypass,
            totalWatts = estimate.totalWatts,
            drawEstimate = estimate,
            predictedRuntimeMinutes = runtimeMinutes,
            chargeTo80Minutes = chargeTo80Minutes,
            chargeTo100Minutes = chargeTo100Minutes,
            alerts = alerts,
            telemetry = telemetry,
        )
    }

    private fun nextThermalBand(current: ThermalBand, telemetry: PuckTelemetry): ThermalBand {
        val soc = sanitizeTemp(telemetry.socTempC)
        val skin = sanitizeTemp(telemetry.skinTempC)

        val desired = when {
            soc >= CRITICAL_ENTER_SOC_C || skin >= CRITICAL_ENTER_SKIN_C -> ThermalBand.CRITICAL
            soc >= HOT_ENTER_SOC_C || skin >= HOT_ENTER_SKIN_C -> ThermalBand.HOT
            soc >= WARM_ENTER_SOC_C || skin >= WARM_ENTER_SKIN_C -> ThermalBand.WARM
            else -> ThermalBand.NOMINAL
        }
        if (desired.ordinal > current.ordinal) return desired
        if (desired == current) return current

        // Cooling: require both sensors below the exit thresholds of the current
        // band, then recover only one band per telemetry update.
        val exitReady = when (current) {
            ThermalBand.NOMINAL -> false
            ThermalBand.WARM -> soc <= WARM_EXIT_SOC_C && skin <= WARM_EXIT_SKIN_C
            ThermalBand.HOT -> soc <= HOT_EXIT_SOC_C && skin <= HOT_EXIT_SKIN_C
            ThermalBand.CRITICAL -> soc <= CRITICAL_EXIT_SOC_C && skin <= CRITICAL_EXIT_SKIN_C
        }
        if (!exitReady) return current
        return ThermalBand.entries[current.ordinal - 1]
    }

    companion object {
        // ── Battery thresholds ───────────────────────────────────────────────
        const val LOW_BATTERY_PERCENT: Int = 20
        const val CRITICAL_BATTERY_PERCENT: Int = 10
        const val CHARGE_LIMIT_PERCENT: Int = 80
        private const val CV_TARGET_PERCENT: Int = 80
        const val LOW_BATTERY_BRIGHTNESS_CAP: Float = 0.80f
        const val CRITICAL_BATTERY_BRIGHTNESS_CAP: Float = 0.60f

        // ── Thermal hysteresis thresholds (°C) ───────────────────────────────
        const val WARM_ENTER_SOC_C: Float = 46f
        const val WARM_ENTER_SKIN_C: Float = 40f
        const val WARM_EXIT_SOC_C: Float = 42f
        const val WARM_EXIT_SKIN_C: Float = 37f

        const val HOT_ENTER_SOC_C: Float = 54f
        const val HOT_ENTER_SKIN_C: Float = 44f
        const val HOT_EXIT_SOC_C: Float = 50f
        const val HOT_EXIT_SKIN_C: Float = 40.5f

        const val CRITICAL_ENTER_SOC_C: Float = 61f
        const val CRITICAL_ENTER_SKIN_C: Float = 47.5f
        const val CRITICAL_EXIT_SOC_C: Float = 57f
        const val CRITICAL_EXIT_SKIN_C: Float = 44f

        private fun sanitizeTemp(value: Float): Float {
            if (value.isNaN()) return 25f
            return value.coerceIn(-20f, 120f)
        }

        private fun sanitizeFraction(value: Float): Float {
            if (value.isNaN()) return 0f
            return value.coerceIn(0f, 1f)
        }
    }
}

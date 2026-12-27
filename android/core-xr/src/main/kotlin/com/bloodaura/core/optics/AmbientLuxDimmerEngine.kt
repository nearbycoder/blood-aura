package com.bloodaura.core.optics

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Usage mode that selects the electrochromic / Micro-OLED brightness curve.
 *
 * Every mode maps the same perceptual log-lux domain (`0.1..100 000` lux) onto
 * a mode-specific band of electrochromic lens levels and OLED nits so the
 * headset can trade immersion for scene visibility or reading contrast.
 */
enum class AmbientLuxMode(
    val minLevel: Int,
    val maxLevel: Int,
    val minNits: Float,
    val maxNits: Float,
) {
    /**
     * AR / walking safety: electrochromic dimming is capped at level 2 so
     * real-world obstacles remain visible, while the 1 050-nit Micro-OLED
     * boost keeps HUD content legible in direct midday sun.
     */
    AR_WALKING_SAFE(
        minLevel = 0,
        maxLevel = 2,
        minNits = 40f,
        maxNits = 1050f,
    ),

    /**
     * Work / reading: balanced dimming levels 1..4 and 180..750 nits tuned
     * for at least 10:1 contrast on the 32-PPD waveguide text plane.
     */
    WORK_CONTRAST(
        minLevel = 1,
        maxLevel = 4,
        minNits = 180f,
        maxNits = 750f,
    ),

    /**
     * Cinema immersion: biases toward level 5 blackout in any lit room while
     * gently lowering OLED output in dark bedrooms to limit eye strain.
     */
    CINEMA_IMMERSION(
        minLevel = 2,
        maxLevel = 5,
        minNits = 40f,
        maxNits = 550f,
    ),
}

/** Resolved optical target for a mode at a specific ambient illuminance. */
data class LuxDimmingTarget(
    val electrochromicLevel: Int,
    val oledBrightnessNits: Float,
)

/**
 * Perceptual log-lux dimming and brightness curve shared by Aura optics.
 *
 * The input range spans six decades of illuminance (`0.1` lux pitch-dark
 * bedroom to `100 000` lux direct midday sunlight). Lux is mapped linearly
 * in log space so equal lux ratios produce equal perceptual steps; OLED nits
 * follow an exponential (log-linear) ramp between each mode's floor and peak.
 */
object LuxDimmingPolicy {

    const val MIN_AMBIENT_LUX: Double = 0.1
    const val MAX_AMBIENT_LUX: Double = 100_000.0

    const val MIN_OLED_NITS: Float = 40f
    const val MAX_OLED_NITS: Float = 1050f

    const val MIN_ELECTROCHROMIC_LEVEL: Int = 0
    const val MAX_ELECTROCHROMIC_LEVEL: Int = 5

    /** Minimum contrast ratio required for WORK_CONTRAST reading surfaces. */
    const val MIN_READING_CONTRAST_RATIO: Double = 10.0

    /**
     * Effective ambient light reflected into the viewer per lux, calibrated so
     * level 4 dimming plus 750 nits clears the 10:1 reading contrast floor at
     * 100 000 lux.
     */
    const val VISOR_AMBIENT_REFLECTANCE: Double = 0.005

    /** Panel black floor used in the contrast denominator (nits). */
    const val OLED_BLACK_FLOOR_NITS: Double = 0.02

    /** Ambient transmission through the electrochromic stack for levels 0..5. */
    private val ELECTROCHROMIC_TRANSMISSION: DoubleArray = doubleArrayOf(
        1.0,
        0.62,
        0.36,
        0.18,
        0.08,
        0.03,
    )

    private val LOG_LUX_SPAN: Double = ln(MAX_AMBIENT_LUX / MIN_AMBIENT_LUX)

    // Lower-edge lux thresholds for each mode's steps above its minimum level.
    private val AR_WALKING_SAFE_THRESHOLDS: DoubleArray = doubleArrayOf(
        luxAtLogFraction(0.30),
        luxAtLogFraction(0.60),
    )

    private val WORK_CONTRAST_THRESHOLDS: DoubleArray = doubleArrayOf(
        luxAtLogFraction(0.25),
        luxAtLogFraction(0.50),
        luxAtLogFraction(0.75),
    )

    private val CINEMA_IMMERSION_THRESHOLDS: DoubleArray = doubleArrayOf(
        0.5,
        2.0,
        5.0,
    )

    private fun luxAtLogFraction(fraction: Double): Double =
        MIN_AMBIENT_LUX * (MAX_AMBIENT_LUX / MIN_AMBIENT_LUX).pow(fraction)

    /** Clamps illuminance into the supported range and replaces NaN safely. */
    fun sanitizeLux(ambientLux: Double): Double = when {
        ambientLux.isNaN() -> MIN_AMBIENT_LUX
        ambientLux <= MIN_AMBIENT_LUX -> MIN_AMBIENT_LUX
        ambientLux >= MAX_AMBIENT_LUX -> MAX_AMBIENT_LUX
        else -> ambientLux
    }

    /** Perceptual position in the log-lux domain, in `0.0..1.0`. */
    fun normalizedLogLux(ambientLux: Double): Double {
        val lux = sanitizeLux(ambientLux)
        return (ln(lux / MIN_AMBIENT_LUX) / LOG_LUX_SPAN).coerceIn(0.0, 1.0)
    }

    /** Inverse of [normalizedLogLux], clamped to the supported range. */
    fun luxAtNormalized(normalized: Double): Double {
        val fraction = if (normalized.isFinite()) normalized.coerceIn(0.0, 1.0) else 0.0
        return (MIN_AMBIENT_LUX * (MAX_AMBIENT_LUX / MIN_AMBIENT_LUX).pow(fraction))
            .coerceIn(MIN_AMBIENT_LUX, MAX_AMBIENT_LUX)
    }

    /** Electrochromic attenuation factor applied to ambient light at [level]. */
    fun electrochromicTransmission(level: Int): Double =
        ELECTROCHROMIC_TRANSMISSION[
            level.coerceIn(MIN_ELECTROCHROMIC_LEVEL, MAX_ELECTROCHROMIC_LEVEL)
        ]

    /** Lux boundaries between consecutive levels above the mode's minimum. */
    fun levelThresholdsLux(mode: AmbientLuxMode): List<Double> = when (mode) {
        AmbientLuxMode.AR_WALKING_SAFE -> AR_WALKING_SAFE_THRESHOLDS.toList()
        AmbientLuxMode.WORK_CONTRAST -> WORK_CONTRAST_THRESHOLDS.toList()
        AmbientLuxMode.CINEMA_IMMERSION -> CINEMA_IMMERSION_THRESHOLDS.toList()
    }

    /** Raw electrochromic level (without hysteresis) for [mode] and [ambientLux]. */
    fun electrochromicLevelFor(mode: AmbientLuxMode, ambientLux: Double): Int {
        val lux = sanitizeLux(ambientLux)
        var level = mode.minLevel
        for (threshold in levelThresholdsLux(mode)) {
            if (lux >= threshold) level += 1
        }
        return level.coerceIn(mode.minLevel, mode.maxLevel)
    }

    /** Raw OLED brightness target (without temporal ramp) for [mode]. */
    fun oledNitsFor(mode: AmbientLuxMode, ambientLux: Double): Float {
        val lux = sanitizeLux(ambientLux)
        if (lux <= MIN_AMBIENT_LUX) return mode.minNits
        if (lux >= MAX_AMBIENT_LUX) return mode.maxNits
        val fraction = normalizedLogLux(lux)
        val minNits = mode.minNits.toDouble()
        val maxNits = mode.maxNits.toDouble()
        val nits = minNits * (maxNits / minNits).pow(fraction)
        return nits.toFloat().coerceIn(MIN_OLED_NITS, MAX_OLED_NITS)
    }

    /** Combined raw optical target for [mode] at [ambientLux]. */
    fun rawTarget(mode: AmbientLuxMode, ambientLux: Double): LuxDimmingTarget =
        LuxDimmingTarget(
            electrochromicLevel = electrochromicLevelFor(mode, ambientLux),
            oledBrightnessNits = oledNitsFor(mode, ambientLux),
        )

    /** Alias for [rawTarget]; useful for callers that describe the policy as a lookup. */
    fun targetFor(mode: AmbientLuxMode, ambientLux: Double): LuxDimmingTarget =
        rawTarget(mode, ambientLux)

    /**
     * Lowest boundary lux used when stepping UP into [level] from a lower level.
     * Hysteresis multiplies this by `1 + margin` before a step is eligible.
     */
    fun entryThresholdLux(mode: AmbientLuxMode, level: Int): Double {
        val clamped = level.coerceIn(mode.minLevel, mode.maxLevel)
        if (clamped <= mode.minLevel) return MIN_AMBIENT_LUX
        return levelThresholdsLux(mode)[clamped - mode.minLevel - 1]
    }

    /**
     * Upper-exit boundary lux used when stepping DOWN into [targetLevel].
     * Hysteresis multiplies this by `1 - margin` before a step is eligible.
     */
    fun downwardExitThresholdLux(mode: AmbientLuxMode, targetLevel: Int): Double {
        val clamped = targetLevel.coerceIn(mode.minLevel, mode.maxLevel)
        if (clamped >= mode.maxLevel) return MAX_AMBIENT_LUX
        return levelThresholdsLux(mode)[clamped - mode.minLevel]
    }

    /** Normalised nominal brightness for a manual level in `0..5`. */
    fun nominalNitsForLevel(mode: AmbientLuxMode, level: Int): Float {
        val clamped = level.coerceIn(MIN_ELECTROCHROMIC_LEVEL, MAX_ELECTROCHROMIC_LEVEL)
        val fraction = clamped.toDouble() / MAX_ELECTROCHROMIC_LEVEL.toDouble()
        val minNits = mode.minNits.toDouble()
        val maxNits = mode.maxNits.toDouble()
        return (minNits + (maxNits - minNits) * fraction)
            .toFloat()
            .coerceIn(MIN_OLED_NITS, MAX_OLED_NITS)
    }

    /**
     * Estimated display contrast ratio for emitted [oledBrightnessNits] against
     * ambient light reflected through the electrochromic stack at [level].
     */
    fun contrastRatio(
        ambientLux: Double,
        electrochromicLevel: Int,
        oledBrightnessNits: Float,
    ): Double {
        val lux = sanitizeLux(ambientLux)
        val level = electrochromicLevel.coerceIn(
            MIN_ELECTROCHROMIC_LEVEL,
            MAX_ELECTROCHROMIC_LEVEL,
        )
        val nits = if (oledBrightnessNits.isFinite()) {
            oledBrightnessNits.coerceIn(MIN_OLED_NITS, MAX_OLED_NITS).toDouble()
        } else {
            MAX_OLED_NITS.toDouble()
        }
        val reflected = lux * VISOR_AMBIENT_REFLECTANCE * ELECTROCHROMIC_TRANSMISSION[level]
        return nits / (reflected + OLED_BLACK_FLOOR_NITS)
    }

    /** Estimated contrast ratio produced by the raw work-curve target. */
    fun estimatedReadingContrast(mode: AmbientLuxMode, ambientLux: Double): Double {
        val target = rawTarget(mode, ambientLux)
        return contrastRatio(
            ambientLux = ambientLux,
            electrochromicLevel = target.electrochromicLevel,
            oledBrightnessNits = target.oledBrightnessNits,
        )
    }
}

/** Tuning knobs for [AmbientLuxDimmerEngine]. */
data class LuxDimmerConfig(
    /** Fractional lux margin (0.25 = +/-25%) applied around every level boundary. */
    val hysteresisFraction: Double = 0.25,
    /** Continuous dwell required before a qualified level step is committed. */
    val levelDwellMs: Long = 1_200L,
    /** Exponential time constant for OLED brightening (fast adaptation to sun). */
    val brightenTimeConstantMs: Double = 250.0,
    /** Exponential time constant for OLED dimming (slower dark-room adaptation). */
    val dimTimeConstantMs: Double = 1_500.0,
) {
    init {
        require(hysteresisFraction.isFinite() && hysteresisFraction >= 0.0 && hysteresisFraction < 1.0) {
            "hysteresisFraction must be in [0, 1)"
        }
        require(levelDwellMs >= 0L) { "levelDwellMs must be >= 0" }
        require(brightenTimeConstantMs.isFinite() && brightenTimeConstantMs > 0.0) {
            "brightenTimeConstantMs must be > 0"
        }
        require(dimTimeConstantMs.isFinite() && dimTimeConstantMs > 0.0) {
            "dimTimeConstantMs must be > 0"
        }
    }
}

/** Observable snapshot of the Aura electrochromic and brightness state. */
data class AmbientLuxState(
    val mode: AmbientLuxMode = AmbientLuxMode.AR_WALKING_SAFE,
    val ambientLux: Double = 10.0,
    val electrochromicLevel: Int = 0,
    val oledBrightnessNits: Float = 40f,
    val targetElectrochromicLevel: Int = 0,
    val targetOledBrightnessNits: Float = 40f,
    val pendingElectrochromicLevel: Int? = null,
    val pendingDwellMs: Long = 0L,
    val isManualOverride: Boolean = false,
    val timestampMillis: Long = 0L,
) {
    /** Perceptual log-lux position of the latest ambient sample. */
    val normalizedLogLux: Double
        get() = LuxDimmingPolicy.normalizedLogLux(ambientLux)

    /** Estimated contrast ratio of the currently driven brightness and dimming. */
    val estimatedContrastRatio: Double
        get() = LuxDimmingPolicy.contrastRatio(
            ambientLux = ambientLux,
            electrochromicLevel = electrochromicLevel,
            oledBrightnessNits = oledBrightnessNits,
        )

    /** True while a hysteresis-qualified level step is waiting out its dwell. */
    val isLevelTransitionPending: Boolean
        get() = pendingElectrochromicLevel != null
}

/**
 * Automatic ambient-lux dimmer for XREAL Aura's 5-level electrochromic lens
 * stack and 1 050-nit Micro-OLED panel.
 *
 * - Raw optical targets come from [LuxDimmingPolicy].
 * - Electrochromic level steps require a +/-25% lux hysteresis margin AND a
 *   1.2 s continuous dwell, so passing clouds or ceiling lights never flicker
 *   the lenses.
 * - OLED nits ramp exponentially with separate brightening / dimming time
 *   constants to match human pupil adaptation.
 * - A manual override (voice or puck) is held until [resumeAuto] or a real mode
 *   change. Mode changes and [resumeAuto] immediately clamp the lens level into
 *   the newly active mode's safe range.
 */
class AmbientLuxDimmerEngine(
    initialMode: AmbientLuxMode = AmbientLuxMode.AR_WALKING_SAFE,
    initialLux: Double = 10.0,
    private val config: LuxDimmerConfig = LuxDimmerConfig(),
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val initialSanitizedLux: Double = LuxDimmingPolicy.sanitizeLux(initialLux)
    private val initialTarget: LuxDimmingTarget =
        LuxDimmingPolicy.rawTarget(initialMode, initialSanitizedLux)

    private val _state: MutableStateFlow<AmbientLuxState> = MutableStateFlow(
        AmbientLuxState(
            mode = initialMode,
            ambientLux = initialSanitizedLux,
            electrochromicLevel = initialTarget.electrochromicLevel,
            oledBrightnessNits = initialTarget.oledBrightnessNits,
            targetElectrochromicLevel = initialTarget.electrochromicLevel,
            targetOledBrightnessNits = initialTarget.oledBrightnessNits,
            pendingElectrochromicLevel = null,
            pendingDwellMs = 0L,
            isManualOverride = false,
            timestampMillis = 0L,
        ),
    )

    val state: StateFlow<AmbientLuxState> = _state.asStateFlow()

    /** Convenience synchronous snapshot of [state]. */
    val currentState: AmbientLuxState
        get() = _state.value

    private var overrideLevel: Int? = null
    private var overrideNits: Float? = null
    private var pendingLevel: Int? = null
    private var pendingSinceMs: Long = 0L
    private var lastTimestampMillis: Long? = null

    private data class TimeStep(
        val timestampMillis: Long,
        val deltaMs: Long,
    )

    private fun resolveTime(rawTimestampMillis: Long): TimeStep {
        val previous = lastTimestampMillis
        val monotonicTs = if (previous == null) {
            rawTimestampMillis
        } else {
            maxOf(previous, rawTimestampMillis)
        }
        val delta = if (previous == null) 0L else monotonicTs - previous
        lastTimestampMillis = monotonicTs
        return TimeStep(timestampMillis = monotonicTs, deltaMs = delta)
    }

    /**
     * Ingests an ambient illuminance sample (lux) at [timestampMillis] and
     * advances dwell and brightness-ramp state. Invalid values are sanitised
     * into `0.1..100 000` lux.
     */
    fun onAmbientLuxSample(
        ambientLux: Double,
        timestampMillis: Long = clockMillis(),
    ): AmbientLuxState {
        val lux = LuxDimmingPolicy.sanitizeLux(ambientLux)
        val previous = _state.value
        val time = resolveTime(timestampMillis)
        val override = overrideLevel
        val next = if (override != null) {
            stepManualOverride(previous, lux, time, override, overrideNits)
        } else {
            stepAuto(previous, lux, time)
        }
        _state.value = next
        return next
    }

    /** Alias for [onAmbientLuxSample]. */
    fun updateAmbientLux(
        ambientLux: Double,
        timestampMillis: Long = clockMillis(),
    ): AmbientLuxState = onAmbientLuxSample(ambientLux, timestampMillis)

    /**
     * Advances time without a new sensor reading: continues the OLED ramp and,
     * when the current ambient sample still qualifies, completes pending dwell.
     */
    fun tick(timestampMillis: Long = clockMillis()): AmbientLuxState =
        onAmbientLuxSample(_state.value.ambientLux, timestampMillis)

    /**
     * Switches operating mode. A real mode change clears any manual override,
     * resets hysteresis, and clamps the electrochromic level immediately into
     * the new mode's range while OLED nits ramp smoothly toward the new curve.
     */
    fun setMode(
        mode: AmbientLuxMode,
        timestampMillis: Long = clockMillis(),
    ): AmbientLuxState {
        val previous = _state.value
        if (mode == previous.mode) return previous

        val time = resolveTime(timestampMillis)
        overrideLevel = null
        overrideNits = null
        pendingLevel = null
        pendingSinceMs = 0L
        val target = LuxDimmingPolicy.rawTarget(mode, previous.ambientLux)
        val rampedNits = rampNits(
            current = previous.oledBrightnessNits,
            target = target.oledBrightnessNits,
            deltaMs = time.deltaMs,
        )
        val next = AmbientLuxState(
            mode = mode,
            ambientLux = previous.ambientLux,
            electrochromicLevel = target.electrochromicLevel,
            oledBrightnessNits = rampedNits,
            targetElectrochromicLevel = target.electrochromicLevel,
            targetOledBrightnessNits = target.oledBrightnessNits,
            pendingElectrochromicLevel = null,
            pendingDwellMs = 0L,
            isManualOverride = false,
            timestampMillis = time.timestampMillis,
        )
        _state.value = next
        return next
    }

    /**
     * Holds a manual dimming level (0..5) from voice or puck control. When
     * [oledBrightnessNits] is omitted, the mode's nominal brightness for that
     * level is used. The override persists until [resumeAuto] or a mode change.
     */
    fun manualOverride(
        electrochromicLevel: Int,
        oledBrightnessNits: Float? = null,
        timestampMillis: Long = clockMillis(),
    ): AmbientLuxState {
        val previous = _state.value
        val time = resolveTime(timestampMillis)
        val level = electrochromicLevel.coerceIn(
            LuxDimmingPolicy.MIN_ELECTROCHROMIC_LEVEL,
            LuxDimmingPolicy.MAX_ELECTROCHROMIC_LEVEL,
        )
        val targetNits = resolveManualNits(previous.mode, level, oledBrightnessNits)
        overrideLevel = level
        overrideNits = targetNits
        pendingLevel = null
        pendingSinceMs = 0L
        val rampedNits = rampNits(
            current = previous.oledBrightnessNits,
            target = targetNits,
            deltaMs = time.deltaMs,
        )
        val next = AmbientLuxState(
            mode = previous.mode,
            ambientLux = previous.ambientLux,
            electrochromicLevel = level,
            oledBrightnessNits = rampedNits,
            targetElectrochromicLevel = level,
            targetOledBrightnessNits = targetNits,
            pendingElectrochromicLevel = null,
            pendingDwellMs = 0L,
            isManualOverride = true,
            timestampMillis = time.timestampMillis,
        )
        _state.value = next
        return next
    }

    /** Alias for [manualOverride]. */
    fun requestManualOverride(
        electrochromicLevel: Int,
        oledBrightnessNits: Float? = null,
        timestampMillis: Long = clockMillis(),
    ): AmbientLuxState = manualOverride(electrochromicLevel, oledBrightnessNits, timestampMillis)

    /**
     * Releases a manual override and resumes automatic control. The current
     * ambient reading is evaluated immediately and the lens level clamps into
     * the active mode's range; subsequent changes still obey hysteresis/dwell.
     */
    fun resumeAuto(timestampMillis: Long = clockMillis()): AmbientLuxState {
        val previous = _state.value
        val time = resolveTime(timestampMillis)
        overrideLevel = null
        overrideNits = null
        pendingLevel = null
        pendingSinceMs = 0L
        val target = LuxDimmingPolicy.rawTarget(previous.mode, previous.ambientLux)
        val rampedNits = rampNits(
            current = previous.oledBrightnessNits,
            target = target.oledBrightnessNits,
            deltaMs = time.deltaMs,
        )
        val next = AmbientLuxState(
            mode = previous.mode,
            ambientLux = previous.ambientLux,
            electrochromicLevel = target.electrochromicLevel,
            oledBrightnessNits = rampedNits,
            targetElectrochromicLevel = target.electrochromicLevel,
            targetOledBrightnessNits = target.oledBrightnessNits,
            pendingElectrochromicLevel = null,
            pendingDwellMs = 0L,
            isManualOverride = false,
            timestampMillis = time.timestampMillis,
        )
        _state.value = next
        return next
    }

    private fun stepManualOverride(
        previous: AmbientLuxState,
        lux: Double,
        time: TimeStep,
        level: Int,
        explicitNits: Float?,
    ): AmbientLuxState {
        val targetNits = explicitNits
            ?: LuxDimmingPolicy.nominalNitsForLevel(previous.mode, level)
        val rampedNits = rampNits(
            current = previous.oledBrightnessNits,
            target = targetNits,
            deltaMs = time.deltaMs,
        )
        return AmbientLuxState(
            mode = previous.mode,
            ambientLux = lux,
            electrochromicLevel = level,
            oledBrightnessNits = rampedNits,
            targetElectrochromicLevel = level,
            targetOledBrightnessNits = targetNits,
            pendingElectrochromicLevel = null,
            pendingDwellMs = 0L,
            isManualOverride = true,
            timestampMillis = time.timestampMillis,
        )
    }

    private fun stepAuto(
        previous: AmbientLuxState,
        lux: Double,
        time: TimeStep,
    ): AmbientLuxState {
        val rawTarget = LuxDimmingPolicy.rawTarget(previous.mode, lux)
        val currentLevel = previous.electrochromicLevel
        val candidateLevel = rawTarget.electrochromicLevel

        var committedLevel = currentLevel
        var pending = pendingLevel
        var pendingSince = pendingSinceMs
        var pendingDwellMs = 0L

        if (candidateLevel == currentLevel) {
            pending = null
            pendingSince = 0L
            pendingDwellMs = 0L
        } else if (!qualifiesWithHysteresis(
                mode = previous.mode,
                currentLevel = currentLevel,
                candidateLevel = candidateLevel,
                lux = lux,
            )
        ) {
            pending = null
            pendingSince = 0L
            pendingDwellMs = 0L
        } else {
            if (pending != candidateLevel) {
                pending = candidateLevel
                pendingSince = time.timestampMillis
                pendingDwellMs = 0L
            } else {
                pendingDwellMs = (time.timestampMillis - pendingSince).coerceAtLeast(0L)
            }
            if (pendingDwellMs >= config.levelDwellMs) {
                committedLevel = candidateLevel
                pending = null
                pendingSince = 0L
                pendingDwellMs = 0L
            }
        }

        pendingLevel = pending
        pendingSinceMs = pendingSince

        val targetNits = rawTarget.oledBrightnessNits
        val rampedNits = rampNits(
            current = previous.oledBrightnessNits,
            target = targetNits,
            deltaMs = time.deltaMs,
        )

        return AmbientLuxState(
            mode = previous.mode,
            ambientLux = lux,
            electrochromicLevel = committedLevel,
            oledBrightnessNits = rampedNits,
            targetElectrochromicLevel = rawTarget.electrochromicLevel,
            targetOledBrightnessNits = targetNits,
            pendingElectrochromicLevel = pending,
            pendingDwellMs = pendingDwellMs,
            isManualOverride = false,
            timestampMillis = time.timestampMillis,
        )
    }

    private fun qualifiesWithHysteresis(
        mode: AmbientLuxMode,
        currentLevel: Int,
        candidateLevel: Int,
        lux: Double,
    ): Boolean = if (candidateLevel > currentLevel) {
        val boundary = LuxDimmingPolicy.entryThresholdLux(mode, candidateLevel)
        lux >= boundary * (1.0 + config.hysteresisFraction)
    } else {
        val boundary = LuxDimmingPolicy.downwardExitThresholdLux(mode, candidateLevel)
        lux <= boundary * (1.0 - config.hysteresisFraction)
    }

    private fun resolveManualNits(
        mode: AmbientLuxMode,
        level: Int,
        requestedNits: Float?,
    ): Float {
        if (requestedNits != null && requestedNits.isFinite()) {
            return requestedNits.coerceIn(
                LuxDimmingPolicy.MIN_OLED_NITS,
                LuxDimmingPolicy.MAX_OLED_NITS,
            )
        }
        return LuxDimmingPolicy.nominalNitsForLevel(mode, level)
    }

    private fun rampNits(
        current: Float,
        target: Float,
        deltaMs: Long,
    ): Float {
        val safeCurrent = if (current.isFinite()) {
            current.coerceIn(LuxDimmingPolicy.MIN_OLED_NITS, LuxDimmingPolicy.MAX_OLED_NITS)
        } else {
            target.coerceIn(LuxDimmingPolicy.MIN_OLED_NITS, LuxDimmingPolicy.MAX_OLED_NITS)
        }
        val safeTarget = target.coerceIn(
            LuxDimmingPolicy.MIN_OLED_NITS,
            LuxDimmingPolicy.MAX_OLED_NITS,
        )
        if (safeCurrent == safeTarget) return safeTarget
        if (deltaMs <= 0L) return safeCurrent

        val tau = if (safeTarget > safeCurrent) {
            config.brightenTimeConstantMs
        } else {
            config.dimTimeConstantMs
        }
        val alpha = 1.0 - exp(-deltaMs.toDouble() / tau)
        val next = safeCurrent + (safeTarget - safeCurrent) * alpha.toFloat()
        if (kotlin.math.abs(safeTarget - next) < 0.01f) return safeTarget
        return next.coerceIn(LuxDimmingPolicy.MIN_OLED_NITS, LuxDimmingPolicy.MAX_OLED_NITS)
    }
}

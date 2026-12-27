package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** Semantic Compute Puck haptic cues synthesised by [PuckHapticFeedbackEngine]. */
enum class HapticPattern(
    val displayName: String,
    val isSafetyCue: Boolean,
    val segments: List<HapticSegment>,
) {
    /** Crisp two-part confirmation after a pinch gesture resolves. */
    PINCH_CONFIRM(
        displayName = "Pinch Confirm",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 16, amplitude = 220, frequencyHz = 190),
            HapticSegment(durationMs = 12, amplitude = 150, frequencyHz = 170),
        ),
    ),

    /** Firm snap feedback when a spatial window docks or closes. */
    WINDOW_SNAP(
        displayName = "Window Snap",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 22, amplitude = 245, frequencyHz = 165),
            HapticSegment(durationMs = 10, amplitude = 120, frequencyHz = 145),
        ),
    ),

    /** Very light tick for electrochromic dimmer level steps. */
    DIMMER_TICK(
        displayName = "Dimmer Tick",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 8, amplitude = 110, frequencyHz = 200),
        ),
    ),

    /** Short crisp detent as the radial menu crosses an item boundary. */
    RADIAL_DETENT(
        displayName = "Radial Detent",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 10, amplitude = 150, frequencyHz = 180),
        ),
    ),

    /** Rising two-stage wake cue when voice capture begins. */
    VOICE_WAKE(
        displayName = "Voice Wake",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 24, amplitude = 140, frequencyHz = 155),
            HapticSegment(durationMs = 32, amplitude = 215, frequencyHz = 185),
        ),
    ),

    /** Strong double safety bump; the only cue allowed through DND when configured. */
    BOUNDARY_BUMP(
        displayName = "Boundary Bump",
        isSafetyCue = true,
        segments = segmentsOf(
            HapticSegment(durationMs = 24, amplitude = 240, frequencyHz = 140),
            HapticSegment(durationMs = 18, amplitude = 0, frequencyHz = 140),
            HapticSegment(durationMs = 24, amplitude = 240, frequencyHz = 140),
        ),
    ),

    /** Two sharp taps separated by a rest for invalid input or failed actions. */
    ERROR_DOUBLE_TAP(
        displayName = "Error Double Tap",
        isSafetyCue = false,
        segments = segmentsOf(
            HapticSegment(durationMs = 26, amplitude = 250, frequencyHz = 195),
            HapticSegment(durationMs = 34, amplitude = 0, frequencyHz = 195),
            HapticSegment(durationMs = 26, amplitude = 250, frequencyHz = 195),
        ),
    ),
    ;

    /** Total waveform length in milliseconds, including silent gaps. */
    val totalDurationMs: Int get() = segments.sumOf { it.durationMs }

    /** Largest raw amplitude in this waveform (`0..255`). */
    val peakAmplitude: Int get() = segments.maxOf { it.amplitude }

    /** Number of segments that actually drive the LRA (excludes silent gaps). */
    val activePulseCount: Int get() = segments.count { it.amplitude > 0 }
}

/** Alias kept for callers that prefer an explicit Compute Puck prefix. */
typealias PuckHapticPattern = HapticPattern

/**
 * One timed drive segment for the Compute Puck's linear resonant actuator (LRA).
 *
 * @property durationMs segment length in milliseconds; always positive.
 * @property amplitude LRA drive level `0..255`; `0` encodes a silent rest gap.
 * @property frequencyHz drive frequency in Hz, kept near the LRA resonance band.
 */
data class HapticSegment(
    val durationMs: Int,
    val amplitude: Int,
    val frequencyHz: Int,
) {
    /** True when this segment is a silent rest between active pulses. */
    val isGap: Boolean get() = amplitude == 0
}

/** Outcome of asking [PuckHapticFeedbackEngine] to play a cue. */
enum class HapticCueStatus {
    /** Cue passed DND, intensity and cooldown checks and was scheduled on the LRA. */
    EMITTED,

    /** Do Not Disturb suppressed a non-safety cue (or a safety cue when disallowed). */
    SUPPRESSED_DND,

    /** LRA is still inside the minimum inter-pulse recovery window. */
    SUPPRESSED_COOLDOWN,

    /** Intensity scaling rounded every active segment down to zero. */
    SUPPRESSED_SILENT,
    ;

    val isSuppressed: Boolean get() = this != EMITTED
}

/** Result of a single [PuckHapticFeedbackEngine.play] call. */
data class HapticCue(
    val pattern: HapticPattern,
    /** Scaled segments ready for the LRA driver; empty when suppressed. */
    val segments: List<HapticSegment>,
    val totalDurationMs: Int = segments.sumOf { it.durationMs },
    /** Combined intensity x battery-saver amplitude factor (`0..1`). */
    val amplitudeScale: Float = 1f,
    val batterySaverActive: Boolean = false,
    val status: HapticCueStatus = HapticCueStatus.EMITTED,
) {
    val emitted: Boolean get() = status == HapticCueStatus.EMITTED
    val suppressed: Boolean get() = !emitted
}

/** Observable user/system preferences that shape LRA output. */
data class PuckHapticState(
    /** User intensity preference in `0..1`. */
    val intensity: Float = PuckHapticFeedbackEngine.DEFAULT_INTENSITY,
    /** Battery state of charge in percent (`0..100`). */
    val batteryPercent: Float = 100f,
    /** Do Not Disturb active: suppresses cues except configured safety cues. */
    val dndEnabled: Boolean = false,
    /** Whether [HapticPattern.BOUNDARY_BUMP] may still fire while DND is active. */
    val allowBoundaryBumpInDnd: Boolean = true,
) {
    /** Battery saver amplitude throttle engages strictly below 15 % charge. */
    val batterySaverActive: Boolean
        get() = !batteryPercent.isNaN() &&
            batteryPercent < PuckHapticFeedbackEngine.BATTERY_SAVER_THRESHOLD_PERCENT

    /** Final multiplicative amplitude factor applied to raw segment amplitudes. */
    val amplitudeScale: Float
        get() {
            val safeIntensity = if (intensity.isNaN()) 0f else intensity.coerceIn(0f, 1f)
            return safeIntensity *
                if (batterySaverActive) PuckHapticFeedbackEngine.BATTERY_SAVER_AMPLITUDE_SCALE else 1f
        }
}

/**
 * Waveform synthesiser and LRA scheduler for the XREAL Aura Compute Puck.
 *
 * Every [HapticPattern] is synthesised as a contiguous sequence of timed
 * [HapticSegment]s `(durationMs, amplitude 0..255, frequencyHz)` tuned to the
 * puck's linear resonant actuator. Before a cue is allowed to reach the driver
 * the engine applies, in order:
 *
 *  1. **Do Not Disturb** — all cues are suppressed while DND is active, except
 *     [HapticPattern.BOUNDARY_BUMP] when [PuckHapticState.allowBoundaryBumpInDnd]
 *     is enabled.
 *  2. **Intensity scaling** — amplitudes are multiplied by the user's `0..1`
 *     intensity preference and rounded to the nearest integer DAC step.
 *  3. **Battery-saver throttle** — strictly below 15 % battery, amplitudes are
 *     additionally scaled by [BATTERY_SAVER_AMPLITUDE_SCALE] (`0.60`). Timing and
 *     frequency are never altered so the LRA stays on resonance.
 *  4. **Inter-pulse cooldown** — after an emitted cue ends, the next cue cannot
 *     start until [minInterPulseCooldownMs] of silence has elapsed, preventing
 *     overlapping pulse trains from saturating the LRA into an audible buzz.
 *
 * The engine is deterministic: callers pass `nowMillis` and receive a
 * [HapticCue] whose `segments` are empty unless `status == EMITTED`.
 */
class PuckHapticFeedbackEngine(
    initialIntensity: Float = DEFAULT_INTENSITY,
    initialBatteryPercent: Float = 100f,
    initialDndEnabled: Boolean = false,
    allowBoundaryBumpInDnd: Boolean = true,
    /** Minimum silence between the end of one emitted cue and the start of the next. */
    val minInterPulseCooldownMs: Long = DEFAULT_MIN_INTER_PULSE_COOLDOWN_MS,
) {
    init {
        require(minInterPulseCooldownMs >= 0L) {
            "minInterPulseCooldownMs must be >= 0, was $minInterPulseCooldownMs"
        }
    }

    private val _state = MutableStateFlow(
        PuckHapticState(
            intensity = sanitizeUnit(initialIntensity),
            batteryPercent = sanitizeBatteryPercent(initialBatteryPercent),
            dndEnabled = initialDndEnabled,
            allowBoundaryBumpInDnd = allowBoundaryBumpInDnd,
        ),
    )
    val state: StateFlow<PuckHapticState> = _state

    val intensity: Float get() = _state.value.intensity

    val batteryPercent: Float get() = _state.value.batteryPercent

    val dndEnabled: Boolean get() = _state.value.dndEnabled

    val allowBoundaryBumpInDnd: Boolean get() = _state.value.allowBoundaryBumpInDnd

    /** True when battery charge is strictly below 15 %. */
    val batterySaverActive: Boolean get() = _state.value.batterySaverActive

    /** Combined intensity x battery-saver factor currently applied to amplitudes. */
    val amplitudeScale: Float get() = _state.value.amplitudeScale

    /**
     * End timestamp of the last emitted cue, or `null` if no cue has been emitted
     * since construction / [reset]. Used to enforce the inter-pulse cooldown.
     */
    var lastCueEndMillis: Long? = null
        private set

    /** Sets the user intensity preference, clamped to `0..1`. NaN becomes `0`. */
    fun setIntensity(value: Float): Float {
        val sanitized = sanitizeUnit(value)
        _state.value = _state.value.copy(intensity = sanitized)
        return sanitized
    }

    /** Sets battery state of charge in percent, clamped to `0..100`. NaN becomes `0`. */
    fun setBatteryPercent(percent: Float): Float {
        val sanitized = sanitizeBatteryPercent(percent)
        _state.value = _state.value.copy(batteryPercent = sanitized)
        return sanitized
    }

    /** Enables or disables Do Not Disturb cue suppression. */
    fun setDndEnabled(enabled: Boolean): Boolean {
        _state.value = _state.value.copy(dndEnabled = enabled)
        return enabled
    }

    /** Controls whether [HapticPattern.BOUNDARY_BUMP] bypasses DND suppression. */
    fun setAllowBoundaryBumpInDnd(allowed: Boolean): Boolean {
        _state.value = _state.value.copy(allowBoundaryBumpInDnd = allowed)
        return allowed
    }

    /** Updates the DND flag and safety-cue override together. */
    fun configureDnd(enabled: Boolean, allowBoundaryBump: Boolean = _state.value.allowBoundaryBumpInDnd) {
        _state.value = _state.value.copy(
            dndEnabled = enabled,
            allowBoundaryBumpInDnd = allowBoundaryBump,
        )
    }

    /** Raw, unscaled waveform for [pattern] as defined by its [HapticSegment] table. */
    fun waveform(pattern: HapticPattern): List<HapticSegment> = pattern.segments

    /**
     * Pure amplitude-scaled preview of [pattern] under the current intensity and
     * battery level. Ignores DND and cooldown, and never advances cooldown state.
     */
    fun scaledSegments(pattern: HapticPattern): List<HapticSegment> =
        scaleSegments(pattern.segments, _state.value.amplitudeScale)

    /**
     * Milliseconds remaining before the LRA may emit another cue at [nowMillis].
     * Returns `0` when no cue has been emitted or the cooldown has elapsed.
     */
    fun cooldownRemainingMillis(nowMillis: Long): Long {
        val lastEnd = lastCueEndMillis ?: return 0L
        val deadline = saturatedAdd(lastEnd, minInterPulseCooldownMs)
        if (nowMillis >= deadline) return 0L
        val remaining = deadline - nowMillis
        return if (remaining < 0L) Long.MAX_VALUE else remaining
    }

    /**
     * Attempts to emit [pattern] starting at [nowMillis].
     *
     * Only successful (`EMITTED`) calls update [lastCueEndMillis]; suppressed
     * calls leave the cooldown untouched. Precedence is DND -> silence ->
     * cooldown so an active DND state is always reported as [HapticCueStatus.SUPPRESSED_DND].
     */
    fun play(pattern: HapticPattern, nowMillis: Long): HapticCue {
        val snapshot = _state.value
        val scale = snapshot.amplitudeScale
        val saverActive = snapshot.batterySaverActive

        if (snapshot.dndEnabled && !(pattern.isSafetyCue && snapshot.allowBoundaryBumpInDnd)) {
            return HapticCue(
                pattern = pattern,
                segments = emptyList(),
                totalDurationMs = 0,
                amplitudeScale = scale,
                batterySaverActive = saverActive,
                status = HapticCueStatus.SUPPRESSED_DND,
            )
        }

        val scaled = scaleSegments(pattern.segments, scale)
        if (scaled.none { it.amplitude > 0 }) {
            return HapticCue(
                pattern = pattern,
                segments = emptyList(),
                totalDurationMs = 0,
                amplitudeScale = scale,
                batterySaverActive = saverActive,
                status = HapticCueStatus.SUPPRESSED_SILENT,
            )
        }

        val lastEnd = lastCueEndMillis
        if (lastEnd != null && isWithinCooldown(nowMillis, lastEnd)) {
            return HapticCue(
                pattern = pattern,
                segments = emptyList(),
                totalDurationMs = 0,
                amplitudeScale = scale,
                batterySaverActive = saverActive,
                status = HapticCueStatus.SUPPRESSED_COOLDOWN,
            )
        }

        val totalDuration = pattern.totalDurationMs
        lastCueEndMillis = saturatedAdd(nowMillis, totalDuration.toLong())
        return HapticCue(
            pattern = pattern,
            segments = scaled,
            totalDurationMs = totalDuration,
            amplitudeScale = scale,
            batterySaverActive = saverActive,
            status = HapticCueStatus.EMITTED,
        )
    }

    /** Clears LRA cooldown history while keeping all user/system preferences. */
    fun reset() {
        lastCueEndMillis = null
    }

    private fun isWithinCooldown(nowMillis: Long, lastEndMillis: Long): Boolean {
        if (nowMillis < lastEndMillis) return true
        val deadline = saturatedAdd(lastEndMillis, minInterPulseCooldownMs)
        return nowMillis < deadline
    }

    private fun scaleSegments(source: List<HapticSegment>, scale: Float): List<HapticSegment> {
        val safeScale = if (scale.isNaN()) 0f else scale.coerceIn(0f, 1f)
        return source.map { segment ->
            val amplitude = if (segment.amplitude <= 0) {
                0
            } else {
                (segment.amplitude * safeScale).roundToInt().coerceIn(AMPLITUDE_MIN, AMPLITUDE_MAX)
            }
            segment.copy(amplitude = amplitude)
        }
    }

    companion object {
        const val AMPLITUDE_MIN: Int = 0
        const val AMPLITUDE_MAX: Int = 255

        /** LRA drive band supported by the Compute Puck actuator driver. */
        const val MIN_FREQUENCY_HZ: Int = 100
        const val MAX_FREQUENCY_HZ: Int = 250
        const val RESONANT_FREQUENCY_HZ: Int = 175

        /** Battery saver throttle engages strictly below this charge percentage. */
        const val BATTERY_SAVER_THRESHOLD_PERCENT: Float = 15f

        /** Extra amplitude multiplier applied while battery saver is active. */
        const val BATTERY_SAVER_AMPLITUDE_SCALE: Float = 0.60f

        const val DEFAULT_INTENSITY: Float = 1f
        const val DEFAULT_MIN_INTER_PULSE_COOLDOWN_MS: Long = 50L

        private fun sanitizeUnit(value: Float): Float =
            if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

        private fun sanitizeBatteryPercent(value: Float): Float =
            if (value.isNaN()) 0f else value.coerceIn(0f, 100f)

        private fun saturatedAdd(base: Long, delta: Long): Long =
            if (delta > 0L && base > Long.MAX_VALUE - delta) Long.MAX_VALUE else base + delta
    }
}

private fun segmentsOf(vararg segments: HapticSegment): List<HapticSegment> {
    require(segments.isNotEmpty()) { "Haptic pattern must declare at least one segment" }
    segments.forEach { segment ->
        require(segment.durationMs > 0) {
            "Haptic segment durationMs must be positive, was ${segment.durationMs}"
        }
        require(segment.amplitude in PuckHapticFeedbackEngine.AMPLITUDE_MIN..PuckHapticFeedbackEngine.AMPLITUDE_MAX) {
            "Haptic segment amplitude must be in 0..255, was ${segment.amplitude}"
        }
        require(segment.frequencyHz in PuckHapticFeedbackEngine.MIN_FREQUENCY_HZ..PuckHapticFeedbackEngine.MAX_FREQUENCY_HZ) {
            "Haptic segment frequencyHz must be in LRA band, was ${segment.frequencyHz}"
        }
    }
    return segments.toList()
}

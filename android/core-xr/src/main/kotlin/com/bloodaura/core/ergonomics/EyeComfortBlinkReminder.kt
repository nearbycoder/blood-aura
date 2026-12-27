package com.bloodaura.core.ergonomics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Local-time lighting phase used by the circadian warmth curve.
 */
@Serializable
enum class CircadianPhase {
    /** Full cool-white productivity lighting (`06:00`–`18:00`). */
    DAYTIME,

    /** Warm transitional lighting (`18:00`–`22:00`). */
    EVENING,

    /** Melatonin-friendly amber lighting (`22:00`–`06:00`). */
    LATE_NIGHT,
}

/** Category of an unobtrusive peripheral eye-comfort cue. */
@Serializable
enum class EyeComfortCueKind {
    /** Time for the 20-20-20 distant-focus rest (20 seconds at 20 feet). */
    REST_20_20_20,

    /** Panels are being held closer than the comfortable near-plane limit. */
    VERGENCE_STRAIN,

    /** Blink rate has dropped below the healthy threshold for too long. */
    LOW_BLINK_RATE,
}

/**
 * One peripheral eye-comfort cue rendered at the edge of the wearer's field of
 * view. Cues are intentionally low-intensity and peripheral-only so they never
 * pull focus away from the active workspace or break cinema immersion.
 */
@Serializable
data class EyeComfortCue(
    val kind: EyeComfortCueKind,
    val message: String,
    val triggeredAtMs: Long,
    /** Normalized brightness/intensity in `(0, 1]`; kept low for subtlety. */
    val intensity: Float,
    /** Always true for eye-comfort cues; they never take focus. */
    val peripheralOnly: Boolean = true,
)

/** One timestamped sample of the wearer's visual environment. */
data class EyeComfortSample(
    /** Monotonic timestamp in milliseconds. */
    val timestampMs: Long,
    /** Number of blinks observed since the previous sample. */
    val blinkCount: Int = 0,
    /** Distance to the nearest visible panel plane, in meters. */
    val nearestPanelDistanceMeters: Float = 2.0f,
    /** Gaze focal distance in meters; defaults to the nearest panel distance. */
    val focusDistanceMeters: Float? = null,
    /** Local wall-clock time expressed as minutes since midnight (`0..1439`). */
    val minuteOfDay: Int = 12 * 60,
)

/** Tunable eye-comfort limits and response curves. */
data class EyeComfortConfig(
    /** Panels closer than this distance (meters) add vergence strain. */
    val nearPlaneComfortDistanceMeters: Float = 1.0f,
    /** Instantaneous vergence score (0..100) considered strained. */
    val vergenceScoreThreshold: Float = 20f,
    /** How long strain must be sustained before a vergence cue is raised. */
    val vergenceGraceMs: Long = 30_000L,
    /** Accumulated vergence load gained per second at a full 100 score. */
    val vergenceLoadGainPerSecond: Float = 1f / 300f,
    /** Accumulated vergence load recovered per second at comfortable range. */
    val vergenceLoadRecoveryPerSecond: Float = 1f / 600f,
    /** Rolling window over which blink rate is measured. */
    val blinkWindowMs: Long = 60_000L,
    /** Minimum elapsed observation time before blink rate is trusted. */
    val minBlinkEvaluationMs: Long = 15_000L,
    /** Blink rate below this (blinks per minute) counts as low blinking. */
    val lowBlinkRatePerMinute: Float = 12f,
    /** How long a low blink rate must persist before a cue is raised. */
    val lowBlinkGraceMs: Long = 15_000L,
    /** 20-20-20 cadence: continuous visual work between rest reminders. */
    val restIntervalMs: Long = 20 * 60_000L,
    /** 20-20-20 rest duration looking into the distance. */
    val restDurationMs: Long = 20_000L,
    /** Gaze distance (meters) that counts as distant focus (20 ft ≈ 6 m). */
    val distantFocusThresholdMeters: Float = 6.0f,
    /** A sample gap longer than this means the headset was doffed. */
    val inactivityResetMs: Long = 60_000L,
    /** How long a raised comfort cue stays on screen. */
    val cueDurationMs: Long = 6_000L,
    /** Minimum spacing between repeated cues of the same kind. */
    val cueCooldownMs: Long = 60_000L,
    /** Automatically pause comfort cues during IMAX Cinema blackout. */
    val pauseCuesInCinemaBlackout: Boolean = true,
)

/** Full eye-comfort state, safe to serialize into session telemetry. */
@Serializable
data class EyeComfortReport(
    val timestampMs: Long = 0L,
    /** Continuous headset wearing time since the last doff/reset. */
    val continuousWearingMs: Long = 0L,
    /** Sanitized nearest panel distance in meters. */
    val nearPanelDistanceMeters: Float = 2.0f,
    /** Instantaneous near-plane vergence strain score in `[0, 100]`. */
    val vergenceStrainScore: Float = 0f,
    /** Integrative vergence strain load in `[0, 1]`. */
    val accumulatedVergenceStrain: Float = 0f,
    /** Rolling blink rate in blinks per minute, or null until enough data. */
    val lowBlinkRatePerMinute: Float? = null,
    /** Blinks counted inside the rolling blink window. */
    val blinksInWindow: Int = 0,
    /** Continuous time the blink rate has stayed below the threshold. */
    val lowBlinkSustainedMs: Long = 0L,
    /** Time until the next 20-20-20 rest is due (0 while a rest is active). */
    val restDueInMs: Long = 20 * 60_000L,
    /** True while a 20-20-20 distant-focus rest is pending. */
    val restActive: Boolean = false,
    /** Distant-focus time still required to finish the active rest. */
    val restRemainingMs: Long = 0L,
    /** Distant-focus time accumulated in the active rest. */
    val restDistantFocusMs: Long = 0L,
    /** Number of 20-20-20 rests completed since [EyeComfortBlinkReminder.reset]. */
    val restsCompleted: Int = 0,
    /** Current circadian phase derived from local time of day. */
    val circadianPhase: CircadianPhase = CircadianPhase.DAYTIME,
    /** Suggested display warmth in Kelvin (`6500 → 4200 → 3400`). */
    val colorTemperatureKelvin: Int = 6500,
    /** Currently visible cue, or null when none is shown / cues are paused. */
    val activeCue: EyeComfortCue? = null,
    /** True while cues are suppressed by IMAX Cinema blackout. */
    val cuesPaused: Boolean = false,
    /** True when the wearer is in IMAX Cinema blackout. */
    val cinemaBlackoutActive: Boolean = false,
    /** True when the wearer explicitly opted into cues during blackout. */
    val cinemaBlackoutOverride: Boolean = false,
)

/**
 * Eye-comfort and blink reminder for long Blood Aura sessions.
 *
 * Feed samples into [process] and observe [report]. The reminder tracks:
 *  - continuous wearing time with automatic doff detection,
 *  - near-plane vergence strain for panels held closer than `1.0m`,
 *  - rolling blink rate and low-blink reminders,
 *  - the 20-20-20 distant-focus rest cadence (every 20 minutes, look ~20 ft
 *    away for 20 seconds),
 *  - a circadian color-temperature curve (`6500K` daytime → `4200K` evening →
 *    `3400K` late-night).
 *
 * All cues are subtle, peripheral-only [EyeComfortCue]s. During IMAX Cinema
 * blackout they pause automatically (hidden and suppressed) unless the wearer
 * enables [setCinemaBlackoutOverride].
 */
class EyeComfortBlinkReminder(
    private val config: EyeComfortConfig = EyeComfortConfig(),
) {
    private data class BlinkObservation(
        val timestampMs: Long,
        val blinks: Int,
    )

    private val blinkWindow = ArrayDeque<BlinkObservation>()
    private val _report = MutableStateFlow(initialReport())
    private val reportInternal: StateFlow<EyeComfortReport> = _report.asStateFlow()

    /** Current eye-comfort report; updated on every [process] call. */
    val report: StateFlow<EyeComfortReport> get() = reportInternal

    private var sessionStartMs: Long = 0L
    private var lastTimestampMs: Long? = null
    private var continuousWearingMs: Long = 0L
    private var lowBlinkSustainedMs: Long = 0L
    private var vergenceSustainedMs: Long = 0L
    private var accumulatedVergenceStrain: Float = 0f
    private var msSinceRestAnchor: Long = 0L
    private var restActive: Boolean = false
    private var restDistantFocusMs: Long = 0L
    private var restCueFired: Boolean = false
    private var restsCompleted: Int = 0
    private var activeCue: EyeComfortCue? = null
    private var activeCueExpiresAtMs: Long = 0L
    private var lastLowBlinkCueAtMs: Long? = null
    private var lastVergenceCueAtMs: Long? = null
    private var cinemaBlackoutActive: Boolean = false
    private var cinemaBlackoutOverride: Boolean = false
    private var latest: EyeComfortReport = initialReport()

    /**
     * Processes one visual-environment sample and publishes an updated report.
     *
     * Gaps longer than [EyeComfortConfig.inactivityResetMs] are treated as the
     * headset being doffed: wearing timers, blink history, vergence load and
     * rest progress reset instead of penalizing time not wearing the glasses.
     */
    fun process(sample: EyeComfortSample): EyeComfortReport {
        val now = sample.timestampMs
        val previous = lastTimestampMs
        val gap = previous != null && now - previous > config.inactivityResetMs
        if (gap) {
            resetWearingState()
        }
        if (previous == null || gap) {
            sessionStartMs = now
            lastTimestampMs = now
        }
        val dtMs = if (previous == null || gap) {
            0L
        } else {
            (now - previous).coerceAtLeast(0L)
        }
        if (previous != null && !gap && now > previous) {
            lastTimestampMs = now
        }

        val minute = Math.floorMod(sample.minuteOfDay, MINUTES_PER_DAY)
        val phase = circadianPhaseAt(minute)
        val kelvin = colorTemperatureKelvinAt(minute)

        val comfortDistance = config.nearPlaneComfortDistanceMeters
            .takeIf { it.isFinite() && it > 0f } ?: DEFAULT_COMFORT_DISTANCE
        val rawDistance = sample.nearestPanelDistanceMeters
        val nearDistance = if (rawDistance.isFinite()) {
            rawDistance.coerceAtLeast(0f)
        } else {
            comfortDistance
        }
        val score = vergenceScoreFor(nearDistance, comfortDistance)
        val focusDistance = sample.focusDistanceMeters
            ?.takeIf { it.isFinite() }
            ?.coerceAtLeast(0f)
            ?: nearDistance
        val safeBlinks = sample.blinkCount.coerceAtLeast(0)
        val dtSeconds = dtMs / 1_000f

        continuousWearingMs += dtMs

        if (dtMs > 0L) {
            blinkWindow.addLast(BlinkObservation(now, safeBlinks))
        }
        val windowMs = config.blinkWindowMs.coerceAtLeast(1L)
        val cutoff = now - windowMs
        while (blinkWindow.isNotEmpty() && blinkWindow.first().timestampMs <= cutoff) {
            blinkWindow.removeFirst()
        }
        val blinksInWindow = blinkWindow.sumOf { it.blinks }
        val elapsedMs = min(now - sessionStartMs, windowMs).coerceAtLeast(0L)
        val blinkRate = if (elapsedMs >= config.minBlinkEvaluationMs.coerceAtLeast(1L) && elapsedMs > 0L) {
            blinksInWindow * 60_000f / elapsedMs.toFloat()
        } else {
            null
        }

        val lowBlinkNow = blinkRate != null && blinkRate < config.lowBlinkRatePerMinute
        if (lowBlinkNow) {
            lowBlinkSustainedMs += dtMs
        } else {
            lowBlinkSustainedMs = 0L
        }

        val vergenceNow = score >= config.vergenceScoreThreshold
        if (vergenceNow) {
            vergenceSustainedMs += dtMs
        } else {
            vergenceSustainedMs = 0L
        }
        if (dtMs > 0L) {
            if (score > 0f) {
                accumulatedVergenceStrain =
                    (accumulatedVergenceStrain + (score / 100f) * dtSeconds * config.vergenceLoadGainPerSecond)
                        .coerceIn(0f, 1f)
            } else {
                accumulatedVergenceStrain =
                    (accumulatedVergenceStrain - dtSeconds * config.vergenceLoadRecoveryPerSecond)
                        .coerceIn(0f, 1f)
            }
        }

        updateRestCadence(dtMs, focusDistance, now)

        val paused = isPaused()
        if (paused && activeCue != null) {
            // Freeze an existing cue's lifetime while blackout hides it.
            activeCueExpiresAtMs += dtMs
        }
        if (activeCue != null && now >= activeCueExpiresAtMs) {
            activeCue = null
        }
        val lowBlinkDue = lowBlinkNow && lowBlinkSustainedMs >= config.lowBlinkGraceMs
        val vergenceDue = vergenceNow && vergenceSustainedMs >= config.vergenceGraceMs
        when (activeCue?.kind) {
            EyeComfortCueKind.REST_20_20_20 -> if (!restActive) activeCue = null
            EyeComfortCueKind.VERGENCE_STRAIN -> if (!vergenceDue) activeCue = null
            EyeComfortCueKind.LOW_BLINK_RATE -> if (!lowBlinkDue) activeCue = null
            null -> Unit
        }

        if (!paused && activeCue == null) {
            val cooldownMs = config.cueCooldownMs.coerceAtLeast(0L)
            val durationMs = config.cueDurationMs.coerceAtLeast(1L)
            if (restActive && !restCueFired) {
                restCueFired = true
                activeCue = EyeComfortCue(
                    kind = EyeComfortCueKind.REST_20_20_20,
                    message = REST_CUE_MESSAGE,
                    triggeredAtMs = now,
                    intensity = REST_CUE_INTENSITY,
                )
                activeCueExpiresAtMs = now + durationMs
            } else if (vergenceDue && cooldownReady(lastVergenceCueAtMs, now, cooldownMs)) {
                lastVergenceCueAtMs = now
                activeCue = EyeComfortCue(
                    kind = EyeComfortCueKind.VERGENCE_STRAIN,
                    message = VERGENCE_CUE_MESSAGE,
                    triggeredAtMs = now,
                    intensity = VERGENCE_CUE_INTENSITY,
                )
                activeCueExpiresAtMs = now + durationMs
            } else if (lowBlinkDue && cooldownReady(lastLowBlinkCueAtMs, now, cooldownMs)) {
                lastLowBlinkCueAtMs = now
                activeCue = EyeComfortCue(
                    kind = EyeComfortCueKind.LOW_BLINK_RATE,
                    message = LOW_BLINK_CUE_MESSAGE,
                    triggeredAtMs = now,
                    intensity = LOW_BLINK_CUE_INTENSITY,
                )
                activeCueExpiresAtMs = now + durationMs
            }
        }

        val restInterval = config.restIntervalMs.coerceAtLeast(1L)
        val restDuration = config.restDurationMs.coerceAtLeast(1L)
        latest = EyeComfortReport(
            timestampMs = now,
            continuousWearingMs = continuousWearingMs,
            nearPanelDistanceMeters = nearDistance,
            vergenceStrainScore = score,
            accumulatedVergenceStrain = accumulatedVergenceStrain,
            lowBlinkRatePerMinute = blinkRate,
            blinksInWindow = blinksInWindow,
            lowBlinkSustainedMs = lowBlinkSustainedMs,
            restDueInMs = if (restActive) {
                0L
            } else {
                (restInterval - msSinceRestAnchor).coerceAtLeast(0L)
            },
            restActive = restActive,
            restRemainingMs = if (restActive) {
                (restDuration - restDistantFocusMs).coerceAtLeast(0L)
            } else {
                0L
            },
            restDistantFocusMs = restDistantFocusMs,
            restsCompleted = restsCompleted,
            circadianPhase = phase,
            colorTemperatureKelvin = kelvin,
            activeCue = if (paused) null else activeCue,
            cuesPaused = paused,
            cinemaBlackoutActive = cinemaBlackoutActive,
            cinemaBlackoutOverride = cinemaBlackoutOverride,
        )
        _report.value = latest
        return latest
    }

    /** Marks IMAX Cinema blackout active/inactive; cues pause automatically. */
    fun setCinemaBlackoutActive(active: Boolean) {
        cinemaBlackoutActive = active
        publishVisibility()
    }

    /**
     * Explicitly allows (or re-suppresses) eye-comfort cues during IMAX Cinema
     * blackout. Defaults to false so cinema immersion is never interrupted.
     */
    fun setCinemaBlackoutOverride(enabled: Boolean) {
        cinemaBlackoutOverride = enabled
        publishVisibility()
    }

    /** Dismisses the currently active cue without resetting its condition. */
    fun dismissCue() {
        activeCue = null
        activeCueExpiresAtMs = 0L
        latest = latest.copy(activeCue = null)
        _report.value = latest
    }

    /**
     * Manually finishes the active 20-20-20 rest (for example when the wearer
     * confirms they looked away) and restarts the rest cadence.
     */
    fun completeRest() {
        if (!restActive) return
        finishRest()
        if (activeCue?.kind == EyeComfortCueKind.REST_20_20_20) {
            activeCue = null
            activeCueExpiresAtMs = 0L
        }
        val paused = isPaused()
        latest = latest.copy(
            restDueInMs = config.restIntervalMs.coerceAtLeast(1L),
            restActive = false,
            restRemainingMs = 0L,
            restDistantFocusMs = 0L,
            restsCompleted = restsCompleted,
            activeCue = if (paused) null else activeCue,
            cuesPaused = paused,
        )
        _report.value = latest
    }

    /** Resets the session, all timers and the cinema-blackout override. */
    fun reset() {
        resetWearingState()
        sessionStartMs = 0L
        lastTimestampMs = null
        restsCompleted = 0
        cinemaBlackoutActive = false
        cinemaBlackoutOverride = false
        latest = initialReport()
        _report.value = latest
    }

    private fun updateRestCadence(dtMs: Long, focusDistanceMeters: Float, nowMs: Long) {
        if (dtMs <= 0L) return
        val restInterval = config.restIntervalMs.coerceAtLeast(1L)
        val restDuration = config.restDurationMs.coerceAtLeast(1L)
        if (!restActive) {
            msSinceRestAnchor += dtMs
            if (msSinceRestAnchor >= restInterval) {
                restActive = true
                restDistantFocusMs = 0L
                restCueFired = false
            }
        } else if (focusDistanceMeters >= config.distantFocusThresholdMeters) {
            restDistantFocusMs += dtMs
            if (restDistantFocusMs >= restDuration) {
                finishRest()
                if (activeCue?.kind == EyeComfortCueKind.REST_20_20_20) {
                    activeCue = null
                    activeCueExpiresAtMs = 0L
                }
            }
        }
    }

    private fun finishRest() {
        restsCompleted += 1
        restActive = false
        restDistantFocusMs = 0L
        msSinceRestAnchor = 0L
        restCueFired = false
    }

    private fun resetWearingState() {
        continuousWearingMs = 0L
        blinkWindow.clear()
        lowBlinkSustainedMs = 0L
        vergenceSustainedMs = 0L
        accumulatedVergenceStrain = 0f
        msSinceRestAnchor = 0L
        restActive = false
        restDistantFocusMs = 0L
        restCueFired = false
        activeCue = null
        activeCueExpiresAtMs = 0L
        lastLowBlinkCueAtMs = null
        lastVergenceCueAtMs = null
    }

    private fun publishVisibility() {
        val paused = isPaused()
        latest = latest.copy(
            activeCue = if (paused) null else activeCue,
            cuesPaused = paused,
            cinemaBlackoutActive = cinemaBlackoutActive,
            cinemaBlackoutOverride = cinemaBlackoutOverride,
        )
        _report.value = latest
    }

    private fun isPaused(): Boolean =
        config.pauseCuesInCinemaBlackout && cinemaBlackoutActive && !cinemaBlackoutOverride

    private fun cooldownReady(lastCueAtMs: Long?, nowMs: Long, cooldownMs: Long): Boolean =
        lastCueAtMs == null || nowMs - lastCueAtMs >= cooldownMs

    private fun initialReport(): EyeComfortReport = EyeComfortReport(
        restDueInMs = config.restIntervalMs.coerceAtLeast(1L),
        colorTemperatureKelvin = colorTemperatureKelvinAt(12 * 60),
    )

    companion object {
        private const val MINUTES_PER_DAY = 1_440
        private const val DAYTIME_START_MIN = 6 * 60
        private const val EVENING_START_MIN = 18 * 60
        private const val LATE_NIGHT_START_MIN = 22 * 60
        private const val DEFAULT_COMFORT_DISTANCE = 1.0f

        /** Neutral daylight color temperature. */
        const val DAYTIME_KELVIN: Int = 6500

        /** Warm evening color temperature. */
        const val EVENING_KELVIN: Int = 4200

        /** Melatonin-friendly late-night color temperature. */
        const val LATE_NIGHT_KELVIN: Int = 3400

        /** Text of the peripheral 20-20-20 rest cue. */
        const val REST_CUE_MESSAGE: String =
            "Look across the room for 20 seconds — 20-20-20 eye rest."

        /** Text of the near-panel vergence strain cue. */
        const val VERGENCE_CUE_MESSAGE: String =
            "Panel is close — ease it back past arm's length to relax your eyes."

        /** Text of the low-blink rate cue. */
        const val LOW_BLINK_CUE_MESSAGE: String =
            "Blink softly to refresh your eyes."

        /** Subtle peripheral intensities, all well under 35%. */
        const val REST_CUE_INTENSITY: Float = 0.30f
        const val VERGENCE_CUE_INTENSITY: Float = 0.24f
        const val LOW_BLINK_CUE_INTENSITY: Float = 0.18f

        /** Keyframes for the circadian warmth curve: minute-of-day → Kelvin. */
        private val WARMTH_KEYFRAMES: Array<Pair<Int, Int>> = arrayOf(
            0 to LATE_NIGHT_KELVIN,
            6 * 60 to LATE_NIGHT_KELVIN,
            8 * 60 to DAYTIME_KELVIN,
            16 * 60 to DAYTIME_KELVIN,
            18 * 60 to EVENING_KELVIN,
            20 * 60 to EVENING_KELVIN,
            22 * 60 to LATE_NIGHT_KELVIN,
            MINUTES_PER_DAY to LATE_NIGHT_KELVIN,
        )

        /** Returns the circadian phase for a local minute-of-day value. */
        fun circadianPhaseAt(minuteOfDay: Int): CircadianPhase {
            val minute = Math.floorMod(minuteOfDay, MINUTES_PER_DAY)
            return when {
                minute in DAYTIME_START_MIN until EVENING_START_MIN -> CircadianPhase.DAYTIME
                minute in EVENING_START_MIN until LATE_NIGHT_START_MIN -> CircadianPhase.EVENING
                else -> CircadianPhase.LATE_NIGHT
            }
        }

        /**
         * Smooth circadian color-temperature curve in Kelvin.
         *
         * Plateaus sit at `6500K` during the day, `4200K` in the evening and
         * `3400K` late at night, with linear ramps between them.
         */
        fun colorTemperatureKelvinAt(minuteOfDay: Int): Int {
            val minute = Math.floorMod(minuteOfDay, MINUTES_PER_DAY)
            for (index in 0 until WARMTH_KEYFRAMES.size - 1) {
                val (startMinute, startKelvin) = WARMTH_KEYFRAMES[index]
                val (endMinute, endKelvin) = WARMTH_KEYFRAMES[index + 1]
                if (minute in startMinute..endMinute) {
                    if (endMinute == startMinute) return startKelvin
                    val fraction = (minute - startMinute).toFloat() / (endMinute - startMinute).toFloat()
                    return (startKelvin + (endKelvin - startKelvin) * fraction).roundToInt()
                }
            }
            return LATE_NIGHT_KELVIN
        }

        /**
         * Instantaneous near-plane vergence strain score in `[0, 100]`.
         *
         * Panels at or beyond [comfortDistanceMeters] score zero; closer panels
         * are penalized linearly up to `100` at zero distance.
         */
        fun vergenceScoreFor(
            distanceMeters: Float,
            comfortDistanceMeters: Float = DEFAULT_COMFORT_DISTANCE,
        ): Float {
            val comfort = if (comfortDistanceMeters.isFinite() && comfortDistanceMeters > 0f) {
                comfortDistanceMeters
            } else {
                DEFAULT_COMFORT_DISTANCE
            }
            if (!distanceMeters.isFinite() || distanceMeters >= comfort) return 0f
            val clamped = distanceMeters.coerceAtLeast(0f)
            return ((comfort - clamped) / comfort).coerceIn(0f, 1f) * 100f
        }
    }
}

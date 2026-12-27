package com.bloodaura.core.ergonomics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Primary body posture of the wearer.
 *
 * [neutralPitchDeg] is the gravity-referenced head pitch at which the cervical
 * spine is in its neutral, strain-free position for that posture. Head pitch is
 * expressed in degrees where `0` is level forward gaze, positive values are
 * flexion (chin toward chest) and negative values are extension (chin up).
 * Lying flat on the back and looking at the ceiling is roughly `-90°`.
 */
enum class PostureMode(val neutralPitchDeg: Float) {
    /** Sitting upright at a desk or on a couch, looking level ahead. */
    SEATED_UPRIGHT(0f),

    /** Reclined on a plane or lounge chair; head rests back around 35°. */
    RECLINED_LOUNGE(-35f),

    /** Lying flat in bed (or fully flat seat); gaze points at the ceiling. */
    LIE_FLAT_CEILING(-90f),

    /** Standing / walking with a level head. */
    STANDING(0f),
}

/** Coarse head-orientation zone used by the automatic posture detector. */
enum class PostureZone {
    UPRIGHT,
    RECLINED,
    LIE_FLAT,
}

/** Which cervical strain axis dominates the current reading. */
enum class StrainKind {
    /** Neck flexion beyond the safe limit (chin down). */
    FLEXION,

    /** Neck extension beyond the safe limit (chin up). */
    EXTENSION,

    /** Lateral head tilt / roll beyond the safe limit. */
    LATERAL_TILT,
}

/** Category of an ergonomic nudge raised by [NeckPostureMonitor]. */
enum class NudgeKind {
    /** Periodic break reminder after a long continuous session. */
    SCHEDULED_BREAK,

    /** Immediate nudge because prolonged neck strain was detected. */
    NECK_STRAIN,
}

/** One IMU-derived head pose sample. */
data class HeadPoseSample(
    /** Pitch in degrees: `+` flexion (down), `-` extension (up), `-90` face-up. */
    val pitchDeg: Float,
    /** Roll / lateral head tilt in degrees, positive to the wearer's right. */
    val rollDeg: Float,
    /** Monotonic timestamp in milliseconds. */
    val timestampMs: Long,
)

/** Tunable ergonomic limits and response curves. */
data class NeckPostureConfig(
    /** Flexion above this angle (degrees) counts as strain. */
    val flexionThresholdDeg: Float = 20f,
    /** Extension beyond this angle (degrees) counts as strain. */
    val extensionThresholdDeg: Float = 25f,
    /** Absolute lateral roll above this angle (degrees) counts as strain. */
    val lateralTiltThresholdDeg: Float = 20f,
    /** How long strain must be sustained before an alert/nudge fires. */
    val strainGraceMs: Long = 20_000L,
    /** Continuous-use interval that triggers a scheduled break nudge. */
    val breakIntervalMs: Long = 20 * 60_000L,
    /** Default snooze duration for break nudges. */
    val snoozeMs: Long = 5 * 60_000L,
    /** A sample gap longer than this means the headset was doffed. */
    val inactivityResetMs: Long = 60_000L,
    /** Head pitch at or below this enters [PostureZone.LIE_FLAT]. */
    val lieFlatEnterPitchDeg: Float = -72f,
    /** Head pitch must rise above this to leave [PostureZone.LIE_FLAT]. */
    val lieFlatExitPitchDeg: Float = -55f,
    /** Head pitch at or below this enters [PostureZone.RECLINED]. */
    val reclinedEnterPitchDeg: Float = -30f,
    /** Head pitch must rise above this to leave [PostureZone.RECLINED]. */
    val reclinedExitPitchDeg: Float = -18f,
    /** Maximum absolute roll allowed while still considered face-up flat. */
    val maxLateralForCeilingDeg: Float = 30f,
    /** Hold time before auto-switching into lie-flat ceiling cinema. */
    val lieFlatHoldMs: Long = 1_500L,
    /** Hold time before auto-switching into reclined lounge mode. */
    val reclinedHoldMs: Long = 2_000L,
    /** Hold time before auto-returning to seated upright. */
    val uprightHoldMs: Long = 800L,
    /** Smoothing time constant for screen re-orientation. */
    val reorientTimeConstantMs: Float = 220f,
    /** Slew cap for screen re-orientation in degrees per second. */
    val maxAngularVelocityDegPerSec: Float = 240f,
    /** Fatigue gained per excess-degree-second of strain. */
    val fatigueGainPerDegreeSecond: Float = 1f / 1_800f,
    /** Fatigue recovered per second while the neck is neutral. */
    val fatigueRecoveryPerSecond: Float = 1f / 300f,
    /** Whether posture-zone detection may switch [PostureMode] automatically. */
    val autoModeEnabled: Boolean = true,
)

/**
 * Instantaneous neck strain metrics.
 *
 * Angles are relative to the neutral pose of the active [PostureMode], so a
 * wearer lying flat and looking at a ceiling screen reads near zero relative
 * pitch and zero strain.
 */
data class NeckStrainReading(
    /** Relative pitch in degrees: positive flexion, negative extension. */
    val relativePitchDeg: Float,
    /** Relative roll in degrees. */
    val relativeRollDeg: Float,
    /** Degrees past the flexion threshold (0 when within limits). */
    val flexionExcessDeg: Float,
    /** Degrees past the extension threshold (0 when within limits). */
    val extensionExcessDeg: Float,
    /** Degrees past the lateral-tilt threshold (0 when within limits). */
    val lateralExcessDeg: Float,
    /** Largest excess across all axes in degrees (0 when neutral). */
    val strainDeg: Float,
    /** Dominant strain axis, or null when within safe limits. */
    val kind: StrainKind?,
    /** Continuous time spent in the current strain episode. */
    val sustainedMs: Long,
    /** Integrative strain load in excess-degree-seconds. */
    val cumulativeDegreeSeconds: Float,
    /** Normalized fatigue estimate in `[0, 1]`. */
    val fatigue: Float,
    /** Non-null once strain has been sustained past the grace period. */
    val alert: StrainAlert?,
) {
    val isStrained: Boolean get() = kind != null
}

/** Prolonged-strain alert raised by [NeckStrainEstimator]. */
data class StrainAlert(
    val kind: StrainKind,
    val heldMs: Long,
    val excessDeg: Float,
)

/** Result of one detector evaluation. */
data class PostureZoneDetection(
    val zone: PostureZone,
    val candidateZone: PostureZone,
    val heldMs: Long,
    val changed: Boolean,
)

/** Smoothed world-space screen orientation (degrees). */
data class ScreenReorientation(
    /** Current screen pitch; `-90°` is horizontal overhead facing down. */
    val pitchDeg: Float,
    /** Current screen roll in degrees. */
    val rollDeg: Float,
    val targetPitchDeg: Float,
    val targetRollDeg: Float,
    val angularVelocityDegPerSec: Float,
    /** True once the screen has converged to the requested orientation. */
    val settled: Boolean,
)

/** Ergonomic break nudge shown to the wearer. */
data class BreakNudge(
    val kind: NudgeKind,
    val message: String,
    val triggeredAtMs: Long,
)

/** Full ergonomic monitor state. */
data class PostureSnapshot(
    val mode: PostureMode,
    val detectedZone: PostureZone,
    val relativePitchDeg: Float,
    val relativeRollDeg: Float,
    val strain: NeckStrainReading,
    val screen: ScreenReorientation,
    val continuousUseMs: Long,
    val nextBreakInMs: Long,
    val nudge: BreakNudge?,
    val ceilingCinemaActive: Boolean,
)

/**
 * Real-time cervical strain estimator.
 *
 * Integrates excess flexion (>20°), extension (>25°) and lateral tilt (>20°)
 * over time, tracks the current episode duration and raises a [StrainAlert]
 * only after the configured grace period — a brief glance down never alerts,
 * but a prolonged "tech neck" hold does.
 */
class NeckStrainEstimator(
    private val config: NeckPostureConfig = NeckPostureConfig(),
) {
    private var lastTimestampMs: Long? = null
    private var lastKind: StrainKind? = null
    private var sustainedMs: Long = 0L
    private var cumulativeDegreeSeconds: Float = 0f
    private var fatigue: Float = 0f

    /** Clears all accumulated state, including the session strain load. */
    fun reset() {
        lastTimestampMs = null
        clearSustained()
        cumulativeDegreeSeconds = 0f
        fatigue = 0f
    }

    /**
     * Ends the current strain episode (for example after a posture-mode
     * change) while keeping the session's cumulative load and fatigue.
     */
    fun clearSustained() {
        lastKind = null
        sustainedMs = 0L
    }

    /**
     * Feeds one head pose sample.
     *
     * @param neutralPitchDeg reference pitch for the active posture mode.
     * @param neutralRollDeg user calibration roll offset.
     */
    fun update(
        pitchDeg: Float,
        rollDeg: Float,
        timestampMs: Long,
        neutralPitchDeg: Float = 0f,
        neutralRollDeg: Float = 0f,
    ): NeckStrainReading {
        val safeNeutralPitch = if (neutralPitchDeg.isFinite()) neutralPitchDeg else 0f
        val safeNeutralRoll = if (neutralRollDeg.isFinite()) neutralRollDeg else 0f
        val safePitch = if (pitchDeg.isFinite()) pitchDeg.coerceIn(-180f, 180f) else safeNeutralPitch
        val safeRoll = if (rollDeg.isFinite()) rollDeg.coerceIn(-180f, 180f) else safeNeutralRoll
        val relativePitch = safePitch - safeNeutralPitch
        val relativeRoll = safeRoll - safeNeutralRoll

        val flexionExcess = max(0f, relativePitch - config.flexionThresholdDeg)
        val extensionExcess = max(0f, -relativePitch - config.extensionThresholdDeg)
        val lateralExcess = max(0f, abs(relativeRoll) - config.lateralTiltThresholdDeg)
        val dominant = max(flexionExcess, max(extensionExcess, lateralExcess))
        val kind = when {
            dominant <= 0f -> null
            flexionExcess >= extensionExcess && flexionExcess >= lateralExcess -> StrainKind.FLEXION
            extensionExcess >= lateralExcess -> StrainKind.EXTENSION
            else -> StrainKind.LATERAL_TILT
        }

        val previousTime = lastTimestampMs
        val dtMs = if (previousTime == null) {
            0L
        } else {
            (timestampMs - previousTime).coerceAtLeast(0L)
        }
        if (previousTime == null || timestampMs > previousTime) {
            lastTimestampMs = timestampMs
        }
        val dtSeconds = dtMs / 1_000f

        if (kind != null) {
            sustainedMs = if (kind == lastKind) sustainedMs + dtMs else dtMs
            lastKind = kind
            cumulativeDegreeSeconds += dominant * dtSeconds
            fatigue = (fatigue + dominant * dtSeconds * config.fatigueGainPerDegreeSecond)
                .coerceIn(0f, 1f)
        } else {
            lastKind = null
            sustainedMs = 0L
            fatigue = (fatigue - dtSeconds * config.fatigueRecoveryPerSecond)
                .coerceIn(0f, 1f)
        }

        val alert = if (kind != null && sustainedMs >= config.strainGraceMs) {
            StrainAlert(kind = kind, heldMs = sustainedMs, excessDeg = dominant)
        } else {
            null
        }

        return NeckStrainReading(
            relativePitchDeg = relativePitch,
            relativeRollDeg = relativeRoll,
            flexionExcessDeg = flexionExcess,
            extensionExcessDeg = extensionExcess,
            lateralExcessDeg = lateralExcess,
            strainDeg = dominant,
            kind = kind,
            sustainedMs = sustainedMs,
            cumulativeDegreeSeconds = cumulativeDegreeSeconds,
            fatigue = fatigue,
            alert = alert,
        )
    }
}

/**
 * Detects when the wearer has reclined or lain flat face-up.
 *
 * Uses gravity-referenced pitch/roll with hysteresis and hold timers so a
 * brief glance at the ceiling never flips the workspace, while settling into
 * bed or a reclined plane seat automatically arms ceiling cinema.
 */
class CeilingCinemaDetector(
    private val config: NeckPostureConfig = NeckPostureConfig(),
) {
    private var zone: PostureZone = PostureZone.UPRIGHT
    private var candidate: PostureZone = PostureZone.UPRIGHT
    private var candidateSinceMs: Long = 0L
    private var hasCandidate: Boolean = false
    private var lastTimestampMs: Long? = null

    /** Last confirmed posture zone. */
    val currentZone: PostureZone get() = zone

    /** Clears detection state back to upright. */
    fun reset() {
        zone = PostureZone.UPRIGHT
        candidate = PostureZone.UPRIGHT
        candidateSinceMs = 0L
        hasCandidate = false
        lastTimestampMs = null
    }

    /** Evaluates one head pose sample and returns the (possibly switched) zone. */
    fun evaluate(pitchDeg: Float, rollDeg: Float, timestampMs: Long): PostureZoneDetection {
        val safePitch = if (pitchDeg.isFinite()) pitchDeg.coerceIn(-90f, 90f) else 0f
        val safeRoll = if (rollDeg.isFinite()) rollDeg.coerceIn(-180f, 180f) else 0f
        val previousTime = lastTimestampMs
        val now = if (previousTime != null && timestampMs < previousTime) previousTime else timestampMs
        lastTimestampMs = now

        val lateralOk = abs(safeRoll) <= config.maxLateralForCeilingDeg
        val lieFlat = when (zone) {
            PostureZone.LIE_FLAT -> safePitch <= config.lieFlatExitPitchDeg && lateralOk
            PostureZone.UPRIGHT, PostureZone.RECLINED ->
                safePitch <= config.lieFlatEnterPitchDeg && lateralOk
        }
        val reclined = when (zone) {
            PostureZone.UPRIGHT -> safePitch <= config.reclinedEnterPitchDeg
            PostureZone.RECLINED, PostureZone.LIE_FLAT -> safePitch <= config.reclinedExitPitchDeg
        }
        val nextCandidate = when {
            lieFlat -> PostureZone.LIE_FLAT
            reclined -> PostureZone.RECLINED
            else -> PostureZone.UPRIGHT
        }

        if (!hasCandidate || nextCandidate != candidate) {
            candidate = nextCandidate
            candidateSinceMs = now
            hasCandidate = true
        }
        val heldMs = (now - candidateSinceMs).coerceAtLeast(0L)
        val requiredHoldMs = when (candidate) {
            PostureZone.LIE_FLAT -> config.lieFlatHoldMs
            PostureZone.RECLINED -> config.reclinedHoldMs
            PostureZone.UPRIGHT -> config.uprightHoldMs
        }
        val changed = candidate != zone && heldMs >= requiredHoldMs
        if (changed) {
            zone = candidate
            candidateSinceMs = now
        }
        return PostureZoneDetection(
            zone = zone,
            candidateZone = candidate,
            heldMs = heldMs,
            changed = changed,
        )
    }
}

/**
 * Smoothly rotates the virtual cinema screen to keep it centered on the
 * wearer's comfortable gaze direction as they recline or lie flat.
 *
 * The output uses the same convention as head pitch: `0°` is a vertical screen
 * straight ahead, `-90°` is a horizontal screen directly overhead facing down.
 * Motion is exponentially smoothed with an angular-velocity cap, so posture
 * switches feel like a soft gimbal move rather than a jarring snap.
 */
class ScreenReorientationCalculator(
    private val config: NeckPostureConfig = NeckPostureConfig(),
) {
    private var currentPitchDeg: Float = PostureMode.SEATED_UPRIGHT.neutralPitchDeg
    private var currentRollDeg: Float = 0f
    private var lastTimestampMs: Long? = null
    private var angularVelocity: Float = 0f

    /** Snaps the screen to a posture mode's neutral orientation. */
    fun reset(mode: PostureMode = PostureMode.SEATED_UPRIGHT) {
        currentPitchDeg = mode.neutralPitchDeg
        currentRollDeg = 0f
        lastTimestampMs = null
        angularVelocity = 0f
    }

    /** Immediately snaps to the given target orientation. */
    fun snapTo(targetPitchDeg: Float, targetRollDeg: Float) {
        val pitch = if (targetPitchDeg.isFinite()) targetPitchDeg.coerceIn(-90f, 90f) else currentPitchDeg
        val roll = if (targetRollDeg.isFinite()) targetRollDeg.coerceIn(-180f, 180f) else currentRollDeg
        currentPitchDeg = pitch
        currentRollDeg = roll
        lastTimestampMs = null
        angularVelocity = 0f
    }

    /** Advances smoothing toward [targetPitchDeg]/[targetRollDeg] at [timestampMs]. */
    fun update(targetPitchDeg: Float, targetRollDeg: Float, timestampMs: Long): ScreenReorientation {
        val targetPitch = if (targetPitchDeg.isFinite()) {
            targetPitchDeg.coerceIn(-90f, 90f)
        } else {
            currentPitchDeg
        }
        val targetRoll = if (targetRollDeg.isFinite()) {
            targetRollDeg.coerceIn(-180f, 180f)
        } else {
            currentRollDeg
        }
        val previousTime = lastTimestampMs
        if (previousTime == null) {
            currentPitchDeg = targetPitch
            currentRollDeg = targetRoll
            lastTimestampMs = timestampMs
            angularVelocity = 0f
            return buildResult(targetPitch, targetRoll)
        }
        val dtMs = (timestampMs - previousTime).coerceAtLeast(0L)
        if (dtMs > 0L) {
            lastTimestampMs = timestampMs
            val dtSeconds = dtMs / 1_000f
            val tauSeconds = (config.reorientTimeConstantMs / 1_000f).coerceAtLeast(0.001f)
            val alpha = 1f - exp(-dtSeconds / tauSeconds)
            var deltaPitch = (targetPitch - currentPitchDeg) * alpha
            var deltaRoll = (targetRoll - currentRollDeg) * alpha
            val maxStep = config.maxAngularVelocityDegPerSec * dtSeconds
            val stepMagnitude = sqrt(deltaPitch * deltaPitch + deltaRoll * deltaRoll)
            if (stepMagnitude > maxStep && stepMagnitude > 0f) {
                val scale = maxStep / stepMagnitude
                deltaPitch *= scale
                deltaRoll *= scale
            }
            currentPitchDeg += deltaPitch
            currentRollDeg += deltaRoll
            if (abs(targetPitch - currentPitchDeg) < SETTLE_ANGLE_DEG &&
                abs(targetRoll - currentRollDeg) < SETTLE_ANGLE_DEG
            ) {
                currentPitchDeg = targetPitch
                currentRollDeg = targetRoll
                angularVelocity = 0f
            } else {
                angularVelocity = sqrt(deltaPitch * deltaPitch + deltaRoll * deltaRoll) / dtSeconds
            }
        }
        return buildResult(targetPitch, targetRoll)
    }

    private fun buildResult(targetPitch: Float, targetRoll: Float): ScreenReorientation {
        val pitchError = abs(targetPitch - currentPitchDeg)
        val rollError = abs(targetRoll - currentRollDeg)
        val settled = pitchError < SETTLE_ANGLE_DEG &&
            rollError < SETTLE_ANGLE_DEG &&
            angularVelocity < SETTLE_SPEED_DEG_PER_SEC
        return ScreenReorientation(
            pitchDeg = currentPitchDeg,
            rollDeg = currentRollDeg,
            targetPitchDeg = targetPitch,
            targetRollDeg = targetRoll,
            angularVelocityDegPerSec = angularVelocity,
            settled = settled,
        )
    }

    companion object {
        private const val SETTLE_ANGLE_DEG = 0.25f
        private const val SETTLE_SPEED_DEG_PER_SEC = 5f
    }
}

/**
 * End-to-end neck posture monitor and automatic lie-flat ceiling cinema
 * controller for Blood Aura.
 *
 * Feed IMU head-pose samples into [process] and observe [state]. The monitor:
 *  - detects upright, reclined and face-up lie-flat postures with hysteresis,
 *  - automatically switches into [PostureMode.LIE_FLAT_CEILING] so the 200"
 *    IMAX screen glides directly overhead with zero neck strain,
 *  - estimates flexion (>20°), extension (>25°) and lateral tilt (>20°) strain
 *    relative to the active posture's neutral spine pose,
 *  - raises strain and scheduled-break nudges, with acknowledgement and snooze.
 */
class NeckPostureMonitor(
    private val config: NeckPostureConfig = NeckPostureConfig(),
) {
    private val estimator = NeckStrainEstimator(config)
    private val detector = CeilingCinemaDetector(config)
    private val screenCalculator = ScreenReorientationCalculator(config)
    private val _state = MutableStateFlow(initialSnapshot())
    private val stateInternal: StateFlow<PostureSnapshot> = _state.asStateFlow()

    /** Current ergonomic snapshot; updated on every [process] call. */
    val state: StateFlow<PostureSnapshot> get() = stateInternal

    private var mode: PostureMode = PostureMode.SEATED_UPRIGHT
    private var autoModeEnabled: Boolean = config.autoModeEnabled
    private var calibrationPitchOffsetDeg: Float = 0f
    private var calibrationRollOffsetDeg: Float = 0f
    private var lastTimestampMs: Long? = null
    private var breakAnchorMs: Long = 0L
    private var continuousUseMs: Long = 0L
    private var snoozeUntilMs: Long? = null
    private var activeNudge: BreakNudge? = null
    private var strainNudgeFired: Boolean = false
    private var breakCount: Int = 0
    private var latest: PostureSnapshot = initialSnapshot()

    /** Begins a session at [nowMs]; idempotent until [reset]. */
    fun start(nowMs: Long) {
        if (lastTimestampMs == null) {
            lastTimestampMs = nowMs
            breakAnchorMs = nowMs
        }
    }

    /**
     * Processes one head pose sample and publishes an updated snapshot.
     *
     * Gaps longer than [NeckPostureConfig.inactivityResetMs] are treated as a
     * doffed headset: session timers and strain episodes reset without
     * penalizing the wearer for time spent not wearing the glasses.
     */
    fun process(sample: HeadPoseSample): PostureSnapshot {
        val now = sample.timestampMs
        val safePitch = if (sample.pitchDeg.isFinite()) {
            sample.pitchDeg.coerceIn(-180f, 180f)
        } else {
            0f
        }
        val safeRoll = if (sample.rollDeg.isFinite()) sample.rollDeg.coerceIn(-180f, 180f) else 0f

        val previousTime = lastTimestampMs
        val rawDt = if (previousTime == null) 0L else (now - previousTime).coerceAtLeast(0L)
        if (previousTime == null) {
            breakAnchorMs = now
        }
        if (previousTime == null || now > previousTime) {
            lastTimestampMs = now
        }
        val gap = previousTime != null && now - previousTime > config.inactivityResetMs
        if (gap) {
            estimator.reset()
            detector.reset()
            screenCalculator.reset(mode)
            continuousUseMs = 0L
            breakAnchorMs = now
            snoozeUntilMs = null
            activeNudge = null
            strainNudgeFired = false
        }
        val sessionDt = if (gap) 0L else rawDt
        continuousUseMs += sessionDt

        val detection = detector.evaluate(safePitch, safeRoll, now)
        if (autoModeEnabled && detection.changed) {
            val mapped = when (detection.zone) {
                PostureZone.LIE_FLAT -> PostureMode.LIE_FLAT_CEILING
                PostureZone.RECLINED -> PostureMode.RECLINED_LOUNGE
                PostureZone.UPRIGHT -> PostureMode.SEATED_UPRIGHT
            }
            if (mapped != mode) {
                mode = mapped
                estimator.clearSustained()
            }
        }

        val neutralPitch = mode.neutralPitchDeg + calibrationPitchOffsetDeg
        val neutralRoll = calibrationRollOffsetDeg
        val reading = estimator.update(
            pitchDeg = safePitch,
            rollDeg = safeRoll,
            timestampMs = now,
            neutralPitchDeg = neutralPitch,
            neutralRollDeg = neutralRoll,
        )
        val relativePitch = safePitch - neutralPitch
        val relativeRoll = safeRoll - neutralRoll
        val targetPitch = (neutralPitch + relativePitch.coerceIn(-MAX_SCREEN_FOLLOW_PITCH, MAX_SCREEN_FOLLOW_PITCH))
            .coerceIn(-90f, 90f)
        val targetRoll = relativeRoll.coerceIn(-MAX_SCREEN_FOLLOW_ROLL, MAX_SCREEN_FOLLOW_ROLL)
        val screen = screenCalculator.update(targetPitch, targetRoll, now)

        if (reading.alert == null) {
            strainNudgeFired = false
            if (activeNudge?.kind == NudgeKind.NECK_STRAIN) {
                activeNudge = null
            }
        }
        val baseBreakDue = breakAnchorMs + config.breakIntervalMs
        val effectiveBreakDue = snoozeUntilMs?.let { max(it, baseBreakDue) } ?: baseBreakDue
        val snoozed = snoozeUntilMs?.let { now < it } ?: false
        val strainDue = reading.alert != null && !strainNudgeFired && !snoozed
        val breakDue = now >= effectiveBreakDue && !snoozed
        if (activeNudge == null) {
            if (strainDue) {
                strainNudgeFired = true
                activeNudge = BreakNudge(NudgeKind.NECK_STRAIN, STRAIN_NUDGE_MESSAGE, now)
            } else if (breakDue) {
                activeNudge = BreakNudge(NudgeKind.SCHEDULED_BREAK, BREAK_NUDGE_MESSAGE, now)
            }
        }

        latest = PostureSnapshot(
            mode = mode,
            detectedZone = detection.zone,
            relativePitchDeg = relativePitch,
            relativeRollDeg = relativeRoll,
            strain = reading,
            screen = screen,
            continuousUseMs = continuousUseMs,
            nextBreakInMs = (effectiveBreakDue - now).coerceAtLeast(0L),
            nudge = activeNudge,
            ceilingCinemaActive = mode == PostureMode.LIE_FLAT_CEILING,
        )
        _state.value = latest
        return latest
    }

    /**
     * Pins a posture mode manually.
     *
     * When [manual] is true, automatic posture detection is disabled until
     * [setAutoModeEnabled] is called again. Screen re-orientation still
     * smoothly tracks the new mode's neutral pose on subsequent samples.
     */
    fun setMode(mode: PostureMode, manual: Boolean = true) {
        if (manual) autoModeEnabled = false
        if (this.mode != mode) {
            this.mode = mode
            estimator.clearSustained()
        }
        latest = latest.copy(
            mode = mode,
            ceilingCinemaActive = mode == PostureMode.LIE_FLAT_CEILING,
        )
        _state.value = latest
    }

    /** Enables or disables automatic lie-flat/reclined posture detection. */
    fun setAutoModeEnabled(enabled: Boolean) {
        autoModeEnabled = enabled
        if (enabled) {
            val mapped = when (detector.currentZone) {
                PostureZone.LIE_FLAT -> PostureMode.LIE_FLAT_CEILING
                PostureZone.RECLINED -> PostureMode.RECLINED_LOUNGE
                PostureZone.UPRIGHT -> PostureMode.SEATED_UPRIGHT
            }
            if (mapped != mode) {
                mode = mapped
                estimator.clearSustained()
            }
        }
        latest = latest.copy(
            mode = mode,
            ceilingCinemaActive = mode == PostureMode.LIE_FLAT_CEILING,
        )
        _state.value = latest
    }

    /** Applies a user neutral-pose offset (degrees) to the active mode. */
    fun calibrateNeutral(pitchOffsetDeg: Float, rollOffsetDeg: Float = 0f) {
        calibrationPitchOffsetDeg = if (pitchOffsetDeg.isFinite()) pitchOffsetDeg.coerceIn(-45f, 45f) else 0f
        calibrationRollOffsetDeg = if (rollOffsetDeg.isFinite()) rollOffsetDeg.coerceIn(-45f, 45f) else 0f
        estimator.clearSustained()
    }

    /** Acknowledges the active nudge and restarts the break cadence at [nowMs]. */
    fun acknowledgeBreak(nowMs: Long) {
        breakAnchorMs = nowMs
        continuousUseMs = 0L
        snoozeUntilMs = null
        activeNudge = null
        breakCount += 1
        strainNudgeFired = latest.strain.alert != null
        latest = latest.copy(
            continuousUseMs = 0L,
            nextBreakInMs = config.breakIntervalMs,
            nudge = null,
        )
        _state.value = latest
    }

    /** Suppresses nudges for [durationMs] (default [NeckPostureConfig.snoozeMs]). */
    fun snoozeBreak(nowMs: Long, durationMs: Long = config.snoozeMs) {
        val duration = durationMs.coerceAtLeast(0L)
        val until = nowMs + duration
        snoozeUntilMs = until
        activeNudge = null
        // Allow an ongoing strain episode to nudge again once the snooze expires.
        strainNudgeFired = false
        val baseBreakDue = breakAnchorMs + config.breakIntervalMs
        val effectiveDue = max(baseBreakDue, until)
        latest = latest.copy(
            nextBreakInMs = (effectiveDue - nowMs).coerceAtLeast(0L),
            nudge = null,
        )
        _state.value = latest
    }

    /** Number of breaks acknowledged since the last [reset]. */
    fun acknowledgedBreakCount(): Int = breakCount

    /** Resets the session, estimator, detector and screen smoothing state. */
    fun reset() {
        estimator.reset()
        detector.reset()
        screenCalculator.reset()
        mode = PostureMode.SEATED_UPRIGHT
        autoModeEnabled = config.autoModeEnabled
        calibrationPitchOffsetDeg = 0f
        calibrationRollOffsetDeg = 0f
        lastTimestampMs = null
        breakAnchorMs = 0L
        continuousUseMs = 0L
        snoozeUntilMs = null
        activeNudge = null
        strainNudgeFired = false
        breakCount = 0
        latest = initialSnapshot()
        _state.value = latest
    }

    private fun initialSnapshot(): PostureSnapshot {
        val mode = PostureMode.SEATED_UPRIGHT
        return PostureSnapshot(
            mode = mode,
            detectedZone = PostureZone.UPRIGHT,
            relativePitchDeg = 0f,
            relativeRollDeg = 0f,
            strain = NeckStrainReading(
                relativePitchDeg = 0f,
                relativeRollDeg = 0f,
                flexionExcessDeg = 0f,
                extensionExcessDeg = 0f,
                lateralExcessDeg = 0f,
                strainDeg = 0f,
                kind = null,
                sustainedMs = 0L,
                cumulativeDegreeSeconds = 0f,
                fatigue = 0f,
                alert = null,
            ),
            screen = ScreenReorientation(
                pitchDeg = mode.neutralPitchDeg,
                rollDeg = 0f,
                targetPitchDeg = mode.neutralPitchDeg,
                targetRollDeg = 0f,
                angularVelocityDegPerSec = 0f,
                settled = true,
            ),
            continuousUseMs = 0L,
            nextBreakInMs = config.breakIntervalMs,
            nudge = null,
            ceilingCinemaActive = false,
        )
    }

    companion object {
        /** Maximum automatic pitch follow so the screen never chases a glance. */
        const val MAX_SCREEN_FOLLOW_PITCH: Float = 10f
        /** Maximum automatic roll follow to keep the screen aligned in bed. */
        const val MAX_SCREEN_FOLLOW_ROLL: Float = 30f
        /** Text of the periodic 20-minute ergonomic break nudge. */
        const val BREAK_NUDGE_MESSAGE: String =
            "Time for a 20-second eye and neck break — look into the distance and roll your shoulders."
        /** Text of the prolonged-strain nudge. */
        const val STRAIN_NUDGE_MESSAGE: String =
            "Neck strain detected — ease your head back to neutral or recline to relax your neck."
    }
}

private fun max(a: Long, b: Long): Long = if (a >= b) a else b

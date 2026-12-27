package com.bloodaura.core.travel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// ── Internal math helpers (all allocation-free) ─────────────────────────────

private const val TRAVEL_DEG_TO_RAD = PI / 180.0
private const val TRAVEL_RAD_TO_DEG = 180.0 / PI
private const val TRAVEL_TWO_PI = PI * 2.0
private const val TRAVEL_EPSILON = 1e-9

/** Wraps an angle in degrees into `[-180, 180)`. Non-finite input maps to `0`. */
private fun wrapTravelDegrees(deg: Double): Double {
    if (!deg.isFinite()) return 0.0
    var wrapped = (deg + 180.0) % 360.0
    if (wrapped < 0.0) wrapped += 360.0
    return wrapped - 180.0
}

private fun clampTravel(value: Double, low: Double, high: Double): Double {
    if (!value.isFinite()) return 0.0
    return when {
        value < low -> low
        value > high -> high
        else -> value
    }
}

/** First-order exponential smoothing factor for a time step and time constant. */
private fun expTravelAlpha(dtSec: Double, tauSec: Double): Double {
    if (dtSec <= 0.0) return 0.0
    if (tauSec <= 0.0) return 1.0
    return 1.0 - exp(-dtSec / tauSec)
}

/** One-pole low-pass coefficient expressed as a cutoff frequency in hertz. */
private fun cutoffTravelAlpha(cutoffHz: Double, dtSec: Double): Double {
    if (dtSec <= 0.0) return 0.0
    val exponent = -TRAVEL_TWO_PI * cutoffHz * dtSec
    if (exponent < -60.0) return 1.0
    return 1.0 - exp(exponent)
}

private fun smoothStepTravel(edge0: Double, edge1: Double, value: Double): Double {
    if (edge1 <= edge0) return if (value >= edge1) 1.0 else 0.0
    val t = clampTravel((value - edge0) / (edge1 - edge0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
}

// ── Vehicle mode + tuning ───────────────────────────────────────────────────

/**
 * Travel vehicle context selecting the default stabilizer tuning.
 *
 * Serialized by enum name so persisted profiles survive tuning changes.
 */
@Serializable
enum class TravelVehicleMode(val label: String) {
    /** Stationary 6DoF use: no horizon locking and no recenter deadband. */
    STATIONARY_6DOF("Stationary 6DoF"),

    /** Airliner cabin: full horizon lock, slow banked turns, turbulence guard. */
    AIRPLANE_CABIN("Airplane Cabin"),

    /** High-speed rail: curve cant compensation and track vibration filtering. */
    HIGH_SPEED_TRAIN("High-Speed Train"),

    /** Car passenger: road bumps, cornering and braking pitch stabilization. */
    CAR_PASSENGER("Car Passenger"),

    /** Caller supplied [TravelStabilizerConfig] with no preset override. */
    CUSTOM("Custom");

    /** Returns the recommended configuration preset for this vehicle mode. */
    fun defaultConfig(): TravelStabilizerConfig = when (this) {
        STATIONARY_6DOF -> TravelStabilizerConfig(
            vibrationCutoffHz = 2.5,
            crispCutoffHz = 9.0,
            crispVelocityThresholdDegPerSec = 14.0,
            horizonLockStrength = 0.0,
            horizonTiltTauSec = 0.6,
            turnDeadbandDeg = 0.0,
            recenterFollowTauSec = 0.02,
            turnMinRateDegPerSec = 0.5,
            turnMaxRateDegPerSec = 12.0,
            lateralAccelThresholdG = 0.25,
            fovTightenMaxDeg = 4.0,
            horizonDotsThreshold = 0.65,
            windowMotionThreshold = 0.75,
        )

        AIRPLANE_CABIN -> TravelStabilizerConfig(
            vibrationCutoffHz = 0.9,
            crispCutoffHz = 9.0,
            crispVelocityThresholdDegPerSec = 14.0,
            horizonLockStrength = 1.0,
            horizonTiltTauSec = 0.6,
            turnDeadbandDeg = 6.0,
            recenterFollowTauSec = 0.14,
            turnMinRateDegPerSec = 0.5,
            turnMaxRateDegPerSec = 12.0,
            lateralAccelThresholdG = 0.03,
            lateralAccelTauSec = 0.30,
            fovTightenMaxDeg = 14.0,
            horizonDotsThreshold = 0.30,
            windowMotionThreshold = 0.45,
            windowMotionMinScale = 0.30,
        )

        HIGH_SPEED_TRAIN -> TravelStabilizerConfig(
            vibrationCutoffHz = 1.0,
            crispCutoffHz = 9.0,
            crispVelocityThresholdDegPerSec = 14.0,
            horizonLockStrength = 0.90,
            horizonTiltTauSec = 0.6,
            turnDeadbandDeg = 6.0,
            recenterFollowTauSec = 0.12,
            turnMinRateDegPerSec = 0.5,
            turnMaxRateDegPerSec = 12.0,
            lateralAccelThresholdG = 0.04,
            lateralAccelTauSec = 0.30,
            fovTightenMaxDeg = 11.0,
            horizonDotsThreshold = 0.35,
            windowMotionThreshold = 0.50,
            windowMotionMinScale = 0.35,
        )

        CAR_PASSENGER -> TravelStabilizerConfig(
            vibrationCutoffHz = 1.2,
            crispCutoffHz = 9.0,
            crispVelocityThresholdDegPerSec = 14.0,
            horizonLockStrength = 0.80,
            horizonTiltTauSec = 0.5,
            turnDeadbandDeg = 6.0,
            recenterFollowTauSec = 0.10,
            turnMinRateDegPerSec = 0.5,
            turnMaxRateDegPerSec = 12.0,
            lateralAccelThresholdG = 0.06,
            lateralAccelTauSec = 0.25,
            fovTightenMaxDeg = 10.0,
            horizonDotsThreshold = 0.35,
            windowMotionThreshold = 0.50,
            windowMotionMinScale = 0.35,
        )

        CUSTOM -> TravelStabilizerConfig()
    }

    companion object {
        /** Default mode for a freshly constructed stabilizer. */
        val DEFAULT: TravelVehicleMode = CUSTOM

        /** Parses a serialized mode name, returning `null` when unknown. */
        fun fromName(name: String): TravelVehicleMode? =
            entries.firstOrNull { it.name == name || it.label == name }
    }
}

/**
 * Complete tuning for [TravelHorizonStabilizer].
 *
 * All time constants and thresholds are validated in [init] so an invalid
 * configuration fails fast at construction rather than corrupting a hot path.
 */
@Serializable
data class TravelStabilizerConfig(
    /** Second-order low-pass cutoff for cabin vibration rejection (Hz). */
    val vibrationCutoffHz: Double = 1.0,
    /** Low-pass cutoff used while an intentional head turn is detected (Hz). */
    val crispCutoffHz: Double = 9.0,
    /** Sustained angular speed at which the crisp complementary path engages. */
    val crispVelocityThresholdDegPerSec: Double = 14.0,
    /** Time constant of the sustained head-velocity detector. */
    val crispVelocityTauSec: Double = 0.40,
    /** Time constant of the crisp-path intent blend. */
    val crispIntentTauSec: Double = 0.06,
    /** Fraction of sustained pitch/roll tilt cancelled as vehicle attitude. */
    val horizonLockStrength: Double = 0.85,
    /** Time constant estimating sustained cabin roll/pitch attitude. */
    val horizonTiltTauSec: Double = 0.60,
    /** Recenter cone around the forward seat axis (degrees). */
    val turnDeadbandDeg: Double = 6.0,
    /** Exponential smooth-follow time constant for recenter slerp. */
    val recenterFollowTauSec: Double = 0.12,
    /** Minimum sustained vehicle yaw rate considered a turn (deg/s). */
    val turnMinRateDegPerSec: Double = 0.5,
    /** Maximum yaw rate attributed to the vehicle; faster motion is user intent. */
    val turnMaxRateDegPerSec: Double = 12.0,
    /** Time constant of yaw-rate smoothing for turn detection. */
    val turnRateTauSec: Double = 0.25,
    /** Centripetal lateral acceleration required to confirm a vehicle turn (g). */
    val lateralAccelThresholdG: Double = 0.05,
    /** Time constant of lateral acceleration smoothing. */
    val lateralAccelTauSec: Double = 0.30,
    /** Attack time constant for vehicle-turn confidence. */
    val turnAttackTauSec: Double = 0.15,
    /** Release time constant for vehicle-turn confidence. */
    val turnReleaseTauSec: Double = 0.60,
    /** Confidence threshold at which a turn is declared active. */
    val turnConfidenceThreshold: Double = 0.55,
    /** Minimum time the turn evidence must be sustained before activation. */
    val minTurnSustainSec: Double = 0.10,
    /** RMS removed angular vibration that maps to turbulence level 1.0 (deg). */
    val vibrationRefDeg: Double = 1.2,
    /** RMS cabin jerk that maps to turbulence level 1.0 (g/s). */
    val jerkRefGPerSec: Double = 2.5,
    /** Attack time constant for turbulence RMS estimators. */
    val comfortAttackTauSec: Double = 0.20,
    /** Release time constant for turbulence RMS estimators. */
    val comfortReleaseTauSec: Double = 1.20,
    /** Maximum FOV margin tightening recommended at peak turbulence (deg). */
    val fovTightenMaxDeg: Double = 12.0,
    /** Turbulence level at which peripheral horizon dots turn on. */
    val horizonDotsThreshold: Double = 0.35,
    /** Turbulence level at which window motion reduction activates. */
    val windowMotionThreshold: Double = 0.50,
    /** Minimum window motion scale recommended during heavy turbulence. */
    val windowMotionMinScale: Double = 0.35,
    /** Time constant separating steady acceleration from cabin vibration. */
    val linearAccelFilterTauSec: Double = 0.35,
    /** Highest pitch input accepted from the tracker (degrees). */
    val maxPitchDeg: Double = 89.0,
    /** Highest roll magnitude accepted from the tracker (degrees). */
    val maxRollDeg: Double = 180.0,
    /** Simulated-time cadence of StateFlow telemetry snapshots (seconds). */
    val snapshotPublishIntervalSec: Double = 0.25,
    /** When false, callers drive [TravelHorizonStabilizer.publishState] manually. */
    val autoPublishState: Boolean = true,
) {
    init {
        require(vibrationCutoffHz.isFinite() && vibrationCutoffHz > 0.0 && vibrationCutoffHz <= 20.0) {
            "vibrationCutoffHz must be finite and in (0, 20]"
        }
        require(crispCutoffHz.isFinite() && crispCutoffHz >= vibrationCutoffHz && crispCutoffHz <= 60.0) {
            "crispCutoffHz must be finite, >= vibrationCutoffHz and <= 60"
        }
        require(crispVelocityThresholdDegPerSec.isFinite() && crispVelocityThresholdDegPerSec > 0.0) {
            "crispVelocityThresholdDegPerSec must be finite and positive"
        }
        require(crispVelocityTauSec.isFinite() && crispVelocityTauSec > 0.0) {
            "crispVelocityTauSec must be finite and positive"
        }
        require(crispIntentTauSec.isFinite() && crispIntentTauSec > 0.0) {
            "crispIntentTauSec must be finite and positive"
        }
        require(horizonLockStrength.isFinite() && horizonLockStrength in 0.0..1.0) {
            "horizonLockStrength must be finite and in [0, 1]"
        }
        require(horizonTiltTauSec.isFinite() && horizonTiltTauSec > 0.0) {
            "horizonTiltTauSec must be finite and positive"
        }
        require(turnDeadbandDeg.isFinite() && turnDeadbandDeg >= 0.0 && turnDeadbandDeg <= 45.0) {
            "turnDeadbandDeg must be finite and in [0, 45]"
        }
        require(recenterFollowTauSec.isFinite() && recenterFollowTauSec > 0.0) {
            "recenterFollowTauSec must be finite and positive"
        }
        require(turnMinRateDegPerSec.isFinite() && turnMinRateDegPerSec > 0.0) {
            "turnMinRateDegPerSec must be finite and positive"
        }
        require(turnMaxRateDegPerSec.isFinite() && turnMaxRateDegPerSec > turnMinRateDegPerSec) {
            "turnMaxRateDegPerSec must be finite and greater than turnMinRateDegPerSec"
        }
        require(turnRateTauSec.isFinite() && turnRateTauSec > 0.0) {
            "turnRateTauSec must be finite and positive"
        }
        require(lateralAccelThresholdG.isFinite() && lateralAccelThresholdG >= 0.0) {
            "lateralAccelThresholdG must be finite and non-negative"
        }
        require(lateralAccelTauSec.isFinite() && lateralAccelTauSec > 0.0) {
            "lateralAccelTauSec must be finite and positive"
        }
        require(turnAttackTauSec.isFinite() && turnAttackTauSec > 0.0) {
            "turnAttackTauSec must be finite and positive"
        }
        require(turnReleaseTauSec.isFinite() && turnReleaseTauSec > 0.0) {
            "turnReleaseTauSec must be finite and positive"
        }
        require(turnConfidenceThreshold.isFinite() && turnConfidenceThreshold in 0.0..1.0) {
            "turnConfidenceThreshold must be finite and in [0, 1]"
        }
        require(minTurnSustainSec.isFinite() && minTurnSustainSec >= 0.0) {
            "minTurnSustainSec must be finite and non-negative"
        }
        require(vibrationRefDeg.isFinite() && vibrationRefDeg > 0.0) {
            "vibrationRefDeg must be finite and positive"
        }
        require(jerkRefGPerSec.isFinite() && jerkRefGPerSec > 0.0) {
            "jerkRefGPerSec must be finite and positive"
        }
        require(comfortAttackTauSec.isFinite() && comfortAttackTauSec > 0.0) {
            "comfortAttackTauSec must be finite and positive"
        }
        require(comfortReleaseTauSec.isFinite() && comfortReleaseTauSec > 0.0) {
            "comfortReleaseTauSec must be finite and positive"
        }
        require(fovTightenMaxDeg.isFinite() && fovTightenMaxDeg >= 0.0) {
            "fovTightenMaxDeg must be finite and non-negative"
        }
        require(horizonDotsThreshold.isFinite() && horizonDotsThreshold in 0.0..1.0) {
            "horizonDotsThreshold must be finite and in [0, 1]"
        }
        require(windowMotionThreshold.isFinite() && windowMotionThreshold in 0.0..1.0) {
            "windowMotionThreshold must be finite and in [0, 1]"
        }
        require(windowMotionMinScale.isFinite() && windowMotionMinScale in 0.0..1.0) {
            "windowMotionMinScale must be finite and in [0, 1]"
        }
        require(linearAccelFilterTauSec.isFinite() && linearAccelFilterTauSec > 0.0) {
            "linearAccelFilterTauSec must be finite and positive"
        }
        require(maxPitchDeg.isFinite() && maxPitchDeg > 0.0 && maxPitchDeg <= 89.9) {
            "maxPitchDeg must be finite and in (0, 89.9]"
        }
        require(maxRollDeg.isFinite() && maxRollDeg > 0.0 && maxRollDeg <= 180.0) {
            "maxRollDeg must be finite and in (0, 180]"
        }
        require(snapshotPublishIntervalSec.isFinite() && snapshotPublishIntervalSec > 0.0) {
            "snapshotPublishIntervalSec must be finite and positive"
        }
    }
}

// ── Serializable public snapshots ───────────────────────────────────────────

/**
 * Motion-sickness comfort rating derived from cabin vibration and jerk.
 *
 * When turbulence rises, the guard automatically recommends a tighter FOV
 * margin, peripheral horizon reference dots, and reduced window animation.
 */
@Serializable
data class MotionComfortScore(
    /** Overall comfort in `[0, 1]`, where `1` is perfectly calm. */
    val comfortScore: Double = 1.0,
    /** RMS angular vibration removed by the stabilizer (degrees). */
    val rmsVibrationDeg: Double = 0.0,
    /** RMS cabin jerk separated from steady vehicle acceleration (g/s). */
    val rmsCabinJerkGPerSec: Double = 0.0,
    /** Normalized turbulence intensity in `[0, 1]`. */
    val turbulenceLevel: Double = 0.0,
    /** Recommended FOV margin tightening in degrees (`0` when calm). */
    val recommendedFovTightenDeg: Double = 0.0,
    /** Whether peripheral horizon dots should be enabled. */
    val horizonDotsEnabled: Boolean = false,
    /** Whether floating-window motion should be damped. */
    val reduceWindowMotion: Boolean = false,
    /** Multiplier applied to window animation amplitude in `[minScale, 1]`. */
    val windowMotionScale: Double = 1.0,
) {
    /** True while the wearer is comfortable enough for full-motion UI. */
    val isComfortable: Boolean get() = comfortScore >= 0.65

    /** True once any comfort intervention is recommended. */
    val hasActiveRecommendation: Boolean
        get() = recommendedFovTightenDeg > 0.0 || horizonDotsEnabled || reduceWindowMotion
}

/**
 * Immutable telemetry snapshot published through
 * [TravelHorizonStabilizer.state].
 */
@Serializable
data class TravelStabilizerState(
    val mode: TravelVehicleMode = TravelVehicleMode.CUSTOM,
    val initialized: Boolean = false,
    val yawDeg: Double = 0.0,
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
    val rawYawDeg: Double = 0.0,
    val rawPitchDeg: Double = 0.0,
    val rawRollDeg: Double = 0.0,
    val vehicleHeadingDeg: Double = 0.0,
    val vehicleRollDeg: Double = 0.0,
    val vehiclePitchDeg: Double = 0.0,
    val vehicleYawRateDegPerSec: Double = 0.0,
    val lateralAccelG: Double = 0.0,
    val turnConfidence: Double = 0.0,
    val seatRelativeYawDeg: Double = 0.0,
    val recenterCorrectionDeg: Double = 0.0,
    val vibrationFilterIntent: Double = 0.0,
    val horizonLockActive: Boolean = false,
    val vehicleTurnActive: Boolean = false,
    val intentionalHeadTurn: Boolean = false,
    val comfort: MotionComfortScore = MotionComfortScore(),
)

// ── Mutable hot-path outputs (reusable, zero allocation per step) ───────────

/**
 * Reusable output buffer for
 * [TravelHorizonStabilizer.step]. Allocate once and pass to every step.
 */
class TravelStabilizedPose {
    /** Stabilized view yaw in the user's seat frame (degrees). */
    var yawDeg: Double = 0.0

    /** Stabilized, vibration-filtered pitch (degrees, positive looks up). */
    var pitchDeg: Double = 0.0

    /** Horizon-locked roll (degrees, `0` is level). */
    var rollDeg: Double = 0.0

    /** Sanitized raw tracker yaw for this step (degrees). */
    var rawYawDeg: Double = 0.0

    /** Sanitized raw tracker pitch for this step (degrees). */
    var rawPitchDeg: Double = 0.0

    /** Sanitized raw tracker roll for this step (degrees). */
    var rawRollDeg: Double = 0.0

    /** Integrated vehicle heading removed from the head yaw (degrees). */
    var vehicleHeadingDeg: Double = 0.0

    /** Estimated sustained cabin roll attitude (degrees). */
    var vehicleRollDeg: Double = 0.0

    /** Estimated sustained cabin pitch attitude (degrees). */
    var vehiclePitchDeg: Double = 0.0

    /** Sustained vehicle yaw rate estimate (deg/s). */
    var vehicleYawRateDegPerSec: Double = 0.0

    /** Smoothed lateral centripetal acceleration (g, right positive). */
    var lateralAccelG: Double = 0.0

    /** Vehicle-turn confidence in `[0, 1]`. */
    var turnConfidence: Double = 0.0

    /** Head yaw relative to the user's forward seat axis (degrees). */
    var seatRelativeYawDeg: Double = 0.0

    /** Recenter correction applied inside the deadband cone (degrees). */
    var recenterCorrectionDeg: Double = 0.0

    /** Complementary crisp-path intent blend in `[0, 1]`. */
    var vibrationFilterIntent: Double = 0.0

    /** RMS angular vibration removed by the filter (degrees). */
    var vibrationRmsDeg: Double = 0.0

    /** RMS cabin jerk after steady-acceleration removal (g/s). */
    var cabinJerkRmsGPerSec: Double = 0.0

    /** Overall motion comfort in `[0, 1]`. */
    var comfortScore: Double = 1.0

    /** Normalized turbulence intensity in `[0, 1]`. */
    var turbulenceLevel: Double = 0.0

    /** Recommended FOV margin tightening in degrees. */
    var recommendedFovTightenDeg: Double = 0.0

    /** Recommended multiplier for window animation amplitude. */
    var windowMotionScale: Double = 1.0

    /** Whether peripheral horizon dots are recommended. */
    var horizonDotsEnabled: Boolean = false

    /** Whether window motion reduction is recommended. */
    var reduceWindowMotion: Boolean = false

    /** True while vehicle-turn compensation is active. */
    var vehicleTurnActive: Boolean = false

    /** True when the head motion looks like a deliberate user turn. */
    var intentionalHeadTurn: Boolean = false

    /** True when horizon lock is configured and tracking is initialized. */
    var horizonLockActive: Boolean = false

    /** True after the first valid step since construction or reset. */
    var initialized: Boolean = false

    /** Resets every field to its neutral value without allocating. */
    fun reset() {
        yawDeg = 0.0
        pitchDeg = 0.0
        rollDeg = 0.0
        rawYawDeg = 0.0
        rawPitchDeg = 0.0
        rawRollDeg = 0.0
        vehicleHeadingDeg = 0.0
        vehicleRollDeg = 0.0
        vehiclePitchDeg = 0.0
        vehicleYawRateDegPerSec = 0.0
        lateralAccelG = 0.0
        turnConfidence = 0.0
        seatRelativeYawDeg = 0.0
        recenterCorrectionDeg = 0.0
        vibrationFilterIntent = 0.0
        vibrationRmsDeg = 0.0
        cabinJerkRmsGPerSec = 0.0
        comfortScore = 1.0
        turbulenceLevel = 0.0
        recommendedFovTightenDeg = 0.0
        windowMotionScale = 1.0
        horizonDotsEnabled = false
        reduceWindowMotion = false
        vehicleTurnActive = false
        intentionalHeadTurn = false
        horizonLockActive = false
        initialized = false
    }
}

/** Reusable output buffer for [VehicleTurnCompensator]. */
class TurnCompensationOut {
    var seatRelativeYawDeg: Double = 0.0
    var gatedYawDeg: Double = 0.0
    var recenterCorrectionDeg: Double = 0.0
    var vehicleHeadingDeg: Double = 0.0
    var vehicleYawRateDegPerSec: Double = 0.0
    var lateralAccelG: Double = 0.0
    var turnConfidence: Double = 0.0
    var vehicleTurnActive: Boolean = false
    var intentionalHeadTurn: Boolean = false

    fun reset() {
        seatRelativeYawDeg = 0.0
        gatedYawDeg = 0.0
        recenterCorrectionDeg = 0.0
        vehicleHeadingDeg = 0.0
        vehicleYawRateDegPerSec = 0.0
        lateralAccelG = 0.0
        turnConfidence = 0.0
        vehicleTurnActive = false
        intentionalHeadTurn = false
    }
}

/** Type alias matching the `outPose` argument name in hot-path docs. */
typealias TravelPoseOut = TravelStabilizedPose

// ── Vehicle turn compensator ────────────────────────────────────────────────

/**
 * Separates slow sustained vehicle turns from intentional user head turns.
 *
 * A vehicle turn is recognized only when a smoothed yaw rate inside
 * `[turnMinRateDegPerSec, turnMaxRateDegPerSec]` (default `0.5–12°/s`)
 * coincides with sign-matched centripetal lateral acceleration above the
 * configured threshold. That sustained rotation is integrated into a vehicle
 * heading estimate and subtracted from the head yaw so the floating workspace
 * stays aligned to the user's forward seat axis. Intentional fast head turns
 * (above `turnMaxRateDegPerSec` or without lateral accel) are never treated as
 * vehicle motion.
 *
 * Workspace recentering uses an angular deadband cone (`±turnDeadbandDeg`,
 * default `±6°`): inside the cone the workspace target snaps to the forward
 * seat axis; outside the cone the user's seat-relative yaw is preserved. The
 * caller's exponential smooth-follow slerp removes any discontinuity at the
 * cone edge.
 *
 * `update` / `updateLateral` are allocation-free once the caller supplies a
 * reusable [TurnCompensationOut].
 */
class VehicleTurnCompensator(
    var config: TravelStabilizerConfig = TravelStabilizerConfig(),
) {
    /** Integrated vehicle heading removed from raw head yaw (degrees). */
    var vehicleHeadingDeg: Double = 0.0
        private set

    /** Low-pass filtered head/vehicle yaw rate (deg/s). */
    var vehicleYawRateDegPerSec: Double = 0.0
        private set

    /** Low-pass filtered lateral acceleration (g, right positive). */
    var lateralAccelG: Double = 0.0
        private set

    /** Smoothed confidence that a real vehicle turn is underway, `[0, 1]`. */
    var turnConfidence: Double = 0.0
        private set

    /** Continuous time turn evidence has been sustained (seconds). */
    var sustainedTurnSec: Double = 0.0
        private set

    /** True while vehicle turn compensation is active. */
    var vehicleTurnActive: Boolean = false
        private set

    /** True when head motion looks like a deliberate user head turn. */
    var intentionalHeadTurn: Boolean = false
        private set

    /** Last computed head yaw relative to the forward seat axis (degrees). */
    var seatRelativeYawDeg: Double = 0.0
        private set

    private var prevHeadYawDeg: Double = Double.NaN
    private var sourceRateLpDegPerSec: Double = 0.0

    /** Resets all filter, detection and integration state. */
    fun reset() {
        vehicleHeadingDeg = 0.0
        vehicleYawRateDegPerSec = 0.0
        lateralAccelG = 0.0
        turnConfidence = 0.0
        sustainedTurnSec = 0.0
        vehicleTurnActive = false
        intentionalHeadTurn = false
        seatRelativeYawDeg = 0.0
        prevHeadYawDeg = Double.NaN
        sourceRateLpDegPerSec = 0.0
    }

    /**
     * Updates using the three-axis linear acceleration array `[right, up, forward]`
     * in g. Only the lateral `[0]` component confirms centripetal acceleration.
     * Returns `false` for invalid input without mutating any state.
     */
    fun update(
        headYawDeg: Double,
        linearAccelG: DoubleArray,
        dtSec: Double,
        out: TurnCompensationOut,
    ): Boolean {
        if (linearAccelG.size < 3) return false
        return updateLateral(headYawDeg, linearAccelG[0], dtSec, out)
    }

    /**
     * Scalar hot-path update: [lateralAccelG] is right-positive lateral
     * acceleration in g. Returns `false` for non-finite input or `dtSec <= 0`
     * without mutating any state.
     */
    fun updateLateral(
        headYawDeg: Double,
        lateralAccelG: Double,
        dtSec: Double,
        out: TurnCompensationOut,
    ): Boolean = updateWithSourceRate(headYawDeg, lateralAccelG, Double.NaN, dtSec, out)

    /**
     * Variant used by [TravelHorizonStabilizer] that additionally receives the
     * unsmoothed source yaw rate from the raw tracker input.
     *
     * The source rate is low-passed on a short window so cabin vibration is
     * averaged out, then a sustained rate beyond `turnMaxRateDegPerSec`
     * vetoes vehicle attribution so a deliberate 13°/s+ head turn is never
     * misclassified as a slow vehicle turn while the vibration filter is still
     * catching up.
     */
    fun updateWithSourceRate(
        headYawDeg: Double,
        lateralAccelG: Double,
        sourceYawRateDegPerSec: Double,
        dtSec: Double,
        out: TurnCompensationOut,
    ): Boolean {
        if (!headYawDeg.isFinite() || !lateralAccelG.isFinite() || !dtSec.isFinite() || dtSec <= 0.0) {
            return false
        }
        if (sourceYawRateDegPerSec.isNaN()) {
            // NaN sentinel means "derive the source rate from headYawDeg".
        } else if (!sourceYawRateDegPerSec.isFinite()) {
            return false
        }
        val yaw = wrapTravelDegrees(headYawDeg)
        val lat = clampTravel(lateralAccelG, -16.0, 16.0)

        if (prevHeadYawDeg.isNaN()) {
            prevHeadYawDeg = yaw
            this.lateralAccelG = lat
            vehicleYawRateDegPerSec = 0.0
            vehicleTurnActive = false
            intentionalHeadTurn = false
            sourceRateLpDegPerSec = 0.0
        } else {
            val filteredRate = wrapTravelDegrees(yaw - prevHeadYawDeg) / dtSec
            prevHeadYawDeg = yaw
            val boundedFilteredRate = clampTravel(filteredRate, -2000.0, 2000.0)
            val sourceRate = if (sourceYawRateDegPerSec.isNaN()) {
                boundedFilteredRate
            } else {
                clampTravel(sourceYawRateDegPerSec, -2000.0, 2000.0)
            }

            val rateAlpha = expTravelAlpha(dtSec, config.turnRateTauSec)
            vehicleYawRateDegPerSec += rateAlpha * (boundedFilteredRate - vehicleYawRateDegPerSec)

            val latAlpha = expTravelAlpha(dtSec, config.lateralAccelTauSec)
            this.lateralAccelG += latAlpha * (lat - this.lateralAccelG)

            val rateAbs = abs(vehicleYawRateDegPerSec)
            val latAbs = abs(this.lateralAccelG)
            val rateInBand = rateAbs >= config.turnMinRateDegPerSec &&
                rateAbs <= config.turnMaxRateDegPerSec
            val signMatch = vehicleYawRateDegPerSec * this.lateralAccelG > 0.0
            val lateralStrongEnough = latAbs >= config.lateralAccelThresholdG
            val sourceGateTau = min(config.turnRateTauSec, 0.15)
            sourceRateLpDegPerSec += expTravelAlpha(dtSec, sourceGateTau) *
                (sourceRate - sourceRateLpDegPerSec)
            val rawRateBurst = abs(sourceRateLpDegPerSec) > config.turnMaxRateDegPerSec * 1.05
            val candidate = rateInBand && lateralStrongEnough && signMatch && !rawRateBurst

            if (candidate) {
                sustainedTurnSec = min(sustainedTurnSec + dtSec, 60.0)
            } else {
                sustainedTurnSec = max(0.0, sustainedTurnSec - dtSec * 2.0)
            }

            val targetConfidence = if (candidate) 1.0 else 0.0
            val confidenceTau = when {
                targetConfidence > turnConfidence -> config.turnAttackTauSec
                rawRateBurst -> config.turnReleaseTauSec * 0.25
                else -> config.turnReleaseTauSec
            }
            turnConfidence += expTravelAlpha(dtSec, confidenceTau) *
                (targetConfidence - turnConfidence)
            turnConfidence = clampTravel(turnConfidence, 0.0, 1.0)

            vehicleTurnActive = turnConfidence >= config.turnConfidenceThreshold &&
                sustainedTurnSec >= config.minTurnSustainSec

            if (vehicleTurnActive) {
                vehicleHeadingDeg = wrapTravelDegrees(
                    vehicleHeadingDeg + vehicleYawRateDegPerSec * dtSec,
                )
            }

            intentionalHeadTurn = !vehicleTurnActive &&
                rateAbs >= config.turnMinRateDegPerSec &&
                (!candidate || rawRateBurst || rateAbs > config.turnMaxRateDegPerSec)
        }

        seatRelativeYawDeg = wrapTravelDegrees(yaw - vehicleHeadingDeg)
        val withinDeadband = abs(seatRelativeYawDeg) <= config.turnDeadbandDeg
        val gatedTargetYaw = if (withinDeadband) 0.0 else seatRelativeYawDeg
        val correction = wrapTravelDegrees(gatedTargetYaw - seatRelativeYawDeg)

        out.seatRelativeYawDeg = seatRelativeYawDeg
        out.gatedYawDeg = gatedTargetYaw
        out.recenterCorrectionDeg = correction
        out.vehicleHeadingDeg = vehicleHeadingDeg
        out.vehicleYawRateDegPerSec = vehicleYawRateDegPerSec
        out.lateralAccelG = this.lateralAccelG
        out.turnConfidence = turnConfidence
        out.vehicleTurnActive = vehicleTurnActive
        out.intentionalHeadTurn = intentionalHeadTurn
        return true
    }
}

// ── Motion-sickness comfort guard ───────────────────────────────────────────

/**
 * Tracks RMS removed angular vibration and RMS cabin jerk and recommends
 * comfort interventions when turbulence spikes:
 *
 * - tighten the FOV margin by `recommendedFovTightenDeg`,
 * - enable peripheral horizon dots (`horizonDotsEnabled`),
 * - reduce window motion (`reduceWindowMotion` / `windowMotionScale`).
 *
 * `updateFromVibration` is allocation-free. [snapshot] allocates an immutable
 * [MotionComfortScore] suitable for telemetry and tests.
 */
class MotionComfortGuard(
    var config: TravelStabilizerConfig = TravelStabilizerConfig(),
) {
    /** RMS removed angular vibration in degrees. */
    var rmsVibrationDeg: Double = 0.0
        private set

    /** RMS cabin jerk in g/s. */
    var rmsCabinJerkGPerSec: Double = 0.0
        private set

    /** Normalized turbulence in `[0, 1]`. */
    var turbulenceLevel: Double = 0.0
        private set

    /** Overall comfort in `[0, 1]`. */
    var comfortScore: Double = 1.0
        private set

    /** Recommended FOV margin tightening in degrees. */
    var recommendedFovTightenDeg: Double = 0.0
        private set

    /** Recommended window animation multiplier. */
    var windowMotionScale: Double = 1.0
        private set

    /** Whether peripheral horizon dots are recommended. */
    var horizonDotsEnabled: Boolean = false
        private set

    /** Whether window motion reduction is recommended. */
    var reduceWindowMotion: Boolean = false
        private set

    private var vibSquareAvg: Double = 0.0
    private var jerkSquareAvg: Double = 0.0
    private var accelLpX: Double = 0.0
    private var accelLpY: Double = 0.0
    private var accelLpZ: Double = 0.0
    private var prevHfX: Double = 0.0
    private var prevHfY: Double = 0.0
    private var prevHfZ: Double = 0.0
    private var accelInitialized: Boolean = false
    private var prevHfValid: Boolean = false

    /** Resets estimators and recommendations to calm defaults. */
    fun reset() {
        rmsVibrationDeg = 0.0
        rmsCabinJerkGPerSec = 0.0
        turbulenceLevel = 0.0
        comfortScore = 1.0
        recommendedFovTightenDeg = 0.0
        windowMotionScale = 1.0
        horizonDotsEnabled = false
        reduceWindowMotion = false
        vibSquareAvg = 0.0
        jerkSquareAvg = 0.0
        accelLpX = 0.0
        accelLpY = 0.0
        accelLpZ = 0.0
        prevHfX = 0.0
        prevHfY = 0.0
        prevHfZ = 0.0
        accelInitialized = false
        prevHfValid = false
    }

    /**
     * Feeds one step of removed angular vibration (degrees) and three-axis
     * linear acceleration `[right, up, forward]` in g.
     *
     * Returns `false` and leaves state untouched for non-finite inputs or
     * non-positive `dtSec`.
     */
    fun updateFromVibration(
        removedYawDeg: Double,
        removedPitchDeg: Double,
        removedRollDeg: Double,
        rightAccelG: Double,
        upAccelG: Double,
        forwardAccelG: Double,
        dtSec: Double,
    ): Boolean {
        if (!removedYawDeg.isFinite() || !removedPitchDeg.isFinite() || !removedRollDeg.isFinite()) {
            return false
        }
        if (!rightAccelG.isFinite() || !upAccelG.isFinite() || !forwardAccelG.isFinite()) {
            return false
        }
        if (!dtSec.isFinite() || dtSec <= 0.0) return false

        val ax = clampTravel(rightAccelG, -20.0, 20.0)
        val ay = clampTravel(upAccelG, -20.0, 20.0)
        val az = clampTravel(forwardAccelG, -20.0, 20.0)

        if (!accelInitialized) {
            accelLpX = ax
            accelLpY = ay
            accelLpZ = az
            prevHfX = 0.0
            prevHfY = 0.0
            prevHfZ = 0.0
            accelInitialized = true
            prevHfValid = false
        }

        val accelAlpha = expTravelAlpha(dtSec, config.linearAccelFilterTauSec)
        accelLpX += accelAlpha * (ax - accelLpX)
        accelLpY += accelAlpha * (ay - accelLpY)
        accelLpZ += accelAlpha * (az - accelLpZ)

        val hfX = ax - accelLpX
        val hfY = ay - accelLpY
        val hfZ = az - accelLpZ

        var jerkXSq = 0.0
        var jerkYSq = 0.0
        var jerkZSq = 0.0
        if (prevHfValid) {
            val jerkX = clampTravel((hfX - prevHfX) / dtSec, -20.0, 20.0)
            val jerkY = clampTravel((hfY - prevHfY) / dtSec, -20.0, 20.0)
            val jerkZ = clampTravel((hfZ - prevHfZ) / dtSec, -20.0, 20.0)
            jerkXSq = jerkX * jerkX
            jerkYSq = jerkY * jerkY
            jerkZSq = jerkZ * jerkZ
        }
        prevHfX = hfX
        prevHfY = hfY
        prevHfZ = hfZ
        prevHfValid = true

        val resYaw = clampTravel(removedYawDeg, -20.0, 20.0)
        val resPitch = clampTravel(removedPitchDeg, -20.0, 20.0)
        val resRoll = clampTravel(removedRollDeg, -20.0, 20.0)
        val vibSq = (resYaw * resYaw + resPitch * resPitch + resRoll * resRoll) / 3.0
        val jerkSq = (jerkXSq + jerkYSq + jerkZSq) / 3.0

        val currentVibSq = max(0.0, vibSquareAvg)
        val targetVibRms = sqrt(max(0.0, vibSq))
        val vibTau = if (vibSq > currentVibSq) {
            config.comfortAttackTauSec
        } else {
            config.comfortReleaseTauSec
        }
        vibSquareAvg += expTravelAlpha(dtSec, vibTau) * (vibSq - vibSquareAvg)

        val currentJerkSq = max(0.0, jerkSquareAvg)
        val jerkTau = if (jerkSq > currentJerkSq) {
            config.comfortAttackTauSec
        } else {
            config.comfortReleaseTauSec
        }
        jerkSquareAvg += expTravelAlpha(dtSec, jerkTau) * (jerkSq - jerkSquareAvg)

        rmsVibrationDeg = sqrt(max(0.0, vibSquareAvg))
        rmsCabinJerkGPerSec = sqrt(max(0.0, jerkSquareAvg))

        val vibNorm = rmsVibrationDeg / config.vibrationRefDeg
        val jerkNorm = rmsCabinJerkGPerSec / config.jerkRefGPerSec
        val rawTurbulence = clampTravel(max(vibNorm, jerkNorm), 0.0, 1.0)

        val previousTurbulence = turbulenceLevel
        val turbulenceTau = if (rawTurbulence > previousTurbulence) {
            config.comfortAttackTauSec
        } else {
            config.comfortReleaseTauSec
        }
        turbulenceLevel = clampTravel(
            turbulenceLevel + expTravelAlpha(dtSec, turbulenceTau) * (rawTurbulence - turbulenceLevel),
            0.0,
            1.0,
        )
        comfortScore = clampTravel(1.0 - turbulenceLevel, 0.0, 1.0)

        val fovFactor = smoothStepTravel(0.25, 0.90, turbulenceLevel)
        recommendedFovTightenDeg = config.fovTightenMaxDeg * fovFactor
        horizonDotsEnabled = turbulenceLevel >= config.horizonDotsThreshold
        reduceWindowMotion = turbulenceLevel >= config.windowMotionThreshold
        val motionRange = 1.0 - config.windowMotionThreshold
        val motionT = if (motionRange > TRAVEL_EPSILON) {
            clampTravel((turbulenceLevel - config.windowMotionThreshold) / motionRange, 0.0, 1.0)
        } else {
            if (reduceWindowMotion) 1.0 else 0.0
        }
        windowMotionScale = 1.0 - motionT * (1.0 - config.windowMotionMinScale)
        return true
    }

    /** Allocates an immutable comfort snapshot for telemetry and tests. */
    fun snapshot(): MotionComfortScore = MotionComfortScore(
        comfortScore = comfortScore,
        rmsVibrationDeg = rmsVibrationDeg,
        rmsCabinJerkGPerSec = rmsCabinJerkGPerSec,
        turbulenceLevel = turbulenceLevel,
        recommendedFovTightenDeg = recommendedFovTightenDeg,
        horizonDotsEnabled = horizonDotsEnabled,
        reduceWindowMotion = reduceWindowMotion,
        windowMotionScale = windowMotionScale,
    )
}

// ── Main stabilizer ─────────────────────────────────────────────────────────

/**
 * Travel / airplane / train / car 3DoF horizon-locked smooth-follow stabilizer.
 *
 * Pipeline for each [step]:
 * 1. Sanitize inputs and reject non-finite values without touching state.
 * 2. Complementary second-order low-pass: a cascaded two-pole filter at
 *    `vibrationCutoffHz` rejects `1.5–15 Hz` cabin vibration; when sustained
 *    head velocity proves an intentional head turn, the filter blends toward
 *    the raw orientation and raises its cutoff to `crispCutoffHz` so head
 *    turns stay crisp.
 * 3. [VehicleTurnCompensator] removes slow sustained banked/curved vehicle
 *    turns and applies a `±6°` recenter deadband around the seat axis.
 * 4. Horizon-level lock estimates sustained cabin roll/pitch and cancels it
 *    so movies and terminals stay level during a 25° aircraft bank.
 * 5. Exponential smooth-follow quaternion slerp removes deadband edges.
 * 6. [MotionComfortGuard] measures removed vibration RMS and cabin jerk and
 *    publishes FOV/dot/window-motion recommendations.
 *
 * The `step` hot path performs no heap allocation: all filter state lives in
 * primitives and all outputs are written into the caller's reusable
 * [TravelStabilizedPose]. Telemetry [state] snapshots are allocated only on a
 * throttled cadence (`snapshotPublishIntervalSec`, default 4 Hz) or on
 * discrete flag transitions; set `autoPublishState = false` and call
 * [publishState] manually for strictly allocation-free stepping.
 */
class TravelHorizonStabilizer(
    initialMode: TravelVehicleMode = TravelVehicleMode.DEFAULT,
    initialConfig: TravelStabilizerConfig? = null,
) {
    /** Active vehicle context. */
    var mode: TravelVehicleMode = initialMode
        private set

    /** Effective tuning applied to all sub-components. */
    var config: TravelStabilizerConfig = initialConfig ?: initialMode.defaultConfig()
        private set

    /** Turn detector / seat-axis recenter compensator. */
    val turnCompensator: VehicleTurnCompensator = VehicleTurnCompensator(config)

    /** Turbulence RMS and motion-comfort guard. */
    val comfortGuard: MotionComfortGuard = MotionComfortGuard(config)

    private val _state = MutableStateFlow(
        TravelStabilizerState(mode = initialMode, initialized = false),
    )
    /** Throttled immutable telemetry snapshot of the stabilizer. */
    val state: StateFlow<TravelStabilizerState> = _state.asStateFlow()

    private val turnOut = TurnCompensationOut()
    private val latestPose = TravelStabilizedPose()

    // Vibration filter state (cascaded two-pole per axis).
    private var lpYaw1 = 0.0
    private var lpYaw2 = 0.0
    private var lpPitch1 = 0.0
    private var lpPitch2 = 0.0
    private var lpRoll1 = 0.0
    private var lpRoll2 = 0.0
    private var velLpYaw = 0.0
    private var velLpPitch = 0.0
    private var velLpRoll = 0.0
    private var prevRawYaw = 0.0
    private var prevRawPitch = 0.0
    private var prevRawRoll = 0.0
    private var vibrationIntent = 0.0
    private var initialized = false

    // Horizon tilt estimator state.
    private var vehicleRollEst = 0.0
    private var vehiclePitchEst = 0.0

    // Smooth-follow slerp orientation state.
    private var qW = 1.0
    private var qX = 0.0
    private var qY = 0.0
    private var qZ = 0.0
    private var orientationInitialized = false

    // Telemetry throttling state.
    private var simTimeSec = 0.0
    private var lastPublishTimeSec = -1.0
    private var lastPublishedTurnActive = false
    private var lastPublishedDots = false
    private var lastPublishedReduceMotion = false

    init {
        applyConfigToComponents()
    }

    private fun applyConfigToComponents() {
        turnCompensator.config = config
        comfortGuard.config = config
    }

    /** Switches vehicle mode and applies its preset (or [overrideConfig]). */
    fun setMode(newMode: TravelVehicleMode, overrideConfig: TravelStabilizerConfig? = null) {
        mode = newMode
        config = overrideConfig ?: newMode.defaultConfig()
        applyConfigToComponents()
        resetDynamics()
        publishState()
    }

    /** Replaces tuning while keeping the current mode label. */
    fun updateConfig(newConfig: TravelStabilizerConfig) {
        config = newConfig
        applyConfigToComponents()
        publishState()
    }

    /** Clears filter, turn, comfort and orientation state. */
    fun reset() {
        resetDynamics()
        publishState()
    }

    private fun resetDynamics() {
        lpYaw1 = 0.0
        lpYaw2 = 0.0
        lpPitch1 = 0.0
        lpPitch2 = 0.0
        lpRoll1 = 0.0
        lpRoll2 = 0.0
        velLpYaw = 0.0
        velLpPitch = 0.0
        velLpRoll = 0.0
        prevRawYaw = 0.0
        prevRawPitch = 0.0
        prevRawRoll = 0.0
        vibrationIntent = 0.0
        initialized = false
        vehicleRollEst = 0.0
        vehiclePitchEst = 0.0
        qW = 1.0
        qX = 0.0
        qY = 0.0
        qZ = 0.0
        orientationInitialized = false
        simTimeSec = 0.0
        lastPublishTimeSec = -1.0
        lastPublishedTurnActive = false
        lastPublishedDots = false
        lastPublishedReduceMotion = false
        turnCompensator.reset()
        comfortGuard.reset()
        turnOut.reset()
        latestPose.reset()
    }

    /**
     * Processes one head-pose sample.
     *
     * @param headYawDeg world/IMU head yaw in degrees (right positive).
     * @param headPitchDeg head pitch in degrees (up positive).
     * @param headRollDeg head roll in degrees (right ear toward right shoulder positive).
     * @param linearAccelG `[right, up, forward]` linear acceleration in g;
     *   `[0]` is the centripetal lateral channel used for turn detection.
     * @param dtSec sample interval in seconds; must be finite and positive.
     * @param outPose reusable output buffer written with the stabilized pose.
     * @return `true` when processed; `false` for non-finite/oversized-missing
     *   input or non-positive `dtSec`, leaving all state and [outPose] untouched.
     */
    fun step(
        headYawDeg: Double,
        headPitchDeg: Double,
        headRollDeg: Double,
        linearAccelG: DoubleArray,
        dtSec: Double,
        outPose: TravelStabilizedPose,
    ): Boolean {
        if (linearAccelG.size < 3) return false
        return stepPrimitive(
            headYawDeg = headYawDeg,
            headPitchDeg = headPitchDeg,
            headRollDeg = headRollDeg,
            accelRightG = linearAccelG[0],
            accelUpG = linearAccelG[1],
            accelForwardG = linearAccelG[2],
            dtSec = dtSec,
            outPose = outPose,
        )
    }

    /**
     * Convenience overload accepting a [Triple] `(right, up, forward)` in g.
     * Allocation-free for pre-created triples.
     */
    fun step(
        headYawDeg: Double,
        headPitchDeg: Double,
        headRollDeg: Double,
        linearAccelG: Triple<Double, Double, Double>,
        dtSec: Double,
        outPose: TravelStabilizedPose,
    ): Boolean = stepPrimitive(
        headYawDeg = headYawDeg,
        headPitchDeg = headPitchDeg,
        headRollDeg = headRollDeg,
        accelRightG = linearAccelG.first,
        accelUpG = linearAccelG.second,
        accelForwardG = linearAccelG.third,
        dtSec = dtSec,
        outPose = outPose,
    )

    private fun stepPrimitive(
        headYawDeg: Double,
        headPitchDeg: Double,
        headRollDeg: Double,
        accelRightG: Double,
        accelUpG: Double,
        accelForwardG: Double,
        dtSec: Double,
        outPose: TravelStabilizedPose,
    ): Boolean {
        if (!headYawDeg.isFinite() || !headPitchDeg.isFinite() || !headRollDeg.isFinite()) {
            return false
        }
        if (!accelRightG.isFinite() || !accelUpG.isFinite() || !accelForwardG.isFinite()) {
            return false
        }
        if (!dtSec.isFinite() || dtSec <= 0.0) return false

        val cfg = config
        val rawYaw = wrapTravelDegrees(headYawDeg)
        val rawPitch = clampTravel(headPitchDeg, -cfg.maxPitchDeg, cfg.maxPitchDeg)
        val rawRoll = clampTravel(
            wrapTravelDegrees(headRollDeg),
            -cfg.maxRollDeg,
            cfg.maxRollDeg,
        )
        val ax = clampTravel(accelRightG, -20.0, 20.0)
        val ay = clampTravel(accelUpG, -20.0, 20.0)
        val az = clampTravel(accelForwardG, -20.0, 20.0)

        if (!initialized) {
            lpYaw1 = rawYaw
            lpYaw2 = rawYaw
            lpPitch1 = rawPitch
            lpPitch2 = rawPitch
            lpRoll1 = rawRoll
            lpRoll2 = rawRoll
            prevRawYaw = rawYaw
            prevRawPitch = rawPitch
            prevRawRoll = rawRoll
            velLpYaw = 0.0
            velLpPitch = 0.0
            velLpRoll = 0.0
            vibrationIntent = 0.0
            vehicleRollEst = 0.0
            vehiclePitchEst = 0.0
            initialized = true
        }

        // ── 1. High-frequency vibration filter with crisp complementary path ──
        val rawVelYaw = clampTravel(wrapTravelDegrees(rawYaw - prevRawYaw) / dtSec, -2000.0, 2000.0)
        val rawVelPitch = clampTravel((rawPitch - prevRawPitch) / dtSec, -2000.0, 2000.0)
        val rawVelRoll = clampTravel((rawRoll - prevRawRoll) / dtSec, -2000.0, 2000.0)
        prevRawYaw = rawYaw
        prevRawPitch = rawPitch
        prevRawRoll = rawRoll

        val velocityAlpha = expTravelAlpha(dtSec, cfg.crispVelocityTauSec)
        velLpYaw += velocityAlpha * (rawVelYaw - velLpYaw)
        velLpPitch += velocityAlpha * (rawVelPitch - velLpPitch)
        velLpRoll += velocityAlpha * (rawVelRoll - velLpRoll)

        val sustainedVelocity = max(
            abs(velLpYaw),
            max(abs(velLpPitch), abs(velLpRoll)),
        )
        val velocitySpan = max(cfg.crispVelocityThresholdDegPerSec * 0.75, 1e-6)
        val targetIntent = clampTravel(
            (sustainedVelocity - cfg.crispVelocityThresholdDegPerSec) / velocitySpan,
            0.0,
            1.0,
        )
        vibrationIntent += expTravelAlpha(dtSec, cfg.crispIntentTauSec) *
            (targetIntent - vibrationIntent)
        vibrationIntent = clampTravel(vibrationIntent, 0.0, 1.0)

        val effectiveCutoff = cfg.vibrationCutoffHz +
            vibrationIntent * (cfg.crispCutoffHz - cfg.vibrationCutoffHz)
        val lpAlpha = cutoffTravelAlpha(effectiveCutoff, dtSec)
        lpYaw1 += lpAlpha * (rawYaw - lpYaw1)
        lpYaw2 += lpAlpha * (lpYaw1 - lpYaw2)
        lpPitch1 += lpAlpha * (rawPitch - lpPitch1)
        lpPitch2 += lpAlpha * (lpPitch1 - lpPitch2)
        lpRoll1 += lpAlpha * (rawRoll - lpRoll1)
        lpRoll2 += lpAlpha * (lpRoll1 - lpRoll2)

        val filteredYaw = lpYaw2 + vibrationIntent * (rawYaw - lpYaw2)
        val filteredPitch = lpPitch2 + vibrationIntent * (rawPitch - lpPitch2)
        val filteredRoll = lpRoll2 + vibrationIntent * (rawRoll - lpRoll2)

        val removedYaw = rawYaw - filteredYaw
        val removedPitch = rawPitch - filteredPitch
        val removedRoll = rawRoll - filteredRoll

        // ── 2. Vehicle turn compensation + deadband recenter ────────────────
        turnCompensator.updateWithSourceRate(filteredYaw, ax, rawVelYaw, dtSec, turnOut)

        // ── 3. Horizon-level lock: cancel sustained cabin roll/pitch ─────────
        val tiltAlpha = expTravelAlpha(dtSec, cfg.horizonTiltTauSec)
        vehicleRollEst += tiltAlpha * (filteredRoll - vehicleRollEst)
        vehiclePitchEst += tiltAlpha * (filteredPitch - vehiclePitchEst)
        val horizonStrength = cfg.horizonLockStrength
        val lockedRoll = filteredRoll - horizonStrength * vehicleRollEst
        val lockedPitch = filteredPitch - horizonStrength * vehiclePitchEst
        val horizonLockActive = horizonStrength > 0.0

        // ── 4. Exponential smooth-follow slerp toward gated target ───────────
        val targetYaw = turnOut.gatedYawDeg
        val targetPitch = lockedPitch
        val targetRoll = lockedRoll

        val halfYaw = 0.5 * targetYaw * TRAVEL_DEG_TO_RAD
        val halfPitch = 0.5 * targetPitch * TRAVEL_DEG_TO_RAD
        val halfRoll = 0.5 * targetRoll * TRAVEL_DEG_TO_RAD
        val cy = cos(halfYaw)
        val sy = sin(halfYaw)
        val cp = cos(halfPitch)
        val sp = sin(halfPitch)
        val cr = cos(halfRoll)
        val sr = sin(halfRoll)

        // q = qYaw * qPitch * qRoll in (w, x, y, z) order.
        val tw = cy * cp * cr + sy * sp * sr
        val tx = cy * sp * cr + sy * cp * sr
        val ty = sy * cp * cr - cy * sp * sr
        val tz = cy * cp * sr - sy * sp * cr

        if (!orientationInitialized) {
            qW = tw
            qX = tx
            qY = ty
            qZ = tz
            orientationInitialized = true
        } else {
            // Intentional head motion stays crisp: the smooth-follow time
            // constant shrinks while the crisp complementary path is engaged.
            val followTau = cfg.recenterFollowTauSec * (1.0 - 0.75 * vibrationIntent)
            val blend = expTravelAlpha(dtSec, followTau)
            var dot = qW * tw + qX * tx + qY * ty + qZ * tz
            var dw = tw
            var dx = tx
            var dy = ty
            var dz = tz
            if (dot < 0.0) {
                dot = -dot
                dw = -dw
                dx = -dx
                dy = -dy
                dz = -dz
            }
            if (dot > 0.9995) {
                qW += blend * (dw - qW)
                qX += blend * (dx - qX)
                qY += blend * (dy - qY)
                qZ += blend * (dz - qZ)
            } else {
                val clampedDot = clampTravel(dot, -1.0, 1.0)
                val theta = acos(clampedDot)
                val sinTheta = sin(theta)
                if (sinTheta < 1e-8) {
                    qW += blend * (dw - qW)
                    qX += blend * (dx - qX)
                    qY += blend * (dy - qY)
                    qZ += blend * (dz - qZ)
                } else {
                    val weightFrom = sin((1.0 - blend) * theta) / sinTheta
                    val weightTo = sin(blend * theta) / sinTheta
                    qW = weightFrom * qW + weightTo * dw
                    qX = weightFrom * qX + weightTo * dx
                    qY = weightFrom * qY + weightTo * dy
                    qZ = weightFrom * qZ + weightTo * dz
                }
            }
            val norm = sqrt(qW * qW + qX * qX + qY * qY + qZ * qZ)
            if (norm > 1e-9) {
                val invNorm = 1.0 / norm
                qW *= invNorm
                qX *= invNorm
                qY *= invNorm
                qZ *= invNorm
            } else {
                qW = 1.0
                qX = 0.0
                qY = 0.0
                qZ = 0.0
            }
        }

        val qXX = qX * qX
        val qYY = qY * qY
        val qZZ = qZ * qZ
        val sinPitch = clampTravel(
            2.0 * (qW * qX - qY * qZ),
            -0.999999,
            0.999999,
        )
        val outPitch = asin(sinPitch) * TRAVEL_RAD_TO_DEG
        val outYaw = atan2(
            2.0 * (qX * qZ + qW * qY),
            1.0 - 2.0 * (qXX + qYY),
        ) * TRAVEL_RAD_TO_DEG
        val outRoll = atan2(
            2.0 * (qX * qY + qW * qZ),
            1.0 - 2.0 * (qXX + qZZ),
        ) * TRAVEL_RAD_TO_DEG

        // ── 5. Motion-sickness comfort guard ────────────────────────────────
        comfortGuard.updateFromVibration(
            removedYawDeg = removedYaw,
            removedPitchDeg = removedPitch,
            removedRollDeg = removedRoll,
            rightAccelG = ax,
            upAccelG = ay,
            forwardAccelG = az,
            dtSec = dtSec,
        )

        // ── 6. Write reusable outputs (zero allocation) ──────────────────────
        outPose.yawDeg = wrapTravelDegrees(outYaw)
        outPose.pitchDeg = clampTravel(outPitch, -cfg.maxPitchDeg, cfg.maxPitchDeg)
        outPose.rollDeg = wrapTravelDegrees(outRoll)
        outPose.rawYawDeg = rawYaw
        outPose.rawPitchDeg = rawPitch
        outPose.rawRollDeg = rawRoll
        outPose.vehicleHeadingDeg = turnCompensator.vehicleHeadingDeg
        outPose.vehicleRollDeg = vehicleRollEst
        outPose.vehiclePitchDeg = vehiclePitchEst
        outPose.vehicleYawRateDegPerSec = turnCompensator.vehicleYawRateDegPerSec
        outPose.lateralAccelG = turnCompensator.lateralAccelG
        outPose.turnConfidence = turnCompensator.turnConfidence
        outPose.seatRelativeYawDeg = turnCompensator.seatRelativeYawDeg
        outPose.recenterCorrectionDeg = turnOut.recenterCorrectionDeg
        outPose.vibrationFilterIntent = vibrationIntent
        outPose.vibrationRmsDeg = comfortGuard.rmsVibrationDeg
        outPose.cabinJerkRmsGPerSec = comfortGuard.rmsCabinJerkGPerSec
        outPose.comfortScore = comfortGuard.comfortScore
        outPose.turbulenceLevel = comfortGuard.turbulenceLevel
        outPose.recommendedFovTightenDeg = comfortGuard.recommendedFovTightenDeg
        outPose.windowMotionScale = comfortGuard.windowMotionScale
        outPose.horizonDotsEnabled = comfortGuard.horizonDotsEnabled
        outPose.reduceWindowMotion = comfortGuard.reduceWindowMotion
        outPose.vehicleTurnActive = turnCompensator.vehicleTurnActive
        outPose.intentionalHeadTurn = turnCompensator.intentionalHeadTurn
        outPose.horizonLockActive = horizonLockActive
        outPose.initialized = true

        copyPose(latestPose, outPose)

        simTimeSec += dtSec
        val flagsChanged = latestPose.vehicleTurnActive != lastPublishedTurnActive ||
            latestPose.horizonDotsEnabled != lastPublishedDots ||
            latestPose.reduceWindowMotion != lastPublishedReduceMotion
        val dueForSnapshot = lastPublishTimeSec < 0.0 ||
            simTimeSec - lastPublishTimeSec >= cfg.snapshotPublishIntervalSec
        if (cfg.autoPublishState && (dueForSnapshot || flagsChanged)) {
            publishState()
        }
        return true
    }

    private fun copyPose(destination: TravelStabilizedPose, source: TravelStabilizedPose) {
        destination.yawDeg = source.yawDeg
        destination.pitchDeg = source.pitchDeg
        destination.rollDeg = source.rollDeg
        destination.rawYawDeg = source.rawYawDeg
        destination.rawPitchDeg = source.rawPitchDeg
        destination.rawRollDeg = source.rawRollDeg
        destination.vehicleHeadingDeg = source.vehicleHeadingDeg
        destination.vehicleRollDeg = source.vehicleRollDeg
        destination.vehiclePitchDeg = source.vehiclePitchDeg
        destination.vehicleYawRateDegPerSec = source.vehicleYawRateDegPerSec
        destination.lateralAccelG = source.lateralAccelG
        destination.turnConfidence = source.turnConfidence
        destination.seatRelativeYawDeg = source.seatRelativeYawDeg
        destination.recenterCorrectionDeg = source.recenterCorrectionDeg
        destination.vibrationFilterIntent = source.vibrationFilterIntent
        destination.vibrationRmsDeg = source.vibrationRmsDeg
        destination.cabinJerkRmsGPerSec = source.cabinJerkRmsGPerSec
        destination.comfortScore = source.comfortScore
        destination.turbulenceLevel = source.turbulenceLevel
        destination.recommendedFovTightenDeg = source.recommendedFovTightenDeg
        destination.windowMotionScale = source.windowMotionScale
        destination.horizonDotsEnabled = source.horizonDotsEnabled
        destination.reduceWindowMotion = source.reduceWindowMotion
        destination.vehicleTurnActive = source.vehicleTurnActive
        destination.intentionalHeadTurn = source.intentionalHeadTurn
        destination.horizonLockActive = source.horizonLockActive
        destination.initialized = source.initialized
    }

    /**
     * Publishes an immutable snapshot to [state]. Call manually when
     * `autoPublishState` is disabled or when immediate telemetry is needed.
     */
    fun publishState() {
        val pose = latestPose
        val comfort = MotionComfortScore(
            comfortScore = comfortGuard.comfortScore,
            rmsVibrationDeg = comfortGuard.rmsVibrationDeg,
            rmsCabinJerkGPerSec = comfortGuard.rmsCabinJerkGPerSec,
            turbulenceLevel = comfortGuard.turbulenceLevel,
            recommendedFovTightenDeg = comfortGuard.recommendedFovTightenDeg,
            horizonDotsEnabled = comfortGuard.horizonDotsEnabled,
            reduceWindowMotion = comfortGuard.reduceWindowMotion,
            windowMotionScale = comfortGuard.windowMotionScale,
        )
        val snapshot = TravelStabilizerState(
            mode = mode,
            initialized = pose.initialized,
            yawDeg = pose.yawDeg,
            pitchDeg = pose.pitchDeg,
            rollDeg = pose.rollDeg,
            rawYawDeg = pose.rawYawDeg,
            rawPitchDeg = pose.rawPitchDeg,
            rawRollDeg = pose.rawRollDeg,
            vehicleHeadingDeg = pose.vehicleHeadingDeg,
            vehicleRollDeg = pose.vehicleRollDeg,
            vehiclePitchDeg = pose.vehiclePitchDeg,
            vehicleYawRateDegPerSec = pose.vehicleYawRateDegPerSec,
            lateralAccelG = pose.lateralAccelG,
            turnConfidence = pose.turnConfidence,
            seatRelativeYawDeg = pose.seatRelativeYawDeg,
            recenterCorrectionDeg = pose.recenterCorrectionDeg,
            vibrationFilterIntent = pose.vibrationFilterIntent,
            horizonLockActive = pose.horizonLockActive,
            vehicleTurnActive = pose.vehicleTurnActive,
            intentionalHeadTurn = pose.intentionalHeadTurn,
            comfort = comfort,
        )
        _state.value = snapshot
        lastPublishTimeSec = simTimeSec
        lastPublishedTurnActive = pose.vehicleTurnActive
        lastPublishedDots = pose.horizonDotsEnabled
        lastPublishedReduceMotion = pose.reduceWindowMotion
    }
}

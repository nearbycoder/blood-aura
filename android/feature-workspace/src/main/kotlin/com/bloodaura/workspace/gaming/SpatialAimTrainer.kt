package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

// ── 3D aim geometry ─────────────────────────────────────────────────────────

/**
 * Small value-type 3D vector used by the aim trainer. Coordinates follow the
 * Blood Aura spatial convention: `+X` right, `+Y` up, `-Z` forward away from
 * the viewer, with the viewer's head at the origin.
 */
data class AimVec3(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    operator fun plus(other: AimVec3): AimVec3 = AimVec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: AimVec3): AimVec3 = AimVec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scalar: Float): AimVec3 = AimVec3(x * scalar, y * scalar, z * scalar)

    fun dot(other: AimVec3): Float = x * other.x + y * other.y + z * other.z

    fun cross(other: AimVec3): AimVec3 = AimVec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    fun lengthSquared(): Float = x * x + y * y + z * z

    fun length(): Float = sqrt(lengthSquared())

    fun normalized(): AimVec3 {
        val len = length()
        if (!len.isFinite() || len <= EPSILON) return ZERO
        return AimVec3(x / len, y / len, z / len)
    }

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        const val EPSILON: Float = 1e-6f

        val ZERO: AimVec3 = AimVec3(0f, 0f, 0f)
        val FORWARD: AimVec3 = AimVec3(0f, 0f, -1f)
        val UP: AimVec3 = AimVec3(0f, 1f, 0f)
    }
}

/**
 * A ray in the viewer's head-locked comfort frame. [origin] defaults to the
 * viewer's eye point and [direction] points straight ahead along `-Z`.
 */
data class AimRay(
    val origin: AimVec3 = AimVec3.ZERO,
    val direction: AimVec3 = AimVec3.FORWARD,
) {
    /** Returns a unit-direction copy, falling back to straight ahead for degenerate rays. */
    fun normalized(): AimRay {
        val dir = direction
        if (!dir.isFinite()) return AimRay(origin, AimVec3.FORWARD)
        val len = dir.length()
        if (len <= AimVec3.EPSILON) return AimRay(origin, AimVec3.FORWARD)
        return AimRay(origin, AimVec3(dir.x / len, dir.y / len, dir.z / len))
    }

    companion object {
        /** Builds a ray from the viewer's origin toward the given yaw/pitch in degrees. */
        fun toward(yawDeg: Float, pitchDeg: Float): AimRay =
            AimRay(AimVec3.ZERO, AimGeometry.aimDirection(yawDeg, pitchDeg))

        /** Builds a ray from the viewer's origin along an explicit direction. */
        fun along(direction: AimVec3): AimRay = AimRay(AimVec3.ZERO, direction).normalized()
    }
}

/**
 * Spherical target geometry inside Aura's 70° comfort cone: target centers are
 * placed at 2.0 m radial depth within ±22° yaw and ±14° pitch. Ray hits are
 * resolved with an exact analytic ray-sphere intersection.
 */
object AimGeometry {
    const val COMFORT_FOV_DEG: Float = 70f
    const val COMFORT_YAW_LIMIT_DEG: Float = 22f
    const val COMFORT_PITCH_LIMIT_DEG: Float = 14f
    const val DEFAULT_DEPTH_METERS: Float = 2f
    const val DEG_TO_RAD: Double = PI / 180.0
    const val RAD_TO_DEG: Double = 180.0 / PI

    /** Unit direction for a yaw/pitch pair in degrees (`yaw + = right`, `pitch + = up`). */
    fun aimDirection(yawDeg: Float, pitchDeg: Float): AimVec3 {
        val yaw = yawDeg * DEG_TO_RAD
        val pitch = pitchDeg * DEG_TO_RAD
        val cosPitch = cos(pitch)
        return AimVec3(
            x = (cosPitch * sin(yaw)).toFloat(),
            y = sin(pitch).toFloat(),
            z = (-cosPitch * cos(yaw)).toFloat(),
        ).normalized()
    }

    /** Spherical position at [yawDeg], [pitchDeg] and radial [depthMeters]. */
    fun sphericalPosition(
        yawDeg: Float,
        pitchDeg: Float,
        depthMeters: Float = DEFAULT_DEPTH_METERS,
    ): AimVec3 = aimDirection(yawDeg, pitchDeg) * depthMeters

    /** Converts a unit direction into `(yawDeg, pitchDeg)`; straight ahead is `(0, 0)`. */
    fun directionToAngles(direction: AimVec3): Pair<Float, Float> {
        val d = direction.normalized()
        if (d.lengthSquared() <= 0f) return 0f to 0f
        val yaw = (atan2(d.x.toDouble(), -d.z.toDouble()) * RAD_TO_DEG).toFloat()
        val pitch = (asin(d.y.coerceIn(-1f, 1f).toDouble()) * RAD_TO_DEG).toFloat()
        return yaw to pitch
    }

    /** Angular separation in degrees between two unit/any directions. */
    fun angularDistanceDeg(a: AimVec3, b: AimVec3): Float {
        val na = a.normalized()
        val nb = b.normalized()
        if (na.lengthSquared() <= 0f || nb.lengthSquared() <= 0f) return 0f
        val dot = na.dot(nb).coerceIn(-1f, 1f)
        return (acos(dot.toDouble()) * RAD_TO_DEG).toFloat()
    }

    /** Angular separation in degrees between two yaw/pitch pairs. */
    fun angularSeparationDeg(
        yawA: Float,
        pitchA: Float,
        yawB: Float,
        pitchB: Float,
    ): Float = angularDistanceDeg(aimDirection(yawA, pitchA), aimDirection(yawB, pitchB))

    /**
     * Physical radius in meters that subtends [angularRadiusDeg] at radial
     * [depthMeters]. Using `d * sin(theta)` makes the sphere's exact angular
     * radius equal to the configured target radius.
     */
    fun angularRadiusToMeters(
        angularRadiusDeg: Float,
        depthMeters: Float = DEFAULT_DEPTH_METERS,
    ): Float {
        val clampedDeg = angularRadiusDeg.coerceIn(0.01f, 89f)
        return depthMeters.coerceAtLeast(0.01f) * sin(clampedDeg * DEG_TO_RAD).toFloat()
    }

    /** Inverse of [angularRadiusToMeters]. */
    fun metersToAngularRadiusDeg(
        radiusMeters: Float,
        depthMeters: Float = DEFAULT_DEPTH_METERS,
    ): Float {
        if (depthMeters <= 0f || radiusMeters <= 0f) return 0f
        val ratio = (radiusMeters / depthMeters).coerceIn(0f, 1f)
        return (asin(ratio.toDouble()) * RAD_TO_DEG).toFloat()
    }

    /**
     * Exact analytic ray-sphere intersection. Returns the nearest non-negative
     * distance `t` along the ray, or `null` when the sphere is not in front of
     * the ray. A non-normalized ray direction is normalized internally.
     */
    fun raySphereIntersection(ray: AimRay, center: AimVec3, radiusMeters: Float): Float? {
        if (radiusMeters <= 0f || !radiusMeters.isFinite()) return null
        if (!center.isFinite() || !ray.origin.isFinite() || !ray.direction.isFinite()) return null
        val dir = ray.direction
        val dirLen = dir.length()
        if (!dirLen.isFinite() || dirLen <= AimVec3.EPSILON) return null
        val d = AimVec3(dir.x / dirLen, dir.y / dirLen, dir.z / dirLen)
        val oc = ray.origin - center
        val a = d.dot(d)
        if (a <= 1e-12f) return null
        val b = 2f * oc.dot(d)
        val c = oc.dot(oc) - radiusMeters * radiusMeters
        val discriminant = b * b - 4f * a * c
        if (discriminant < 0f) return null
        val sqrtDisc = sqrt(discriminant)
        val tNear = (-b - sqrtDisc) / (2f * a)
        val tFar = (-b + sqrtDisc) / (2f * a)
        if (tNear >= 0f) return tNear
        if (tFar >= 0f) return tFar
        return null
    }

    /** Nearest hit distance for a ray against a target sphere. */
    fun rayTargetDistance(ray: AimRay, target: AimTarget): Float? =
        raySphereIntersection(ray, target.position, target.radiusMeters)

    /**
     * Builds a direction offset from [yawDeg]/[pitchDeg] by [offsetDeg] on a
     * sphere at compass [bearingDeg] (0 = right, 90 = up). Useful for testing
     * and for rendering angular accuracy rings.
     */
    fun offsetDirection(
        yawDeg: Float,
        pitchDeg: Float,
        offsetDeg: Float,
        bearingDeg: Float = 0f,
    ): AimVec3 {
        val base = aimDirection(yawDeg, pitchDeg)
        val referenceUp = if (abs(base.y) > 0.95f) AimVec3.FORWARD else AimVec3.UP
        val right = base.cross(referenceUp).normalized()
        val up = right.cross(base).normalized()
        val offset = offsetDeg * DEG_TO_RAD
        val bearing = bearingDeg * DEG_TO_RAD
        val tangent = right * cos(bearing).toFloat() + up * sin(bearing).toFloat()
        return (base * cos(offset).toFloat() + tangent * sin(offset).toFloat()).normalized()
    }

    /** Clamps a yaw/pitch pair into the ±22° / ±14° comfort cone. */
    fun clampToComfortCone(yawDeg: Float, pitchDeg: Float): Pair<Float, Float> {
        val safeYaw = if (yawDeg.isFinite()) yawDeg else 0f
        val safePitch = if (pitchDeg.isFinite()) pitchDeg else 0f
        return safeYaw.coerceIn(-COMFORT_YAW_LIMIT_DEG, COMFORT_YAW_LIMIT_DEG) to
            safePitch.coerceIn(-COMFORT_PITCH_LIMIT_DEG, COMFORT_PITCH_LIMIT_DEG)
    }

    /** True when a yaw/pitch center lies inside Aura's comfort cone. */
    fun isInComfortCone(yawDeg: Float, pitchDeg: Float): Boolean =
        yawDeg.isFinite() && pitchDeg.isFinite() &&
            abs(yawDeg) <= COMFORT_YAW_LIMIT_DEG + 1e-4f &&
            abs(pitchDeg) <= COMFORT_PITCH_LIMIT_DEG + 1e-4f
}

// ── Deterministic PRNG ──────────────────────────────────────────────────────

/**
 * Deterministic xorshift64* PRNG. Identical seeds always produce identical
 * drill layouts, target radii, strafe turns and reaction delays on every
 * device, independent of `kotlin.random.Random` implementation details.
 */
class AimRng(seed: Long = DEFAULT_SEED) {
    private var state: Long = 0L

    init {
        reseed(seed)
    }

    /** Resets the generator to a deterministic stream for [seed]. */
    fun reseed(seed: Long) {
        state = if (seed == 0L) DEFAULT_SEED else seed
    }

    /** Next raw 64-bit pseudo-random value. */
    fun nextLong(): Long {
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        return x * MULTIPLIER
    }

    /** Uniform double in `[0, 1)`. */
    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() * DOUBLE_UNIT

    /** Uniform float in `[0, 1)`. */
    fun nextFloat(): Float = nextDouble().toFloat().coerceIn(0f, 0.99999994f)

    /** Fair boolean coin flip. */
    fun nextBoolean(): Boolean = (nextLong() and 1L) == 0L

    /** Uniform int in `[0, bound)`. */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return ((nextLong() ushr 1) % bound.toLong()).toInt()
    }

    /** Uniform int in `[minInclusive, maxInclusive]`. */
    fun range(minInclusive: Int, maxInclusive: Int): Int {
        if (maxInclusive <= minInclusive) return minInclusive
        val span = maxInclusive.toLong() - minInclusive.toLong() + 1L
        return (minInclusive.toLong() + (((nextLong() ushr 1) % span))).toInt()
    }

    /** Uniform long in `[minInclusive, maxInclusive]`. */
    fun nextLongInRange(minInclusive: Long, maxInclusive: Long): Long {
        if (maxInclusive <= minInclusive) return minInclusive
        val span = maxInclusive - minInclusive + 1L
        if (span <= 0L) return nextLong()
        return minInclusive + ((nextLong() ushr 1) % span)
    }

    /** Uniform float in `[minInclusive, maxInclusive]`. */
    fun range(minInclusive: Float, maxInclusive: Float): Float {
        if (maxInclusive <= minInclusive) return minInclusive
        return minInclusive + nextFloat() * (maxInclusive - minInclusive)
    }

    /** Uniform double in `[minInclusive, maxInclusive)`. */
    fun range(minInclusive: Double, maxInclusive: Double): Double {
        if (maxInclusive <= minInclusive) return minInclusive
        return minInclusive + nextDouble() * (maxInclusive - minInclusive)
    }

    companion object {
        const val DEFAULT_SEED: Long = 0x5A17C0DEF00D1234L
        const val MULTIPLIER: Long = 2685821657736338717L
        private const val DOUBLE_UNIT: Double = 1.0 / (1L shl 53).toDouble()
    }
}

// ── Drill definitions & tuning ──────────────────────────────────────────────

/** The four spatial aim-lab micro-drills. */
enum class AimDrillMode(
    val wire: String,
    val label: String,
    val description: String,
    val defaultDurationMs: Long,
    val baseScore: Int,
) {
    GRIDSHOT_3(
        wire = "gridshot_3",
        label = "Gridshot 3",
        description = "Three simultaneous targets on the comfort sphere — hits spawn instant replacements.",
        defaultDurationMs = 30_000L,
        baseScore = 100,
    ),
    MICROFLICK_PRECISION(
        wire = "microflick_precision",
        label = "Microflick Precision",
        description = "Tiny 0.8°–1.5° targets alternating center → peripheral for fine micro-correction.",
        defaultDurationMs = 20_000L,
        baseScore = 150,
    ),
    STRAFE_TRACKING(
        wire = "strafe_tracking",
        label = "Strafe Tracking",
        description = "Smoothly oscillating target with randomized turns — measures 120Hz time-on-target.",
        defaultDurationMs = 15_000L,
        baseScore = 100,
    ),
    REACTION_FLASH(
        wire = "reaction_flash",
        label = "Reaction Flash",
        description = "Additive crimson → cyan reflex flash after a 1.2–3.5s random delay with false-start penalty.",
        defaultDurationMs = 10_000L,
        baseScore = 200,
    ),
    ;

    companion object {
        fun fromWire(raw: String?): AimDrillMode? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** Tunable parameters for [SpatialAimTrainerEngine]. All distances are degrees unless noted. */
data class AimTrainerConfig(
    val seed: Long = AimRng.DEFAULT_SEED,
    val gridshotDurationMs: Long = 30_000L,
    val microflickDurationMs: Long = 20_000L,
    val strafeDurationMs: Long = 15_000L,
    val reactionDurationMs: Long = 10_000L,
    val targetDepthMeters: Float = AimGeometry.DEFAULT_DEPTH_METERS,
    val gridTargetRadiusDeg: Float = 2.6f,
    val microMinRadiusDeg: Float = 0.8f,
    val microMaxRadiusDeg: Float = 1.5f,
    val strafeRadiusDeg: Float = 2.5f,
    val strafeSpeedMinDegPerSec: Float = 8f,
    val strafeSpeedMaxDegPerSec: Float = 13f,
    val strafeTurnMinMs: Long = 600L,
    val strafeTurnMaxMs: Long = 1_600L,
    val strafeYawLimitDeg: Float = 19.5f,
    val strafePitchLimitDeg: Float = 11.5f,
    val reactionMinDelayMs: Long = 1_200L,
    val reactionMaxDelayMs: Long = 3_500L,
    val reactionWindowMs: Long = 2_000L,
    val falseStartPenalty: Int = 75,
    val overshootSlackDeg: Float = 2f,
    val comboStep: Int = 5,
    val maxComboMultiplier: Int = 5,
) {
    /** Drill duration in milliseconds for [mode]. */
    fun durationMsFor(mode: AimDrillMode): Long = when (mode) {
        AimDrillMode.GRIDSHOT_3 -> gridshotDurationMs
        AimDrillMode.MICROFLICK_PRECISION -> microflickDurationMs
        AimDrillMode.STRAFE_TRACKING -> strafeDurationMs
        AimDrillMode.REACTION_FLASH -> reactionDurationMs
    }.coerceAtLeast(100L)

    /** Combo multiplier for a consecutive-hit [combo] streak (1x → 5x by default). */
    fun comboMultiplierFor(combo: Int): Int {
        val step = comboStep.coerceAtLeast(1)
        val cap = maxComboMultiplier.coerceAtLeast(1)
        return (1 + combo.coerceAtLeast(0) / step).coerceAtMost(cap)
    }
}

/** Rank badge earned from post-drill score. */
enum class AimRank(
    val label: String,
    val minScore: Int,
    val accentArgb: Long,
) {
    BRONZE("Bronze", 0, 0xFFB87333L),
    SILVER("Silver", 500, 0xFFC0C7D1L),
    GOLD("Gold", 1_500, 0xFFF5B942L),
    PLATINUM("Platinum", 3_000, 0xFF67E8F9L),
    DIAMOND("Diamond", 5_000, 0xFF60A5FAL),
    RADIANT_AURA("Radiant Aura", 8_000, 0xFFFF3B5CL),
    ;

    companion object {
        /** Highest rank whose score floor is met. Negative scores resolve to [BRONZE]. */
        fun fromScore(score: Int): AimRank =
            entries.lastOrNull { score >= it.minScore } ?: BRONZE

        fun forScore(score: Int): AimRank = fromScore(score)
    }
}

// ── Targets, feedback & state ───────────────────────────────────────────────

enum class AimTargetRole {
    GRID,
    MICRO_CENTER,
    MICRO_PERIPHERAL,
    TRACKING,
}

/**
 * A spherical target in the comfort cone. [angularRadiusDeg] is the exact
 * angular radius seen from the viewer's origin at [depthMeters].
 */
data class AimTarget(
    val id: Long,
    val yawDeg: Float,
    val pitchDeg: Float,
    val angularRadiusDeg: Float,
    val spawnedAtMs: Long = 0L,
    val depthMeters: Float = AimGeometry.DEFAULT_DEPTH_METERS,
    val role: AimTargetRole = AimTargetRole.GRID,
) {
    /** Target center in head-locked meters. */
    val position: AimVec3
        get() = AimGeometry.sphericalPosition(yawDeg, pitchDeg, depthMeters)

    /** Unit direction from the viewer to the target center. */
    val direction: AimVec3
        get() = AimGeometry.aimDirection(yawDeg, pitchDeg)

    /** Physical sphere radius in meters. */
    val radiusMeters: Float
        get() = AimGeometry.angularRadiusToMeters(angularRadiusDeg, depthMeters)

    /** Exact ray-sphere hit test. */
    fun containsRay(ray: AimRay): Boolean = intersectionDistance(ray) != null

    /** Nearest positive intersection distance along [ray], or null on miss. */
    fun intersectionDistance(ray: AimRay): Float? =
        AimGeometry.raySphereIntersection(ray, position, radiusMeters)
}

enum class AimTrainerStatus { IDLE, RUNNING, COMPLETED }

enum class ReactionPhase { IDLE, WAITING, FLASH_ACTIVE }

enum class AimFeedbackKind {
    HIT,
    MISS,
    OVERSHOOT,
    FALSE_START,
    REACTION,
    REACTION_TIMEOUT,
}

/** Transient feedback for HUD flashes, hit markers and audio cues. */
data class AimFeedback(
    val kind: AimFeedbackKind,
    val message: String = "",
    val targetId: Long? = null,
    val angularErrorDeg: Float = 0f,
    val timeToKillMs: Float = 0f,
    val reactionTimeMs: Long? = null,
    val overshoot: Boolean = false,
    val pointsAwarded: Int = 0,
    val comboMultiplier: Int = 1,
    val timestampMs: Long = 0L,
)

/** Per-shot outcome recorded for analytics and overshoot inspection. */
data class AimShotOutcome(
    val hit: Boolean,
    val overshoot: Boolean = false,
    val falseStart: Boolean = false,
    val targetId: Long? = null,
    val angularErrorDeg: Float = 0f,
    val timeToKillMs: Float = 0f,
    val reactionTimeMs: Long? = null,
    val pointsAwarded: Int = 0,
    val comboMultiplier: Int = 1,
    val timestampMs: Long = 0L,
)

/** Post-drill report with all headline aim-lab metrics and rank badge. */
data class AimDrillReport(
    val mode: AimDrillMode,
    val seed: Long,
    val durationMs: Long,
    val elapsedMs: Long,
    val score: Int,
    val hits: Int,
    val misses: Int,
    val falseStarts: Int,
    val overshoots: Int,
    val maxCombo: Int,
    val accuracyPercent: Float,
    val kpm: Float,
    val meanTimeToKillMs: Float,
    val medianTimeToKillMs: Float,
    val p95TimeToKillMs: Float,
    val meanAngularErrorDeg: Float,
    val trackingCoveragePercent: Float,
    val personalBestTrackingPercent: Float,
    val meanReactionMs: Float,
    val bestReactionMs: Float,
    val rank: AimRank,
) {
    val shots: Int get() = hits + misses

    /** Alias for [personalBestTrackingPercent] used in analytics copy. */
    val personalBestTracking: Float get() = personalBestTrackingPercent

    /** Alias matching the badge vocabulary in the HUD. */
    val rankBadge: AimRank get() = rank

    /** True when at least one target was hit, missed or tracked. */
    val hasData: Boolean get() = hits > 0 || misses > 0 || trackingCoveragePercent > 0f
}

/** Immutable snapshot of the live aim-lab session. */
data class AimTrainerState(
    val mode: AimDrillMode = AimDrillMode.GRIDSHOT_3,
    val status: AimTrainerStatus = AimTrainerStatus.IDLE,
    val elapsedMs: Long = 0L,
    val durationMs: Long = AimDrillMode.GRIDSHOT_3.defaultDurationMs,
    val score: Int = 0,
    val combo: Int = 0,
    val comboMultiplier: Int = 1,
    val maxCombo: Int = 0,
    val hits: Int = 0,
    val misses: Int = 0,
    val overshoots: Int = 0,
    val falseStarts: Int = 0,
    val activeTargets: List<AimTarget> = emptyList(),
    val crosshairYawDeg: Float = 0f,
    val crosshairPitchDeg: Float = 0f,
    val crosshairOnTarget: Boolean = false,
    val lastFeedback: AimFeedback? = null,
    val reactionPhase: ReactionPhase = ReactionPhase.IDLE,
    val reactionDelayMs: Long = 0L,
    val flashOnsetMs: Long? = null,
    val flashColorArgb: Long = CrosshairConfig.NEON_CRIMSON,
    val flashIntensity: Float = 0f,
    val lastReactionMs: Long? = null,
    val reactionTimesMs: List<Long> = emptyList(),
    val trackingOnTarget: Boolean = false,
    val trackingOnTargetMs: Float = 0f,
    val trackingTotalMs: Float = 0f,
    val trackingCoveragePercent: Float = 0f,
    val personalBestTrackingPercent: Float = 0f,
    val shotOutcomes: List<AimShotOutcome> = emptyList(),
    val lastReport: AimDrillReport? = null,
) {
    val isRunning: Boolean get() = status == AimTrainerStatus.RUNNING
    val isCompleted: Boolean get() = status == AimTrainerStatus.COMPLETED
    val remainingMs: Long get() = (durationMs - elapsedMs).coerceAtLeast(0L)
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)
    val shots: Int get() = hits + misses
    val accuracyPercent: Float
        get() = if (shots <= 0) 0f else (hits.toFloat() * 100f) / shots
    val kpm: Float
        get() = if (elapsedMs <= 0L) 0f else (hits.toFloat() * 60_000f) / elapsedMs
    val isFlashActive: Boolean get() = reactionPhase == ReactionPhase.FLASH_ACTIVE
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * 120Hz Spatial Aim-Lab & Reaction-Time Micro-Trainer engine.
 *
 * The engine is a pure deterministic simulation: feed [step] with the frame
 * delta and the current aim ray (gaze+pinch, Compute Puck laser, mouse or
 * gamepad right stick), and [fire] with the trigger timestamp in milliseconds
 * from drill start. State is exposed as a [StateFlow] of [AimTrainerState].
 *
 * Clock domains:
 *  - [step] advances simulated time by `dtSec * 1000` ms.
 *  - [fire] timestamps are on the same drill-start-relative millisecond clock
 *    as `state.elapsedMs` / `state.flashOnsetMs`.
 */
class SpatialAimTrainerEngine(
    private val config: AimTrainerConfig = AimTrainerConfig(),
    seed: Long = config.seed,
) {
    private val startSeed: Long = seed
    private var activeSeed: Long = seed
    private val rng = AimRng(seed)

    private val _state = MutableStateFlow(AimTrainerState(durationMs = config.durationMsFor(AimDrillMode.GRIDSHOT_3)))
    val state: StateFlow<AimTrainerState> = _state

    val current: AimTrainerState get() = _state.value

    private var mode: AimDrillMode = AimDrillMode.GRIDSHOT_3
    private var status: AimTrainerStatus = AimTrainerStatus.IDLE
    private var durationMs: Long = config.durationMsFor(mode)
    private var elapsedMsDouble: Double = 0.0

    private var scoreDouble: Double = 0.0
    private var combo: Int = 0
    private var maxCombo: Int = 0
    private var hits: Int = 0
    private var misses: Int = 0
    private var overshoots: Int = 0
    private var falseStarts: Int = 0

    private val activeTargets = mutableListOf<AimTarget>()
    private var nextTargetId: Long = 1L
    private val ttkRecordsMs = mutableListOf<Float>()
    private val angularErrors = mutableListOf<Float>()
    private val reactionTimes = mutableListOf<Long>()
    private val shotOutcomes = mutableListOf<AimShotOutcome>()

    private var lastAimRay: AimRay = AimRay()
    private var crosshairYawDeg: Float = 0f
    private var crosshairPitchDeg: Float = 0f
    private var lastFeedback: AimFeedback? = null
    private var lastReport: AimDrillReport? = null

    // Tracking
    private var onTargetMs: Double = 0.0
    private var trackedTotalMs: Double = 0.0
    private var trackingStreakMs: Double = 0.0
    private var trackingOnTarget: Boolean = false
    private var personalBestTrackingPercent: Float = 0f

    private var strafeYaw: Double = 0.0
    private var strafePitch: Double = 0.0
    private var strafeVx: Double = 0.0
    private var strafeVy: Double = 0.0
    private var strafeTargetVx: Double = 0.0
    private var strafeTargetVy: Double = 0.0
    private var strafeNextTurnAtMs: Double = 0.0

    // Reaction flash
    private var reactionPhase: ReactionPhase = ReactionPhase.IDLE
    private var reactionDelayMs: Long = 0L
    private var reactionPhaseStartMs: Double = 0.0
    private var flashOnsetMsDouble: Double = 0.0
    private var flashOnsetMsRounded: Long? = null
    private var reactionTimeList: Long? = null
    private var flashColorArgb: Long = CrosshairConfig.NEON_CRIMSON
    private var flashIntensity: Float = 0f
    private var lastReactionMs: Long? = null

    // ── Public session control ──────────────────────────────────────────────

    /**
     * Starts [mode] from a clean state, reseeding the PRNG with [seed] so the
     * entire drill layout and reaction schedule replay deterministically.
     */
    @Synchronized
    fun startDrill(mode: AimDrillMode, seed: Long = startSeed): AimTrainerState {
        this.mode = mode
        status = AimTrainerStatus.RUNNING
        durationMs = config.durationMsFor(mode)
        elapsedMsDouble = 0.0
        activeSeed = seed
        rng.reseed(seed)

        scoreDouble = 0.0
        combo = 0
        maxCombo = 0
        hits = 0
        misses = 0
        overshoots = 0
        falseStarts = 0
        activeTargets.clear()
        nextTargetId = 1L
        ttkRecordsMs.clear()
        angularErrors.clear()
        reactionTimes.clear()
        shotOutcomes.clear()

        lastAimRay = AimRay()
        crosshairYawDeg = 0f
        crosshairPitchDeg = 0f
        lastFeedback = null
        lastReport = null

        onTargetMs = 0.0
        trackedTotalMs = 0.0
        trackingStreakMs = 0.0
        trackingOnTarget = false

        strafeYaw = 0.0
        strafePitch = 0.0
        strafeVx = 0.0
        strafeVy = 0.0
        strafeTargetVx = 0.0
        strafeTargetVy = 0.0
        strafeNextTurnAtMs = 0.0

        reactionPhase = ReactionPhase.IDLE
        reactionDelayMs = 0L
        reactionPhaseStartMs = 0.0
        flashOnsetMsDouble = 0.0
        flashOnsetMsRounded = null
        reactionTimeList = null
        flashColorArgb = CrosshairConfig.NEON_CRIMSON
        flashIntensity = 0f
        lastReactionMs = null

        when (mode) {
            AimDrillMode.GRIDSHOT_3 -> {
                repeat(GRIDSHOT_TARGET_COUNT) {
                    activeTargets += spawnGridTarget(nowMs = 0L)
                }
            }
            AimDrillMode.MICROFLICK_PRECISION -> {
                activeTargets += spawnMicroTarget(center = true, nowMs = 0L)
            }
            AimDrillMode.STRAFE_TRACKING -> {
                initializeStrafeTarget()
            }
            AimDrillMode.REACTION_FLASH -> {
                armReactionTrial(fromMs = 0.0)
            }
        }

        publish()
        return _state.value
    }

    /** Convenience alias for [startDrill]. */
    fun start(mode: AimDrillMode, seed: Long = startSeed): AimTrainerState = startDrill(mode, seed)

    /**
     * Advances the simulation by [dtSec] seconds and records the current aim
     * ray. Safe for idle/completed states, negative, zero or non-finite deltas.
     */
    @Synchronized
    fun step(dtSec: Float, aimRay: AimRay): AimTrainerState {
        if (status == AimTrainerStatus.COMPLETED) return _state.value
        val normalizedRay = aimRay.normalized()
        lastAimRay = normalizedRay
        val (yaw, pitch) = AimGeometry.directionToAngles(normalizedRay.direction)
        crosshairYawDeg = yaw
        crosshairPitchDeg = pitch

        if (status != AimTrainerStatus.RUNNING) {
            publish()
            return _state.value
        }

        val safeDt = if (dtSec.isFinite() && dtSec > 0f) dtSec.coerceAtMost(MAX_STEP_SECONDS) else 0f
        val dtMs = safeDt.toDouble() * 1000.0

        if (dtMs > 0.0) {
            when (mode) {
                AimDrillMode.STRAFE_TRACKING -> advanceStrafe(dtMs)
                else -> Unit
            }
        }

        val remaining = (durationMs - elapsedMsDouble).coerceAtLeast(0.0)
        val appliedDtMs = min(dtMs, remaining)
        elapsedMsDouble = min(elapsedMsDouble + appliedDtMs, durationMs.toDouble())

        when (mode) {
            AimDrillMode.STRAFE_TRACKING -> updateTracking(appliedDtMs, normalizedRay)
            AimDrillMode.REACTION_FLASH -> advanceReaction(appliedDtMs)
            else -> Unit
        }

        if (elapsedMsDouble + 1e-6 >= durationMs.toDouble()) {
            completeDrill()
        } else {
            publish()
        }
        return _state.value
    }

    /**
     * Fires at [timestampMs] (drill-relative milliseconds) using the last aim
     * ray recorded by [step]. Resolves hits via exact ray-sphere intersection,
     * registers misses/overshoots, advances the combo multiplier, and handles
     * reaction-flash false starts / reaction times.
     */
    @Synchronized
    fun fire(timestampMs: Long): AimTrainerState {
        if (status != AimTrainerStatus.RUNNING) return _state.value
        when (mode) {
            AimDrillMode.GRIDSHOT_3, AimDrillMode.MICROFLICK_PRECISION -> resolveTargetShot(timestampMs)
            AimDrillMode.STRAFE_TRACKING -> resolveTrackingShot(timestampMs)
            AimDrillMode.REACTION_FLASH -> resolveReactionFire(timestampMs)
        }
        publish()
        return _state.value
    }

    /**
     * Completes the current drill immediately and returns its report. Returns
     * the existing report when already completed.
     */
    @Synchronized
    fun finishDrill(): AimDrillReport? {
        if (status == AimTrainerStatus.COMPLETED) return lastReport
        if (status != AimTrainerStatus.RUNNING) return null
        completeDrill()
        return lastReport
    }

    /** Convenience alias for [finishDrill]. */
    fun finish(): AimDrillReport? = finishDrill()

    /** Aborts a running drill and returns the engine to the idle snapshot. */
    @Synchronized
    fun reset(): AimTrainerState {
        status = AimTrainerStatus.IDLE
        elapsedMsDouble = 0.0
        durationMs = config.durationMsFor(mode)
        scoreDouble = 0.0
        combo = 0
        maxCombo = 0
        hits = 0
        misses = 0
        overshoots = 0
        falseStarts = 0
        nextTargetId = 1L
        activeTargets.clear()
        ttkRecordsMs.clear()
        angularErrors.clear()
        reactionTimes.clear()
        shotOutcomes.clear()
        onTargetMs = 0.0
        trackedTotalMs = 0.0
        trackingStreakMs = 0.0
        trackingOnTarget = false
        lastFeedback = null
        lastReport = null
        reactionPhase = ReactionPhase.IDLE
        flashColorArgb = CrosshairConfig.NEON_CRIMSON
        flashIntensity = 0f
        flashOnsetMsRounded = null
        reactionDelayMs = 0L
        lastReactionMs = null
        reactionTimeList = null
        publish()
        return _state.value
    }

    // ── Simulation internals ────────────────────────────────────────────────

    private fun currentElapsedRounded(): Long = elapsedMsDouble.roundToLong().coerceIn(0L, durationMs)

    private fun completeDrill() {
        val reportElapsedMs = elapsedMsDouble.roundToLong().coerceIn(0L, durationMs)
        val report = buildReport(elapsedMs = reportElapsedMs)
        lastReport = report
        if (mode == AimDrillMode.STRAFE_TRACKING && report.trackingCoveragePercent > personalBestTrackingPercent) {
            personalBestTrackingPercent = report.trackingCoveragePercent
        }
        status = AimTrainerStatus.COMPLETED
        reactionPhase = ReactionPhase.IDLE
        flashIntensity = 0f
        trackingOnTarget = false
        publish()
    }

    private fun buildReport(elapsedMs: Long): AimDrillReport {
        val shots = hits + misses
        val coverage = trackingCoveragePercent()
        val bestTracking = if (mode == AimDrillMode.STRAFE_TRACKING) {
            max(personalBestTrackingPercent, coverage)
        } else {
            personalBestTrackingPercent
        }
        val sortedTtk = ttkRecordsMs.sorted()
        val sortedReactions = reactionTimes.sorted()
        val meanReaction = if (sortedReactions.isEmpty()) 0f else sortedReactions.average().toFloat()
        val bestReaction = if (sortedReactions.isEmpty()) 0f else sortedReactions.first().toFloat()
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        val kpm = if (safeElapsed <= 0L) 0f else hits.toFloat() * 60_000f / safeElapsed
        val score = scoreDouble.roundToInt()
        return AimDrillReport(
            mode = mode,
            seed = activeSeed,
            durationMs = durationMs,
            elapsedMs = safeElapsed,
            score = score,
            hits = hits,
            misses = misses,
            falseStarts = falseStarts,
            overshoots = overshoots,
            maxCombo = maxCombo,
            accuracyPercent = if (shots <= 0) 0f else hits.toFloat() * 100f / shots,
            kpm = kpm,
            meanTimeToKillMs = meanOf(sortedTtk),
            medianTimeToKillMs = medianOf(sortedTtk),
            p95TimeToKillMs = percentileOf(sortedTtk, 0.95f),
            meanAngularErrorDeg = meanOf(angularErrors.sorted()),
            trackingCoveragePercent = coverage,
            personalBestTrackingPercent = bestTracking,
            meanReactionMs = meanReaction,
            bestReactionMs = bestReaction,
            rank = AimRank.fromScore(score),
        )
    }

    private fun publish() {
        val snapshot = AimTrainerState(
            mode = mode,
            status = status,
            elapsedMs = elapsedMsDouble.roundToLong().coerceIn(0L, durationMs),
            durationMs = durationMs,
            score = scoreDouble.roundToInt(),
            combo = combo,
            comboMultiplier = config.comboMultiplierFor(combo),
            maxCombo = maxCombo,
            hits = hits,
            misses = misses,
            overshoots = overshoots,
            falseStarts = falseStarts,
            activeTargets = activeTargets.toList(),
            crosshairYawDeg = crosshairYawDeg,
            crosshairPitchDeg = crosshairPitchDeg,
            crosshairOnTarget = if (status == AimTrainerStatus.RUNNING) {
                activeTargets.any { it.containsRay(lastAimRay) }
            } else {
                false
            },
            lastFeedback = lastFeedback,
            reactionPhase = reactionPhase,
            reactionDelayMs = reactionDelayMs,
            flashOnsetMs = flashOnsetMsRounded,
            flashColorArgb = flashColorArgb,
            flashIntensity = flashIntensity,
            lastReactionMs = lastReactionMs,
            reactionTimesMs = reactionTimes.toList(),
            trackingOnTarget = trackingOnTarget,
            trackingOnTargetMs = onTargetMs.toFloat(),
            trackingTotalMs = trackedTotalMs.toFloat(),
            trackingCoveragePercent = trackingCoveragePercent(),
            personalBestTrackingPercent = personalBestTrackingPercent,
            shotOutcomes = shotOutcomes.toList(),
            lastReport = lastReport,
        )
        _state.value = snapshot
    }

    // ── Target spawning ─────────────────────────────────────────────────────

    private fun spawnGridTarget(nowMs: Long): AimTarget {
        val radius = config.gridTargetRadiusDeg.coerceIn(0.2f, 20f)
        val depth = config.targetDepthMeters.coerceAtLeast(0.25f)
        var chosenYaw = 0f
        var chosenPitch = 0f
        for (attempt in 0 until SPAWN_ATTEMPTS) {
            val (yaw, pitch) = AimGeometry.clampToComfortCone(
                rng.range(-AimGeometry.COMFORT_YAW_LIMIT_DEG, AimGeometry.COMFORT_YAW_LIMIT_DEG),
                rng.range(-AimGeometry.COMFORT_PITCH_LIMIT_DEG, AimGeometry.COMFORT_PITCH_LIMIT_DEG),
            )
            chosenYaw = yaw
            chosenPitch = pitch
            val overlaps = activeTargets.any { existing ->
                val separation = AimGeometry.angularSeparationDeg(yaw, pitch, existing.yawDeg, existing.pitchDeg)
                separation < radius + existing.angularRadiusDeg + 1.0f
            }
            if (!overlaps) break
        }
        return AimTarget(
            id = nextTargetId++,
            yawDeg = chosenYaw,
            pitchDeg = chosenPitch,
            angularRadiusDeg = radius,
            spawnedAtMs = nowMs,
            depthMeters = depth,
            role = AimTargetRole.GRID,
        )
    }

    private fun spawnMicroTarget(center: Boolean, nowMs: Long): AimTarget {
        val depth = config.targetDepthMeters.coerceAtLeast(0.25f)
        val lo = min(config.microMinRadiusDeg, config.microMaxRadiusDeg).coerceIn(0.2f, 10f)
        val hi = max(config.microMinRadiusDeg, config.microMaxRadiusDeg).coerceIn(0.2f, 10f)
        val radius = rng.range(lo, hi)
        var yaw = 0f
        var pitch = 0f
        if (!center) {
            for (attempt in 0 until SPAWN_ATTEMPTS) {
                val candidateYaw = rng.range(-AimGeometry.COMFORT_YAW_LIMIT_DEG, AimGeometry.COMFORT_YAW_LIMIT_DEG)
                val candidatePitch = rng.range(-AimGeometry.COMFORT_PITCH_LIMIT_DEG, AimGeometry.COMFORT_PITCH_LIMIT_DEG)
                val separation = AimGeometry.angularSeparationDeg(candidateYaw, candidatePitch, 0f, 0f)
                yaw = candidateYaw
                pitch = candidatePitch
                if (separation >= MICRO_MIN_PERIPHERAL_OFFSET_DEG) break
            }
        }
        return AimTarget(
            id = nextTargetId++,
            yawDeg = yaw,
            pitchDeg = pitch,
            angularRadiusDeg = radius,
            spawnedAtMs = nowMs,
            depthMeters = depth,
            role = if (center) AimTargetRole.MICRO_CENTER else AimTargetRole.MICRO_PERIPHERAL,
        )
    }

    private fun initializeStrafeTarget() {
        val depth = config.targetDepthMeters.coerceAtLeast(0.25f)
        val yawLimit = strafeYawLimit()
        val pitchLimit = strafePitchLimit()
        strafeYaw = rng.range(-6f, 6f).toDouble().coerceIn(-yawLimit, yawLimit)
        strafePitch = rng.range(-4f, 4f).toDouble().coerceIn(-pitchLimit, pitchLimit)
        val speedLo = min(config.strafeSpeedMinDegPerSec, config.strafeSpeedMaxDegPerSec).coerceAtLeast(0.5f)
        val speedHi = max(config.strafeSpeedMinDegPerSec, config.strafeSpeedMaxDegPerSec).coerceAtLeast(speedLo)
        val angle = rng.range(0.0, 2.0 * PI)
        val speed = rng.range(speedLo.toDouble(), speedHi.toDouble())
        strafeVx = cos(angle) * speed
        strafeVy = sin(angle) * speed
        strafeTargetVx = strafeVx
        strafeTargetVy = strafeVy
        strafeNextTurnAtMs = nextStrafeTurnIntervalMs()
        activeTargets.clear()
        activeTargets += AimTarget(
            id = nextTargetId++,
            yawDeg = strafeYaw.toFloat(),
            pitchDeg = strafePitch.toFloat(),
            angularRadiusDeg = config.strafeRadiusDeg.coerceIn(0.2f, 20f),
            spawnedAtMs = 0L,
            depthMeters = depth,
            role = AimTargetRole.TRACKING,
        )
    }

    private fun strafeYawLimit(): Double = abs(config.strafeYawLimitDeg).toDouble()
        .coerceIn(2.0, AimGeometry.COMFORT_YAW_LIMIT_DEG.toDouble())

    private fun strafePitchLimit(): Double = abs(config.strafePitchLimitDeg).toDouble()
        .coerceIn(2.0, AimGeometry.COMFORT_PITCH_LIMIT_DEG.toDouble())

    private fun nextStrafeTurnIntervalMs(): Double {
        val lo = min(config.strafeTurnMinMs, config.strafeTurnMaxMs).coerceAtLeast(100L)
        val hi = max(config.strafeTurnMinMs, config.strafeTurnMaxMs).coerceAtLeast(lo)
        return rng.nextLongInRange(lo, hi).toDouble()
    }

    private fun advanceStrafe(dtMs: Double) {
        if (activeTargets.isEmpty()) return
        val yawLimit = strafeYawLimit()
        val pitchLimit = strafePitchLimit()
        if (elapsedMsDouble >= strafeNextTurnAtMs) {
            val speedLo = min(config.strafeSpeedMinDegPerSec, config.strafeSpeedMaxDegPerSec).coerceAtLeast(0.5f)
            val speedHi = max(config.strafeSpeedMinDegPerSec, config.strafeSpeedMaxDegPerSec).coerceAtLeast(speedLo)
            val angle = rng.range(0.0, 2.0 * PI)
            // Keep a healthy component of motion so the target never stalls.
            val speed = rng.range(speedLo.toDouble(), speedHi.toDouble())
            strafeTargetVx = cos(angle) * speed
            strafeTargetVy = sin(angle) * speed
            strafeNextTurnAtMs = elapsedMsDouble + nextStrafeTurnIntervalMs()
        }
        // Smooth steering (~140ms time constant) gives gentle randomized turns.
        val alpha = 1.0 - exp(-dtMs / STRAFE_STEER_TAU_MS)
        strafeVx += (strafeTargetVx - strafeVx) * alpha
        strafeVy += (strafeTargetVy - strafeVy) * alpha
        val dtSec = dtMs / 1000.0
        strafeYaw += strafeVx * dtSec
        strafePitch += strafeVy * dtSec
        if (strafeYaw > yawLimit) {
            strafeYaw = yawLimit
            strafeVx = -abs(strafeVx)
            strafeTargetVx = -abs(strafeTargetVx)
        } else if (strafeYaw < -yawLimit) {
            strafeYaw = -yawLimit
            strafeVx = abs(strafeVx)
            strafeTargetVx = abs(strafeTargetVx)
        }
        if (strafePitch > pitchLimit) {
            strafePitch = pitchLimit
            strafeVy = -abs(strafeVy)
            strafeTargetVy = -abs(strafeTargetVy)
        } else if (strafePitch < -pitchLimit) {
            strafePitch = -pitchLimit
            strafeVy = abs(strafeVy)
            strafeTargetVy = abs(strafeTargetVy)
        }
        val old = activeTargets[0]
        activeTargets[0] = old.copy(
            yawDeg = strafeYaw.toFloat(),
            pitchDeg = strafePitch.toFloat(),
        )
    }

    // ── Tracking ────────────────────────────────────────────────────────────

    private fun updateTracking(appliedDtMs: Double, aimRay: AimRay) {
        if (appliedDtMs <= 0.0) {
            trackingOnTarget = activeTargets.isNotEmpty() && activeTargets[0].containsRay(aimRay)
            return
        }
        trackedTotalMs += appliedDtMs
        val target = activeTargets.firstOrNull()
        val onTarget = target != null && target.containsRay(aimRay)
        trackingOnTarget = onTarget
        if (onTarget) {
            onTargetMs += appliedDtMs
            trackingStreakMs += appliedDtMs
            combo = floor(trackingStreakMs / 1000.0).toInt().coerceAtLeast(0)
            maxCombo = max(maxCombo, combo)
            val multiplier = config.comboMultiplierFor(combo)
            scoreDouble += (appliedDtMs / 1000.0) * mode.baseScore * multiplier
        } else {
            trackingStreakMs = 0.0
            combo = 0
        }
    }

    private fun resolveTrackingShot(timestampMs: Long) {
        val target = activeTargets.firstOrNull()
        if (target != null && target.containsRay(lastAimRay)) {
            val angularError = AimGeometry.angularDistanceDeg(lastAimRay.direction, target.direction)
            val multiplier = config.comboMultiplierFor(combo)
            val points = mode.baseScore * multiplier
            hits += 1
            maxCombo = max(maxCombo, combo)
            scoreDouble += points
            angularErrors += angularError
            val outcome = AimShotOutcome(
                hit = true,
                overshoot = false,
                targetId = target.id,
                angularErrorDeg = angularError,
                timeToKillMs = 0f,
                pointsAwarded = points,
                comboMultiplier = multiplier,
                timestampMs = timestampMs,
            )
            shotOutcomes += outcome
            lastFeedback = AimFeedback(
                kind = AimFeedbackKind.HIT,
                message = "ON TARGET",
                targetId = target.id,
                angularErrorDeg = angularError,
                pointsAwarded = points,
                comboMultiplier = multiplier,
                timestampMs = timestampMs,
            )
        } else {
            misses += 1
            val angularError = nearestAngularError()
            val overshoot = isOvershoot(angularError)
            if (overshoot) overshoots += 1
            if (angularError != null) angularErrors += angularError
            val outcome = AimShotOutcome(
                hit = false,
                overshoot = overshoot,
                targetId = target?.id,
                angularErrorDeg = angularError ?: 0f,
                timestampMs = timestampMs,
            )
            shotOutcomes += outcome
            lastFeedback = AimFeedback(
                kind = if (overshoot) AimFeedbackKind.OVERSHOOT else AimFeedbackKind.MISS,
                message = if (overshoot) "OVERSHOOT" else "OFF TARGET",
                targetId = target?.id,
                angularErrorDeg = angularError ?: 0f,
                overshoot = overshoot,
                timestampMs = timestampMs,
            )
        }
    }

    private fun trackingCoveragePercent(): Float =
        if (trackedTotalMs <= 0.0) 0f else (onTargetMs / trackedTotalMs * 100.0).toFloat().coerceIn(0f, 100f)

    // ── Target shots (Gridshot / Microflick) ────────────────────────────────

    private fun resolveTargetShot(timestampMs: Long) {
        var hitTarget: AimTarget? = null
        var nearestHitDistance = Float.MAX_VALUE
        for (target in activeTargets) {
            val distance = target.intersectionDistance(lastAimRay)
            if (distance != null && distance < nearestHitDistance) {
                nearestHitDistance = distance
                hitTarget = target
            }
        }
        if (hitTarget != null) {
            val angularError = AimGeometry.angularDistanceDeg(lastAimRay.direction, hitTarget.direction)
            val nowMs = max(currentElapsedRounded(), hitTarget.spawnedAtMs)
            val effectiveShotTime = if (timestampMs >= hitTarget.spawnedAtMs) timestampMs else nowMs
            val ttk = (effectiveShotTime - hitTarget.spawnedAtMs).coerceAtLeast(0L).toFloat()
            hits += 1
            combo += 1
            maxCombo = max(maxCombo, combo)
            val multiplier = config.comboMultiplierFor(combo)
            val points = mode.baseScore * multiplier
            scoreDouble += points
            ttkRecordsMs += ttk
            angularErrors += angularError
            val outcome = AimShotOutcome(
                hit = true,
                overshoot = false,
                targetId = hitTarget.id,
                angularErrorDeg = angularError,
                timeToKillMs = ttk,
                pointsAwarded = points,
                comboMultiplier = multiplier,
                timestampMs = timestampMs,
            )
            shotOutcomes += outcome
            lastFeedback = AimFeedback(
                kind = AimFeedbackKind.HIT,
                message = "HIT ×$multiplier",
                targetId = hitTarget.id,
                angularErrorDeg = angularError,
                timeToKillMs = ttk,
                pointsAwarded = points,
                comboMultiplier = multiplier,
                timestampMs = timestampMs,
            )
            activeTargets.remove(hitTarget)
            when (mode) {
                AimDrillMode.GRIDSHOT_3 -> {
                    activeTargets += spawnGridTarget(nowMs = nowMs)
                }
                AimDrillMode.MICROFLICK_PRECISION -> {
                    val nextCenter = hitTarget.role != AimTargetRole.MICRO_CENTER
                    activeTargets += spawnMicroTarget(center = nextCenter, nowMs = nowMs)
                }
                else -> Unit
            }
        } else {
            registerTargetMiss(timestampMs)
        }
    }

    private fun registerTargetMiss(timestampMs: Long) {
        misses += 1
        combo = 0
        val angularError = nearestAngularError()
        val overshoot = isOvershoot(angularError)
        if (overshoot) overshoots += 1
        if (angularError != null) angularErrors += angularError
        val nearestTarget = nearestTarget()
        val outcome = AimShotOutcome(
            hit = false,
            overshoot = overshoot,
            targetId = nearestTarget?.id,
            angularErrorDeg = angularError ?: 0f,
            pointsAwarded = 0,
            comboMultiplier = config.comboMultiplierFor(combo).coerceAtMost(1),
            timestampMs = timestampMs,
        )
        shotOutcomes += outcome
        lastFeedback = AimFeedback(
            kind = if (overshoot) AimFeedbackKind.OVERSHOOT else AimFeedbackKind.MISS,
            message = if (overshoot) "OVERSHOOT" else "MISS",
            targetId = nearestTarget?.id,
            angularErrorDeg = angularError ?: 0f,
            overshoot = overshoot,
            timestampMs = timestampMs,
        )
    }

    private fun nearestTarget(): AimTarget? {
        var best: AimTarget? = null
        var bestError = Float.MAX_VALUE
        for (target in activeTargets) {
            val error = AimGeometry.angularDistanceDeg(lastAimRay.direction, target.direction)
            if (error < bestError) {
                bestError = error
                best = target
            }
        }
        return best
    }

    private fun nearestAngularError(): Float? {
        val target = nearestTarget() ?: return null
        return AimGeometry.angularDistanceDeg(lastAimRay.direction, target.direction)
    }

    private fun isOvershoot(angularError: Float?): Boolean {
        if (angularError == null) return false
        val target = nearestTarget() ?: return false
        val slack = config.overshootSlackDeg.coerceAtLeast(0f)
        return angularError > target.angularRadiusDeg && angularError <= target.angularRadiusDeg + slack
    }

    // ── Reaction flash ──────────────────────────────────────────────────────

    private fun nextReactionDelayMs(): Long {
        val lo = config.reactionMinDelayMs.coerceAtLeast(100L)
        val hi = config.reactionMaxDelayMs.coerceAtLeast(lo)
        return rng.nextLongInRange(lo, hi)
    }

    private fun armReactionTrial(fromMs: Double) {
        reactionDelayMs = nextReactionDelayMs()
        reactionPhaseStartMs = fromMs
        flashOnsetMsDouble = fromMs + reactionDelayMs
        flashOnsetMsRounded = flashOnsetMsDouble.roundToLong()
        reactionPhase = ReactionPhase.WAITING
        flashColorArgb = CrosshairConfig.NEON_CRIMSON
        flashIntensity = 0.35f
    }

    private fun advanceReaction(appliedDtMs: Double) {
        when (reactionPhase) {
            ReactionPhase.WAITING -> {
                if (elapsedMsDouble >= flashOnsetMsDouble) {
                    reactionPhase = ReactionPhase.FLASH_ACTIVE
                    flashColorArgb = CrosshairConfig.NEON_CYAN
                    updateFlashIntensity()
                    if (elapsedMsDouble - flashOnsetMsDouble >= reactionWindowMs()) {
                        registerReactionTimeout()
                    }
                }
            }
            ReactionPhase.FLASH_ACTIVE -> {
                updateFlashIntensity()
                if (elapsedMsDouble - flashOnsetMsDouble >= reactionWindowMs()) {
                    registerReactionTimeout()
                }
            }
            ReactionPhase.IDLE -> Unit
        }
    }

    private fun reactionWindowMs(): Long = config.reactionWindowMs.coerceAtLeast(100L)

    private fun updateFlashIntensity() {
        val sinceOnset = (elapsedMsDouble - flashOnsetMsDouble).coerceAtLeast(0.0)
        flashIntensity = (1.0 - sinceOnset / FLASH_FADE_MS).coerceIn(0.0, 1.0).toFloat()
    }

    private fun resolveReactionFire(timestampMs: Long) {
        when (reactionPhase) {
            ReactionPhase.WAITING -> {
                // Trigger pulled before the go signal: false-start penalty.
                falseStarts += 1
                misses += 1
                combo = 0
                scoreDouble = (scoreDouble - config.falseStartPenalty).coerceAtLeast(0.0)
                val outcome = AimShotOutcome(
                    hit = false,
                    falseStart = true,
                    angularErrorDeg = 0f,
                    pointsAwarded = -config.falseStartPenalty,
                    timestampMs = timestampMs,
                )
                shotOutcomes += outcome
                lastFeedback = AimFeedback(
                    kind = AimFeedbackKind.FALSE_START,
                    message = "FALSE START −${config.falseStartPenalty}",
                    pointsAwarded = -config.falseStartPenalty,
                    timestampMs = timestampMs,
                )
                armReactionTrial(fromMs = elapsedMsDouble)
            }
            ReactionPhase.FLASH_ACTIVE -> {
                val onset = flashOnsetMsRounded ?: flashOnsetMsDouble.roundToLong()
                val reactionMs = (timestampMs - onset).coerceAtLeast(0L)
                hits += 1
                combo += 1
                maxCombo = max(maxCombo, combo)
                val multiplier = config.comboMultiplierFor(combo)
                val bonus = (((REACTION_BONUS_CEILING_MS - reactionMs.coerceAtLeast(0L))
                    .coerceAtLeast(0L) * 3L) / 10L).toInt()
                val points = (mode.baseScore + bonus) * multiplier
                scoreDouble += points
                ttkRecordsMs += reactionMs.toFloat()
                reactionTimes += reactionMs
                reactionTimeList = reactionMs
                lastReactionMs = reactionMs
                val outcome = AimShotOutcome(
                    hit = true,
                    angularErrorDeg = 0f,
                    timeToKillMs = reactionMs.toFloat(),
                    reactionTimeMs = reactionMs,
                    pointsAwarded = points,
                    comboMultiplier = multiplier,
                    timestampMs = timestampMs,
                )
                shotOutcomes += outcome
                lastFeedback = AimFeedback(
                    kind = AimFeedbackKind.REACTION,
                    message = "${reactionMs}ms ×$multiplier",
                    reactionTimeMs = reactionMs,
                    timeToKillMs = reactionMs.toFloat(),
                    pointsAwarded = points,
                    comboMultiplier = multiplier,
                    timestampMs = timestampMs,
                )
                armReactionTrial(fromMs = elapsedMsDouble)
            }
            ReactionPhase.IDLE -> Unit
        }
    }

    private fun registerReactionTimeout() {
        misses += 1
        combo = 0
        val outcome = AimShotOutcome(
            hit = false,
            timestampMs = currentElapsedRounded(),
        )
        shotOutcomes += outcome
        lastFeedback = AimFeedback(
            kind = AimFeedbackKind.REACTION_TIMEOUT,
            message = "TOO SLOW",
            timestampMs = currentElapsedRounded(),
        )
        armReactionTrial(fromMs = elapsedMsDouble)
    }

    // ── Stat helpers ────────────────────────────────────────────────────────

    private fun meanOf(values: List<Float>): Float =
        if (values.isEmpty()) 0f else values.sum() / values.size

    private fun medianOf(sorted: List<Float>): Float {
        if (sorted.isEmpty()) return 0f
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2f
        }
    }

    private fun percentileOf(sorted: List<Float>, percentile: Float): Float {
        if (sorted.isEmpty()) return 0f
        val index = (ceil(percentile.toDouble() * sorted.size).toInt() - 1)
            .coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    companion object {
        const val GRIDSHOT_TARGET_COUNT: Int = 3
        const val MICRO_MIN_PERIPHERAL_OFFSET_DEG: Float = 8f
        const val FLASH_FADE_MS: Double = 450.0
        const val REACTION_BONUS_CEILING_MS: Long = 500L
        const val MAX_STEP_SECONDS: Float = 1f
        private const val SPAWN_ATTEMPTS: Int = 32
        private const val STRAFE_STEER_TAU_MS: Double = 140.0
    }
}

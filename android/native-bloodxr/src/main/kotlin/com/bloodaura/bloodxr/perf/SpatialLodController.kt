package com.bloodaura.bloodxr.perf

import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

// XREAL Aura display / tuning constants mirrored from bxr_lod_selector.hpp.
const val AURA_LOD_FOV_DEG: Float = 70.0f
const val AURA_LOD_EYE_WIDTH_PX: Float = 1920.0f
const val AURA_LOD_EYE_HEIGHT_PX: Float = 1200.0f
const val AURA_LOD_PIXELS_PER_DEGREE: Float = 32.0f
const val AURA_LOD_REFRESH_HZ: Int = 120
const val AURA_LOD_FOVEAL_FULL_CONE_DEG: Float = 20.0f
const val AURA_LOD_FOVEAL_HALF_ANGLE_DEG: Float = AURA_LOD_FOVEAL_FULL_CONE_DEG * 0.5f
const val AURA_LOD_SUBPIXEL_ANGLE_DEG: Float = 0.15f
const val AURA_LOD_SUBPIXEL_PIXELS: Float = 5.0f
const val AURA_LOD_HYSTERESIS_FRACTION: Float = 0.12f
const val MAX_LOD_BATCH_OBJECTS: Int = 256
const val DEFAULT_LOD_BASE_TRIANGLES: Int = 10_000

private const val LOD_RAD_TO_DEG: Float = 57.29577951308232f

/** Angular detail tiers, ordered richest (hero) to sub-pixel culled. */
enum class LodTier {
    LOD0_HERO,
    LOD1_HIGH,
    LOD2_MEDIUM,
    LOD3_IMPOSTOR,
    CULLED_SUBPIXEL;

    val isVisible: Boolean get() = this != CULLED_SUBPIXEL

    companion object {
        fun fromIndex(index: Int): LodTier = entries[index.coerceIn(0, entries.lastIndex)]
    }
}

/** Thermal pressure tiers that smoothly scale all angular LOD thresholds. */
enum class ThermalLodTier {
    NOMINAL,
    MODERATE,
    ELEVATED,
    CRITICAL,
}

/**
 * Tuning for [SpatialLodController]; defaults match XREAL Aura's 70 deg diagonal
 * FOV, 1920x1200 per-eye panels at 32 PPD, and 120 Hz operation.
 */
data class LodSelectorConfig(
    val pixelsPerDegree: Float = AURA_LOD_PIXELS_PER_DEGREE,
    /** Half-angle of the central 20 deg foveal cone (full cone = +/-10 deg). */
    val fovealHalfAngleDeg: Float = AURA_LOD_FOVEAL_HALF_ANGLE_DEG,
    /** +/- deadband fraction around every angular boundary. */
    val hysteresisFraction: Float = AURA_LOD_HYSTERESIS_FRACTION,
    val subpixelAngleDeg: Float = AURA_LOD_SUBPIXEL_ANGLE_DEG,
    val subpixelPixels: Float = AURA_LOD_SUBPIXEL_PIXELS,
    /** Angular diameter boundaries between LOD0/1, LOD1/2 and LOD2/3. */
    val lodThresholdsDeg: List<Float> = listOf(12.0f, 4.0f, 1.0f),
    /** Smooth threshold scales for NOMINAL / MODERATE / ELEVATED / CRITICAL. */
    val thermalThresholdScales: List<Float> = listOf(1.0f, 1.4f, 1.9f, 2.6f),
    /** Tiers shifted down when the object center lies outside the foveal cone. */
    val fovealLodBias: Int = 1,
    /** Triangle percentage relative to the LOD0 hero mesh, indexed by tier. */
    val trianglePercentByTier: List<Int> = listOf(100, 40, 15, 5, 0),
    val foveationEnabled: Boolean = true,
) {
    init {
        require(pixelsPerDegree.isFinite() && pixelsPerDegree > 0f) {
            "pixelsPerDegree must be finite and positive"
        }
        require(fovealHalfAngleDeg.isFinite() && fovealHalfAngleDeg > 0f && fovealHalfAngleDeg <= 90f) {
            "fovealHalfAngleDeg must be in (0, 90]"
        }
        require(hysteresisFraction.isFinite() && hysteresisFraction >= 0f && hysteresisFraction < 1f) {
            "hysteresisFraction must be in [0, 1)"
        }
        require(subpixelAngleDeg.isFinite() && subpixelAngleDeg >= 0f) {
            "subpixelAngleDeg must be finite and non-negative"
        }
        require(subpixelPixels.isFinite() && subpixelPixels >= 0f) {
            "subpixelPixels must be finite and non-negative"
        }
        require(
            lodThresholdsDeg.size == 3 &&
                lodThresholdsDeg.all { it.isFinite() && it > 0f } &&
                lodThresholdsDeg[0] > lodThresholdsDeg[1] &&
                lodThresholdsDeg[1] > lodThresholdsDeg[2],
        ) {
            "lodThresholdsDeg must contain three descending positive thresholds"
        }
        require(
            thermalThresholdScales.size == 4 &&
                thermalThresholdScales.all { it.isFinite() && it > 0f },
        ) {
            "thermalThresholdScales must contain four positive scales"
        }
        require(fovealLodBias in 0..3) { "fovealLodBias must be in 0..3" }
        require(
            trianglePercentByTier.size == LodTier.entries.size &&
                trianglePercentByTier.all { it in 0..100 },
        ) {
            "trianglePercentByTier must contain one percentage per LodTier in 0..100"
        }
    }
}

data class LodVec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
)

data class LodCamera(
    val position: LodVec3 = LodVec3(),
    val forward: LodVec3 = LodVec3(0f, 0f, -1f),
)

data class LodObject(
    val entityId: Int,
    val center: LodVec3,
    val radius: Float,
    val baseTriangles: Int = DEFAULT_LOD_BASE_TRIANGLES,
)

data class LodSelection(
    val tier: LodTier,
    val rawTier: LodTier,
    val angularDeg: Float,
    val pixelCoverage: Float,
    val angularOffsetDeg: Float,
    val foveated: Boolean,
    val hysteresisHeld: Boolean,
    val valid: Boolean,
) {
    companion object {
        val INVALID: LodSelection = LodSelection(
            tier = LodTier.CULLED_SUBPIXEL,
            rawTier = LodTier.CULLED_SUBPIXEL,
            angularDeg = 0f,
            pixelCoverage = 0f,
            angularOffsetDeg = 0f,
            foveated = false,
            hysteresisHeld = false,
            valid = false,
        )
    }
}

data class LodBatchResult(
    val selections: List<LodSelection>,
    val tierCounts: Map<LodTier, Int>,
    val estimatedTriangles: Long,
    val evaluatedCount: Int,
    val requestedCount: Int,
    val truncated: Boolean,
) {
    fun count(tier: LodTier): Int = tierCounts[tier] ?: 0
}

/**
 * Kotlin mirror of `bxr_lod_selector.hpp`: angular screen-space LOD selection
 * with +/-12% hysteresis, a +1 foveal bias outside the central 20 deg cone,
 * smooth thermal threshold scaling, per-entity state and triangle budgeting.
 *
 * Entity state is keyed by [LodObject.entityId]. Batch evaluation processes at
 * most [MAX_LOD_BATCH_OBJECTS] (256) objects per call and is allocation-light.
 */
class SpatialLodController(
    val config: LodSelectorConfig = LodSelectorConfig(),
) {
    // Stores the raw (pre-bias) tier so foveal/thermal changes do not corrupt
    // the hysteresis deadband history for an entity.
    private val rawTierByEntity = HashMap<Int, LodTier>()

    /** Number of entities currently tracked for hysteresis. */
    val trackedEntityCount: Int
        @Synchronized get() = rawTierByEntity.size

    /** Clears all per-entity hysteresis state. */
    @Synchronized
    fun reset() {
        rawTierByEntity.clear()
    }

    /** Removes one entity's hysteresis state; returns true if it was tracked. */
    @Synchronized
    fun removeEntity(entityId: Int): Boolean = rawTierByEntity.remove(entityId) != null

    /** Current raw (pre-bias) hysteresis tier for an entity, or null if untracked. */
    @Synchronized
    fun rawTierFor(entityId: Int): LodTier? = rawTierByEntity[entityId]

    /**
     * Evaluates one object, updating its per-entity hysteresis state.
     *
     * Invalid objects (NaN/Inf center or radius, or negative radius) return
     * [LodSelection.INVALID] without touching the entity's state.
     */
    @Synchronized
    fun evaluate(
        camera: LodCamera,
        obj: LodObject,
        thermalTier: ThermalLodTier = ThermalLodTier.NOMINAL,
    ): LodSelection = evaluateInternal(camera, obj, thermalTier)

    /**
     * Evaluates a batch of objects, updating per-entity hysteresis state for
     * each finite object. Objects beyond index 255 are ignored and reported via
     * [LodBatchResult.truncated].
     */
    @Synchronized
    fun evaluateBatch(
        camera: LodCamera,
        objects: List<LodObject>,
        thermalTier: ThermalLodTier = ThermalLodTier.NOMINAL,
    ): LodBatchResult {
        val requested = objects.size
        val limit = minOf(requested, MAX_LOD_BATCH_OBJECTS)
        val truncated = requested > MAX_LOD_BATCH_OBJECTS

        val selections = ArrayList<LodSelection>(limit)
        val counts = LinkedHashMap<LodTier, Int>(LodTier.entries.size)
        LodTier.entries.forEach { counts[it] = 0 }
        var triangles = 0L

        for (i in 0 until limit) {
            val obj = objects[i]
            val selection = evaluateInternal(camera, obj, thermalTier)
            selections.add(selection)
            counts[selection.tier] = (counts[selection.tier] ?: 0) + 1
            triangles += estimateTriangles(obj.baseTriangles, selection.tier, config).toLong()
        }

        return LodBatchResult(
            selections = selections.toList(),
            tierCounts = counts.toMap(),
            estimatedTriangles = triangles,
            evaluatedCount = limit,
            requestedCount = requested,
            truncated = truncated,
        )
    }

    private fun evaluateInternal(
        camera: LodCamera,
        obj: LodObject,
        thermalTier: ThermalLodTier,
    ): LodSelection {
        if (!isFinite(camera.position) || !isFinite(obj.center) ||
            !obj.radius.isFinite() || obj.radius < 0f
        ) {
            return LodSelection.INVALID
        }

        val dx = obj.center.x - camera.position.x
        val dy = obj.center.y - camera.position.y
        val dz = obj.center.z - camera.position.z
        val distance = sqrt(dx * dx + dy * dy + dz * dz)

        val angularDeg = projectedAngularDiameterDeg(obj.radius, distance)
        val pixelCov = pixelCoverage(angularDeg, config.pixelsPerDegree)
        val offsetDeg = angularOffsetDeg(camera, obj.center)
        val foveated = offsetDeg <= config.fovealHalfAngleDeg

        // Smooth thermal scaling of every angular / pixel threshold.
        val thermalScale = config.thermalThresholdScales[thermalTier.ordinal]
        val threshold0 = config.lodThresholdsDeg[0] * thermalScale
        val threshold1 = config.lodThresholdsDeg[1] * thermalScale
        val threshold2 = config.lodThresholdsDeg[2] * thermalScale
        val cullAngle = config.subpixelAngleDeg * thermalScale
        val cullPixels = config.subpixelPixels * thermalScale
        val hysteresis = config.hysteresisFraction

        val candidate = nominalTier(
            angularDeg = angularDeg,
            pixelCoverage = pixelCov,
            threshold0 = threshold0,
            threshold1 = threshold1,
            threshold2 = threshold2,
            cullAngle = cullAngle,
            cullPixels = cullPixels,
        )

        val previous = rawTierByEntity[obj.entityId]
        var rawTier = candidate
        var held = false

        if (previous != null) {
            if (candidate == previous) {
                rawTier = previous
            } else if (candidate.ordinal > previous.ordinal) {
                // Degrading: keep the richer tier until below boundary*(1-h).
                val hold: Boolean = if (previous == LodTier.LOD3_IMPOSTOR) {
                    angularDeg >= cullAngle * (1f - hysteresis) &&
                        pixelCov >= cullPixels * (1f - hysteresis)
                } else {
                    val boundary = config.lodThresholdsDeg[previous.ordinal] * thermalScale
                    angularDeg >= boundary * (1f - hysteresis)
                }
                rawTier = if (hold) previous else candidate
                held = hold
            } else {
                // Upgrading: stay lean until boundary*(1+h) is cleared.
                val promote: Boolean = if (previous == LodTier.CULLED_SUBPIXEL) {
                    angularDeg >= cullAngle * (1f + hysteresis) &&
                        pixelCov >= cullPixels * (1f + hysteresis)
                } else {
                    val boundary = config.lodThresholdsDeg[previous.ordinal - 1] * thermalScale
                    angularDeg >= boundary * (1f + hysteresis)
                }
                rawTier = if (promote) candidate else previous
                held = !promote
            }
        }

        rawTierByEntity[obj.entityId] = rawTier

        var finalTier = rawTier
        if (rawTier != LodTier.CULLED_SUBPIXEL && config.foveationEnabled &&
            !foveated && config.fovealLodBias != 0
        ) {
            val biased = (rawTier.ordinal + config.fovealLodBias).coerceIn(0, 3)
            finalTier = LodTier.entries[biased]
        }

        return LodSelection(
            tier = finalTier,
            rawTier = rawTier,
            angularDeg = angularDeg,
            pixelCoverage = pixelCov,
            angularOffsetDeg = offsetDeg,
            foveated = foveated,
            hysteresisHeld = held,
            valid = true,
        )
    }

    private fun nominalTier(
        angularDeg: Float,
        pixelCoverage: Float,
        threshold0: Float,
        threshold1: Float,
        threshold2: Float,
        cullAngle: Float,
        cullPixels: Float,
    ): LodTier = when {
        angularDeg < cullAngle || pixelCoverage < cullPixels -> LodTier.CULLED_SUBPIXEL
        angularDeg >= threshold0 -> LodTier.LOD0_HERO
        angularDeg >= threshold1 -> LodTier.LOD1_HIGH
        angularDeg >= threshold2 -> LodTier.LOD2_MEDIUM
        else -> LodTier.LOD3_IMPOSTOR
    }

    private fun isFinite(v: LodVec3): Boolean =
        v.x.isFinite() && v.y.isFinite() && v.z.isFinite()

    companion object {
        /** Projected angular diameter of a bounding sphere in degrees. */
        @JvmStatic
        fun projectedAngularDiameterDeg(radius: Float, distance: Float): Float {
            if (!radius.isFinite() || !distance.isFinite() || radius <= 0f) {
                return 0f
            }
            val clampedDistance = if (distance > 0f) distance else 0f
            val degrees = 2f * atan2(radius, clampedDistance) * LOD_RAD_TO_DEG
            return if (degrees > 180f) 180f else degrees
        }

        /** Angular diameter converted to eye pixels at the given density. */
        @JvmStatic
        fun pixelCoverage(
            angularDeg: Float,
            pixelsPerDegree: Float = AURA_LOD_PIXELS_PER_DEGREE,
        ): Float {
            if (!angularDeg.isFinite() || !pixelsPerDegree.isFinite() ||
                angularDeg <= 0f || pixelsPerDegree <= 0f
            ) {
                return 0f
            }
            return angularDeg * pixelsPerDegree
        }

        /**
         * Angle in degrees between the camera gaze vector and the direction to
         * the object center. Degenerate vectors fall back to 0 deg.
         */
        @JvmStatic
        fun angularOffsetDeg(camera: LodCamera, center: LodVec3): Float {
            val dx = center.x - camera.position.x
            val dy = center.y - camera.position.y
            val dz = center.z - camera.position.z
            val distance = sqrt(dx * dx + dy * dy + dz * dz)
            if (!(distance > 1e-6f) || !distance.isFinite()) {
                return 0f
            }

            val fx = camera.forward.x
            val fy = camera.forward.y
            val fz = camera.forward.z
            val forwardLength = sqrt(fx * fx + fy * fy + fz * fz)
            if (!(forwardLength > 1e-6f) || !forwardLength.isFinite()) {
                return 0f
            }

            var dot = (dx * fx + dy * fy + dz * fz) / (distance * forwardLength)
            if (!dot.isFinite()) {
                return 0f
            }
            dot = dot.coerceIn(-1f, 1f)
            return acos(dot) * LOD_RAD_TO_DEG
        }

        /** Integer triangle estimate for a tier, matching the C++ implementation. */
        @JvmStatic
        fun estimateTriangles(
            baseTriangles: Int,
            tier: LodTier,
            config: LodSelectorConfig = LodSelectorConfig(),
        ): Int {
            val base = if (baseTriangles > 0) baseTriangles else 0
            val percent = config.trianglePercentByTier[tier.ordinal].coerceIn(0, 100)
            return ((base.toLong() * percent) / 100L).toInt()
        }
    }
}

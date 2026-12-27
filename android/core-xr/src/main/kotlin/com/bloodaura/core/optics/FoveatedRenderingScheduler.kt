package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.ThermalBand
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable

/**
 * Vulkan fragment shading rate used for one foveation zone.
 *
 * The rate is expressed as the `W×H` pixel footprint that shares a single
 * fragment shader invocation, matching `VkFragmentShadingRateNV` /
 * `VK_KHR_fragment_shading_rate`:
 *
 *  - [RATE_1X1]: one shaded sample per pixel (`1.0`, full sharpness)
 *  - [RATE_2X1]: one shaded sample per 2 horizontal pixels (`0.5`)
 *  - [RATE_2X2]: one shaded sample per 2×2 pixels (`0.25`)
 *  - [RATE_4X2]: one shaded sample per 4×2 pixels (`0.125`)
 *
 * A VRS rate reduces fragment shading cost, not the panel's spatial output
 * resolution: the 1920×1200 Micro-OLED still receives every output pixel, but
 * neighbouring pixels share a reduced-rate shaded result.
 */
@Serializable
enum class VrsShadingRate(
    val code: String,
    val horizontalPixels: Int,
    val verticalPixels: Int,
) {
    RATE_1X1("1x1", 1, 1),
    RATE_2X1("2x1", 2, 1),
    RATE_2X2("2x2", 2, 2),
    RATE_4X2("4x2", 4, 2),
    ;

    /** Number of full-rate pixels represented by one shaded sample. */
    val divisor: Int
        get() = horizontalPixels * verticalPixels

    /** Fraction of full-rate fragment shading work performed in this zone. */
    val shadedFraction: Float
        get() = 1f / divisor.toFloat()

    /** Effective linear sharpness along the horizontal axis (`1 / W`). */
    val linearScaleX: Float
        get() = 1f / horizontalPixels.toFloat()

    /** Effective linear sharpness along the vertical axis (`1 / H`). */
    val linearScaleY: Float
        get() = 1f / verticalPixels.toFloat()
}

/** Foveation zones ordered from the gaze centre outwards. */
@Serializable
enum class FoveationZone {
    /** Inner gaze zone: always `1x1` at 32 PPD / full sharpness. */
    INNER_GAZE,

    /** Mid ring around the gaze zone: `2x1` or `2x2`, 0.75× multi-res target. */
    MID_RING,

    /** Outer periphery: `2x2` or `4x2`, 0.5× multi-res target. */
    OUTER_PERIPHERY,
}

/**
 * Aggressiveness tier selected from the preset, frame-time headroom and
 * thermal band. The numeric [level] is ordered so higher values shade fewer
 * pixels.
 */
@Serializable
enum class FoveationTier(val level: Int) {
    /** Foveation disabled; every zone shades at `1x1`. */
    OFF(0),

    /** Conservative zones: `1x1` inner, `2x1` mid ring, `2x2` outer. */
    LIGHT(1),

    /** Moderate zones: `1x1` inner, `2x2` mid ring, `2x2` outer. */
    MODERATE(2),

    /** Aggressive zones: `1x1` inner, `2x2` mid ring, `4x2` outer. */
    AGGRESSIVE(3),
    ;

    /** Normalised aggressiveness in `0f..1f` for telemetry / sliders. */
    val aggressiveness: Float
        get() = level / 3f
}

/**
 * User-facing foveated rendering preset.
 *
 * Each preset carries its own refresh target (so frame-time headroom is
 * measured against the right budget), its base aggressiveness tier and the
 * allowed tier envelope. Dynamic adaptation can move within
 * [minTier]..[maxTier] but never changes the intent of the preset.
 *
 *  - [OFF]: never foveates.
 *  - [BALANCED]: 90 Hz, starts LIGHT (`~31%` savings), escalates up to
 *    AGGRESSIVE (`~43%`) under frame-time pressure or thermal stress.
 *  - [PERFORMANCE_120HZ]: 120 Hz (`8.33 ms` budget), starts MODERATE
 *    (`~42%`), relaxes to LIGHT when there is ample headroom and escalates to
 *    AGGRESSIVE when tight or hot.
 *  - [THERMAL_SAVER]: 72 Hz, starts AGGRESSIVE (`~43%`) and only relaxes to
 *    MODERATE when thermal is nominal and there is ample headroom.
 */
@Serializable
enum class FoveationPreset(
    val label: String,
    val targetRefreshHz: Int,
    val baseTier: FoveationTier,
    val minTier: FoveationTier,
    val maxTier: FoveationTier,
) {
    OFF(
        label = "Off",
        targetRefreshHz = 90,
        baseTier = FoveationTier.OFF,
        minTier = FoveationTier.OFF,
        maxTier = FoveationTier.OFF,
    ),
    BALANCED(
        label = "Balanced",
        targetRefreshHz = 90,
        baseTier = FoveationTier.LIGHT,
        minTier = FoveationTier.LIGHT,
        maxTier = FoveationTier.AGGRESSIVE,
    ),
    PERFORMANCE_120HZ(
        label = "Performance 120 Hz",
        targetRefreshHz = 120,
        baseTier = FoveationTier.MODERATE,
        minTier = FoveationTier.LIGHT,
        maxTier = FoveationTier.AGGRESSIVE,
    ),
    THERMAL_SAVER(
        label = "Thermal Saver",
        targetRefreshHz = 72,
        baseTier = FoveationTier.AGGRESSIVE,
        minTier = FoveationTier.MODERATE,
        maxTier = FoveationTier.AGGRESSIVE,
    ),
}

/**
 * Half-open pixel rectangle in panel coordinates (`right` / `bottom`
 * exclusive), aligned to the 16 px VRS tile grid when produced by
 * [FoveatedRenderingScheduler].
 */
@Serializable
data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int
        get() = (right - left).coerceAtLeast(0)

    val height: Int
        get() = (bottom - top).coerceAtLeast(0)

    val isEmpty: Boolean
        get() = width <= 0 || height <= 0

    val areaPixels: Long
        get() = width.toLong() * height.toLong()

    /** Returns the overlapping rectangle, or [EMPTY] when the two do not overlap. */
    fun intersection(other: PixelRect): PixelRect {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (r <= l || b <= t) EMPTY else PixelRect(l, t, r, b)
    }

    fun intersects(other: PixelRect): Boolean = !intersection(other).isEmpty

    companion object {
        @JvmField
        val EMPTY: PixelRect = PixelRect(0, 0, 0, 0)
    }
}

/**
 * One zone of a [FoveationPlan]. For the inner zone [rects] has a single
 * rectangle; rings are decomposed into up to four non-overlapping rectangles
 * (top, bottom, left, right strips) that exactly tile the ring around the
 * enclosed region.
 */
@Serializable
data class FoveationZonePlan(
    val zone: FoveationZone,
    val shadingRate: VrsShadingRate,
    /** Target linear scale for a multi-resolution fallback path (1.0 / 0.75 / 0.5). */
    val multiResolutionScale: Float,
    val rects: List<PixelRect>,
    val areaPixelsPerEye: Long,
    val shadedPixelsPerEye: Long,
) {
    val areaPixelsTotal: Long
        get() = areaPixelsPerEye * 2L

    val shadedPixelsTotal: Long
        get() = shadedPixelsPerEye * 2L

    /** Ratio of shaded to full-rate pixels in this zone (`0.125f..1f`). */
    val shadedFraction: Float
        get() = if (areaPixelsPerEye <= 0L) {
            1f
        } else {
            shadedPixelsPerEye.toFloat() / areaPixelsPerEye.toFloat()
        }
}

/**
 * Immutable, serializable foveation plan for one frame on XREAL Aura's dual
 * 1920×1200 Sony Micro-OLED panels (70° diagonal FOV, 32 PPD at centre).
 *
 * [zones] always contains exactly three entries in order
 * [FoveationZone.INNER_GAZE], [FoveationZone.MID_RING],
 * [FoveationZone.OUTER_PERIPHERY], and their rectangles partition one panel
 * exactly. Pixel counters are reported per eye and for both eyes combined;
 * [savingsPercent] is the exact percentage of full-rate fragment shading
 * eliminated on both panels.
 */
@Serializable
data class FoveationPlan(
    val preset: FoveationPreset,
    val tier: FoveationTier,
    /** Clamped, safe gaze coordinate in `0f..1f` (0.5 when input was non-finite). */
    val gazeX: Float,
    val gazeY: Float,
    val thermalBand: ThermalBand,
    val targetRefreshHz: Int,
    val targetFrameTimeMs: Float,
    /** Sanitised frame time; nominal 80%-of-budget fallback when input was not measurable. */
    val frameTimeMs: Float,
    val headroomMs: Float,
    /** `(targetFrameTimeMs - frameTimeMs) / targetFrameTimeMs`; positive means headroom. */
    val headroomFraction: Float,
    /** Inner gaze-zone PPD at `1x1` (Aura centre-panel density: 32 PPD). */
    val innerPpd: Float,
    val zones: List<FoveationZonePlan>,
    val shadedPixelsPerEye: Long,
    val fullRatePixelsPerEye: Long,
    val shadedPixelsTotal: Long,
    val fullRatePixelsTotal: Long,
    /** Exact estimated shaded-pixel saving in percent (`0f` when disabled). */
    val savingsPercent: Float,
) {
    val isEnabled: Boolean
        get() = tier != FoveationTier.OFF

    val aggressiveness: Float
        get() = tier.aggressiveness

    val shadedFraction: Float
        get() = if (fullRatePixelsPerEye <= 0L) {
            1f
        } else {
            shadedPixelsPerEye.toFloat() / fullRatePixelsPerEye.toFloat()
        }

    val savedPixelsPerEye: Long
        get() = fullRatePixelsPerEye - shadedPixelsPerEye

    val savedPixelsTotal: Long
        get() = fullRatePixelsTotal - shadedPixelsTotal

    val innerZone: FoveationZonePlan?
        get() = zones.firstOrNull { it.zone == FoveationZone.INNER_GAZE }

    val midZone: FoveationZonePlan?
        get() = zones.firstOrNull { it.zone == FoveationZone.MID_RING }

    val outerZone: FoveationZonePlan?
        get() = zones.firstOrNull { it.zone == FoveationZone.OUTER_PERIPHERY }
}

/**
 * Computes Vulkan VRS / multi-resolution foveation zones for XREAL Aura's
 * 70° FOV dual 1920×1200 Micro-OLED displays.
 *
 * ### Zones
 *  - **Inner gaze zone** — `1x1` at 32 PPD full sharpness on every preset.
 *  - **Mid ring** — `2x1` (LIGHT) or `2x2` (MODERATE / AGGRESSIVE), 0.75×
 *    multi-resolution target.
 *  - **Outer periphery** — `2x2` (LIGHT / MODERATE) or `4x2` (AGGRESSIVE),
 *    0.5× multi-resolution target.
 *
 * ### Geometry
 * Zones are axis-aligned rectangles centred on the clamped gaze point and
 * snapped to Aura's 16 px VRS tile grid (120 × 75 tiles per eye, 2 304 000
 * pixels per eye, 4 608 000 for both eyes). Zone sizes are fixed per tier and
 * rectangle placement is clamped to the panel, so the inner zone keeps its
 * full area even at the edge of the field of view and every zone's pixel
 * counts (and therefore the shaded-pixel savings) stay exact and independent
 * of gaze position.
 *
 * ### Exact savings
 * Shaded pixels are `zoneArea / rate.divisor`; the scheduler sums the three
 * zones and computes
 * `savingsPercent = (1 - shaded / fullRate) × 100`.
 * The three non-off tiers save approximately:
 *
 *  - LIGHT: `31.37 %` (inner `82×51` tiles, mid `108×68`, `2x1` mid / `2x2` outer)
 *  - MODERATE: `42.08 %` (inner `79×50` tiles, mid `110×69`, `2x2` mid / `2x2` outer)
 *  - AGGRESSIVE: `43.44 %` (inner `79×50` tiles, mid `113×71`, `2x2` mid / `4x2` outer)
 *
 * All three sit inside the expected 30–48 % band.
 *
 * ### Adaptation
 * Frame-time headroom is measured against the preset's own refresh budget
 * (`1000 / targetRefreshHz` ms). Pressure is the dominant of frame-time and
 * thermal stress:
 *
 *  - headroom ≥ 25 % → −1 tier (relax)
 *  - headroom ≥ 10 % → 0 (healthy)
 *  - headroom ≥ 0 % → +1 (tight, < 10 % headroom)
 *  - over budget by ≤ 15 % → +2
 *  - over budget by > 15 % → +3 (severe)
 *  - thermal: NOMINAL 0, WARM +1, HOT +2, CRITICAL +3
 *
 * The resulting tier is clamped to the preset envelope. A non-finite,
 * zero or negative `frameTimeMs` is treated as "not yet measured" and falls
 * back to a nominal 20 % headroom (80 % of the budget), selecting the
 * preset's base tier.
 *
 * Non-finite gaze values fall back to panel centre `(0.5, 0.5)`; finite gaze
 * values are clamped to `0f..1f`.
 */
class FoveatedRenderingScheduler {

    /**
     * Returns the frame budget in milliseconds for [preset]'s refresh target.
     */
    fun targetFrameTimeMs(preset: FoveationPreset): Float =
        1000f / preset.targetRefreshHz.toFloat()

    /**
     * Builds a foveation plan for one frame. Pure and allocation-light; safe
     * to call every frame with the latest measured frame time and thermal band.
     *
     * @param preset selected foveation preset.
     * @param gazeX normalised horizontal gaze in `0f..1f` (left → right).
     * @param gazeY normalised vertical gaze in `0f..1f` (top → bottom).
     * @param frameTimeMs measured frame time; non-finite / ≤ 0 assumes nominal
     *   20 % headroom and the preset's base tier.
     * @param thermalBand current puck thermal band.
     */
    fun computePlan(
        preset: FoveationPreset,
        gazeX: Float = 0.5f,
        gazeY: Float = 0.5f,
        frameTimeMs: Float = Float.NaN,
        thermalBand: ThermalBand = ThermalBand.NOMINAL,
    ): FoveationPlan {
        val targetHz = preset.targetRefreshHz
        val targetMs = 1000f / targetHz.toFloat()
        val measured = frameTimeMs.isFinite() && frameTimeMs > 0f
        val effectiveFrameTimeMs = if (measured) {
            frameTimeMs
        } else {
            targetMs * (1f - NOMINAL_HEADROOM_FRACTION)
        }
        val headroomMs = targetMs - effectiveFrameTimeMs
        val headroomFraction = headroomMs / targetMs

        val tier = selectTier(preset, headroomFraction, thermalBand)
        val safeGazeX = sanitizeGaze(gazeX)
        val safeGazeY = sanitizeGaze(gazeY)
        val spec = specFor(tier)

        val panelTilesW = PANEL_WIDTH_PX / VRS_TILE_SIZE_PX
        val panelTilesH = PANEL_HEIGHT_PX / VRS_TILE_SIZE_PX
        val gazeTileX = safeGazeX * panelTilesW
        val gazeTileY = safeGazeY * panelTilesH

        val innerWTiles = roundedTileSpan(spec.innerWidthFraction, panelTilesW)
        val innerHTiles = roundedTileSpan(spec.innerHeightFraction, panelTilesH)
        val midWTiles = roundedTileSpan(spec.midWidthFraction, panelTilesW)
        val midHTiles = roundedTileSpan(spec.midHeightFraction, panelTilesH)

        val innerRect = tileRect(
            leftTiles = tileStart(gazeTileX, innerWTiles, panelTilesW),
            topTiles = tileStart(gazeTileY, innerHTiles, panelTilesH),
            widthTiles = innerWTiles,
            heightTiles = innerHTiles,
        )
        val midRect = tileRect(
            leftTiles = tileStart(gazeTileX, midWTiles, panelTilesW),
            topTiles = tileStart(gazeTileY, midHTiles, panelTilesH),
            widthTiles = midWTiles,
            heightTiles = midHTiles,
        )
        val panelRect = PixelRect(0, 0, PANEL_WIDTH_PX, PANEL_HEIGHT_PX)

        // Placement keeps the inner rect inside the mid rect at every tier and
        // every clamped gaze position; intersect defensively so the partition
        // remains exact even if tier dimensions change later.
        val safeInnerRect = innerRect.intersection(midRect)
        val innerRects = if (safeInnerRect.isEmpty) emptyList() else listOf(safeInnerRect)
        val midRects = frameRects(midRect, safeInnerRect)
        val outerRects = frameRects(panelRect, midRect)

        val zones = listOf(
            buildZone(
                zone = FoveationZone.INNER_GAZE,
                rate = spec.innerRate,
                multiResolutionScale = spec.innerMultiResolutionScale,
                rects = innerRects,
            ),
            buildZone(
                zone = FoveationZone.MID_RING,
                rate = spec.midRate,
                multiResolutionScale = spec.midMultiResolutionScale,
                rects = midRects,
            ),
            buildZone(
                zone = FoveationZone.OUTER_PERIPHERY,
                rate = spec.outerRate,
                multiResolutionScale = spec.outerMultiResolutionScale,
                rects = outerRects,
            ),
        )

        val shadedPerEye = zones.sumOf { it.shadedPixelsPerEye }
        val fullPerEye = panelRect.areaPixels
        val shadedTotal = shadedPerEye * EYE_COUNT
        val fullTotal = fullPerEye * EYE_COUNT
        val savingsPercent = if (fullPerEye <= 0L) {
            0f
        } else {
            ((fullPerEye - shadedPerEye).toDouble() * 100.0 / fullPerEye.toDouble()).toFloat()
        }

        return FoveationPlan(
            preset = preset,
            tier = tier,
            gazeX = safeGazeX,
            gazeY = safeGazeY,
            thermalBand = thermalBand,
            targetRefreshHz = targetHz,
            targetFrameTimeMs = targetMs,
            frameTimeMs = effectiveFrameTimeMs,
            headroomMs = headroomMs,
            headroomFraction = headroomFraction,
            innerPpd = AuraHardwareProfile.PPD,
            zones = zones,
            shadedPixelsPerEye = shadedPerEye,
            fullRatePixelsPerEye = fullPerEye,
            shadedPixelsTotal = shadedTotal,
            fullRatePixelsTotal = fullTotal,
            savingsPercent = savingsPercent,
        )
    }

    /**
     * Selects the aggressiveness tier from preset, headroom and thermal band.
     *
     * A comfortable frame time only relaxes a preset when the thermal band is
     * NOMINAL; otherwise the dominant stressor (frame time or thermal) wins.
     */
    fun selectTier(
        preset: FoveationPreset,
        headroomFraction: Float,
        thermalBand: ThermalBand = ThermalBand.NOMINAL,
    ): FoveationTier {
        val framePressure = pressureForHeadroom(headroomFraction)
        val thermalPressure = pressureForThermal(thermalBand)
        val delta = if (thermalPressure == 0) {
            framePressure
        } else {
            max(framePressure, thermalPressure)
        }
        val level = (preset.baseTier.level + delta).coerceIn(
            preset.minTier.level,
            preset.maxTier.level,
        )
        return FoveationTier.entries.first { it.level == level }
    }

    private fun buildZone(
        zone: FoveationZone,
        rate: VrsShadingRate,
        multiResolutionScale: Float,
        rects: List<PixelRect>,
    ): FoveationZonePlan {
        val liveRects = rects.filter { !it.isEmpty }
        val area = liveRects.sumOf { it.areaPixels }
        val shaded = area / rate.divisor.toLong()
        return FoveationZonePlan(
            zone = zone,
            shadingRate = rate,
            multiResolutionScale = multiResolutionScale,
            rects = liveRects,
            areaPixelsPerEye = area,
            shadedPixelsPerEye = shaded,
        )
    }

    private fun tileRect(
        leftTiles: Int,
        topTiles: Int,
        widthTiles: Int,
        heightTiles: Int,
    ): PixelRect = PixelRect(
        left = leftTiles * VRS_TILE_SIZE_PX,
        top = topTiles * VRS_TILE_SIZE_PX,
        right = (leftTiles + widthTiles) * VRS_TILE_SIZE_PX,
        bottom = (topTiles + heightTiles) * VRS_TILE_SIZE_PX,
    )

    private data class TierSpec(
        val innerWidthFraction: Float,
        val innerHeightFraction: Float,
        val midWidthFraction: Float,
        val midHeightFraction: Float,
        val innerRate: VrsShadingRate,
        val midRate: VrsShadingRate,
        val outerRate: VrsShadingRate,
        val innerMultiResolutionScale: Float,
        val midMultiResolutionScale: Float,
        val outerMultiResolutionScale: Float,
    )

    companion object {
        /** XREAL Aura per-eye Micro-OLED panel width in pixels. */
        const val PANEL_WIDTH_PX: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_W

        /** XREAL Aura per-eye Micro-OLED panel height in pixels. */
        const val PANEL_HEIGHT_PX: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_H

        /** Per-eye pixel count (2 304 000). */
        const val PANEL_PIXELS_PER_EYE: Int = PANEL_WIDTH_PX * PANEL_HEIGHT_PX

        /** Both eyes combined (4 608 000). */
        const val PANEL_PIXELS_TOTAL: Int = PANEL_PIXELS_PER_EYE * 2

        /** Hardware VRS shading tile edge in pixels (16×16 tiles). */
        const val VRS_TILE_SIZE_PX: Int = 16

        /** Dual-eye stereo panel count. */
        const val EYE_COUNT: Long = 2L

        /** Assumed headroom when no valid frame time has been measured. */
        const val NOMINAL_HEADROOM_FRACTION: Float = 0.20f

        /** At or above this headroom one tier relaxes (unless thermal stress dominates). */
        const val COMFORTABLE_HEADROOM_FRACTION: Float = 0.25f

        /** At or above this headroom the frame is considered healthy. */
        const val HEALTHY_HEADROOM_FRACTION: Float = 0.10f

        /** Over-budget tolerance before pressure jumps from +2 to +3. */
        const val OVER_BUDGET_PRESSURE_FRACTION: Float = 0.15f

        /** Default singleton for callers that do not need a custom scheduler instance. */
        @JvmField
        val DEFAULT: FoveatedRenderingScheduler = FoveatedRenderingScheduler()

        private val LIGHT_SPEC = TierSpec(
            innerWidthFraction = 0.68f,
            innerHeightFraction = 0.68f,
            midWidthFraction = 0.90f,
            midHeightFraction = 0.90f,
            innerRate = VrsShadingRate.RATE_1X1,
            midRate = VrsShadingRate.RATE_2X1,
            outerRate = VrsShadingRate.RATE_2X2,
            innerMultiResolutionScale = 1.0f,
            midMultiResolutionScale = 0.75f,
            outerMultiResolutionScale = 0.5f,
        )

        private val MODERATE_SPEC = TierSpec(
            innerWidthFraction = 0.66f,
            innerHeightFraction = 0.66f,
            midWidthFraction = 0.92f,
            midHeightFraction = 0.92f,
            innerRate = VrsShadingRate.RATE_1X1,
            midRate = VrsShadingRate.RATE_2X2,
            outerRate = VrsShadingRate.RATE_2X2,
            innerMultiResolutionScale = 1.0f,
            midMultiResolutionScale = 0.75f,
            outerMultiResolutionScale = 0.5f,
        )

        private val AGGRESSIVE_SPEC = TierSpec(
            innerWidthFraction = 0.66f,
            innerHeightFraction = 0.66f,
            midWidthFraction = 0.94f,
            midHeightFraction = 0.94f,
            innerRate = VrsShadingRate.RATE_1X1,
            midRate = VrsShadingRate.RATE_2X2,
            outerRate = VrsShadingRate.RATE_4X2,
            innerMultiResolutionScale = 1.0f,
            midMultiResolutionScale = 0.75f,
            outerMultiResolutionScale = 0.5f,
        )

        private val OFF_SPEC = TierSpec(
            innerWidthFraction = 0.66f,
            innerHeightFraction = 0.66f,
            midWidthFraction = 0.92f,
            midHeightFraction = 0.92f,
            innerRate = VrsShadingRate.RATE_1X1,
            midRate = VrsShadingRate.RATE_1X1,
            outerRate = VrsShadingRate.RATE_1X1,
            innerMultiResolutionScale = 1.0f,
            midMultiResolutionScale = 1.0f,
            outerMultiResolutionScale = 1.0f,
        )

        private fun specFor(tier: FoveationTier): TierSpec = when (tier) {
            FoveationTier.OFF -> OFF_SPEC
            FoveationTier.LIGHT -> LIGHT_SPEC
            FoveationTier.MODERATE -> MODERATE_SPEC
            FoveationTier.AGGRESSIVE -> AGGRESSIVE_SPEC
        }

        /**
         * Clamps a normalised gaze coordinate to `0f..1f`. NaN and ±Infinity
         * fall back to panel centre `0.5f`.
         */
        fun sanitizeGaze(value: Float): Float {
            if (!value.isFinite()) return 0.5f
            return value.coerceIn(0f, 1f)
        }

        /**
         * Maps frame-time headroom fraction to a tier delta:
         * `-1` comfortable, `0` healthy, `+1` tight, `+2` over budget,
         * `+3` severely over budget.
         */
        fun pressureForHeadroom(headroomFraction: Float): Int = when {
            !headroomFraction.isFinite() -> 0
            headroomFraction >= COMFORTABLE_HEADROOM_FRACTION -> -1
            headroomFraction >= HEALTHY_HEADROOM_FRACTION -> 0
            headroomFraction >= 0f -> 1
            headroomFraction >= -OVER_BUDGET_PRESSURE_FRACTION -> 2
            else -> 3
        }

        /** Maps the puck thermal band to a non-negative stress delta. */
        fun pressureForThermal(thermalBand: ThermalBand): Int = when (thermalBand) {
            ThermalBand.NOMINAL -> 0
            ThermalBand.WARM -> 1
            ThermalBand.HOT -> 2
            ThermalBand.CRITICAL -> 3
        }

        private fun roundedTileSpan(fraction: Float, axisTiles: Int): Int =
            floor(fraction * axisTiles + 0.5f).toInt().coerceIn(1, axisTiles)

        private fun tileStart(centerTiles: Float, spanTiles: Int, axisTiles: Int): Int =
            floor(centerTiles - spanTiles / 2f + 0.5f).toInt().coerceIn(0, axisTiles - spanTiles)

        /**
         * Decomposes `outer \ inner` into up to four non-overlapping strips.
         * [inner] must be fully contained in [outer]; callers intersect first.
         */
        private fun frameRects(outer: PixelRect, inner: PixelRect): List<PixelRect> {
            if (outer.isEmpty) return emptyList()
            if (inner.isEmpty) return listOf(outer)
            val rects = ArrayList<PixelRect>(4)
            // Top strip spans the full outer width.
            if (inner.top > outer.top) {
                rects += PixelRect(outer.left, outer.top, outer.right, inner.top)
            }
            // Bottom strip spans the full outer width.
            if (outer.bottom > inner.bottom) {
                rects += PixelRect(outer.left, inner.bottom, outer.right, outer.bottom)
            }
            // Left and right strips fill the middle band beside the inner rect.
            if (inner.left > outer.left) {
                rects += PixelRect(outer.left, inner.top, inner.left, inner.bottom)
            }
            if (outer.right > inner.right) {
                rects += PixelRect(inner.right, inner.top, outer.right, inner.bottom)
            }
            return rects
        }
    }
}

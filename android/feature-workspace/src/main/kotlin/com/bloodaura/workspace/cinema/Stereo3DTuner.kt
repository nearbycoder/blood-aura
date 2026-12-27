package com.bloodaura.workspace.cinema

import com.bloodaura.core.hardware.AuraHardwareProfile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/** Which physical eye of the viewer a stereo view is rendered for. */
enum class StereoEye {
    LEFT,
    RIGHT,
    ;

    fun opposite(): StereoEye = if (this == LEFT) RIGHT else LEFT
}

/**
 * How a stereoscopic frame is laid out in the source media before it is split
 * across the two 1920 × 1200 Sony Micro-OLED panels of the XREAL Aura.
 *
 * [FULL_SBS] / [FULL_OU] carry a full-resolution eye per half, while
 * [HALF_SBS] / [HALF_OU] pack both squeezed eyes into a single 1920 × 1200
 * panel raster. [MV_HEVC_DUAL] carries two independent multi-view HEVC layers
 * (one per eye, no spatial packing).
 */
enum class StereoPackingFormat(
    val label: String,
    val isStereo: Boolean,
    val horizontalPacking: Int,
    val verticalPacking: Int,
    val isHalfResolution: Boolean,
    val isMultiViewStream: Boolean,
) {
    MONO(
        label = "Mono 2D",
        isStereo = false,
        horizontalPacking = 1,
        verticalPacking = 1,
        isHalfResolution = false,
        isMultiViewStream = false,
    ),
    FULL_SBS(
        label = "Full Side-by-Side",
        isStereo = true,
        horizontalPacking = 2,
        verticalPacking = 1,
        isHalfResolution = false,
        isMultiViewStream = false,
    ),
    HALF_SBS(
        label = "Half Side-by-Side",
        isStereo = true,
        horizontalPacking = 2,
        verticalPacking = 1,
        isHalfResolution = true,
        isMultiViewStream = false,
    ),
    FULL_OU(
        label = "Full Over-Under",
        isStereo = true,
        horizontalPacking = 1,
        verticalPacking = 2,
        isHalfResolution = false,
        isMultiViewStream = false,
    ),
    HALF_OU(
        label = "Half Over-Under",
        isStereo = true,
        horizontalPacking = 1,
        verticalPacking = 2,
        isHalfResolution = true,
        isMultiViewStream = false,
    ),
    MV_HEVC_DUAL(
        label = "MV-HEVC Dual Stream",
        isStereo = true,
        horizontalPacking = 1,
        verticalPacking = 1,
        isHalfResolution = false,
        isMultiViewStream = true,
    ),
    ;

    val isSideBySide: Boolean get() = horizontalPacking == 2

    val isOverUnder: Boolean get() = verticalPacking == 2

    /** Native packed raster width for the default Aura per-eye panels. */
    val packedWidthPx: Int
        get() = AuraHardwareProfile.RESOLUTION_PER_EYE_W * horizontalPacking

    /** Native packed raster height for the default Aura per-eye panels. */
    val packedHeightPx: Int
        get() = AuraHardwareProfile.RESOLUTION_PER_EYE_H * verticalPacking

    /** Number of independent texture streams consumed per frame. */
    val streamCount: Int get() = if (isMultiViewStream) 2 else 1
}

/** Normalized UV sampling rectangle (`0..1`, origin at top-left). */
data class StereoUvRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerU: Float get() = (left + right) / 2f
    val centerV: Float get() = (top + bottom) / 2f
    val area: Float get() = width * height

    companion object {
        val Full: StereoUvRect = StereoUvRect(0f, 0f, 1f, 1f)
    }
}

/** Left/right eye UV crops for a single packed source frame. */
data class StereoUvPair(
    val left: StereoUvRect,
    val right: StereoUvRect,
)

/** Integer source-pixel crop derived from [StereoUvRect]. */
data class StereoPixelRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
}

/**
 * User-tunable stereoscopic calibration for XREAL Aura's dual 1920 × 1200
 * panels.
 *
 * @param ipdMm viewer interpupillary distance in millimeters (63 mm default).
 * @param convergenceMeters distance of the zero-parallax (screen) plane.
 * @param depthGain multiplier on rendered parallax (`0` flattens to 2D).
 * @param swapEyes reverses left/right views for inverted 3D sources.
 * @param subtitlePopoutMeters how far subtitles float in front of the screen.
 */
data class StereoCalibration(
    val ipdMm: Float = Stereo3DTuner.DEFAULT_IPD_MM,
    val convergenceMeters: Float = Stereo3DTuner.DEFAULT_CONVERGENCE_METERS,
    val depthGain: Float = Stereo3DTuner.DEFAULT_DEPTH_GAIN,
    val swapEyes: Boolean = false,
    val subtitlePopoutMeters: Float = Stereo3DTuner.DEFAULT_SUBTITLE_POPOUT_METERS,
) {
    val ipdMeters: Float get() = ipdMm / 1000f

    fun sanitized(): StereoCalibration = Stereo3DTuner.sanitizeCalibration(this)
}

/** Direction of comfortable stereoscopic disparity relative to the eyes. */
enum class StereoDisparityDirection {
    /** Positive disparity: crossed eyes, object floats nearer than the screen. */
    CROSSED,

    /** Negative disparity: eyes diverge, object sits behind the screen. */
    UNCROSSED,

    /** Zero disparity: object rests exactly on the screen plane. */
    ZERO,
}

/**
 * Result of validating one scene depth against the ±1.2° vergence-accommodation
 * comfort envelope.
 */
data class StereoComfortValidation(
    val targetDepthMeters: Float,
    val screenDistanceMeters: Float,
    val accommodationAngleDeg: Float,
    val vergenceAngleDeg: Float,
    val signedDisparityDeg: Float,
    val absoluteDisparityDeg: Float,
    val comfortLimitDeg: Float,
    val excessDeg: Float,
    val isComfortable: Boolean,
    val suggestedDepthGain: Float,
    val direction: StereoDisparityDirection,
)

/** Inclusive depth interval in meters; [farMeters] may be positive infinity. */
data class StereoDepthRange(
    val nearMeters: Float,
    val farMeters: Float,
) {
    val isEmpty: Boolean get() = nearMeters > farMeters

    val isUnboundedFar: Boolean get() = farMeters.isInfinite()

    val spanMeters: Float
        get() = when {
            isEmpty -> 0f
            farMeters.isInfinite() -> Float.POSITIVE_INFINITY
            else -> (farMeters - nearMeters).coerceAtLeast(0f)
        }

    fun contains(depthMeters: Float): Boolean =
        !depthMeters.isNaN() &&
            !isEmpty &&
            depthMeters >= nearMeters - TOLERANCE_METERS &&
            depthMeters <= farMeters + TOLERANCE_METERS

    companion object {
        private const val TOLERANCE_METERS: Float = 1e-4f

        val Empty: StereoDepthRange = StereoDepthRange(Float.POSITIVE_INFINITY, 0f)
    }
}

/** Outcome of auto-detecting a stereo packing format from media metadata. */
data class StereoFormatDetection(
    val format: StereoPackingFormat,
    val confidence: Float,
    val reason: String,
)

/**
 * Stereoscopic 3D cinema depth, IPD and convergence tuner tuned for XREAL
 * Aura's dual 1920 × 1200 Sony Micro-OLED displays (61.4° × 40.7° FOV).
 *
 * Core guarantees:
 * - UV/pixel crop rectangles always map the correct half of SBS / OU rasters
 *   (or the correct stream for MV-HEVC) to each eye, honoring [swapEyes].
 * - Angular disparity is computed from real vergence geometry
 *   (`2·atan(IPD / 2d)`) and validated against a ±1.2° vergence-accommodation
 *   conflict budget, preventing eye strain and double vision.
 * - Format detection combines filename tokens (`.HSBS.`, `.OU.`, ...) with
 *   resolution metadata (`3840x1200`, `1920x2400`, ...).
 */
object Stereo3DTuner {

    // ── Panel constants ─────────────────────────────────────────────────────
    const val PER_EYE_WIDTH_PX: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_W
    const val PER_EYE_HEIGHT_PX: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_H

    /** Horizontal angular pixel density of Aura's 1920 px / 61.4° panel. */
    val HORIZONTAL_PPD: Float
        get() = PER_EYE_WIDTH_PX.toFloat() / AuraHardwareProfile.FOV_HORIZONTAL_DEG

    // ── Calibration limits ──────────────────────────────────────────────────
    const val DEFAULT_IPD_MM: Float = 63f
    const val MIN_IPD_MM: Float = 52f
    const val MAX_IPD_MM: Float = 78f

    const val DEFAULT_SCREEN_DISTANCE_METERS: Float = 3.2f
    const val MIN_SCREEN_DISTANCE_METERS: Float = 0.5f
    const val MAX_SCREEN_DISTANCE_METERS: Float = 12f

    const val DEFAULT_CONVERGENCE_METERS: Float = 3.2f
    const val MIN_CONVERGENCE_METERS: Float = 0.3f
    const val MAX_CONVERGENCE_METERS: Float = 20f

    const val DEFAULT_DEPTH_GAIN: Float = 1f
    const val MIN_DEPTH_GAIN: Float = 0f
    const val MAX_DEPTH_GAIN: Float = 2f

    const val DEFAULT_SUBTITLE_POPOUT_METERS: Float = 0.35f
    const val MAX_SUBTITLE_POPOUT_METERS: Float = 2.5f

    const val MIN_TARGET_DISTANCE_METERS: Float = 0.25f
    const val MAX_TARGET_DISTANCE_METERS: Float = 500f

    /** Maximum safe vergence-accommodation conflict for comfortable fusion. */
    const val MAX_COMFORT_DISPARITY_DEG: Float = 1.2f

    private const val EPSILON: Float = 1e-4f
    private const val GAIN_SAFETY_MARGIN_DEG: Float = 0.001f
    private const val MIN_VALID_ANGLE_DEG: Float = 1e-5f
    private const val RESOLUTION_PATTERN: String = "(\\d{3,5})\\s*[xX×]\\s*(\\d{3,5})"

    // ── Calibration sanitization ────────────────────────────────────────────

    fun clampIpdMm(ipdMm: Float): Float =
        if (ipdMm.isNaN()) DEFAULT_IPD_MM else ipdMm.coerceIn(MIN_IPD_MM, MAX_IPD_MM)

    fun clampConvergenceMeters(convergenceMeters: Float): Float =
        if (convergenceMeters.isNaN()) {
            DEFAULT_CONVERGENCE_METERS
        } else {
            convergenceMeters.coerceIn(MIN_CONVERGENCE_METERS, MAX_CONVERGENCE_METERS)
        }

    fun clampDepthGain(depthGain: Float): Float =
        if (depthGain.isNaN()) DEFAULT_DEPTH_GAIN else depthGain.coerceIn(MIN_DEPTH_GAIN, MAX_DEPTH_GAIN)

    fun clampSubtitlePopoutMeters(popoutMeters: Float): Float =
        if (popoutMeters.isNaN()) {
            DEFAULT_SUBTITLE_POPOUT_METERS
        } else {
            popoutMeters.coerceIn(0f, MAX_SUBTITLE_POPOUT_METERS)
        }

    fun clampScreenDistanceMeters(screenDistanceMeters: Float): Float =
        if (screenDistanceMeters.isNaN()) {
            DEFAULT_SCREEN_DISTANCE_METERS
        } else {
            screenDistanceMeters.coerceIn(MIN_SCREEN_DISTANCE_METERS, MAX_SCREEN_DISTANCE_METERS)
        }

    fun clampTargetDepthMeters(targetDepthMeters: Float): Float =
        if (targetDepthMeters.isNaN()) {
            DEFAULT_SCREEN_DISTANCE_METERS
        } else {
            targetDepthMeters.coerceIn(MIN_TARGET_DISTANCE_METERS, MAX_TARGET_DISTANCE_METERS)
        }

    fun sanitizeCalibration(calibration: StereoCalibration): StereoCalibration = StereoCalibration(
        ipdMm = clampIpdMm(calibration.ipdMm),
        convergenceMeters = clampConvergenceMeters(calibration.convergenceMeters),
        depthGain = clampDepthGain(calibration.depthGain),
        swapEyes = calibration.swapEyes,
        subtitlePopoutMeters = clampSubtitlePopoutMeters(calibration.subtitlePopoutMeters),
    )

    // ── UV / pixel crop calculator ──────────────────────────────────────────

    /**
     * Normalized UV crop of the source frame for [eye] under [format].
     *
     * - SBS: left half is the left eye, right half the right eye.
     * - OU: top half is the left eye, bottom half the right eye.
     * - MONO / MV-HEVC: full frame per eye (MV-HEVC uses separate streams).
     * - [swapEyes] exchanges which eye receives which half/stream.
     */
    fun uvCrop(
        format: StereoPackingFormat,
        eye: StereoEye,
        swapEyes: Boolean = false,
    ): StereoUvRect {
        val resolvedEye = if (swapEyes) eye.opposite() else eye
        return when (format) {
            StereoPackingFormat.MONO,
            StereoPackingFormat.MV_HEVC_DUAL,
            -> StereoUvRect.Full

            StereoPackingFormat.FULL_SBS,
            StereoPackingFormat.HALF_SBS,
            -> if (resolvedEye == StereoEye.LEFT) {
                StereoUvRect(left = 0f, top = 0f, right = 0.5f, bottom = 1f)
            } else {
                StereoUvRect(left = 0.5f, top = 0f, right = 1f, bottom = 1f)
            }

            StereoPackingFormat.FULL_OU,
            StereoPackingFormat.HALF_OU,
            -> if (resolvedEye == StereoEye.LEFT) {
                StereoUvRect(left = 0f, top = 0f, right = 1f, bottom = 0.5f)
            } else {
                StereoUvRect(left = 0f, top = 0.5f, right = 1f, bottom = 1f)
            }
        }
    }

    /** Left/right UV crop pair using [calibration]'s eye-swap flag. */
    fun uvCropPair(
        format: StereoPackingFormat,
        calibration: StereoCalibration = StereoCalibration(),
    ): StereoUvPair {
        val sanitized = sanitizeCalibration(calibration)
        return StereoUvPair(
            left = uvCrop(format, StereoEye.LEFT, sanitized.swapEyes),
            right = uvCrop(format, StereoEye.RIGHT, sanitized.swapEyes),
        )
    }

    /**
     * Multi-view stream index sampled for [eye] in [MV_HEVC_DUAL] (0 = base
     * left stream, 1 = right-eye enhancement stream). Always `0` for packed
     * and mono formats.
     */
    fun streamIndexFor(
        format: StereoPackingFormat,
        eye: StereoEye,
        swapEyes: Boolean = false,
    ): Int {
        if (!format.isMultiViewStream) return 0
        val resolvedEye = if (swapEyes) eye.opposite() else eye
        return if (resolvedEye == StereoEye.LEFT) 0 else 1
    }

    /**
     * Integer pixel crop of a [sourceWidth] × [sourceHeight] source frame.
     * For HALF_SBS at 1920 × 1200 each eye crop is 960 × 1200; for FULL_SBS at
     * 3840 × 1200 each eye crop is the native 1920 × 1200 panel.
     */
    fun pixelCrop(
        format: StereoPackingFormat,
        eye: StereoEye,
        sourceWidth: Int,
        sourceHeight: Int,
        swapEyes: Boolean = false,
    ): StereoPixelRect {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return StereoPixelRect(left = 0, top = 0, width = 0, height = 0)
        }
        val rect = uvCrop(format, eye, swapEyes)
        val left = (rect.left * sourceWidth).roundToInt().coerceIn(0, sourceWidth)
        val top = (rect.top * sourceHeight).roundToInt().coerceIn(0, sourceHeight)
        val right = (rect.right * sourceWidth).roundToInt().coerceIn(left, sourceWidth)
        val bottom = (rect.bottom * sourceHeight).roundToInt().coerceIn(top, sourceHeight)
        return StereoPixelRect(
            left = left,
            top = top,
            width = right - left,
            height = bottom - top,
        )
    }

    // ── Angular optics helpers ──────────────────────────────────────────────

    fun degreesToPixels(degrees: Float): Float = if (degrees.isNaN()) 0f else degrees * HORIZONTAL_PPD

    fun pixelsToDegrees(parallaxPixels: Float): Float =
        if (parallaxPixels.isNaN()) 0f else parallaxPixels / HORIZONTAL_PPD

    /** Pixel parallax budget corresponding to ±1.2° on Aura's panel. */
    fun maxComfortParallaxPixels(): Float = degreesToPixels(MAX_COMFORT_DISPARITY_DEG)

    /**
     * Binocular vergence angle in degrees required to fixate a point at
     * [distanceMeters] with the given [ipdMm]:
     * `θ(d) = 2 · atan(IPD / (2d))`.
     */
    fun vergenceAngleDeg(
        distanceMeters: Float,
        ipdMm: Float = DEFAULT_IPD_MM,
    ): Float {
        val ipd = clampIpdMm(ipdMm) / 1000f
        val depth = clampTargetDepthMeters(distanceMeters)
        return Math.toDegrees(2.0 * atan((ipd / 2f / depth).toDouble())).toFloat()
    }

    /** Inverse of [vergenceAngleDeg]; non-positive angles map to infinity. */
    fun depthForVergenceAngleDeg(
        angleDeg: Float,
        ipdMm: Float = DEFAULT_IPD_MM,
    ): Float {
        if (angleDeg.isNaN() || angleDeg <= MIN_VALID_ANGLE_DEG) return Float.POSITIVE_INFINITY
        val ipd = clampIpdMm(ipdMm) / 1000f
        val halfRad = Math.toRadians(angleDeg / 2.0)
        val distance = (ipd / (2.0 * tan(halfRad))).toFloat()
        return if (!distance.isFinite() || distance <= 0f) Float.POSITIVE_INFINITY else distance
    }

    /**
     * Signed angular disparity (degrees) produced for a scene point at
     * [targetDepthMeters] with [calibration].
     *
     * Positive values are crossed disparity (the point verges nearer than the
     * screen plane); negative values are uncrossed (behind the screen). The
     * calibration's convergence plane anchors zero parallax, [depthGain]
     * scales parallax around it and `swapEyes` inverts the sign.
     * [screenDistanceMeters] is accepted for call-site symmetry with
     * [validateComfort]; angular disparity itself is a retinal angle and does
     * not depend on the virtual screen distance.
     */
    fun angularDisparityDeg(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): Float {
        val sanitized = sanitizeCalibration(calibration)
        val target = clampTargetDepthMeters(targetDepthMeters)
        return renderDisparityDeg(sanitized, target)
    }

    private fun renderDisparityDeg(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
    ): Float {
        val thetaTarget = vergenceAngleDeg(targetDepthMeters, calibration.ipdMm)
        val thetaConvergence = vergenceAngleDeg(calibration.convergenceMeters, calibration.ipdMm)
        val signedGain = if (calibration.swapEyes) -calibration.depthGain else calibration.depthGain
        return signedGain * (thetaTarget - thetaConvergence)
    }

    private fun unitSignedDisparityDeg(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
    ): Float {
        val thetaTarget = vergenceAngleDeg(targetDepthMeters, calibration.ipdMm)
        val thetaConvergence = vergenceAngleDeg(calibration.convergenceMeters, calibration.ipdMm)
        val sign = if (calibration.swapEyes) -1f else 1f
        return sign * (thetaTarget - thetaConvergence)
    }

    // ── Comfort-zone validation ─────────────────────────────────────────────

    /**
     * Validates [targetDepthMeters] against the ±1.2° vergence-accommodation
     * comfort budget and reports angular details plus a safe depth gain.
     */
    fun validateComfort(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): StereoComfortValidation {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        val target = clampTargetDepthMeters(targetDepthMeters)

        val thetaTarget = vergenceAngleDeg(target, sanitized.ipdMm)
        val thetaConvergence = vergenceAngleDeg(sanitized.convergenceMeters, sanitized.ipdMm)
        val thetaScreen = vergenceAngleDeg(screen, sanitized.ipdMm)
        val signedGain = if (sanitized.swapEyes) -sanitized.depthGain else sanitized.depthGain
        val disparity = signedGain * (thetaTarget - thetaConvergence)
        val apparentVergence = thetaScreen + disparity
        val absolute = abs(disparity)
        val excess = (absolute - MAX_COMFORT_DISPARITY_DEG).coerceAtLeast(0f)
        val direction = when {
            disparity > EPSILON -> StereoDisparityDirection.CROSSED
            disparity < -EPSILON -> StereoDisparityDirection.UNCROSSED
            else -> StereoDisparityDirection.ZERO
        }
        val suggestedGain = if (absolute <= MAX_COMFORT_DISPARITY_DEG + EPSILON) {
            sanitized.depthGain
        } else {
            min(sanitized.depthGain, maxGainForComfort(sanitized, target))
        }
        return StereoComfortValidation(
            targetDepthMeters = target,
            screenDistanceMeters = screen,
            accommodationAngleDeg = thetaScreen,
            vergenceAngleDeg = apparentVergence,
            signedDisparityDeg = disparity,
            absoluteDisparityDeg = absolute,
            comfortLimitDeg = MAX_COMFORT_DISPARITY_DEG,
            excessDeg = excess,
            isComfortable = absolute <= MAX_COMFORT_DISPARITY_DEG + EPSILON,
            suggestedDepthGain = suggestedGain,
            direction = direction,
        )
    }

    /** Convenience boolean wrapper around [validateComfort]. */
    fun isWithinComfortZone(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): Boolean = validateComfort(calibration, targetDepthMeters, screenDistanceMeters).isComfortable

    /**
     * Apparent depth range (meters) on the virtual screen that stays within
     * ±1.2° vergence-accommodation conflict for the given IPD. The range is
     * independent of depth gain; gain remaps source content into this window.
     */
    fun comfortZone(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): StereoDepthRange {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        return comfortZoneForLimit(sanitized.ipdMm, screen, MAX_COMFORT_DISPARITY_DEG)
    }

    private fun comfortZoneForLimit(
        ipdMm: Float,
        screenDistanceMeters: Float,
        limitDeg: Float,
    ): StereoDepthRange {
        val thetaScreen = vergenceAngleDeg(screenDistanceMeters, ipdMm)
        val thetaNear = thetaScreen + limitDeg
        val thetaFar = thetaScreen - limitDeg
        val near = depthForVergenceAngleDeg(thetaNear, ipdMm).coerceAtLeast(MIN_TARGET_DISTANCE_METERS)
        val far = if (thetaFar <= MIN_VALID_ANGLE_DEG) {
            Float.POSITIVE_INFINITY
        } else {
            depthForVergenceAngleDeg(thetaFar, ipdMm)
        }
        return if (far < near) StereoDepthRange.Empty else StereoDepthRange(nearMeters = near, farMeters = far)
    }

    /**
     * Source-content depth range (meters) that, after applying calibration
     * convergence, depth gain and eye swap, stays within the ±1.2° comfort
     * budget. Zero parallax sits at [StereoCalibration.convergenceMeters], so
     * the range is centered on the convergence depth and widens as depth gain
     * drops. Returns [StereoDepthRange.Empty] only when no depth in
     * `[MIN_TARGET_DISTANCE_METERS, ∞)` is fusable.
     */
    fun sourceComfortRange(calibration: StereoCalibration): StereoDepthRange {
        val sanitized = sanitizeCalibration(calibration)
        val ipd = sanitized.ipdMm
        val thetaConvergence = vergenceAngleDeg(sanitized.convergenceMeters, ipd)
        val limit = MAX_COMFORT_DISPARITY_DEG
        val signedGain = if (sanitized.swapEyes) -sanitized.depthGain else sanitized.depthGain

        if (abs(signedGain) < 1e-6f) {
            return StereoDepthRange(MIN_TARGET_DISTANCE_METERS, Float.POSITIVE_INFINITY)
        }

        val thetaDepthLow = thetaConvergence - limit / abs(signedGain)
        val thetaDepthHigh = thetaConvergence + limit / abs(signedGain)
        val thetaMinTarget = vergenceAngleDeg(MIN_TARGET_DISTANCE_METERS, ipd)
        if (thetaDepthLow > thetaMinTarget) return StereoDepthRange.Empty

        val nearAngle = min(thetaDepthHigh, thetaMinTarget)
        val near = depthForVergenceAngleDeg(nearAngle, ipd).coerceAtLeast(MIN_TARGET_DISTANCE_METERS)
        val far = if (thetaDepthLow <= MIN_VALID_ANGLE_DEG) {
            Float.POSITIVE_INFINITY
        } else {
            depthForVergenceAngleDeg(thetaDepthLow, ipd)
        }
        return if (far < near) StereoDepthRange.Empty else StereoDepthRange(nearMeters = near, farMeters = far)
    }

    private fun maxGainForComfort(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
    ): Float {
        val unit = abs(unitSignedDisparityDeg(calibration, targetDepthMeters))
        if (unit <= EPSILON) return MAX_DEPTH_GAIN
        val limit = MAX_COMFORT_DISPARITY_DEG - GAIN_SAFETY_MARGIN_DEG
        val maxGain = limit / unit
        if (maxGain.isNaN()) return 0f
        return maxGain.coerceIn(MIN_DEPTH_GAIN, MAX_DEPTH_GAIN)
    }

    /**
     * Lowers [calibration]'s depth gain until [targetDepthMeters] sits within
     * the ±1.2° comfort zone.
     */
    fun clampDepthGainToComfort(
        calibration: StereoCalibration,
        targetDepthMeters: Float,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): StereoCalibration {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        val target = clampTargetDepthMeters(targetDepthMeters)
        val validation = validateComfort(sanitized, target, screen)
        if (validation.isComfortable) return sanitized
        val safeGain = min(sanitized.depthGain, maxGainForComfort(sanitized, target))
        return sanitized.copy(depthGain = safeGain.coerceIn(MIN_DEPTH_GAIN, MAX_DEPTH_GAIN))
    }

    /**
     * Produces a fully comfortable calibration:
     * 1. clamps depth gain for [targetDepthMeters] when provided,
     * 2. clamps subtitle pop-out so floating subtitles remain fusable,
     * 3. if the pop-out cap cannot reach a comfortable subtitle depth, lowers
     *    depth gain enough to bring the caption inside the comfort envelope.
     */
    fun enforceComfort(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
        targetDepthMeters: Float? = null,
    ): StereoCalibration {
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        var result = sanitizeCalibration(calibration)
        if (targetDepthMeters != null) {
            result = clampDepthGainToComfort(result, targetDepthMeters, screen)
        }
        val safePopout = safeSubtitlePopoutMeters(result, screen)
        if (safePopout != result.subtitlePopoutMeters) {
            result = result.copy(subtitlePopoutMeters = safePopout)
        }
        if (!validateSubtitleComfort(result, screen).isComfortable) {
            val subtitleDepth = subtitleDepthMeters(result, screen)
            result = clampDepthGainToComfort(result, subtitleDepth, screen)
        }
        return result
    }

    // ── Subtitle depth ──────────────────────────────────────────────────────

    fun subtitleDepthMeters(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): Float {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        return (screen - sanitized.subtitlePopoutMeters).coerceAtLeast(MIN_TARGET_DISTANCE_METERS)
    }

    fun validateSubtitleComfort(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): StereoComfortValidation = validateComfort(
        calibration = calibration,
        targetDepthMeters = subtitleDepthMeters(calibration, screenDistanceMeters),
        screenDistanceMeters = screenDistanceMeters,
    )

    /**
     * Largest subtitle pop-out that keeps the floating caption at or inside
     * the ±1.2° comfort boundary for the given calibration.
     */
    fun maxComfortableSubtitlePopoutMeters(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): Float {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        val cap = min(MAX_SUBTITLE_POPOUT_METERS, (screen - MIN_TARGET_DISTANCE_METERS).coerceAtLeast(0f))
        val range = sourceComfortRange(sanitized)
        if (range.isEmpty) return 0f
        if (range.nearMeters > screen) return 0f
        return (screen - range.nearMeters).coerceIn(0f, cap)
    }

    /** Requested subtitle pop-out moved to the nearest comfortable depth. */
    fun safeSubtitlePopoutMeters(
        calibration: StereoCalibration,
        screenDistanceMeters: Float = DEFAULT_SCREEN_DISTANCE_METERS,
    ): Float {
        val sanitized = sanitizeCalibration(calibration)
        val screen = clampScreenDistanceMeters(screenDistanceMeters)
        val cap = min(MAX_SUBTITLE_POPOUT_METERS, (screen - MIN_TARGET_DISTANCE_METERS).coerceAtLeast(0f))
        val requested = sanitized.subtitlePopoutMeters.coerceAtMost(cap)
        val range = sourceComfortRange(sanitized)
        if (range.isEmpty) return 0f
        val desiredTarget = (screen - requested).coerceAtLeast(MIN_TARGET_DISTANCE_METERS)
        val target = when {
            desiredTarget < range.nearMeters -> {
                if (range.nearMeters <= screen) range.nearMeters else screen
            }
            desiredTarget > range.farMeters -> {
                if (range.farMeters < screen) max(range.farMeters, MIN_TARGET_DISTANCE_METERS) else desiredTarget
            }
            else -> desiredTarget
        }
        return (screen - target).coerceIn(0f, MAX_SUBTITLE_POPOUT_METERS)
    }

    // ── Auto format detection ───────────────────────────────────────────────

    /**
     * Parses the first `WIDTHxHEIGHT` resolution token from filename or
     * metadata text (e.g. `3840x1200`, `1920×1080`).
     */
    fun parseResolutionMetadata(text: String?): Pair<Int, Int>? {
        if (text.isNullOrBlank()) return null
        val match = Regex(RESOLUTION_PATTERN).find(text) ?: return null
        val width = match.groupValues[1].toIntOrNull() ?: return null
        val height = match.groupValues[2].toIntOrNull() ?: return null
        if (width <= 0 || height <= 0) return null
        return width to height
    }

    /**
     * Detects stereo packing from filename markers and/or resolution metadata.
     *
     * Explicit filename tags win over resolution heuristics; generic `.SBS.`
     * and `.OU.` tags are disambiguated between full and half layouts using
     * the resolution, and `3840x1200` alone resolves to [FULL_SBS] while
     * `1920x2400` resolves to [FULL_OU].
     */
    fun detectFormat(
        fileName: String? = null,
        width: Int? = null,
        height: Int? = null,
        multiViewHevc: Boolean = false,
    ): StereoFormatDetection {
        val tokens = tokenize(fileName)
        val tokenSet = tokens.toSet()
        val resolution = when {
            width != null && height != null && width > 0 && height > 0 -> width to height
            else -> parseResolutionMetadata(fileName)
        }

        if (multiViewHevc || hasMultiViewToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.MV_HEVC_DUAL,
                confidence = 1f,
                reason = "multi-view HEVC metadata",
            )
        }

        if (hasHalfSbsToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.HALF_SBS,
                confidence = 0.97f,
                reason = "filename half-SBS marker",
            )
        }
        if (hasFullSbsToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.FULL_SBS,
                confidence = 0.97f,
                reason = "filename full-SBS marker",
            )
        }
        if (hasHalfOuToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.HALF_OU,
                confidence = 0.97f,
                reason = "filename half-OU marker",
            )
        }
        if (hasFullOuToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.FULL_OU,
                confidence = 0.97f,
                reason = "filename full-OU marker",
            )
        }
        if (hasMonoToken(tokens, tokenSet)) {
            return StereoFormatDetection(
                format = StereoPackingFormat.MONO,
                confidence = 0.95f,
                reason = "filename mono/2D marker",
            )
        }

        if (hasGenericSbsToken(tokens, tokenSet)) {
            return when {
                isFullSbsResolution(resolution) -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_SBS,
                    confidence = 0.9f,
                    reason = "SBS marker with full-width ${resolutionLabel(resolution)}",
                )
                resolution != null -> StereoFormatDetection(
                    format = StereoPackingFormat.HALF_SBS,
                    confidence = 0.85f,
                    reason = "SBS marker with single-width ${resolutionLabel(resolution)}",
                )
                else -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_SBS,
                    confidence = 0.6f,
                    reason = "SBS marker without resolution (assume full SBS)",
                )
            }
        }
        if (hasGenericOuToken(tokens, tokenSet)) {
            return when {
                isFullOuResolution(resolution) -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_OU,
                    confidence = 0.9f,
                    reason = "OU marker with double-height ${resolutionLabel(resolution)}",
                )
                resolution != null -> StereoFormatDetection(
                    format = StereoPackingFormat.HALF_OU,
                    confidence = 0.85f,
                    reason = "OU marker with single-height ${resolutionLabel(resolution)}",
                )
                else -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_OU,
                    confidence = 0.6f,
                    reason = "OU marker without resolution (assume full OU)",
                )
            }
        }

        if (resolution != null) {
            return when {
                isFullSbsResolution(resolution) -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_SBS,
                    confidence = 0.8f,
                    reason = "double-width ${resolutionLabel(resolution)} matches full SBS",
                )
                isFullOuResolution(resolution) -> StereoFormatDetection(
                    format = StereoPackingFormat.FULL_OU,
                    confidence = 0.8f,
                    reason = "double-height ${resolutionLabel(resolution)} matches full OU",
                )
                else -> StereoFormatDetection(
                    format = StereoPackingFormat.MONO,
                    confidence = 0.7f,
                    reason = "single-view ${resolutionLabel(resolution)}",
                )
            }
        }

        return StereoFormatDetection(
            format = StereoPackingFormat.MONO,
            confidence = 0.4f,
            reason = "no stereo metadata; default mono",
        )
    }

    /**
     * Metadata-string convenience wrapper that accepts a filename, a raw
     * resolution (`3840x1200`) or both combined.
     */
    fun detectFormatFromText(text: String?): StereoFormatDetection {
        if (text.isNullOrBlank()) {
            return StereoFormatDetection(
                format = StereoPackingFormat.MONO,
                confidence = 0.4f,
                reason = "no stereo metadata; default mono",
            )
        }
        val resolution = parseResolutionMetadata(text)
        return detectFormat(
            fileName = text,
            width = resolution?.first,
            height = resolution?.second,
        )
    }

    private fun tokenize(fileName: String?): List<String> {
        if (fileName.isNullOrBlank()) return emptyList()
        return fileName
            .uppercase(Locale.ROOT)
            .split(Regex("[^A-Z0-9]+"))
            .filter { it.isNotEmpty() }
    }

    private fun hasMultiViewToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "MVHEVC" in tokenSet ||
            "MULTIVIEW" in tokenSet ||
            "MVC" in tokenSet ||
            hasPair(tokens, "MV", "HEVC")

    private fun hasHalfSbsToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "HSBS" in tokenSet ||
            "HALFSBS" in tokenSet ||
            hasPair(tokens, "HALF", "SBS") ||
            hasPair(tokens, "HALF", "SIDEBYSIDE") ||
            hasPair(tokens, "H", "SBS")

    private fun hasFullSbsToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "FSBS" in tokenSet ||
            "FULLSBS" in tokenSet ||
            hasPair(tokens, "FULL", "SBS") ||
            hasPair(tokens, "FULL", "SIDEBYSIDE") ||
            hasPair(tokens, "F", "SBS")

    private fun hasHalfOuToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "HOU" in tokenSet ||
            "HALFOU" in tokenSet ||
            hasPair(tokens, "HALF", "OU") ||
            hasPair(tokens, "H", "OU")

    private fun hasFullOuToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "FOU" in tokenSet ||
            "FULLOU" in tokenSet ||
            hasPair(tokens, "FULL", "OU") ||
            hasPair(tokens, "F", "OU")

    private fun hasMonoToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "MONO" in tokenSet ||
            "MONOSCOPIC" in tokenSet ||
            "2D" in tokenSet

    private fun hasGenericSbsToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "SBS" in tokenSet ||
            "SIDEBYSIDE" in tokenSet ||
            hasPair(tokens, "SIDE", "BY", "SIDE")

    private fun hasGenericOuToken(tokens: List<String>, tokenSet: Set<String>): Boolean =
        "OU" in tokenSet ||
            "OVERUNDER" in tokenSet ||
            "TOPBOTTOM" in tokenSet ||
            hasPair(tokens, "OVER", "UNDER") ||
            hasPair(tokens, "TOP", "BOTTOM")

    private fun hasPair(tokens: List<String>, vararg words: String): Boolean {
        if (tokens.size < words.size) return false
        val first = words[0]
        val last = words[words.size - 1]
        for (index in 0..(tokens.size - words.size)) {
            if (tokens[index] != first) continue
            if (tokens[index + words.size - 1] != last) continue
            if (words.size <= 2) return true
            if (words[1] == tokens[index + 1]) return true
        }
        return false
    }

    private fun isFullSbsResolution(resolution: Pair<Int, Int>?): Boolean {
        if (resolution == null) return false
        val width = resolution.first
        val height = resolution.second
        if (width <= 0 || height <= 0) return false
        return width.toFloat() / height.toFloat() >= 2.4f
    }

    private fun isFullOuResolution(resolution: Pair<Int, Int>?): Boolean {
        if (resolution == null) return false
        val width = resolution.first
        val height = resolution.second
        if (width <= 0 || height <= 0) return false
        return width < height
    }

    private fun resolutionLabel(resolution: Pair<Int, Int>?): String =
        if (resolution == null) "unknown" else "${resolution.first}x${resolution.second}"
}

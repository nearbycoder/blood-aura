package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.SpatialPose

/**
 * Real XREAL Aura hardware constants. Every layout, dimmer preset, audio
 * profile and LOD budget in Blood Aura derives from these numbers.
 *
 * Source: docs/SPECS_XREAL_AURA.md
 */
object AuraHardwareProfile {
    // ── Optics & panels ─────────────────────────────────────────────────────
    /** 70° diagonal FOV through the custom X Prism optical see-through. */
    const val FOV_DIAGONAL_DEG: Float = 70f

    /**
     * Horizontal / vertical FOV implied by a 70° diagonal on the 16:10
     * (1920 × 1200) micro-OLED panels: h ≈ 61.4°, v ≈ 40.7°.
     */
    const val FOV_HORIZONTAL_DEG: Float = 61.4f
    const val FOV_VERTICAL_DEG: Float = 40.7f

    /** Central ergonomic comfort cone: 54° × 34°. */
    const val COMFORT_CONE_H_DEG: Float = 54f
    const val COMFORT_CONE_V_DEG: Float = 34f

    const val RESOLUTION_PER_EYE_W: Int = 1920
    const val RESOLUTION_PER_EYE_H: Int = 1200
    const val PIXELS_PER_EYE: Int = RESOLUTION_PER_EYE_W * RESOLUTION_PER_EYE_H
    const val PIXELS_TOTAL: Int = PIXELS_PER_EYE * 2 // 4.61M px

    /** Angular pixel density: ~32 pixels per degree at the panel center. */
    const val PPD: Float = 32f

    /** Peak luminance of the dual Sony Micro-OLED panels. */
    const val PEAK_NITS: Int = 1050

    /** Up to 120 Hz (72 / 90 / 120 Hz modes). */
    const val MAX_REFRESH_HZ: Int = 120
    val REFRESH_RATES: List<Int> = listOf(72, 90, 120)

    /** Additive light blend: #000000 renders transparent. */
    const val ADDITIVE_OPTICS: Boolean = true

    // ── Electrochromic dimming ─────────────────────────────────────────────
    val DIMMING_LEVELS: IntRange = 0..5
    const val DIMMING_MAX_LEVEL: Int = 5

    // ── Compute puck ────────────────────────────────────────────────────────
    /** Snapdragon Reality Elite NPU throughput. */
    const val SNAPDRAGON_TOPS: Int = 48
    const val MAX_CONCURRENT_APPS: Int = 12
    const val DEFAULT_RESIDENT_WINDOW_BUDGET: Int = 5
    const val X1S_MOTION_TO_PHOTON_MS: Float = 3f

    // ── Hand tracking ───────────────────────────────────────────────────────
    /** OpenXR-compliant bare-hand joint count. */
    const val HAND_JOINT_COUNT: Int = 26

    // ── Defaults used by the workspace ─────────────────────────────────────
    const val DEFAULT_ASPECT_RATIO: Float = 16f / 10f
    const val DEFAULT_WINDOW_WIDTH_METERS: Float = 0.68f
    const val DEFAULT_RADIUS_METERS: Float = 2.1f
    const val MIN_RADIUS_METERS: Float = 1.0f
    const val MAX_RADIUS_METERS: Float = 4.5f
    const val MIN_WINDOW_WIDTH_METERS: Float = 0.35f
    const val MAX_WINDOW_WIDTH_METERS: Float = 4.0f
    const val MIN_ASPECT_RATIO: Float = 0.5f
    const val MAX_ASPECT_RATIO: Float = 3.2f
    const val MIN_CURVE_DEG: Float = 0f
    const val MAX_CURVE_DEG: Float = 60f

    /** Estimated render cost (in "window units") of each window kind. */
    fun renderCostFactor(kind: com.bloodaura.core.protocol.WindowKind): Float = when (kind) {
        com.bloodaura.core.protocol.WindowKind.ANDROID_APP -> 1.0f
        com.bloodaura.core.protocol.WindowKind.WEB_PANEL -> 0.8f
        com.bloodaura.core.protocol.WindowKind.DP_IN_STREAM -> 1.2f
        com.bloodaura.core.protocol.WindowKind.BLOOD_XR_WORLD -> 1.6f
        com.bloodaura.core.protocol.WindowKind.MEDIA_PLAYER -> 1.0f
    }

    // ── Geometry helpers ────────────────────────────────────────────────────

    /** Angular width in degrees subtended by a panel of [widthMeters] at [distanceMeters]. */
    fun angularWidthDeg(widthMeters: Float, distanceMeters: Float): Float {
        val d = distanceMeters.coerceAtLeast(0.1f)
        return Math.toDegrees(2.0 * kotlin.math.atan((widthMeters / (2f * d)).toDouble())).toFloat()
    }

    /** Angular height in degrees subtended by a panel of [heightMeters] at [distanceMeters]. */
    fun angularHeightDeg(heightMeters: Float, distanceMeters: Float): Float {
        val d = distanceMeters.coerceAtLeast(0.1f)
        return Math.toDegrees(2.0 * kotlin.math.atan((heightMeters / (2f * d)).toDouble())).toFloat()
    }

    /** Full angular extents (width, height) of a panel pose in degrees. */
    fun angularSizeDeg(pose: SpatialPose): Pair<Float, Float> {
        val distance = pose.distanceMeters.coerceAtLeast(0.1f)
        return angularWidthDeg(pose.effectiveWidthMeters, distance) to
            angularHeightDeg(pose.effectiveHeightMeters, distance)
    }

    /** Physical meters per degree of visual angle at [distanceMeters]. */
    fun metersPerDegreeAt(distanceMeters: Float): Float =
        (2.0 * distanceMeters * kotlin.math.tan(Math.toRadians(1.0))).toFloat()

    /** Panel width in physical meters that fills [degrees] at [distanceMeters]. */
    fun widthForDegrees(degrees: Float, distanceMeters: Float): Float =
        (2.0 * distanceMeters * kotlin.math.tan(Math.toRadians(degrees / 2.0))).toFloat()

    /** Width of the 70° FOV at [distanceMeters]. */
    fun fovWidthMetersAt(distanceMeters: Float): Float = widthForDegrees(FOV_HORIZONTAL_DEG, distanceMeters)

    /** Height of the 70° FOV at [distanceMeters]. */
    fun fovHeightMetersAt(distanceMeters: Float): Float = widthForDegrees(FOV_VERTICAL_DEG, distanceMeters)

    /** Width of the 54° comfort cone at [distanceMeters]. */
    fun comfortWidthMetersAt(distanceMeters: Float): Float = widthForDegrees(COMFORT_CONE_H_DEG, distanceMeters)

    /** Height of the 34° comfort cone at [distanceMeters]. */
    fun comfortHeightMetersAt(distanceMeters: Float): Float = widthForDegrees(COMFORT_CONE_V_DEG, distanceMeters)

    /** Pixels subtended by [degrees] of visual angle at 32 PPD. */
    fun pixelsForDegrees(degrees: Float): Int = (degrees * PPD).toInt()

    /** Pixel width of a panel at [distanceMeters] on Aura's 1920 px per-eye display. */
    fun pixelWidthAt(widthMeters: Float, distanceMeters: Float): Int {
        val angular = angularWidthDeg(widthMeters, distanceMeters)
        val linear = (angular / FOV_HORIZONTAL_DEG) * RESOLUTION_PER_EYE_W
        return linear.toInt().coerceAtLeast(0)
    }

    /** True when the panel center is inside the 54° × 34° comfort cone. */
    fun isInComfortCone(azimuthDeg: Float, elevationDeg: Float): Boolean =
        kotlin.math.abs(azimuthDeg) <= COMFORT_CONE_H_DEG / 2f &&
            kotlin.math.abs(elevationDeg) <= COMFORT_CONE_V_DEG / 2f

    /** True when the panel center is inside the 70° diagonal FOV. */
    fun isInFov(azimuthDeg: Float, elevationDeg: Float): Boolean =
        kotlin.math.abs(azimuthDeg) <= FOV_HORIZONTAL_DEG / 2f &&
            kotlin.math.abs(elevationDeg) <= FOV_VERTICAL_DEG / 2f

    /** True when the whole panel rectangle fits inside the 70° diagonal FOV. */
    fun isPanelFullyInFov(pose: SpatialPose): Boolean {
        if (!pose.isInFront) return false
        val (wDeg, hDeg) = angularSizeDeg(pose)
        return kotlin.math.abs(pose.azimuthDeg) + wDeg / 2f <= FOV_HORIZONTAL_DEG / 2f &&
            kotlin.math.abs(pose.elevationDeg) + hDeg / 2f <= FOV_VERTICAL_DEG / 2f
    }

    /** True when the panel is completely outside the 70° diagonal FOV. */
    fun isPanelOutsideFov(pose: SpatialPose, marginDeg: Float = 2f): Boolean {
        if (!pose.isInFront) return true
        val (wDeg, hDeg) = angularSizeDeg(pose)
        val yawOut = kotlin.math.abs(pose.azimuthDeg) - wDeg / 2f > FOV_HORIZONTAL_DEG / 2f + marginDeg
        val elevOut = kotlin.math.abs(pose.elevationDeg) - hDeg / 2f > FOV_VERTICAL_DEG / 2f + marginDeg
        return yawOut || elevOut
    }

    /** Frame interval in milliseconds for a refresh rate. */
    fun frameIntervalMs(refreshHz: Int): Float = 1000f / refreshHz.coerceAtLeast(1)

    /** True for one of the panel-supported refresh rates (72, 90, 120 Hz). */
    fun isSupportedRefreshRate(hz: Int): Boolean = hz in REFRESH_RATES
}

package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Input description of one window for the layout solver. */
data class LayoutWindowSpec(
    val widthMeters: Float = AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS,
    val aspectRatio: Float = AuraHardwareProfile.DEFAULT_ASPECT_RATIO,
    val curveDeg: Float? = null,
    val pinned: Boolean = false,
    val kind: WindowKind = WindowKind.ANDROID_APP,
)

/** One solved window position with FOV diagnostics. */
data class WindowPlacement(
    val index: Int,
    val pose: SpatialPose,
    val slotLabel: String,
    /** Signed horizontal angle of the panel center from forward (deg, + = right). */
    val yawOffsetDeg: Float,
    /** Signed vertical angle of the panel center from forward (deg, + = up). */
    val elevationDeg: Float,
    val angularWidthDeg: Float,
    val angularHeightDeg: Float,
    /** Panel center is inside the 54° × 34° comfort cone. */
    val inComfortCone: Boolean,
    /** Panel center is inside the 70° diagonal FOV. */
    val inFov: Boolean,
    /** The entire panel rectangle fits inside the 70° diagonal FOV. */
    val fullyInFov: Boolean,
)

data class LayoutSolution(
    val layout: WorkspaceLayout,
    /** Radius actually used after FOV / comfort-cone fitting. */
    val radiusMeters: Float,
    val curvatureDeg: Float,
    val placements: List<WindowPlacement>,
) {
    val poses: List<SpatialPose> get() = placements.map { it.pose }

    val comfortCount: Int get() = placements.count { it.inComfortCone }

    val fullyInFovCount: Int get() = placements.count { it.fullyInFov }

    val maxAbsYawDeg: Float get() = placements.maxOfOrNull { abs(it.yawOffsetDeg) } ?: 0f

    val maxAbsElevationDeg: Float get() = placements.maxOfOrNull { abs(it.elevationDeg) } ?: 0f

    fun poseFor(index: Int): SpatialPose? = placements.firstOrNull { it.index == index }?.pose
}

/**
 * Mathematical 3D layout solver for all six Blood Aura workspace layouts.
 *
 * All angles are tuned to XREAL Aura's hardware:
 *  - 70° diagonal FOV ⇒ 61.4° horizontal × 40.7° vertical
 *  - 54° × 34° central comfort cone
 *  - 32 PPD readability target (panels stay at ≥ ~0.5 m width inside 2 m)
 *
 * The solver works in Blood Aura's canonical frame (+X right, +Y up, +Z
 * forward, meters), with panels rotated to face the user's head at the origin.
 */
class SpatialLayoutEngine {

    private data class Draft(
        val placements: List<WindowPlacement>,
        val radiusMeters: Float,
    )

    fun defaultRadius(layout: WorkspaceLayout): Float = layout.defaultRadiusMeters

    fun defaultCurvature(layout: WorkspaceLayout): Float = layout.defaultCurvatureDeg

    /** Convenience overload: N identical windows of the given dimensions. */
    fun solve(
        layout: WorkspaceLayout,
        count: Int,
        radiusMeters: Float = layout.defaultRadiusMeters,
        widthMeters: Float = AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS,
        aspectRatio: Float = AuraHardwareProfile.DEFAULT_ASPECT_RATIO,
        curvatureDeg: Float? = null,
        focusedIndex: Int = 0,
    ): LayoutSolution {
        val specs = List(count.coerceAtLeast(0)) {
            LayoutWindowSpec(widthMeters = widthMeters, aspectRatio = aspectRatio)
        }
        return solve(layout, specs, radiusMeters, curvatureDeg, focusedIndex)
    }

    fun solve(
        layout: WorkspaceLayout,
        windows: List<LayoutWindowSpec>,
        radiusMeters: Float = layout.defaultRadiusMeters,
        curvatureDeg: Float? = null,
        focusedIndex: Int = 0,
        preservePinned: Boolean = false,
        currentPoses: List<SpatialPose> = emptyList(),
    ): LayoutSolution {
        val safeRadius = if (radiusMeters.isNaN()) layout.defaultRadiusMeters else radiusMeters
        val clampedRadius = safeRadius.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val requestedCurve = curvatureDeg?.takeUnless { it.isNaN() } ?: layout.defaultCurvatureDeg
        val curve = requestedCurve.coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        val sanitizedWindows = sanitizeWindows(windows)
        val n = sanitizedWindows.size
        if (n == 0) {
            return LayoutSolution(
                layout = layout,
                radiusMeters = clampedRadius,
                curvatureDeg = curve,
                placements = emptyList(),
            )
        }
        val focus = ((focusedIndex % n) + n) % n
        val draft: Draft = when (layout) {
            WorkspaceLayout.PANORAMIC_ARC -> solvePanoramicArc(sanitizedWindows, clampedRadius, curve, focus)
            WorkspaceLayout.CINEMA_HERO -> solveCinemaHero(sanitizedWindows, clampedRadius, curve, focus)
            WorkspaceLayout.TIERED_WALL -> solveTieredWall(sanitizedWindows, clampedRadius, curve, focus)
            WorkspaceLayout.CAROUSEL_RING -> solveCarouselRing(sanitizedWindows, clampedRadius, curve, focus)
            WorkspaceLayout.GAMING_COCKPIT -> solveGamingCockpit(sanitizedWindows, clampedRadius, curve, focus)
            WorkspaceLayout.STACKED_FOCUS -> solveStackedFocus(sanitizedWindows, clampedRadius, curve, focus)
        }
        val placements = draft.placements

        val finalPlacements = if (preservePinned && currentPoses.size == n && sanitizedWindows.any { it.pinned }) {
            placements.map { placement ->
                val original = sanitizedWindows[placement.index]
                if (original.pinned) {
                    val pose = currentPoses[placement.index]
                    if (pose.isFiniteLayoutPose()) {
                        evaluate(placement.index, pose, placement.slotLabel)
                    } else {
                        placement
                    }
                } else {
                    placement
                }
            }
        } else {
            placements
        }

        return LayoutSolution(
            layout = layout,
            radiusMeters = draft.radiusMeters,
            curvatureDeg = curve,
            placements = finalPlacements,
        )
    }

    // ── 1. Panoramic Arc ─────────────────────────────────────────────────────

    private fun solvePanoramicArc(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size

        if (n <= 3) {
            // Fit the whole group inside the 54° comfort cone by solving for radius.
            // Angular widths are additive on the sphere around the user:
            //   Σ 2·atan(w_i / 2r) + (n-1)·GAP <= 54°
            val available = AuraHardwareProfile.COMFORT_CONE_H_DEG
            fun totalAngleAt(r: Float): Float =
                windows.sumOf { angularWidthDeg(it.widthMeters, r).toDouble() }.toFloat() + GAP_DEG * (n - 1)

            var radius = requestedRadius
            if (totalAngleAt(radius) > available) {
                var lo = radius
                var hi = AuraHardwareProfile.MAX_RADIUS_METERS
                if (totalAngleAt(hi) <= available) {
                    repeat(40) {
                        val mid = (lo + hi) / 2f
                        if (totalAngleAt(mid) > available) lo = mid else hi = mid
                    }
                    radius = hi
                } else {
                    radius = hi
                }
            }
            radius = radius.coerceIn(
                AuraHardwareProfile.MIN_RADIUS_METERS,
                AuraHardwareProfile.MAX_RADIUS_METERS,
            )
            val angularWidths = windows.map { angularWidthDeg(it.widthMeters, radius) }
            val totalAngle = angularWidths.sum() + GAP_DEG * (n - 1)
            // Slot centres, left → right.
            val slotCenters = FloatArray(n)
            var cursor = -totalAngle / 2f
            for (i in 0 until n) {
                slotCenters[i] = cursor + angularWidths[i] / 2f
                cursor += angularWidths[i] + GAP_DEG
            }
            // Focused window takes the centre slot; other windows fill the rest.
            val centerSlot = n / 2
            val result = arrayOfNulls<WindowPlacement>(n)
            val remainingSlots = (0 until n).filter { it != centerSlot }
            var next = 0
            for (slot in 0 until n) {
                val windowIndex = if (slot == centerSlot) focusedIndex else {
                    var candidate = next++
                    while (candidate == focusedIndex) candidate = next++
                    candidate % n
                }
                val spec = windows[windowIndex]
                val yaw = slotCenters[slot]
                val slotLabel = when {
                    abs(yaw) < 0.001f -> "center"
                    yaw < 0f -> "arc_left_${remainingSlots.indexOf(slot).coerceAtLeast(0)}"
                    else -> "arc_right_${remainingSlots.indexOf(slot).coerceAtLeast(0)}"
                }
                result[windowIndex] = sphericalPlacement(
                    index = windowIndex,
                    yawDeg = yaw,
                    elevationDeg = 0f,
                    radius = radius,
                    spec = spec,
                    curveDeg = spec.curveDeg ?: curve,
                    slotLabel = slotLabel,
                )
            }
            return Draft(result.filterNotNull(), radius)
        }

        // 4+ windows: centred horizontal arc with unlimited wrap-around ring.
        val avgWidth = (windows.sumOf { it.widthMeters.toDouble() } / n).toFloat()
        val avgAngularAtBase = angularWidthDeg(avgWidth, requestedRadius)
        var pitch = max(avgAngularAtBase + GAP_DEG, MIN_ARC_PITCH_DEG)
        var radius = requestedRadius
        if (n * pitch > 360f) {
            // Too many windows for the requested radius: wrap the full 360° ring.
            pitch = 360f / n
        }
        // Keep primary neighbours (focused ± 1) fully inside the FOV by nudging
        // the radius out if the panels are very wide.
        val halfPitch = pitch
        val neighborEdge = halfPitch + angularWidthDeg(avgWidth, radius) / 2f
        if (neighborEdge > AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f - 0.5f && n * pitch <= 360f) {
            radius = (radius * (neighborEdge / (AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f - 0.5f)))
                .coerceAtMost(AuraHardwareProfile.MAX_RADIUS_METERS)
            pitch = max(angularWidthDeg(avgWidth, radius) + GAP_DEG, MIN_ARC_PITCH_DEG)
        }
        val result = ArrayList<WindowPlacement>(n)
        for (i in 0 until n) {
            val spec = windows[i]
            val relative = wrapSlot(i - focusedIndex, n)
            val yaw = wrapAngle(relative * pitch)
            val slotLabel = when {
                i == focusedIndex -> "center"
                relative == -1 -> "left"
                relative == 1 -> "right"
                else -> "arc_$i"
            }
            val elevation = if (spec.kind == WindowKind.DP_IN_STREAM) -1.5f else 0f
            result += sphericalPlacement(
                index = i,
                yawDeg = yaw,
                elevationDeg = elevation,
                radius = radius,
                spec = spec,
                curveDeg = spec.curveDeg ?: curve,
                slotLabel = slotLabel,
            )
        }
        return Draft(result.sortedBy { it.index }, radius)
    }

    // ── 2. Cinema Hero ───────────────────────────────────────────────────────

    private fun solveCinemaHero(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size
        val radius = max(requestedRadius, 2.6f).coerceIn(AuraHardwareProfile.MIN_RADIUS_METERS, AuraHardwareProfile.MAX_RADIUS_METERS)
        val heroSpec = windows[focusedIndex]
        val heroCurve = heroSpec.curveDeg ?: curve
        val maxFitWidth = AuraHardwareProfile.widthForDegrees(AuraHardwareProfile.FOV_HORIZONTAL_DEG * 0.86f, radius)
        val heroWidth = max(heroSpec.widthMeters * 2.0f, HERO_MIN_WIDTH_METERS)
            .coerceAtMost(min(AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS, maxFitWidth))
        val mainPlacement = sphericalPlacement(
            index = focusedIndex,
            yawDeg = 0f,
            elevationDeg = -2f,
            radius = radius,
            spec = heroSpec,
            widthMeters = heroWidth,
            curveDeg = heroCurve,
            slotLabel = "hero",
        )
        val m = n - 1
        val auxRadius = (radius * 0.9f).coerceAtLeast(1.8f)
        val pitch = if (m <= 1) 0f else min(16f, 64f / (m - 1).coerceAtLeast(1))
        val result = List(n) { windowIndex ->
            if (windowIndex == focusedIndex) return@List mainPlacement
            val j = if (windowIndex < focusedIndex) windowIndex else windowIndex - 1
            val spec = windows[windowIndex]
            val rawYaw = (j - (m - 1) / 2f) * pitch
            val yaw = wrapAngle(rawYaw).coerceIn(-38f, 38f)
            val auxWidth = min(spec.widthMeters, heroWidth * 0.45f)
            sphericalPlacement(
                index = windowIndex,
                yawDeg = yaw,
                elevationDeg = -13.5f,
                radius = auxRadius,
                spec = spec,
                widthMeters = auxWidth,
                curveDeg = min(spec.curveDeg ?: curve, 20f),
                slotLabel = if (yaw < 0f) "aux_left_${j / 2 + 1}" else "aux_right_${j / 2 + 1}",
            )
        }
        return Draft(result, radius)
    }

    // ── 3. Tiered Wall ───────────────────────────────────────────────────────

    private fun solveTieredWall(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size
        // Odd column counts keep the focused window exactly on the centre line.
        val cols = when {
            n <= 2 -> 1
            n <= 9 -> 3
            else -> 5
        }
        val rows = ceil(n / cols.toFloat()).toInt()
        val maxW = windows.maxOf { it.widthMeters }
        val maxH = windows.maxOf { it.widthMeters / it.aspectRatio.coerceAtLeast(0.1f) }
        val gapX = 0.12f
        val gapY = 0.10f
        val rowDepth = 0.30f

        // Ensure outer columns fit horizontally inside the 70° FOV.
        val halfExtentX = (cols * maxW + (cols - 1) * gapX) / 2f
        val tanHalfFov = tan(Math.toRadians(AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2.0)).toFloat()
        val neededRadiusX = halfExtentX / tanHalfFov
        // Ensure top/bottom rows fit vertically.
        val halfExtentY = (rows * maxH + (rows - 1) * gapY) / 2f
        val tanHalfFovV = tan(Math.toRadians(AuraHardwareProfile.FOV_VERTICAL_DEG / 2.0)).toFloat()
        val neededRadiusY = halfExtentY / tanHalfFovV
        val radius = maxOf(requestedRadius, neededRadiusX, neededRadiusY).coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )

        // Cell order: focused window goes in the middle cell of the top row.
        val centerCol = (cols - 1) / 2
        // Map directly to row-major cells, skipping the one occupied by
        // the focused window. This keeps placement order without a final sort.
        val result = List(n) { windowIndex ->
            val other = if (windowIndex < focusedIndex) windowIndex else windowIndex - 1
            val cell = when {
                windowIndex == focusedIndex -> centerCol
                other < centerCol -> other
                else -> other + 1
            }
            val col = cell % cols
            val row = cell / cols
            val spec = windows[windowIndex]
            val x = (col - (cols - 1) / 2f) * (maxW + gapX)
            val y = ((rows - 1) / 2f - row) * (maxH + gapY)
            val z = radius + row * rowDepth
            val yawDeg = radiansToDegrees(atan2(x, z))
            val pitchDeg = -radiansToDegrees(atan2(y, hypot(x, z)))
            val pose = SpatialPose(
                x = x,
                y = y,
                z = z,
                yawDeg = yawDeg,
                pitchDeg = pitchDeg,
                scale = 1f,
                widthMeters = spec.widthMeters,
                aspectRatio = spec.aspectRatio,
                curveDeg = (spec.curveDeg ?: min(curve, 18f)).coerceIn(
                    AuraHardwareProfile.MIN_CURVE_DEG,
                    AuraHardwareProfile.MAX_CURVE_DEG,
                ),
            )
            val slotLabel = when {
                row == 0 && col == centerCol -> "focus"
                col < centerCol -> "tier_${row}_left"
                col > centerCol -> "tier_${row}_right"
                else -> "tier_${row}_center"
            }
            evaluate(windowIndex, pose, slotLabel)
        }
        return Draft(result, radius)
    }

    // ── 4. Carousel Ring ─────────────────────────────────────────────────────

    private fun solveCarouselRing(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size
        val radius = requestedRadius.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val pitch = 360f / n
        // Limit width to 82% of the chord so large rings stay readable.
        val chord = if (n > 1) 2f * radius * sin(Math.toRadians(pitch / 2.0)).toFloat() else Float.MAX_VALUE
        val maxWidth = chord * 0.82f
        val result = ArrayList<WindowPlacement>(n)
        for (i in 0 until n) {
            val spec = windows[i]
            val angle = wrapAngle((i - focusedIndex + n) % n * pitch)
            val width = min(spec.widthMeters, maxWidth).coerceAtLeast(
                min(0.35f, spec.widthMeters),
            )
            result += sphericalPlacement(
                index = i,
                yawDeg = angle,
                elevationDeg = 0f,
                radius = radius,
                spec = spec,
                widthMeters = width,
                curveDeg = spec.curveDeg ?: curve,
                slotLabel = if (i == focusedIndex) "ring_front" else "ring_$i",
            )
        }
        return Draft(result.sortedBy { it.index }, radius)
    }

    // ── 5. Gaming Cockpit ────────────────────────────────────────────────────

    private fun solveGamingCockpit(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size
        val radius = max(requestedRadius, 1.8f).coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val mainSpec = windows[focusedIndex]
        val maxFitWidth = AuraHardwareProfile.widthForDegrees(AuraHardwareProfile.FOV_HORIZONTAL_DEG * 0.84f, radius)
        val mainWidth = max(mainSpec.widthMeters * 1.6f, 1.45f)
            .coerceAtMost(min(AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS, maxFitWidth))
        val mainPlacement = sphericalPlacement(
            index = focusedIndex,
            yawDeg = 0f,
            elevationDeg = 1f,
            radius = radius,
            spec = mainSpec,
            widthMeters = mainWidth,
            aspectRatio = 16f / 9f,
            curveDeg = mainSpec.curveDeg ?: curve,
            slotLabel = "cockpit_main",
        )
        val auxRadius = (radius * 0.85f).coerceAtLeast(1.4f)
        val result = List(n) { windowIndex ->
            if (windowIndex == focusedIndex) return@List mainPlacement
            val j = if (windowIndex < focusedIndex) windowIndex else windowIndex - 1
            val spec = windows[windowIndex]
            val pair = j / 2
            val side = if (j % 2 == 0) -1f else 1f
            val yaw = (side * (18f + 15f * pair)).coerceIn(-55f, 55f)
            // Alternate dash row (below) and upper HUD row (above) so 12+ panels stay legible.
            val elevation = if (pair % 2 == 0) -12.5f else 10.5f
            val auxWidth = min(spec.widthMeters, mainWidth * 0.55f)
            sphericalPlacement(
                index = windowIndex,
                yawDeg = yaw,
                elevationDeg = elevation,
                radius = auxRadius,
                spec = spec,
                widthMeters = auxWidth,
                curveDeg = min(spec.curveDeg ?: curve, 18f),
                slotLabel = if (side < 0f) "cockpit_left_${pair + 1}" else "cockpit_right_${pair + 1}",
            )
        }
        return Draft(result, radius)
    }

    // ── 6. Stacked Focus ─────────────────────────────────────────────────────

    private fun solveStackedFocus(
        windows: List<LayoutWindowSpec>,
        requestedRadius: Float,
        curve: Float,
        focusedIndex: Int,
    ): Draft {
        val n = windows.size
        val radius = requestedRadius.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val mainSpec = windows[focusedIndex]
        val maxFitWidth = AuraHardwareProfile.comfortWidthMetersAt(radius) * 0.94f
        val mainWidth = max(mainSpec.widthMeters * 1.25f, 0.95f).coerceAtMost(
            min(AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS, maxFitWidth.coerceAtLeast(mainSpec.widthMeters)),
        )
        val mainPlacement = sphericalPlacement(
            index = focusedIndex,
            yawDeg = 0f,
            elevationDeg = 0f,
            radius = radius,
            spec = mainSpec,
            widthMeters = mainWidth,
            curveDeg = mainSpec.curveDeg ?: min(curve, 12f),
            slotLabel = "focus_main",
        )
        val result = List(n) { windowIndex ->
            if (windowIndex == focusedIndex) return@List mainPlacement
            val j = if (windowIndex < focusedIndex) windowIndex else windowIndex - 1
            val spec = windows[windowIndex]
            val pair = j / 2
            val side = if (j % 2 == 0) -1f else 1f
            val yaw = side * (22f + 11f * pair).coerceAtMost(80f)
            val auxRadius = radius + 0.5f + 0.35f * pair
            val elevation = if ((j / 2) % 2 == 1) 6f else -3f
            val auxWidth = spec.widthMeters * 0.85f
            sphericalPlacement(
                index = windowIndex,
                yawDeg = yaw,
                elevationDeg = elevation,
                radius = auxRadius,
                spec = spec,
                widthMeters = auxWidth,
                curveDeg = spec.curveDeg ?: min(curve, 12f),
                slotLabel = if (side < 0f) "focus_left_${pair + 1}" else "focus_right_${pair + 1}",
            )
        }
        return Draft(result, radius)
    }

    // ── Shared math ──────────────────────────────────────────────────────────

    /** A normal relayout reuses every spec. Only corrupt or out-of-range entries need repair. */
    private fun sanitizeWindows(windows: List<LayoutWindowSpec>): List<LayoutWindowSpec> {
        var repaired: MutableList<LayoutWindowSpec>? = null
        windows.forEachIndexed { index, spec ->
            val width = sanitizeWindowWidth(spec.widthMeters)
            val aspect = sanitizeAspectRatio(spec.aspectRatio)
            val curve = sanitizeCurveOverride(spec.curveDeg)
            if (width != spec.widthMeters || aspect != spec.aspectRatio || curve != spec.curveDeg) {
                val copy = repaired ?: windows.toMutableList().also { repaired = it }
                copy[index] = spec.copy(widthMeters = width, aspectRatio = aspect, curveDeg = curve)
            }
        }
        return repaired ?: windows
    }

    private fun sanitizeWindowWidth(value: Float): Float =
        if (value.isNaN()) {
            AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS
        } else {
            value.coerceIn(
                AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
            )
        }

    private fun sanitizeAspectRatio(value: Float): Float =
        if (value.isNaN()) {
            AuraHardwareProfile.DEFAULT_ASPECT_RATIO
        } else {
            value.coerceIn(
                AuraHardwareProfile.MIN_ASPECT_RATIO,
                AuraHardwareProfile.MAX_ASPECT_RATIO,
            )
        }

    private fun sanitizeCurveOverride(value: Float?): Float? =
        value?.takeUnless { it.isNaN() }?.coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )

    private fun SpatialPose.isFiniteLayoutPose(): Boolean =
        x.isFinite() &&
            y.isFinite() &&
            z.isFinite() &&
            yawDeg.isFinite() &&
            pitchDeg.isFinite() &&
            scale.isFinite() &&
            widthMeters.isFinite() &&
            aspectRatio.isFinite() &&
            curveDeg.isFinite() &&
            distanceMeters.isFinite()

    private fun sphericalPlacement(
        index: Int,
        yawDeg: Float,
        elevationDeg: Float,
        radius: Float,
        spec: LayoutWindowSpec,
        curveDeg: Float,
        slotLabel: String,
        widthMeters: Float = spec.widthMeters,
        aspectRatio: Float = spec.aspectRatio,
    ): WindowPlacement {
        val pose = SpatialPose.fromSpherical(
            yawDeg = yawDeg,
            elevationDeg = elevationDeg,
            radiusMeters = radius.coerceIn(
                AuraHardwareProfile.MIN_RADIUS_METERS,
                AuraHardwareProfile.MAX_RADIUS_METERS,
            ),
            widthMeters = sanitizeWindowWidth(widthMeters),
            aspectRatio = aspectRatio,
            curveDeg = curveDeg.coerceIn(
                AuraHardwareProfile.MIN_CURVE_DEG,
                AuraHardwareProfile.MAX_CURVE_DEG,
            ),
            scale = 1f,
        )
        return evaluate(index, pose, slotLabel)
    }

    private fun evaluate(index: Int, pose: SpatialPose, slotLabel: String): WindowPlacement {
        val (angularW, angularH) = AuraHardwareProfile.angularSizeDeg(pose)
        val yaw = pose.azimuthDeg
        val elev = pose.elevationDeg
        val inFovCenter = pose.isInFront && AuraHardwareProfile.isInFov(yaw, elev)
        val fullyInFov = pose.isInFront &&
            abs(yaw) + angularW / 2f <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f &&
            abs(elev) + angularH / 2f <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f
        return WindowPlacement(
            index = index,
            pose = pose,
            slotLabel = slotLabel,
            yawOffsetDeg = yaw,
            elevationDeg = elev,
            angularWidthDeg = angularW,
            angularHeightDeg = angularH,
            inComfortCone = pose.isInFront && AuraHardwareProfile.isInComfortCone(yaw, elev),
            inFov = inFovCenter,
            fullyInFov = fullyInFov,
        )
    }

    private fun arcRadiusFor(placements: List<WindowPlacement>, fallback: Float): Float {
        if (placements.isEmpty()) return fallback
        return placements.sumOf { it.pose.distanceMeters.toDouble() }.toFloat() / placements.size
    }

    companion object {
        /** Horizontal gap between adjacent panels on the arc (degrees). */
        const val GAP_DEG: Float = 2.5f

        /** Minimum centre-to-centre pitch between panels in an arc (degrees). */
        const val MIN_ARC_PITCH_DEG: Float = 18.5f

        const val HERO_MIN_WIDTH_METERS: Float = 2.4f

        fun angularWidthDeg(widthMeters: Float, radiusMeters: Float): Float {
            if (!widthMeters.isFinite() || !radiusMeters.isFinite()) return 0f
            return AuraHardwareProfile.angularWidthDeg(widthMeters, radiusMeters)
        }

        /** Wraps an integer slot offset into [-(n/2), n/2]. */
        fun wrapSlot(offset: Int, n: Int): Int {
            if (n <= 1) return 0
            val lower = -((n - 1) / 2)
            val range = n.toLong()
            return (Math.floorMod(offset.toLong() - lower.toLong(), range) + lower).toInt()
        }

        fun wrapAngle(angleDeg: Float): Float {
            if (!angleDeg.isFinite()) return 0f
            val value = angleDeg % 360f
            return when {
                value > 180f -> value - 360f
                value <= -180f -> value + 360f
                else -> value
            }
        }

        private fun radiansToDegrees(radians: Float): Float = Math.toDegrees(radians.toDouble()).toFloat()
    }
}

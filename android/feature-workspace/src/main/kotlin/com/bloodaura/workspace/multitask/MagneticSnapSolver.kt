package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Which side of the magnetic neighbor a dragged panel locks onto. */
enum class SnapDockSide(val label: String) {
    LEFT_OF("left of neighbor"),
    RIGHT_OF("right of neighbor"),
    ABOVE("above neighbor"),
    BELOW("below neighbor"),
}

/** Physical edge of a panel rectangle. */
enum class SnapEdge {
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
}

/** A stationary panel the dragged panel can magnetically snap to. */
data class SnapNeighbor(
    val id: String,
    val pose: SpatialPose,
)

/** Tunable magnetic snap behavior. All angular values are in degrees. */
data class MagneticSnapConfig(
    val snapThresholdDeg: Float = DEFAULT_SNAP_THRESHOLD_DEG,
    val gapDeg: Float = DEFAULT_GAP_DEG,
    val fovMarginDeg: Float = 0.4f,
    val collisionToleranceDeg: Float = 0.05f,
    val maxCollisionPasses: Int = 8,
    val clampToFov: Boolean = true,
) {
    companion object {
        const val DEFAULT_SNAP_THRESHOLD_DEG = 3.5f
        const val DEFAULT_GAP_DEG = 0.8f
    }
}

/**
 * Angular rectangle of a panel as seen from the user, in degrees.
 * `centerYawDeg` is positive to the right, `centerElevationDeg` positive up.
 */
data class SnapRect(
    val centerYawDeg: Float,
    val centerElevationDeg: Float,
    val widthDeg: Float,
    val heightDeg: Float,
) {
    val leftDeg: Float get() = centerYawDeg - widthDeg / 2f
    val rightDeg: Float get() = centerYawDeg + widthDeg / 2f
    val topDeg: Float get() = centerElevationDeg + heightDeg / 2f
    val bottomDeg: Float get() = centerElevationDeg - heightDeg / 2f

    /** True when both angular extents overlap by more than [toleranceDeg]. */
    fun overlaps(other: SnapRect, toleranceDeg: Float = 0f): Boolean {
        val overlapX = min(rightDeg, other.rightDeg) - max(leftDeg, other.leftDeg)
        val overlapY = min(topDeg, other.topDeg) - max(bottomDeg, other.bottomDeg)
        return overlapX > toleranceDeg && overlapY > toleranceDeg
    }

    fun translated(centerYawDeg: Float, centerElevationDeg: Float): SnapRect =
        copy(centerYawDeg = centerYawDeg, centerElevationDeg = centerElevationDeg)
}

/** Result of dragging one panel through [MagneticSnapSolver]. */
data class MagneticSnapResult(
    val pose: SpatialPose,
    val snapped: Boolean,
    val targetId: String? = null,
    val dockSide: SnapDockSide? = null,
    val draggedEdge: SnapEdge? = null,
    val neighborEdge: SnapEdge? = null,
    val pullDistanceDeg: Float = 0f,
    val gapDeg: Float = 0f,
    val resolvedOverlapCount: Int = 0,
    val clampedToFov: Boolean = false,
) {
    val rect: SnapRect
        get() {
            val (width, height) = AuraHardwareProfile.angularSizeDeg(pose)
            return SnapRect(pose.azimuthDeg, pose.elevationDeg, width, height)
        }
}

/** Side-by-side split-screen pair solved along the curved Aura arc. */
data class SplitScreenPair(
    val left: SpatialPose,
    val right: SpatialPose,
    val gapDeg: Float,
    val totalWidthDeg: Float,
    val leftWidthDeg: Float,
    val rightWidthDeg: Float,
    val maxHeightDeg: Float,
    val splitRatio: Float,
    val dividerYawDeg: Float,
    val sharedElevationDeg: Float,
)

/**
 * 3D spatial magnetic snapping engine for the XREAL Aura 70° FOV arc.
 *
 * Panels are reasoned about in angular space (yaw/elevation/angular width and
 * height), which is what the user actually perceives on the curved arc. The
 * solver:
 *  - pulls a dragged panel onto the nearest left / right / top / bottom neighbor
 *    edge with a constant visual gap and orthogonal center alignment,
 *  - aligns to the neighbor's facing edge and keeps the dragged panel facing
 *    the user at its original radius, size, aspect and curvature,
 *  - refuses snap candidates that would overlap any third panel,
 *  - resolves residual collisions by minimum-penetration push-out, and
 *  - clamps free panels inside the 70° FOV arc, and
 *  - forms balanced side-by-side split-screen pairs.
 */
class MagneticSnapSolver(
    private val defaultConfig: MagneticSnapConfig = MagneticSnapConfig(),
) {
    /** Converts a 3D panel pose into its angular rectangle on the Aura arc. */
    fun rectOf(pose: SpatialPose): SnapRect {
        val (width, height) = AuraHardwareProfile.angularSizeDeg(pose)
        return SnapRect(
            centerYawDeg = pose.azimuthDeg,
            centerElevationDeg = pose.elevationDeg,
            widthDeg = width,
            heightDeg = height,
        )
    }

    /**
     * Solves magnetic snapping for [dragged] against [neighbors]. The optional
     * [draggedId] is excluded from neighbor consideration so callers can pass
     * the full window list.
     */
    fun snap(
        draggedId: String?,
        dragged: SpatialPose,
        neighbors: List<SnapNeighbor>,
        config: MagneticSnapConfig = defaultConfig,
    ): MagneticSnapResult {
        val gap = config.gapDeg.coerceAtLeast(0f)
        val threshold = config.snapThresholdDeg.coerceAtLeast(0f)
        val tolerance = config.collisionToleranceDeg.coerceAtLeast(0f)
        val draggedRect = rectOf(dragged)
        val radius = dragged.distanceMeters.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val activeNeighbors = neighbors
            .filter { it.id != draggedId && it.pose.isInFront }
            .map { it to rectOf(it.pose) }

        var best: SnapCandidate? = null
        for ((neighbor, neighborRect) in activeNeighbors) {
            for (placement in placementsAround(neighborRect, draggedRect.widthDeg, draggedRect.heightDeg, gap)) {
                val candidateRect = SnapRect(
                    centerYawDeg = placement.yawDeg,
                    centerElevationDeg = placement.elevationDeg,
                    widthDeg = draggedRect.widthDeg,
                    heightDeg = draggedRect.heightDeg,
                )
                if (config.clampToFov && !fitsInFov(candidateRect, config.fovMarginDeg)) continue
                val pull = angularDistance(
                    draggedRect.centerYawDeg,
                    draggedRect.centerElevationDeg,
                    candidateRect.centerYawDeg,
                    candidateRect.centerElevationDeg,
                )
                if (pull > threshold) continue
                val collidesWithOther = activeNeighbors.any { (other, otherRect) ->
                    other.id != neighbor.id && candidateRect.overlaps(otherRect, tolerance)
                }
                if (collidesWithOther) continue
                val currentBest = best
                if (currentBest == null || pull < currentBest.pullDistanceDeg - 1e-4f) {
                    best = SnapCandidate(
                        targetId = neighbor.id,
                        placement = placement,
                        rect = candidateRect,
                        pullDistanceDeg = pull,
                    )
                }
            }
        }

        val winner = best
        if (winner != null) {
            val snappedPose = poseAt(
                base = dragged,
                yawDeg = winner.rect.centerYawDeg,
                elevationDeg = winner.rect.centerElevationDeg,
                radiusMeters = radius,
            )
            return MagneticSnapResult(
                pose = snappedPose,
                snapped = true,
                targetId = winner.targetId,
                dockSide = winner.placement.dockSide,
                draggedEdge = winner.placement.draggedEdge,
                neighborEdge = winner.placement.neighborEdge,
                pullDistanceDeg = winner.pullDistanceDeg,
                gapDeg = gap,
                resolvedOverlapCount = 0,
                clampedToFov = false,
            )
        }

        // No magnetic target in range: resolve collisions and clamp to the FOV arc.
        var yaw = draggedRect.centerYawDeg
        var elevation = draggedRect.centerElevationDeg
        var overlapPushes = 0
        var clamped = false
        val passes = config.maxCollisionPasses.coerceAtLeast(0)
        for (pass in 0 until passes) {
            if (config.clampToFov) {
                val clampedYaw = clampToFov(yaw, draggedRect.widthDeg, config.fovMarginDeg, AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f)
                val clampedElev = clampToFov(elevation, draggedRect.heightDeg, config.fovMarginDeg, AuraHardwareProfile.FOV_VERTICAL_DEG / 2f)
                if (clampedYaw != yaw || clampedElev != elevation) {
                    yaw = clampedYaw
                    elevation = clampedElev
                    clamped = true
                }
            }
            var pushed = false
            for ((_, otherRect) in activeNeighbors) {
                val overlapX = (draggedRect.widthDeg + otherRect.widthDeg) / 2f + gap -
                    abs(yaw - otherRect.centerYawDeg)
                val overlapY = (draggedRect.heightDeg + otherRect.heightDeg) / 2f + gap -
                    abs(elevation - otherRect.centerElevationDeg)
                if (overlapX > tolerance && overlapY > tolerance) {
                    if (overlapX <= overlapY) {
                        val direction = if (yaw < otherRect.centerYawDeg) -1f else 1f
                        yaw += direction * overlapX
                    } else {
                        val direction = if (elevation < otherRect.centerElevationDeg) -1f else 1f
                        elevation += direction * overlapY
                    }
                    overlapPushes++
                    pushed = true
                    break
                }
            }
            if (!pushed) break
        }
        if (config.clampToFov) {
            val clampedYaw = clampToFov(yaw, draggedRect.widthDeg, config.fovMarginDeg, AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f)
            val clampedElev = clampToFov(elevation, draggedRect.heightDeg, config.fovMarginDeg, AuraHardwareProfile.FOV_VERTICAL_DEG / 2f)
            if (clampedYaw != yaw || clampedElev != elevation) {
                yaw = clampedYaw
                elevation = clampedElev
                clamped = true
            }
        }
        val resolvedPose = poseAt(dragged, yaw, elevation, radius)
        return MagneticSnapResult(
            pose = resolvedPose,
            snapped = false,
            targetId = null,
            dockSide = null,
            draggedEdge = null,
            neighborEdge = null,
            pullDistanceDeg = angularDistance(
                draggedRect.centerYawDeg,
                draggedRect.centerElevationDeg,
                yaw,
                elevation,
            ),
            gapDeg = gap,
            resolvedOverlapCount = overlapPushes,
            clampedToFov = clamped,
        )
    }

    fun snap(
        dragged: SpatialPose,
        neighbors: Map<String, SpatialPose>,
        config: MagneticSnapConfig = defaultConfig,
    ): MagneticSnapResult = snap(
        draggedId = null,
        dragged = dragged,
        neighbors = neighbors.map { SnapNeighbor(id = it.key, pose = it.value) },
        config = config,
    )

    fun snap(
        dragged: SpatialPose,
        neighborId: String,
        neighbor: SpatialPose,
        config: MagneticSnapConfig = defaultConfig,
    ): MagneticSnapResult = snap(
        draggedId = null,
        dragged = dragged,
        neighbors = listOf(SnapNeighbor(id = neighborId, pose = neighbor)),
        config = config,
    )

    /**
     * Forms a flush side-by-side split-screen pair from two panels.
     *
     * The left/right order follows their current azimuth. Both panels share a
     * vertical center, sit [gapDeg] apart edge-to-edge and are centered around
     * the midpoint the user dragged them to. When [splitRatio] is provided the
     * combined angular width is redistributed (clamped to 20%–80%); when the
     * pair is wider than the usable FOV arc both widths scale down together.
     * Each panel keeps its own radius, aspect ratio and curvature.
     */
    fun formSplitScreenPair(
        first: SpatialPose,
        second: SpatialPose,
        splitRatio: Float? = null,
        gapDeg: Float = MagneticSnapConfig.DEFAULT_GAP_DEG,
        fovMarginDeg: Float = 0.4f,
        clampToFov: Boolean = true,
    ): SplitScreenPair {
        val gap = gapDeg.coerceAtLeast(0f)
        val firstRect = rectOf(first)
        val secondRect = rectOf(second)
        val firstIsLeft = firstRect.centerYawDeg <= secondRect.centerYawDeg
        val leftPoseBase = if (firstIsLeft) first else second
        val rightPoseBase = if (firstIsLeft) second else first
        val leftRectBase = if (firstIsLeft) firstRect else secondRect
        val rightRectBase = if (firstIsLeft) secondRect else firstRect

        var leftWidth = leftRectBase.widthDeg.coerceAtLeast(0.1f)
        var rightWidth = rightRectBase.widthDeg.coerceAtLeast(0.1f)
        if (splitRatio != null) {
            val ratio = splitRatio.coerceIn(0.2f, 0.8f)
            val contentWidth = leftWidth + rightWidth
            leftWidth = contentWidth * ratio
            rightWidth = contentWidth * (1f - ratio)
        }

        val usableWidth = (AuraHardwareProfile.FOV_HORIZONTAL_DEG - 2f * fovMarginDeg).coerceAtLeast(4f)
        if (leftWidth + gap + rightWidth > usableWidth) {
            val availableContent = (usableWidth - gap).coerceAtLeast(0.5f)
            val scale = availableContent / (leftWidth + rightWidth).coerceAtLeast(0.01f)
            leftWidth *= scale
            rightWidth *= scale
        }
        val totalWidth = leftWidth + gap + rightWidth
        val desiredCenterYaw = (leftRectBase.centerYawDeg + rightRectBase.centerYawDeg) / 2f
        val maxCenterYaw = (
            AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f - fovMarginDeg - totalWidth / 2f
            ).coerceAtLeast(0f)
        val centerYaw = if (clampToFov) desiredCenterYaw.coerceIn(-maxCenterYaw, maxCenterYaw) else desiredCenterYaw
        val leftCenterYaw = centerYaw - gap / 2f - leftWidth / 2f
        val rightCenterYaw = centerYaw + gap / 2f + rightWidth / 2f

        val maxHeight = max(leftRectBase.heightDeg, rightRectBase.heightDeg)
        val desiredElevation = (leftRectBase.centerElevationDeg + rightRectBase.centerElevationDeg) / 2f
        val maxElevation = (
            AuraHardwareProfile.FOV_VERTICAL_DEG / 2f - fovMarginDeg - maxHeight / 2f
            ).coerceAtLeast(0f)
        val sharedElevation = if (clampToFov) {
            desiredElevation.coerceIn(-maxElevation, maxElevation)
        } else {
            desiredElevation
        }

        val leftPose = poseWithAngularWidth(leftPoseBase, leftCenterYaw, sharedElevation, leftWidth)
        val rightPose = poseWithAngularWidth(rightPoseBase, rightCenterYaw, sharedElevation, rightWidth)
        val content = (leftWidth + rightWidth).coerceAtLeast(0.0001f)
        return SplitScreenPair(
            left = leftPose,
            right = rightPose,
            gapDeg = gap,
            totalWidthDeg = leftWidth + gap + rightWidth,
            leftWidthDeg = leftWidth,
            rightWidthDeg = rightWidth,
            maxHeightDeg = maxHeight,
            splitRatio = leftWidth / content,
            dividerYawDeg = centerYaw,
            sharedElevationDeg = sharedElevation,
        )
    }

    /** True when two panels are flush side-by-side within the supplied tolerances. */
    fun isSideBySide(
        left: SpatialPose,
        right: SpatialPose,
        expectedGapDeg: Float = MagneticSnapConfig.DEFAULT_GAP_DEG,
        gapToleranceDeg: Float = 1f,
        elevationToleranceDeg: Float = 2f,
    ): Boolean {
        val a = rectOf(left)
        val b = rectOf(right)
        val leftRect = if (a.centerYawDeg <= b.centerYawDeg) a else b
        val rightRect = if (a.centerYawDeg <= b.centerYawDeg) b else a
        val gap = rightRect.leftDeg - leftRect.rightDeg
        val elevationDelta = abs(a.centerElevationDeg - b.centerElevationDeg)
        return gap >= -0.25f &&
            gap <= expectedGapDeg.coerceAtLeast(0f) + gapToleranceDeg.coerceAtLeast(0f) &&
            elevationDelta <= elevationToleranceDeg.coerceAtLeast(0f)
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private data class SidePlacement(
        val dockSide: SnapDockSide,
        val draggedEdge: SnapEdge,
        val neighborEdge: SnapEdge,
        val yawDeg: Float,
        val elevationDeg: Float,
    )

    private data class SnapCandidate(
        val targetId: String,
        val placement: SidePlacement,
        val rect: SnapRect,
        val pullDistanceDeg: Float,
    )

    private fun placementsAround(
        neighbor: SnapRect,
        draggedWidth: Float,
        draggedHeight: Float,
        gap: Float,
    ): List<SidePlacement> = listOf(
        SidePlacement(
            dockSide = SnapDockSide.LEFT_OF,
            draggedEdge = SnapEdge.RIGHT,
            neighborEdge = SnapEdge.LEFT,
            yawDeg = neighbor.leftDeg - gap - draggedWidth / 2f,
            elevationDeg = neighbor.centerElevationDeg,
        ),
        SidePlacement(
            dockSide = SnapDockSide.RIGHT_OF,
            draggedEdge = SnapEdge.LEFT,
            neighborEdge = SnapEdge.RIGHT,
            yawDeg = neighbor.rightDeg + gap + draggedWidth / 2f,
            elevationDeg = neighbor.centerElevationDeg,
        ),
        SidePlacement(
            dockSide = SnapDockSide.ABOVE,
            draggedEdge = SnapEdge.BOTTOM,
            neighborEdge = SnapEdge.TOP,
            yawDeg = neighbor.centerYawDeg,
            elevationDeg = neighbor.topDeg + gap + draggedHeight / 2f,
        ),
        SidePlacement(
            dockSide = SnapDockSide.BELOW,
            draggedEdge = SnapEdge.TOP,
            neighborEdge = SnapEdge.BOTTOM,
            yawDeg = neighbor.centerYawDeg,
            elevationDeg = neighbor.bottomDeg - gap - draggedHeight / 2f,
        ),
    )

    private fun poseAt(
        base: SpatialPose,
        yawDeg: Float,
        elevationDeg: Float,
        radiusMeters: Float,
    ): SpatialPose = SpatialPose.fromSpherical(
        yawDeg = yawDeg,
        elevationDeg = elevationDeg,
        radiusMeters = radiusMeters,
        widthMeters = base.widthMeters,
        aspectRatio = base.aspectRatio,
        curveDeg = base.curveDeg,
        scale = base.scale,
    )

    private fun poseWithAngularWidth(
        base: SpatialPose,
        yawDeg: Float,
        elevationDeg: Float,
        widthDeg: Float,
    ): SpatialPose {
        val radius = base.distanceMeters.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val scale = base.scale.coerceAtLeast(0.1f)
        val effectiveWidth = AuraHardwareProfile.widthForDegrees(widthDeg.coerceAtLeast(0.05f), radius)
        val widthMeters = (effectiveWidth / scale).coerceIn(
            AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
            AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
        )
        return SpatialPose.fromSpherical(
            yawDeg = yawDeg,
            elevationDeg = elevationDeg,
            radiusMeters = radius,
            widthMeters = widthMeters,
            aspectRatio = base.aspectRatio,
            curveDeg = base.curveDeg,
            scale = scale,
        )
    }

    private fun angularDistance(yawA: Float, elevationA: Float, yawB: Float, elevationB: Float): Float {
        val dy = yawB - yawA
        val de = elevationB - elevationA
        return sqrt(dy * dy + de * de)
    }

    private fun fitsInFov(rect: SnapRect, marginDeg: Float): Boolean {
        val margin = marginDeg.coerceAtLeast(0f)
        val halfHorizontal = AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f - margin
        val halfVertical = AuraHardwareProfile.FOV_VERTICAL_DEG / 2f - margin
        if (rect.widthDeg / 2f > halfHorizontal + 0.001f) return false
        if (rect.heightDeg / 2f > halfVertical + 0.001f) return false
        return abs(rect.centerYawDeg) + rect.widthDeg / 2f <= halfHorizontal + 0.001f &&
            abs(rect.centerElevationDeg) + rect.heightDeg / 2f <= halfVertical + 0.001f
    }

    private fun clampToFov(centerDeg: Float, sizeDeg: Float, marginDeg: Float, halfFovDeg: Float): Float {
        val maxOffset = (halfFovDeg - marginDeg.coerceAtLeast(0f) - sizeDeg / 2f).coerceAtLeast(0f)
        return centerDeg.coerceIn(-maxOffset, maxOffset)
    }
}

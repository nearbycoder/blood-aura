package com.bloodaura.workspace.cinema

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Physical dimensions of a virtual cinema screen in meters. */
data class ScreenDimensions(
    val widthMeters: Float,
    val heightMeters: Float,
    val diagonalMeters: Float,
    val aspectRatio: CinemaAspectRatio,
) {
    val virtualDiagonalInches: Float get() = diagonalMeters / CurvedScreenCalculator.INCH_TO_METERS
}

/** Angular extents of the screen as seen from the viewer's seat. */
data class AngularSpans(
    val horizontalDeg: Float,
    val verticalDeg: Float,
    val diagonalDeg: Float,
) {
    val fitsFov: Boolean
        get() = horizontalDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG &&
            verticalDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG &&
            diagonalDeg <= AuraHardwareProfile.FOV_DIAGONAL_DEG

    val fitsComfortCone: Boolean
        get() = horizontalDeg <= AuraHardwareProfile.COMFORT_CONE_H_DEG &&
            verticalDeg <= AuraHardwareProfile.COMFORT_CONE_V_DEG
}

/** Curved cylinder mesh generated for the theater screen surface. */
data class CylinderScreenMesh(
    val segments: Int,
    val curvatureDeg: Float,
    val arcRadiusMeters: Float,
    val arcLengthMeters: Float,
    val centerline: List<Vec3>,
    val topEdge: List<Vec3>,
    val bottomEdge: List<Vec3>,
    val normals: List<Vec3>,
    val columnAnglesDeg: List<Float>,
    val edgeWrapDepthMeters: Float,
) {
    val columns: Int get() = centerline.size
}

/**
 * Pure spatial math for the XREAL Aura IMAX Cinema Engine.
 *
 * The viewer sits at the origin of the canonical frame (+X right, +Y up,
 * +Z forward, meters). The screen center sits at `(0, 0, seatDistance)` and a
 * curved screen wraps around the viewer on a cylinder of radius
 * `R = width / arcAngle`, with the cylinder center behind the screen plane.
 * Every result honors the 70° diagonal FOV (61.4° × 40.7° horizontal/vertical)
 * and the 54° × 34° central comfort cone.
 */
object CurvedScreenCalculator {
    const val MIN_VIRTUAL_DIAGONAL_INCHES: Float = 100f
    const val MAX_VIRTUAL_DIAGONAL_INCHES: Float = 320f
    const val MIN_CURVATURE_DEG: Float = 0f
    const val MAX_CURVATURE_DEG: Float = 55f
    const val MIN_SEAT_DISTANCE_METERS: Float = 1.5f
    const val MAX_SEAT_DISTANCE_METERS: Float = 4.5f
    const val DEFAULT_SEGMENTS: Int = 32
    const val MIN_SEGMENTS: Int = 8
    const val MAX_SEGMENTS: Int = 64
    const val INCH_TO_METERS: Float = 0.0254f
    const val EYE_SEPARATION_METERS: Float = 0.064f
    const val COMFORT_FOV_FRACTION: Float = 0.92f
    const val STEREO_CONVERGENCE_RATIO: Float = 0.92f
    const val SUBTITLE_ANGULAR_HEIGHT_DEG: Float = 1.6f
    const val SUBTITLE_ELEVATION_LIMIT_DEG: Float = 15f

    private const val MIN_CURVE_RAD: Float = 0.0005f

    fun clampVirtualDiagonalInches(value: Float): Float =
        if (value.isNaN()) {
            MIN_VIRTUAL_DIAGONAL_INCHES
        } else {
            value.coerceIn(MIN_VIRTUAL_DIAGONAL_INCHES, MAX_VIRTUAL_DIAGONAL_INCHES)
        }

    fun clampCurvatureDeg(value: Float): Float =
        if (value.isNaN()) {
            MIN_CURVATURE_DEG
        } else {
            value.coerceIn(MIN_CURVATURE_DEG, MAX_CURVATURE_DEG)
        }

    fun clampSeatDistanceMeters(value: Float): Float =
        if (value.isNaN()) {
            MIN_SEAT_DISTANCE_METERS
        } else {
            value.coerceIn(MIN_SEAT_DISTANCE_METERS, MAX_SEAT_DISTANCE_METERS)
        }

    fun clampSegments(segments: Int): Int = segments.coerceIn(MIN_SEGMENTS, MAX_SEGMENTS)

    /** Even segment count (16..48) that grows with cylinder curvature. */
    fun segmentsForCurvature(curvatureDeg: Float): Int {
        val curve = clampCurvatureDeg(curvatureDeg)
        val raw = 16f + (curve / MAX_CURVATURE_DEG) * 32f
        val even = (raw / 2f).roundToInt() * 2
        return even.coerceIn(16, 48)
    }

    /**
     * Solves physical canvas width/height from a virtual diagonal in inches.
     * The diagonal describes the per-eye image size; stereo formats duplicate
     * the 16:9 per-eye image along their packing axis (2× width for SBS, 2×
     * height for OU).
     */
    fun screenDimensionsMeters(
        virtualDiagonalInches: Float,
        aspectRatio: CinemaAspectRatio,
    ): ScreenDimensions {
        val diagonalMeters = clampVirtualDiagonalInches(virtualDiagonalInches) * INCH_TO_METERS
        val perEyeAspect = aspectRatio.perEyeAspect
        val perEyeHeight = diagonalMeters / sqrt(1f + perEyeAspect * perEyeAspect)
        val perEyeWidth = perEyeHeight * perEyeAspect
        val packing = aspectRatio.stereoLayout
        return ScreenDimensions(
            widthMeters = perEyeWidth * packing.horizontalPacking,
            heightMeters = perEyeHeight * packing.verticalPacking,
            diagonalMeters = diagonalMeters,
            aspectRatio = aspectRatio,
        )
    }

    /** Width/height visible to one eye (half the canvas for SBS, half height for OU). */
    fun perEyeDimensions(dimensions: ScreenDimensions): ScreenDimensions {
        val packing = dimensions.aspectRatio.stereoLayout
        val perEyeDiagonal = dimensions.diagonalMeters
        return ScreenDimensions(
            widthMeters = dimensions.widthMeters / packing.horizontalPacking,
            heightMeters = dimensions.heightMeters / packing.verticalPacking,
            diagonalMeters = perEyeDiagonal,
            aspectRatio = dimensions.aspectRatio,
        )
    }

    /**
     * Per-eye effective bend: SBS splits the cylinder arc across two viewports,
     * so each eye only sees half the total sweep.
     */
    fun perEyeCurvatureDeg(curvatureDeg: Float, aspectRatio: CinemaAspectRatio): Float {
        val packing = aspectRatio.stereoLayout.horizontalPacking.coerceAtLeast(1)
        return clampCurvatureDeg(curvatureDeg) / packing
    }

    /** Cylinder radius for a given arc length (screen width) and bend angle. */
    fun arcRadiusMeters(widthMeters: Float, curvatureDeg: Float): Float {
        val theta = Math.toRadians(clampCurvatureDeg(curvatureDeg).toDouble()).toFloat()
        if (theta < MIN_CURVE_RAD || widthMeters <= 0f) return 0f
        return widthMeters / theta
    }

    /**
     * Point on the curved screen centerline at normalized arc coordinate
     * [u] in `[-0.5, 0.5]` (left edge to right edge).
     */
    fun pointOnScreen(
        u: Float,
        widthMeters: Float,
        curvatureDeg: Float,
        seatDistanceMeters: Float,
    ): Vec3 {
        val safeU = if (u.isNaN()) 0f else u.coerceIn(-0.5f, 0.5f)
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val theta = Math.toRadians(clampCurvatureDeg(curvatureDeg).toDouble()).toFloat()
        if (theta < MIN_CURVE_RAD || widthMeters <= 0f) {
            return Vec3(safeU * widthMeters, 0f, seat)
        }
        val radius = widthMeters / theta
        val phi = safeU * theta
        return Vec3(
            x = radius * sin(phi),
            y = 0f,
            z = (seat - radius) + radius * cos(phi),
        )
    }

    /** Builds the curved cylinder screen mesh: centerline, top/bottom edges and normals. */
    fun cylinderMesh(
        widthMeters: Float,
        heightMeters: Float,
        curvatureDeg: Float,
        seatDistanceMeters: Float,
        segments: Int = segmentsForCurvature(curvatureDeg),
    ): CylinderScreenMesh {
        val segs = clampSegments(segments)
        val width = max(widthMeters, 0.1f)
        val height = max(heightMeters, 0.1f)
        val curve = clampCurvatureDeg(curvatureDeg)
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val theta = Math.toRadians(curve.toDouble()).toFloat()
        val curved = theta >= MIN_CURVE_RAD
        val radius = if (curved) width / theta else 0f
        val halfHeight = height / 2f

        val centerline = ArrayList<Vec3>(segs + 1)
        val topEdge = ArrayList<Vec3>(segs + 1)
        val bottomEdge = ArrayList<Vec3>(segs + 1)
        val normals = ArrayList<Vec3>(segs + 1)
        val angles = ArrayList<Float>(segs + 1)

        for (i in 0..segs) {
            val t = i.toFloat() / segs.toFloat()
            val angle = -theta / 2f + theta * t
            val x: Float
            val z: Float
            if (curved) {
                x = radius * sin(angle)
                z = (seat - radius) + radius * cos(angle)
            } else {
                x = -width / 2f + width * t
                z = seat
            }
            centerline += Vec3(x, 0f, z)
            topEdge += Vec3(x, halfHeight, z)
            bottomEdge += Vec3(x, -halfHeight, z)
            normals += if (curved) {
                Vec3(-sin(angle), 0f, -cos(angle)).normalized()
            } else {
                Vec3(0f, 0f, -1f)
            }
            angles += Math.toDegrees(angle.toDouble()).toFloat()
        }

        val wrapDepth = if (curved) radius * (1f - cos(theta / 2f)) else 0f
        return CylinderScreenMesh(
            segments = segs,
            curvatureDeg = curve,
            arcRadiusMeters = radius,
            arcLengthMeters = width,
            centerline = centerline,
            topEdge = topEdge,
            bottomEdge = bottomEdge,
            normals = normals,
            columnAnglesDeg = angles,
            edgeWrapDepthMeters = wrapDepth,
        )
    }

    /** Angular horizontal, vertical and diagonal spans in degrees from the seat. */
    fun angularSpans(
        widthMeters: Float,
        heightMeters: Float,
        curvatureDeg: Float,
        seatDistanceMeters: Float,
    ): AngularSpans {
        val width = if (widthMeters.isNaN()) 0f else widthMeters.coerceAtLeast(0f)
        val height = if (heightMeters.isNaN()) 0f else heightMeters.coerceAtLeast(0f)
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val left = pointOnScreen(-0.5f, width, curvatureDeg, seat)
        val right = pointOnScreen(0.5f, width, curvatureDeg, seat)
        val horizontal = Math.toDegrees(
            atan2(right.x.toDouble(), right.z.toDouble()) - atan2(left.x.toDouble(), left.z.toDouble()),
        ).toFloat().coerceAtLeast(0f)
        val vertical = Math.toDegrees(2.0 * atan((height / 2f / seat).toDouble())).toFloat()
        val halfH = Math.toRadians(horizontal / 2.0)
        val halfV = Math.toRadians(vertical / 2.0)
        val tanH = tan(halfH)
        val tanV = tan(halfV)
        val diagonal = Math.toDegrees(2.0 * atan(sqrt(tanH * tanH + tanV * tanV))).toFloat()
        return AngularSpans(
            horizontalDeg = horizontal,
            verticalDeg = vertical,
            diagonalDeg = diagonal,
        )
    }

    /**
     * Minimum seat distance (within the 1.5–4.5 m comfort range) where the
     * screen fits inside XREAL Aura's 70° FOV scaled by [fovFraction].
     */
    fun recommendedSeatDistanceMeters(
        virtualDiagonalInches: Float,
        aspectRatio: CinemaAspectRatio,
        curvatureDeg: Float,
        fovFraction: Float = COMFORT_FOV_FRACTION,
        minSeatMeters: Float = MIN_SEAT_DISTANCE_METERS,
        maxSeatMeters: Float = MAX_SEAT_DISTANCE_METERS,
    ): Float {
        val safeFraction = if (fovFraction.isNaN()) COMFORT_FOV_FRACTION else fovFraction.coerceIn(0.5f, 1f)
        val eye = perEyeDimensions(screenDimensionsMeters(virtualDiagonalInches, aspectRatio))
        val curve = perEyeCurvatureDeg(curvatureDeg, aspectRatio)
        val lowBound = if (minSeatMeters.isNaN()) {
            MIN_SEAT_DISTANCE_METERS
        } else {
            minSeatMeters.coerceIn(MIN_SEAT_DISTANCE_METERS, MAX_SEAT_DISTANCE_METERS)
        }
        val highBound = if (maxSeatMeters.isNaN()) {
            MAX_SEAT_DISTANCE_METERS
        } else {
            maxSeatMeters.coerceIn(lowBound, MAX_SEAT_DISTANCE_METERS)
        }
        fun fitsAt(distance: Float): Boolean {
            val spans = angularSpans(eye.widthMeters, eye.heightMeters, curve, distance)
            return spans.horizontalDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG * safeFraction &&
                spans.verticalDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG * safeFraction &&
                spans.diagonalDeg <= AuraHardwareProfile.FOV_DIAGONAL_DEG * safeFraction
        }
        if (fitsAt(lowBound)) return lowBound
        if (!fitsAt(highBound)) return highBound
        var low = lowBound
        var high = highBound
        repeat(28) {
            val mid = (low + high) / 2f
            if (fitsAt(mid)) high = mid else low = mid
        }
        return high
    }

    /** Largest virtual diagonal (100–320") that fits at the given seat distance. */
    fun maxVirtualDiagonalForSeat(
        seatDistanceMeters: Float,
        aspectRatio: CinemaAspectRatio,
        curvatureDeg: Float,
        fovFraction: Float = COMFORT_FOV_FRACTION,
    ): Float {
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val curve = perEyeCurvatureDeg(curvatureDeg, aspectRatio)
        val safeFraction = if (fovFraction.isNaN()) COMFORT_FOV_FRACTION else fovFraction.coerceIn(0.5f, 1f)
        fun fitsAt(inches: Float): Boolean {
            val eye = perEyeDimensions(screenDimensionsMeters(inches, aspectRatio))
            val spans = angularSpans(eye.widthMeters, eye.heightMeters, curve, seat)
            return spans.horizontalDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG * safeFraction &&
                spans.verticalDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG * safeFraction &&
                spans.diagonalDeg <= AuraHardwareProfile.FOV_DIAGONAL_DEG * safeFraction
        }
        if (fitsAt(MAX_VIRTUAL_DIAGONAL_INCHES)) return MAX_VIRTUAL_DIAGONAL_INCHES
        if (!fitsAt(MIN_VIRTUAL_DIAGONAL_INCHES)) return MIN_VIRTUAL_DIAGONAL_INCHES
        var low = MIN_VIRTUAL_DIAGONAL_INCHES
        var high = MAX_VIRTUAL_DIAGONAL_INCHES
        repeat(24) {
            val mid = (low + high) / 2f
            if (fitsAt(mid)) low = mid else high = mid
        }
        return low
    }

    /**
     * Per-eye horizontal image shift on the screen (meters) required to move
     * stereo convergence to [convergenceDistanceMeters]. Positive values are
     * uncrossed parallax, negative values converge in front of the screen.
     */
    fun stereoConvergenceOffsetMeters(
        seatDistanceMeters: Float,
        convergenceDistanceMeters: Float = seatDistanceMeters * STEREO_CONVERGENCE_RATIO,
        eyeSeparationMeters: Float = EYE_SEPARATION_METERS,
    ): Float {
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val convergence = if (convergenceDistanceMeters.isNaN()) {
            seat
        } else {
            convergenceDistanceMeters.coerceIn(0.5f, 12f)
        }
        val separation = if (eyeSeparationMeters.isNaN()) {
            EYE_SEPARATION_METERS
        } else {
            eyeSeparationMeters.coerceIn(0.04f, 0.08f)
        }
        val raw = (separation / 2f) * (1f - seat / convergence)
        return if (raw.isNaN()) 0f else raw.coerceIn(-0.02f, 0.02f)
    }

    /** Floating comfort-cone subtitle depth placement in front of the screen. */
    fun subtitlePlacement(
        geometry: CinemaScreenGeometry,
        enabled: Boolean = true,
    ): SubtitlePlacement {
        val seat = clampSeatDistanceMeters(geometry.seatDistanceMeters)
        val height = if (geometry.heightMeters.isNaN()) 1.4f else geometry.heightMeters.coerceAtLeast(0.1f)
        val floatOffset = (height * 0.14f + 0.10f).coerceIn(0.18f, 0.48f)
        val subtitleDistance = (seat - floatOffset).coerceAtLeast(1.0f)
        val depthPop = (seat - subtitleDistance).coerceAtLeast(0f)
        val halfHeightDeg = Math.toDegrees(atan((height / 2f / seat).toDouble())).toFloat()
        val elevationMagnitude = (halfHeightDeg * 0.62f)
            .coerceAtLeast(3f)
            .coerceAtMost(SUBTITLE_ELEVATION_LIMIT_DEG)
        val elevation = -elevationMagnitude
        val inComfortCone = abs(elevation) <= AuraHardwareProfile.COMFORT_CONE_V_DEG / 2f
        return SubtitlePlacement(
            enabled = enabled,
            distanceMeters = subtitleDistance,
            depthPopMeters = depthPop,
            elevationDeg = elevation,
            azimuthDeg = 0f,
            angularHeightDeg = SUBTITLE_ANGULAR_HEIGHT_DEG,
            inComfortCone = inComfortCone,
            isFloating = enabled && depthPop > 0f && subtitleDistance < seat,
        )
    }

    /** Solves the complete screen geometry, FOV fit, stereo convergence and subtitle layout. */
    fun computeGeometry(
        aspectRatio: CinemaAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
        virtualDiagonalInches: Float = 140f,
        curvatureDeg: Float = 42f,
        seatDistanceMeters: Float = 3.2f,
        segments: Int = segmentsForCurvature(curvatureDeg),
    ): CinemaScreenGeometry {
        val inches = clampVirtualDiagonalInches(virtualDiagonalInches)
        val curve = clampCurvatureDeg(curvatureDeg)
        val seat = clampSeatDistanceMeters(seatDistanceMeters)
        val dimensions = screenDimensionsMeters(inches, aspectRatio)
        val mesh = cylinderMesh(
            widthMeters = dimensions.widthMeters,
            heightMeters = dimensions.heightMeters,
            curvatureDeg = curve,
            seatDistanceMeters = seat,
            segments = segments,
        )
        val eye = perEyeDimensions(dimensions)
        val eyeCurve = perEyeCurvatureDeg(curve, aspectRatio)
        val spans = angularSpans(eye.widthMeters, eye.heightMeters, eyeCurve, seat)
        val fitsFov = spans.horizontalDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG &&
            spans.verticalDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG &&
            spans.diagonalDeg <= AuraHardwareProfile.FOV_DIAGONAL_DEG
        val fitsComfort = spans.horizontalDeg <= AuraHardwareProfile.COMFORT_CONE_H_DEG &&
            spans.verticalDeg <= AuraHardwareProfile.COMFORT_CONE_V_DEG
        val recommendedSeat = recommendedSeatDistanceMeters(
            virtualDiagonalInches = inches,
            aspectRatio = aspectRatio,
            curvatureDeg = curve,
        )
        val convergenceDistance = if (aspectRatio.isStereo3d) {
            seat * STEREO_CONVERGENCE_RATIO
        } else {
            seat
        }
        val convergenceOffset = if (aspectRatio.isStereo3d) {
            stereoConvergenceOffsetMeters(seat, convergenceDistance)
        } else {
            0f
        }
        return CinemaScreenGeometry(
            aspectRatio = aspectRatio,
            stereoLayout = aspectRatio.stereoLayout,
            segments = mesh.segments,
            curvatureDeg = curve,
            seatDistanceMeters = seat,
            virtualDiagonalInches = inches,
            widthMeters = dimensions.widthMeters,
            heightMeters = dimensions.heightMeters,
            arcRadiusMeters = mesh.arcRadiusMeters,
            arcLengthMeters = dimensions.widthMeters,
            arcSpanDeg = curve,
            angularSpanDeg = spans.horizontalDeg,
            verticalSpanDeg = spans.verticalDeg,
            angularDiagonalDeg = spans.diagonalDeg,
            screenCenter = Vec3(0f, 0f, seat),
            screenCenterDistanceMeters = seat,
            leftEdge = mesh.centerline.first(),
            rightEdge = mesh.centerline.last(),
            vertices = mesh.centerline,
            topVertices = mesh.topEdge,
            bottomVertices = mesh.bottomEdge,
            normals = mesh.normals,
            stereoConvergenceOffsetMeters = convergenceOffset,
            convergenceDistanceMeters = convergenceDistance,
            eyeSeparationMeters = EYE_SEPARATION_METERS,
            fitsFov = fitsFov,
            fitsComfortCone = fitsComfort,
            fitsSeventyDegreeFov = spans.diagonalDeg <= AuraHardwareProfile.FOV_DIAGONAL_DEG,
            horizontalFovFill = spans.horizontalDeg / AuraHardwareProfile.FOV_HORIZONTAL_DEG,
            verticalFovFill = spans.verticalDeg / AuraHardwareProfile.FOV_VERTICAL_DEG,
            diagonalFovFill = spans.diagonalDeg / AuraHardwareProfile.FOV_DIAGONAL_DEG,
            recommendedSeatDistanceMeters = recommendedSeat,
            edgeWrapDepthMeters = mesh.edgeWrapDepthMeters,
        )
    }
}

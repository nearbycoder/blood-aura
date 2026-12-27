package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// ── Normalized crop + pixel projection ──────────────────────────────────────

/**
 * A normalised `0..1` UV crop region on the main 16:9 / 21:9 game surface.
 * Coordinates use top-left origin: [left]..[right] horizontally and
 * [top]..[bottom] vertically.
 */
data class NormalizedCropRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    /** Clamps the crop into `0..1` while guaranteeing a minimum span. */
    fun normalized(): NormalizedCropRect {
        val l = left.clampFinite(0.25f, 0f, 1f)
        val t = top.clampFinite(0.25f, 0f, 1f)
        val r = right.clampFinite(0.75f, 0f, 1f)
        val b = bottom.clampFinite(0.75f, 0f, 1f)

        var nl = l
        var nr = r
        if (nr - nl < MIN_SPAN) {
            nr = (nl + MIN_SPAN).coerceAtMost(1f)
            nl = (nr - MIN_SPAN).coerceAtLeast(0f)
        }
        var nt = t
        var nb = b
        if (nb - nt < MIN_SPAN) {
            nb = (nt + MIN_SPAN).coerceAtMost(1f)
            nt = (nb - MIN_SPAN).coerceAtLeast(0f)
        }
        return NormalizedCropRect(nl, nt, nr, nb)
    }

    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerU: Float get() = (left + right) * 0.5f
    val centerV: Float get() = (top + bottom) * 0.5f
    val area: Float get() = width * height

    /** True when the point lies inside the (un-normalised) crop rectangle. */
    fun contains(u: Float, v: Float): Boolean =
        u >= left && u <= right && v >= top && v <= bottom

    /** Pixel aspect ratio of the crop on a surface of the given size. */
    fun pixelAspectRatio(surfaceWidth: Int, surfaceHeight: Int): Float {
        val sw = surfaceWidth.coerceAtLeast(1).toFloat()
        val sh = surfaceHeight.coerceAtLeast(1).toFloat()
        val pixelWidth = width * sw
        val pixelHeight = height * sh
        if (pixelWidth <= 0.0001f || pixelHeight <= 0.0001f) return 1f
        return (pixelWidth / pixelHeight).coerceIn(0.25f, 4f)
    }

    companion object {
        const val MIN_SPAN: Float = 0.01f

        fun full(): NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
    }
}

/** Integer source-surface crop rectangle (right/bottom are exclusive). */
data class SourcePixelRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val area: Int get() = width * height

    fun containsPixel(x: Int, y: Int): Boolean =
        x >= left && x < right && y >= top && y < bottom
}

/**
 * Projects a normalised UV crop onto the source game surface in pixels.
 * Safe for arbitrary 16:9 / 21:9 / handheld surface sizes.
 */
fun NormalizedCropRect.computeSourcePixelRect(surfaceWidth: Int, surfaceHeight: Int): SourcePixelRect {
    val sw = surfaceWidth.coerceAtLeast(1)
    val sh = surfaceHeight.coerceAtLeast(1)
    val n = normalized()
    val left = (n.left * sw).roundToInt().coerceIn(0, sw - 1)
    val right = (n.right * sw).roundToInt().coerceIn(left + 1, sw)
    val top = (n.top * sh).roundToInt().coerceIn(0, sh - 1)
    val bottom = (n.bottom * sh).roundToInt().coerceIn(top + 1, sh)
    return SourcePixelRect(
        left = left,
        top = top,
        width = right - left,
        height = bottom - top,
    )
}

// ── Mask shapes + geometry ──────────────────────────────────────────────────

enum class MinimapMaskShape(
    val wire: String,
    val label: String,
    val polygonSides: Int,
    val defaultCornerRadiusFraction: Float,
) {
    CIRCULAR("circular", "Circular", 0, 0.5f),
    OCTAGONAL("octagonal", "Octagonal", 8, 0.29f),
    ROUNDED_RECT("rounded_rect", "Rounded Rectangle", 4, 0.14f),
    ;

    companion object {
        fun fromWire(raw: String?): MinimapMaskShape? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** One vertex in normalised panel space (`-1..1` on both axes). */
data class MaskVertex(val x: Float, val y: Float)

/** Geometry parameters used to render the hologram mask and border rim. */
data class MaskGeometry(
    val shape: MinimapMaskShape,
    val polygonSides: Int,
    val cornerRadiusFraction: Float,
    val edgeInsetFraction: Float,
    val edgeSoftness: Float,
    val hologramBorderFraction: Float,
    val cutoutThreshold: Float,
    val vertices: List<MaskVertex>,
) {
    val vertexCount: Int get() = vertices.size
}

private const val CIRCLE_SEGMENTS = 32
private const val ROUNDED_CORNER_SEGMENTS = 4
private const val OCTAGON_APOTHEM = 0.9238795f // cos(PI / 8)

fun computeMaskGeometry(
    shape: MinimapMaskShape,
    cornerRadiusFraction: Float = shape.defaultCornerRadiusFraction,
    edgeInsetFraction: Float = 0.012f,
    edgeSoftness: Float = 0.018f,
    hologramBorderFraction: Float = 0.03f,
    cutoutThreshold: Float = 0.14f,
): MaskGeometry {
    val radius = cornerRadiusFraction.clampFinite(shape.defaultCornerRadiusFraction, 0f, 0.5f)
    val inset = edgeInsetFraction.clampFinite(0.012f, 0f, 0.2f)
    val soft = edgeSoftness.clampFinite(0.018f, 0.001f, 0.25f)
    val border = hologramBorderFraction.clampFinite(0.03f, 0f, 0.25f)
    val cutout = cutoutThreshold.clampFinite(0.14f, 0f, 0.95f)
    val scale = 1f - inset
    val vertices = when (shape) {
        MinimapMaskShape.CIRCULAR -> List(CIRCLE_SEGMENTS) { i ->
            val angle = 2.0 * PI * i / CIRCLE_SEGMENTS
            MaskVertex(
                x = (cos(angle) * scale).toFloat(),
                y = (sin(angle) * scale).toFloat(),
            )
        }
        MinimapMaskShape.OCTAGONAL -> List(8) { i ->
            val angle = (2.0 * PI * i / 8.0) + PI / 8.0
            MaskVertex(
                x = (cos(angle) * scale).toFloat(),
                y = (sin(angle) * scale).toFloat(),
            )
        }
        MinimapMaskShape.ROUNDED_RECT -> buildRoundedRectVertices(radius, scale)
    }
    return MaskGeometry(
        shape = shape,
        polygonSides = shape.polygonSides,
        cornerRadiusFraction = radius,
        edgeInsetFraction = inset,
        edgeSoftness = soft,
        hologramBorderFraction = border,
        cutoutThreshold = cutout,
        vertices = vertices,
    )
}

private fun buildRoundedRectVertices(cornerRadiusFraction: Float, scale: Float): List<MaskVertex> {
    val r = (cornerRadiusFraction.coerceIn(0f, 0.5f) * 2f).coerceAtMost(1f)
    val pts = ArrayList<MaskVertex>(4 * (ROUNDED_CORNER_SEGMENTS + 1))
    fun arc(cx: Float, cy: Float, startDeg: Float, endDeg: Float) {
        for (i in 0..ROUNDED_CORNER_SEGMENTS) {
            val t = i.toFloat() / ROUNDED_CORNER_SEGMENTS
            val angle = Math.toRadians((startDeg + (endDeg - startDeg) * t).toDouble())
            pts += MaskVertex(
                x = ((cx + cos(angle).toFloat() * r) * scale).coerceIn(-1f, 1f),
                y = ((cy + sin(angle).toFloat() * r) * scale).coerceIn(-1f, 1f),
            )
        }
    }
    arc(1f - r, -1f + r, -90f, 0f)
    arc(1f - r, 1f - r, 0f, 90f)
    arc(-1f + r, 1f - r, 90f, 180f)
    arc(-1f + r, -1f + r, 180f, 270f)
    return pts
}

/** Point-in-mask test in normalised panel space (`-1..1`, y down). */
fun MaskGeometry.containsPoint(x: Float, y: Float): Boolean {
    val scale = 1f - edgeInsetFraction
    if (abs(x) > scale || abs(y) > scale) return false
    return when (shape) {
        MinimapMaskShape.CIRCULAR -> (x * x + y * y) <= (scale * scale + 0.0001f)
        MinimapMaskShape.OCTAGONAL -> {
            val limit = OCTAGON_APOTHEM * scale
            max(abs(x), abs(y)) <= limit + 0.0001f &&
                (abs(x) + abs(y)) <= (limit * 1.4142135f) + 0.0001f
        }
        MinimapMaskShape.ROUNDED_RECT -> {
            val r = (cornerRadiusFraction.coerceIn(0f, 0.5f) * 2f).coerceAtMost(scale)
            val dx = abs(x) - (scale - r)
            val dy = abs(y) - (scale - r)
            when {
                dx <= 0f || dy <= 0f -> true
                else -> (dx * dx + dy * dy) <= (r * r + 0.0001f)
            }
        }
    }
}

// ── Additive-optics dark-background cutout ──────────────────────────────────

/**
 * On the X Prism additive waveguide black is transparent. The cutout treats
 * near-black pixels as fully transparent, keeps luminous HUD elements opaque,
 * and smoothly feathers the threshold band so opaque minimap frames melt into
 * floating holograms.
 */
object AdditiveCutout {
    const val DEFAULT_DARK_THRESHOLD: Float = 0.14f
    const val DEFAULT_SOFTNESS: Float = 0.08f

    /** Rec.709 relative luminance from linear 0..1 channels. */
    fun luminance(red: Float, green: Float, blue: Float): Float {
        val r = red.clampFinite(0f, 0f, 1f)
        val g = green.clampFinite(0f, 0f, 1f)
        val b = blue.clampFinite(0f, 0f, 1f)
        return (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
    }

    /** Rec.709 luminance from packed 0xAARRGGBB. */
    fun luminance(argb: Long): Float {
        val r = ((argb shr 16) and 0xFFL).toFloat() / 255f
        val g = ((argb shr 8) and 0xFFL).toFloat() / 255f
        val b = (argb and 0xFFL).toFloat() / 255f
        return luminance(r, g, b)
    }

    /**
     * Cutout alpha `0..1` with smoothstep feathering:
     * `<= threshold` is cut out, `>= threshold + softness` is solid.
     */
    fun coverage(
        luminance: Float,
        darkThreshold: Float = DEFAULT_DARK_THRESHOLD,
        softness: Float = DEFAULT_SOFTNESS,
    ): Float {
        val l = luminance.clampFinite(0f, 0f, 1f)
        val t = darkThreshold.clampFinite(DEFAULT_DARK_THRESHOLD, 0f, 0.95f)
        val s = softness.clampFinite(DEFAULT_SOFTNESS, 0.001f, 0.5f)
        if (l <= t) return 0f
        if (l >= t + s) return 1f
        val x = (l - t) / s
        return x * x * (3f - 2f * x)
    }

    /** Applies [coverage] to every luminance sample in the crop. */
    fun applyTo(
        luminances: FloatArray,
        darkThreshold: Float = DEFAULT_DARK_THRESHOLD,
        softness: Float = DEFAULT_SOFTNESS,
        out: FloatArray = FloatArray(luminances.size),
    ): FloatArray {
        for (i in luminances.indices) {
            out[i] = coverage(luminances[i], darkThreshold, softness)
        }
        return out
    }

    /** True when the pixel is fully transparent after the dark-frame cutout. */
    fun isCutOut(
        luminance: Float,
        darkThreshold: Float = DEFAULT_DARK_THRESHOLD,
        softness: Float = DEFAULT_SOFTNESS,
    ): Boolean = coverage(luminance, darkThreshold, softness) <= 0.001f
}

// ── HUD region presets ──────────────────────────────────────────────────────

enum class MinimapPreset(
    val wire: String,
    val label: String,
    val gameExamples: String,
    val defaultCrop: NormalizedCropRect,
    val maskShape: MinimapMaskShape,
    val accentArgb: Long,
    val defaultAngularHeightDegrees: Float,
) {
    TOP_LEFT_FPS_RADAR(
        wire = "top_left_fps_radar",
        label = "FPS Radar",
        gameExamples = "CS2 · Valorant · CoD",
        defaultCrop = NormalizedCropRect(0.008f, 0.018f, 0.222f, 0.372f),
        maskShape = MinimapMaskShape.CIRCULAR,
        accentArgb = 0xFF38BDF8L,
        defaultAngularHeightDegrees = 12.5f,
    ),
    BOTTOM_LEFT_OPEN_WORLD(
        wire = "bottom_left_open_world",
        label = "Open-World Minimap",
        gameExamples = "GTA · Cyberpunk · Elden Ring",
        defaultCrop = NormalizedCropRect(0.012f, 0.705f, 0.238f, 0.992f),
        maskShape = MinimapMaskShape.ROUNDED_RECT,
        accentArgb = 0xFF34D399L,
        defaultAngularHeightDegrees = 11.5f,
    ),
    BOTTOM_RIGHT_MOBA(
        wire = "bottom_right_moba",
        label = "MOBA Minimap",
        gameExamples = "LoL · Dota 2",
        defaultCrop = NormalizedCropRect(0.778f, 0.705f, 0.992f, 0.992f),
        maskShape = MinimapMaskShape.OCTAGONAL,
        accentArgb = 0xFFF5B942L,
        defaultAngularHeightDegrees = 12.0f,
    ),
    TOP_RIGHT_BR_MAP(
        wire = "top_right_br_map",
        label = "Battle Royale Map",
        gameExamples = "Apex · Fortnite · Warzone",
        defaultCrop = NormalizedCropRect(0.778f, 0.018f, 0.988f, 0.365f),
        maskShape = MinimapMaskShape.ROUNDED_RECT,
        accentArgb = 0xFFFF3B5CL,
        defaultAngularHeightDegrees = 11.5f,
    ),
    BOTTOM_CENTER_SPEEDO(
        wire = "bottom_center_speedo",
        label = "Speedometer",
        gameExamples = "Racing · Flight · Sim",
        defaultCrop = NormalizedCropRect(0.394f, 0.83f, 0.606f, 0.985f),
        maskShape = MinimapMaskShape.ROUNDED_RECT,
        accentArgb = 0xFFF8FAFCL,
        defaultAngularHeightDegrees = 8.5f,
    ),
    CUSTOM(
        wire = "custom",
        label = "Custom Crop",
        gameExamples = "Manual UV crop",
        defaultCrop = NormalizedCropRect(0.30f, 0.30f, 0.70f, 0.70f),
        maskShape = MinimapMaskShape.ROUNDED_RECT,
        accentArgb = 0xFFA78BFAL,
        defaultAngularHeightDegrees = 11.0f,
    ),
    ;

    val isCornerPreset: Boolean
        get() = this == TOP_LEFT_FPS_RADAR || this == BOTTOM_LEFT_OPEN_WORLD ||
            this == BOTTOM_RIGHT_MOBA || this == TOP_RIGHT_BR_MAP

    companion object {
        fun fromWire(raw: String?): MinimapPreset? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }

        fun forGameTitle(title: String): List<MinimapPreset> {
            val t = title.trim().lowercase()
            return when {
                t.contains("valorant") || t.contains("cs2") || t.contains("counter-strike") ||
                    t.contains("cod") || t.contains("call of duty") -> listOf(TOP_LEFT_FPS_RADAR, BOTTOM_CENTER_SPEEDO)
                t.contains("gta") || t.contains("cyberpunk") || t.contains("elden") ->
                    listOf(BOTTOM_LEFT_OPEN_WORLD, TOP_LEFT_FPS_RADAR)
                t.contains("lol") || t.contains("league") || t.contains("dota") ->
                    listOf(BOTTOM_RIGHT_MOBA, TOP_LEFT_FPS_RADAR)
                t.contains("apex") || t.contains("fortnite") || t.contains("warzone") ->
                    listOf(TOP_RIGHT_BR_MAP, TOP_LEFT_FPS_RADAR)
                t.contains("racing") || t.contains("forza") || t.contains("flight") ->
                    listOf(BOTTOM_CENTER_SPEEDO, TOP_LEFT_FPS_RADAR)
                else -> listOf(TOP_LEFT_FPS_RADAR, BOTTOM_LEFT_OPEN_WORLD)
            }
        }
    }
}

// ── Comfort-cone FOV placement solver ───────────────────────────────────────

/**
 * Resolved 6DoF panel placement inside Aura's comfort cone. Yaw/pitch are
 * degrees relative to the optical axis (positive yaw right, positive pitch up).
 */
data class ComfortZonePlacement(
    val yawDegrees: Float,
    val pitchDegrees: Float,
    val distanceMeters: Float,
    val angularWidthDegrees: Float,
    val angularHeightDegrees: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val withinComfortCone: Boolean,
    val withinFov: Boolean,
    val horizontalFovDegrees: Float = ComfortZonePlacementSolver.AURA_HORIZONTAL_FOV_DEGREES,
    val verticalFovDegrees: Float = ComfortZonePlacementSolver.AURA_VERTICAL_FOV_DEGREES,
) {
    val centerAngularDistanceDegrees: Float
        get() = sqrt(yawDegrees * yawDegrees + pitchDegrees * pitchDegrees)

    /** True when a gaze ray at (yaw, pitch) lands on this panel (+ padding). */
    fun containsGaze(yaw: Float, pitch: Float, paddingDegrees: Float = 1.0f): Boolean {
        val halfW = angularWidthDegrees * 0.5f + paddingDegrees
        val halfH = angularHeightDegrees * 0.5f + paddingDegrees
        return abs(yaw - yawDegrees) <= halfW && abs(pitch - pitchDegrees) <= halfH
    }
}

/**
 * Projects a crop's screen-space anchor (its UV centre) into Aura's
 * `61.4° × 40.7°` binocular FOV and straps it inside the comfortable
 * peripheral band so magnified HUD panels never float behind the user's head.
 */
object ComfortZonePlacementSolver {
    const val AURA_HORIZONTAL_FOV_DEGREES: Float = 61.4f
    const val AURA_VERTICAL_FOV_DEGREES: Float = 40.7f

    /** Fraction of the half-FOV that remains comfortably peripheral. */
    const val COMFORT_HORIZONTAL_FRACTION: Float = 0.72f
    const val COMFORT_VERTICAL_FRACTION: Float = 0.66f

    const val DEFAULT_DISTANCE_METERS: Float = 1.6f
    const val MIN_DISTANCE_METERS: Float = 0.8f
    const val MAX_DISTANCE_METERS: Float = 3.0f
    const val MIN_ANGULAR_HEIGHT_DEGREES: Float = 3f
    const val MAX_ANGULAR_HEIGHT_DEGREES: Float = 22f
    const val MAX_ANGULAR_WIDTH_DEGREES: Float = 30f

    val comfortHalfYawDegrees: Float
        get() = AURA_HORIZONTAL_FOV_DEGREES * 0.5f * COMFORT_HORIZONTAL_FRACTION
    val comfortHalfPitchDegrees: Float
        get() = AURA_VERTICAL_FOV_DEGREES * 0.5f * COMFORT_VERTICAL_FRACTION

    fun solve(
        crop: NormalizedCropRect,
        surfaceWidth: Int = 1920,
        surfaceHeight: Int = 1080,
        magnification: Float = 1f,
        baseAngularHeightDegrees: Float = 12f,
        distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    ): ComfortZonePlacement {
        val n = crop.normalized()
        val mag = magnification.clampFinite(1f, 0.5f, 2.5f)
        val distance = distanceMeters.clampFinite(
            DEFAULT_DISTANCE_METERS,
            MIN_DISTANCE_METERS,
            MAX_DISTANCE_METERS,
        )

        val yaw = ((n.centerU - 0.5f) * 2f * comfortHalfYawDegrees)
            .coerceIn(-comfortHalfYawDegrees, comfortHalfYawDegrees)
        val pitch = ((0.5f - n.centerV) * 2f * comfortHalfPitchDegrees)
            .coerceIn(-comfortHalfPitchDegrees, comfortHalfPitchDegrees)

        val aspect = n.pixelAspectRatio(surfaceWidth, surfaceHeight)
        var angularHeight = (baseAngularHeightDegrees.clampFinite(12f, MIN_ANGULAR_HEIGHT_DEGREES, MAX_ANGULAR_HEIGHT_DEGREES) * mag)
            .coerceIn(MIN_ANGULAR_HEIGHT_DEGREES, MAX_ANGULAR_HEIGHT_DEGREES)
        var angularWidth = angularHeight * aspect
        if (angularWidth > MAX_ANGULAR_WIDTH_DEGREES) {
            angularWidth = MAX_ANGULAR_WIDTH_DEGREES
            angularHeight = (angularWidth / aspect).coerceAtLeast(MIN_ANGULAR_HEIGHT_DEGREES)
        }

        val widthMeters = 2f * distance * tan(Math.toRadians(angularWidth * 0.5).toFloat())
        val heightMeters = 2f * distance * tan(Math.toRadians(angularHeight * 0.5).toFloat())

        val halfFovX = AURA_HORIZONTAL_FOV_DEGREES * 0.5f
        val halfFovY = AURA_VERTICAL_FOV_DEGREES * 0.5f
        val withinComfort = abs(yaw) <= comfortHalfYawDegrees + 0.001f &&
            abs(pitch) <= comfortHalfPitchDegrees + 0.001f
        val withinFov = abs(yaw) + angularWidth * 0.5f <= halfFovX + 0.001f &&
            abs(pitch) + angularHeight * 0.5f <= halfFovY + 0.001f

        return ComfortZonePlacement(
            yawDegrees = yaw,
            pitchDegrees = pitch,
            distanceMeters = distance,
            angularWidthDegrees = angularWidth,
            angularHeightDegrees = angularHeight,
            widthMeters = widthMeters,
            heightMeters = heightMeters,
            withinComfortCone = withinComfort && withinFov,
            withinFov = withinFov,
        )
    }

    /** Converts a normalised gaze UV sample into yaw/pitch degrees. */
    fun gazeYawDegrees(gazeU: Float): Float =
        (gazeU.clampFinite(0.5f, 0f, 1f) - 0.5f) * AURA_HORIZONTAL_FOV_DEGREES

    fun gazePitchDegrees(gazeV: Float): Float =
        (0.5f - gazeV.clampFinite(0.5f, 0f, 1f)) * AURA_VERTICAL_FOV_DEGREES
}

// ── Widget configuration + runtime state ────────────────────────────────────

/** Static configuration for one magnified HUD crop. */
data class MinimapCropWidget(
    val id: String,
    val preset: MinimapPreset = MinimapPreset.CUSTOM,
    val crop: NormalizedCropRect = preset.defaultCrop,
    val maskShape: MinimapMaskShape = preset.maskShape,
    val cornerRadiusFraction: Float = preset.maskShape.defaultCornerRadiusFraction,
    val baseMagnification: Float = 1.0f,
    val gazeMagnification: Float = 1.35f,
    val baseOpacity: Float = 0.58f,
    val gazeOpacity: Float = 0.95f,
    val darkCutoutThreshold: Float = AdditiveCutout.DEFAULT_DARK_THRESHOLD,
    val cutoutSoftness: Float = AdditiveCutout.DEFAULT_SOFTNESS,
    val hologramBorderFraction: Float = 0.03f,
    val baseAngularHeightDegrees: Float = preset.defaultAngularHeightDegrees,
    val distanceMeters: Float = ComfortZonePlacementSolver.DEFAULT_DISTANCE_METERS,
    val accentArgb: Long = preset.accentArgb,
    val label: String = preset.label,
    val enabled: Boolean = true,
) {
    fun normalized(): MinimapCropWidget {
        val baseMag = baseMagnification.clampFinite(1f, MIN_MAGNIFICATION, MAX_MAGNIFICATION)
        val gazeMag = gazeMagnification
            .clampFinite(GAZE_MAGNIFICATION, MIN_MAGNIFICATION, MAX_GAZE_MAGNIFICATION)
            .coerceAtLeast(baseMag)
        val baseOp = baseOpacity.clampFinite(0.58f, MIN_OPACITY, 1f)
        val gazeOp = gazeOpacity.clampFinite(0.95f, MIN_OPACITY, 1f).coerceAtLeast(baseOp)
        return copy(
            id = id.trim(),
            crop = crop.normalized(),
            cornerRadiusFraction = cornerRadiusFraction
                .clampFinite(maskShape.defaultCornerRadiusFraction, 0f, 0.5f),
            baseMagnification = baseMag,
            gazeMagnification = gazeMag,
            baseOpacity = baseOp,
            gazeOpacity = gazeOp,
            darkCutoutThreshold = darkCutoutThreshold.clampFinite(
                AdditiveCutout.DEFAULT_DARK_THRESHOLD,
                0f,
                0.95f,
            ),
            cutoutSoftness = cutoutSoftness.clampFinite(AdditiveCutout.DEFAULT_SOFTNESS, 0.001f, 0.5f),
            hologramBorderFraction = hologramBorderFraction.clampFinite(0.03f, 0f, 0.25f),
            baseAngularHeightDegrees = baseAngularHeightDegrees.clampFinite(
                preset.defaultAngularHeightDegrees,
                ComfortZonePlacementSolver.MIN_ANGULAR_HEIGHT_DEGREES,
                ComfortZonePlacementSolver.MAX_ANGULAR_HEIGHT_DEGREES,
            ),
            distanceMeters = distanceMeters.clampFinite(
                ComfortZonePlacementSolver.DEFAULT_DISTANCE_METERS,
                ComfortZonePlacementSolver.MIN_DISTANCE_METERS,
                ComfortZonePlacementSolver.MAX_DISTANCE_METERS,
            ),
            accentArgb = 0xFF000000L or (accentArgb and 0xFFFFFFL),
            label = label.ifBlank { preset.label },
        )
    }

    fun sourcePixelRect(surfaceWidth: Int, surfaceHeight: Int): SourcePixelRect =
        crop.computeSourcePixelRect(surfaceWidth, surfaceHeight)

    fun maskGeometry(): MaskGeometry = computeMaskGeometry(
        shape = maskShape,
        cornerRadiusFraction = cornerRadiusFraction,
        hologramBorderFraction = hologramBorderFraction,
        cutoutThreshold = darkCutoutThreshold,
    )

    companion object {
        const val MIN_MAGNIFICATION: Float = 0.5f
        const val MAX_MAGNIFICATION: Float = 2f
        const val GAZE_MAGNIFICATION: Float = 1.35f
        const val MAX_GAZE_MAGNIFICATION: Float = 2.5f
        const val MIN_OPACITY: Float = 0.05f
        const val DEFAULT_BASE_OPACITY: Float = 0.58f
        const val DEFAULT_GAZE_OPACITY: Float = 0.95f

        fun fromPreset(
            preset: MinimapPreset,
            id: String = preset.wire,
            crop: NormalizedCropRect = preset.defaultCrop,
        ): MinimapCropWidget = MinimapCropWidget(
            id = id,
            preset = preset,
            crop = crop,
            maskShape = preset.maskShape,
            accentArgb = preset.accentArgb,
            baseAngularHeightDegrees = preset.defaultAngularHeightDegrees,
        ).normalized()
    }
}

/** Resolved per-frame runtime for one magnified HUD widget. */
data class ActiveMinimapWidget(
    val config: MinimapCropWidget,
    val sourcePixelRect: SourcePixelRect,
    val maskGeometry: MaskGeometry,
    val placement: ComfortZonePlacement,
    val currentMagnification: Float,
    val currentOpacity: Float,
    val gazeBlend: Float,
    val gazeEngaged: Boolean,
) {
    val id: String get() = config.id
    val preset: MinimapPreset get() = config.preset
    val crop: NormalizedCropRect get() = config.crop
    val label: String get() = config.label
    val maskShape: MinimapMaskShape get() = config.maskShape
    val darkCutoutThreshold: Float get() = config.darkCutoutThreshold
    val cutoutSoftness: Float get() = config.cutoutSoftness
    val accentArgb: Long get() = config.accentArgb
    val panelWidthMeters: Float get() = placement.widthMeters
    val panelHeightMeters: Float get() = placement.heightMeters
}

/** Immutable snapshot exposed by [TacticalMinimapEngine.state]. */
data class MinimapMagnifierState(
    val activeWidgets: List<ActiveMinimapWidget> = emptyList(),
    val focusedWidgetId: String? = null,
    val gazeBlend: Float = 0f,
    val gazeGuardActive: Boolean = false,
    val enabled: Boolean = true,
    val surfaceWidth: Int = DEFAULT_SURFACE_WIDTH,
    val surfaceHeight: Int = DEFAULT_SURFACE_HEIGHT,
    val lastGazeU: Float? = null,
    val lastGazeV: Float? = null,
    val lastUpdatedAtMillis: Long? = null,
) {
    val widgetCount: Int get() = activeWidgets.size
    val hasActiveWidgets: Boolean get() = activeWidgets.isNotEmpty()
    val isAtCapacity: Boolean get() = activeWidgets.size >= MAX_WIDGETS
    val crosshairGuardActive: Boolean get() = gazeGuardActive
    val isHudVisible: Boolean get() = enabled && activeWidgets.isNotEmpty()

    val focusedWidget: ActiveMinimapWidget?
        get() = activeWidgets.firstOrNull { it.id == focusedWidgetId }

    val zoomedWidgets: List<ActiveMinimapWidget>
        get() = activeWidgets.filter { it.gazeBlend > 0.001f }

    fun widget(id: String): ActiveMinimapWidget? = activeWidgets.firstOrNull { it.id == id }

    fun widgetForPreset(preset: MinimapPreset): ActiveMinimapWidget? =
        activeWidgets.firstOrNull { it.preset == preset }

    companion object {
        const val MAX_WIDGETS: Int = 4
        const val DEFAULT_SURFACE_WIDTH: Int = 1920
        const val DEFAULT_SURFACE_HEIGHT: Int = 1080
    }
}

// ── Gaze hit-testing + crosshair guard ──────────────────────────────────────

/**
 * Resolves which peripheral panel the user is glancing at. A dead-zone around
 * the centre crosshair always wins so gunfights stay clutter-free.
 */
object GazeZoomResolver {
    const val CROSSHAIR_GUARD_HALF_YAW_DEGREES: Float = 2.6f
    const val CROSSHAIR_GUARD_HALF_PITCH_DEGREES: Float = 1.9f
    const val HIT_PADDING_DEGREES: Float = 1.0f

    fun isCrosshairGuardActive(gazeU: Float, gazeV: Float): Boolean {
        val yaw = abs(ComfortZonePlacementSolver.gazeYawDegrees(gazeU))
        val pitch = abs(ComfortZonePlacementSolver.gazePitchDegrees(gazeV))
        return yaw <= CROSSHAIR_GUARD_HALF_YAW_DEGREES &&
            pitch <= CROSSHAIR_GUARD_HALF_PITCH_DEGREES
    }

    fun resolveTarget(
        gazeU: Float,
        gazeV: Float,
        widgets: List<ActiveMinimapWidget>,
    ): ActiveMinimapWidget? {
        if (isCrosshairGuardActive(gazeU, gazeV)) return null
        val yaw = ComfortZonePlacementSolver.gazeYawDegrees(gazeU)
        val pitch = ComfortZonePlacementSolver.gazePitchDegrees(gazeV)
        return widgets
            .asSequence()
            .filter { it.config.enabled && it.placement.containsGaze(yaw, pitch, HIT_PADDING_DEGREES) }
            .minByOrNull {
                abs(it.placement.yawDegrees - yaw) + abs(it.placement.pitchDegrees - pitch)
            }
    }

    /** Gaze UV sample that lands dead-centre on a widget's panel. */
    fun gazeUvForWidget(widget: ActiveMinimapWidget): Pair<Float, Float> {
        val u = (widget.placement.yawDegrees / ComfortZonePlacementSolver.AURA_HORIZONTAL_FOV_DEGREES + 0.5f)
            .clampFinite(0.5f, 0f, 1f)
        val v = (0.5f - widget.placement.pitchDegrees / ComfortZonePlacementSolver.AURA_VERTICAL_FOV_DEGREES)
            .clampFinite(0.5f, 0f, 1f)
        return u to v
    }
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Tactical Minimap Magnifier & Peripheral Corner HUD Pinner engine.
 *
 * Extracts up to four normalised HUD crops from the 16:9 / 21:9 game surface,
 * pins them as magnified 6DoF holograms inside Aura's `61.4° × 40.7°` comfort
 * cone, and applies smooth gaze-zoom + additive dark-frame cutout.
 */
class TacticalMinimapEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialSurfaceWidth: Int = MinimapMagnifierState.DEFAULT_SURFACE_WIDTH,
    initialSurfaceHeight: Int = MinimapMagnifierState.DEFAULT_SURFACE_HEIGHT,
    initialEnabled: Boolean = true,
    initialWidgets: List<MinimapCropWidget> = emptyList(),
) {
    private var configs: MutableList<MinimapCropWidget> = mutableListOf()
    private val blends: MutableMap<String, Float> = mutableMapOf()
    private var currentGazeU: Float? = null
    private var currentGazeV: Float? = null

    private val _state = MutableStateFlow(
        MinimapMagnifierState(
            enabled = initialEnabled,
            surfaceWidth = initialSurfaceWidth.coerceAtLeast(1),
            surfaceHeight = initialSurfaceHeight.coerceAtLeast(1),
        ),
    )
    val state: StateFlow<MinimapMagnifierState> = _state

    val current: MinimapMagnifierState get() = _state.value

    init {
        initialWidgets.forEach { addWidget(it) }
        if (configs.isNotEmpty()) rebuild(lastUpdatedAt = null)
    }

    // ── Widget management ──────────────────────────────────────────────────

    /**
     * Adds a widget if the id is unique, non-blank and fewer than
     * [MinimapMagnifierState.MAX_WIDGETS] crops are configured.
     */
    fun addWidget(widget: MinimapCropWidget): Boolean {
        val normalized = widget.normalized()
        if (normalized.id.isBlank()) return false
        if (configs.size >= MinimapMagnifierState.MAX_WIDGETS) return false
        if (configs.any { it.id == normalized.id }) return false
        configs += normalized
        blends[normalized.id] = 0f
        rebuild(lastUpdatedAt = clock())
        return true
    }

    fun addPreset(preset: MinimapPreset, id: String = preset.wire): Boolean =
        addWidget(MinimapCropWidget.fromPreset(preset, id))

    /** Clears and loads presets, stopping at the 4-widget capacity. */
    fun configurePresets(presets: List<MinimapPreset>): Int {
        configs.clear()
        blends.clear()
        currentGazeU = null
        currentGazeV = null
        var added = 0
        for (preset in presets.distinct()) {
            if (configs.size >= MinimapMagnifierState.MAX_WIDGETS) break
            val widget = MinimapCropWidget.fromPreset(preset)
            if (configs.none { it.id == widget.id }) {
                configs += widget
                blends[widget.id] = 0f
                added++
            }
        }
        rebuild(lastUpdatedAt = clock())
        return added
    }

    fun updateWidget(id: String, transform: (MinimapCropWidget) -> MinimapCropWidget): Boolean {
        val index = configs.indexOfFirst { it.id == id }
        if (index < 0) return false
        val updated = transform(configs[index]).normalized()
        if (updated.id.isBlank() || (updated.id != id && configs.any { it.id == updated.id })) return false
        configs[index] = updated
        if (updated.id != id) {
            blends[updated.id] = blends.remove(id) ?: 0f
        }
        rebuild(lastUpdatedAt = clock())
        return true
    }

    fun setWidgetCrop(id: String, crop: NormalizedCropRect): Boolean =
        updateWidget(id) { it.copy(crop = crop) }

    fun setWidgetMaskShape(id: String, shape: MinimapMaskShape): Boolean =
        updateWidget(id) {
            it.copy(
                maskShape = shape,
                cornerRadiusFraction = shape.defaultCornerRadiusFraction,
            )
        }

    fun setDarkCutoutThreshold(id: String, threshold: Float): Boolean =
        updateWidget(id) { it.copy(darkCutoutThreshold = threshold) }

    fun setWidgetEnabled(id: String, enabled: Boolean): Boolean =
        updateWidget(id) { it.copy(enabled = enabled) }

    fun removeWidget(id: String): Boolean {
        val removed = configs.removeAll { it.id == id }
        if (!removed) return false
        blends.remove(id)
        rebuild(lastUpdatedAt = clock())
        return true
    }

    fun clearWidgets() {
        configs.clear()
        blends.clear()
        currentGazeU = null
        currentGazeV = null
        rebuild(lastUpdatedAt = clock())
    }

    fun setEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(enabled = enabled)
        rebuild(lastUpdatedAt = clock())
    }

    fun setSurfaceSize(width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        if (w == _state.value.surfaceWidth && h == _state.value.surfaceHeight) return
        _state.value = _state.value.copy(surfaceWidth = w, surfaceHeight = h)
        rebuild(lastUpdatedAt = clock())
    }

    // ── Gaze-zoom loop ─────────────────────────────────────────────────────

    /**
     * Feeds a normalised gaze sample (`0..1`, `0.5, 0.5` = crosshair) and
     * advances the exponential zoom blend by [deltaSeconds]. Glancing at a
     * pinned panel ramps toward `1.35x` + boosted opacity; looking back at the
     * crosshair guard smoothly shrinks it back to `1.0x`.
     */
    fun updateGaze(
        gazeU: Float,
        gazeV: Float,
        deltaSeconds: Float = 1f / 60f,
    ): MinimapMagnifierState {
        val u = gazeU.clampFinite(0.5f, 0f, 1f)
        val v = gazeV.clampFinite(0.5f, 0f, 1f)
        val dt = deltaSeconds.clampFinite(1f / 60f, 0f, 5f)
        currentGazeU = u
        currentGazeV = v
        advanceGaze(u, v, dt, snap = false)
        return _state.value
    }

    /** Immediate gaze update with no smoothing (used on focus jumps). */
    fun snapGaze(gazeU: Float, gazeV: Float): MinimapMagnifierState {
        val u = gazeU.clampFinite(0.5f, 0f, 1f)
        val v = gazeV.clampFinite(0.5f, 0f, 1f)
        currentGazeU = u
        currentGazeV = v
        advanceGaze(u, v, 0f, snap = true)
        return _state.value
    }

    /** Looks directly at the centre crosshair, releasing every zoom. */
    fun glanceAtCrosshair(deltaSeconds: Float = 1f / 60f): MinimapMagnifierState =
        updateGaze(0.5f, 0.5f, deltaSeconds)

    /** Convenience — looks straight at the widget with [id] (snap by default). */
    fun glanceAtWidget(id: String, snap: Boolean = true): MinimapMagnifierState {
        val widget = _state.value.widget(id) ?: return _state.value
        val (u, v) = GazeZoomResolver.gazeUvForWidget(widget)
        return if (snap) snapGaze(u, v) else updateGaze(u, v)
    }

    private fun advanceGaze(u: Float, v: Float, dt: Float, snap: Boolean) {
        val active = _state.value.activeWidgets
        val target = GazeZoomResolver.resolveTarget(u, v, active)
        val targetId = target?.id
        for (config in configs) {
            val targetBlend = if (config.enabled && config.id == targetId) 1f else 0f
            val prev = blends[config.id] ?: 0f
            val next = if (snap) {
                targetBlend
            } else {
                val tau = if (targetBlend > prev) ZOOM_IN_TAU_SECONDS else ZOOM_OUT_TAU_SECONDS
                val factor = 1f - exp(-dt / tau)
                val stepped = prev + (targetBlend - prev) * factor
                if (abs(targetBlend - stepped) < 0.0005f) targetBlend else stepped
            }
            blends[config.id] = next.coerceIn(0f, 1f)
        }
        rebuild(lastUpdatedAt = clock(), gazeU = u, gazeV = v, resolvedTargetId = targetId)
    }

    // ── State projection ───────────────────────────────────────────────────

    private fun rebuild(
        lastUpdatedAt: Long?,
        gazeU: Float? = currentGazeU,
        gazeV: Float? = currentGazeV,
        resolvedTargetId: String? = null,
    ) {
        val prev = _state.value
        val enabled = prev.enabled
        val sw = prev.surfaceWidth
        val sh = prev.surfaceHeight
        val guardActive = if (gazeU != null && gazeV != null) {
            GazeZoomResolver.isCrosshairGuardActive(gazeU, gazeV)
        } else {
            false
        }
        val active = if (!enabled) {
            emptyList()
        } else {
            configs.mapNotNull { config ->
                if (!config.enabled) return@mapNotNull null
                val blend = (blends[config.id] ?: 0f).coerceIn(0f, 1f)
                val magnification = lerp(config.baseMagnification, config.gazeMagnification, blend)
                val opacity = lerp(config.baseOpacity, config.gazeOpacity, blend)
                val placement = ComfortZonePlacementSolver.solve(
                    crop = config.crop,
                    surfaceWidth = sw,
                    surfaceHeight = sh,
                    magnification = magnification,
                    baseAngularHeightDegrees = config.baseAngularHeightDegrees,
                    distanceMeters = config.distanceMeters,
                )
                ActiveMinimapWidget(
                    config = config,
                    sourcePixelRect = config.sourcePixelRect(sw, sh),
                    maskGeometry = config.maskGeometry(),
                    placement = placement,
                    currentMagnification = magnification,
                    currentOpacity = opacity,
                    gazeBlend = blend,
                    gazeEngaged = blend > 0.5f,
                )
            }
        }

        val resolved = resolvedTargetId ?: when {
            !enabled || gazeU == null || gazeV == null -> null
            else -> GazeZoomResolver.resolveTarget(gazeU, gazeV, active)?.id
        }
        val focused = resolved?.takeIf { id -> active.any { it.id == id && it.gazeBlend > 0.001f } }
        val maxBlend = active.maxOfOrNull { it.gazeBlend } ?: 0f

        _state.value = MinimapMagnifierState(
            activeWidgets = active,
            focusedWidgetId = focused,
            gazeBlend = maxBlend,
            gazeGuardActive = guardActive,
            enabled = enabled,
            surfaceWidth = sw,
            surfaceHeight = sh,
            lastGazeU = gazeU,
            lastGazeV = gazeV,
            lastUpdatedAtMillis = lastUpdatedAt,
        )
    }

    companion object {
        const val ZOOM_IN_TAU_SECONDS: Float = 0.085f
        const val ZOOM_OUT_TAU_SECONDS: Float = 0.22f

        fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t.coerceIn(0f, 1f)
    }
}

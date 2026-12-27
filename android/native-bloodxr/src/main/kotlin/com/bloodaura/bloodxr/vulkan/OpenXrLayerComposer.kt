package com.bloodaura.bloodxr.vulkan

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Kotlin mirror of `vulkan/xr_multilayer_compositor.hpp` for XREAL Aura's
 * additive-optics OpenXR compositor.
 *
 * Aura's dual 1920x1200 Micro-OLED panels sit behind a 32-PPD additive optical
 * waveguide. App panels are submitted as native `XrCompositionLayerQuad` /
 * `XrCompositionLayerCylinder` layers so 32-PPD Android text stays crisp instead
 * of being double-sampled through the 3D scene. This composer:
 *
 *  - enforces additive-optics invariants (ADDITIVE blend only, premultiplied
 *    alpha, `#000000` transparent floor, pure additive-black clear color),
 *  - scales the emitted luminance budget against the 5-level electrochromic
 *    lens dimming setting (0 = clear passthrough, 5 = cinema blackout),
 *  - splits registered layers across OpenXR's 16-layer hardware cap using
 *    priority eviction (HUD > FOCUSED_PANEL > PROJECTION_3D > PERIPHERAL_PANELS),
 *    sending over-cap layers to the 3D projection fallback,
 *  - depth-sorts quad/cylinder layers far-to-near and reports compositor
 *    bandwidth telemetry at 72 / 90 / 120 Hz.
 */

// OpenXR xrEndFrame hardware composition layer cap.
const val MAX_LAYERS: Int = 16
const val MAX_COMPOSITOR_LAYERS: Int = MAX_LAYERS

/** Maximum layers tracked before the registration table is full. */
const val MAX_REGISTERED_COMPOSITOR_LAYERS: Int = 64

// Aura display geometry (dual 1920x1200 Micro-OLED panels, 32 PPD text target).
const val AURA_EYE_WIDTH_PX: Int = 1920
const val AURA_EYE_HEIGHT_PX: Int = 1200
const val AURA_EYE_COUNT: Int = 2
const val AURA_VIEW_COUNT: Int = 2
const val AURA_BYTES_PER_PIXEL_RGBA8: Int = 4
const val AURA_PIXELS_PER_DEGREE: Float = 32.0f
const val AURA_PANEL_WIDTH_DEG: Float = 60.0f
const val AURA_PANEL_HEIGHT_DEG: Float = 37.5f
const val CRISP_TEXT_PPD_TOLERANCE: Float = 0.01f

const val AURA_SRGB_DELTA_E_THRESHOLD: Float = 3.0f

// Five-level electrochromic lens tint. Darker lens -> lower emitted luminance
// budget so additive light does not blow out the darkened view.
const val MAX_ELECTROCHROMIC_DIMMING_LEVEL: Int = 5
const val AURA_ADDITIVE_LUMINANCE_BUDGET_NITS: Float = 600.0f
private const val PREMULTIPLIED_ALPHA_EPSILON: Float = 1e-4f
private const val COMPOSITOR_TWO_PI: Float = 6.2831855f

val ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE: List<Float> =
    listOf(1.00f, 0.90f, 0.80f, 0.70f, 0.60f, 0.50f)

val SUPPORTED_COMPOSITOR_REFRESH_RATES_HZ: List<Int> = listOf(72, 90, 120)

fun normalizeDimmingLevel(level: Int): Int = level.coerceIn(0, MAX_ELECTROCHROMIC_DIMMING_LEVEL)

fun dimmingLuminanceScale(level: Int): Float =
    ELECTROCHROMIC_DIMMING_LUMINANCE_SCALE[normalizeDimmingLevel(level)]

fun luminanceBudgetNits(dimmingLevel: Int): Float =
    AURA_ADDITIVE_LUMINANCE_BUDGET_NITS * dimmingLuminanceScale(dimmingLevel)

fun isSupportedCompositorRefreshHz(refreshHz: Int): Boolean =
    refreshHz == 72 || refreshHz == 90 || refreshHz == 120

/** Normalizes any requested rate onto the Aura 120 / 90 / 72 Hz ladder. */
fun normalizeCompositorRefreshHz(refreshHz: Int): Int = when {
    refreshHz >= 105 -> 120
    refreshHz >= 80 -> 90
    else -> 72
}

/** Underlying OpenXR composition layer shape emitted for a layer type. */
enum class CompositorShape {
    PROJECTION,
    QUAD,
    CYLINDER,
}

/** Layer kinds submitted to the OpenXR compositor. */
enum class CompositorLayerType(val shape: CompositorShape) {
    /** `XrCompositionLayerProjection` stereo 3D scene. */
    PROJECTION_3D(CompositorShape.PROJECTION),

    /** `XrCompositionLayerCylinder` curved IMAX theater screen. */
    CYLINDER_IMAX(CompositorShape.CYLINDER),

    /** `XrCompositionLayerQuad` crisp Android app panel. */
    QUAD_APP_PANEL(CompositorShape.QUAD),

    /** `XrCompositionLayerQuad` head-locked HUD overlay. */
    HUD_HEAD_LOCKED(CompositorShape.QUAD),
}

/** Additive optics only permit additive blending; alpha-blend breaks the floor. */
enum class CompositorBlendMode {
    ADDITIVE,
    ALPHA_BLEND,
}

/**
 * Hardware eviction order: HUD > FOCUSED_PANEL > PROJECTION_3D > PERIPHERAL_PANELS.
 * Higher rank is kept first and draws later (on top) at equal depth.
 */
enum class CompositorPriority(val rank: Int) {
    PERIPHERAL_PANELS(0),
    PROJECTION_3D(1),
    FOCUSED_PANEL(2),
    HUD_HEAD_LOCKED(3),
}

/** Linear-light RGBA color used for additive layer tints and clear colors. */
data class LinearColor(
    val r: Float = 0f,
    val g: Float = 0f,
    val b: Float = 0f,
    val a: Float = 0f,
) {
    companion object {
        val ADDITIVE_TRANSPARENT_CLEAR: LinearColor = LinearColor(0f, 0f, 0f, 0f)
        val PREMULTIPLIED_WHITE: LinearColor = LinearColor(1f, 1f, 1f, 1f)
    }
}

data class LabColor(val l: Float = 0f, val a: Float = 0f, val b: Float = 0f)

/** Linear-light to sRGB transfer function (IEC 61966-2-1). */
fun linearToSrgb(linear: Float): Float {
    if (!(linear > 0f)) return 0f
    if (linear >= 1f) return 1f
    if (linear <= 0.0031308f) return linear * 12.92f
    return (1.055 * linear.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
}

/** sRGB to linear-light transfer function. */
fun srgbToLinear(encoded: Float): Float {
    if (!(encoded > 0f)) return 0f
    if (encoded >= 1f) return 1f
    if (encoded <= 0.04045f) return encoded / 12.92f
    return ((encoded + 0.055) / 1.055).toDouble().pow(2.4).toFloat()
}

/** Converts linear-light RGB to CIE L*a*b* (D65, 2-degree observer) via sRGB. */
fun linearRgbToLab(color: LinearColor): LabColor {
    val r = linearToSrgb(color.r).toDouble()
    val g = linearToSrgb(color.g).toDouble()
    val b = linearToSrgb(color.b).toDouble()

    val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
    val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
    val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b

    val kEpsilon = 216.0 / 24389.0
    val kKappa = 24389.0 / 27.0
    fun f(t: Double): Double = if (t > kEpsilon) cbrt(t) else (kKappa * t + 16.0) / 116.0

    val fx = f(x / 0.95047)
    val fy = f(y / 1.00000)
    val fz = f(z / 1.08883)

    return LabColor(
        l = (116.0 * fy - 16.0).toFloat(),
        a = (500.0 * (fx - fy)).toFloat(),
        b = (200.0 * (fy - fz)).toFloat(),
    )
}

fun deltaE76(first: LabColor, second: LabColor): Float {
    val dl = first.l.toDouble() - second.l.toDouble()
    val da = first.a.toDouble() - second.a.toDouble()
    val db = first.b.toDouble() - second.b.toDouble()
    return sqrt(dl * dl + da * da + db * db).toFloat()
}

fun srgbDeltaE(first: LinearColor, second: LinearColor): Float =
    deltaE76(linearRgbToLab(first), linearRgbToLab(second))

/** Pure additive black: alpha zero and sRGB Delta E under 3 from `#000000`. */
fun isPureAdditiveBlack(
    color: LinearColor,
    maxDeltaE: Float = AURA_SRGB_DELTA_E_THRESHOLD,
): Boolean {
    if (!color.r.isFinite() || !color.g.isFinite() || !color.b.isFinite() || !color.a.isFinite()) {
        return false
    }
    if (color.a != 0f) return false
    if (color.r < 0f || color.g < 0f || color.b < 0f) return false
    if (!(maxDeltaE > 0f) || !maxDeltaE.isFinite()) return false
    return srgbDeltaE(color, LinearColor.ADDITIVE_TRANSPARENT_CLEAR) < maxDeltaE
}

/** True when all channels are finite, alpha in [0, 1] and rgb <= alpha. */
fun isValidPremultipliedColor(
    color: LinearColor,
    epsilon: Float = PREMULTIPLIED_ALPHA_EPSILON,
): Boolean {
    if (!color.r.isFinite() || !color.g.isFinite() || !color.b.isFinite() || !color.a.isFinite()) {
        return false
    }
    if (!epsilon.isFinite() || epsilon < 0f) return false
    if (color.a < 0f || color.a > 1f) return false
    if (color.r < 0f || color.g < 0f || color.b < 0f) return false
    return color.r <= color.a + epsilon &&
        color.g <= color.a + epsilon &&
        color.b <= color.a + epsilon
}

/**
 * Additive-optics transparent floor: light is never negative, fully transparent
 * pixels must be pure `#000000` black and alpha stays in [0, 1].
 */
fun satisfiesAdditiveBlackFloor(color: LinearColor): Boolean {
    if (!color.r.isFinite() || !color.g.isFinite() || !color.b.isFinite() || !color.a.isFinite()) {
        return false
    }
    if (color.a < 0f || color.a > 1f) return false
    if (color.r < 0f || color.g < 0f || color.b < 0f) return false
    if (color.a == 0f) return isPureAdditiveBlack(color)
    return true
}

/**
 * Pose of a composition layer relative to the viewer. [depthM] is the positive
 * distance in front of the head (OpenXR forward is -Z) used for depth sorting.
 */
data class CompositorLayerPose(
    val positionX: Float = 0f,
    val positionY: Float = 0f,
    val positionZ: Float = -1.5f,
    val orientationX: Float = 0f,
    val orientationY: Float = 0f,
    val orientationZ: Float = 0f,
    val orientationW: Float = 1f,
    val widthM: Float = 1f,
    val heightM: Float = 1f,
    val radiusM: Float = 0f,
    val centralAngleRad: Float = 0f,
    val aspectRatio: Float = 1f,
    val depthM: Float = 1.5f,
)

/** A registered composition layer before additive-optics validation. */
data class CompositorLayer(
    val id: Int = 0,
    val type: CompositorLayerType = CompositorLayerType.QUAD_APP_PANEL,
    val focused: Boolean = false,
    val blendMode: CompositorBlendMode = CompositorBlendMode.ADDITIVE,
    val premultipliedAlpha: Boolean = true,
    /** Premultiplied linear-light tint: 0 <= rgb <= alpha <= 1. */
    val tint: LinearColor = LinearColor.PREMULTIPLIED_WHITE,
    /** Must stay pure additive black (`#000000`, zero alpha). */
    val clearColor: LinearColor = LinearColor.ADDITIVE_TRANSPARENT_CLEAR,
    val pose: CompositorLayerPose = CompositorLayerPose(),
    val textureWidth: Int = 1024,
    val textureHeight: Int = 1024,
    /** Requested additive luminance before dimming-budget scaling. */
    val luminanceNits: Float = 100f,
    val opacity: Float = 1f,
    val visible: Boolean = true,
)

enum class CompositorViolation {
    UNKNOWN_LAYER_TYPE,
    UNSUPPORTED_BLEND_MODE,
    NOT_PREMULTIPLIED_DECLARED,
    INVALID_PREMULTIPLIED_COLOR,
    BLACK_FLOOR_VIOLATION,
    INVALID_CLEAR_COLOR,
    INVALID_DIMENSIONS,
    INVALID_POSE,
    INVALID_GEOMETRY,
    INVALID_OPACITY,
    INVALID_LUMINANCE,
}

/** Effective eviction priority derived from the layer kind and focus state. */
fun effectiveCompositorPriority(layer: CompositorLayer): CompositorPriority = when (layer.type) {
    CompositorLayerType.HUD_HEAD_LOCKED -> CompositorPriority.HUD_HEAD_LOCKED
    CompositorLayerType.QUAD_APP_PANEL ->
        if (layer.focused) CompositorPriority.FOCUSED_PANEL else CompositorPriority.PERIPHERAL_PANELS
    CompositorLayerType.CYLINDER_IMAX ->
        if (layer.focused) CompositorPriority.FOCUSED_PANEL else CompositorPriority.PROJECTION_3D
    CompositorLayerType.PROJECTION_3D -> CompositorPriority.PROJECTION_3D
}

/** Validates all additive-optics invariants; empty set means layer is valid. */
fun validateCompositorLayer(layer: CompositorLayer): Set<CompositorViolation> {
    val violations = linkedSetOf<CompositorViolation>()

    if (layer.blendMode != CompositorBlendMode.ADDITIVE) {
        violations += CompositorViolation.UNSUPPORTED_BLEND_MODE
    }
    if (!layer.premultipliedAlpha) {
        violations += CompositorViolation.NOT_PREMULTIPLIED_DECLARED
    }
    if (!isValidPremultipliedColor(layer.tint)) {
        violations += CompositorViolation.INVALID_PREMULTIPLIED_COLOR
    }
    if (!satisfiesAdditiveBlackFloor(layer.tint)) {
        violations += CompositorViolation.BLACK_FLOOR_VIOLATION
    }
    if (!isPureAdditiveBlack(layer.clearColor)) {
        violations += CompositorViolation.INVALID_CLEAR_COLOR
    }
    if (layer.textureWidth <= 0 || layer.textureHeight <= 0) {
        violations += CompositorViolation.INVALID_DIMENSIONS
    }

    val pose = layer.pose
    val poseFinite = pose.positionX.isFinite() &&
        pose.positionY.isFinite() &&
        pose.positionZ.isFinite() &&
        pose.orientationX.isFinite() &&
        pose.orientationY.isFinite() &&
        pose.orientationZ.isFinite() &&
        pose.orientationW.isFinite() &&
        pose.widthM.isFinite() &&
        pose.heightM.isFinite() &&
        pose.radiusM.isFinite() &&
        pose.centralAngleRad.isFinite() &&
        pose.aspectRatio.isFinite() &&
        pose.depthM.isFinite()
    val orientationNormSq = pose.orientationX * pose.orientationX +
        pose.orientationY * pose.orientationY +
        pose.orientationZ * pose.orientationZ +
        pose.orientationW * pose.orientationW
    if (!poseFinite || !orientationNormSq.isFinite() || orientationNormSq <= 1e-12f ||
        pose.depthM < 0f
    ) {
        violations += CompositorViolation.INVALID_POSE
    }

    when (layer.type.shape) {
        CompositorShape.QUAD -> {
            if (!(pose.widthM > 0f) || !(pose.heightM > 0f)) {
                violations += CompositorViolation.INVALID_GEOMETRY
            }
        }
        CompositorShape.CYLINDER -> {
            if (!(pose.radiusM > 0f) || !(pose.centralAngleRad > 0f) ||
                pose.centralAngleRad > COMPOSITOR_TWO_PI || !(pose.aspectRatio > 0f)
            ) {
                violations += CompositorViolation.INVALID_GEOMETRY
            }
        }
        CompositorShape.PROJECTION -> Unit
    }

    if (!layer.opacity.isFinite() || layer.opacity < 0f || layer.opacity > 1f) {
        violations += CompositorViolation.INVALID_OPACITY
    }
    if (!layer.luminanceNits.isFinite() || layer.luminanceNits < 0f) {
        violations += CompositorViolation.INVALID_LUMINANCE
    }
    return violations
}

/** Estimated text sharpness for a native quad/cylinder layer (0 for projection). */
fun layerPixelsPerDegree(layer: CompositorLayer): Float {
    val degreesPerRadian = 180.0f / PI.toFloat()
    val pose = layer.pose
    val angularWidthDeg = when (layer.type.shape) {
        CompositorShape.PROJECTION -> return 0f
        CompositorShape.QUAD -> {
            if (!(pose.depthM > 0f) || !(pose.widthM > 0f)) return 0f
            2.0f * atan(pose.widthM / (2.0f * pose.depthM)) * degreesPerRadian
        }
        CompositorShape.CYLINDER -> {
            if (!(pose.centralAngleRad > 0f)) return 0f
            pose.centralAngleRad * degreesPerRadian
        }
    }
    if (!(angularWidthDeg > 0f) || !angularWidthDeg.isFinite()) return 0f
    return layer.textureWidth.toFloat() / angularWidthDeg
}

/** True when a native quad/cylinder layer meets Aura's 32-PPD text threshold. */
fun isCrispTextLayer(layer: CompositorLayer): Boolean {
    if (layer.type.shape == CompositorShape.PROJECTION) return false
    return layerPixelsPerDegree(layer) + CRISP_TEXT_PPD_TOLERANCE >= AURA_PIXELS_PER_DEGREE
}

data class CompositorRequest(
    /** Electrochromic dimming 0..5; values outside the range are clamped. */
    val dimmingLevel: Int = 0,
    /** Requested panel refresh; normalized onto the 72 / 90 / 120 Hz ladder. */
    val refreshHz: Int = 120,
    /** Hardware cap clamped to 0..MAX_LAYERS (0 sends all layers to fallback). */
    val maxHardwareLayers: Int = MAX_LAYERS,
)

data class CompositorSubmissionStats(
    val registeredLayerCount: Int = 0,
    /** Hardware layers submitted to xrEndFrame (<= MAX_LAYERS). */
    val layerCount: Int = 0,
    /** Submitted native quad layers (QUAD_APP_PANEL + HUD_HEAD_LOCKED). */
    val hardwareQuadCount: Int = 0,
    /** Submitted native cylinder layers (CYLINDER_IMAX). */
    val hardwareCylinderCount: Int = 0,
    /** Submitted stereo projection layers (PROJECTION_3D). */
    val hardwareProjectionCount: Int = 0,
    /** Valid layers evicted by the cap, merged into the 3D projection fallback. */
    val fallbackMergedCount: Int = 0,
    /** Registered layers discarded for additive-optics violations. */
    val rejectedCount: Int = 0,
    val invisibleCount: Int = 0,
    val crispTextLayerCount: Int = 0,
    val refreshHz: Int = 120,
    val dimmingLevel: Int = 0,
    val luminanceBudgetScale: Float = 1f,
    val luminanceBudgetNits: Float = AURA_ADDITIVE_LUMINANCE_BUDGET_NITS,
    val requestedLuminanceNits: Float = 0f,
    val appliedLuminanceScale: Float = 1f,
    val emittedLuminanceNits: Float = 0f,
    val frameBytes: Double = 0.0,
    val bandwidth72MBps: Double = 0.0,
    val bandwidth90MBps: Double = 0.0,
    val bandwidth120MBps: Double = 0.0,
    /** Bandwidth at the normalized request refresh rate. */
    val estimatedBandwidthMBps: Double = 0.0,
    val allAdditive: Boolean = true,
) {
    fun bandwidthMBpsAt(refreshHz: Int): Double = when (normalizeCompositorRefreshHz(refreshHz)) {
        120 -> bandwidth120MBps
        90 -> bandwidth90MBps
        else -> bandwidth72MBps
    }
}

data class CompositorFrame(
    /** Depth-sorted hardware layers ready for OpenXR submission. */
    val hardwareLayers: List<CompositorLayer> = emptyList(),
    /** Valid over-cap layer ids that must be drawn into the 3D fallback. */
    val fallbackLayerIds: List<Int> = emptyList(),
    val stats: CompositorSubmissionStats = CompositorSubmissionStats(),
) {
    fun bandwidthMBpsAt(refreshHz: Int): Double = stats.bandwidthMBpsAt(refreshHz)
}

/**
 * Compositor bandwidth estimate in decimal MB/s: scanout write of both
 * 1920x1200 eyes plus one RGBA8 sample read per submitted hardware layer
 * (stereo projection layers are sampled twice).
 */
fun estimateCompositorBandwidthMbps(
    frameBytesPerFrame: Double,
    refreshHz: Int,
): Double {
    if (!frameBytesPerFrame.isFinite() || frameBytesPerFrame <= 0.0) return 0.0
    return frameBytesPerFrame * normalizeCompositorRefreshHz(refreshHz).toDouble() / 1_000_000.0
}

/**
 * Stateful multi-layer additive compositor. Mirrors [bloodxr::xr::MultilayerCompositor].
 *
 * [registerLayer] accepts inserts and replacements by id; validation runs during
 * [compose] so invalid layers are reported in [CompositorSubmissionStats.rejectedCount]
 * rather than submitted.
 */
class OpenXrLayerComposer {

    private val registered = LinkedHashMap<Int, CompositorLayer>()

    val registeredLayerCount: Int get() = registered.size

    val registeredLayerIds: List<Int> get() = registered.keys.toList()

    @Synchronized
    fun registerLayer(layer: CompositorLayer): Boolean {
        if (!registered.containsKey(layer.id) &&
            registered.size >= MAX_REGISTERED_COMPOSITOR_LAYERS
        ) {
            return false
        }
        registered[layer.id] = layer
        return true
    }

    fun upsertLayer(layer: CompositorLayer): Boolean = registerLayer(layer)

    @Synchronized
    fun removeLayer(id: Int): Boolean = registered.remove(id) != null

    @Synchronized
    fun clear() {
        registered.clear()
    }

    fun findLayer(id: Int): CompositorLayer? = registered[id]

    @Synchronized
    fun compose(request: CompositorRequest = CompositorRequest()): CompositorFrame =
        compose(
            dimmingLevel = request.dimmingLevel,
            refreshHz = request.refreshHz,
            maxHardwareLayers = request.maxHardwareLayers,
        )

    fun compose(
        dimmingLevel: Int,
        refreshHz: Int = 120,
        maxHardwareLayers: Int = MAX_LAYERS,
    ): CompositorFrame {
        val dimming = normalizeDimmingLevel(dimmingLevel)
        val refresh = normalizeCompositorRefreshHz(refreshHz)
        val hardwareCap = maxHardwareLayers.coerceIn(0, MAX_LAYERS)
        val budgetScale = dimmingLuminanceScale(dimming)
        val budget = luminanceBudgetNits(dimming)

        var rejected = 0
        var invisible = 0
        var requestedLuminance = 0f
        val candidates = ArrayList<CompositorLayer>(registered.size)
        for (layer in registered.values) {
            if (!layer.visible) {
                invisible += 1
                continue
            }
            if (validateCompositorLayer(layer).isNotEmpty()) {
                rejected += 1
                continue
            }
            candidates += layer
            requestedLuminance += layer.luminanceNits * layer.opacity
        }

        // Priority eviction: higher priority kept first, then nearer layers,
        // then lower registration id for deterministic ties.
        candidates.sortWith(
            compareByDescending<CompositorLayer> { effectiveCompositorPriority(it).rank }
                .thenBy { it.pose.depthM }
                .thenBy { it.id },
        )

        val selected = candidates.take(hardwareCap)
        val fallback = candidates.drop(hardwareCap)

        // Submission order: projection first, then quad/cylinder far-to-near.
        // Equal depth draws lower priority first so HUD/FOCUS end up on top.
        val sortedHardware = selected.sortedWith { first, second ->
            val firstProjection = first.type.shape == CompositorShape.PROJECTION
            val secondProjection = second.type.shape == CompositorShape.PROJECTION
            if (firstProjection != secondProjection) {
                return@sortedWith if (firstProjection) -1 else 1
            }
            val depthCompare = second.pose.depthM.compareTo(first.pose.depthM)
            if (depthCompare != 0) return@sortedWith depthCompare
            val priorityCompare = effectiveCompositorPriority(first).rank
                .compareTo(effectiveCompositorPriority(second).rank)
            if (priorityCompare != 0) return@sortedWith priorityCompare
            first.id.compareTo(second.id)
        }

        var quadCount = 0
        var cylinderCount = 0
        var projectionCount = 0
        var crispCount = 0
        var allAdditive = true
        var layerSampleBytes = 0.0
        for (layer in sortedHardware) {
            when (layer.type.shape) {
                CompositorShape.PROJECTION -> projectionCount += 1
                CompositorShape.CYLINDER -> cylinderCount += 1
                CompositorShape.QUAD -> quadCount += 1
            }
            if (isCrispTextLayer(layer)) {
                crispCount += 1
            }
            if (layer.blendMode != CompositorBlendMode.ADDITIVE) {
                allAdditive = false
            }
            val pixels = layer.textureWidth.toDouble() * layer.textureHeight.toDouble()
            val viewMultiplier =
                if (layer.type.shape == CompositorShape.PROJECTION) AURA_VIEW_COUNT.toDouble() else 1.0
            layerSampleBytes += pixels * AURA_BYTES_PER_PIXEL_RGBA8 * viewMultiplier
        }

        val appliedScale = if (requestedLuminance > 0f &&
            (requestedLuminance > budget || budget <= 0f)
        ) {
            if (budget <= 0f) 0f else budget / requestedLuminance
        } else {
            1f
        }
        val emittedLuminance = requestedLuminance * appliedScale

        val scanoutBytes = AURA_EYE_WIDTH_PX.toDouble() * AURA_EYE_HEIGHT_PX *
            AURA_BYTES_PER_PIXEL_RGBA8 * AURA_EYE_COUNT
        val frameBytes = scanoutBytes + layerSampleBytes

        val stats = CompositorSubmissionStats(
            registeredLayerCount = registered.size,
            layerCount = sortedHardware.size,
            hardwareQuadCount = quadCount,
            hardwareCylinderCount = cylinderCount,
            hardwareProjectionCount = projectionCount,
            fallbackMergedCount = fallback.size,
            rejectedCount = rejected,
            invisibleCount = invisible,
            crispTextLayerCount = crispCount,
            refreshHz = refresh,
            dimmingLevel = dimming,
            luminanceBudgetScale = budgetScale,
            luminanceBudgetNits = budget,
            requestedLuminanceNits = requestedLuminance,
            appliedLuminanceScale = appliedScale,
            emittedLuminanceNits = emittedLuminance,
            frameBytes = frameBytes,
            bandwidth72MBps = estimateCompositorBandwidthMbps(frameBytes, 72),
            bandwidth90MBps = estimateCompositorBandwidthMbps(frameBytes, 90),
            bandwidth120MBps = estimateCompositorBandwidthMbps(frameBytes, 120),
            estimatedBandwidthMBps = estimateCompositorBandwidthMbps(frameBytes, refresh),
            allAdditive = allAdditive,
        )

        return CompositorFrame(
            hardwareLayers = sortedHardware,
            fallbackLayerIds = fallback.map { it.id },
            stats = stats,
        )
    }
}

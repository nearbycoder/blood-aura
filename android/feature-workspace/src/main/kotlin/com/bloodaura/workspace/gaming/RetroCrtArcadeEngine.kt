package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// ── Retro console presets ───────────────────────────────────────────────────

/**
 * Authentic console / handheld / arcade display presets tuned for XREAL Aura's
 * 1920×1200 additive Micro-OLED panels.
 *
 * Each preset carries the native framebuffer geometry, pixel aspect ratio
 * (PAR), CRT display aspect ratio (DAR), native refresh family (59.94 Hz NTSC,
 * 60.0 Hz arcade / handheld, 50.0 Hz PAL via [refreshRateHz]) and the phosphor
 * mask / arcade bezel that suits the original display.
 */
@Serializable
enum class RetroConsoleSystem(
    val wire: String,
    val label: String,
    val manufacturer: String,
    val nativeWidth: Int,
    val nativeHeight: Int,
    val pixelAspectRatio: Float,
    val displayAspectRatio: Float,
    val nativeRefreshHz: Float,
    val defaultPhosphorMask: CrtPhosphorMask,
    val defaultBezel: ArcadeCabinetBezel,
    val isVerticalTate: Boolean = false,
) {
    NES(
        wire = "nes",
        label = "Nintendo Entertainment System",
        manufacturer = "Nintendo",
        nativeWidth = 256,
        nativeHeight = 240,
        pixelAspectRatio = 8f / 7f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.SHADOW_MASK_SLOT,
        defaultBezel = ArcadeCabinetBezel.WOODGRAIN_80S,
    ),
    SNES(
        wire = "snes",
        label = "Super Nintendo Entertainment System",
        manufacturer = "Nintendo",
        nativeWidth = 256,
        nativeHeight = 224,
        pixelAspectRatio = 8f / 7f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.APERTURE_GRILLE_TRINITRON,
        defaultBezel = ArcadeCabinetBezel.WOODGRAIN_80S,
    ),
    GENESIS(
        wire = "genesis",
        label = "Sega Genesis / Mega Drive",
        manufacturer = "Sega",
        nativeWidth = 320,
        nativeHeight = 224,
        pixelAspectRatio = 14f / 15f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.SHADOW_MASK_SLOT,
        defaultBezel = ArcadeCabinetBezel.WOODGRAIN_80S,
    ),
    PS1(
        wire = "ps1",
        label = "Sony PlayStation",
        manufacturer = "Sony",
        nativeWidth = 320,
        nativeHeight = 240,
        pixelAspectRatio = 1f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.DOT_TRIAD_PVM,
        defaultBezel = ArcadeCabinetBezel.SONY_PVM_20M4U,
    ),
    N64(
        wire = "n64",
        label = "Nintendo 64",
        manufacturer = "Nintendo",
        nativeWidth = 320,
        nativeHeight = 240,
        pixelAspectRatio = 1f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.APERTURE_GRILLE_TRINITRON,
        defaultBezel = ArcadeCabinetBezel.SONY_PVM_20M4U,
    ),
    GBA(
        wire = "gba",
        label = "Game Boy Advance",
        manufacturer = "Nintendo",
        nativeWidth = 240,
        nativeHeight = 160,
        pixelAspectRatio = 1f,
        displayAspectRatio = 3f / 2f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.LCD_SUBPIXEL_GBA,
        defaultBezel = ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE,
    ),
    NEOGEO(
        wire = "neogeo",
        label = "SNK Neo Geo AES / MVS",
        manufacturer = "SNK",
        nativeWidth = 320,
        nativeHeight = 224,
        pixelAspectRatio = 1f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 59.94f,
        defaultPhosphorMask = CrtPhosphorMask.APERTURE_GRILLE_TRINITRON,
        defaultBezel = ArcadeCabinetBezel.NEON_TOKYO_CANDY,
    ),
    ARCADE_TATE(
        wire = "arcade_tate",
        label = "Arcade TATE Shmup (3:4 Vertical)",
        manufacturer = "Arcade / Cave-style",
        nativeWidth = 240,
        nativeHeight = 320,
        pixelAspectRatio = 1f,
        displayAspectRatio = 3f / 4f,
        nativeRefreshHz = 60f,
        defaultPhosphorMask = CrtPhosphorMask.DOT_TRIAD_PVM,
        defaultBezel = ArcadeCabinetBezel.NEON_TOKYO_CANDY,
        isVerticalTate = true,
    ),
    DREAMCAST(
        wire = "dreamcast",
        label = "Sega Dreamcast",
        manufacturer = "Sega",
        nativeWidth = 640,
        nativeHeight = 480,
        pixelAspectRatio = 1f,
        displayAspectRatio = 4f / 3f,
        nativeRefreshHz = 60f,
        defaultPhosphorMask = CrtPhosphorMask.APERTURE_GRILLE_TRINITRON,
        defaultBezel = ArcadeCabinetBezel.CYBER_PRISM_GLASS,
    ),
    PSP(
        wire = "psp",
        label = "Sony PSP",
        manufacturer = "Sony",
        nativeWidth = 480,
        nativeHeight = 272,
        pixelAspectRatio = 1f,
        displayAspectRatio = 16f / 9f,
        nativeRefreshHz = 60f,
        defaultPhosphorMask = CrtPhosphorMask.LCD_SUBPIXEL_GBA,
        defaultBezel = ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE,
    ),
    ;

    /** Framebuffer width once a TATE (portrait) preset is rotated for a landscape panel. */
    val displayWidthPx: Int get() = if (isVerticalTate) nativeHeight else nativeWidth

    /** Framebuffer height once a TATE (portrait) preset is rotated for a landscape panel. */
    val displayHeightPx: Int get() = if (isVerticalTate) nativeWidth else nativeHeight

    /** Number of scanlines across the displayed (rotated) framebuffer. */
    val scanlineCount: Int get() = displayHeightPx

    /** Display aspect ratio after a TATE rotation folds the portrait frame into landscape. */
    val effectiveDisplayAspectRatio: Float
        get() = if (isVerticalTate) 1f / displayAspectRatio else displayAspectRatio

    val isWidescreen: Boolean get() = effectiveDisplayAspectRatio > 1.5f

    val resolutionLabel: String get() = "${nativeWidth}×${nativeHeight}"

    val refreshLabel: String get() = "${nativeRefreshHz}Hz"

    /**
     * Native refresh rate for a region. All presets are NTSC / arcade native;
     * enabling PAL mode selects 50.0 Hz for 50 Hz PAL retro content.
     */
    fun refreshRateHz(pal: Boolean = false): Float = if (pal) PAL_REFRESH_HZ else nativeRefreshHz

    /**
     * Per-system CRT shader starting point. Handhelds (GBA / PSP) stay flat with
     * light LCD scanlines; arcade TATE gets a hotter high-persistence beam.
     */
    fun defaultShaderParams(): CrtShaderParams {
        val scanlines = scanlineCount
        return when (this) {
            GBA -> CrtShaderParams(
                scanlineIntensity = 0.35f,
                scanlineCount = scanlines,
                bloomStrength = 0.18f,
                halationRadius = 2f,
                barrelCurvatureX = 0.01f,
                barrelCurvatureY = 0.01f,
                vignetteStrength = 0.12f,
                convergenceShiftPx = 0f,
                phosphorPersistenceMs = 8f,
                bfi120HzEnabled = true,
            )
            PSP -> CrtShaderParams(
                scanlineIntensity = 0.3f,
                scanlineCount = scanlines,
                bloomStrength = 0.2f,
                halationRadius = 2.5f,
                barrelCurvatureX = 0.015f,
                barrelCurvatureY = 0.015f,
                vignetteStrength = 0.15f,
                convergenceShiftPx = 0f,
                phosphorPersistenceMs = 8.5f,
                bfi120HzEnabled = true,
            )
            ARCADE_TATE -> CrtShaderParams(
                scanlineIntensity = 0.7f,
                scanlineCount = scanlines,
                bloomStrength = 0.55f,
                halationRadius = 7f,
                barrelCurvatureX = 0.08f,
                barrelCurvatureY = 0.08f,
                vignetteStrength = 0.42f,
                convergenceShiftPx = 0.75f,
                phosphorPersistenceMs = 22f,
                bfi120HzEnabled = true,
            )
            DREAMCAST -> CrtShaderParams(
                scanlineIntensity = 0.45f,
                scanlineCount = scanlines,
                bloomStrength = 0.32f,
                halationRadius = 4f,
                barrelCurvatureX = 0.04f,
                barrelCurvatureY = 0.04f,
                vignetteStrength = 0.28f,
                convergenceShiftPx = 0.35f,
                phosphorPersistenceMs = 16f,
                bfi120HzEnabled = true,
            )
            PS1, N64 -> CrtShaderParams(
                scanlineIntensity = 0.6f,
                scanlineCount = scanlines,
                bloomStrength = 0.45f,
                halationRadius = 5.5f,
                barrelCurvatureX = 0.06f,
                barrelCurvatureY = 0.06f,
                vignetteStrength = 0.36f,
                convergenceShiftPx = 0.6f,
                phosphorPersistenceMs = 18f,
                bfi120HzEnabled = true,
            )
            NES, SNES, GENESIS, NEOGEO -> CrtShaderParams(
                scanlineIntensity = 0.55f,
                scanlineCount = scanlines,
                bloomStrength = 0.35f,
                halationRadius = 4.5f,
                barrelCurvatureX = 0.045f,
                barrelCurvatureY = 0.045f,
                vignetteStrength = 0.3f,
                convergenceShiftPx = 0.5f,
                phosphorPersistenceMs = 16.7f,
                bfi120HzEnabled = true,
            )
        }
    }

    companion object {
        const val NTSC_REFRESH_HZ: Float = 59.94f
        const val ARCADE_REFRESH_HZ: Float = 60.0f
        const val PAL_REFRESH_HZ: Float = 50.0f

        fun fromWire(raw: String?): RetroConsoleSystem? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }

        fun withDefaultMask(mask: CrtPhosphorMask): List<RetroConsoleSystem> =
            entries.filter { it.defaultPhosphorMask == mask }
    }
}

// ── Phosphor masks & shader parameters ──────────────────────────────────────

/** Shadow-mask / phosphor structure emulated behind the scanlines. */
@Serializable
enum class CrtPhosphorMask(
    val wire: String,
    val label: String,
    val subpixelPitchScale: Float,
    val luminanceGain: Float,
    val isStripeLayout: Boolean,
) {
    APERTURE_GRILLE_TRINITRON(
        wire = "aperture_grille_trinitron",
        label = "Aperture Grille (Trinitron)",
        subpixelPitchScale = 1f,
        luminanceGain = 1f,
        isStripeLayout = true,
    ),
    SHADOW_MASK_SLOT(
        wire = "shadow_mask_slot",
        label = "Shadow Mask (Slot)",
        subpixelPitchScale = 1.05f,
        luminanceGain = 0.94f,
        isStripeLayout = false,
    ),
    DOT_TRIAD_PVM(
        wire = "dot_triad_pvm",
        label = "Dot Triad (PVM)",
        subpixelPitchScale = 1.1f,
        luminanceGain = 0.96f,
        isStripeLayout = false,
    ),
    LCD_SUBPIXEL_GBA(
        wire = "lcd_subpixel_gba",
        label = "LCD Subpixel (GBA / PSP)",
        subpixelPitchScale = 1f,
        luminanceGain = 1f,
        isStripeLayout = true,
    ),
    NONE(
        wire = "none",
        label = "None (Additive Clean)",
        subpixelPitchScale = 1f,
        luminanceGain = 1f,
        isStripeLayout = false,
    ),
    ;

    companion object {
        fun fromWire(raw: String?): CrtPhosphorMask? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * Full CRT shader parameter set. Values are clamped by [normalized]:
 *
 *  - scanlineIntensity 0..1
 *  - scanlineCount 120..1200
 *  - bloomStrength 0..2
 *  - halationRadius 0..16 px
 *  - barrelCurvatureX/Y 0..0.35
 *  - vignetteStrength 0..1
 *  - convergenceShiftPx 0..8 px
 *  - phosphorPersistenceMs 0..100 ms
 *  - bfi120HzEnabled toggles 120 Hz Black Frame Insertion
 *  - additiveBlackFloor is ALWAYS 0 so pure #000000 stays transparent on
 *    XREAL Aura's additive waveguide optics.
 */
@Serializable
data class CrtShaderParams(
    val scanlineIntensity: Float = 0.55f,
    val scanlineCount: Int = 240,
    val bloomStrength: Float = 0.35f,
    val halationRadius: Float = 4.5f,
    val barrelCurvatureX: Float = 0.045f,
    val barrelCurvatureY: Float = 0.045f,
    val vignetteStrength: Float = 0.3f,
    val convergenceShiftPx: Float = 0.5f,
    val phosphorPersistenceMs: Float = 16.7f,
    val bfi120HzEnabled: Boolean = true,
    val additiveBlackFloor: Float = 0f,
) {
    fun normalized(): CrtShaderParams = copy(
        scanlineIntensity = scanlineIntensity.clampFinite(DEFAULT_SCANLINE_INTENSITY, 0f, 1f),
        scanlineCount = scanlineCount.coerceIn(MIN_SCANLINE_COUNT, MAX_SCANLINE_COUNT),
        bloomStrength = bloomStrength.clampFinite(DEFAULT_BLOOM_STRENGTH, 0f, MAX_BLOOM_STRENGTH),
        halationRadius = halationRadius.clampFinite(DEFAULT_HALATION_RADIUS, 0f, MAX_HALATION_RADIUS_PX),
        barrelCurvatureX = barrelCurvatureX.clampFinite(DEFAULT_CURVATURE, 0f, MAX_BARREL_CURVATURE),
        barrelCurvatureY = barrelCurvatureY.clampFinite(DEFAULT_CURVATURE, 0f, MAX_BARREL_CURVATURE),
        vignetteStrength = vignetteStrength.clampFinite(DEFAULT_VIGNETTE, 0f, 1f),
        convergenceShiftPx = convergenceShiftPx.clampFinite(DEFAULT_CONVERGENCE_SHIFT_PX, 0f, MAX_CONVERGENCE_SHIFT_PX),
        phosphorPersistenceMs = phosphorPersistenceMs.clampFinite(DEFAULT_PERSISTENCE_MS, 0f, MAX_PERSISTENCE_MS),
        additiveBlackFloor = 0f,
    )

    val hasScanlines: Boolean get() = scanlineIntensity > 0f

    val hasCurvature: Boolean get() = barrelCurvatureX > 0f || barrelCurvatureY > 0f

    companion object {
        const val DEFAULT_SCANLINE_INTENSITY: Float = 0.55f
        const val DEFAULT_BLOOM_STRENGTH: Float = 0.35f
        const val DEFAULT_HALATION_RADIUS: Float = 4.5f
        const val DEFAULT_CURVATURE: Float = 0.045f
        const val DEFAULT_VIGNETTE: Float = 0.3f
        const val DEFAULT_CONVERGENCE_SHIFT_PX: Float = 0.5f
        const val DEFAULT_PERSISTENCE_MS: Float = 16.7f

        const val MIN_SCANLINE_COUNT: Int = 120
        const val MAX_SCANLINE_COUNT: Int = 1200
        const val MAX_BLOOM_STRENGTH: Float = 2f
        const val MAX_HALATION_RADIUS_PX: Float = 16f
        const val MAX_BARREL_CURVATURE: Float = 0.35f
        const val MAX_CONVERGENCE_SHIFT_PX: Float = 8f
        const val MAX_PERSISTENCE_MS: Float = 100f

        /** Additive waveguide optics: #000000 must always stay transparent. */
        const val ADDITIVE_BLACK_FLOOR: Float = 0f
    }
}

// ── Integer scaling + TATE rotation transform ───────────────────────────────

/**
 * Pixel-sharp integer-scaled viewport on the 1920×1200 (or custom) target.
 *
 * [rotationDegrees] is 90 when a portrait TATE framebuffer must be rotated
 * clockwise into the landscape panel. [aspectErrorPercent] measures geometric
 * distortion of the viewport versus the native pixel grid (0 for clean integer
 * scaling, >0 when overscan cropping trims one axis). [darErrorPercent]
 * measures how far the square-pixel viewport is from the console's intended
 * CRT display aspect ratio (requires a [RetroConsoleSystem]).
 */
data class IntegerScaleResult(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val scaleFactor: Int,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val viewportX: Int,
    val viewportY: Int,
    val rotationDegrees: Int = 0,
    val aspectErrorPercent: Float = 0f,
    val darErrorPercent: Float = 0f,
    val overscanCropped: Boolean = false,
    val croppedSourcePercent: Float = 0f,
    val nativeAspectRatio: Float = 0f,
) {
    val rotated: Boolean get() = rotationDegrees != 0

    val requiresTateRotation: Boolean get() = rotationDegrees != 0

    val viewportRight: Int get() = viewportX + viewportWidth
    val viewportBottom: Int get() = viewportY + viewportHeight

    val outputAspectRatio: Float
        get() = if (viewportHeight <= 0) 0f else viewportWidth.toFloat() / viewportHeight.toFloat()

    /** Fraction of the target panel area covered by the active viewport. */
    val fillRatio: Float
        get() = if (targetWidth <= 0 || targetHeight <= 0) {
            0f
        } else {
            (viewportWidth.toLong() * viewportHeight.toLong()).toFloat() /
                (targetWidth.toLong() * targetHeight.toLong()).toFloat()
        }

    /** Number of unscaled source pixels lost to overscan on the wider axis. */
    val croppedSourcePixels: Int
        get() {
            if (!overscanCropped) return 0
            val scaledW = displayWidth * scaleFactor
            val scaledH = displayHeight * scaleFactor
            val cropX = max(0, scaledW - viewportWidth).toFloat() / scaleFactor
            val cropY = max(0, scaledH - viewportHeight).toFloat() / scaleFactor
            return kotlin.math.ceil(max(cropX, cropY)).toInt()
        }

    private val displayWidth: Int get() = if (rotated) sourceHeight else sourceWidth
    private val displayHeight: Int get() = if (rotated) sourceWidth else sourceHeight

    companion object {
        /** Maximum fraction of one axis that overscan crop may remove (10%). */
        const val MAX_OVERSCAN_CROP_FRACTION: Float = 0.10f
    }
}

internal fun integerScaleBase(
    nativeW: Int,
    nativeH: Int,
    targetW: Int,
    targetH: Int,
    allowOverscanCrop: Boolean,
): IntegerScaleResult {
    val sw = nativeW.coerceAtLeast(1)
    val sh = nativeH.coerceAtLeast(1)
    val tw = targetW.coerceAtLeast(1)
    val th = targetH.coerceAtLeast(1)

    // Vertical TATE frames (portrait) are rotated 90° to fit a landscape panel.
    val rotate = sh > sw
    val dw = if (rotate) sh else sw
    val dh = if (rotate) sw else sh

    var scale = max(1, min(tw / dw, th / dh))

    if (allowOverscanCrop) {
        val maxCrop = IntegerScaleResult.MAX_OVERSCAN_CROP_FRACTION.toDouble()
        var guard = 0
        while (guard < 16) {
            val candidate = scale + 1
            val candW = dw.toDouble() * candidate
            val candH = dh.toDouble() * candidate
            val cropFractionW = max(0.0, candW - tw) / candW
            val cropFractionH = max(0.0, candH - th) / candH
            if (max(cropFractionW, cropFractionH) <= maxCrop + 1e-7) {
                scale = candidate
                guard++
            } else {
                break
            }
        }
    }

    val scaledW = (dw.toLong() * scale.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val scaledH = (dh.toLong() * scale.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val viewportW = min(scaledW, tw)
    val viewportH = min(scaledH, th)
    val x = (tw - viewportW) / 2
    val y = (th - viewportH) / 2

    val overscan = scaledW > tw || scaledH > th
    val nativeAspect = dw.toFloat() / dh.toFloat()
    val viewportAspect = viewportW.toFloat() / viewportH.toFloat()
    val aspectError = if (nativeAspect > 0f) abs(viewportAspect / nativeAspect - 1f) * 100f else 0f
    val cropW = max(0, scaledW - tw).toFloat() / scaledW.coerceAtLeast(1)
    val cropH = max(0, scaledH - th).toFloat() / scaledH.coerceAtLeast(1)
    val croppedPercent = max(cropW, cropH) * 100f

    return IntegerScaleResult(
        sourceWidth = sw,
        sourceHeight = sh,
        targetWidth = tw,
        targetHeight = th,
        scaleFactor = scale,
        viewportWidth = viewportW,
        viewportHeight = viewportH,
        viewportX = x,
        viewportY = y,
        rotationDegrees = if (rotate) 90 else 0,
        aspectErrorPercent = aspectError,
        darErrorPercent = 0f,
        overscanCropped = overscan,
        croppedSourcePercent = croppedPercent,
        nativeAspectRatio = nativeAspect,
    )
}

internal fun integerScaleForSystem(
    system: RetroConsoleSystem,
    targetW: Int,
    targetH: Int,
    allowOverscanCrop: Boolean,
): IntegerScaleResult {
    val base = integerScaleBase(
        nativeW = system.nativeWidth,
        nativeH = system.nativeHeight,
        targetW = targetW,
        targetH = targetH,
        allowOverscanCrop = allowOverscanCrop,
    )
    val desiredAspect = if (base.rotated) 1f / system.displayAspectRatio else system.displayAspectRatio
    val viewportAspect = base.outputAspectRatio
    val darError = if (desiredAspect > 0f && viewportAspect > 0f) {
        abs(viewportAspect / desiredAspect - 1f) * 100f
    } else {
        0f
    }
    return base.copy(darErrorPercent = darError)
}

/** Pixel-sharp integer scaling for raw native dimensions on Aura's 1920×1200 panel. */
fun computeIntegerScale(
    nativeW: Int,
    nativeH: Int,
    targetW: Int = 1920,
    targetH: Int = 1200,
    allowOverscanCrop: Boolean = false,
): IntegerScaleResult = integerScaleBase(nativeW, nativeH, targetW, targetH, allowOverscanCrop)

/** Integer scaling + TATE rotation + CRT DAR error for a console preset. */
fun computeIntegerScale(
    system: RetroConsoleSystem,
    targetW: Int = 1920,
    targetH: Int = 1200,
    allowOverscanCrop: Boolean = false,
): IntegerScaleResult = integerScaleForSystem(system, targetW, targetH, allowOverscanCrop)

// ── CRT barrel distortion UV mapping ────────────────────────────────────────

private fun positiveCurvature(k: Float): Float =
    if (k.isFinite()) k.coerceIn(-CrtShaderParams.MAX_BARREL_CURVATURE, CrtShaderParams.MAX_BARREL_CURVATURE) else 0f

/**
 * Barrels a flat source UV through a CRT tube face. Center (0.5, 0.5) is a
 * fixed point; `kx`/`ky` independently bend horizontal / vertical axes with
 * radius² normalized so the corners sit at r² = 1. Corners map slightly
 * outside [0, 1], which the shader renders as transparent additive black.
 */
fun distortUv(u: Float, v: Float, kx: Float, ky: Float): Pair<Float, Float> {
    val su = if (u.isFinite()) u else 0.5f
    val sv = if (v.isFinite()) v else 0.5f
    val cx = positiveCurvature(kx)
    val cy = positiveCurvature(ky)
    if (cx == 0f && cy == 0f) return su to sv
    val nx = su * 2f - 1f
    val ny = sv * 2f - 1f
    val r2 = (nx * nx + ny * ny) * 0.5f
    val dx = nx * (1f + cx * r2)
    val dy = ny * (1f + cy * r2)
    return (dx * 0.5f + 0.5f) to (dy * 0.5f + 0.5f)
}

/**
 * Numerically inverts [distortUv] with 2D Newton iterations so a screen-space
 * UV can be mapped back to the flat framebuffer UV. Returns (0.5, 0.5) only if
 * the inputs are non-finite; curvature is clamped identically to [distortUv].
 */
fun undistortUv(u: Float, v: Float, kx: Float, ky: Float): Pair<Float, Float> {
    val targetU = if (u.isFinite()) u else 0.5f
    val targetV = if (v.isFinite()) v else 0.5f
    val kxSafe = positiveCurvature(kx)
    val kySafe = positiveCurvature(ky)
    if (kxSafe == 0f && kySafe == 0f) return targetU to targetV

    val tx = targetU * 2f - 1f
    val ty = targetV * 2f - 1f
    var nx = tx
    var ny = ty

    repeat(16) {
        val r2 = (nx * nx + ny * ny) * 0.5f
        val fx = nx * (1f + kxSafe * r2) - tx
        val fy = ny * (1f + kySafe * r2) - ty
        if (fx * fx + fy * fy < 1e-12f) {
            return (nx * 0.5f + 0.5f) to (ny * 0.5f + 0.5f)
        }
        val j11 = 1f + kxSafe * (1.5f * nx * nx + 0.5f * ny * ny)
        val j12 = kxSafe * nx * ny
        val j21 = kySafe * nx * ny
        val j22 = 1f + kySafe * (0.5f * nx * nx + 1.5f * ny * ny)
        val det = j11 * j22 - j12 * j21
        if (!det.isFinite() || abs(det) < 1e-8f) return@repeat
        val stepX = (fx * j22 - fy * j12) / det
        val stepY = (fy * j11 - fx * j21) / det
        nx -= stepX
        ny -= stepY
        if (stepX * stepX + stepY * stepY < 1e-12f) {
            return (nx * 0.5f + 0.5f) to (ny * 0.5f + 0.5f)
        }
    }
    return (nx * 0.5f + 0.5f) to (ny * 0.5f + 0.5f)
}

/** Max absolute UV error of undistort(distort(uv)) — 0 means exact inverse. */
fun inverseDistortionError(u: Float, v: Float, kx: Float, ky: Float): Float {
    val distorted = distortUv(u, v, kx, ky)
    val recovered = undistortUv(distorted.first, distorted.second, kx, ky)
    return max(abs(recovered.first - u), abs(recovered.second - v))
}

/**
 * True when a flat source UV lands inside [0, 1]² after barrel distortion.
 * Source corners bulge past the curved tube edge (transparent black) while
 * the center and mid-edges stay visible.
 */
fun uvSurvivesBarrelDistortion(u: Float, v: Float, kx: Float, ky: Float): Boolean {
    val distorted = distortUv(u, v, kx, ky)
    return distorted.first in 0f..1f && distorted.second in 0f..1f
}

// ── Scanline & additive luminance profile ───────────────────────────────────

/**
 * Multiplicative scanline gain in [1 - intensity, 1]. At `scanlinePhase = 0`
 * the top of the frame starts at a bright beam center and gaps fall halfway
 * between scanlines. Pure black is never lifted by this gain.
 */
fun evaluateScanlineProfile(
    v: Float,
    params: CrtShaderParams,
    scanlinePhase: Float = 0f,
): Float {
    val p = params.normalized()
    val sv = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
    val phase = if (scanlinePhase.isFinite()) scanlinePhase else 0f
    if (p.scanlineIntensity <= 0f) return 1f
    val count = p.scanlineCount.coerceAtLeast(1)
    val beam = 0.5f + 0.5f * cos((2.0 * PI * (sv * count + phase)).toFloat())
    val shaped = beam.coerceIn(0f, 1f).pow(1.6f)
    return (1f - p.scanlineIntensity * (1f - shaped)).coerceIn(0f, 1f)
}

/** Multiplicative vignette gain; center = 1, corners darken by [strength]. */
fun evaluateVignetteGain(u: Float, v: Float, strength: Float): Float {
    val s = strength.clampFinite(0f, 0f, 1f)
    if (s <= 0f) return 1f
    val su = if (u.isFinite()) u.coerceIn(0f, 1f) else 0.5f
    val sv = if (v.isFinite()) v.coerceIn(0f, 1f) else 0.5f
    val nx = su * 2f - 1f
    val ny = sv * 2f - 1f
    val r2 = (nx * nx + ny * ny) * 0.5f
    return (1f - s * r2).coerceIn(0f, 1f)
}

/**
 * Evaluates one additive CRT pixel's luminance.
 *
 * XREAL Aura's X Prism is additive: #000000 is physically transparent. This
 * evaluator therefore guarantees `0 in -> 0 out` — no bloom, halation or
 * vignette term can raise the black floor, and [CrtShaderParams.additiveBlackFloor]
 * is forced to 0. Neighbor bloom only contributes when the neighbor itself is lit.
 */
fun evaluateAdditiveScanlineLuminance(
    sourceLuminance: Float,
    v: Float,
    params: CrtShaderParams,
    scanlinePhase: Float = 0f,
    neighborBloomLuminance: Float = 0f,
): Float {
    val base = if (sourceLuminance.isFinite()) sourceLuminance.coerceIn(0f, 16f) else 0f
    val neighbor = if (neighborBloomLuminance.isFinite()) neighborBloomLuminance.coerceIn(0f, 16f) else 0f
    if (base <= 0f && neighbor <= 0f) return 0f
    val p = params.normalized()
    val gain = evaluateScanlineProfile(v, p, scanlinePhase)
    val bloom = neighbor * p.bloomStrength
    val lum = (base + bloom) * gain
    return if (lum > 0f) lum.coerceAtMost(16f) else 0f
}

/** Phosphor persistence decay after [elapsedMs]; 1.0 at 0 ms, decays exponentially. */
fun phosphorPersistenceWeight(elapsedMs: Float, persistenceMs: Float): Float {
    val elapsed = if (elapsedMs.isFinite()) elapsedMs.coerceAtLeast(0f) else 0f
    val persistence = if (persistenceMs.isFinite()) persistenceMs.coerceAtLeast(0f) else 0f
    if (persistence <= 0f) return if (elapsed <= 0f) 1f else 0f
    return exp((-elapsed / persistence).toDouble()).toFloat().coerceIn(0f, 1f)
}

// ── 120 Hz Black Frame Insertion cadence ────────────────────────────────────

/** One 120 Hz panel tick decision produced by [BfiCadenceScheduler]. */
data class BfiFramePlan(
    val panelTick: Long,
    val sourceFrameIndex: Long,
    val bfiActive: Boolean,
    val lit: Boolean,
    val blackFrame: Boolean,
    val dutyCycle: Float,
    val desiredBoost: Float,
    val appliedBoost: Float,
    val contentPeakNits: Float,
    val compensatedPeakNits: Float,
    val flickerSafetySuppressed: Boolean,
    val photosensitivityWarning: Boolean,
) {
    val boostCapped: Boolean get() = appliedBoost + 1e-4f < desiredBoost

    /** Luminance multiplier applied to the source frame on this tick (0 on black frames). */
    val litGain: Float get() = if (lit) appliedBoost else 0f
}

/**
 * 120 Hz Black Frame Insertion cadence scheduler.
 *
 * At 120 Hz panel refresh, 60 Hz retro content alternates lit/black frames
 * (50% duty) so each source frame is visible for ~8.3 ms and black for ~8.3 ms,
 * cutting sample-and-hold motion blur. Brightness is compensated by boosting
 * the lit frame up to Aura's 1050-nit micro-OLED peak. 50 Hz PAL content uses
 * a 2.4-tick cadence (41.7% duty) and is capped at 1050 nits.
 *
 * When the epilepsy / flicker safety toggle is enabled, BFI is suppressed
 * entirely (every tick lit, no strobing).
 */
class BfiCadenceScheduler(
    val panelRefreshHz: Float = AuraHardwareProfile.MAX_REFRESH_HZ.toFloat(),
    val peakNits: Float = AuraHardwareProfile.PEAK_NITS.toFloat(),
) {
    private val safePanelHz: Float = panelRefreshHz.clampFinite(DEFAULT_PANEL_HZ, 30f, 240f)

    private val safePeakNits: Float = peakNits.clampFinite(
        AuraHardwareProfile.PEAK_NITS.toFloat(),
        1f,
        AuraHardwareProfile.PEAK_NITS.toFloat(),
    )

    fun plan(
        panelTick: Long,
        nativeRefreshHz: Float,
        contentPeakNits: Float = safePeakNits / 2f,
        bfiEnabled: Boolean = true,
        flickerSafetyEnabled: Boolean = false,
    ): BfiFramePlan {
        val tick = panelTick.coerceAtLeast(0L)
        val nativeHz = nativeRefreshHz.clampFinite(60f, 1f, safePanelHz)
        val baseNits = contentPeakNits.clampFinite(safePeakNits / 2f, 1f, safePeakNits)
        val framesPerSource = safePanelHz / nativeHz
        val sourceFrame = floor(
            tick.toDouble() * nativeHz.toDouble() / safePanelHz.toDouble() + 1e-9,
        ).toLong()
        val localTicks = tick.toDouble() -
            sourceFrame.toDouble() * safePanelHz.toDouble() / nativeHz.toDouble()

        val canInsertBlack = nativeHz < safePanelHz * 0.999f
        val active = bfiEnabled && !flickerSafetyEnabled && canInsertBlack

        if (!active) {
            val suppressed = bfiEnabled && flickerSafetyEnabled
            return BfiFramePlan(
                panelTick = tick,
                sourceFrameIndex = sourceFrame,
                bfiActive = false,
                lit = true,
                blackFrame = false,
                dutyCycle = 1f,
                desiredBoost = 1f,
                appliedBoost = 1f,
                contentPeakNits = baseNits,
                compensatedPeakNits = baseNits,
                flickerSafetySuppressed = suppressed,
                photosensitivityWarning = false,
            )
        }

        val duty = (nativeHz / safePanelHz).coerceIn(0.0001f, 1f)
        val desiredBoost = 1f / duty
        val lit = localTicks < 1.0 - 1e-6
        val boostCap = (safePeakNits / baseNits).coerceAtLeast(1f)
        val appliedBoost = desiredBoost.coerceAtMost(boostCap).coerceAtLeast(1f)
        val compensated = (baseNits * appliedBoost).coerceAtMost(safePeakNits)

        return BfiFramePlan(
            panelTick = tick,
            sourceFrameIndex = sourceFrame,
            bfiActive = true,
            lit = lit,
            blackFrame = !lit,
            dutyCycle = duty,
            desiredBoost = desiredBoost,
            appliedBoost = appliedBoost,
            contentPeakNits = baseNits,
            compensatedPeakNits = compensated,
            flickerSafetySuppressed = false,
            photosensitivityWarning = true,
        )
    }

    /** Fraction of panel ticks that show a lit frame for the given native refresh. */
    fun dutyCycle(nativeRefreshHz: Float): Float {
        val nativeHz = nativeRefreshHz.clampFinite(60f, 1f, safePanelHz)
        return (nativeHz / safePanelHz).coerceIn(0.0001f, 1f)
    }

    /** Applied brightness compensation boost (capped at the panel's peak nits). */
    fun brightnessCompensation(
        nativeRefreshHz: Float,
        contentPeakNits: Float = safePeakNits / 2f,
    ): Float = plan(
        panelTick = 0L,
        nativeRefreshHz = nativeRefreshHz,
        contentPeakNits = contentPeakNits,
        bfiEnabled = true,
        flickerSafetyEnabled = false,
    ).appliedBoost

    /** Lit/black pattern for the first [ticks] panel ticks. */
    fun cadencePattern(
        nativeRefreshHz: Float,
        ticks: Int = 12,
        contentPeakNits: Float = safePeakNits / 2f,
        bfiEnabled: Boolean = true,
        flickerSafetyEnabled: Boolean = false,
    ): List<Boolean> = (0 until ticks.coerceAtLeast(0)).map { tick ->
        plan(
            panelTick = tick.toLong(),
            nativeRefreshHz = nativeRefreshHz,
            contentPeakNits = contentPeakNits,
            bfiEnabled = bfiEnabled,
            flickerSafetyEnabled = flickerSafetyEnabled,
        ).lit
    }

    companion object {
        const val DEFAULT_PANEL_HZ: Float = 120f
        const val MAX_COMPENSATED_NITS: Float = 1050f
    }
}

// ── Arcade cabinet bezels ───────────────────────────────────────────────────

/** Additive-safe cabinet bezel presets surrounding the CRT viewport. */
@Serializable
enum class ArcadeCabinetBezel(
    val wire: String,
    val label: String,
    val accentArgb: Long,
    val borderWidthPx: Float,
    val cornerRadiusPx: Float,
    val glassReflectionStrength: Float,
    val bezelOpacity: Float,
    val additiveTransparent: Boolean,
    val neonGlow: Boolean = false,
) {
    NEON_TOKYO_CANDY(
        wire = "neon_tokyo_candy",
        label = "Neon Tokyo Candy",
        accentArgb = 0xFFFF2E88L,
        borderWidthPx = 44f,
        cornerRadiusPx = 28f,
        glassReflectionStrength = 0.35f,
        bezelOpacity = 0.92f,
        additiveTransparent = false,
        neonGlow = true,
    ),
    SONY_PVM_20M4U(
        wire = "sony_pvm_20m4u",
        label = "Sony PVM-20M4U",
        accentArgb = 0xFF3A9F5FL,
        borderWidthPx = 36f,
        cornerRadiusPx = 12f,
        glassReflectionStrength = 0.12f,
        bezelOpacity = 0.96f,
        additiveTransparent = false,
        neonGlow = false,
    ),
    WOODGRAIN_80S(
        wire = "woodgrain_80s",
        label = "Woodgrain '80s",
        accentArgb = 0xFF8B5A2BL,
        borderWidthPx = 52f,
        cornerRadiusPx = 22f,
        glassReflectionStrength = 0.08f,
        bezelOpacity = 0.98f,
        additiveTransparent = false,
        neonGlow = false,
    ),
    CYBER_PRISM_GLASS(
        wire = "cyber_prism_glass",
        label = "Cyber Prism Glass",
        accentArgb = 0xFF7C5CFFL,
        borderWidthPx = 28f,
        cornerRadiusPx = 18f,
        glassReflectionStrength = 0.62f,
        bezelOpacity = 0.48f,
        additiveTransparent = false,
        neonGlow = true,
    ),
    BEZEL_FREE_ADDITIVE(
        wire = "bezel_free_additive",
        label = "Bezel-Free Additive",
        accentArgb = 0xFF000000L,
        borderWidthPx = 0f,
        cornerRadiusPx = 0f,
        glassReflectionStrength = 0f,
        bezelOpacity = 0f,
        additiveTransparent = true,
        neonGlow = false,
    ),
    ;

    val hasBezel: Boolean get() = !additiveTransparent && borderWidthPx > 0f

    val accentHex: String
        get() = "#" + (accentArgb and 0xFFFFFFL).toString(16).uppercase().padStart(6, '0')

    companion object {
        fun fromWire(raw: String?): ArcadeCabinetBezel? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }

        fun additivePresets(): List<ArcadeCabinetBezel> = entries.filter { it.additiveTransparent }
    }
}

// ── Engine state ────────────────────────────────────────────────────────────

/** Snapshot of the retro CRT arcade engine. */
data class RetroArcadeState(
    val system: RetroConsoleSystem = RetroConsoleSystem.NES,
    val shaderParams: CrtShaderParams = CrtShaderParams(),
    val phosphorMask: CrtPhosphorMask = CrtPhosphorMask.NONE,
    val bezel: ArcadeCabinetBezel = ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE,
    val targetWidth: Int = RetroCrtArcadeEngine.DEFAULT_TARGET_WIDTH,
    val targetHeight: Int = RetroCrtArcadeEngine.DEFAULT_TARGET_HEIGHT,
    val allowOverscanCrop: Boolean = false,
    val palModeEnabled: Boolean = false,
    val flickerSafetyEnabled: Boolean = false,
    val contentPeakNits: Float = AuraHardwareProfile.PEAK_NITS / 2f,
    val scale: IntegerScaleResult = computeIntegerScale(256, 240),
    val bfiTick: Long = 0L,
    val lastBfiFrame: BfiFramePlan? = null,
) {
    /** Native source refresh including optional 50 Hz PAL mode. */
    val effectiveRefreshHz: Float get() = system.refreshRateHz(palModeEnabled)

    val bfiRequested: Boolean get() = shaderParams.bfi120HzEnabled

    val bfiActive: Boolean get() = lastBfiFrame?.bfiActive == true

    val bfiLit: Boolean get() = lastBfiFrame?.lit ?: true

    val brightnessBoost: Float get() = lastBfiFrame?.appliedBoost ?: 1f

    val compensatedPeakNits: Float get() = lastBfiFrame?.compensatedPeakNits ?: contentPeakNits

    val photosensitivityWarning: Boolean
        get() = lastBfiFrame?.photosensitivityWarning == true ||
            (shaderParams.bfi120HzEnabled && !flickerSafetyEnabled)

    val isTateRotated: Boolean get() = scale.rotated

    /** Additive micro-OLED contract: pure black must map to transparent. */
    val additiveBlackFloor: Float get() = CrtShaderParams.ADDITIVE_BLACK_FLOOR

    val summaryLabel: String
        get() = buildString {
            append(system.label)
            append(" · ")
            append(system.nativeWidth).append("×").append(system.nativeHeight)
            append(" @ ").append(effectiveRefreshHz).append("Hz")
            if (scale.rotated) append(" · TATE 90°")
            append(" · ").append(scale.scaleFactor).append("× (")
            append(scale.viewportWidth).append("×").append(scale.viewportHeight).append(")")
            append(" · ").append(phosphorMask.label)
            append(" · ").append(bezel.label)
            if (palModeEnabled) append(" · PAL 50Hz")
        }
}

/**
 * Retro Spatial Arcade CRT Shader, Scanline & Cabinet Bezel Engine.
 *
 * Drives a [StateFlow] of [RetroArcadeState] and packs a std140-compatible
 * 32-float (8 × vec4) uniform buffer via [packShaderUniforms] for the GLSL /
 * WGSL CRT post-process pass. Every visual term is additive-safe: the black
 * floor is pinned at 0 so #000000 stays transparent on Aura's waveguides.
 */
class RetroCrtArcadeEngine(
    initialSystem: RetroConsoleSystem = RetroConsoleSystem.NES,
    initialBezel: ArcadeCabinetBezel = initialSystem.defaultBezel,
    targetWidth: Int = DEFAULT_TARGET_WIDTH,
    targetHeight: Int = DEFAULT_TARGET_HEIGHT,
    allowOverscanCrop: Boolean = false,
    initialParams: CrtShaderParams? = initialSystem.defaultShaderParams(),
    initialMask: CrtPhosphorMask = initialSystem.defaultPhosphorMask,
    palModeEnabled: Boolean = false,
    flickerSafetyEnabled: Boolean = false,
    contentPeakNits: Float = AuraHardwareProfile.PEAK_NITS / 2f,
    val bfiScheduler: BfiCadenceScheduler = BfiCadenceScheduler(),
) {
    private val _state = MutableStateFlow(
        deriveState(
            RetroArcadeState(
                system = initialSystem,
                shaderParams = (initialParams ?: initialSystem.defaultShaderParams()).normalized(),
                phosphorMask = initialMask,
                bezel = initialBezel,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                allowOverscanCrop = allowOverscanCrop,
                palModeEnabled = palModeEnabled,
                flickerSafetyEnabled = flickerSafetyEnabled,
                contentPeakNits = contentPeakNits,
                bfiTick = 0L,
                lastBfiFrame = null,
            ),
        ),
    )

    val state: StateFlow<RetroArcadeState> = _state

    val current: RetroArcadeState get() = _state.value

    private fun deriveState(state: RetroArcadeState): RetroArcadeState {
        val sanitized = state.copy(
            targetWidth = state.targetWidth.coerceIn(MIN_TARGET_PX, MAX_TARGET_PX),
            targetHeight = state.targetHeight.coerceIn(MIN_TARGET_PX, MAX_TARGET_PX),
            contentPeakNits = state.contentPeakNits.clampFinite(
                AuraHardwareProfile.PEAK_NITS / 2f,
                1f,
                AuraHardwareProfile.PEAK_NITS.toFloat(),
            ),
            shaderParams = state.shaderParams.normalized(),
        )
        val scale = integerScaleForSystem(
            system = sanitized.system,
            targetW = sanitized.targetWidth,
            targetH = sanitized.targetHeight,
            allowOverscanCrop = sanitized.allowOverscanCrop,
        )
        val plan = bfiScheduler.plan(
            panelTick = sanitized.bfiTick,
            nativeRefreshHz = sanitized.effectiveRefreshHz,
            contentPeakNits = sanitized.contentPeakNits,
            bfiEnabled = sanitized.shaderParams.bfi120HzEnabled,
            flickerSafetyEnabled = sanitized.flickerSafetyEnabled,
        )
        return sanitized.copy(scale = scale, lastBfiFrame = plan)
    }

    private fun update(transform: (RetroArcadeState) -> RetroArcadeState): RetroArcadeState {
        val next = deriveState(transform(_state.value))
        _state.value = next
        return next
    }

    // ── Preset & geometry selection ─────────────────────────────────────────

    /**
     * Switches the active retro console preset. By default this also applies
     * the system's CRT shader starting point, default phosphor mask and default
     * cabinet bezel. Pass `false` to keep user-tuned parameters.
     */
    fun selectSystem(
        system: RetroConsoleSystem,
        resetShaderPreset: Boolean = true,
        resetBezel: Boolean = true,
        resetPhosphorMask: Boolean = true,
    ): RetroArcadeState = update { state ->
        state.copy(
            system = system,
            shaderParams = if (resetShaderPreset) system.defaultShaderParams() else state.shaderParams,
            phosphorMask = if (resetPhosphorMask) system.defaultPhosphorMask else state.phosphorMask,
            bezel = if (resetBezel) system.defaultBezel else state.bezel,
        )
    }

    fun setTargetResolution(width: Int, height: Int): RetroArcadeState =
        update { it.copy(targetWidth = width, targetHeight = height) }

    fun setAllowOverscanCrop(enabled: Boolean): RetroArcadeState =
        update { it.copy(allowOverscanCrop = enabled) }

    fun setPalMode(enabled: Boolean): RetroArcadeState =
        update { it.copy(palModeEnabled = enabled) }

    /** Integer scale for the current (or supplied) configuration. */
    fun computeScale(
        system: RetroConsoleSystem = current.system,
        targetWidth: Int = current.targetWidth,
        targetHeight: Int = current.targetHeight,
        allowOverscanCrop: Boolean = current.allowOverscanCrop,
    ): IntegerScaleResult = integerScaleForSystem(
        system = system,
        targetW = targetWidth.coerceIn(MIN_TARGET_PX, MAX_TARGET_PX),
        targetH = targetHeight.coerceIn(MIN_TARGET_PX, MAX_TARGET_PX),
        allowOverscanCrop = allowOverscanCrop,
    )

    // ── Shader parameters ───────────────────────────────────────────────────

    fun setShaderParams(params: CrtShaderParams): RetroArcadeState =
        update { it.copy(shaderParams = params.normalized()) }

    fun updateShaderParams(transform: (CrtShaderParams) -> CrtShaderParams): RetroArcadeState =
        update { it.copy(shaderParams = transform(it.shaderParams).normalized()) }

    fun setScanlineIntensity(intensity: Float): RetroArcadeState =
        updateShaderParams { it.copy(scanlineIntensity = intensity) }

    fun setScanlineCount(count: Int): RetroArcadeState =
        updateShaderParams { it.copy(scanlineCount = count) }

    fun setBloomStrength(strength: Float): RetroArcadeState =
        updateShaderParams { it.copy(bloomStrength = strength) }

    fun setHalationRadius(radiusPx: Float): RetroArcadeState =
        updateShaderParams { it.copy(halationRadius = radiusPx) }

    fun setBarrelCurvature(kx: Float, ky: Float = kx): RetroArcadeState =
        updateShaderParams { it.copy(barrelCurvatureX = kx, barrelCurvatureY = ky) }

    fun setVignetteStrength(strength: Float): RetroArcadeState =
        updateShaderParams { it.copy(vignetteStrength = strength) }

    fun setConvergenceShift(shiftPx: Float): RetroArcadeState =
        updateShaderParams { it.copy(convergenceShiftPx = shiftPx) }

    fun setPhosphorPersistenceMs(persistenceMs: Float): RetroArcadeState =
        updateShaderParams { it.copy(phosphorPersistenceMs = persistenceMs) }

    fun setPhosphorMask(mask: CrtPhosphorMask): RetroArcadeState =
        update { it.copy(phosphorMask = mask) }

    fun setBezel(bezel: ArcadeCabinetBezel): RetroArcadeState =
        update { it.copy(bezel = bezel) }

    // ── BFI 120 Hz + flicker safety ─────────────────────────────────────────

    fun setBfiEnabled(enabled: Boolean): RetroArcadeState =
        update { it.copy(shaderParams = it.shaderParams.copy(bfi120HzEnabled = enabled).normalized()) }

    /**
     * Epilepsy / flicker safety guard. When enabled, BFI black-frame insertion
     * is suppressed and every 120 Hz panel tick stays lit (no strobing).
     */
    fun setFlickerSafetyEnabled(enabled: Boolean): RetroArcadeState =
        update { it.copy(flickerSafetyEnabled = enabled) }

    /** Alias for [setFlickerSafetyEnabled] using the epilepsy-safety wording. */
    fun setEpilepsySafetyEnabled(enabled: Boolean): RetroArcadeState =
        setFlickerSafetyEnabled(enabled)

    fun toggleFlickerSafety(): RetroArcadeState =
        update { it.copy(flickerSafetyEnabled = !it.flickerSafetyEnabled) }

    fun setContentPeakNits(nits: Float): RetroArcadeState =
        update { it.copy(contentPeakNits = nits) }

    /** Pure query of the BFI plan at [panelTick] using the current parameters. */
    fun planBfiFrame(
        panelTick: Long = current.bfiTick,
        nativeRefreshHz: Float = current.effectiveRefreshHz,
        bfiEnabled: Boolean = current.bfiRequested,
        flickerSafetyEnabled: Boolean = current.flickerSafetyEnabled,
    ): BfiFramePlan = bfiScheduler.plan(
        panelTick = panelTick,
        nativeRefreshHz = nativeRefreshHz,
        contentPeakNits = current.contentPeakNits,
        bfiEnabled = bfiEnabled,
        flickerSafetyEnabled = flickerSafetyEnabled,
    )

    /** Advances the 120 Hz BFI cadence by [ticks] panel frames (default 1). */
    fun advanceBfiTick(ticks: Int = 1): BfiFramePlan {
        val step = ticks.coerceAtLeast(0)
        val next = update { it.copy(bfiTick = it.bfiTick + step.toLong()) }
        return next.lastBfiFrame ?: planBfiFrame(next.bfiTick)
    }

    fun nextBfiFrame(): BfiFramePlan = advanceBfiTick(1)

    fun resetBfiCadence(): RetroArcadeState = update { it.copy(bfiTick = 0L) }

    // ── Uniform packing ─────────────────────────────────────────────────────

    /** Packs the current state into the 32-float std140 uniform buffer. */
    fun packShaderUniforms(): FloatArray = packShaderUniforms(_state.value)

    fun distortCurrentUv(u: Float, v: Float): Pair<Float, Float> =
        distortUv(u, v, current.shaderParams.barrelCurvatureX, current.shaderParams.barrelCurvatureY)

    companion object {
        const val DEFAULT_TARGET_WIDTH: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_W
        const val DEFAULT_TARGET_HEIGHT: Int = AuraHardwareProfile.RESOLUTION_PER_EYE_H
        const val MIN_TARGET_PX: Int = 64
        const val MAX_TARGET_PX: Int = 7680

        const val UNIFORM_FLOAT_COUNT: Int = 32
        const val UNIFORM_VEC4_COUNT: Int = 8

        const val U_SCANLINE_INTENSITY: Int = 0
        const val U_SCANLINE_COUNT: Int = 1
        const val U_BLOOM_STRENGTH: Int = 2
        const val U_HALATION_RADIUS: Int = 3
        const val U_BARREL_CURVATURE_X: Int = 4
        const val U_BARREL_CURVATURE_Y: Int = 5
        const val U_VIGNETTE_STRENGTH: Int = 6
        const val U_CONVERGENCE_SHIFT_PX: Int = 7
        const val U_PHOSPHOR_PERSISTENCE_MS: Int = 8
        const val U_ADDITIVE_BLACK_FLOOR: Int = 9
        const val U_BFI_ENABLED: Int = 10
        const val U_PHOSPHOR_MASK_CODE: Int = 11
        const val U_NATIVE_WIDTH: Int = 12
        const val U_NATIVE_HEIGHT: Int = 13
        const val U_VIEWPORT_X: Int = 14
        const val U_VIEWPORT_Y: Int = 15
        const val U_VIEWPORT_WIDTH: Int = 16
        const val U_VIEWPORT_HEIGHT: Int = 17
        const val U_ROTATION_RADIANS: Int = 18
        const val U_SCALE_FACTOR: Int = 19
        const val U_PIXEL_ASPECT_RATIO: Int = 20
        const val U_DISPLAY_ASPECT_RATIO: Int = 21
        const val U_TARGET_WIDTH: Int = 22
        const val U_TARGET_HEIGHT: Int = 23
        const val U_BEZEL_BORDER_PX: Int = 24
        const val U_BEZEL_CORNER_RADIUS_PX: Int = 25
        const val U_BEZEL_ACCENT_R: Int = 26
        const val U_BEZEL_ACCENT_G: Int = 27
        const val U_BEZEL_ACCENT_B: Int = 28
        const val U_BEZEL_GLASS_REFLECTION: Int = 29
        const val U_BEZEL_ADDITIVE_FLAG: Int = 30
        const val U_BFI_LIT: Int = 31

        val UNIFORM_NAMES: List<String> = listOf(
            "uScanlineIntensity",
            "uScanlineCount",
            "uBloomStrength",
            "uHalationRadius",
            "uBarrelCurvatureX",
            "uBarrelCurvatureY",
            "uVignetteStrength",
            "uConvergenceShiftPx",
            "uPhosphorPersistenceMs",
            "uAdditiveBlackFloor",
            "uBfiEnabled",
            "uPhosphorMaskCode",
            "uNativeWidth",
            "uNativeHeight",
            "uViewportX",
            "uViewportY",
            "uViewportWidth",
            "uViewportHeight",
            "uRotationRadians",
            "uScaleFactor",
            "uPixelAspectRatio",
            "uDisplayAspectRatio",
            "uTargetWidth",
            "uTargetHeight",
            "uBezelBorderPx",
            "uBezelCornerRadiusPx",
            "uBezelAccentR",
            "uBezelAccentG",
            "uBezelAccentB",
            "uBezelGlassReflection",
            "uBezelAdditiveFlag",
            "uBfiLit",
        )

        /** GLSL std140 layout matching [packShaderUniforms] float-for-float. */
        val GLSL_UNIFORM_BLOCK: String = """
            layout(std140, binding = 0) uniform RetroCrtUniforms {
                vec4 uScanlineParams;   // intensity, count, bloomStrength, halationRadius
                vec4 uBarrelParams;     // kx, ky, vignetteStrength, convergenceShiftPx
                vec4 uTemporalParams;   // persistenceMs, additiveBlackFloor, bfiEnabled, phosphorMaskCode
                vec4 uNativeViewport;   // nativeW, nativeH, viewportX, viewportY
                vec4 uViewport;         // viewportW, viewportH, rotationRadians, scaleFactor
                vec4 uAspect;           // pixelAspect, displayAspect, targetW, targetH
                vec4 uBezel;            // borderPx, cornerRadiusPx, accentR, accentG
                vec4 uBezelAdditive;    // accentB, glassReflection, additiveFlag, bfiLit
            } uCrt;
        """.trimIndent()

        /** WGSL uniform struct matching [packShaderUniforms] float-for-float. */
        val WGSL_UNIFORM_BLOCK: String = """
            struct RetroCrtUniforms {
                u_scanline_params: vec4<f32>,
                u_barrel_params: vec4<f32>,
                u_temporal_params: vec4<f32>,
                u_native_viewport: vec4<f32>,
                u_viewport: vec4<f32>,
                u_aspect: vec4<f32>,
                u_bezel: vec4<f32>,
                u_bezel_additive: vec4<f32>,
            };
            @group(0) @binding(0) var<uniform> u_crt: RetroCrtUniforms;
        """.trimIndent()

        fun uniformName(index: Int): String = UNIFORM_NAMES.getOrElse(index) { "unknown" }

        /** Companion access to the raw integer scaling calculator. */
        fun computeIntegerScale(
            nativeW: Int,
            nativeH: Int,
            targetW: Int = DEFAULT_TARGET_WIDTH,
            targetH: Int = DEFAULT_TARGET_HEIGHT,
            allowOverscanCrop: Boolean = false,
        ): IntegerScaleResult = integerScaleBase(nativeW, nativeH, targetW, targetH, allowOverscanCrop)

        /** Companion access to the system-aware integer scaling calculator. */
        fun computeIntegerScale(
            system: RetroConsoleSystem,
            targetW: Int = DEFAULT_TARGET_WIDTH,
            targetH: Int = DEFAULT_TARGET_HEIGHT,
            allowOverscanCrop: Boolean = false,
        ): IntegerScaleResult = integerScaleForSystem(system, targetW, targetH, allowOverscanCrop)

        /** Packs [state] into the 32-float std140 uniform buffer. */
        fun packShaderUniforms(state: RetroArcadeState): FloatArray {
            val p = state.shaderParams.normalized()
            val scale = state.scale
            val bezel = state.bezel
            val out = FloatArray(UNIFORM_FLOAT_COUNT)

            out[U_SCANLINE_INTENSITY] = p.scanlineIntensity
            out[U_SCANLINE_COUNT] = p.scanlineCount.toFloat()
            out[U_BLOOM_STRENGTH] = p.bloomStrength
            out[U_HALATION_RADIUS] = p.halationRadius
            out[U_BARREL_CURVATURE_X] = p.barrelCurvatureX
            out[U_BARREL_CURVATURE_Y] = p.barrelCurvatureY
            out[U_VIGNETTE_STRENGTH] = p.vignetteStrength
            out[U_CONVERGENCE_SHIFT_PX] = p.convergenceShiftPx
            out[U_PHOSPHOR_PERSISTENCE_MS] = p.phosphorPersistenceMs
            out[U_ADDITIVE_BLACK_FLOOR] = CrtShaderParams.ADDITIVE_BLACK_FLOOR
            out[U_BFI_ENABLED] = if (p.bfi120HzEnabled) 1f else 0f
            out[U_PHOSPHOR_MASK_CODE] = state.phosphorMask.ordinal.toFloat()

            out[U_NATIVE_WIDTH] = state.system.nativeWidth.toFloat()
            out[U_NATIVE_HEIGHT] = state.system.nativeHeight.toFloat()
            out[U_VIEWPORT_X] = scale.viewportX.toFloat()
            out[U_VIEWPORT_Y] = scale.viewportY.toFloat()
            out[U_VIEWPORT_WIDTH] = scale.viewportWidth.toFloat()
            out[U_VIEWPORT_HEIGHT] = scale.viewportHeight.toFloat()
            out[U_ROTATION_RADIANS] = Math.toRadians(scale.rotationDegrees.toDouble()).toFloat()
            out[U_SCALE_FACTOR] = scale.scaleFactor.toFloat()
            out[U_PIXEL_ASPECT_RATIO] = state.system.pixelAspectRatio
            out[U_DISPLAY_ASPECT_RATIO] = state.system.displayAspectRatio
            out[U_TARGET_WIDTH] = state.targetWidth.toFloat()
            out[U_TARGET_HEIGHT] = state.targetHeight.toFloat()

            out[U_BEZEL_BORDER_PX] = bezel.borderWidthPx
            out[U_BEZEL_CORNER_RADIUS_PX] = bezel.cornerRadiusPx
            val accent = bezel.accentArgb
            out[U_BEZEL_ACCENT_R] = ((accent shr 16) and 0xFFL).toFloat() / 255f
            out[U_BEZEL_ACCENT_G] = ((accent shr 8) and 0xFFL).toFloat() / 255f
            out[U_BEZEL_ACCENT_B] = (accent and 0xFFL).toFloat() / 255f
            out[U_BEZEL_GLASS_REFLECTION] = bezel.glassReflectionStrength
            out[U_BEZEL_ADDITIVE_FLAG] = if (bezel.additiveTransparent) 1f else 0f
            out[U_BFI_LIT] = if (state.lastBfiFrame?.lit ?: true) 1f else 0f
            return out
        }
    }
}

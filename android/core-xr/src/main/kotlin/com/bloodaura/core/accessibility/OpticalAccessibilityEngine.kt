package com.bloodaura.core.accessibility

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Color-vision profile used to select an additive-safe luminous rim palette.
 *
 * XREAL Aura's micro-OLED panels blend additively: `#000000` is transparent,
 * while every lit pixel emits light over the real world. The palette therefore
 * never relies on a solid background, and every foreground ink is chosen to
 * stay separable under the selected deficiency.
 */
enum class ColorVisionProfile {
    STANDARD,
    DEUTERANOPIA,
    PROTANOPIA,
    TRITANOPIA,
    ACHROMATOPSIA,
}

/** Side on which one-handed controls are clustered. */
enum class OneHandedSide {
    NONE,
    LEFT,
    RIGHT,
}

/**
 * Complete accessibility state for the Aura spatial UI.
 *
 * Instances should be normalised through [OpticalAccessibilityEngine] before
 * being applied; [clamped] returns a safe copy with every value in range.
 */
data class OpticalAccessibilityConfig(
    val colorProfile: ColorVisionProfile = ColorVisionProfile.STANDARD,
    val textScale: Float = 1f,
    val highContrastRim: Boolean = false,
    val oneHandedSide: OneHandedSide = OneHandedSide.NONE,
    val reducedMotion: Boolean = false,
    val captionScale: Float = 1f,
    val audioDescriptions: Boolean = false,
    val minimumTapTargetDeg: Float = DEFAULT_MINIMUM_TAP_TARGET_DEG,
) {
    /** Returns a copy with finite, in-range accessibility values. */
    fun clamped(): OpticalAccessibilityConfig = copy(
        textScale = clampFinite(textScale, MIN_TEXT_SCALE, MAX_TEXT_SCALE, 1f),
        captionScale = clampFinite(captionScale, MIN_CAPTION_SCALE, MAX_CAPTION_SCALE, 1f),
        minimumTapTargetDeg = clampFinite(
            minimumTapTargetDeg,
            MIN_TAP_TARGET_DEG,
            MAX_TAP_TARGET_DEG,
            DEFAULT_MINIMUM_TAP_TARGET_DEG,
        ),
    )

    companion object {
        const val MIN_TEXT_SCALE: Float = 0.85f
        const val MAX_TEXT_SCALE: Float = 1.8f
        const val MIN_CAPTION_SCALE: Float = 0.75f
        const val MAX_CAPTION_SCALE: Float = 2.0f
        const val MIN_TAP_TARGET_DEG: Float = 1.5f
        const val MAX_TAP_TARGET_DEG: Float = 8.0f

        /**
         * 2° of visual angle is 64 px at 32 PPD — comfortably above the
         * 48 px minimum touch target while remaining comfortable in the
         * 54° × 34° ergonomic comfort cone.
         */
        const val DEFAULT_MINIMUM_TAP_TARGET_DEG: Float = 2.0f

        private fun clampFinite(value: Float, min: Float, max: Float, fallback: Float): Float =
            if (value.isFinite()) value.coerceIn(min, max) else fallback
    }
}

/** Named accessibility presets. */
enum class AccessibilityPreset(val config: OpticalAccessibilityConfig) {
    DEFAULT(OpticalAccessibilityConfig()),
    LOW_VISION(
        OpticalAccessibilityConfig(
            textScale = 1.4f,
            highContrastRim = true,
            captionScale = 1.35f,
            audioDescriptions = true,
            minimumTapTargetDeg = 2.8f,
        ),
    ),
    ONE_HANDED(
        OpticalAccessibilityConfig(
            textScale = 1.1f,
            oneHandedSide = OneHandedSide.RIGHT,
            minimumTapTargetDeg = 2.6f,
        ),
    ),
    CALM_MOTION(
        OpticalAccessibilityConfig(
            textScale = 1.05f,
            reducedMotion = true,
            captionScale = 1.15f,
        ),
    ),
}

/** Angular tap target after 32 PPD ergonomic inflation. */
data class AngularTapTarget(
    val widthDeg: Float,
    val heightDeg: Float,
    val widthPx: Int,
    val heightPx: Int,
    val inflated: Boolean,
)

/** Luminous additive palette for rim lights and HUD ink. */
data class RimPalette(
    val profile: ColorVisionProfile,
    val primary: String,
    val secondary: String,
    val warning: String,
    val success: String,
    val background: String = AdditiveRimPalette.TRANSPARENT_BACKGROUND,
) {
    /** The four foreground colors in semantic order. */
    val foregrounds: List<String> get() = listOf(primary, secondary, warning, success)
}

/**
 * Computes WCAG AAA luminous colors for additive Micro-OLED optics.
 *
 * Every foreground color keeps at least a 7:1 contrast ratio against the
 * transparent `#000000` background and stays pairwise distinguishable under
 * its target color-vision deficiency. [simulate] implements the Machado 2009
 * severity-1.0 matrices in linear RGB (and luminance-only preservation for
 * achromatopsia) so tests and UI diagnostics can validate separability.
 */
object AdditiveRimPalette {
    /** Additive optics: black emits no light and is fully transparent. */
    const val TRANSPARENT_BACKGROUND: String = "#000000"

    /** WCAG AAA minimum contrast ratio for normal text. */
    const val WCAG_AAA_CONTRAST: Float = 7.0f

    /** WCAG AA minimum contrast ratio for large text / UI components. */
    const val WCAG_AA_CONTRAST: Float = 4.5f

    private val PALETTES: Map<ColorVisionProfile, RimPalette> = mapOf(
        ColorVisionProfile.STANDARD to RimPalette(
            profile = ColorVisionProfile.STANDARD,
            primary = "#3FC8FF",
            secondary = "#E08CFF",
            warning = "#FFD23F",
            success = "#4CE08A",
        ),
        ColorVisionProfile.DEUTERANOPIA to RimPalette(
            profile = ColorVisionProfile.DEUTERANOPIA,
            primary = "#4BB4D2",
            secondary = "#F0E1C3",
            warning = "#C3F01E",
            success = "#78A55A",
        ),
        ColorVisionProfile.PROTANOPIA to RimPalette(
            profile = ColorVisionProfile.PROTANOPIA,
            primary = "#F0D2F0",
            secondary = "#F05AF0",
            warning = "#F0784B",
            success = "#96F01E",
        ),
        ColorVisionProfile.TRITANOPIA to RimPalette(
            profile = ColorVisionProfile.TRITANOPIA,
            primary = "#4BD2F0",
            secondary = "#F0D2E1",
            warning = "#F07878",
            success = "#78B44B",
        ),
        ColorVisionProfile.ACHROMATOPSIA to RimPalette(
            profile = ColorVisionProfile.ACHROMATOPSIA,
            primary = "#FFFFFF",
            secondary = "#C6C6C6",
            warning = "#ABABAB",
            success = "#999999",
        ),
    )

    /** Returns the palette for [profile]. */
    fun forProfile(profile: ColorVisionProfile): RimPalette =
        PALETTES.getValue(profile)

    /** Alias for [forProfile] for callers that prefer `paletteFor`. */
    fun paletteFor(profile: ColorVisionProfile): RimPalette = forProfile(profile)

    /** Parses `#RRGGBB` (or `#RGB`) into RGB components in `0..255`. */
    fun parseRgb(hex: String): IntArray {
        val cleaned = hex.trim().removePrefix("#")
        val expanded = when (cleaned.length) {
            3 -> buildString {
                for (ch in cleaned) {
                    append(ch).append(ch)
                }
            }
            6 -> cleaned
            else -> throw IllegalArgumentException("Expected #RRGGBB color, got '$hex'")
        }
        require(expanded.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            "Expected hexadecimal color, got '$hex'"
        }
        return intArrayOf(
            expanded.substring(0, 2).toInt(16),
            expanded.substring(2, 4).toInt(16),
            expanded.substring(4, 6).toInt(16),
        )
    }

    /** Formats RGB components as uppercase `#RRGGBB`. */
    fun toHex(r: Int, g: Int, b: Int): String = String.format(
        "#%02X%02X%02X",
        r.coerceIn(0, 255),
        g.coerceIn(0, 255),
        b.coerceIn(0, 255),
    )

    /** WCAG relative luminance in `0..1` for a hex color. */
    fun relativeLuminance(hex: String): Float {
        val (r, g, b) = parseRgb(hex)
        return (
            0.2126 * srgbToLinear(r) +
                0.7152 * srgbToLinear(g) +
                0.0722 * srgbToLinear(b)
            ).toFloat()
    }

    /** WCAG contrast ratio between two hex colors in `1..21`. */
    fun contrastRatio(foregroundHex: String, backgroundHex: String = TRANSPARENT_BACKGROUND): Float {
        val l1 = relativeLuminance(foregroundHex)
        val l2 = relativeLuminance(backgroundHex)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /** True when [foregroundHex] reaches WCAG AAA (7:1) against [backgroundHex]. */
    fun meetsWcagAaa(
        foregroundHex: String,
        backgroundHex: String = TRANSPARENT_BACKGROUND,
    ): Boolean = contrastRatio(foregroundHex, backgroundHex) >= WCAG_AAA_CONTRAST

    /** True when [foregroundHex] reaches WCAG AA (4.5:1) against [backgroundHex]. */
    fun meetsWcagAa(
        foregroundHex: String,
        backgroundHex: String = TRANSPARENT_BACKGROUND,
    ): Boolean = contrastRatio(foregroundHex, backgroundHex) >= WCAG_AA_CONTRAST

    /**
     * Simulates how [hex] appears under [profile].
     *
     * Uses Machado, Oliveira & Fernandes (2009) severity-1.0 matrices in
     * linear RGB. Achromatopsia collapses to the WCAG relative luminance.
     */
    fun simulate(hex: String, profile: ColorVisionProfile): String {
        val (r, g, b) = parseRgb(hex)
        if (profile == ColorVisionProfile.STANDARD) return toHex(r, g, b)
        if (profile == ColorVisionProfile.ACHROMATOPSIA) {
            val lum = relativeLuminance(hex).toDouble()
            val gray = linearToSrgb(lum)
            return toHex(gray, gray, gray)
        }
        val linear = doubleArrayOf(srgbToLinear(r), srgbToLinear(g), srgbToLinear(b))
        val matrix = when (profile) {
            ColorVisionProfile.PROTANOPIA -> PROTANOPIA_MATRIX
            ColorVisionProfile.DEUTERANOPIA -> DEUTERANOPIA_MATRIX
            ColorVisionProfile.TRITANOPIA -> TRITANOPIA_MATRIX
            ColorVisionProfile.STANDARD, ColorVisionProfile.ACHROMATOPSIA ->
                error("Handled above")
        }
        val out = DoubleArray(3) { row ->
            (matrix[row][0] * linear[0] + matrix[row][1] * linear[1] + matrix[row][2] * linear[2])
                .coerceIn(0.0, 1.0)
        }
        return toHex(
            linearToSrgb(out[0]),
            linearToSrgb(out[1]),
            linearToSrgb(out[2]),
        )
    }

    /** Euclidean distance in simulated sRGB space between two hex colors. */
    fun simulatedDistance(hexA: String, hexB: String, profile: ColorVisionProfile): Float {
        val a = parseRgb(simulate(hexA, profile))
        val b = parseRgb(simulate(hexB, profile))
        val dr = (a[0] - b[0]).toDouble()
        val dg = (a[1] - b[1]).toDouble()
        val db = (a[2] - b[2]).toDouble()
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db).toFloat()
    }

    /** Minimum pairwise simulated distance among [colors] under [profile]. */
    fun minimumSimulatedDistance(
        colors: List<String>,
        profile: ColorVisionProfile,
    ): Float {
        var minimum = Float.MAX_VALUE
        for (i in colors.indices) {
            for (j in i + 1 until colors.size) {
                minimum = minOf(minimum, simulatedDistance(colors[i], colors[j], profile))
            }
        }
        return if (minimum == Float.MAX_VALUE) 0f else minimum
    }

    // ── Color math ──────────────────────────────────────────────────────────

    private fun srgbToLinear(channel: Int): Double {
        val v = channel / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun linearToSrgb(value: Double): Int {
        val v = value.coerceIn(0.0, 1.0)
        val encoded = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1.0 / 2.4) - 0.055
        return (encoded * 255.0).roundToInt().coerceIn(0, 255)
    }

    private val PROTANOPIA_MATRIX: Array<DoubleArray> = arrayOf(
        doubleArrayOf(0.152286, 1.052583, -0.204868),
        doubleArrayOf(0.114503, 0.786281, 0.099216),
        doubleArrayOf(-0.003882, -0.048116, 1.051998),
    )

    private val DEUTERANOPIA_MATRIX: Array<DoubleArray> = arrayOf(
        doubleArrayOf(0.367322, 0.860646, -0.227968),
        doubleArrayOf(0.280085, 0.672501, 0.047413),
        doubleArrayOf(-0.011820, 0.042940, 0.968881),
    )

    private val TRITANOPIA_MATRIX: Array<DoubleArray> = arrayOf(
        doubleArrayOf(1.255528, -0.076749, -0.178779),
        doubleArrayOf(-0.078411, 0.930809, 0.147602),
        doubleArrayOf(0.004733, 0.691367, 0.303900),
    )
}

/**
 * Accessibility state holder and geometry helpers for Aura's 32 PPD
 * additive micro-OLED displays.
 */
class OpticalAccessibilityEngine(
    initialConfig: OpticalAccessibilityConfig = AccessibilityPreset.DEFAULT.config,
) {
    private val _config = MutableStateFlow(initialConfig.clamped())

    /** Observable accessibility configuration. */
    val config: StateFlow<OpticalAccessibilityConfig> = _config.asStateFlow()

    /** Palette matching the currently selected color-vision profile. */
    val palette: RimPalette
        get() = AdditiveRimPalette.forProfile(_config.value.colorProfile)

    /** Replaces the configuration, clamping every value to its valid range. */
    fun setConfig(config: OpticalAccessibilityConfig) {
        _config.value = config.clamped()
    }

    /** Atomically transforms the configuration and clamps the result. */
    fun update(transform: (OpticalAccessibilityConfig) -> OpticalAccessibilityConfig) {
        _config.value = transform(_config.value).clamped()
    }

    fun setColorProfile(profile: ColorVisionProfile) = update { it.copy(colorProfile = profile) }

    fun setTextScale(scale: Float) = update { it.copy(textScale = scale) }

    fun setHighContrastRim(enabled: Boolean) = update { it.copy(highContrastRim = enabled) }

    fun setOneHandedSide(side: OneHandedSide) = update { it.copy(oneHandedSide = side) }

    fun setReducedMotion(enabled: Boolean) = update { it.copy(reducedMotion = enabled) }

    fun setCaptionScale(scale: Float) = update { it.copy(captionScale = scale) }

    fun setAudioDescriptions(enabled: Boolean) = update { it.copy(audioDescriptions = enabled) }

    fun setMinimumTapTargetDeg(degrees: Float) = update { it.copy(minimumTapTargetDeg = degrees) }

    /** Applies one of the named presets. */
    fun applyPreset(preset: AccessibilityPreset) = setConfig(preset.config)

    /** Applies a preset by name, case-insensitively (e.g. `"LowVision"`). */
    fun applyPreset(name: String) {
        val normalized = name.trim().replace("_", "").replace("-", "").replace(" ", "").lowercase()
        val preset = when (normalized) {
            "default" -> AccessibilityPreset.DEFAULT
            "lowvision" -> AccessibilityPreset.LOW_VISION
            "onehanded" -> AccessibilityPreset.ONE_HANDED
            "calmmotion" -> AccessibilityPreset.CALM_MOTION
            else -> throw IllegalArgumentException("Unknown accessibility preset '$name'")
        }
        applyPreset(preset)
    }

    /** Applies a preset while preserving the caller's color-vision profile. */
    fun applyPresetKeepingProfile(preset: AccessibilityPreset) {
        val profile = _config.value.colorProfile
        setConfig(preset.config.copy(colorProfile = profile))
    }

    /** Minimum tap-target edge in degrees under the current configuration. */
    val minimumTapTargetDeg: Float
        get() = _config.value.minimumTapTargetDeg

    /** Minimum tap-target edge in pixels at Aura's 32 PPD center resolution. */
    val minimumTapTargetPx: Int
        get() = degreesToPixelsCeil(_config.value.minimumTapTargetDeg)

    /** Converts degrees to whole pixels at [AuraHardwareProfile.PPD], rounding up. */
    fun degreesToPixelsCeil(degrees: Float): Int =
        ceil(degrees.coerceAtLeast(0f) * AuraHardwareProfile.PPD).toInt()

    /**
     * Inflates a base angular button size so neither edge is below the
     * configured [OpticalAccessibilityConfig.minimumTapTargetDeg] at 32 PPD.
     */
    fun inflateTapTarget(baseWidthDeg: Float, baseHeightDeg: Float): AngularTapTarget {
        val minDeg = _config.value.minimumTapTargetDeg
        val widthDeg = maxOf(baseWidthDeg, minDeg)
        val heightDeg = maxOf(baseHeightDeg, minDeg)
        return AngularTapTarget(
            widthDeg = widthDeg,
            heightDeg = heightDeg,
            widthPx = degreesToPixelsCeil(widthDeg),
            heightPx = degreesToPixelsCeil(heightDeg),
            inflated = widthDeg > baseWidthDeg || heightDeg > baseHeightDeg,
        )
    }

    /** Inflates a square base target (degrees) to the minimum angular size. */
    fun inflateTapTarget(baseDeg: Float): AngularTapTarget =
        inflateTapTarget(baseDeg, baseDeg)

    /** WCAG contrast ratio between two hex colors (default background is transparent black). */
    fun luminanceContrast(
        foregroundHex: String,
        backgroundHex: String = AdditiveRimPalette.TRANSPARENT_BACKGROUND,
    ): Float = AdditiveRimPalette.contrastRatio(foregroundHex, backgroundHex)

    /** True when [foregroundHex] satisfies WCAG AAA against the background. */
    fun meetsWcagAaa(
        foregroundHex: String,
        backgroundHex: String = AdditiveRimPalette.TRANSPARENT_BACKGROUND,
    ): Boolean = luminanceContrast(foregroundHex, backgroundHex) >= AdditiveRimPalette.WCAG_AAA_CONTRAST

    /** Returns the palette for [profile] (or the current profile when omitted). */
    fun paletteFor(profile: ColorVisionProfile = _config.value.colorProfile): RimPalette =
        AdditiveRimPalette.forProfile(profile)

    /** Applies the current text scale to a base pixel size. */
    fun scaledTextPx(basePx: Float): Float = basePx * _config.value.textScale

    /** Applies the current caption scale to a base pixel size. */
    fun scaledCaptionPx(basePx: Float): Float = basePx * _config.value.captionScale

    companion object {
        /** Default preset (STANDARD profile, 1.0× text, 2° tap targets). */
        val Default: OpticalAccessibilityConfig = AccessibilityPreset.DEFAULT.config

        /** Large text, high-contrast rims, captions and audio descriptions. */
        val LowVision: OpticalAccessibilityConfig = AccessibilityPreset.LOW_VISION.config

        /** Right-clustered one-handed controls with larger tap targets. */
        val OneHanded: OpticalAccessibilityConfig = AccessibilityPreset.ONE_HANDED.config

        /** Reduced motion with slightly larger captions and text. */
        val CalmMotion: OpticalAccessibilityConfig = AccessibilityPreset.CALM_MOTION.config
    }
}

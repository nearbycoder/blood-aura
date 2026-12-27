package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * HDR transfer function carried by an encoded pixel stream.
 *
 *  - [PQ_ST2084]   SMPTE ST 2084 perceptual quantizer, absolute 0..10 000 nits.
 *  - [HLG_ARIB_B67] ARIB STD-B67 / BT.2100 hybrid log-gamma, scene-referred
 *                  with a 1.2 system gamma OOTF (nominal 1 000 nit peak).
 */
enum class HdrTransferFunction {
    PQ_ST2084,
    HLG_ARIB_B67,
}

/** Peak-compression curve used before the Aura 1 050-nit soft shoulder. */
enum class ToneMappingCurve {
    /** Narkowicz ACES filmic fit, normalised so 1.0 maps to 1.0 before the knee. */
    ACES_FILMIC,

    /** Toe-extended Reinhard, normalised so 1.0 maps to 1.0 before the knee. */
    REINHARD,
}

/**
 * Encoded HDR input pixel in BT.2020 primaries using the selected transfer
 * function. Component values are signal code values in 0..1; values outside
 * range (or non-finite) are sanitised by the mapper.
 */
data class HdrColor(
    val r: Float,
    val g: Float,
    val b: Float,
) {
    companion object {
        val BLACK: HdrColor = HdrColor(0f, 0f, 0f)
        val WHITE: HdrColor = HdrColor(1f, 1f, 1f)
    }
}

/**
 * Display-ready sRGB/output pixel in 0..1. Additive transparency is preserved:
 * pure black is exactly `(0, 0, 0)` and packs to `#FF000000` (`#000000` RGB).
 */
data class DisplayColor(
    val r: Float,
    val g: Float,
    val b: Float,
) {
    val isPureBlack: Boolean
        get() = r == 0f && g == 0f && b == 0f

    /** Packs the display colour as opaque ARGB (`0xFFRRGGBB`). */
    fun toArgb(): Int {
        val ri = quantizeChannel(r)
        val gi = quantizeChannel(g)
        val bi = quantizeChannel(b)
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    /** Uppercase `#RRGGBB` string; pure black is `#000000`. */
    fun toHex(): String {
        val rgb = toArgb() and 0xFFFFFF
        return "#" + rgb.toString(16).uppercase().padStart(6, '0')
    }

    companion object {
        val BLACK: DisplayColor = DisplayColor(0f, 0f, 0f)

        private fun quantizeChannel(value: Float): Int {
            if (!value.isFinite()) return 0
            return (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }
}

/** Linear RGB triple; values are absolute nits when documented, else 0..1. */
data class LinearRgb(
    val r: Double,
    val g: Double,
    val b: Double,
) {
    companion object {
        val BLACK: LinearRgb = LinearRgb(0.0, 0.0, 0.0)
    }
}

/**
 * 5 cinema LUT presets. Every grade is built from multiplicative gains,
 * zero-fixing S-curves and luminance-preserving saturation, so `(0,0,0)`
 * always grades to exactly `(0,0,0)` and never breaks additive optics.
 */
enum class CinemaLutPreset(
    val displayName: String,
    val description: String,
    val exposureStops: Double,
    val contrast: Double,
    val saturation: Double,
    val redGain: Double,
    val greenGain: Double,
    val blueGain: Double,
) {
    REFERENCE_D65(
        displayName = "Reference D65",
        description = "Calibrated neutral D65 grade with no creative shift; matches the tone mapper exactly.",
        exposureStops = 0.0,
        contrast = 0.0,
        saturation = 1.0,
        redGain = 1.0,
        greenGain = 1.0,
        blueGain = 1.0,
    ),
    IMAX_VIVID(
        displayName = "IMAX Vivid",
        description = "Large-format punch: slightly lifted exposure, deeper contrast and rich saturation.",
        exposureStops = 0.15,
        contrast = 0.32,
        saturation = 1.22,
        redGain = 1.02,
        greenGain = 1.0,
        blueGain = 0.98,
    ),
    WARM_NIGHT(
        displayName = "Warm Night",
        description = "Low-blue evening grade that protects sleep rhythm in dim rooms.",
        exposureStops = -0.35,
        contrast = 0.12,
        saturation = 0.90,
        redGain = 1.08,
        greenGain = 1.0,
        blueGain = 0.80,
    ),
    DAYLIGHT_PUNCH(
        displayName = "Daylight Punch",
        description = "High-key cool grade for bright ambient spaces where the visor is clear.",
        exposureStops = 0.40,
        contrast = 0.30,
        saturation = 1.14,
        redGain = 0.97,
        greenGain = 1.0,
        blueGain = 1.06,
    ),
    MONOCHROME_NOIR(
        displayName = "Monochrome Noir",
        description = "High-contrast cool silver monochrome for cinematic additive playback.",
        exposureStops = -0.05,
        contrast = 0.55,
        saturation = 0.0,
        redGain = 1.0,
        greenGain = 1.0,
        blueGain = 1.04,
    ),
    ;

    /** True when grading is an exact identity (no floating-point detour). */
    val isNeutral: Boolean
        get() = exposureStops == 0.0 &&
            contrast == 0.0 &&
            saturation == 1.0 &&
            redGain == 1.0 &&
            greenGain == 1.0 &&
            blueGain == 1.0

    /**
     * Grades a linear 0..1 RGB triple (already tone-mapped against the display
     * peak). The grade is clamped to 0..1 and is strictly black-preserving.
     */
    fun grade(linear: LinearRgb): LinearRgb {
        val r0 = HdrColorScience.sanitizePositive(linear.r).coerceAtMost(1.0)
        val g0 = HdrColorScience.sanitizePositive(linear.g).coerceAtMost(1.0)
        val b0 = HdrColorScience.sanitizePositive(linear.b).coerceAtMost(1.0)
        if (r0 <= 0.0 && g0 <= 0.0 && b0 <= 0.0) return LinearRgb.BLACK
        if (isNeutral) return LinearRgb(r0, g0, b0)

        // 1. Exposure in stops, with a soft shoulder on positive boosts.
        var r = r0
        var g = g0
        var b = b0
        if (exposureStops != 0.0) {
            val gain = 2.0.pow(exposureStops)
            r *= gain
            g *= gain
            b *= gain
            if (exposureStops > 0.0) {
                r = softClip(r)
                g = softClip(g)
                b = softClip(b)
            }
        }

        // 2. Zero-fixing S-curve contrast.
        if (contrast != 0.0) {
            r = applyContrast(r, contrast)
            g = applyContrast(g, contrast)
            b = applyContrast(b, contrast)
        }

        // 3. Luminance-preserving saturation (0 = monochrome, 1 = unchanged).
        if (saturation != 1.0) {
            val luma = HdrColorScience.rec709Luminance(r, g, b)
            r = (luma + saturation * (r - luma)).coerceIn(0.0, 1.0)
            g = (luma + saturation * (g - luma)).coerceIn(0.0, 1.0)
            b = (luma + saturation * (b - luma)).coerceIn(0.0, 1.0)
        }

        // 4. Channel white-balance gains (multiplicative, so zero stays zero).
        r = (r * redGain).coerceIn(0.0, 1.0)
        g = (g * greenGain).coerceIn(0.0, 1.0)
        b = (b * blueGain).coerceIn(0.0, 1.0)
        return LinearRgb(r, g, b)
    }

    private companion object {
        const val SOFT_CLIP_KNEE: Double = 0.85

        fun softClip(value: Double): Double {
            val v = HdrColorScience.sanitizePositive(value)
            if (v <= SOFT_CLIP_KNEE) return v
            val headroom = 1.0 - SOFT_CLIP_KNEE
            val compressed = SOFT_CLIP_KNEE + headroom * (1.0 - exp(-(v - SOFT_CLIP_KNEE) / headroom))
            return compressed.coerceIn(0.0, 1.0)
        }

        fun applyContrast(value: Double, amount: Double): Double {
            val x = HdrColorScience.sanitizePositive(value).coerceAtMost(1.0)
            val curved = x + amount * x * (1.0 - x) * (2.0 * x - 1.0)
            return curved.coerceIn(0.0, 1.0)
        }
    }
}

/**
 * Colour-science primitives for the Aura HDR pipeline:
 *
 *  1. SMPTE ST 2084 PQ EOTF/OETF (absolute luminance, 0..10 000 nits).
 *  2. ARIB STD-B67 HLG OETF/inverse OETF + BT.2100 OOTF (system gamma 1.2).
 *  3. BT.2020 → linear sRGB (BT.709) gamut matrix with negative-channel
 *     gamut compression toward luminance.
 *  4. ACES / Reinhard tone curves with a continuous exponential soft shoulder.
 *  5. sRGB OETF/EOTF for the micro-OLED output encoding.
 */
object HdrColorScience {
    // ── SMPTE ST 2084 (PQ) constants ────────────────────────────────────────
    const val PQ_MAX_NITS: Double = 10000.0
    const val PQ_M1: Double = 2610.0 / 16384.0
    const val PQ_M2: Double = (2523.0 / 4096.0) * 128.0
    const val PQ_C1: Double = 3424.0 / 4096.0
    const val PQ_C2: Double = (2413.0 / 4096.0) * 32.0
    const val PQ_C3: Double = (2392.0 / 4096.0) * 32.0

    // ── ARIB STD-B67 (HLG) constants ────────────────────────────────────────
    const val HLG_A: Double = 0.17883277
    const val HLG_B: Double = 0.28466892
    const val HLG_C: Double = 0.55991073
    const val HLG_SYSTEM_GAMMA: Double = 1.2
    const val HLG_NOMINAL_PEAK_NITS: Double = 1000.0

    // ── Luma weights ────────────────────────────────────────────────────────
    private const val MAX_TONE_CURVE_INPUT: Double = 1.0e6

    const val REC709_LUMA_R: Double = 0.2126
    const val REC709_LUMA_G: Double = 0.7152
    const val REC709_LUMA_B: Double = 0.0722

    const val BT2020_LUMA_R: Double = 0.2627
    const val BT2020_LUMA_G: Double = 0.6780
    const val BT2020_LUMA_B: Double = 0.0593

    // ── BT.2020 → linear sRGB (BT.709) gamut matrix (D65) ───────────────────
    // Composed from BT.2020 RGB → XYZ(D65) → linear sRGB.
    private const val M00: Double = 1.6604910
    private const val M01: Double = -0.5876411
    private const val M02: Double = -0.0728499
    private const val M10: Double = -0.1245505
    private const val M11: Double = 1.1328999
    private const val M12: Double = -0.0083494
    private const val M20: Double = -0.0181508
    private const val M21: Double = -0.1005789
    private const val M22: Double = 1.1187297

    // ── PQ (SMPTE ST 2084) ──────────────────────────────────────────────────

    /** PQ EOTF: normalised signal `0..1` → normalised linear luminance `0..1`. */
    fun pqEotfNormalized(signal: Double): Double {
        val e = sanitizeUnit(signal)
        if (e <= 0.0) return 0.0
        val p = e.pow(1.0 / PQ_M2)
        val numerator = (p - PQ_C1).coerceAtLeast(0.0)
        val denominator = PQ_C2 - PQ_C3 * p
        if (denominator <= 0.0) return 1.0
        return (numerator / denominator).pow(1.0 / PQ_M1).coerceIn(0.0, 1.0)
    }

    /** PQ EOTF: normalised signal `0..1` → absolute display luminance in nits. */
    fun pqEotfNits(signal: Double): Double = pqEotfNormalized(signal) * PQ_MAX_NITS

    /** PQ inverse EOTF (OETF): absolute luminance in nits → normalised signal. */
    fun pqOetfFromNits(nits: Double): Double {
        if (nits.isNaN() || nits == Double.NEGATIVE_INFINITY) return 0.0
        if (nits == Double.POSITIVE_INFINITY) return 1.0
        if (nits <= 0.0) return 0.0
        val y = (nits / PQ_MAX_NITS).coerceIn(0.0, 1.0)
        val ym1 = y.pow(PQ_M1)
        val numerator = PQ_C1 + PQ_C2 * ym1
        val denominator = 1.0 + PQ_C3 * ym1
        return (numerator / denominator).pow(PQ_M2).coerceIn(0.0, 1.0)
    }

    /** PQ inverse EOTF for normalised luminance `0..1` (1.0 = 10 000 nits). */
    fun pqOetfNormalized(linear: Double): Double =
        pqOetfFromNits(sanitizePositive(linear).coerceAtMost(1.0) * PQ_MAX_NITS)

    // ── HLG (ARIB STD-B67 / BT.2100) ────────────────────────────────────────

    /** HLG OETF: scene-linear `0..1` → encoded signal `0..1`. */
    fun hlgOetf(sceneLinear: Double): Double {
        val e = sanitizePositive(sceneLinear).coerceAtMost(1.0)
        if (e <= 0.0) return 0.0
        return if (e <= 1.0 / 12.0) {
            sqrt(3.0 * e).coerceIn(0.0, 1.0)
        } else {
            (HLG_A * ln(12.0 * e - HLG_B) + HLG_C).coerceIn(0.0, 1.0)
        }
    }

    /** HLG inverse OETF: encoded signal `0..1` → scene-linear `0..1`. */
    fun hlgInverseOetf(signal: Double): Double {
        val s = sanitizeUnit(signal)
        if (s <= 0.0) return 0.0
        return if (s <= 0.5) {
            (s * s / 3.0).coerceIn(0.0, 1.0)
        } else {
            ((exp((s - HLG_C) / HLG_A) + HLG_B) / 12.0).coerceIn(0.0, 1.0)
        }
    }

    /**
     * Full HLG EOTF with the BT.2100 OOTF applied in BT.2020 RGB:
     * `Y_s` is scene luma and the display RGB is scaled by
     * `peakNits * Y_s^(systemGamma - 1)`. Returns absolute nits.
     */
    fun hlgEotfNits(
        r: Double,
        g: Double,
        b: Double,
        peakNits: Double = HLG_NOMINAL_PEAK_NITS,
        systemGamma: Double = HLG_SYSTEM_GAMMA,
    ): LinearRgb {
        val sr = hlgInverseOetf(r)
        val sg = hlgInverseOetf(g)
        val sb = hlgInverseOetf(b)
        val ys = bt2020Luminance(sr, sg, sb)
        if (ys <= 0.0) return LinearRgb.BLACK
        val peak = if (peakNits.isFinite() && peakNits > 0.0) peakNits else HLG_NOMINAL_PEAK_NITS
        val gamma = if (systemGamma.isFinite()) systemGamma.coerceIn(0.5, 3.0) else HLG_SYSTEM_GAMMA
        val scale = peak * ys.pow(gamma - 1.0)
        return LinearRgb(sr * scale, sg * scale, sb * scale)
    }

    /**
     * Inverse of [hlgEotfNits]: absolute BT.2020 display nits → HLG signal
     * `0..1`. Values above the nominal peak are clamped by the OETF.
     */
    fun hlgSignalFromNits(
        r: Double,
        g: Double,
        b: Double,
        peakNits: Double = HLG_NOMINAL_PEAK_NITS,
        systemGamma: Double = HLG_SYSTEM_GAMMA,
    ): LinearRgb {
        val rr = sanitizePositive(r)
        val gg = sanitizePositive(g)
        val bb = sanitizePositive(b)
        val yd = bt2020Luminance(rr, gg, bb)
        if (yd <= 0.0) return LinearRgb.BLACK
        val peak = if (peakNits.isFinite() && peakNits > 0.0) peakNits else HLG_NOMINAL_PEAK_NITS
        val gamma = if (systemGamma.isFinite()) systemGamma.coerceIn(0.5, 3.0) else HLG_SYSTEM_GAMMA
        val ys = (yd / peak).pow(1.0 / gamma)
        val scale = ys / yd
        return LinearRgb(
            hlgOetf(rr * scale),
            hlgOetf(gg * scale),
            hlgOetf(bb * scale),
        )
    }

    // ── Gamut mapping ───────────────────────────────────────────────────────

    fun rec709Luminance(r: Double, g: Double, b: Double): Double =
        REC709_LUMA_R * r + REC709_LUMA_G * g + REC709_LUMA_B * b

    fun bt2020Luminance(r: Double, g: Double, b: Double): Double =
        BT2020_LUMA_R * r + BT2020_LUMA_G * g + BT2020_LUMA_B * b

    /**
     * Linear BT.2020 RGB → linear sRGB (BT.709) RGB using the composed D65
     * matrix. Out-of-gamut negative components are preserved by this raw
     * transform; use [gamutMapToSrgbLinear] for display-ready values.
     */
    fun bt2020ToSrgbLinear(r: Double, g: Double, b: Double): LinearRgb = LinearRgb(
        r = M00 * r + M01 * g + M02 * b,
        g = M10 * r + M11 * g + M12 * b,
        b = M20 * r + M21 * g + M22 * b,
    )

    /**
     * BT.2020 → linear sRGB with luminance-preserving gamut compression:
     * if any mapped channel is negative, the colour is pulled toward its
     * Rec.709 luminance until the most negative channel reaches zero. The
     * luminance is preserved and all outputs are non-negative.
     */
    fun gamutMapToSrgbLinear(r: Double, g: Double, b: Double): LinearRgb {
        val mapped = bt2020ToSrgbLinear(
            sanitizePositive(r),
            sanitizePositive(g),
            sanitizePositive(b),
        )
        val minChannel = minOf(mapped.r, mapped.g, mapped.b)
        if (minChannel >= 0.0) return mapped
        val luma = rec709Luminance(mapped.r, mapped.g, mapped.b)
        if (luma <= 0.0) return LinearRgb.BLACK
        val t = (luma / (luma - minChannel)).coerceIn(0.0, 1.0)
        return LinearRgb(
            (luma + (mapped.r - luma) * t).coerceAtLeast(0.0),
            (luma + (mapped.g - luma) * t).coerceAtLeast(0.0),
            (luma + (mapped.b - luma) * t).coerceAtLeast(0.0),
        )
    }

    // ── sRGB display transfer ───────────────────────────────────────────────

    /** sRGB EOTF: encoded `0..1` → linear `0..1`. */
    fun srgbEotf(encoded: Double): Double {
        val s = sanitizeUnit(encoded)
        if (s <= 0.04045) return s / 12.92
        return ((s + 0.055) / 1.055).pow(2.4).coerceIn(0.0, 1.0)
    }

    /** sRGB OETF: linear `0..1` → encoded `0..1`; zero maps to exact zero. */
    fun srgbOetf(linear: Double): Double {
        val l = sanitizeUnit(linear)
        if (l <= 0.0) return 0.0
        if (l <= 0.0031308) return l * 12.92
        return (1.055 * l.pow(1.0 / 2.4) - 0.055).coerceIn(0.0, 1.0)
    }

    // ── Tone mapping & additive ambient model ───────────────────────────────

    /** Narkowicz ACES filmic curve; 0 → 0, 1 → 0.8038, asymptote ≈ 1.033. */
    fun acesFilmic(x: Double): Double {
        val v = sanitizePositive(x)
        val numerator = v * (2.51 * v + 0.03)
        val denominator = v * (2.43 * v + 0.59) + 0.14
        if (denominator <= 0.0) return 0.0
        return (numerator / denominator).coerceAtLeast(0.0)
    }

    /** Extended Reinhard curve mapping linear `whitePoint` to 1.0. */
    fun reinhard(x: Double, whitePoint: Double = 1.0): Double {
        val v = sanitizePositive(x)
        val w = if (whitePoint.isFinite() && whitePoint > 0.0) whitePoint else 1.0
        return (v * (1.0 + v / (w * w)) / (1.0 + v)).coerceIn(0.0, 1.0)
    }

    /** ACES filmic normalised to hit 1.0 at x = 1.0. */
    fun acesFilmicNormalized(x: Double): Double = acesFilmic(x) / acesFilmic(1.0)

    /** Toe-extended Reinhard normalised to hit 1.0 at x = 1.0 (asymptote 2.0). */
    fun reinhardNormalized(x: Double): Double {
        val v = sanitizePositive(x)
        return 2.0 * v / (1.0 + v)
    }

    /**
     * Maps absolute nits through [curve] into a display peak of [peakNits],
     * then compresses everything above [kneeStart] × [peakNits] with a C1
     * continuous exponential shoulder whose asymptote is [peakNits].
     * Guaranteed monotonic, non-negative and never above [peakNits].
     */
    fun toneMapNits(
        nits: Double,
        peakNits: Double = AuraHardwareProfile.PEAK_NITS.toDouble(),
        curve: ToneMappingCurve = ToneMappingCurve.ACES_FILMIC,
        kneeStart: Double = ToneMapSettings.DEFAULT_KNEE_START,
    ): Double {
        if (nits.isNaN() || nits == Double.NEGATIVE_INFINITY) return 0.0
        val peak = if (peakNits.isFinite() && peakNits > 0.0) peakNits else AuraHardwareProfile.PEAK_NITS.toDouble()
        val x = if (nits == Double.POSITIVE_INFINITY) {
            MAX_TONE_CURVE_INPUT
        } else {
            (sanitizePositive(nits) / peak).coerceAtMost(MAX_TONE_CURVE_INPUT)
        }
        if (x <= 0.0) return 0.0
        val knee = if (kneeStart.isFinite()) kneeStart.coerceIn(0.5, 0.98) else ToneMapSettings.DEFAULT_KNEE_START
        val curved = when (curve) {
            ToneMappingCurve.ACES_FILMIC -> acesFilmicNormalized(x)
            ToneMappingCurve.REINHARD -> reinhardNormalized(x)
        }
        val compressed = softShoulder(curved, knee)
        return (compressed * peak).coerceIn(0.0, peak)
    }

    /**
     * Exponential soft shoulder starting at [kneeStart], asymptotic to 1.0.
     * Continuous in value and first derivative at the knee.
     */
    fun softShoulder(value: Double, kneeStart: Double = ToneMapSettings.DEFAULT_KNEE_START): Double {
        val v = sanitizePositive(value)
        val knee = if (kneeStart.isFinite()) kneeStart.coerceIn(0.5, 0.98) else ToneMapSettings.DEFAULT_KNEE_START
        if (v <= knee) return v
        val headroom = 1.0 - knee
        if (headroom <= 1e-9) return 1.0
        return (knee + headroom * (1.0 - exp(-(v - knee) / headroom))).coerceIn(0.0, 1.0)
    }

    /**
     * Ambient luminance floor (in nits) that the visor's 5-level electrochromic
     * film leaves in the perceived background. Level 0 (clear passthrough) has
     * the highest veiling floor so shadows are lifted; level 5 (cinema
     * blackout) is absolute zero. Values are monotonic non-increasing.
     */
    private val AMBIENT_FLOOR_NITS: DoubleArray = doubleArrayOf(
        18.0, // 0 — Clear Passthrough
        9.5,  // 1 — Light Tint
        4.5,  // 2 — Command Center
        2.0,  // 3 — Focus
        0.8,  // 4 — Gaming
        0.0,  // 5 — Cinema Blackout
    )

    const val AMBIENT_SHADOW_KNEE_NITS: Double = 32.0

    /** Ambient veiling floor in nits for electrochromic [dimmingLevel] (0..5). */
    fun ambientFloorNits(dimmingLevel: Int): Double {
        val index = dimmingLevel.coerceIn(0, AMBIENT_FLOOR_NITS.size - 1)
        return AMBIENT_FLOOR_NITS[index]
    }

    /**
     * Lifts near-black content toward the ambient veiling floor so shadow
     * detail survives on a clear visor. Pure zero stays exactly zero at every
     * level, preserving additive `#000000` transparency; the lift fades
     * smoothly to zero at [shadowKneeNits].
     */
    fun applyAmbientFloor(
        nits: Double,
        floorNits: Double,
        shadowKneeNits: Double = AMBIENT_SHADOW_KNEE_NITS,
    ): Double {
        if (nits.isNaN() || nits <= 0.0) return 0.0
        if (!floorNits.isFinite() || floorNits <= 0.0) return nits
        val knee = if (shadowKneeNits.isFinite() && shadowKneeNits > 0.0) {
            shadowKneeNits
        } else {
            AMBIENT_SHADOW_KNEE_NITS
        }
        if (nits >= knee) return nits
        val t = 1.0 - nits / knee
        return nits + floorNits * (t * t)
    }

    internal fun sanitizeUnit(value: Double): Double =
        if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)

    internal fun sanitizePositive(value: Double): Double =
        if (!value.isFinite()) {
            if (value == Double.POSITIVE_INFINITY) Double.MAX_VALUE else 0.0
        } else {
            value.coerceAtLeast(0.0)
        }
}

/**
 * Current configuration for [AdditiveHdrToneMapper]. Values outside the
 * supported range are normalised by [clamped].
 */
data class ToneMapSettings(
    val transfer: HdrTransferFunction = HdrTransferFunction.PQ_ST2084,
    val curve: ToneMappingCurve = ToneMappingCurve.ACES_FILMIC,
    val dimmingLevel: Int = DEFAULT_DIMMING_LEVEL,
    val preset: CinemaLutPreset = CinemaLutPreset.REFERENCE_D65,
    val peakNits: Double = DEFAULT_PEAK_NITS,
    val kneeStart: Double = DEFAULT_KNEE_START,
    val hlgPeakNits: Double = DEFAULT_HLG_PEAK_NITS,
) {
    /** Returns a copy with dimming, peak and knee values in supported range. */
    fun clamped(): ToneMapSettings = copy(
        dimmingLevel = dimmingLevel.coerceIn(DIMMING_MIN_LEVEL, DIMMING_MAX_LEVEL),
        peakNits = clampPeak(peakNits, DEFAULT_PEAK_NITS),
        kneeStart = if (kneeStart.isFinite()) {
            kneeStart.coerceIn(MIN_KNEE_START, MAX_KNEE_START)
        } else {
            DEFAULT_KNEE_START
        },
        hlgPeakNits = clampPeak(hlgPeakNits, DEFAULT_HLG_PEAK_NITS),
    )

    companion object {
        /** XREAL Aura micro-OLED peak luminance (1 050 nits). */
        val DEFAULT_PEAK_NITS: Double = AuraHardwareProfile.PEAK_NITS.toDouble()

        /** BT.2100 HLG nominal display peak used by the HLG OOTF. */
        const val DEFAULT_HLG_PEAK_NITS: Double = 1000.0

        /** Soft-shoulder start as a fraction of display peak. */
        const val DEFAULT_KNEE_START: Double = 0.90

        /** Default Command Center dimming level (0..5). */
        const val DEFAULT_DIMMING_LEVEL: Int = 2

        const val MIN_PEAK_NITS: Double = 100.0
        const val MAX_PEAK_NITS: Double = 4000.0
        const val MIN_KNEE_START: Double = 0.5
        const val MAX_KNEE_START: Double = 0.98
        const val DIMMING_MIN_LEVEL: Int = 0
        const val DIMMING_MAX_LEVEL: Int = AuraHardwareProfile.DIMMING_MAX_LEVEL

        private fun clampPeak(value: Double, fallback: Double): Double =
            if (value.isFinite()) value.coerceIn(MIN_PEAK_NITS, MAX_PEAK_NITS) else fallback
    }
}

/**
 * HDR10 PQ / HLG → XREAL Aura additive-optics tone mapper and cinema LUT
 * engine.
 *
 * Pipeline per pixel:
 *  - decode PQ (ST 2084) or HLG (STD-B67 + OOTF) to absolute BT.2020 nits,
 *  - convert BT.2020 → linear sRGB with gamut compression,
 *  - ACES / Reinhard tone curve + 1 050-nit exponential knee,
 *  - 5-preset cinema LUT grade in linear light,
 *  - electrochromic ambient-floor shadow lift (5 levels),
 *  - sRGB OETF encode for the micro-OLED panels.
 *
 * Pure `#000000` input always yields pure `#000000` output for every
 * transfer function, dimming level, tone curve and LUT preset.
 */
class AdditiveHdrToneMapper(
    initialSettings: ToneMapSettings = ToneMapSettings(),
) {
    var settings: ToneMapSettings = initialSettings.clamped()
        private set

    /** Applies [transform] to the settings and clamps the result. */
    fun update(transform: (ToneMapSettings) -> ToneMapSettings) {
        settings = transform(settings).clamped()
    }

    fun setPreset(preset: CinemaLutPreset) {
        settings = settings.copy(preset = preset).clamped()
    }

    fun setDimmingLevel(level: Int) {
        settings = settings.copy(dimmingLevel = level).clamped()
    }

    fun setTransfer(transfer: HdrTransferFunction) {
        settings = settings.copy(transfer = transfer).clamped()
    }

    fun setToneCurve(curve: ToneMappingCurve) {
        settings = settings.copy(curve = curve).clamped()
    }

    /**
     * Maps one encoded HDR pixel. When [transfer] is null the engine's
     * configured [ToneMapSettings.transfer] is used.
     */
    fun map(color: HdrColor, transfer: HdrTransferFunction? = null): DisplayColor {
        val s = settings
        val tf = transfer ?: s.transfer
        val r = sanitizeUnit(color.r.toDouble())
        val g = sanitizeUnit(color.g.toDouble())
        val b = sanitizeUnit(color.b.toDouble())
        if (r <= 0.0 && g <= 0.0 && b <= 0.0) return DisplayColor.BLACK

        val nits: LinearRgb = when (tf) {
            HdrTransferFunction.PQ_ST2084 -> LinearRgb(
                HdrColorScience.pqEotfNits(r),
                HdrColorScience.pqEotfNits(g),
                HdrColorScience.pqEotfNits(b),
            )
            HdrTransferFunction.HLG_ARIB_B67 -> HdrColorScience.hlgEotfNits(
                r = r,
                g = g,
                b = b,
                peakNits = s.hlgPeakNits,
            )
        }

        val linearSrgb = HdrColorScience.gamutMapToSrgbLinear(nits.r, nits.g, nits.b)
        if (linearSrgb.r <= 0.0 && linearSrgb.g <= 0.0 && linearSrgb.b <= 0.0) {
            return DisplayColor.BLACK
        }

        val peak = s.peakNits
        val mappedR = HdrColorScience.toneMapNits(linearSrgb.r, peak, s.curve, s.kneeStart)
        val mappedG = HdrColorScience.toneMapNits(linearSrgb.g, peak, s.curve, s.kneeStart)
        val mappedB = HdrColorScience.toneMapNits(linearSrgb.b, peak, s.curve, s.kneeStart)

        val graded = s.preset.grade(
            LinearRgb(mappedR / peak, mappedG / peak, mappedB / peak),
        )
        if (graded.r <= 0.0 && graded.g <= 0.0 && graded.b <= 0.0) {
            return DisplayColor.BLACK
        }

        val floor = HdrColorScience.ambientFloorNits(s.dimmingLevel)
        val outR = HdrColorScience.applyAmbientFloor(graded.r * peak, floor) / peak
        val outG = HdrColorScience.applyAmbientFloor(graded.g * peak, floor) / peak
        val outB = HdrColorScience.applyAmbientFloor(graded.b * peak, floor) / peak

        val display = DisplayColor(
            r = HdrColorScience.srgbOetf(outR).toFloat(),
            g = HdrColorScience.srgbOetf(outG).toFloat(),
            b = HdrColorScience.srgbOetf(outB).toFloat(),
        )
        return if (display.isPureBlack) DisplayColor.BLACK else display
    }

    /** Convenience overload for raw encoded components. */
    fun map(
        r: Float,
        g: Float,
        b: Float,
        transfer: HdrTransferFunction? = null,
    ): DisplayColor = map(HdrColor(r, g, b), transfer)

    /** Maps an HDR pixel directly to a packed opaque ARGB int (`0xFFRRGGBB`). */
    fun mapToArgb(color: HdrColor, transfer: HdrTransferFunction? = null): Int =
        map(color, transfer).toArgb()

    private fun sanitizeUnit(value: Double): Double =
        if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)
}

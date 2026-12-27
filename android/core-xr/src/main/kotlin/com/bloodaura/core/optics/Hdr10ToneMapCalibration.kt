package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Serializable calibration profile for HDR10 tone mapping on XREAL Aura's
 * 1 050-nit Sony Micro-OLED panels.
 *
 * The profile is stored in raw form and normalised on demand via [sanitized],
 * so partially edited or deserialized drafts can never push invalid optics
 * into the renderer.
 *
 * Pipeline:
 *  - [transfer] selects SMPTE ST-2084 PQ or ARIB STD-B67 HLG decoding,
 *  - [curve] selects the ACES filmic or extended Reinhard highlight roll-off,
 *  - [dimmingLevel] (`0..5`) and [ambientLux] adapt the effective peak and
 *    shoulder knee so highlights compress harder behind a clear visor in
 *    bright daylight and relax for cinema blackout in a dark room,
 *  - [blackFloor] is the normalised input code (PQ/HLG signal) at or below
 *    which output is forced to exact `0.0f`; this keeps additive `#000000`
 *    pixels perfectly transparent with no gray lift or haze.
 */
@Serializable
data class HdrCalibrationProfile(
    /** Panel peak luminance in nits. Defaults to Aura's 1 050-nit Micro-OLED. */
    val peakNits: Float = 1050f,

    /** Normalised input signal floor; `input <= blackFloor` maps to exact `0.0f`. */
    val blackFloor: Float = 0.0001f,

    /** Electrochromic dimming level `0` (clear) through `5` (blackout). */
    val dimmingLevel: Int = 2,

    /** Ambient illuminance in lux (`0.1..100 000`). */
    val ambientLux: Float = 100f,

    /** Encoded input transfer function. */
    val transfer: HdrTransferFunction = HdrTransferFunction.PQ_ST2084,

    /** Highlight roll-off curve used before the 1 050-nit soft shoulder. */
    val curve: ToneMappingCurve = ToneMappingCurve.ACES_FILMIC,

    /** Nominal HLG display peak in nits used by the BT.2100 OOTF. */
    val hlgPeakNits: Float = 1000f,

    /** Soft-shoulder knee as a fraction of effective peak before adaptation. */
    val kneeStart: Float = 0.90f,
) {
    /** Alias matching the electrochromic hardware vocabulary. */
    val electrochromicLevel: Int
        get() = dimmingLevel

    /**
     * Returns a copy with every field finite and clamped to the legal range.
     * Invalid values fall back to the Aura defaults instead of propagating
     * NaN/Infinity into the LUT.
     */
    fun sanitized(): HdrCalibrationProfile = copy(
        peakNits = hdr10SanitizePeakNits(peakNits.toDouble()).toFloat(),
        blackFloor = if (blackFloor.isFinite()) {
            blackFloor.coerceIn(0f, MAX_BLACK_FLOOR)
        } else {
            DEFAULT_BLACK_FLOOR
        },
        dimmingLevel = dimmingLevel.coerceIn(
            MIN_DIMMING_LEVEL,
            MAX_DIMMING_LEVEL,
        ),
        ambientLux = if (ambientLux.isFinite()) {
            ambientLux.coerceIn(MIN_AMBIENT_LUX.toFloat(), MAX_AMBIENT_LUX.toFloat())
        } else {
            DEFAULT_AMBIENT_LUX
        },
        hlgPeakNits = hdr10SanitizeHlgPeakNits(hlgPeakNits.toDouble()).toFloat(),
        kneeStart = if (kneeStart.isFinite()) {
            kneeStart.coerceIn(MIN_KNEE_START, MAX_KNEE_START)
        } else {
            DEFAULT_KNEE_START
        },
    )

    companion object {
        /** XREAL Aura dual Micro-OLED peak luminance. */
        const val DEFAULT_PEAK_NITS: Float = 1050f
        const val MIN_PEAK_NITS: Float = 100f
        const val MAX_PEAK_NITS: Float = 4000f

        /**
         * Default normalised-signal black floor. PQ codes below ~7.3e-7
         * already decode to zero; this small floor also crushes sub-panel
         * noise while keeping mid-shadow detail intact.
         */
        const val DEFAULT_BLACK_FLOOR: Float = 0.0001f
        const val MAX_BLACK_FLOOR: Float = 0.5f

        const val DEFAULT_DIMMING_LEVEL: Int = 2
        const val MIN_DIMMING_LEVEL: Int = 0
        const val MAX_DIMMING_LEVEL: Int = AuraHardwareProfile.DIMMING_MAX_LEVEL

        const val DEFAULT_AMBIENT_LUX: Float = 100f
        const val MIN_AMBIENT_LUX: Double = 0.1
        const val MAX_AMBIENT_LUX: Double = 100_000.0

        const val DEFAULT_HLG_PEAK_NITS: Float = 1000f
        const val MIN_HLG_PEAK_NITS: Float = 100f
        const val MAX_HLG_PEAK_NITS: Float = 4000f

        const val DEFAULT_KNEE_START: Float = 0.90f
        const val MIN_KNEE_START: Float = 0.5f
        const val MAX_KNEE_START: Float = 0.98f

        /** Number of entries in the precomputed 1D tone-map LUT. */
        const val LUT_SIZE: Int = 256

        val DEFAULT: HdrCalibrationProfile = HdrCalibrationProfile()
    }
}

/**
 * HDR10 tone-map calibration for XREAL Aura's 1 050-nit Sony Micro-OLED
 * panels with additive optics.
 *
 * All transfer-function math is the real standard:
 *  - SMPTE ST 2084 PQ EOTF (normalised and absolute nits) and inverse EOTF
 *    (OETF),
 *  - ARIB STD-B67 / BT.2100 HLG OETF, inverse OETF and OOTF-aware EOTF,
 *  - Narkowicz ACES filmic fit and extended Reinhard roll-off, followed by a
 *    C1-continuous exponential soft shoulder tuned to the panel peak.
 *
 * The calibration instantiation precomputes a monotonic 256-entry 1D LUT via
 * [buildToneMapLut] for fast shader/CPU sampling, while [toneMap] provides
 * the exact per-channel evaluation.
 *
 * Pure black is sacred for additive optics: any input at or below
 * [HdrCalibrationProfile.blackFloor] (and every non-positive / NaN input)
 * maps to exact `0.0f` at every dimming level, ambient lux, transfer function
 * and tone curve.
 */
class Hdr10ToneMapCalibration(
    profile: HdrCalibrationProfile = HdrCalibrationProfile(),
) {
    /** Sanitised immutable profile used by this calibration. */
    val profile: HdrCalibrationProfile = profile.sanitized()

    /** Log-lux + electrochromic load (`0` dark/blackout .. `1` bright/clear). */
    val adaptationLoad: Float = adaptationLoad(
        this.profile.dimmingLevel,
        this.profile.ambientLux.toDouble(),
    ).toFloat()

    /**
     * Peak luminance after ambient and electrochromic adaptation. Never
     * exceeds the 1 050-nit panel peak; dark/blackout conditions lower the
     * comfortable drive while preserving highlight compression shape.
     */
    val effectivePeakNits: Float = adaptivePeakNits(this.profile).toFloat()

    /**
     * Soft-shoulder knee after adaptation. Brighter ambient light and a
     * clearer visor lower the knee (stronger highlight compression); dark
     * cinema conditions raise it for gentler roll-off.
     */
    val effectiveKneeStart: Float = adaptiveKneeStart(this.profile).toFloat()

    /** Normalised input floor at or below which output is exact `0.0f`. */
    val effectiveBlackFloor: Float
        get() = profile.blackFloor

    private val precomputedLut: FloatArray = computeToneMapLut(profile, HdrCalibrationProfile.LUT_SIZE)

    /**
     * Returns a defensive copy of the precomputed 256-entry 1D tone-map LUT.
     *
     * Entry `i` maps normalised input `i / 255` to display-encoded sRGB in
     * `0..1`. Entry `0` is always exact `0.0f`, every entry is finite and
     * within `0..1`, and the sequence is guaranteed non-decreasing.
     */
    fun buildToneMapLut(): FloatArray = precomputedLut.copyOf()

    /**
     * Fast LUT lookup with linear interpolation. Pure black (including any
     * input at or below [effectiveBlackFloor]) returns exact `0.0f`.
     */
    fun sampleLut(input: Float): Float {
        if (input.isNaN() || input <= 0f) return 0f
        val clamped = if (input >= 1f) 1f else input
        if (clamped <= profile.blackFloor) return 0f
        val maxIndex = precomputedLut.size - 1
        val position = clamped * maxIndex
        val index = position.toInt().coerceIn(0, maxIndex - 1)
        val fraction = position - index
        val a = precomputedLut[index]
        val b = precomputedLut[index + 1]
        return (a + (b - a) * fraction).coerceIn(0f, 1f)
    }

    /**
     * Exact per-channel tone map: encoded input signal `0..1` → display-ready
     * sRGB-encoded value `0..1`. Uses the profile's [HdrCalibrationProfile.transfer]
     * unless [transfer] is supplied.
     *
     * For a PQ profile, `pqInput <= blackFloor` maps to exact `0.0f`.
     */
    fun toneMap(input: Float, transfer: HdrTransferFunction? = null): Float =
        mapEncoded(
            signal = input,
            transfer = transfer ?: profile.transfer,
            curve = profile.curve,
            blackFloor = profile.blackFloor,
            effectivePeakNits = effectivePeakNits.toDouble(),
            effectiveKneeStart = effectiveKneeStart.toDouble(),
            hlgPeakNits = profile.hlgPeakNits.toDouble(),
        )

    /** Exact per-channel tone map forced to the SMPTE ST-2084 PQ path. */
    fun toneMapPq(pqInput: Float): Float = toneMap(pqInput, HdrTransferFunction.PQ_ST2084)

    /** Exact per-channel tone map forced to the ARIB STD-B67 HLG path. */
    fun toneMapHlg(hlgInput: Float): Float = toneMap(hlgInput, HdrTransferFunction.HLG_ARIB_B67)

    /** Tone map returning linear display light in `0..1` before sRGB encoding. */
    fun toneMapLinear(input: Float, transfer: HdrTransferFunction? = null): Float =
        mapLinear(
            signal = input,
            transfer = transfer ?: profile.transfer,
            curve = profile.curve,
            blackFloor = profile.blackFloor,
            effectivePeakNits = effectivePeakNits.toDouble(),
            effectiveKneeStart = effectiveKneeStart.toDouble(),
            hlgPeakNits = profile.hlgPeakNits.toDouble(),
        )

    /** Tone map returning absolute output nits after adaptive peak scaling. */
    fun toneMapNits(input: Float, transfer: HdrTransferFunction? = null): Float {
        val linear = toneMapLinear(input, transfer)
        if (linear <= 0f) return 0f
        return (linear.toDouble() * effectivePeakNits.toDouble()).toFloat().coerceAtLeast(0f)
    }

    /** Decodes one encoded input signal to absolute scene/display nits. */
    fun decodeNits(signal: Float, transfer: HdrTransferFunction? = null): Double {
        val s = sanitizeUnitFloat(signal)
        return when (transfer ?: profile.transfer) {
            HdrTransferFunction.PQ_ST2084 -> pqEotfNits(s.toDouble())
            HdrTransferFunction.HLG_ARIB_B67 -> hlgEotfNits(
                signal = s.toDouble(),
                peakNits = profile.hlgPeakNits.toDouble(),
            )
        }
    }

    /**
     * Maps an encoded RGB triple to display-encoded sRGB. Preserves pure
     * black exactly and never couples channels, so a `(0, g, b)` pixel keeps
     * `r == 0.0f` for additive optics.
     */
    fun mapRgb(
        r: Float,
        g: Float,
        b: Float,
        transfer: HdrTransferFunction? = null,
    ): FloatArray {
        val tf = transfer ?: profile.transfer
        return floatArrayOf(
            toneMap(r, tf),
            toneMap(g, tf),
            toneMap(b, tf),
        )
    }

    /** Maps an encoded RGB triple to opaque ARGB (`0xFFRRGGBB`). */
    fun mapToArgb(
        r: Float,
        g: Float,
        b: Float,
        transfer: HdrTransferFunction? = null,
    ): Int {
        val tf = transfer ?: profile.transfer
        val ri = quantizeChannel(toneMap(r, tf))
        val gi = quantizeChannel(toneMap(g, tf))
        val bi = quantizeChannel(toneMap(b, tf))
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    companion object {
        // ── SMPTE ST 2084 (PQ) constants ────────────────────────────────────
        const val PQ_MAX_NITS: Double = 10000.0
        const val PQ_M1: Double = 2610.0 / 16384.0
        const val PQ_M2: Double = (2523.0 / 4096.0) * 128.0
        const val PQ_C1: Double = 3424.0 / 4096.0
        const val PQ_C2: Double = (2413.0 / 4096.0) * 32.0
        const val PQ_C3: Double = (2392.0 / 4096.0) * 32.0

        // ── ARIB STD-B67 / BT.2100 (HLG) constants ──────────────────────────
        const val HLG_A: Double = 0.17883277
        const val HLG_B: Double = 0.28466892
        const val HLG_C: Double = 0.55991073
        const val HLG_SYSTEM_GAMMA: Double = 1.2
        const val HLG_NOMINAL_PEAK_NITS: Double = 1000.0

        // ── Tone-map constants ──────────────────────────────────────────────
        const val DEFAULT_LUT_SIZE: Int = HdrCalibrationProfile.LUT_SIZE
        const val DEFAULT_PEAK_NITS: Double = 1050.0
        const val REINHARD_WHITE_POINT: Double = 2.0
        const val MIN_ADAPTIVE_PEAK_SCALE: Double = 0.55
        const val MAX_ADAPTIVE_PEAK_SCALE: Double = 1.0
        private const val ADAPTIVE_KNEE_SHIFT: Double = 0.16
        private const val MAX_TONE_CURVE_INPUT: Double = 1.0e6

        /** Electrochromic transmission factors for levels 0 (clear) .. 5 (blackout). */
        private val ELECTROCHROMIC_TRANSMISSION: DoubleArray = doubleArrayOf(
            1.0,
            0.62,
            0.36,
            0.18,
            0.08,
            0.03,
        )

        // ── SMPTE ST 2084 PQ EOTF / OETF ────────────────────────────────────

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
            if (nits.isNaN() || nits <= 0.0) return 0.0
            if (nits == Double.POSITIVE_INFINITY) return 1.0
            val y = (nits / PQ_MAX_NITS).coerceIn(0.0, 1.0)
            if (y <= 0.0) return 0.0
            val ym1 = y.pow(PQ_M1)
            val numerator = PQ_C1 + PQ_C2 * ym1
            val denominator = 1.0 + PQ_C3 * ym1
            if (denominator <= 0.0) return 1.0
            return (numerator / denominator).pow(PQ_M2).coerceIn(0.0, 1.0)
        }

        /** PQ inverse EOTF for normalised luminance `0..1` (`1.0` = 10 000 nits). */
        fun pqOetfNormalized(linear: Double): Double =
            pqOetfFromNits(sanitizePositive(linear).coerceAtMost(1.0) * PQ_MAX_NITS)

        // ── ARIB STD-B67 / BT.2100 HLG ──────────────────────────────────────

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
         * HLG EOTF with the BT.2100 OOTF applied to a neutral channel:
         * `peakNits * inverseOetf(signal)^systemGamma`. Returns absolute nits.
         */
        fun hlgEotfNits(
            signal: Double,
            peakNits: Double = HLG_NOMINAL_PEAK_NITS,
            systemGamma: Double = HLG_SYSTEM_GAMMA,
        ): Double {
            val s = sanitizeUnit(signal)
            if (s <= 0.0) return 0.0
            val peak = if (peakNits.isFinite() && peakNits > 0.0) peakNits else HLG_NOMINAL_PEAK_NITS
            val gamma = if (systemGamma.isFinite()) systemGamma.coerceIn(0.5, 3.0) else HLG_SYSTEM_GAMMA
            val scene = hlgInverseOetf(s)
            if (scene <= 0.0) return 0.0
            return (peak * scene.pow(gamma)).coerceAtLeast(0.0)
        }

        /** Inverse of [hlgEotfNits]: absolute nits → HLG encoded signal `0..1`. */
        fun hlgSignalFromNits(
            nits: Double,
            peakNits: Double = HLG_NOMINAL_PEAK_NITS,
            systemGamma: Double = HLG_SYSTEM_GAMMA,
        ): Double {
            if (nits.isNaN() || nits <= 0.0) return 0.0
            if (nits == Double.POSITIVE_INFINITY) return 1.0
            val peak = if (peakNits.isFinite() && peakNits > 0.0) peakNits else HLG_NOMINAL_PEAK_NITS
            val gamma = if (systemGamma.isFinite()) systemGamma.coerceIn(0.5, 3.0) else HLG_SYSTEM_GAMMA
            val scene = (nits / peak).coerceIn(0.0, 1.0).pow(1.0 / gamma)
            return hlgOetf(scene)
        }

        // ── Tone-map curves ─────────────────────────────────────────────────

        /** Narkowicz ACES filmic fit; `0 → 0`, `1 → 0.8038`, asymptote ≈ 1.033. */
        fun acesFilmic(x: Double): Double {
            val v = sanitizePositive(x).coerceAtMost(MAX_TONE_CURVE_INPUT)
            val numerator = v * (2.51 * v + 0.03)
            val denominator = v * (2.43 * v + 0.59) + 0.14
            if (denominator <= 0.0) return 0.0
            return (numerator / denominator).coerceAtLeast(0.0)
        }

        /** ACES filmic fit normalised so `x = 1` maps to exactly `1.0`. */
        fun acesFilmicNormalized(x: Double): Double {
            val v = sanitizePositive(x).coerceAtMost(MAX_TONE_CURVE_INPUT)
            if (v <= 0.0) return 0.0
            val reference = acesFilmic(1.0)
            if (reference <= 0.0) return 0.0
            return acesFilmic(v) / reference
        }

        /**
         * Extended Reinhard curve:
         * `Ld = L (1 + L / Lw²) / (1 + L)`.
         * With default `whitePoint = 2.0`, `x = 2` maps to exactly `1.0`.
         * Intermediate values above the white point may exceed `1.0`; the
         * tone map always passes them through [softShoulder].
         */
        fun reinhardExtended(x: Double, whitePoint: Double = REINHARD_WHITE_POINT): Double {
            val v = sanitizePositive(x).coerceAtMost(MAX_TONE_CURVE_INPUT)
            val w = if (whitePoint.isFinite() && whitePoint > 0.0) whitePoint else REINHARD_WHITE_POINT
            return (v * (1.0 + v / (w * w)) / (1.0 + v)).coerceAtLeast(0.0)
        }

        /** Extended Reinhard normalised so `x = 1` maps to exactly `1.0`. */
        fun reinhardExtendedNormalized(
            x: Double,
            whitePoint: Double = REINHARD_WHITE_POINT,
        ): Double {
            val v = sanitizePositive(x).coerceAtMost(MAX_TONE_CURVE_INPUT)
            if (v <= 0.0) return 0.0
            val reference = reinhardExtended(1.0, whitePoint)
            if (reference <= 0.0) return 0.0
            return reinhardExtended(v, whitePoint) / reference
        }

        /** Alias for [reinhardExtended] with a standard white point. */
        fun reinhard(x: Double, whitePoint: Double = 1.0): Double =
            reinhardExtended(x, whitePoint)

        /** Alias for [reinhardExtendedNormalized]. */
        fun reinhardNormalized(x: Double, whitePoint: Double = REINHARD_WHITE_POINT): Double =
            reinhardExtendedNormalized(x, whitePoint)

        /**
         * Exponential soft shoulder starting at [kneeStart], continuous in
         * value and first derivative at the knee and asymptotic to `1.0`.
         */
        fun softShoulder(
            value: Double,
            kneeStart: Double = HdrCalibrationProfile.DEFAULT_KNEE_START.toDouble(),
        ): Double {
            val v = sanitizePositive(value)
            val knee = if (kneeStart.isFinite()) {
                kneeStart.coerceIn(0.0, 0.98)
            } else {
                HdrCalibrationProfile.DEFAULT_KNEE_START.toDouble()
            }
            if (v <= knee) return v.coerceIn(0.0, 1.0)
            val headroom = 1.0 - knee
            if (headroom <= 1e-9) return 1.0
            return (knee + headroom * (1.0 - exp(-(v - knee) / headroom))).coerceIn(0.0, 1.0)
        }

        // ── sRGB display encoding ───────────────────────────────────────────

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

        // ── Adaptive electrochromic / ambient model ─────────────────────────

        /** Electrochromic attenuation factor for dimming [level] `0..5`. */
        fun electrochromicTransmission(level: Int): Double =
            ELECTROCHROMIC_TRANSMISSION[
                level.coerceIn(
                    HdrCalibrationProfile.MIN_DIMMING_LEVEL,
                    HdrCalibrationProfile.MAX_DIMMING_LEVEL,
                )
            ]

        /** Clamps ambient lux to `0.1..100 000`, mapping NaN to the minimum. */
        fun sanitizeLux(ambientLux: Double): Double = when {
            ambientLux.isNaN() || ambientLux <= HdrCalibrationProfile.MIN_AMBIENT_LUX ->
                HdrCalibrationProfile.MIN_AMBIENT_LUX
            ambientLux >= HdrCalibrationProfile.MAX_AMBIENT_LUX ->
                HdrCalibrationProfile.MAX_AMBIENT_LUX
            else -> ambientLux
        }

        /** Perceptual log-lux position in `0.0..1.0` (`0.1` lux → `0`, `100 000` → `1`). */
        fun normalizedLogLux(ambientLux: Double): Double {
            val lux = sanitizeLux(ambientLux)
            val span = ln(HdrCalibrationProfile.MAX_AMBIENT_LUX / HdrCalibrationProfile.MIN_AMBIENT_LUX)
            return (ln(lux / HdrCalibrationProfile.MIN_AMBIENT_LUX) / span).coerceIn(0.0, 1.0)
        }

        /** Electrochromic clearance load: `1` clear (level 0) .. `0` blackout (level 5). */
        fun dimmingLoad(dimmingLevel: Int): Double {
            val level = dimmingLevel.coerceIn(
                HdrCalibrationProfile.MIN_DIMMING_LEVEL,
                HdrCalibrationProfile.MAX_DIMMING_LEVEL,
            )
            return 1.0 - level.toDouble() / HdrCalibrationProfile.MAX_DIMMING_LEVEL.toDouble()
        }

        /**
         * Combined visual load in `0..1`: `1` is bright ambient behind a
         * clear visor (strongest highlight compression / full peak drive),
         * `0` is pitch dark behind level-5 blackout.
         */
        fun adaptationLoad(dimmingLevel: Int, ambientLux: Double): Double {
            val ambient = normalizedLogLux(ambientLux)
            val clearance = dimmingLoad(dimmingLevel)
            return (0.55 * ambient + 0.45 * clearance).coerceIn(0.0, 1.0)
        }

        /** Effective peak luminance in nits for the given ambient/dimming state. */
        fun adaptivePeakNits(
            peakNits: Double,
            dimmingLevel: Int,
            ambientLux: Double,
        ): Double {
            val base = hdr10SanitizePeakNits(peakNits)
            val load = adaptationLoad(dimmingLevel, ambientLux)
            val scale = MIN_ADAPTIVE_PEAK_SCALE +
                (MAX_ADAPTIVE_PEAK_SCALE - MIN_ADAPTIVE_PEAK_SCALE) * load
            return base * scale
        }

        /** Effective peak luminance for [profile] (sanitised first). */
        fun adaptivePeakNits(profile: HdrCalibrationProfile): Double {
            val safe = profile.sanitized()
            return adaptivePeakNits(
                safe.peakNits.toDouble(),
                safe.dimmingLevel,
                safe.ambientLux.toDouble(),
            )
        }

        /**
         * Effective shoulder knee for the given ambient/dimming state.
         * Higher load shifts the knee earlier (stronger peak highlight
         * compression); lower load raises it for gentler cinematic roll-off.
         */
        fun adaptiveKneeStart(
            kneeStart: Double,
            dimmingLevel: Int,
            ambientLux: Double,
        ): Double {
            val base = if (kneeStart.isFinite()) {
                kneeStart.coerceIn(
                    HdrCalibrationProfile.MIN_KNEE_START.toDouble(),
                    HdrCalibrationProfile.MAX_KNEE_START.toDouble(),
                )
            } else {
                HdrCalibrationProfile.DEFAULT_KNEE_START.toDouble()
            }
            val load = adaptationLoad(dimmingLevel, ambientLux)
            val shifted = base - (load - 0.5) * ADAPTIVE_KNEE_SHIFT
            return shifted.coerceIn(0.65, 0.97)
        }

        /** Effective shoulder knee for [profile] (sanitised first). */
        fun adaptiveKneeStart(profile: HdrCalibrationProfile): Double {
            val safe = profile.sanitized()
            return adaptiveKneeStart(
                safe.kneeStart.toDouble(),
                safe.dimmingLevel,
                safe.ambientLux.toDouble(),
            )
        }

        /** Highlight-compression strength `0..1` (higher = earlier shoulder). */
        fun highlightCompressionStrength(
            dimmingLevel: Int,
            ambientLux: Double,
        ): Double = (1.0 - adaptiveKneeStart(
            HdrCalibrationProfile.DEFAULT_KNEE_START.toDouble(),
            dimmingLevel,
            ambientLux,
        )).coerceIn(0.0, 1.0)

        // ── LUT & static entry points ───────────────────────────────────────

        /** Creates a calibration for [profile]. */
        fun calibrate(profile: HdrCalibrationProfile = HdrCalibrationProfile()): Hdr10ToneMapCalibration =
            Hdr10ToneMapCalibration(profile)

        /**
         * Builds a monotonic 1D tone-map LUT for [profile].
         *
         * Defaults to 256 entries, each mapping `i / (size - 1)` to
         * display-encoded sRGB in `0..1`. The first entry is exact `0.0f`.
         */
        fun buildToneMapLut(
            profile: HdrCalibrationProfile = HdrCalibrationProfile(),
            size: Int = DEFAULT_LUT_SIZE,
        ): FloatArray = computeToneMapLut(profile, size)

        /** Stateless PQ tone-map evaluation for [profile]. */
        fun toneMapPq(pqInput: Float, profile: HdrCalibrationProfile): Float =
            Hdr10ToneMapCalibration(profile).toneMapPq(pqInput)

        /** Stateless HLG tone-map evaluation for [profile]. */
        fun toneMapHlg(hlgInput: Float, profile: HdrCalibrationProfile): Float =
            Hdr10ToneMapCalibration(profile).toneMapHlg(hlgInput)

        // ── Internal helpers ────────────────────────────────────────────────

        private fun computeToneMapLut(
            profile: HdrCalibrationProfile,
            requestedSize: Int,
        ): FloatArray {
            val safe = profile.sanitized()
            val size = requestedSize.coerceAtLeast(2)
            val lut = FloatArray(size)
            val effectivePeak = adaptivePeakNits(
                safe.peakNits.toDouble(),
                safe.dimmingLevel,
                safe.ambientLux.toDouble(),
            )
            val effectiveKnee = adaptiveKneeStart(
                safe.kneeStart.toDouble(),
                safe.dimmingLevel,
                safe.ambientLux.toDouble(),
            )
            var previous = 0f
            for (i in 0 until size) {
                val input = i.toFloat() / (size - 1).toFloat()
                var value = mapEncoded(
                    signal = input,
                    transfer = safe.transfer,
                    curve = safe.curve,
                    blackFloor = safe.blackFloor,
                    effectivePeakNits = effectivePeak,
                    effectiveKneeStart = effectiveKnee,
                    hlgPeakNits = safe.hlgPeakNits.toDouble(),
                )
                if (!value.isFinite() || value < 0f) value = 0f
                if (value > 1f) value = 1f
                if (i == 0) value = 0f
                // Enforce non-decreasing output even in the presence of
                // sub-ULP rounding in the transfer-function pow() chain.
                if (value < previous) value = previous
                lut[i] = value
                previous = value
            }
            return lut
        }

        private fun mapLinear(
            signal: Float,
            transfer: HdrTransferFunction,
            curve: ToneMappingCurve,
            blackFloor: Float,
            effectivePeakNits: Double,
            effectiveKneeStart: Double,
            hlgPeakNits: Double,
        ): Float {
            if (signal.isNaN() || signal <= 0f) return 0f
            val s = if (signal >= 1f) 1f else signal
            if (s <= blackFloor) return 0f
            val nits = when (transfer) {
                HdrTransferFunction.PQ_ST2084 -> pqEotfNits(s.toDouble())
                HdrTransferFunction.HLG_ARIB_B67 -> hlgEotfNits(s.toDouble(), hlgPeakNits)
            }
            if (!nits.isFinite() || nits <= 0.0) return 0f
            val peak = if (effectivePeakNits.isFinite() && effectivePeakNits > 0.0) {
                effectivePeakNits
            } else {
                DEFAULT_PEAK_NITS
            }
            val x = (nits / peak).coerceIn(0.0, MAX_TONE_CURVE_INPUT)
            if (x <= 0.0) return 0f
            val curved = when (curve) {
                ToneMappingCurve.ACES_FILMIC -> acesFilmicNormalized(x)
                ToneMappingCurve.REINHARD -> reinhardExtendedNormalized(x)
            }
            val linear = softShoulder(curved, effectiveKneeStart).coerceIn(0.0, 1.0)
            return linear.toFloat()
        }

        private fun mapEncoded(
            signal: Float,
            transfer: HdrTransferFunction,
            curve: ToneMappingCurve,
            blackFloor: Float,
            effectivePeakNits: Double,
            effectiveKneeStart: Double,
            hlgPeakNits: Double,
        ): Float {
            val linear = mapLinear(
                signal = signal,
                transfer = transfer,
                curve = curve,
                blackFloor = blackFloor,
                effectivePeakNits = effectivePeakNits,
                effectiveKneeStart = effectiveKneeStart,
                hlgPeakNits = hlgPeakNits,
            )
            if (linear <= 0f) return 0f
            return srgbOetf(linear.toDouble()).toFloat().coerceIn(0f, 1f)
        }

        private fun sanitizeUnit(value: Double): Double = when {
            value.isNaN() -> 0.0
            value <= 0.0 -> 0.0
            value >= 1.0 -> 1.0
            else -> value
        }

        private fun sanitizePositive(value: Double): Double = when {
            value.isNaN() || value <= 0.0 -> 0.0
            value == Double.POSITIVE_INFINITY -> Double.MAX_VALUE
            else -> value
        }

        private fun sanitizeUnitFloat(value: Float): Float = when {
            value.isNaN() || value <= 0f -> 0f
            value >= 1f -> 1f
            else -> value
        }

        private fun quantizeChannel(value: Float): Int {
            if (!value.isFinite()) return 0
            return (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }
}

private fun hdr10SanitizePeakNits(value: Double): Double =
    if (value.isFinite()) {
        value.coerceIn(
            HdrCalibrationProfile.MIN_PEAK_NITS.toDouble(),
            HdrCalibrationProfile.MAX_PEAK_NITS.toDouble(),
        )
    } else {
        HdrCalibrationProfile.DEFAULT_PEAK_NITS.toDouble()
    }

private fun hdr10SanitizeHlgPeakNits(value: Double): Double =
    if (value.isFinite()) {
        value.coerceIn(
            HdrCalibrationProfile.MIN_HLG_PEAK_NITS.toDouble(),
            HdrCalibrationProfile.MAX_HLG_PEAK_NITS.toDouble(),
        )
    } else {
        HdrCalibrationProfile.DEFAULT_HLG_PEAK_NITS.toDouble()
    }

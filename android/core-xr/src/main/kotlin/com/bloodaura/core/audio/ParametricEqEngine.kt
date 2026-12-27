package com.bloodaura.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Filter shape supported by the Audio EQ Cookbook biquad designer.
 *
 * The 10-band parametric EQ uses [LOW_SHELF] on band 0 (31 Hz), [PEAKING] on
 * bands 1..8 and [HIGH_SHELF] on band 9 (16 kHz).
 */
enum class ParametricEqShape {
    /** Low shelf: boosts or cuts everything below the corner frequency. */
    LOW_SHELF,

    /** Peaking ("bell") EQ: boosts or cuts around the centre frequency. */
    PEAKING,

    /** High shelf: boosts or cuts everything above the corner frequency. */
    HIGH_SHELF,
}

/**
 * Normalised second-order IIR coefficients in the Audio EQ Cookbook form
 * `H(z) = (b0 + b1 z^-1 + b2 z^-2) / (1 + a1 z^-1 + a2 z^-2)`.
 *
 * Coefficients are held in [Double] so that 31 Hz bands at 48 kHz (whose poles
 * sit very close to the unit circle) stay accurate even though audio is
 * processed from and to [Float] buffers.
 */
data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    /** True when every coefficient is a finite number. */
    val isFinite: Boolean
        get() = b0.isFinite() && b1.isFinite() && b2.isFinite() && a1.isFinite() && a2.isFinite()

    /**
     * True when `z^2 + a1 z + a2` has both roots strictly inside the unit
     * circle (Jury / Schur-Cohn criterion: `|a2| < 1` and `|a1| < 1 + a2`), so
     * the Direct Form II Transposed recursion is guaranteed to be stable.
     */
    val isStable: Boolean
        get() = isFinite && abs(a2) < 1.0 && abs(a1) < 1.0 + a2

    /**
     * Magnitude response of this biquad at [frequencyHz], in dB, for
     * [sampleRateHz].
     *
     * Frequencies are clamped to `[0, sampleRateHz / 2]`; non-finite or
     * invalid inputs return `0.0` (neutral gain) instead of NaN.
     */
    fun responseDbAt(frequencyHz: Double, sampleRateHz: Double): Double {
        if (!isFinite || !frequencyHz.isFinite() || !sampleRateHz.isFinite() || sampleRateHz <= 0.0) return 0.0
        val clamped = frequencyHz.coerceIn(0.0, sampleRateHz / 2.0)
        val w = 2.0 * PI * clamped / sampleRateHz
        val cos1 = cos(w)
        val sin1 = sin(w)
        val cos2 = cos(2.0 * w)
        val sin2 = sin(2.0 * w)
        // z^-1 = cos(w) - j sin(w); z^-2 = cos(2w) - j sin(2w).
        val numRe = b0 + b1 * cos1 + b2 * cos2
        val numIm = -(b1 * sin1 + b2 * sin2)
        val denRe = 1.0 + a1 * cos1 + a2 * cos2
        val denIm = -(a1 * sin1 + a2 * sin2)
        val numMagSq = numRe * numRe + numIm * numIm
        val denMagSq = denRe * denRe + denIm * denIm
        if (!numMagSq.isFinite() || !denMagSq.isFinite() || denMagSq <= 0.0) return 0.0
        if (numMagSq <= 0.0) return Double.NEGATIVE_INFINITY
        return 10.0 * log10(numMagSq / denMagSq)
    }

    companion object {
        /** Exact pass-through biquad: `y[n] = x[n]`. */
        val IDENTITY: BiquadCoefficients = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * Robert Bristow-Johnson "Audio EQ Cookbook" biquad coefficient calculator
 * covering low-shelf, peaking and high-shelf filters.
 *
 * Every design is normalised by `a0` and sanitised: non-finite or out-of-range
 * inputs are clamped into a range that is provably stable, and a 0 dB design
 * returns [BiquadCoefficients.IDENTITY] so a flat EQ is bit-transparent.
 */
object BiquadCalculator {
    /** Lowest centre / corner frequency accepted, in Hz. */
    const val MIN_FREQUENCY_HZ: Double = 10.0

    /** Highest accepted frequency as a fraction of the sample rate (< Nyquist). */
    const val MAX_NYQUIST_RATIO: Double = 0.45

    /** Gain range accepted by the designer, in dB. */
    const val MIN_GAIN_DB: Double = -24.0

    /** Gain range accepted by the designer, in dB. */
    const val MAX_GAIN_DB: Double = 24.0

    /** Q range for peaking filters. */
    const val MIN_Q: Double = 0.1

    /** Q range for peaking filters. */
    const val MAX_Q: Double = 20.0

    /** Q used when the caller passes a non-finite Q. */
    const val DEFAULT_Q: Double = 0.7071067811865476

    /** Shelf slope `S` range (1.0 is maximally flat without overshoot). */
    const val MIN_SHELF_SLOPE: Double = 0.1

    /** Shelf slope `S` range; capped so `(A + 1/A)(1/S - 1) + 2` stays non-negative for ±24 dB. */
    const val MAX_SHELF_SLOPE: Double = 1.5

    /** Default Cookbook shelf slope. */
    const val DEFAULT_SHELF_SLOPE: Double = 1.0

    /** Sample rates outside this range fall back to identity coefficients. */
    const val MIN_SAMPLE_RATE_HZ: Double = 1000.0

    /** Sample rates above this value are clamped. */
    const val MAX_SAMPLE_RATE_HZ: Double = 768000.0

    private const val ZERO_GAIN_EPSILON_DB = 1e-6
    private const val EPSILON = 1e-12

    /**
     * Designs one biquad section.
     *
     * @param shape filter family.
     * @param frequencyHz centre frequency (peaking) or corner frequency (shelves).
     * @param gainDb peak gain at [frequencyHz] for peaking, shelf gain for shelves.
     * @param q quality factor for peaking filters; ignored by shelves (Cookbook `alpha` uses [shelfSlope]).
     * @param sampleRateHz filter sample rate in Hz.
     * @param shelfSlope Cookbook shelf slope `S` in `[0.1, 1.5]`.
     * @return normalised, finite and stable coefficients; identity for invalid or 0 dB input.
     */
    fun design(
        shape: ParametricEqShape,
        frequencyHz: Double,
        gainDb: Double,
        q: Double,
        sampleRateHz: Double,
        shelfSlope: Double = DEFAULT_SHELF_SLOPE,
    ): BiquadCoefficients {
        if (!sampleRateHz.isFinite() || sampleRateHz < MIN_SAMPLE_RATE_HZ) return BiquadCoefficients.IDENTITY
        if (!frequencyHz.isFinite() || !gainDb.isFinite()) return BiquadCoefficients.IDENTITY
        val fs = sampleRateHz.coerceAtMost(MAX_SAMPLE_RATE_HZ)
        val gain = gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        if (abs(gain) < ZERO_GAIN_EPSILON_DB) return BiquadCoefficients.IDENTITY
        val maxFrequency = fs * MAX_NYQUIST_RATIO
        if (maxFrequency < MIN_FREQUENCY_HZ) return BiquadCoefficients.IDENTITY
        val f0 = frequencyHz.coerceIn(MIN_FREQUENCY_HZ, maxFrequency)
        val qq = if (q.isFinite()) q.coerceIn(MIN_Q, MAX_Q) else DEFAULT_Q
        val slope = if (shelfSlope.isFinite()) {
            shelfSlope.coerceIn(MIN_SHELF_SLOPE, MAX_SHELF_SLOPE)
        } else {
            DEFAULT_SHELF_SLOPE
        }

        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val a = 10.0.pow(gain / 40.0)

        return when (shape) {
            ParametricEqShape.PEAKING -> {
                val alpha = sinW0 / (2.0 * qq)
                normalize(
                    b0 = 1.0 + alpha * a,
                    b1 = -2.0 * cosW0,
                    b2 = 1.0 - alpha * a,
                    a0 = 1.0 + alpha / a,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha / a,
                )
            }

            ParametricEqShape.LOW_SHELF -> {
                val alpha = shelfAlpha(sinW0, a, slope)
                val sqrtA = sqrt(a)
                normalize(
                    b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha),
                    b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
                    b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha),
                    a0 = (a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha,
                    a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
                    a2 = (a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha,
                )
            }

            ParametricEqShape.HIGH_SHELF -> {
                val alpha = shelfAlpha(sinW0, a, slope)
                val sqrtA = sqrt(a)
                normalize(
                    b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha),
                    b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
                    b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha),
                    a0 = (a + 1.0) - (a - 1.0) * cosW0 + 2.0 * sqrtA * alpha,
                    a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
                    a2 = (a + 1.0) - (a - 1.0) * cosW0 - 2.0 * sqrtA * alpha,
                )
            }
        }
    }

    private fun shelfAlpha(sinW0: Double, a: Double, slope: Double): Double {
        val radicand = ((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).coerceAtLeast(0.0)
        return sinW0 / 2.0 * sqrt(radicand)
    }

    private fun normalize(
        b0: Double,
        b1: Double,
        b2: Double,
        a0: Double,
        a1: Double,
        a2: Double,
    ): BiquadCoefficients {
        if (!a0.isFinite() || abs(a0) < EPSILON) return BiquadCoefficients.IDENTITY
        val normalised = BiquadCoefficients(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
        return if (normalised.isFinite) normalised else BiquadCoefficients.IDENTITY
    }
}

/**
 * Stateless soft-knee peak limiter used as the final safety stage of [ParametricEqEngine].
 *
 * [thresholdDb] is the ceiling: no sample leaves the limiter above it. Gain
 * reduction begins at `thresholdDb - kneeDb / 2`; across the knee the gain
 * curve is quadratic in dB (C1-continuous, so there is no hard-clip edge) and
 * reaches the ceiling at `thresholdDb + kneeDb / 2`, staying there above it.
 *
 * The defaults (ceiling -1 dBFS, 4 dB knee) leave everything below -3 dBFS
 * untouched while guaranteeing that a hot mix can never exceed -1 dBFS.
 *
 * Non-finite input samples are replaced with silence.
 */
class SoftKneeLimiter(
    thresholdDb: Float = DEFAULT_THRESHOLD_DB,
    kneeDb: Float = DEFAULT_KNEE_DB,
) {
    /** Output ceiling in dBFS, clamped to `[-24, 0]`. */
    val thresholdDb: Float = if (thresholdDb.isFinite()) {
        thresholdDb.coerceIn(MIN_THRESHOLD_DB, MAX_THRESHOLD_DB)
    } else {
        DEFAULT_THRESHOLD_DB
    }

    /** Width of the soft knee in dB, clamped to `[0, 24]`. */
    val kneeDb: Float = if (kneeDb.isFinite()) kneeDb.coerceIn(0f, MAX_KNEE_DB) else DEFAULT_KNEE_DB

    /** Input level in dBFS at which gain reduction starts. */
    val kneeStartDb: Float get() = thresholdDb - kneeDb / 2f

    /** Input level in dBFS at which the output reaches the ceiling and stops rising. */
    val kneeTopDb: Float get() = thresholdDb + kneeDb / 2f

    /** Linear ceiling, `10^(thresholdDb / 20)`. */
    val ceilingLinear: Float = 10.0.pow(thresholdDb.toDouble() / 20.0).toFloat()

    private val ceilingDb: Double = thresholdDb.toDouble()
    private val kneeWidthDb: Double = kneeDb.toDouble()
    private val kneeStartLevelDb: Double = ceilingDb - kneeWidthDb / 2.0
    private val ceilingLinearD: Double = ceilingLinear.toDouble()
    private val kneeStartLinear: Double = 10.0.pow(kneeStartLevelDb / 20.0)
    private val kneeTopLinear: Double = 10.0.pow((ceilingDb + kneeWidthDb / 2.0) / 20.0)

    /**
     * Limits one sample. Non-finite input returns `0f`; every other sample is
     * returned finite and within `±ceilingLinear`.
     *
     * Below [kneeStartDb] the sample is returned unchanged. Between
     * [kneeStartDb] and [kneeTopDb] the quadratic soft-knee gain curve is
     * applied, bringing the output smoothly up to the ceiling; at or above
     * [kneeTopDb] the output is pinned to the ceiling.
     */
    fun limit(sample: Float): Float {
        if (!sample.isFinite()) return 0f
        val magnitude = abs(sample.toDouble())
        if (magnitude <= kneeStartLinear) return sample
        if (magnitude >= kneeTopLinear) return if (sample < 0f) -ceilingLinear else ceilingLinear
        // kneeStartLinear < |x| < kneeTopLinear implies kneeWidthDb > 0.
        val levelDb = 20.0 * log10(magnitude)
        val overKneeDb = levelDb - kneeStartLevelDb
        val gainDb = -(overKneeDb * overKneeDb) / (2.0 * kneeWidthDb)
        val limited = sample.toDouble() * 10.0.pow(gainDb / 20.0)
        return if (limited.isFinite()) limited.toFloat() else 0f
    }

    /** Limits `buffer[offset until offset + length]` in place without allocating. */
    fun applyInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length size=${buffer.size}")
        }
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = limit(buffer[i])
        }
    }

    companion object {
        const val DEFAULT_THRESHOLD_DB: Float = -1f
        const val DEFAULT_KNEE_DB: Float = 4f
        const val MIN_THRESHOLD_DB: Float = -24f
        const val MAX_THRESHOLD_DB: Float = 0f
        const val MAX_KNEE_DB: Float = 24f
    }
}

/**
 * ITU-R BS.1770-4 loudness measurement and target-gain helper for mono program
 * material (each spatial window is normalised before it is panned to the speakers).
 *
 * Implements the two-stage K-weighting pre-filter, 400 ms gated blocks with a
 * 100 ms hop, the -70 LUFS absolute gate and the -10 LU relative gate. Segments
 * shorter than one 400 ms block are measured ungated over their whole length so
 * short UI / TTS clips still get a usable reading. Samples that are not finite
 * are treated as silence.
 *
 * Calibration: a full-scale 997 Hz mono sine reads about -3.01 LUFS, so the same
 * tone in both stereo channels reads about 0 LUFS, matching BS.1770.
 */
object LoudnessNormalizer {
    /** Typical target for mixed content, in LUFS. */
    const val DEFAULT_TARGET_LUFS: Float = -16f
    const val MIN_TARGET_LUFS: Float = -40f
    const val MAX_TARGET_LUFS: Float = -5f

    /** Blocks quieter than this are discarded by the absolute gate. */
    const val ABSOLUTE_GATE_LUFS: Double = -70.0

    /** Blocks quieter than `(gated mean - 10 LU)` are discarded by the relative gate. */
    const val RELATIVE_GATE_LU: Double = -10.0

    /** Default maximum boost and cut applied by [gainForTarget]. */
    const val MAX_BOOST_DB: Float = 12f
    const val MAX_CUT_DB: Float = 12f

    /** Hard upper bound for the boost / cut limits accepted by [gainDbForTarget]. */
    const val MAX_GAIN_LIMIT_DB: Float = 24f

    const val DEFAULT_SAMPLE_RATE_HZ: Float = 48000f
    const val MIN_SAMPLE_RATE_HZ: Float = 8000f
    const val MAX_SAMPLE_RATE_HZ: Float = 192000f

    /** Gating block and hop durations, in seconds. */
    const val BLOCK_SECONDS: Double = 0.4
    const val HOP_SECONDS: Double = 0.1

    private const val LUFS_OFFSET = -0.691

    /**
     * Integrated loudness of mono [samples] in LUFS, using BS.1770-4 gating.
     *
     * @return loudness in LUFS, or [Float.NEGATIVE_INFINITY] for empty,
     *   silent or fully gated-out material (e.g. anything below -70 LUFS).
     * @throws IllegalArgumentException if the offset / length range is invalid.
     */
    fun integratedLufs(
        samples: FloatArray,
        sampleRateHz: Float,
        offset: Int = 0,
        length: Int = samples.size - offset,
    ): Float {
        if (offset < 0 || length < 0 || offset > samples.size - length) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length size=${samples.size}")
        }
        if (length == 0) return Float.NEGATIVE_INFINITY
        val fs = sanitizeSampleRate(sampleRateHz)
        val hop = max(1, (fs * HOP_SECONDS).roundToInt())
        val block = hop * 4
        val filter = KWeightingFilter(fs.toDouble())
        val end = offset + length

        if (length < block) {
            var sum = 0.0
            for (i in offset until end) {
                val filtered = filter.process(sane(samples[i]))
                sum += filtered * filtered
            }
            return loudnessFromMeanSquare(sum / length.toDouble()).toFloat()
        }

        val hopCount = length / hop
        val hopEnergy = DoubleArray(hopCount)
        var index = offset
        for (h in 0 until hopCount) {
            var sum = 0.0
            val hopEnd = index + hop
            while (index < hopEnd) {
                val filtered = filter.process(sane(samples[index]))
                sum += filtered * filtered
                index++
            }
            hopEnergy[h] = sum
        }

        val blockCount = hopCount - 3
        val blockEnergy = DoubleArray(blockCount)
        for (b in 0 until blockCount) {
            blockEnergy[b] = (hopEnergy[b] + hopEnergy[b + 1] + hopEnergy[b + 2] + hopEnergy[b + 3]) / block.toDouble()
        }

        var absoluteSum = 0.0
        var absoluteCount = 0
        for (b in 0 until blockCount) {
            val energy = blockEnergy[b]
            if (loudnessFromMeanSquare(energy) > ABSOLUTE_GATE_LUFS) {
                absoluteSum += energy
                absoluteCount++
            }
        }
        if (absoluteCount == 0) return Float.NEGATIVE_INFINITY

        val relativeGate = loudnessFromMeanSquare(absoluteSum / absoluteCount) + RELATIVE_GATE_LU
        var gatedSum = 0.0
        var gatedCount = 0
        for (b in 0 until blockCount) {
            val energy = blockEnergy[b]
            val blockLoudness = loudnessFromMeanSquare(energy)
            if (blockLoudness > ABSOLUTE_GATE_LUFS && blockLoudness > relativeGate) {
                gatedSum += energy
                gatedCount++
            }
        }
        if (gatedCount == 0) return Float.NEGATIVE_INFINITY
        return loudnessFromMeanSquare(gatedSum / gatedCount).toFloat()
    }

    /**
     * Gain in dB needed to move [measuredLufs] to [targetLufs], clamped to
     * `[-maxCutDb, +maxBoostDb]`. Returns `0f` when either loudness is not
     * finite (e.g. silence), so silent buffers are never boosted.
     */
    fun gainDbForTarget(
        measuredLufs: Float,
        targetLufs: Float = DEFAULT_TARGET_LUFS,
        maxBoostDb: Float = MAX_BOOST_DB,
        maxCutDb: Float = MAX_CUT_DB,
    ): Float {
        if (!measuredLufs.isFinite() || !targetLufs.isFinite()) return 0f
        val boost = if (maxBoostDb.isFinite()) maxBoostDb.coerceIn(0f, MAX_GAIN_LIMIT_DB) else MAX_BOOST_DB
        val cut = if (maxCutDb.isFinite()) maxCutDb.coerceIn(0f, MAX_GAIN_LIMIT_DB) else MAX_CUT_DB
        val gainDb = targetLufs.toDouble() - measuredLufs.toDouble()
        if (!gainDb.isFinite()) return 0f
        return gainDb.coerceIn(-cut.toDouble(), boost.toDouble()).toFloat()
    }

    /**
     * Linear gain (`10^(dB/20)`) that moves [measuredLufs] to [targetLufs],
     * clamped to the boost / cut limits. Returns `1f` when either loudness is
     * not finite, so silence passes through at unity.
     */
    fun gainForTarget(
        measuredLufs: Float,
        targetLufs: Float = DEFAULT_TARGET_LUFS,
        maxBoostDb: Float = MAX_BOOST_DB,
        maxCutDb: Float = MAX_CUT_DB,
    ): Float {
        if (!measuredLufs.isFinite() || !targetLufs.isFinite()) return 1f
        val gainDb = gainDbForTarget(measuredLufs, targetLufs, maxBoostDb, maxCutDb)
        return 10.0.pow(gainDb.toDouble() / 20.0).toFloat()
    }

    private fun sanitizeSampleRate(sampleRateHz: Float): Float =
        if (sampleRateHz.isFinite()) {
            sampleRateHz.coerceIn(MIN_SAMPLE_RATE_HZ, MAX_SAMPLE_RATE_HZ)
        } else {
            DEFAULT_SAMPLE_RATE_HZ
        }

    private fun sane(sample: Float): Double = if (sample.isFinite()) sample.toDouble() else 0.0

    private fun loudnessFromMeanSquare(meanSquare: Double): Double =
        if (meanSquare > 0.0 && meanSquare.isFinite()) {
            LUFS_OFFSET + 10.0 * log10(meanSquare)
        } else {
            Double.NEGATIVE_INFINITY
        }
}

/**
 * Curated 10-band curves for the XREAL Aura open-ear Bose speakers.
 *
 * [gainsDb] lists the requested gain for bands 0..9: 31 Hz, 62 Hz, 125 Hz,
 * 250 Hz, 500 Hz, 1 kHz, 2 kHz, 4 kHz, 8 kHz and 16 kHz (see
 * [ParametricEqEngine.BAND_FREQUENCIES_HZ]). Band 0 is a low shelf and band 9 a
 * high shelf, so their listed gain is reached fully below 31 Hz / above
 * 16 kHz and sits at half the listed dB at the corner frequency itself.
 */
enum class ParametricEqPreset(
    val displayName: String,
    val description: String,
    val gainsDb: List<Float>,
) {
    /**
     * Default curve for the unsealed Bose open-ear drivers: restores sub-bass
     * that leaks away without an earpiece seal, softens the 2-4 kHz nasal
     * region and lifts air above 8 kHz.
     */
    BOSE_OPEN_EAR_COMP(
        displayName = "Bose Open-Ear Comp",
        description = "Restores unsealed sub-bass, softens 2-4 kHz nasal shout and adds air.",
        gainsDb = listOf(4.0f, 3.0f, 1.5f, 0.0f, -0.5f, -0.5f, -1.5f, -1.0f, 1.0f, 2.5f),
    ),

    /** IMAX-style LFE shelf with punch at 62 Hz, a 250 Hz mud cut and gentle air. */
    IMAX_SUB_PUNCH(
        displayName = "IMAX Sub Punch",
        description = "Deep LFE shelf and 62 Hz punch with a 250 Hz mud cut and gentle air lift.",
        gainsDb = listOf(6.0f, 5.0f, 2.5f, -2.0f, -1.0f, 0.0f, 0.0f, 0.5f, 1.0f, 1.5f),
    ),

    /** Low-mid scoop with a 2-5 kHz presence lift for pinpoint footsteps and gunfire cues. */
    GAMING_FOOTSTEPS(
        displayName = "Gaming Footsteps",
        description = "Low-mid scoop and 2-5 kHz presence lift for pinpoint footsteps and gunfire cues.",
        gainsDb = listOf(1.0f, 1.0f, -1.0f, -2.5f, -2.0f, 0.0f, 2.0f, 4.0f, 3.0f, 1.5f),
    ),

    /** Speech-forward curve: trims boom and lifts 1-4 kHz intelligibility. */
    VOICE_PRESENCE(
        displayName = "Voice Presence",
        description = "Speech-forward curve: trims boom and lifts 1-4 kHz intelligibility.",
        gainsDb = listOf(-2.0f, -2.0f, -1.0f, -0.5f, 0.0f, 2.0f, 3.0f, 2.5f, 1.5f, 0.5f),
    ),

    /** Unity reference: every band at 0 dB, bit-transparent pass-through. */
    FLAT_REFERENCE(
        displayName = "Flat Reference",
        description = "Unity reference: all ten bands at 0 dB, bit-transparent pass-through.",
        gainsDb = listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
    ),
}

/**
 * 10-band parametric biquad EQ tuned for the XREAL Aura open-ear Bose speakers,
 * with a final soft-knee limiter and BS.1770 LUFS target gain.
 *
 * Signal path: bands 0..9 (Direct Form II Transposed, `Double` state) and then
 * the [limiter] when [limiterEnabled]. [processBlockNormalized] additionally
 * measures post-EQ loudness and applies [targetLufs] makeup gain before the
 * limiter. [processBlock] performs zero heap allocations in its steady state.
 *
 * Band layout (one octave spacing, fixed):
 *
 * | Band | Frequency | Shape |
 * |------|-----------|-------|
 * | 0 | 31 Hz | low shelf |
 * | 1..8 | 62 Hz, 125 Hz, 250 Hz, 500 Hz, 1 kHz, 2 kHz, 4 kHz, 8 kHz | peaking |
 * | 9 | 16 kHz | high shelf |
 *
 * Any configuration change (preset, band gain, sample rate) redesigns the
 * affected coefficients and resets their filter state, so stale transients can
 * never leak into the new curve.
 *
 * Thread-safety: this class is not thread-safe. Configure it from the control
 * thread before handing blocks to a single audio thread.
 */
class ParametricEqEngine(
    sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    initialPreset: ParametricEqPreset = ParametricEqPreset.BOSE_OPEN_EAR_COMP,
) {
    /** Sample rate in Hz, clamped to `[8000, 192000]`; changing it redesigns all bands and resets state. */
    var sampleRateHz: Float = sanitizeSampleRate(sampleRateHz)
        set(value) {
            val sanitized = sanitizeSampleRate(value)
            if (field == sanitized) return
            field = sanitized
            recomputeAll()
        }

    /** Active preset, or `null` while band gains differ from every built-in curve. */
    var preset: ParametricEqPreset? = initialPreset
        private set

    /** Active preset name, or [CUSTOM_PRESET_NAME] after manual band edits. */
    val presetName: String get() = preset?.name ?: CUSTOM_PRESET_NAME

    /** Target integrated loudness in LUFS for [loudnessGainFor] and [processBlockNormalized]. */
    var targetLufs: Float = LoudnessNormalizer.DEFAULT_TARGET_LUFS
        set(value) {
            field = if (value.isFinite()) {
                value.coerceIn(LoudnessNormalizer.MIN_TARGET_LUFS, LoudnessNormalizer.MAX_TARGET_LUFS)
            } else {
                LoudnessNormalizer.DEFAULT_TARGET_LUFS
            }
        }

    /** Maximum loudness makeup boost in dB, clamped to `[0, 24]`. */
    var maxLoudnessBoostDb: Float = LoudnessNormalizer.MAX_BOOST_DB
        set(value) {
            field = if (value.isFinite()) {
                value.coerceIn(0f, LoudnessNormalizer.MAX_GAIN_LIMIT_DB)
            } else {
                LoudnessNormalizer.MAX_BOOST_DB
            }
        }

    /** Maximum loudness attenuation in dB, clamped to `[0, 24]`. */
    var maxLoudnessCutDb: Float = LoudnessNormalizer.MAX_CUT_DB
        set(value) {
            field = if (value.isFinite()) {
                value.coerceIn(0f, LoudnessNormalizer.MAX_GAIN_LIMIT_DB)
            } else {
                LoudnessNormalizer.MAX_CUT_DB
            }
        }

    /** When true (default) every processing call ends with [limiter]. */
    var limiterEnabled: Boolean = true

    /** Soft-knee limiter applied after the EQ bands. Replace it to change ceiling or knee. */
    var limiter: SoftKneeLimiter = SoftKneeLimiter()

    private val gainsDb = FloatArray(BAND_COUNT)
    private val coeffs = Array(BAND_COUNT) { BiquadCoefficients.IDENTITY }
    private val b0 = DoubleArray(BAND_COUNT)
    private val b1 = DoubleArray(BAND_COUNT)
    private val b2 = DoubleArray(BAND_COUNT)
    private val a1 = DoubleArray(BAND_COUNT)
    private val a2 = DoubleArray(BAND_COUNT)
    private val state1 = DoubleArray(BAND_COUNT)
    private val state2 = DoubleArray(BAND_COUNT)

    init {
        loadPreset(initialPreset)
    }

    // ── Configuration ───────────────────────────────────────────────────────

    /** Applies one of the curated curves and resets all filter state. */
    fun setPreset(preset: ParametricEqPreset) = loadPreset(preset)

    /** Gain of [band] in dB. */
    fun bandGainDb(band: Int): Float {
        checkBand(band)
        return gainsDb[band]
    }

    /** Centre / corner frequency of [band] in Hz. */
    fun bandFrequencyHz(band: Int): Float {
        checkBand(band)
        return BAND_FREQUENCIES_HZ[band]
    }

    /** Filter shape of [band]. */
    fun bandShape(band: Int): ParametricEqShape {
        checkBand(band)
        return BAND_SHAPES[band]
    }

    /** Quality factor of [band] (used by peaking bands). */
    fun bandQ(band: Int): Float {
        checkBand(band)
        return BAND_Q[band]
    }

    /** Current normalised coefficients of [band]. */
    fun coefficients(band: Int): BiquadCoefficients {
        checkBand(band)
        return coeffs[band]
    }

    /** Copy of the ten current band gains in dB (safe to retain for UI / snapshots). */
    fun snapshotGainsDb(): FloatArray = gainsDb.copyOf()

    /**
     * Sets one band gain in dB, clamped to `[-12, +12]`; non-finite values
     * become `0 dB`. The preset becomes [CUSTOM_PRESET_NAME] unless the
     * resulting ten gains exactly match a built-in preset, which is re-selected.
     */
    fun setBandGainDb(band: Int, gainDb: Float) {
        checkBand(band)
        val clamped = clampBandGain(gainDb)
        if (gainsDb[band] == clamped) return
        gainsDb[band] = clamped
        recomputeBand(band)
        preset = findMatchingPreset()
    }

    /**
     * Replaces all ten band gains at once. Non-finite entries become `0 dB` and
     * finite entries are clamped to `[-12, +12]`. A matching built-in preset is
     * re-selected automatically.
     *
     * @throws IllegalArgumentException if [gains] does not have exactly [BAND_COUNT] entries.
     */
    fun setBandGainsDb(gains: FloatArray) {
        require(gains.size == BAND_COUNT) { "Expected $BAND_COUNT gains, got ${gains.size}" }
        for (band in 0 until BAND_COUNT) {
            gainsDb[band] = clampBandGain(gains[band])
        }
        preset = findMatchingPreset()
        recomputeAll()
    }

    /** Clears the filter delay lines (click-free restart after a seek or preset morph). */
    fun reset() {
        state1.fill(0.0)
        state2.fill(0.0)
    }

    // ── Response evaluation ─────────────────────────────────────────────────

    /**
     * Combined magnitude response of all ten bands at [hz], in dB.
     *
     * Frequencies above Nyquist are evaluated at Nyquist, non-positive
     * frequencies at DC, and non-finite frequencies return `0f`.
     */
    fun responseDbAt(hz: Float): Float {
        if (!hz.isFinite()) return 0f
        val fs = sampleRateHz.toDouble()
        val frequency = hz.toDouble()
        var total = 0.0
        for (band in 0 until BAND_COUNT) {
            val db = coeffs[band].responseDbAt(frequency, fs)
            if (db.isFinite()) total += db
        }
        return if (total.isFinite()) total.toFloat() else 0f
    }

    // ── Processing ──────────────────────────────────────────────────────────

    /**
     * Runs `buffer[offset until offset + length]` through all ten biquad bands
     * in Direct Form II Transposed and then through [limiter] when enabled.
     *
     * Zero heap allocations. Non-finite input samples are treated as silence
     * and any non-finite intermediate state is discarded, so the output buffer
     * is always finite.
     *
     * @throws IllegalArgumentException if the offset / length range is invalid.
     */
    fun processBlock(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length size=${buffer.size}")
        }
        if (length == 0) return
        applyEq(buffer, offset, length)
        if (limiterEnabled) limiter.applyInPlace(buffer, offset, length)
    }

    /** Integrated loudness of `buffer[offset until offset + length]` in LUFS (see [LoudnessNormalizer]). */
    fun measureLufs(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset): Float =
        LoudnessNormalizer.integratedLufs(buffer, sampleRateHz, offset, length)

    /** Linear makeup gain that moves the block's measured loudness to [targetLufs], within the boost / cut limits. */
    fun loudnessGainFor(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset): Float =
        LoudnessNormalizer.gainForTarget(
            measuredLufs = measureLufs(buffer, offset, length),
            targetLufs = targetLufs,
            maxBoostDb = maxLoudnessBoostDb,
            maxCutDb = maxLoudnessCutDb,
        )

    /**
     * EQ, then LUFS target gain, then the soft-knee limiter:
     *
     * 1. runs the ten EQ bands in place,
     * 2. measures integrated loudness of the EQ'd block,
     * 3. applies the linear gain that reaches [targetLufs] (clamped to the
     *    boost / cut limits, `1` for silence),
     * 4. applies [limiter] when [limiterEnabled].
     *
     * @return the linear loudness gain that was applied (`1f` for empty or silent blocks).
     * @throws IllegalArgumentException if the offset / length range is invalid.
     */
    fun processBlockNormalized(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset): Float {
        if (offset < 0 || length < 0 || offset > buffer.size - length) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length size=${buffer.size}")
        }
        if (length == 0) return 1f
        applyEq(buffer, offset, length)
        val gain = LoudnessNormalizer.gainForTarget(
            measuredLufs = LoudnessNormalizer.integratedLufs(buffer, sampleRateHz, offset, length),
            targetLufs = targetLufs,
            maxBoostDb = maxLoudnessBoostDb,
            maxCutDb = maxLoudnessCutDb,
        )
        if (gain != 1f) {
            val end = offset + length
            for (i in offset until end) {
                val scaled = buffer[i] * gain
                buffer[i] = if (scaled.isFinite()) scaled else 0f
            }
        }
        if (limiterEnabled) limiter.applyInPlace(buffer, offset, length)
        return gain
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun loadPreset(preset: ParametricEqPreset) {
        for (band in 0 until BAND_COUNT) {
            gainsDb[band] = clampBandGain(preset.gainsDb[band])
        }
        this.preset = preset
        recomputeAll()
    }

    private fun recomputeAll() {
        for (band in 0 until BAND_COUNT) recomputeBand(band)
    }

    private fun recomputeBand(band: Int) {
        val designed = BiquadCalculator.design(
            shape = BAND_SHAPES[band],
            frequencyHz = BAND_FREQUENCIES_HZ[band].toDouble(),
            gainDb = gainsDb[band].toDouble(),
            q = BAND_Q[band].toDouble(),
            sampleRateHz = sampleRateHz.toDouble(),
            shelfSlope = SHELF_SLOPE,
        )
        coeffs[band] = designed
        b0[band] = designed.b0
        b1[band] = designed.b1
        b2[band] = designed.b2
        a1[band] = designed.a1
        a2[band] = designed.a2
        state1[band] = 0.0
        state2[band] = 0.0
    }

    private fun findMatchingPreset(): ParametricEqPreset? {
        for (preset in ParametricEqPreset.entries) {
            var matches = true
            for (band in 0 until BAND_COUNT) {
                if (gainsDb[band] != clampBandGain(preset.gainsDb[band])) {
                    matches = false
                    break
                }
            }
            if (matches) return preset
        }
        return null
    }

    private fun applyEq(buffer: FloatArray, offset: Int, length: Int) {
        val end = offset + length
        var processedAnyBand = false
        for (band in 0 until BAND_COUNT) {
            val cb0 = b0[band]
            val cb1 = b1[band]
            val cb2 = b2[band]
            val ca1 = a1[band]
            val ca2 = a2[band]
            // Identity bands carry no state (recomputeBand clears it on every change).
            if (cb0 == 1.0 && cb1 == 0.0 && cb2 == 0.0 && ca1 == 0.0 && ca2 == 0.0) continue
            processedAnyBand = true
            var z1 = state1[band]
            var z2 = state2[band]
            for (i in offset until end) {
                val raw = buffer[i]
                val x = if (raw.isFinite()) raw.toDouble() else 0.0
                // Direct Form II Transposed:
                // y  = b0*x + z1
                // z1 = b1*x - a1*y + z2
                // z2 = b2*x - a2*y
                val y = cb0 * x + z1
                val next1 = cb1 * x - ca1 * y + z2
                val next2 = cb2 * x - ca2 * y
                val out = y.toFloat()
                if (out.isFinite() && next1.isFinite() && next2.isFinite()) {
                    z1 = next1
                    z2 = next2
                    buffer[i] = out
                } else {
                    z1 = 0.0
                    z2 = 0.0
                    buffer[i] = 0f
                }
            }
            state1[band] = z1
            state2[band] = z2
        }
        if (!processedAnyBand) {
            // Flat bypass: finite samples pass through bit-exact, non-finite ones become silence.
            for (i in offset until end) {
                if (!buffer[i].isFinite()) buffer[i] = 0f
            }
        }
    }

    companion object {
        /** Number of fixed bands. */
        const val BAND_COUNT: Int = 10

        const val DEFAULT_SAMPLE_RATE_HZ: Float = 48000f
        const val MIN_SAMPLE_RATE_HZ: Float = 8000f
        const val MAX_SAMPLE_RATE_HZ: Float = 192000f

        /** Manual band gain range in dB (preset curves sit well inside this). */
        const val MIN_GAIN_DB: Float = -12f
        const val MAX_GAIN_DB: Float = 12f

        /** Name reported by [presetName] while custom band gains are active. */
        const val CUSTOM_PRESET_NAME: String = "CUSTOM"

        /** Cookbook shelf slope used by the low-shelf and high-shelf bands. */
        const val SHELF_SLOPE: Double = BiquadCalculator.DEFAULT_SHELF_SLOPE

        /** Band centre / corner frequencies in Hz for bands 0..9. */
        val BAND_FREQUENCIES_HZ: List<Float> =
            listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

        /** Filter shape for bands 0..9: low shelf, eight peaking bands, high shelf. */
        val BAND_SHAPES: List<ParametricEqShape> = listOf(
            ParametricEqShape.LOW_SHELF,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.PEAKING,
            ParametricEqShape.HIGH_SHELF,
        )

        /** Quality factor for bands 0..9 (ignored by the two shelf bands). */
        val BAND_Q: List<Float> = listOf(0.707f, 1.0f, 1.0f, 1.0f, 1.0f, 1.1f, 1.2f, 1.2f, 1.1f, 0.707f)

        private fun sanitizeSampleRate(value: Float): Float =
            if (value.isFinite()) value.coerceIn(MIN_SAMPLE_RATE_HZ, MAX_SAMPLE_RATE_HZ) else DEFAULT_SAMPLE_RATE_HZ

        private fun clampBandGain(gainDb: Float): Float =
            if (gainDb.isFinite()) gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB) else 0f

        private fun checkBand(band: Int) {
            if (band < 0 || band >= BAND_COUNT) {
                throw IllegalArgumentException("Band index $band out of range 0..${BAND_COUNT - 1}")
            }
        }
    }
}

/**
 * Two-stage ITU-R BS.1770-4 K-weighting pre-filter: a +4 dB high shelf followed
 * by a ~38 Hz RLB high-pass, both run in Direct Form II Transposed with
 * [Double] state. Constants are the analytic 48 kHz prototype values from the
 * standard, re-derived for any sample rate as in libebur128 / pyloudnorm.
 */
private class KWeightingFilter(sampleRateHz: Double) {
    private val shelfB0: Double
    private val shelfB1: Double
    private val shelfB2: Double
    private val shelfA1: Double
    private val shelfA2: Double

    private val highPassB0: Double
    private val highPassB1: Double
    private val highPassB2: Double
    private val highPassA1: Double
    private val highPassA2: Double

    private var shelfState1 = 0.0
    private var shelfState2 = 0.0
    private var highPassState1 = 0.0
    private var highPassState2 = 0.0

    init {
        val shelfK = tan(PI * SHELF_FREQUENCY_HZ / sampleRateHz)
        val vh = 10.0.pow(SHELF_GAIN_DB / 20.0)
        val vb = vh.pow(SHELF_EXPONENT)
        val shelfA0 = 1.0 + shelfK / SHELF_Q + shelfK * shelfK
        shelfB0 = (vh + vb * shelfK / SHELF_Q + shelfK * shelfK) / shelfA0
        shelfB1 = 2.0 * (shelfK * shelfK - vh) / shelfA0
        shelfB2 = (vh - vb * shelfK / SHELF_Q + shelfK * shelfK) / shelfA0
        shelfA1 = 2.0 * (shelfK * shelfK - 1.0) / shelfA0
        shelfA2 = (1.0 - shelfK / SHELF_Q + shelfK * shelfK) / shelfA0

        val highPassK = tan(PI * HIGHPASS_FREQUENCY_HZ / sampleRateHz)
        val highPassA0 = 1.0 + highPassK / HIGHPASS_Q + highPassK * highPassK
        highPassB0 = 1.0 / highPassA0
        highPassB1 = -2.0 / highPassA0
        highPassB2 = 1.0 / highPassA0
        highPassA1 = 2.0 * (highPassK * highPassK - 1.0) / highPassA0
        highPassA2 = (1.0 - highPassK / HIGHPASS_Q + highPassK * highPassK) / highPassA0
    }

    fun process(input: Double): Double {
        val shelf = shelfB0 * input + shelfState1
        shelfState1 = shelfB1 * input - shelfA1 * shelf + shelfState2
        shelfState2 = shelfB2 * input - shelfA2 * shelf
        val output = highPassB0 * shelf + highPassState1
        highPassState1 = highPassB1 * shelf - highPassA1 * output + highPassState2
        highPassState2 = highPassB2 * shelf - highPassA2 * output
        return output
    }

    private companion object {
        const val SHELF_FREQUENCY_HZ = 1681.974450955533
        const val SHELF_GAIN_DB = 3.999843853973347
        const val SHELF_Q = 0.7071752369554196
        const val SHELF_EXPONENT = 0.4996667741545416
        const val HIGHPASS_FREQUENCY_HZ = 38.13547087602444
        const val HIGHPASS_Q = 0.5003270373238773
    }
}

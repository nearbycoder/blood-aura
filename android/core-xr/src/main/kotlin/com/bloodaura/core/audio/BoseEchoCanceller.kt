package com.bloodaura.core.audio

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Configuration for [BoseNlmsEchoCanceller].
 *
 * The defaults are tuned for the XREAL Aura Bose open-ear speakers coupled into
 * the 4-mic headset array at 24 kHz. A 128-tap filter spans 5.33 ms, which
 * covers the direct temple-to-mic acoustic path plus the first open-ear
 * spill/reflection arrivals.
 *
 * @property sampleRateHz Processing sample rate in Hz (8 kHz..96 kHz).
 * @property filterLength Number of adaptive FIR taps. Default 128 (~5.3 ms at 24 kHz).
 * @property mu NLMS step size in `0.05..0.8`. Larger is faster but less stable.
 * @property epsilon Regularization added to the reference energy to avoid
 *   dividing by zero on silent reference frames.
 * @property leakage Per-adaptation-sample weight leakage (`0..0.1`) that pulls
 *   weights gently toward zero so numerical error cannot accumulate forever.
 * @property doubleTalkDetectionEnabled Enables the Geigel + normalized
 *   cross-correlation double-talk detector.
 * @property geigelThreshold Geigel threshold: near-end suspected when
 *   `|mic| > geigelThreshold * max|ref|` over the filter window.
 * @property correlationThreshold Normalized cross-correlation between the mic
 *   and the estimated echo below which near-end speech is suspected.
 * @property doubleTalkHoldMs How long adaptation stays frozen after double-talk
 *   detection drops, avoiding edge-of-utterance weight corruption.
 * @property erleSmoothingMs Time constant of the smoothed ERLE meter.
 * @property maxWeightMagnitude Per-tap magnitude guard; exceeding it triggers
 *   an automatic weight reset (divergence guard).
 */
data class EchoCancellerConfig(
    val sampleRateHz: Float = BoseNlmsEchoCanceller.DEFAULT_SAMPLE_RATE_HZ,
    val filterLength: Int = BoseNlmsEchoCanceller.DEFAULT_FILTER_LENGTH,
    val mu: Float = BoseNlmsEchoCanceller.DEFAULT_MU,
    val epsilon: Float = BoseNlmsEchoCanceller.DEFAULT_EPSILON,
    val leakage: Float = BoseNlmsEchoCanceller.DEFAULT_LEAKAGE,
    val doubleTalkDetectionEnabled: Boolean = true,
    val geigelThreshold: Float = BoseNlmsEchoCanceller.DEFAULT_GEIGEL_THRESHOLD,
    val correlationThreshold: Float = BoseNlmsEchoCanceller.DEFAULT_CORRELATION_THRESHOLD,
    val doubleTalkHoldMs: Float = BoseNlmsEchoCanceller.DEFAULT_DOUBLE_TALK_HOLD_MS,
    val erleSmoothingMs: Float = BoseNlmsEchoCanceller.DEFAULT_ERLE_SMOOTHING_MS,
    val maxWeightMagnitude: Float = BoseNlmsEchoCanceller.DEFAULT_MAX_WEIGHT_MAGNITUDE,
) {
    init {
        require(sampleRateHz.isFinite() && sampleRateHz in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
            "sampleRateHz must be finite and in $MIN_SAMPLE_RATE_HZ..$MAX_SAMPLE_RATE_HZ, was $sampleRateHz"
        }
        require(filterLength in MIN_FILTER_LENGTH..MAX_FILTER_LENGTH) {
            "filterLength must be in $MIN_FILTER_LENGTH..$MAX_FILTER_LENGTH, was $filterLength"
        }
        require(mu.isFinite() && mu in BoseNlmsEchoCanceller.MIN_MU..BoseNlmsEchoCanceller.MAX_MU) {
            "mu must be finite and in ${BoseNlmsEchoCanceller.MIN_MU}..${BoseNlmsEchoCanceller.MAX_MU}, was $mu"
        }
        require(epsilon.isFinite() && epsilon > 0f && epsilon <= MAX_EPSILON) {
            "epsilon must be finite and in (0, $MAX_EPSILON], was $epsilon"
        }
        require(leakage.isFinite() && leakage in 0f..MAX_LEAKAGE) {
            "leakage must be finite and in 0..$MAX_LEAKAGE, was $leakage"
        }
        require(geigelThreshold.isFinite() && geigelThreshold in MIN_GEIGEL_THRESHOLD..MAX_GEIGEL_THRESHOLD) {
            "geigelThreshold must be finite and in $MIN_GEIGEL_THRESHOLD..$MAX_GEIGEL_THRESHOLD, was $geigelThreshold"
        }
        require(correlationThreshold.isFinite() && correlationThreshold in 0f..1f) {
            "correlationThreshold must be finite and in 0..1, was $correlationThreshold"
        }
        require(doubleTalkHoldMs.isFinite() && doubleTalkHoldMs in 0f..MAX_DOUBLE_TALK_HOLD_MS) {
            "doubleTalkHoldMs must be finite and in 0..$MAX_DOUBLE_TALK_HOLD_MS, was $doubleTalkHoldMs"
        }
        require(erleSmoothingMs.isFinite() && erleSmoothingMs in MIN_ERLE_SMOOTHING_MS..MAX_ERLE_SMOOTHING_MS) {
            "erleSmoothingMs must be finite and in $MIN_ERLE_SMOOTHING_MS..$MAX_ERLE_SMOOTHING_MS, was $erleSmoothingMs"
        }
        require(maxWeightMagnitude.isFinite() && maxWeightMagnitude in MIN_MAX_WEIGHT_MAGNITUDE..MAX_MAX_WEIGHT_MAGNITUDE) {
            "maxWeightMagnitude must be finite and in $MIN_MAX_WEIGHT_MAGNITUDE..$MAX_MAX_WEIGHT_MAGNITUDE, was $maxWeightMagnitude"
        }
    }

    companion object {
        const val MIN_SAMPLE_RATE_HZ = 8_000f
        const val MAX_SAMPLE_RATE_HZ = 96_000f
        const val MIN_FILTER_LENGTH = 4
        const val MAX_FILTER_LENGTH = 2_048
        const val MAX_EPSILON = 1f
        const val MAX_LEAKAGE = 0.1f
        const val MIN_GEIGEL_THRESHOLD = 0.05f
        const val MAX_GEIGEL_THRESHOLD = 4f
        const val MAX_DOUBLE_TALK_HOLD_MS = 500f
        const val MIN_ERLE_SMOOTHING_MS = 1f
        const val MAX_ERLE_SMOOTHING_MS = 10_000f
        const val MIN_MAX_WEIGHT_MAGNITUDE = 0.01f
        const val MAX_MAX_WEIGHT_MAGNITUDE = 1_000f
    }
}

/**
 * Fully in-place NLMS adaptive echo canceller for the Bose open-ear speaker to
 * 4-mic array acoustic coupling path.
 *
 * Signal model per sample:
 *
 * ```
 * y[n] = sum_{k=0}^{L-1} w[k] * x[n-k]      // estimated speaker echo at mic
 * e[n] = d[n] - y[n]                        // residual / clean mic output
 * w[k] += mu * e[n] * x[n-k] / (sum x^2 + epsilon)   // NLMS update
 * ```
 *
 * where `d[n]` is the microphone input and `x[n]` is the speaker reference
 * (the audio currently feeding the Bose drivers). The update also applies
 * leakage (`w *= 1 - leakage`) for numerical stability.
 *
 * **Double-talk protection**: a Geigel amplitude test and a normalized
 * cross-correlation energy ratio between the microphone and the estimated echo
 * run every sample. When the wearer talks over playback the filter adaptation
 * is frozen (and held briefly after speech ends) so the user's voice never
 * corrupts the learned acoustic echo path. The property [nearEndSpeechActive]
 * reports this state and can also be driven manually from an external VAD.
 *
 * **Divergence guard**: non-finite samples are sanitized to zero. If the
 * residual, filter output, reference energy or any adapted weight becomes
 * non-finite, or a weight exceeds [EchoCancellerConfig.maxWeightMagnitude], all
 * filter state and meters are reset safely and the call returns `0f` instead of
 * propagating a NaN/Inf.
 *
 * **Real-time metering**: [erleDb] is the smoothed Echo Return Loss Enhancement
 * `10 * log10(micPower / residualPower)`, [cumulativeErleDb] is the ratio over
 * all samples since the last reset, and [erleLinear] exposes the linear ratio.
 *
 * All processing methods ([processSample], [processBlock]) are allocation-free
 * on the hot path and safe to call from the low-latency audio thread. The class
 * is not thread-safe; callers should confine it to one audio thread.
 *
 * @param config Filter and detector tuning; see [EchoCancellerConfig].
 */
class BoseNlmsEchoCanceller(
    val config: EchoCancellerConfig = EchoCancellerConfig(),
) {
    /** Sample rate in Hz. */
    val sampleRateHz: Float = config.sampleRateHz

    /** Number of adaptive filter taps. */
    val filterLength: Int = config.filterLength

    /** NLMS step size. Valid range `0.05..0.8`. */
    var mu: Float = config.mu
        set(value) {
            require(value.isFinite() && value in MIN_MU..MAX_MU) {
                "mu must be finite and in $MIN_MU..$MAX_MU, was $value"
            }
            field = value
        }

    /** Regularization epsilon added to the reference window energy. */
    var epsilon: Float = config.epsilon
        set(value) {
            require(value.isFinite() && value > 0f && value <= EchoCancellerConfig.MAX_EPSILON) {
                "epsilon must be finite and in (0, ${EchoCancellerConfig.MAX_EPSILON}], was $value"
            }
            field = value
        }

    /** Per-update weight leakage factor. Valid range `0..0.1`. */
    var leakage: Float = config.leakage
        set(value) {
            require(value.isFinite() && value in 0f..EchoCancellerConfig.MAX_LEAKAGE) {
                "leakage must be finite and in 0..${EchoCancellerConfig.MAX_LEAKAGE}, was $value"
            }
            field = value
        }

    /**
     * Master adaptation switch. When false, echo estimation still runs and the
     * residual is still computed, but weights stay bit-for-bit frozen.
     */
    var adaptationEnabled: Boolean = true

    // ── Adaptive filter state ────────────────────────────────────────────────

    private val weights = FloatArray(filterLength)
    private val ringSize: Int
    private val ringMask: Int
    private val refRing: FloatArray
    private var writeIndex: Int = 0
    private var weightEnergyValue: Float = 0f
    private var adaptationActiveValue: Boolean = false

    // ── Double-talk detector state ───────────────────────────────────────────

    private val dtdAlpha: Float = 1f / max(MIN_DTD_WINDOW_SAMPLES, filterLength / 4).toFloat()
    private val holdSamples: Int =
        (config.doubleTalkHoldMs * sampleRateHz / 1_000f).roundToInt().coerceAtLeast(0)
    private val doubleTalkDetectionEnabled: Boolean = config.doubleTalkDetectionEnabled
    private val geigelThreshold: Float = config.geigelThreshold
    private val correlationThreshold: Float = config.correlationThreshold

    private var micEnergyEma: Float = 0f
    private var echoEnergyEma: Float = 0f
    private var crossEnergyEma: Float = 0f
    private var holdRemaining: Int = 0
    private var doubleTalkDetectedValue: Boolean = false
    private var autoNearEndSpeech: Boolean = false
    private var manualNearEndSpeech: Boolean = false
    private var correlationValue: Float = 0f
    private var geigelValue: Float = 0f

    // ── ERLE metering state ──────────────────────────────────────────────────

    private val erleAlpha: Double =
        1.0 - exp(-1.0 / (config.erleSmoothingMs.toDouble() * sampleRateHz / 1_000.0))
    private var micPowerSmooth: Double = 0.0
    private var residualPowerSmooth: Double = 0.0
    private var totalMicPower: Double = 0.0
    private var totalResidualPower: Double = 0.0

    // ── Diagnostics / counters ───────────────────────────────────────────────

    private var processedSamplesValue: Long = 0L
    private var divergenceResetCountValue: Int = 0
    private var nonFiniteInputSamplesValue: Int = 0
    private var lastDivergenceSampleIndexValue: Long = -1L

    init {
        var size = 1
        while (size < filterLength) size = size shl 1
        ringSize = size
        ringMask = size - 1
        refRing = FloatArray(ringSize)
    }

    /**
     * Convenience constructor for tuning the common NLMS parameters without
     * building an [EchoCancellerConfig] explicitly.
     */
    constructor(
        filterLength: Int,
        mu: Float = DEFAULT_MU,
        epsilon: Float = DEFAULT_EPSILON,
        leakage: Float = DEFAULT_LEAKAGE,
        sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    ) : this(
        EchoCancellerConfig(
            sampleRateHz = sampleRateHz,
            filterLength = filterLength,
            mu = mu,
            epsilon = epsilon,
            leakage = leakage,
        ),
    )

    // ── Public observability ─────────────────────────────────────────────────

    /** Defensive copy of the current adaptive filter weights (taps `0..L-1`). */
    val filterWeights: FloatArray
        get() = weights.copyOf()

    /** Returns a defensive copy of the current adaptive filter weights. */
    fun copyFilterWeights(): FloatArray = weights.copyOf()

    /** Sum of squared adaptive weights; zero after reset. */
    val weightEnergy: Float
        get() = weightEnergyValue

    /** True if filter weights were adapted on the most recently processed sample. */
    val adaptationActive: Boolean
        get() = adaptationActiveValue

    /**
     * True while the double-talk detector (or an external hint) indicates the
     * wearer is speaking over playback; adaptation is frozen while true.
     */
    var nearEndSpeechActive: Boolean
        get() = manualNearEndSpeech || autoNearEndSpeech
        set(value) {
            manualNearEndSpeech = value
        }

    /** Raw (non-latched) double-talk decision from the most recent sample. */
    val doubleTalkDetected: Boolean
        get() = doubleTalkDetectedValue

    /** Signed normalized correlation between microphone and estimated echo, -1..1. */
    val correlationCoefficient: Float
        get() = correlationValue

    /** Instantaneous Geigel statistic `|mic| / max|ref|` over the filter window. */
    val geigelStatistic: Float
        get() = geigelValue

    /** Smoothed microphone power (mean-square) used by the ERLE meter. */
    val micPower: Float
        get() = micPowerSmooth.toFloat()

    /** Smoothed residual power (mean-square) used by the ERLE meter. */
    val residualPower: Float
        get() = residualPowerSmooth.toFloat()

    /**
     * Smoothed Echo Return Loss Enhancement in dB:
     * `10 * log10(micPower / residualPower)`. Returns `0f` when the microphone
     * has been silent, and saturates at +/- [MAX_ERLE_DB].
     */
    val erleDb: Float
        get() = computeErleDb(micPowerSmooth, residualPowerSmooth)

    /**
     * Cumulative ERLE over every sample since the last reset (or divergence
     * reset). Useful for steady-state convergence checks.
     */
    val cumulativeErleDb: Float
        get() = computeErleDb(totalMicPower, totalResidualPower)

    /** Linear ERLE ratio (`micPower / residualPower`) from the smoothed meter. */
    val erleLinear: Float
        get() {
            if (micPowerSmooth <= POWER_FLOOR) return 1f
            if (residualPowerSmooth <= POWER_FLOOR) return MAX_ERLE_LINEAR
            return (micPowerSmooth / residualPowerSmooth).toFloat().coerceAtMost(MAX_ERLE_LINEAR)
        }

    /** Total number of samples passed through [processSample] / [processBlock]. */
    val processedSamples: Long
        get() = processedSamplesValue

    /** Number of automatic divergence resets since construction or [reset]. */
    val divergenceResetCount: Int
        get() = divergenceResetCountValue

    /** Number of non-finite input values sanitized to zero since the last reset. */
    val nonFiniteInputSamples: Int
        get() = nonFiniteInputSamplesValue

    /** Sample index of the most recent divergence reset, or -1 if none. */
    val lastDivergenceSampleIndex: Long
        get() = lastDivergenceSampleIndexValue

    // ── Processing API ───────────────────────────────────────────────────────

    /**
     * Processes one microphone/reference sample pair and returns the cleaned
     * residual `e[n] = micSample - estimatedEcho`.
     *
     * Allocation-free. Non-finite inputs are sanitized to zero and any unstable
     * filter state triggers a safe automatic reset returning `0f`.
     */
    fun processSample(micSample: Float, refSample: Float): Float {
        processedSamplesValue++

        var mic = micSample
        var ref = refSample
        if (!mic.isFinite()) {
            mic = 0f
            nonFiniteInputSamplesValue++
        }
        if (!ref.isFinite()) {
            ref = 0f
            nonFiniteInputSamplesValue++
        }

        // Store the newest reference sample in the circular history.
        refRing[writeIndex] = ref

        // FIR echo estimate + reference window energy/max in one pass.
        var estimatedEcho = 0f
        var refNorm = 0f
        var maxRefAbs = 0f
        var k = 0
        while (k < filterLength) {
            val xk = refRing[(writeIndex - k) and ringMask]
            val ax = abs(xk)
            if (ax > maxRefAbs) maxRefAbs = ax
            refNorm += xk * xk
            estimatedEcho += weights[k] * xk
            k++
        }

        val residual = mic - estimatedEcho
        if (!residual.isFinite() || !estimatedEcho.isFinite() || !refNorm.isFinite()) {
            return handleDivergence()
        }

        // Double-talk detection uses the current echo estimate and mic sample.
        updateDoubleTalkDetector(mic, estimatedEcho, maxRefAbs)

        var adapted = false
        if (adaptationEnabled && !nearEndSpeechActive && refNorm > MIN_REF_ENERGY) {
            val step = mu * residual / (refNorm + epsilon)
            if (!step.isFinite()) {
                return handleDivergence()
            }
            val keep = 1f - leakage
            var newEnergy = 0f
            var unstable = false
            var i = 0
            while (i < filterLength) {
                val xi = refRing[(writeIndex - i) and ringMask]
                val updated = weights[i] * keep + step * xi
                if (!updated.isFinite() || abs(updated) > config.maxWeightMagnitude) {
                    unstable = true
                    break
                }
                weights[i] = updated
                newEnergy += updated * updated
                i++
            }
            if (unstable || !newEnergy.isFinite()) {
                return handleDivergence()
            }
            weightEnergyValue = newEnergy
            adapted = true
        }
        adaptationActiveValue = adapted

        // Update ERLE meter with the raw mic power and post-AEC residual power.
        val micSq = mic.toDouble() * mic.toDouble()
        val residualSq = residual.toDouble() * residual.toDouble()
        totalMicPower += micSq
        totalResidualPower += residualSq
        micPowerSmooth += erleAlpha * (micSq - micPowerSmooth)
        residualPowerSmooth += erleAlpha * (residualSq - residualPowerSmooth)

        writeIndex = (writeIndex + 1) and ringMask
        return residual
    }

    /**
     * Processes [count] samples from [micIn] and [speakerRef] into [cleanOut].
     *
     * `cleanOut` may be the same array as `micIn` (in-place processing), but
     * must not alias [speakerRef] because the reference history would be
     * overwritten mid-block. Allocation-free on the hot path.
     *
     * @throws IllegalArgumentException if [count] is outside the bounds of any
     *   array or if `speakerRef === cleanOut`.
     */
    fun processBlock(
        micIn: FloatArray,
        speakerRef: FloatArray,
        cleanOut: FloatArray,
        count: Int = micIn.size,
    ) {
        require(count >= 0 && count <= micIn.size && count <= speakerRef.size && count <= cleanOut.size) {
            "count must be in 0..min(micIn.size, speakerRef.size, cleanOut.size), was $count"
        }
        if (count == 0) return
        require(speakerRef !== cleanOut) {
            "speakerRef and cleanOut must not alias the same array"
        }
        var i = 0
        while (i < count) {
            cleanOut[i] = processSample(micIn[i], speakerRef[i])
            i++
        }
    }

    // ── Control API ──────────────────────────────────────────────────────────

    /**
     * Full reset: clears adaptive weights, reference history, double-talk
     * detector, ERLE meters, counters and manual overrides. Sample rate,
     * filter length and tuning parameters are preserved.
     */
    fun reset() {
        clearFilterAndDetector()
        resetErle()
        processedSamplesValue = 0L
        divergenceResetCountValue = 0
        nonFiniteInputSamplesValue = 0
        lastDivergenceSampleIndexValue = -1L
        manualNearEndSpeech = false
    }

    /**
     * Clears the adaptive filter weights, reference history and double-talk
     * detector state while preserving ERLE history and diagnostic counters.
     */
    fun resetFilter() {
        clearFilterAndDetector()
        manualNearEndSpeech = false
    }

    /** Clears the ERLE smoothing integrators and cumulative energy totals. */
    fun resetErle() {
        micPowerSmooth = 0.0
        residualPowerSmooth = 0.0
        totalMicPower = 0.0
        totalResidualPower = 0.0
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    private fun clearFilterAndDetector() {
        weights.fill(0f)
        refRing.fill(0f)
        writeIndex = 0
        weightEnergyValue = 0f
        adaptationActiveValue = false
        micEnergyEma = 0f
        echoEnergyEma = 0f
        crossEnergyEma = 0f
        holdRemaining = 0
        doubleTalkDetectedValue = false
        autoNearEndSpeech = false
        correlationValue = 0f
        geigelValue = 0f
    }

    /**
     * Auto-resets filter state after non-finite or out-of-range values were
     * detected. Never throws and always returns a finite `0f`.
     */
    private fun handleDivergence(): Float {
        divergenceResetCountValue++
        lastDivergenceSampleIndexValue = processedSamplesValue - 1L
        clearFilterAndDetector()
        resetErle()
        return 0f
    }

    private fun updateDoubleTalkDetector(mic: Float, estimatedEcho: Float, maxRefAbs: Float) {
        if (!doubleTalkDetectionEnabled) {
            doubleTalkDetectedValue = false
            autoNearEndSpeech = false
            holdRemaining = 0
            correlationValue = 0f
            geigelValue = 0f
            return
        }

        val micSq = mic * mic
        val echoSq = estimatedEcho * estimatedEcho
        micEnergyEma += dtdAlpha * (micSq - micEnergyEma)
        echoEnergyEma += dtdAlpha * (echoSq - echoEnergyEma)
        crossEnergyEma += dtdAlpha * (mic * estimatedEcho - crossEnergyEma)

        val denom = sqrt(max(micEnergyEma, 0f) * max(echoEnergyEma, 0f))
        correlationValue = if (denom > CORRELATION_FLOOR) {
            (crossEnergyEma / denom).coerceIn(-1f, 1f)
        } else {
            0f
        }

        geigelValue = if (maxRefAbs > AMPLITUDE_FLOOR) {
            abs(mic) / maxRefAbs
        } else {
            0f
        }

        // After ~2 filter lengths of warm-up the filter has had enough samples
        // to learn the echo path; from then on the Geigel + correlation pair
        // is reliable even when the echo path is weak or absent.
        val armed = processedSamplesValue > 2L * filterLength &&
            weightEnergyValue > MIN_WEIGHT_ENERGY_FOR_DTD

        val rawDoubleTalk = armed &&
            geigelValue > geigelThreshold &&
            abs(correlationValue) < correlationThreshold

        doubleTalkDetectedValue = rawDoubleTalk
        if (rawDoubleTalk) {
            holdRemaining = holdSamples
        } else if (holdRemaining > 0) {
            holdRemaining--
        }
        autoNearEndSpeech = rawDoubleTalk || holdRemaining > 0
    }

    private fun computeErleDb(micPower: Double, residualPower: Double): Float {
        if (micPower <= POWER_FLOOR) return 0f
        if (residualPower <= POWER_FLOOR) return MAX_ERLE_DB
        val ratio = micPower / residualPower
        val db = 10.0 * log10(ratio)
        return db.coerceIn(-MAX_ERLE_DB.toDouble(), MAX_ERLE_DB.toDouble()).toFloat()
    }

    companion object {
        /** Default Aura audio processing rate in Hz. */
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000f

        /** Default NLMS filter length: 128 taps = 5.33 ms at 24 kHz. */
        const val DEFAULT_FILTER_LENGTH = 128

        /** Default normalized step size. */
        const val DEFAULT_MU = 0.5f

        /** Default NLMS regularization term. */
        const val DEFAULT_EPSILON = 1e-6f

        /** Default per-adaptation weight leakage. */
        const val DEFAULT_LEAKAGE = 1e-6f

        /** Default Geigel near-end threshold. */
        const val DEFAULT_GEIGEL_THRESHOLD = 0.5f

        /** Default normalized correlation threshold for near-end suspicion. */
        const val DEFAULT_CORRELATION_THRESHOLD = 0.85f

        /** Default post-detection freeze hold in milliseconds. */
        const val DEFAULT_DOUBLE_TALK_HOLD_MS = 10f

        /** Default ERLE meter smoothing time constant in milliseconds. */
        const val DEFAULT_ERLE_SMOOTHING_MS = 150f

        /** Default per-tap divergence clamp. */
        const val DEFAULT_MAX_WEIGHT_MAGNITUDE = 16f

        /** Minimum allowed NLMS step size. */
        const val MIN_MU = 0.05f

        /** Maximum allowed NLMS step size. */
        const val MAX_MU = 0.8f

        /** ERLE saturation value in dB. */
        const val MAX_ERLE_DB = 120f

        /** Minimum allowed reference energy before NLMS updates are attempted. */
        const val MIN_REF_ENERGY = 1e-10f

        private const val POWER_FLOOR = 1e-12
        private const val MAX_ERLE_LINEAR = 1e6f
        private const val CORRELATION_FLOOR = 1e-12f
        private const val AMPLITUDE_FLOOR = 1e-9f
        private const val MIN_WEIGHT_ENERGY_FOR_DTD = 1e-4f
        private const val MIN_DTD_WINDOW_SAMPLES = 16
    }
}

/**
 * Configuration for [BargeInDetector].
 *
 * @property sampleRateHz Processing rate in Hz (8 kHz..96 kHz).
 * @property residualThresholdDb Post-AEC residual frame level (dBFS) treated as
 *   speech. Default -42 dBFS.
 * @property minSpeechMs Minimum consecutive above-threshold speech required
 *   before firing a trigger. Default 80 ms.
 * @property frameMs Analysis frame length in milliseconds. Default 10 ms.
 * @property releaseMs Time the residual must stay below [releaseThresholdDb]
 *   before the detector re-arms for another trigger. Default 120 ms.
 * @property releaseThresholdDb Release hysteresis level; defaults to 6 dB below
 *   [residualThresholdDb].
 */
data class BargeInConfig(
    val sampleRateHz: Float = BargeInDetector.DEFAULT_SAMPLE_RATE_HZ,
    val residualThresholdDb: Float = BargeInDetector.DEFAULT_RESIDUAL_THRESHOLD_DB,
    val minSpeechMs: Float = BargeInDetector.DEFAULT_MIN_SPEECH_MS,
    val frameMs: Float = BargeInDetector.DEFAULT_FRAME_MS,
    val releaseMs: Float = BargeInDetector.DEFAULT_RELEASE_MS,
    val releaseThresholdDb: Float = residualThresholdDb - BargeInDetector.DEFAULT_RELEASE_HYSTERESIS_DB,
) {
    init {
        require(sampleRateHz.isFinite() && sampleRateHz in BargeInDetector.MIN_SAMPLE_RATE_HZ..BargeInDetector.MAX_SAMPLE_RATE_HZ) {
            "sampleRateHz must be finite and in ${BargeInDetector.MIN_SAMPLE_RATE_HZ}..${BargeInDetector.MAX_SAMPLE_RATE_HZ}, was $sampleRateHz"
        }
        require(residualThresholdDb.isFinite() && residualThresholdDb in -120f..0f) {
            "residualThresholdDb must be finite and in -120..0, was $residualThresholdDb"
        }
        require(minSpeechMs.isFinite() && minSpeechMs in 1f..5_000f) {
            "minSpeechMs must be finite and in 1..5000, was $minSpeechMs"
        }
        require(frameMs.isFinite() && frameMs in 1f..100f) {
            "frameMs must be finite and in 1..100, was $frameMs"
        }
        require(releaseMs.isFinite() && releaseMs in 0f..5_000f) {
            "releaseMs must be finite and in 0..5000, was $releaseMs"
        }
        require(releaseThresholdDb.isFinite() && releaseThresholdDb < residualThresholdDb && releaseThresholdDb >= -140f) {
            "releaseThresholdDb must be finite, >= -140, and below residualThresholdDb, was $releaseThresholdDb"
        }
    }
}

/**
 * Immutable snapshot describing one detected barge-in event.
 *
 * @property sampleIndex Total residual samples processed when the trigger fired.
 * @property residualDb Residual frame level in dBFS that crossed the threshold.
 * @property sustainedMs How long above-threshold speech had been sustained.
 * @property frameCount Number of consecutive speech frames accumulated.
 * @property playbackElapsedMs How long NeuTTS playback had been active when the
 *   trigger fired.
 */
data class BargeInTrigger(
    val sampleIndex: Long,
    val residualDb: Float,
    val sustainedMs: Float,
    val frameCount: Int,
    val playbackElapsedMs: Float,
)

/**
 * Full-duplex barge-in detector for NeuTTS playback.
 *
 * Feed it the post-AEC residual from [BoseNlmsEchoCanceller.processSample] or
 * [BoseNlmsEchoCanceller.processBlock] while NeuTTS is speaking
 * ([playbackActive] = true). It accumulates residual energy in short frames
 * (10 ms default) and emits a [BargeInTrigger] as soon as residual frames stay
 * above [BargeInConfig.residualThresholdDb] for at least
 * [BargeInConfig.minSpeechMs] (80 ms default) of consecutive speech. The trigger
 * is delivered synchronously from [processSample] within the frame that
 * completes the requirement, so a listener can stop NeuTTS in well under 10 ms
 * of that frame boundary.
 *
 * While playback is inactive, or the residual is below threshold, no trigger
 * can fire. After firing, the detector latches until the residual stays below
 * the release threshold for [BargeInConfig.releaseMs] or playback stops, so
 * one utterance produces exactly one trigger.
 *
 * Processing is allocation-free on the non-trigger path; a single immutable
 * [BargeInTrigger] snapshot is allocated only when a trigger actually fires.
 * The class is not thread-safe.
 */
class BargeInDetector(
    val config: BargeInConfig = BargeInConfig(),
    playbackActive: Boolean = false,
) {
    /** Sample rate in Hz. */
    val sampleRateHz: Float = config.sampleRateHz

    /** Actual frame length in samples (rounded from [BargeInConfig.frameMs]). */
    val frameSamples: Int =
        max(1, (config.frameMs * sampleRateHz / 1_000f).roundToInt())

    /** Actual frame duration in milliseconds after rounding to integer samples. */
    val frameDurationMs: Float = frameSamples * 1_000f / sampleRateHz

    /** Number of consecutive speech frames required to trigger. */
    val requiredSpeechFrames: Int =
        max(1, ceil(config.minSpeechMs / frameDurationMs).toInt())

    /** Number of consecutive below-release frames required to re-arm. */
    val releaseFrames: Int =
        if (config.releaseMs <= 0f) 1
        else max(1, ceil(config.releaseMs / frameDurationMs).toInt())

    /** Whether NeuTTS playback is currently active. */
    var playbackActive: Boolean = playbackActive
        set(value) {
            if (field == value) return
            field = value
            clearFrameAccumulator()
            consecutiveSpeechFramesValue = 0
            belowReleaseFrames = 0
            latched = false
            if (value) {
                playbackSamples = 0L
            }
        }

    private val speechThresholdLinear: Float = 10f.pow(config.residualThresholdDb / 10f)
    private val releaseThresholdLinear: Float = 10f.pow(config.releaseThresholdDb / 10f)

    private var frameSampleCount: Int = 0
    private var frameEnergySum: Double = 0.0
    private var consecutiveSpeechFramesValue: Int = 0
    private var belowReleaseFrames: Int = 0
    private var latched: Boolean = false
    private var playbackSamples: Long = 0L
    private var samplesProcessedValue: Long = 0L
    private var triggerCountValue: Int = 0
    private var lastFrameResidualDbValue: Float = MIN_FRAME_DB
    private var nonFiniteInputSamplesValue: Int = 0

    /** Callback invoked synchronously on the audio thread when a barge-in fires. */
    var onBargeIn: ((BargeInTrigger) -> Unit)? = null

    /** Most recent trigger snapshot, or null if none has fired since [reset]. */
    var lastTrigger: BargeInTrigger? = null
        private set

    /** Number of triggers fired since the last [reset]. */
    val triggerCount: Int
        get() = triggerCountValue

    /** True after a trigger fired until the detector re-arms. */
    val isLatched: Boolean
        get() = latched

    /** Alias for [isLatched]: true while a detected barge-in is active. */
    val isBargeInActive: Boolean
        get() = latched

    /** Consecutive above-threshold speech frames accumulated so far. */
    val consecutiveSpeechFrames: Int
        get() = consecutiveSpeechFramesValue

    /** Sustained speech duration accumulated so far in milliseconds. */
    val sustainedSpeechMs: Float
        get() = consecutiveSpeechFramesValue * frameDurationMs

    /** Residual level of the most recently completed frame in dBFS. */
    val lastFrameResidualDb: Float
        get() = lastFrameResidualDbValue

    /** Total processed residual samples. */
    val processedSamples: Long
        get() = samplesProcessedValue

    /** Elapsed playback time in milliseconds for the current playback session. */
    val playbackElapsedMs: Float
        get() = playbackSamples * 1_000f / sampleRateHz

    /** Number of non-finite residual samples sanitized to zero. */
    val nonFiniteInputSamples: Int
        get() = nonFiniteInputSamplesValue

    /**
     * Processes one post-AEC residual sample. Returns true if this sample
     * completed a frame that fired a barge-in trigger.
     */
    fun processSample(residualSample: Float): Boolean {
        samplesProcessedValue++

        var sample = residualSample
        if (!sample.isFinite()) {
            sample = 0f
            nonFiniteInputSamplesValue++
        }

        if (!playbackActive) {
            clearFrameAccumulator()
            consecutiveSpeechFramesValue = 0
            belowReleaseFrames = 0
            latched = false
            return false
        }

        playbackSamples++
        frameEnergySum += sample.toDouble() * sample.toDouble()
        frameSampleCount++
        if (frameSampleCount < frameSamples) return false

        val power = (frameEnergySum / frameSamples.toDouble()).toFloat()
        frameSampleCount = 0
        frameEnergySum = 0.0
        lastFrameResidualDbValue = if (power > POWER_EPSILON) {
            (10.0 * log10(power.toDouble())).toFloat().coerceAtLeast(MIN_FRAME_DB)
        } else {
            MIN_FRAME_DB
        }

        var fired = false
        if (!latched) {
            if (power >= speechThresholdLinear) {
                consecutiveSpeechFramesValue++
                if (consecutiveSpeechFramesValue >= requiredSpeechFrames) {
                    latched = true
                    belowReleaseFrames = 0
                    triggerCountValue++
                    val trigger = BargeInTrigger(
                        sampleIndex = samplesProcessedValue,
                        residualDb = lastFrameResidualDbValue,
                        sustainedMs = consecutiveSpeechFramesValue * frameDurationMs,
                        frameCount = consecutiveSpeechFramesValue,
                        playbackElapsedMs = playbackSamples * 1_000f / sampleRateHz,
                    )
                    lastTrigger = trigger
                    onBargeIn?.invoke(trigger)
                    fired = true
                }
            } else {
                consecutiveSpeechFramesValue = 0
            }
        } else {
            consecutiveSpeechFramesValue = 0
            if (power < releaseThresholdLinear) {
                belowReleaseFrames++
                if (belowReleaseFrames >= releaseFrames) {
                    latched = false
                    belowReleaseFrames = 0
                }
            } else {
                belowReleaseFrames = 0
            }
        }
        return fired
    }

    /**
     * Convenience wrapper around [processSample] that returns the newly fired
     * [BargeInTrigger] on the exact sample it fires, or null otherwise.
     */
    fun processSampleTrigger(residualSample: Float): BargeInTrigger? {
        val previousCount = triggerCountValue
        processSample(residualSample)
        return if (triggerCountValue != previousCount) lastTrigger else null
    }

    /**
     * Processes [count] residual samples and returns how many trigger events
     * fired (normally 0 or 1).
     */
    fun processBlock(residual: FloatArray, count: Int = residual.size): Int {
        require(count >= 0 && count <= residual.size) {
            "count must be in 0..residual.size, was $count"
        }
        var triggers = 0
        var i = 0
        while (i < count) {
            if (processSample(residual[i])) triggers++
            i++
        }
        return triggers
    }

    /** Full reset: clears detection state, playback flag, counters and callback trigger history. */
    fun reset() {
        playbackActive = false
        clearFrameAccumulator()
        consecutiveSpeechFramesValue = 0
        belowReleaseFrames = 0
        latched = false
        playbackSamples = 0L
        samplesProcessedValue = 0L
        triggerCountValue = 0
        lastFrameResidualDbValue = MIN_FRAME_DB
        nonFiniteInputSamplesValue = 0
        lastTrigger = null
    }

    /**
     * Clears detection state (latch, counters, partial frame) but preserves
     * [playbackActive], trigger count and [lastTrigger]. Useful after a barge-in
     * handler has stopped playback and the detector is being re-used.
     */
    fun resetDetection() {
        clearFrameAccumulator()
        consecutiveSpeechFramesValue = 0
        belowReleaseFrames = 0
        latched = false
    }

    private fun clearFrameAccumulator() {
        frameSampleCount = 0
        frameEnergySum = 0.0
    }

    companion object {
        /** Default Aura audio processing rate in Hz. */
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000f

        /** Default post-AEC residual threshold in dBFS. */
        const val DEFAULT_RESIDUAL_THRESHOLD_DB = -42f

        /** Default sustained-speech requirement in milliseconds. */
        const val DEFAULT_MIN_SPEECH_MS = 80f

        /** Default analysis frame length in milliseconds. */
        const val DEFAULT_FRAME_MS = 10f

        /** Default release time in milliseconds before re-arming. */
        const val DEFAULT_RELEASE_MS = 120f

        /** Default release hysteresis below the speech threshold in dB. */
        const val DEFAULT_RELEASE_HYSTERESIS_DB = 6f

        const val MIN_SAMPLE_RATE_HZ = 8_000f
        const val MAX_SAMPLE_RATE_HZ = 96_000f

        private const val POWER_EPSILON = 1e-12f
        private const val MIN_FRAME_DB = -120f
    }
}

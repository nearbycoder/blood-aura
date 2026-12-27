package com.bloodaura.core.audio

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Position of a single microphone capsule on the XREAL Aura headset, in a
 * head-local right-handed coordinate system:
 * `+x` = wearer's right, `+y` = up, `+z` = straight ahead.
 */
data class MicCoordinate(
    val xMeters: Float,
    val yMeters: Float,
    val zMeters: Float,
)

/** State of the adaptive voice gate envelope. */
enum class VoiceGateState {
    /** Gate fully closed: silence is passed to the noise gate output. */
    CLOSED,

    /** Speech was detected and the gate is ramping open (attack). */
    ATTACK,

    /** Gate fully open, transmitting voice. */
    OPEN,

    /** Signal dropped below the close threshold; hold timer keeps the gate open. */
    HOLD,

    /** Hold expired; the gate is fading toward silence. */
    RELEASE,
}

/** Voice-chat transmit policy for the headset microphone. */
enum class MicTransmitMode {
    /** Open microphone with the adaptive noise gate and VAD active. */
    OPEN_MIC_GATED,

    /** Transmit only while the PTT button is held, plus a short release tail. */
    PUSH_TO_TALK,

    /** Transmit (gated) while live; holding the button mutes with a de-click ramp. */
    PUSH_TO_MUTE,

    /** Hardware kill switch: output is silenced with a 5 ms de-click ramp. */
    HARDWARE_MUTED,
}

/**
 * Snapshot of the microphone chain's real-time metering values.
 *
 * @property inputRmsDb RMS of the raw input block (before HPF/gate/limiter), in dBFS.
 * @property outputRmsDb RMS of the processed output block, in dBFS.
 * @property noiseFloorDb Current adaptive ambient noise-floor estimate, in dBFS.
 * @property gateGainLinear Effective gain applied to the latest sample (0..1).
 * @property gateState Current state of the noise-gate envelope.
 * @property speakingActive True when the chain is actively transmitting voice.
 */
data class MicMeterSnapshot(
    val inputRmsDb: Float,
    val outputRmsDb: Float,
    val noiseFloorDb: Float,
    val gateGainLinear: Float,
    val gateState: VoiceGateState,
    val speakingActive: Boolean,
)

/**
 * Four-microphone delay-and-sum beamformer tuned for the Aura temple/bridge
 * microphone array.
 *
 * Each microphone channel is pushed through a fractional-delay line (4-tap
 * cubic Lagrange interpolation) and summed with configurable steering weights.
 * When steered toward the wearer's mouth the signals from all four capsules
 * add coherently, while off-axis fan / keyboard / room sources are attenuated
 * by their arrival-time mismatch across the array.
 *
 * Steering can be driven geometrically with [steerToward] (azimuth/elevation in
 * degrees, with 0/0 straight ahead and the mouth at roughly 0 / -25 degrees) or
 * explicitly with [setDelaysSamples] / [setSteeringWeights].
 *
 * The class is not thread-safe. All processing methods are allocation-free so
 * they can run on the low-latency audio thread.
 */
class QuadMicBeamformer(
    sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    maxDelaySamples: Int = computeDefaultMaxDelaySamples(sampleRateHz),
    azimuthDegrees: Float = DEFAULT_MOUTH_AZIMUTH_DEGREES,
    elevationDegrees: Float = DEFAULT_MOUTH_ELEVATION_DEGREES,
    steeringWeights: FloatArray? = null,
) {
    /** Sample rate in Hz. */
    val sampleRateHz: Float

    /** Maximum relative delay that can be configured per microphone, in samples. */
    val maxDelaySamples: Int

    /** Current steering azimuth in degrees. */
    var azimuthDegrees: Float = 0f
        private set

    /** Current steering elevation in degrees. */
    var elevationDegrees: Float = 0f
        private set

    private val micX = FloatArray(MIC_COUNT)
    private val micY = FloatArray(MIC_COUNT)
    private val micZ = FloatArray(MIC_COUNT)
    private val channelWeights = FloatArray(MIC_COUNT)
    private val delaySamples = FloatArray(MIC_COUNT)
    private val delayInt = IntArray(MIC_COUNT)

    /**
     * Four cubic-Lagrange interpolation taps per microphone, laid out as
     * `[h(-1), h(0), h(1), h(2)]` for each channel.
     */
    private val delayTaps = FloatArray(MIC_COUNT * 4)

    private val ringSize: Int
    private val ringMask: Int
    private val ringBuffers: FloatArray
    private var writeIndex: Int = 0

    init {
        if (!sampleRateHz.isFinite() || sampleRateHz < MIN_SAMPLE_RATE_HZ || sampleRateHz > MAX_SAMPLE_RATE_HZ) {
            throw IllegalArgumentException(
                "sampleRateHz must be finite and in $MIN_SAMPLE_RATE_HZ..$MAX_SAMPLE_RATE_HZ, was $sampleRateHz",
            )
        }
        if (maxDelaySamples < MIN_DELAY_SAMPLES || maxDelaySamples > MAX_DELAY_SAMPLES) {
            throw IllegalArgumentException(
                "maxDelaySamples must be in $MIN_DELAY_SAMPLES..$MAX_DELAY_SAMPLES, was $maxDelaySamples",
            )
        }
        this.sampleRateHz = sampleRateHz
        this.maxDelaySamples = maxDelaySamples

        for (i in 0 until MIC_COUNT) {
            val position = DEFAULT_MIC_POSITIONS[i]
            micX[i] = position.xMeters
            micY[i] = position.yMeters
            micZ[i] = position.zMeters
        }

        if (steeringWeights == null) {
            val equal = 1f / MIC_COUNT.toFloat()
            for (i in 0 until MIC_COUNT) channelWeights[i] = equal
        } else {
            loadWeights(steeringWeights)
        }

        var size = 1
        while (size < maxDelaySamples + 8) size = size shl 1
        ringSize = size
        ringMask = size - 1
        ringBuffers = FloatArray(MIC_COUNT * size)

        val initialAzimuth = azimuthDegrees
        val initialElevation = elevationDegrees
        steerToward(initialAzimuth, initialElevation)
    }

    /** Copy of the normalized steering weights (always sums to 1). */
    val steeringWeights: FloatArray
        get() = channelWeights.copyOf()

    /** Copy of the relative per-microphone delays in samples. */
    val delaysSamples: FloatArray
        get() = delaySamples.copyOf()

    /** Aura microphone layout: left/right temple, front/rear capsules. */
    val micPositions: List<MicCoordinate>
        get() = DEFAULT_MIC_POSITIONS

    /**
     * Updates the per-channel mixing weights. Values must be finite and
     * non-negative, with a positive sum; they are normalized to sum to 1 so an
     * on-axis source has unity gain.
     */
    fun setSteeringWeights(weights: FloatArray) {
        loadWeights(weights)
    }

    /**
     * Sets explicit relative delays (in samples, clamped to
     * `0..maxDelaySamples`) for the four microphones. Useful for custom
     * calibration or for bypassing geometric steering.
     */
    fun setDelaysSamples(delays: FloatArray) {
        if (delays.size != MIC_COUNT) {
            throw IllegalArgumentException("Expected $MIC_COUNT delay values, was ${delays.size}")
        }
        for (i in 0 until MIC_COUNT) {
            val delay = delays[i]
            if (!delay.isFinite() || delay < 0f || delay > maxDelaySamples.toFloat()) {
                throw IllegalArgumentException(
                    "Delay[$i] must be finite and in 0..$maxDelaySamples, was $delay",
                )
            }
        }
        for (i in 0 until MIC_COUNT) delaySamples[i] = delays[i]
        updateDelayCoefficients()
    }

    /**
     * Points the array at a far-field direction given in degrees.
     *
     * Azimuth is measured around the vertical axis (positive toward the
     * wearer's right), elevation positive upward, with 0/0 straight ahead.
     * Relative delays are computed from the speed of sound and the physical
     * capsule positions, then baked into the fractional-delay lines.
     */
    fun steerToward(azimuthDegrees: Float, elevationDegrees: Float) {
        if (!azimuthDegrees.isFinite() || !elevationDegrees.isFinite()) {
            throw IllegalArgumentException("azimuthDegrees and elevationDegrees must be finite")
        }
        val azRad = azimuthDegrees.toDouble() * PI / 180.0
        val elRad = elevationDegrees.toDouble() * PI / 180.0
        val ux = (cos(elRad) * sin(azRad)).toFloat()
        val uy = sin(elRad).toFloat()
        val uz = (cos(elRad) * cos(azRad)).toFloat()

        var minProjection = Float.MAX_VALUE
        for (i in 0 until MIC_COUNT) {
            val projection = micX[i] * ux + micY[i] * uy + micZ[i] * uz
            delaySamples[i] = projection
            if (projection < minProjection) minProjection = projection
        }

        val samplesPerMeter = sampleRateHz / SPEED_OF_SOUND_METERS_PER_SECOND
        for (i in 0 until MIC_COUNT) {
            val pathMeters = delaySamples[i] - minProjection
            delaySamples[i] = (pathMeters * samplesPerMeter).coerceIn(0f, maxDelaySamples.toFloat())
        }
        updateDelayCoefficients()

        this.azimuthDegrees = azimuthDegrees
        this.elevationDegrees = elevationDegrees
    }

    /**
     * Processes one frame of four microphone samples and advances the delay
     * lines. Non-finite inputs are treated as silence. Allocation-free.
     */
    fun processSample(mic0: Float, mic1: Float, mic2: Float, mic3: Float): Float {
        val s0 = if (mic0.isFinite()) mic0 else 0f
        val s1 = if (mic1.isFinite()) mic1 else 0f
        val s2 = if (mic2.isFinite()) mic2 else 0f
        val s3 = if (mic3.isFinite()) mic3 else 0f

        val w = writeIndex
        ringBuffers[w] = s0
        ringBuffers[ringSize + w] = s1
        ringBuffers[2 * ringSize + w] = s2
        ringBuffers[3 * ringSize + w] = s3

        var accumulator = 0f
        for (channel in 0 until MIC_COUNT) {
            val baseOffset = channel * ringSize
            val integerDelay = delayInt[channel]
            val tapBase = channel * 4
            val idx0 = (w - integerDelay - 1) and ringMask
            val idx1 = (idx0 + 1) and ringMask
            val idx2 = (idx0 + 2) and ringMask
            val idx3 = (idx0 + 3) and ringMask
            val interpolated = delayTaps[tapBase] * ringBuffers[baseOffset + idx0] +
                delayTaps[tapBase + 1] * ringBuffers[baseOffset + idx1] +
                delayTaps[tapBase + 2] * ringBuffers[baseOffset + idx2] +
                delayTaps[tapBase + 3] * ringBuffers[baseOffset + idx3]
            accumulator += channelWeights[channel] * interpolated
        }
        writeIndex = (w + 1) and ringMask
        return if (accumulator.isFinite()) accumulator else 0f
    }

    /**
     * Processes [length] frames from the four-channel [inputs] into [output]
     * starting at [offset]. Allocation-free once warmed up.
     */
    fun processBlock(
        inputs: Array<FloatArray>,
        output: FloatArray,
        offset: Int = 0,
        length: Int = output.size - offset,
    ) {
        if (inputs.size != MIC_COUNT) {
            throw IllegalArgumentException("Expected $MIC_COUNT input channels, was ${inputs.size}")
        }
        if (offset < 0 || length < 0) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length")
        }
        if (offset > output.size - length) {
            throw IllegalArgumentException(
                "Output range out of bounds: offset=$offset length=$length size=${output.size}",
            )
        }
        for (channel in 0 until MIC_COUNT) {
            if (offset > inputs[channel].size - length) {
                throw IllegalArgumentException(
                    "Input[$channel] range out of bounds: offset=$offset length=$length size=${inputs[channel].size}",
                )
            }
        }
        if (length == 0) return

        val mic0 = inputs[0]
        val mic1 = inputs[1]
        val mic2 = inputs[2]
        val mic3 = inputs[3]
        val end = offset + length
        for (i in offset until end) {
            output[i] = processSample(mic0[i], mic1[i], mic2[i], mic3[i])
        }
    }

    /** Clears the fractional delay lines and history. */
    fun reset() {
        ringBuffers.fill(0f)
        writeIndex = 0
    }

    private fun loadWeights(weights: FloatArray) {
        if (weights.size != MIC_COUNT) {
            throw IllegalArgumentException("Expected $MIC_COUNT steering weights, was ${weights.size}")
        }
        var sum = 0f
        for (i in 0 until MIC_COUNT) {
            val weight = weights[i]
            if (!weight.isFinite() || weight < 0f) {
                throw IllegalArgumentException("Steering weight[$i] must be finite and non-negative, was $weight")
            }
            sum += weight
        }
        if (!sum.isFinite() || sum <= 0f) {
            throw IllegalArgumentException("Steering weights must have a positive finite sum")
        }
        val inverse = 1f / sum
        for (i in 0 until MIC_COUNT) channelWeights[i] = weights[i] * inverse
    }

    private fun updateDelayCoefficients() {
        for (channel in 0 until MIC_COUNT) {
            // Always add a fixed two-sample causal baseline so the cubic
            // Lagrange window never needs a future sample.
            val totalDelay = delaySamples[channel] + BASE_DELAY_SAMPLES
            val integerDelay = floor(totalDelay).toInt()
            var fraction = totalDelay - integerDelay
            if (fraction < 0f) fraction = 0f
            if (fraction > 1f) fraction = 1f

            val oneMinusF = 1f - fraction
            val fPlus1 = fraction + 1f
            val fPlus2 = fraction + 2f
            val tapBase = channel * 4
            delayTaps[tapBase] = fraction * fPlus1 * fPlus2 / 6f
            delayTaps[tapBase + 1] = oneMinusF * fPlus1 * fPlus2 / 2f
            delayTaps[tapBase + 2] = -oneMinusF * fraction * fPlus2 / 2f
            delayTaps[tapBase + 3] = oneMinusF * fraction * fPlus1 / 6f
            delayInt[channel] = integerDelay
        }
    }

    companion object {
        /** Number of microphone capsules on the Aura array. */
        const val MIC_COUNT: Int = 4

        /** Default audio sample rate. */
        const val DEFAULT_SAMPLE_RATE_HZ: Float = 48_000f

        /** Speed of sound used for geometric steering, in m/s. */
        const val SPEED_OF_SOUND_METERS_PER_SECOND: Float = 343f

        /** Default mouth azimuth for the wearer's voice. */
        const val DEFAULT_MOUTH_AZIMUTH_DEGREES: Float = 0f

        /** Default mouth elevation for the wearer's voice (below the glasses). */
        const val DEFAULT_MOUTH_ELEVATION_DEGREES: Float = -25f

        /** Fixed causal padding added to every fractional delay line, in samples. */
        const val BASE_DELAY_SAMPLES: Float = 2f

        /** Lowest accepted sample rate, in Hz. */
        const val MIN_SAMPLE_RATE_HZ: Float = 8_000f

        /** Highest accepted sample rate, in Hz. */
        const val MAX_SAMPLE_RATE_HZ: Float = 192_000f

        /** Smallest accepted delay-line depth, in samples. */
        const val MIN_DELAY_SAMPLES: Int = 4

        /** Largest accepted delay-line depth, in samples. */
        const val MAX_DELAY_SAMPLES: Int = 1_024

        /**
         * Aura 4-mic geometry: left and right temple front/rear capsules.
         * The array spans ~14 cm across the temples and ~6 cm front-to-back.
         */
        val DEFAULT_MIC_POSITIONS: List<MicCoordinate> = listOf(
            MicCoordinate(xMeters = -0.068f, yMeters = -0.004f, zMeters = 0.028f),
            MicCoordinate(xMeters = -0.072f, yMeters = 0.002f, zMeters = -0.032f),
            MicCoordinate(xMeters = 0.068f, yMeters = -0.004f, zMeters = 0.028f),
            MicCoordinate(xMeters = 0.072f, yMeters = 0.002f, zMeters = -0.032f),
        )

        /**
         * Default delay-line depth: 1.5 ms of headroom, clamped into the
         * supported range. Easily covers the ~0.5 ms acoustic span of the array.
         */
        fun computeDefaultMaxDelaySamples(sampleRateHz: Float): Int {
            if (!sampleRateHz.isFinite() || sampleRateHz <= 0f) return MIN_DELAY_SAMPLES
            val raw = ceil(sampleRateHz.toDouble() * 0.0015).toInt()
            return raw.coerceIn(MIN_DELAY_SAMPLES, MAX_DELAY_SAMPLES)
        }
    }
}

/**
 * Tuning for [AdaptiveVoiceNoiseGate]. All levels are dBFS, all times are
 * milliseconds. Defaults are tuned for gaming voice chat on Aura.
 *
 * @property sampleRateHz Processing sample rate.
 * @property openThresholdDb Level at which a closed gate begins to open.
 * @property closeThresholdDb Hysteresis level: an open gate starts holding only below this.
 * @property attackMs Time for the gate gain to ramp from 0 to 1.
 * @property holdMs Time the gate stays fully open after level drops below [closeThresholdDb].
 * @property releaseMs Time for the gate to fade from 0 dB to -60 dB after hold expires.
 * @property highPassCutoffHz -3 dB corner of the 2nd-order Butterworth rumble filter.
 * @property limiterCeilingDb Output ceiling of the soft-knee peak limiter.
 * @property limiterKneeDb Soft-knee width of the limiter.
 * @property initialNoiseFloorDb Starting ambient noise-floor estimate.
 * @property noiseFloorMarginDb Gate thresholds sit at least this many dB above the noise floor.
 * @property noiseFloorRiseMs Time constant for the floor rising toward steady ambient noise.
 * @property noiseFloorFallMs Time constant for the floor falling toward quieter ambient noise.
 * @property noiseFloorMinDb Lower clamp for the floor estimate.
 * @property noiseFloorMaxDb Upper clamp for the floor estimate.
 * @property pttReleaseTailMs Release tail after PTT button release.
 * @property declickMs Fade time for PTT / mute / hardware-mute transitions.
 * @property detectorSmoothingMs RMS envelope time constant for gate detection.
 * @property steadyOpenAdaptMs Continuous-open time before the frozen floor may slowly rise.
 */
data class VoiceNoiseGateConfig(
    val sampleRateHz: Float = 48_000f,
    val openThresholdDb: Float = -38f,
    val closeThresholdDb: Float = -44f,
    val attackMs: Float = 3f,
    val holdMs: Float = 180f,
    val releaseMs: Float = 120f,
    val highPassCutoffHz: Float = 85f,
    val limiterCeilingDb: Float = -1f,
    val limiterKneeDb: Float = 4f,
    val initialNoiseFloorDb: Float = -60f,
    val noiseFloorMarginDb: Float = 6f,
    val noiseFloorRiseMs: Float = 4_000f,
    val noiseFloorFallMs: Float = 800f,
    val noiseFloorMinDb: Float = -90f,
    val noiseFloorMaxDb: Float = -20f,
    val pttReleaseTailMs: Float = 250f,
    val declickMs: Float = 5f,
    val detectorSmoothingMs: Float = 1f,
    val steadyOpenAdaptMs: Float = 5_000f,
) {
    init {
        require(sampleRateHz.isFinite() && sampleRateHz in 8_000f..192_000f) {
            "sampleRateHz must be finite and in 8000..192000, was $sampleRateHz"
        }
        require(openThresholdDb.isFinite() && openThresholdDb in -96f..0f) {
            "openThresholdDb must be finite and in -96..0, was $openThresholdDb"
        }
        require(closeThresholdDb.isFinite() && closeThresholdDb >= -120f && closeThresholdDb < openThresholdDb) {
            "closeThresholdDb must be finite, >= -120, and below openThresholdDb"
        }
        require(attackMs.isFinite() && attackMs > 0f && attackMs <= 1_000f) {
            "attackMs must be in (0, 1000], was $attackMs"
        }
        require(holdMs.isFinite() && holdMs in 0f..10_000f) {
            "holdMs must be in [0, 10000], was $holdMs"
        }
        require(releaseMs.isFinite() && releaseMs > 0f && releaseMs <= 10_000f) {
            "releaseMs must be in (0, 10000], was $releaseMs"
        }
        require(highPassCutoffHz.isFinite() && highPassCutoffHz >= 20f && highPassCutoffHz < sampleRateHz * 0.45f) {
            "highPassCutoffHz must be in [20, 0.45 * sampleRateHz), was $highPassCutoffHz"
        }
        require(limiterCeilingDb.isFinite() && limiterCeilingDb in -24f..0f) {
            "limiterCeilingDb must be in -24..0, was $limiterCeilingDb"
        }
        require(limiterKneeDb.isFinite() && limiterKneeDb in 0f..24f) {
            "limiterKneeDb must be in 0..24, was $limiterKneeDb"
        }
        require(noiseFloorMinDb.isFinite() && noiseFloorMaxDb.isFinite() && noiseFloorMinDb < noiseFloorMaxDb && noiseFloorMaxDb <= 0f) {
            "noiseFloorMinDb must be below noiseFloorMaxDb and noiseFloorMaxDb <= 0"
        }
        require(initialNoiseFloorDb.isFinite() && initialNoiseFloorDb in noiseFloorMinDb..noiseFloorMaxDb) {
            "initialNoiseFloorDb must lie within [noiseFloorMinDb, noiseFloorMaxDb]"
        }
        require(noiseFloorMarginDb.isFinite() && noiseFloorMarginDb in 0f..40f) {
            "noiseFloorMarginDb must be in 0..40, was $noiseFloorMarginDb"
        }
        require(noiseFloorRiseMs.isFinite() && noiseFloorRiseMs > 0f) {
            "noiseFloorRiseMs must be > 0, was $noiseFloorRiseMs"
        }
        require(noiseFloorFallMs.isFinite() && noiseFloorFallMs > 0f) {
            "noiseFloorFallMs must be > 0, was $noiseFloorFallMs"
        }
        require(pttReleaseTailMs.isFinite() && pttReleaseTailMs in 0f..5_000f) {
            "pttReleaseTailMs must be in [0, 5000], was $pttReleaseTailMs"
        }
        require(declickMs.isFinite() && declickMs > 0f && declickMs <= 100f) {
            "declickMs must be in (0, 100], was $declickMs"
        }
        require(detectorSmoothingMs.isFinite() && detectorSmoothingMs > 0f && detectorSmoothingMs <= 100f) {
            "detectorSmoothingMs must be in (0, 100], was $detectorSmoothingMs"
        }
        require(steadyOpenAdaptMs.isFinite() && steadyOpenAdaptMs >= 0f) {
            "steadyOpenAdaptMs must be >= 0, was $steadyOpenAdaptMs"
        }
    }
}

/**
 * Gaming voice-chat microphone front-end combining:
 *
 *  1. A 2nd-order Butterworth high-pass filter (85 Hz by default) that removes
 *     breath pops and desk bumps before they reach the detector or the client.
 *  2. Adaptive noise gate + soft-knee expander with separate open/close
 *     thresholds (hysteresis), attack/hold/release timing, and an ambient
 *     noise-floor tracker that learns steady AC/PC fan noise slowly while being
 *     frozen during speech so voice never drags the floor upward.
 *  3. Push-to-talk / push-to-mute / hardware-mute transmit controller with
 *     click-free de-click ramps and a 250 ms PTT release tail.
 *  4. A soft-knee peak limiter (ceiling -1 dBFS) so hype callouts never clip
 *     teammates' ears.
 *
 * [processBlock] and [processSample] allocate no memory on the hot path.
 */
class AdaptiveVoiceNoiseGate(
    val config: VoiceNoiseGateConfig = VoiceNoiseGateConfig(),
    initialMode: MicTransmitMode = MicTransmitMode.OPEN_MIC_GATED,
) {
    /** Sample rate in Hz. */
    val sampleRateHz: Float = config.sampleRateHz

    /** Current transmit policy. Transitions are de-clicked over [VoiceNoiseGateConfig.declickMs]. */
    var mode: MicTransmitMode = initialMode
        set(value) {
            if (field != value) {
                field = value
                if (value == MicTransmitMode.PUSH_TO_TALK) {
                    pttTailRemainingSamples = if (pushToTalkPressed) pttTailSamples else 0
                } else {
                    pttTailRemainingSamples = 0
                }
            }
        }

    /** Whether the PTT button is currently held. */
    var pushToTalkPressed: Boolean = false
        set(value) {
            val wasPressed = field
            field = value
            if (value && !wasPressed) {
                pttTailRemainingSamples = pttTailSamples
            }
        }

    private val openThresholdDb: Float = config.openThresholdDb
    private val closeThresholdDb: Float = config.closeThresholdDb
    private val hysteresisDb: Float = config.openThresholdDb - config.closeThresholdDb
    private val noiseFloorMarginDb: Float = config.noiseFloorMarginDb
    private val noiseFloorMinDb: Float = config.noiseFloorMinDb
    private val noiseFloorMaxDb: Float = config.noiseFloorMaxDb
    private val initialNoiseFloorDb: Float =
        config.initialNoiseFloorDb.coerceIn(config.noiseFloorMinDb, config.noiseFloorMaxDb)

    private val attackSamples: Int = max(1, (config.attackMs * sampleRateHz / 1_000f).roundToInt())
    private val attackStep: Float = 1f / attackSamples.toFloat()
    private val holdSamples: Int = max(0, (config.holdMs * sampleRateHz / 1_000f).roundToInt())
    private val releaseCoeff: Float
    private val pttTailSamples: Int = max(0, (config.pttReleaseTailMs * sampleRateHz / 1_000f).roundToInt())
    private val declickStep: Float
    private val detectorCoeff: Float
    private val floorRiseCoeff: Float
    private val floorFallCoeff: Float
    private val sampleMeterCoeff: Double
    private val steadyOpenAdaptSamples: Int =
        max(0, (config.steadyOpenAdaptMs * sampleRateHz / 1_000f).roundToInt())

    // 85 Hz 2nd-order Butterworth high-pass biquad (direct form II transposed).
    private val hpB0: Double
    private val hpB1: Double
    private val hpB2: Double
    private val hpA1: Double
    private val hpA2: Double
    private var hpZ1: Double = 0.0
    private var hpZ2: Double = 0.0

    private val limiter: SoftKneeLimiter =
        SoftKneeLimiter(config.limiterCeilingDb, config.limiterKneeDb)

    // Gate detector and envelope state.
    private var detectorMeanSquare: Double = 0.0
    private var noiseFloorDbValue: Float = initialNoiseFloorDb
    private var gateStateValue: VoiceGateState = VoiceGateState.CLOSED
    private var gateGain: Float = 0f
    private var holdRemainingSamples: Int = 0
    private var steadyOpenSamples: Int = 0
    private var modeGain: Float = 1f

    // Latest metering values (no allocation on the processing path).
    private var inputRmsDbValue: Float = DB_FLOOR
    private var outputRmsDbValue: Float = DB_FLOOR
    private var lastEffectiveGain: Float = 0f
    private var lastSpeakingActive: Boolean = false
    private var sampleMeterInMs: Double = 0.0
    private var sampleMeterOutMs: Double = 0.0

    init {
        val releaseSamples = max(1, (config.releaseMs * sampleRateHz / 1_000f).roundToInt())
        // Exponential fade from 0 dB to -60 dB over releaseMs.
        releaseCoeff = 10.0.pow(-3.0 / releaseSamples.toDouble()).toFloat()

        val declickSamples = max(1, (config.declickMs * sampleRateHz / 1_000f).roundToInt())
        declickStep = min(1f, 1f / declickSamples.toFloat())

        detectorCoeff = (1.0 - exp(-1.0 / (config.detectorSmoothingMs * sampleRateHz / 1_000.0))).toFloat()
        floorRiseCoeff = (1.0 - exp(-1.0 / (config.noiseFloorRiseMs * sampleRateHz / 1_000.0))).toFloat()
        floorFallCoeff = (1.0 - exp(-1.0 / (config.noiseFloorFallMs * sampleRateHz / 1_000.0))).toFloat()
        sampleMeterCoeff = 1.0 - exp(-1.0 / (0.010 * sampleRateHz.toDouble()))

        // RBJ / Audio EQ Cookbook 2nd-order Butterworth high-pass.
        val fs = sampleRateHz.toDouble()
        val cutoff = config.highPassCutoffHz.toDouble().coerceIn(1.0, fs * 0.45)
        val w0 = 2.0 * PI * cutoff / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 / sqrt(2.0))
        val a0 = 1.0 + alpha
        hpB0 = ((1.0 + cosW0) / 2.0) / a0
        hpB1 = (-(1.0 + cosW0)) / a0
        hpB2 = ((1.0 + cosW0) / 2.0) / a0
        hpA1 = (-2.0 * cosW0) / a0
        hpA2 = (1.0 - alpha) / a0

        // Start in the correct live/muted state for the initial mode.
        modeGain = if (isLiveInMode(initialMode)) 1f else 0f
    }

    /** Current adaptive noise-floor estimate, in dBFS. */
    val noiseFloorDb: Float
        get() = noiseFloorDbValue

    /** Current gate threshold above which a closed gate opens, in dBFS. */
    val effectiveOpenThresholdDb: Float
        get() = max(openThresholdDb, noiseFloorDbValue + noiseFloorMarginDb)

    /** Current hysteresis close threshold, in dBFS. */
    val effectiveCloseThresholdDb: Float
        get() = effectiveOpenThresholdDb - hysteresisDb

    /** Current state of the noise-gate envelope. */
    val gateState: VoiceGateState
        get() = gateStateValue

    /** Effective gain applied to the most recent output sample (0..1). */
    val gateGainLinear: Float
        get() = lastEffectiveGain

    /** True when voice is being transmitted right now. */
    val speakingActive: Boolean
        get() = lastSpeakingActive

    /** RMS of the most recently processed block (or running estimate for sample calls), dBFS. */
    val inputRmsDb: Float
        get() = inputRmsDbValue

    /** RMS of the most recently processed output block (or running estimate for sample calls), dBFS. */
    val outputRmsDb: Float
        get() = outputRmsDbValue

    /** Remaining PTT release tail in samples. */
    var pttTailRemainingSamples: Int = 0
        private set

    /** Remaining PTT release tail in milliseconds. */
    val pttTailRemainingMs: Float
        get() = pttTailRemainingSamples * 1_000f / sampleRateHz

    /** Returns an immutable snapshot of the current metering values. */
    fun meterSnapshot(): MicMeterSnapshot = MicMeterSnapshot(
        inputRmsDb = inputRmsDbValue,
        outputRmsDb = outputRmsDbValue,
        noiseFloorDb = noiseFloorDbValue,
        gateGainLinear = lastEffectiveGain,
        gateState = gateStateValue,
        speakingActive = lastSpeakingActive,
    )

    /**
     * Forces the adaptive noise-floor estimate, e.g. after an explicit room
     * calibration pass. The value is clamped into the configured range.
     */
    fun setNoiseFloorDb(levelDb: Float) {
        if (!levelDb.isFinite()) return
        noiseFloorDbValue = levelDb.coerceIn(noiseFloorMinDb, noiseFloorMaxDb)
    }

    /** Restores the noise-floor estimate to the configured initial value. */
    fun resetNoiseFloor() {
        noiseFloorDbValue = initialNoiseFloorDb
        steadyOpenSamples = 0
    }

    /**
     * Processes one sample, sanitizing non-finite inputs to silence and
     * updating sample-rate metering. Allocation-free.
     */
    fun processSample(sample: Float): Float {
        val sanitized = if (sample.isFinite()) sample else 0f
        val output = processSampleCore(sanitized)

        val inSq = sanitized.toDouble() * sanitized.toDouble()
        val outSq = output.toDouble() * output.toDouble()
        sampleMeterInMs += sampleMeterCoeff * (inSq - sampleMeterInMs)
        sampleMeterOutMs += sampleMeterCoeff * (outSq - sampleMeterOutMs)
        inputRmsDbValue = meanSquareToDb(sampleMeterInMs)
        outputRmsDbValue = meanSquareToDb(sampleMeterOutMs)
        return output
    }

    /**
     * Processes `buffer[offset until offset + length]` in place. Allocation-free.
     */
    fun processBlock(
        buffer: FloatArray,
        offset: Int = 0,
        length: Int = buffer.size - offset,
    ) {
        processBlockInternal(buffer, buffer, offset, length)
    }

    /**
     * Processes [length] samples from [input] (read) into [output] (written).
     * [input] and [output] may be the same array. Allocation-free once warmed up.
     */
    fun processBlock(
        input: FloatArray,
        output: FloatArray,
        offset: Int = 0,
        length: Int = output.size - offset,
    ) {
        processBlockInternal(input, output, offset, length)
    }

    /**
     * Clears all DSP history, resets the gate to [VoiceGateState.CLOSED] with
     * zero gain, restores the initial noise floor, and snaps the transmit gain
     * to the current mode without a fade. Mode and PTT button state are kept.
     */
    fun reset() {
        hpZ1 = 0.0
        hpZ2 = 0.0
        detectorMeanSquare = 0.0
        noiseFloorDbValue = initialNoiseFloorDb
        gateStateValue = VoiceGateState.CLOSED
        gateGain = 0f
        holdRemainingSamples = 0
        steadyOpenSamples = 0
        pttTailRemainingSamples = if (mode == MicTransmitMode.PUSH_TO_TALK && pushToTalkPressed) pttTailSamples else 0
        modeGain = if (isLiveInMode(mode)) 1f else 0f
        inputRmsDbValue = DB_FLOOR
        outputRmsDbValue = DB_FLOOR
        lastEffectiveGain = 0f
        lastSpeakingActive = false
        sampleMeterInMs = 0.0
        sampleMeterOutMs = 0.0
    }

    private fun processBlockInternal(input: FloatArray, output: FloatArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0) {
            throw IllegalArgumentException("Invalid range: offset=$offset length=$length")
        }
        if (offset > input.size - length) {
            throw IllegalArgumentException(
                "Input range out of bounds: offset=$offset length=$length size=${input.size}",
            )
        }
        if (offset > output.size - length) {
            throw IllegalArgumentException(
                "Output range out of bounds: offset=$offset length=$length size=${output.size}",
            )
        }
        if (length == 0) return

        val end = offset + length
        var inputSumSquares = 0.0
        var outputSumSquares = 0.0
        for (i in offset until end) {
            val raw = input[i]
            val sanitized = if (raw.isFinite()) raw else 0f
            inputSumSquares += sanitized.toDouble() * sanitized.toDouble()
            val out = processSampleCore(sanitized)
            output[i] = out
            outputSumSquares += out.toDouble() * out.toDouble()
        }
        val inverseLength = 1.0 / length.toDouble()
        inputRmsDbValue = meanSquareToDb(inputSumSquares * inverseLength)
        outputRmsDbValue = meanSquareToDb(outputSumSquares * inverseLength)
    }

    private fun processSampleCore(sample: Float): Float {
        // 1. Rumble / pop high-pass filter.
        val x = sample.toDouble()
        val highPassed = hpB0 * x + hpZ1
        hpZ1 = hpB1 * x - hpA1 * highPassed + hpZ2
        hpZ2 = hpB2 * x - hpA2 * highPassed
        val filtered = if (highPassed.isFinite()) highPassed.toFloat() else 0f

        // 2. Detector envelope (post-HPF so pops never trip the gate).
        val filteredSq = filtered.toDouble() * filtered.toDouble()
        detectorMeanSquare += detectorCoeff * (filteredSq - detectorMeanSquare)
        if (!detectorMeanSquare.isFinite() || detectorMeanSquare < 0.0) detectorMeanSquare = 0.0
        val levelDb = meanSquareToDb(detectorMeanSquare)

        // 3. Adaptive noise floor. Frozen while the gate is open/speaking so
        //    voice never drags the floor upward; a very slow path handles a
        //    steady loud fan that has held the gate open for seconds.
        if (gateStateValue == VoiceGateState.CLOSED) {
            steadyOpenSamples = 0
            if (levelDb > noiseFloorDbValue) {
                noiseFloorDbValue += (levelDb - noiseFloorDbValue) * floorRiseCoeff
            } else {
                noiseFloorDbValue += (levelDb - noiseFloorDbValue) * floorFallCoeff
            }
        } else {
            if (steadyOpenSamples < Int.MAX_VALUE) steadyOpenSamples++
            if (steadyOpenSamples > steadyOpenAdaptSamples && levelDb > noiseFloorDbValue) {
                noiseFloorDbValue +=
                    (levelDb - noiseFloorDbValue) * floorRiseCoeff * STEADY_OPEN_ADAPT_SCALE
            }
        }
        if (!noiseFloorDbValue.isFinite() || noiseFloorDbValue < noiseFloorMinDb) {
            noiseFloorDbValue = noiseFloorMinDb
        } else if (noiseFloorDbValue > noiseFloorMaxDb) {
            noiseFloorDbValue = noiseFloorMaxDb
        }

        val openThreshold = max(openThresholdDb, noiseFloorDbValue + noiseFloorMarginDb)
        val closeThreshold = openThreshold - hysteresisDb
        val aboveOpen = levelDb >= openThreshold
        val aboveClose = levelDb >= closeThreshold

        // 4. Hysteretic gate state machine + gain envelope.
        when (gateStateValue) {
            VoiceGateState.CLOSED -> {
                gateGain = 0f
                if (aboveOpen) gateStateValue = VoiceGateState.ATTACK
            }
            VoiceGateState.ATTACK -> {
                gateGain += attackStep
                if (gateGain >= ATTACK_SNAP_THRESHOLD) {
                    gateGain = 1f
                    gateStateValue = VoiceGateState.OPEN
                } else if (!aboveClose) {
                    gateStateValue = VoiceGateState.RELEASE
                }
            }
            VoiceGateState.OPEN -> {
                gateGain = 1f
                if (!aboveClose) {
                    gateStateValue = VoiceGateState.HOLD
                    holdRemainingSamples = holdSamples
                    if (holdRemainingSamples <= 0) gateStateValue = VoiceGateState.RELEASE
                }
            }
            VoiceGateState.HOLD -> {
                gateGain = 1f
                if (aboveClose) {
                    gateStateValue = VoiceGateState.OPEN
                } else {
                    holdRemainingSamples--
                    if (holdRemainingSamples <= 0) gateStateValue = VoiceGateState.RELEASE
                }
            }
            VoiceGateState.RELEASE -> {
                if (aboveOpen) {
                    gateStateValue = VoiceGateState.ATTACK
                } else {
                    gateGain *= releaseCoeff
                    if (gateGain <= RELEASE_END_GAIN) {
                        gateGain = 0f
                        gateStateValue = VoiceGateState.CLOSED
                    }
                }
            }
        }

        // 5. Transmit mode controller with de-click ramping and PTT tail.
        val transmittingPtt: Boolean
        if (mode == MicTransmitMode.PUSH_TO_TALK) {
            if (pushToTalkPressed) {
                pttTailRemainingSamples = pttTailSamples
            }
            transmittingPtt = pushToTalkPressed || pttTailRemainingSamples > 0
            if (!pushToTalkPressed && pttTailRemainingSamples > 0) {
                pttTailRemainingSamples--
            }
        } else {
            pttTailRemainingSamples = 0
            transmittingPtt = false
        }

        val rampTarget: Float = when (mode) {
            MicTransmitMode.OPEN_MIC_GATED -> 1f
            MicTransmitMode.PUSH_TO_TALK -> if (transmittingPtt) 1f else 0f
            MicTransmitMode.PUSH_TO_MUTE -> if (pushToTalkPressed) 0f else 1f
            MicTransmitMode.HARDWARE_MUTED -> 0f
        }
        if (modeGain < rampTarget) {
            modeGain = min(rampTarget, modeGain + declickStep)
        } else if (modeGain > rampTarget) {
            modeGain = max(rampTarget, modeGain - declickStep)
        }

        val gateApplied = when (mode) {
            MicTransmitMode.OPEN_MIC_GATED -> true
            MicTransmitMode.PUSH_TO_TALK -> false
            MicTransmitMode.PUSH_TO_MUTE -> true
            MicTransmitMode.HARDWARE_MUTED -> true
        }
        val effectiveGain = if (gateApplied) modeGain * gateGain else modeGain

        val gateVoiceActive = gateStateValue == VoiceGateState.ATTACK ||
            gateStateValue == VoiceGateState.OPEN ||
            gateStateValue == VoiceGateState.HOLD
        val speaking = when (mode) {
            MicTransmitMode.OPEN_MIC_GATED -> gateVoiceActive
            MicTransmitMode.PUSH_TO_TALK -> transmittingPtt
            MicTransmitMode.PUSH_TO_MUTE -> !pushToTalkPressed && gateVoiceActive
            MicTransmitMode.HARDWARE_MUTED -> false
        }

        // 6. Gain application + soft-knee peak limiter.
        val scaled = if (effectiveGain == 0f) 0f else filtered * effectiveGain
        val limited = limiter.limit(scaled)
        val output = if (limited.isFinite()) limited else 0f

        lastEffectiveGain = effectiveGain
        lastSpeakingActive = speaking
        return output
    }

    private fun isLiveInMode(transmitMode: MicTransmitMode): Boolean = when (transmitMode) {
        MicTransmitMode.OPEN_MIC_GATED -> true
        MicTransmitMode.PUSH_TO_TALK -> pushToTalkPressed
        MicTransmitMode.PUSH_TO_MUTE -> !pushToTalkPressed
        MicTransmitMode.HARDWARE_MUTED -> false
    }

    private fun meanSquareToDb(meanSquare: Double): Float {
        if (!meanSquare.isFinite() || meanSquare <= MEAN_SQUARE_FLOOR) return DB_FLOOR
        val db = 10.0 * log10(meanSquare)
        return if (db < DB_FLOOR.toDouble()) DB_FLOOR else db.toFloat()
    }

    companion object {
        /** Meter floor: -120 dBFS ≈ digital silence. */
        const val DB_FLOOR: Float = -120f

        private const val MEAN_SQUARE_FLOOR: Double = 1e-12
        private const val RELEASE_END_GAIN: Float = 0.001f
        private const val ATTACK_SNAP_THRESHOLD: Float = 0.999f
        private const val STEADY_OPEN_ADAPT_SCALE: Float = 0.25f
    }
}

package com.bloodaura.workspace.media

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reusable output of one FFT analysis frame.
 *
 * A single instance is updated in place by [SpatialMusicVisualizer.processFrame]
 * so steady-state analysis performs zero heap allocations per frame. Callers
 * must copy anything they need to retain beyond the next frame.
 */
class SpectrumFrame internal constructor(
    val fftSize: Int,
    val bandCount: Int,
) {
    /** Normalized dual-sided magnitude spectrum, length `fftSize / 2 + 1`. */
    val magnitudes: FloatArray = FloatArray(fftSize / 2 + 1)

    /** Instantaneous per-band level in `[0, 1]` (full-scale sine ≈ 1). */
    val bandLevels: FloatArray = FloatArray(bandCount)

    /** Attack/release smoothed per-band level used for ribbon geometry. */
    val displayBands: FloatArray = FloatArray(bandCount)

    /** Peak-hold values that fall at [SpatialMusicVisualizer.peakDecayPerSecond]. */
    val peakLevels: FloatArray = FloatArray(bandCount)

    var bassEnergy: Float = 0f
        internal set

    var midEnergy: Float = 0f
        internal set

    var trebleEnergy: Float = 0f
        internal set

    var rms: Float = 0f
        internal set

    var beatDetected: Boolean = false
        internal set

    /** Normalized onset strength in `[0, 1]` for the current frame. */
    var beatStrength: Float = 0f
        internal set

    /** Exponential glow envelope that spikes on a beat and decays every frame. */
    var beatPulse: Float = 0f
        internal set

    /** Current tempo estimate in BPM, or `0` when no reliable tempo exists. */
    var bpm: Float = 0f
        internal set

    var hasBeat: Boolean = false
        internal set

    var frameIndex: Long = 0L
        internal set

    var timestampSeconds: Float = 0f
        internal set

    var dominantBand: Int = 0
        internal set

    /** Peak-bin frequency in Hz estimated with parabolic interpolation. */
    var dominantFrequencyHz: Float = 0f
        internal set
}

/**
 * 32-band zero-allocation FFT spectrum analyzer, adaptive beat detector, and
 * tempo estimator for the spatial music visualizer.
 *
 * The analyzer is frame based: each [processFrame] call consumes [FFT_SIZE]
 * mono samples at the configured [sampleRate] and advances the timeline by
 * `FFT_SIZE / sampleRate` seconds. All scratch buffers, window tables, twiddle
 * factors, and band mapping tables are precomputed in the constructor; the hot
 * path only writes into preallocated arrays and returns the same
 * [SpectrumFrame] instance every call.
 *
 * Frequency bands are logarithmically spaced from [MIN_FREQ_HZ] to
 * [MAX_FREQ_HZ], with bass/mid/treble energy splits, attack/release smoothing,
 * linear peak-hold decay, an EWMA adaptive onset detector, and an inter-beat
 * interval BPM estimator.
 */
class SpatialMusicVisualizer(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val beatSensitivity: Float = 1.5f,
    private val peakDecayPerSecond: Float = 1.8f,
    private val peakHoldSeconds: Float = 0.08f,
    private val beatPulseDecayPerSecond: Float = 4f,
) {
    /** 32 log-spaced bands covering 20 Hz – 16 kHz. */
    val bandCount: Int = BAND_COUNT

    val fftSize: Int = FFT_SIZE

    /** Center frequency in Hz for each band. */
    val bandCenterHz: FloatArray = FloatArray(BAND_COUNT)

    /** Lower edge frequency in Hz for each band. */
    val bandLowHz: FloatArray = FloatArray(BAND_COUNT)

    /** Upper edge frequency in Hz for each band. */
    val bandHighHz: FloatArray = FloatArray(BAND_COUNT)

    /** Reusable analysis frame updated in place by [processFrame]. */
    val frame: SpectrumFrame = SpectrumFrame(FFT_SIZE, BAND_COUNT)

    /** Reusable additive-optics emitter attached to this analyzer. */
    val emitter: AdditiveRibbonEmitter = AdditiveRibbonEmitter(BAND_COUNT)

    /** Reusable additive ribbon/halo frame emitted by [processAndEmit]. */
    val visualFrame: AdditiveRibbonFrame
        get() = emitter.frame

    private val hannWindow = FloatArray(FFT_SIZE)
    private val cosTable = FloatArray(FFT_SIZE / 2)
    private val sinTable = FloatArray(FFT_SIZE / 2)
    private val bitReverse = IntArray(FFT_SIZE)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)

    private val bandSampleOffsets = IntArray(BAND_COUNT + 1)
    private val bandSamplePositions = FloatArray(BAND_COUNT * (FFT_SIZE / 2 + 4))

    private val peakHoldTimers = FloatArray(BAND_COUNT)

    private var bassBandCount = 0
    private var midBandCount = 0
    private var trebleBandCount = 0

    private var onsetMean = 0f
    private var onsetVariance = 0f
    private var beatPulse = 0f
    private var timestampSeconds = 0f
    private var frameIndex = 0L
    private var lastBeatTime = -1f

    private val beatIntervals = FloatArray(BEAT_INTERVAL_HISTORY)
    private var beatIntervalIndex = 0
    private var beatIntervalCount = 0
    private var beatIntervalAverage = 0f
    private var bpmEstimate = 0f

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(beatSensitivity > 0f) { "beatSensitivity must be positive" }
        require(peakDecayPerSecond > 0f) { "peakDecayPerSecond must be positive" }
        require(peakHoldSeconds >= 0f) { "peakHoldSeconds must be non-negative" }
        require(beatPulseDecayPerSecond > 0f) { "beatPulseDecayPerSecond must be positive" }

        buildDspTables()
        buildBandTables()
    }

    /** Clears all temporal state and reusable output buffers. Performs no allocations. */
    fun reset() {
        re.fill(0f)
        im.fill(0f)
        frame.magnitudes.fill(0f)
        frame.bandLevels.fill(0f)
        frame.displayBands.fill(0f)
        frame.peakLevels.fill(0f)
        peakHoldTimers.fill(0f)
        frame.bassEnergy = 0f
        frame.midEnergy = 0f
        frame.trebleEnergy = 0f
        frame.rms = 0f
        frame.beatDetected = false
        frame.beatStrength = 0f
        frame.beatPulse = 0f
        frame.bpm = 0f
        frame.hasBeat = false
        frame.frameIndex = 0L
        frame.timestampSeconds = 0f
        frame.dominantBand = 0
        frame.dominantFrequencyHz = 0f
        onsetMean = 0f
        onsetVariance = 0f
        beatPulse = 0f
        timestampSeconds = 0f
        frameIndex = 0L
        lastBeatTime = -1f
        beatIntervals.fill(0f)
        beatIntervalIndex = 0
        beatIntervalCount = 0
        beatIntervalAverage = 0f
        bpmEstimate = 0f
    }

    /**
     * Analyzes one 512-sample frame starting at [offset].
     *
     * @throws IllegalArgumentException if fewer than [FFT_SIZE] samples are available.
     */
    fun processFrame(samples: FloatArray, offset: Int = 0): SpectrumFrame {
        require(offset >= 0 && offset + FFT_SIZE <= samples.size) {
            "Need $FFT_SIZE samples at offset $offset"
        }
        val dt = FFT_SIZE.toFloat() / sampleRate.toFloat()
        timestampSeconds += dt
        frameIndex += 1L

        val win = hannWindow
        val reBuf = re
        val imBuf = im

        // Window the time-domain frame and compute input RMS without allocating.
        var sumSquares = 0f
        var i = 0
        while (i < FFT_SIZE) {
            val sample = samples[offset + i]
            sumSquares += sample * sample
            reBuf[i] = sample * win[i]
            imBuf[i] = 0f
            i += 1
        }
        var rms = sqrt(sumSquares / FFT_SIZE.toFloat())
        if (rms < 1e-7f) rms = 0f
        frame.rms = rms

        // In-place radix-2 decimation-in-time Cooley-Tukey FFT.
        runFftInPlace()

        // Normalized magnitude spectrum: full-scale sine peaks at ~1.0.
        val magnitudes = frame.magnitudes
        val norm = 1f / (FFT_SIZE.toFloat() * 0.25f)
        val halfSize = FFT_SIZE / 2
        i = 0
        while (i <= halfSize) {
            val real = reBuf[i]
            val imag = imBuf[i]
            magnitudes[i] = sqrt(real * real + imag * imag) * norm
            i += 1
        }

        // Map FFT magnitudes onto 32 log-spaced bands using precomputed sample positions.
        val bandLevels = frame.bandLevels
        var bassSum = 0f
        var midSum = 0f
        var trebleSum = 0f
        var bandSquares = 0f
        var maxBand = 0
        var maxBandLevel = -1f
        var b = 0
        while (b < BAND_COUNT) {
            val start = bandSampleOffsets[b]
            val end = bandSampleOffsets[b + 1]
            var level = 0f
            var p = start
            while (p < end) {
                val pos = bandSamplePositions[p]
                val value = interpolateMagnitude(pos)
                if (value > level) level = value
                p += 1
            }
            if (level > 1f) level = 1f
            if (level < 0f) level = 0f
            bandLevels[b] = level
            bandSquares += level * level
            if (level > maxBandLevel) {
                maxBandLevel = level
                maxBand = b
            }
            when {
                b < bassBandCount -> bassSum += level
                b < bassBandCount + midBandCount -> midSum += level
                else -> trebleSum += level
            }
            b += 1
        }
        frame.bassEnergy = if (bassBandCount > 0) bassSum / bassBandCount.toFloat() else 0f
        frame.midEnergy = if (midBandCount > 0) midSum / midBandCount.toFloat() else 0f
        frame.trebleEnergy = if (trebleBandCount > 0) trebleSum / trebleBandCount.toFloat() else 0f
        frame.dominantBand = maxBand

        // Peak-bin frequency with parabolic interpolation.
        frame.dominantFrequencyHz = estimatePeakFrequency()

        // Attack/release smoothing and peak-hold decay (all in place).
        val displayBands = frame.displayBands
        val peakLevels = frame.peakLevels
        val attackCoef = 1f - exp(-dt / DISPLAY_ATTACK_SECONDS)
        val releaseCoef = 1f - exp(-dt / DISPLAY_RELEASE_SECONDS)
        b = 0
        while (b < BAND_COUNT) {
            val raw = bandLevels[b]
            val previous = displayBands[b]
            var display = if (raw > previous) {
                previous + (raw - previous) * attackCoef
            } else {
                previous + (raw - previous) * releaseCoef
            }
            if (display < 0.0005f) display = 0f
            displayBands[b] = display

            var peak = peakLevels[b]
            if (display >= peak) {
                peak = display
                peakHoldTimers[b] = peakHoldSeconds
            } else if (peakHoldTimers[b] > 0f) {
                peakHoldTimers[b] -= dt
                if (peakHoldTimers[b] < 0f) peakHoldTimers[b] = 0f
            } else {
                peak -= peakDecayPerSecond * dt
                if (peak < display) peak = display
                if (peak < 0.0005f) peak = 0f
            }
            peakLevels[b] = peak
            b += 1
        }

        // Beat pulse envelope decay.
        beatPulse *= exp(-beatPulseDecayPerSecond * dt)
        if (beatPulse < 0.0005f) beatPulse = 0f

        // Adaptive onset detection on spectral band RMS.
        val energy = sqrt(bandSquares / BAND_COUNT.toFloat())
        val deviation = sqrt(onsetVariance)
        var threshold = onsetMean + beatSensitivity * deviation
        if (threshold < MIN_ONSET_ENERGY) threshold = MIN_ONSET_ENERGY
        val minIntervalElapsed = lastBeatTime < 0f ||
            timestampSeconds - lastBeatTime >= MIN_BEAT_INTERVAL_SECONDS
        val isBeat = energy > threshold && minIntervalElapsed

        frame.beatDetected = isBeat
        if (isBeat) {
            var strength = (energy - threshold) / (energy + 1e-4f)
            if (strength < 0f) strength = 0f
            if (strength > 1f) strength = 1f
            frame.beatStrength = strength
            val targetPulse = 0.35f + 0.65f * strength
            if (targetPulse > beatPulse) beatPulse = targetPulse
            recordBeat()
        } else {
            frame.beatStrength = 0f
            // Expire a stale tempo estimate after extended silence.
            if (lastBeatTime >= 0f && timestampSeconds - lastBeatTime > BPM_RESET_TIMEOUT_SECONDS) {
                clearTempo()
            }
        }
        frame.beatPulse = beatPulse

        // Update EWMA mean/variance after detection so the onset does not bias its own threshold.
        val delta = energy - onsetMean
        onsetMean += ONSET_MEAN_ALPHA * delta
        onsetVariance = (1f - ONSET_MEAN_ALPHA) * (onsetVariance + ONSET_MEAN_ALPHA * delta * delta)
        if (onsetMean < 1e-6f) onsetMean = 0f
        if (onsetVariance < 1e-8f) onsetVariance = 0f

        frame.bpm = bpmEstimate
        frame.hasBeat = beatIntervalCount > 0
        frame.frameIndex = frameIndex
        frame.timestampSeconds = timestampSeconds
        return frame
    }

    /** Runs [processFrame] and emits the additive-optics ribbon frame in the same call. */
    fun processAndEmit(samples: FloatArray, width: Float, height: Float, offset: Int = 0): AdditiveRibbonFrame {
        val spectrum = processFrame(samples, offset)
        return emitter.emit(spectrum, width, height)
    }

    private fun buildDspTables() {
        var n = 0
        while (n < FFT_SIZE) {
            // Periodic Hann window; coherent gain is exactly N / 2.
            hannWindow[n] = 0.5f - 0.5f * cos(TWO_PI * n / FFT_SIZE).toFloat()
            n += 1
        }
        var k = 0
        while (k < FFT_SIZE / 2) {
            val angle = -TWO_PI * k / FFT_SIZE
            cosTable[k] = cos(angle).toFloat()
            sinTable[k] = sin(angle).toFloat()
            k += 1
        }
        n = 0
        while (n < FFT_SIZE) {
            var reversed = 0
            var bits = FFT_SIZE shr 1
            var value = n
            while (bits > 0) {
                reversed = (reversed shl 1) or (value and 1)
                value = value shr 1
                bits = bits shr 1
            }
            bitReverse[n] = reversed
            n += 1
        }
    }

    private fun buildBandTables() {
        val ratio = (MAX_FREQ_HZ / MIN_FREQ_HZ).toDouble().pow(1.0 / BAND_COUNT)
        var low = MIN_FREQ_HZ.toDouble()
        var writePos = 0
        var b = 0
        while (b < BAND_COUNT) {
            val high = low * ratio
            bandLowHz[b] = low.toFloat()
            bandHighHz[b] = high.toFloat()
            val center = sqrt(low * high)
            bandCenterHz[b] = center.toFloat()
            when {
                center < BASS_MAX_HZ -> bassBandCount += 1
                center < MID_MAX_HZ -> midBandCount += 1
                else -> trebleBandCount += 1
            }

            bandSampleOffsets[b] = writePos
            val lowBin = low * FFT_SIZE / sampleRate
            val highBin = high * FFT_SIZE / sampleRate
            val clampedLow = clampPosition(lowBin)
            val clampedHigh = clampPosition(highBin)
            bandSamplePositions[writePos] = clampedLow
            writePos += 1
            if (clampedHigh > clampedLow) {
                bandSamplePositions[writePos] = clampedHigh
                writePos += 1
            }
            val firstBin = ceil(lowBin).toInt()
            val lastBin = floor(highBin).toInt()
            if (firstBin <= lastBin) {
                var bin = firstBin
                while (bin <= lastBin) {
                    bandSamplePositions[writePos] = clampPosition(bin.toDouble())
                    writePos += 1
                    bin += 1
                }
            } else if (clampedHigh > clampedLow) {
                bandSamplePositions[writePos] = (clampedLow + clampedHigh) * 0.5f
                writePos += 1
            }
            low = high
            b += 1
        }
        bandSampleOffsets[BAND_COUNT] = writePos
    }

    private fun clampPosition(bin: Double): Float {
        val maxBin = (FFT_SIZE / 2).toDouble()
        return when {
            bin < 0.0 -> 0f
            bin > maxBin -> maxBin.toFloat()
            else -> bin.toFloat()
        }
    }

    private fun interpolateMagnitude(position: Float): Float {
        val magnitudes = frame.magnitudes
        val maxBin = FFT_SIZE / 2
        if (position <= 0f) return magnitudes[0]
        if (position >= maxBin.toFloat()) return magnitudes[maxBin]
        val index = position.toInt()
        val fraction = position - index
        val lo = magnitudes[index]
        val hi = magnitudes[index + 1]
        return lo + (hi - lo) * fraction
    }

    private fun runFftInPlace() {
        val reBuf = re
        val imBuf = im
        val rev = bitReverse
        var i = 0
        while (i < FFT_SIZE) {
            val j = rev[i]
            if (i < j) {
                val tempRe = reBuf[i]
                reBuf[i] = reBuf[j]
                reBuf[j] = tempRe
                val tempIm = imBuf[i]
                imBuf[i] = imBuf[j]
                imBuf[j] = tempIm
            }
            i += 1
        }

        var length = 2
        while (length <= FFT_SIZE) {
            val half = length shr 1
            val tableStep = FFT_SIZE / length
            var blockStart = 0
            while (blockStart < FFT_SIZE) {
                var twiddleIndex = 0
                var j = 0
                while (j < half) {
                    val wr = cosTable[twiddleIndex]
                    val wi = sinTable[twiddleIndex]
                    val evenIndex = blockStart + j
                    val oddIndex = evenIndex + half
                    val oddRe = reBuf[oddIndex]
                    val oddIm = imBuf[oddIndex]
                    val tRe = oddRe * wr - oddIm * wi
                    val tIm = oddRe * wi + oddIm * wr
                    val evenRe = reBuf[evenIndex]
                    val evenIm = imBuf[evenIndex]
                    reBuf[evenIndex] = evenRe + tRe
                    imBuf[evenIndex] = evenIm + tIm
                    reBuf[oddIndex] = evenRe - tRe
                    imBuf[oddIndex] = evenIm - tIm
                    twiddleIndex += tableStep
                    j += 1
                }
                blockStart += length
            }
            length = length shl 1
        }
    }

    private fun estimatePeakFrequency(): Float {
        val magnitudes = frame.magnitudes
        val maxBin = FFT_SIZE / 2
        var peakBin = 0
        var peakMagnitude = 0f
        var bin = 1
        while (bin <= maxBin) {
            val magnitude = magnitudes[bin]
            if (magnitude > peakMagnitude) {
                peakMagnitude = magnitude
                peakBin = bin
            }
            bin += 1
        }
        if (peakMagnitude <= 0f) return 0f
        var delta = 0f
        if (peakBin in 1 until maxBin) {
            val left = magnitudes[peakBin - 1]
            val center = magnitudes[peakBin]
            val right = magnitudes[peakBin + 1]
            val denominator = left - 2f * center + right
            if (abs(denominator) > 1e-9f) {
                delta = 0.5f * (left - right) / denominator
                if (delta < -0.5f) delta = -0.5f
                if (delta > 0.5f) delta = 0.5f
            }
        }
        val frequency = (peakBin.toFloat() + delta) * sampleRate.toFloat() / FFT_SIZE.toFloat()
        return if (frequency < 0f) 0f else frequency
    }

    private fun recordBeat() {
        if (lastBeatTime >= 0f) {
            val interval = timestampSeconds - lastBeatTime
            if (interval >= MIN_ACCEPTED_INTERVAL_SECONDS && interval <= MAX_ACCEPTED_INTERVAL_SECONDS) {
                val acceptable = beatIntervalAverage <= 0f ||
                    abs(interval - beatIntervalAverage) <= beatIntervalAverage * INTERVAL_TOLERANCE
                if (acceptable) {
                    beatIntervals[beatIntervalIndex] = interval
                    beatIntervalIndex = (beatIntervalIndex + 1) % BEAT_INTERVAL_HISTORY
                    if (beatIntervalCount < BEAT_INTERVAL_HISTORY) beatIntervalCount += 1
                    var sum = 0f
                    var i = 0
                    while (i < beatIntervalCount) {
                        sum += beatIntervals[i]
                        i += 1
                    }
                    beatIntervalAverage = sum / beatIntervalCount.toFloat()
                    bpmEstimate = (60f / beatIntervalAverage).coerceIn(MIN_BPM, MAX_BPM)
                }
            }
        }
        lastBeatTime = timestampSeconds
    }

    private fun clearTempo() {
        beatIntervalIndex = 0
        beatIntervalCount = 0
        beatIntervalAverage = 0f
        bpmEstimate = 0f
        lastBeatTime = -1f
        beatIntervals.fill(0f)
    }

    companion object {
        const val FFT_SIZE: Int = 512
        const val BAND_COUNT: Int = 32
        const val DEFAULT_SAMPLE_RATE: Int = 48_000
        const val MIN_FREQ_HZ: Float = 20f
        const val MAX_FREQ_HZ: Float = 16_000f
        const val BASS_MAX_HZ: Float = 250f
        const val MID_MAX_HZ: Float = 2_000f
        const val MIN_ONSET_ENERGY: Float = 0.004f
        const val MIN_BEAT_INTERVAL_SECONDS: Float = 0.22f
        const val MIN_ACCEPTED_INTERVAL_SECONDS: Float = 0.30f
        const val MAX_ACCEPTED_INTERVAL_SECONDS: Float = 1.20f
        const val MIN_BPM: Float = 50f
        const val MAX_BPM: Float = 200f
        const val BPM_RESET_TIMEOUT_SECONDS: Float = 2.5f
        const val BEAT_INTERVAL_HISTORY: Int = 8
        const val INTERVAL_TOLERANCE: Float = 0.25f
        const val DISPLAY_ATTACK_SECONDS: Float = 0.012f
        const val DISPLAY_RELEASE_SECONDS: Float = 0.11f
        const val ONSET_MEAN_ALPHA: Float = 1f / 64f

        private const val TWO_PI: Double = 6.283185307179586
    }
}

/**
 * Reusable additive-optics ribbon and beat-halo geometry for one visual frame.
 *
 * Every array is preallocated and overwritten in place by
 * [AdditiveRibbonEmitter.emit], which is the allocation-free contract required
 * for 90 fps spatial rendering. Ribbons are intended to be drawn with additive
 * blending (premultiplied luminous alpha), with peak markers and a beat halo.
 */
class AdditiveRibbonFrame internal constructor(
    val bandCount: Int,
) {
    var width: Float = 0f
        internal set

    var height: Float = 0f
        internal set

    var horizonY: Float = 0f
        internal set

    /** X center of each frequency ribbon in pixels. */
    val ribbonX: FloatArray = FloatArray(bandCount)

    /** Source level in `[0, 1]` (display-smoothed). */
    val ribbonLevel: FloatArray = FloatArray(bandCount)

    /** Top edge of each ribbon in pixels. */
    val ribbonTopY: FloatArray = FloatArray(bandCount)

    /** Bottom edge of each ribbon in pixels. */
    val ribbonBottomY: FloatArray = FloatArray(bandCount)

    /** Half thickness of each ribbon in pixels. */
    val ribbonHalfWidth: FloatArray = FloatArray(bandCount)

    /** Additive bloom radius in pixels for each ribbon. */
    val ribbonGlowRadius: FloatArray = FloatArray(bandCount)

    /** Luminous alpha in `[0, 1]` for each ribbon. */
    val ribbonAlpha: FloatArray = FloatArray(bandCount)

    /** ARGB color for each ribbon (crimson → violet → cyan gradient). */
    val ribbonColorArgb: IntArray = IntArray(bandCount)

    /** Y position of the peak-hold marker for each band. */
    val peakY: FloatArray = FloatArray(bandCount)

    /** Alpha in `[0, 1]` for each peak-hold marker. */
    val peakAlpha: FloatArray = FloatArray(bandCount)

    // Beat halo (crimson core glow + cyan outer ring).
    var haloCenterX: Float = 0f
        internal set

    var haloCenterY: Float = 0f
        internal set

    var haloRadius: Float = 0f
        internal set

    var haloAlpha: Float = 0f
        internal set

    var haloColorArgb: Int = 0
        internal set

    var haloRingRadius: Float = 0f
        internal set

    var haloRingAlpha: Float = 0f
        internal set

    var haloRingColorArgb: Int = 0
        internal set

    var frameIndex: Long = 0L
        internal set

    var timestampSeconds: Float = 0f
        internal set

    /** True: draw all ribbons and halos with additive optical blending. */
    val additiveOptics: Boolean
        get() = true
}

/**
 * Writes crimson/violet/cyan additive frequency ribbons, peak markers, and a
 * dual-color beat halo into a preallocated [AdditiveRibbonFrame].
 *
 * [emit] performs zero heap allocations: only the reusable [frame] fields are
 * mutated. Ribbon height tracks [SpectrumFrame.displayBands], peak markers
 * track [SpectrumFrame.peakLevels], and the halo tracks
 * [SpectrumFrame.beatPulse].
 */
class AdditiveRibbonEmitter(
    val bandCount: Int = SpatialMusicVisualizer.BAND_COUNT,
) {
    /** Reusable frame overwritten by [emit]. */
    val frame: AdditiveRibbonFrame = AdditiveRibbonFrame(bandCount)

    private val bandRgb = IntArray(bandCount)
    private val haloRgb = CRIMSON_RGB
    private val haloRingRgb = CYAN_RGB

    init {
        require(bandCount > 0) { "bandCount must be positive" }
        var i = 0
        while (i < bandCount) {
            val t = if (bandCount == 1) 0.5f else i.toFloat() / (bandCount - 1).toFloat()
            bandRgb[i] = if (t < 0.5f) {
                blendRgb(CRIMSON_RGB, VIOLET_RGB, t * 2f)
            } else {
                blendRgb(VIOLET_RGB, CYAN_RGB, (t - 0.5f) * 2f)
            }
            i += 1
        }
    }

    /**
     * Emits a ribbon/halo frame for [source] into [frame].
     *
     * @throws IllegalArgumentException if band counts do not match.
     */
    fun emit(
        source: SpectrumFrame,
        width: Float,
        height: Float,
    ): AdditiveRibbonFrame {
        require(source.bandCount == bandCount) {
            "Expected ${bandCount} bands but source has ${source.bandCount}"
        }
        val out = frame
        out.frameIndex = source.frameIndex
        out.timestampSeconds = source.timestampSeconds

        if (width <= 0f || height <= 0f || !width.isFinite() || !height.isFinite()) {
            out.width = 0f
            out.height = 0f
            out.horizonY = 0f
            out.haloCenterX = 0f
            out.haloCenterY = 0f
            out.haloRadius = 0f
            out.haloAlpha = 0f
            out.haloColorArgb = 0
            out.haloRingRadius = 0f
            out.haloRingAlpha = 0f
            out.haloRingColorArgb = 0
            var i = 0
            while (i < bandCount) {
                out.ribbonX[i] = 0f
                out.ribbonLevel[i] = 0f
                out.ribbonTopY[i] = 0f
                out.ribbonBottomY[i] = 0f
                out.ribbonHalfWidth[i] = 0f
                out.ribbonGlowRadius[i] = 0f
                out.ribbonAlpha[i] = 0f
                out.ribbonColorArgb[i] = 0
                out.peakY[i] = 0f
                out.peakAlpha[i] = 0f
                i += 1
            }
            return out
        }

        out.width = width
        out.height = height
        val horizon = height * HORIZON_FRACTION
        out.horizonY = horizon
        val sidePadding = width * SIDE_PADDING_FRACTION
        val usableWidth = width - sidePadding * 2f
        val spacing = usableWidth / bandCount.toFloat()
        val maxRibbonHeight = height * MAX_RIBBON_HEIGHT_FRACTION
        val halfWidth = spacing * RIBBON_HALF_WIDTH_FRACTION
        val baseGlow = height * 0.014f
        val glowScale = height * 0.075f
        val peakGap = height * 0.012f

        var i = 0
        while (i < bandCount) {
            var level = source.displayBands[i]
            if (level < 0f) level = 0f
            if (level > 1f) level = 1f
            var peak = source.peakLevels[i]
            if (peak < level) peak = level
            if (peak > 1f) peak = 1f

            val x = sidePadding + spacing * (i.toFloat() + 0.5f)
            val ribbonHeight = level * maxRibbonHeight
            val topY = horizon - ribbonHeight
            val bottomY = horizon + ribbonHeight * RIBBON_TAIL_FRACTION
            val bloom = baseGlow + level * glowScale
            var alpha = level * 0.92f
            if (alpha < 0f) alpha = 0f
            if (alpha > 1f) alpha = 1f
            val peakMarkerY = horizon - peak * maxRibbonHeight - peakGap
            var peakAlpha = peak * 0.95f
            if (peakAlpha < 0.0005f) peakAlpha = 0f

            out.ribbonX[i] = x
            out.ribbonLevel[i] = level
            out.ribbonTopY[i] = topY
            out.ribbonBottomY[i] = bottomY
            out.ribbonHalfWidth[i] = halfWidth
            out.ribbonGlowRadius[i] = bloom
            out.ribbonAlpha[i] = alpha
            out.ribbonColorArgb[i] = packArgb(alpha, bandRgb[i])
            out.peakY[i] = peakMarkerY
            out.peakAlpha[i] = peakAlpha
            i += 1
        }

        var pulse = source.beatPulse
        if (pulse < 0f) pulse = 0f
        if (pulse > 1f) pulse = 1f
        val centerX = width * 0.5f
        val centerY = height * HALO_CENTER_FRACTION
        val radius = height * (HALO_BASE_RADIUS_FRACTION + HALO_EXPANSION_FRACTION * pulse)
        val haloAlpha = pulse * 0.62f
        val ringAlpha = pulse * 0.34f
        out.haloCenterX = centerX
        out.haloCenterY = centerY
        out.haloRadius = radius
        out.haloAlpha = haloAlpha
        out.haloColorArgb = packArgb(haloAlpha, haloRgb)
        out.haloRingRadius = radius * HALO_RING_RADIUS_SCALE
        out.haloRingAlpha = ringAlpha
        out.haloRingColorArgb = packArgb(ringAlpha, haloRingRgb)
        return out
    }

    private fun packArgb(alpha: Float, rgb: Int): Int {
        if (alpha <= 0f) return 0
        var alphaInt = (alpha * 255f).toInt()
        if (alphaInt < 0) alphaInt = 0
        if (alphaInt > 255) alphaInt = 255
        return (alphaInt shl 24) or (rgb and 0x00FFFFFF)
    }

    companion object {
        const val CRIMSON_RGB: Int = 0xFF3B5C
        const val CYAN_RGB: Int = 0x38BDF8
        const val VIOLET_RGB: Int = 0xA78BFA
        const val HORIZON_FRACTION: Float = 0.78f
        const val MAX_RIBBON_HEIGHT_FRACTION: Float = 0.55f
        const val SIDE_PADDING_FRACTION: Float = 0.05f
        const val RIBBON_HALF_WIDTH_FRACTION: Float = 0.24f
        const val RIBBON_TAIL_FRACTION: Float = 0.12f
        const val HALO_CENTER_FRACTION: Float = 0.52f
        const val HALO_BASE_RADIUS_FRACTION: Float = 0.18f
        const val HALO_EXPANSION_FRACTION: Float = 0.28f
        const val HALO_RING_RADIUS_SCALE: Float = 1.16f

        private fun blendRgb(from: Int, to: Int, t: Float): Int {
            val clamped = when {
                t < 0f -> 0f
                t > 1f -> 1f
                else -> t
            }
            val rFrom = (from shr 16) and 0xFF
            val gFrom = (from shr 8) and 0xFF
            val bFrom = from and 0xFF
            val rTo = (to shr 16) and 0xFF
            val gTo = (to shr 8) and 0xFF
            val bTo = to and 0xFF
            val r = (rFrom + (rTo - rFrom) * clamped).toInt()
            val g = (gFrom + (gTo - gFrom) * clamped).toInt()
            val b = (bFrom + (bTo - bFrom) * clamped).toInt()
            return (r shl 16) or (g shl 8) or b
        }
    }
}

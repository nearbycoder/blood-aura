package com.bloodaura.voice.wake

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------
// Acoustic constants (XREAL Aura 4-mic array, 16 kHz mono 16-bit PCM)
// ---------------------------------------------------------------------------

const val WAKE_SAMPLE_RATE: Int = 16_000
const val WAKE_WINDOW_MS: Int = 25
const val WAKE_HOP_MS: Int = 10
const val WAKE_WINDOW_SAMPLES: Int = WAKE_SAMPLE_RATE * WAKE_WINDOW_MS / 1000 // 400
const val WAKE_HOP_SAMPLES: Int = WAKE_SAMPLE_RATE * WAKE_HOP_MS / 1000 // 160
const val WAKE_MEL_BANDS: Int = 16
const val WAKE_FFT_SIZE: Int = 512
const val WAKE_SPECTRUM_BINS: Int = WAKE_FFT_SIZE / 2 + 1 // 257

private const val NORM_EPSILON = 1e-6f
private const val MAX_TEMPLATE_FRAMES = 80
private const val MAX_HISTORY_FRAMES = 96
private const val DTW_EXTRA_FRAMES = 10
private const val PHRASE_TIE_TOLERANCE = 0.02f
private const val RECENT_SNR_FRAMES = 30
private const val PUSH_TO_TALK_PHRASE = "push_to_talk"

// ---------------------------------------------------------------------------
// Power tiers, statuses, rejection reasons
// ---------------------------------------------------------------------------

/** Duty-cycling mode for the wake-word front end. */
enum class WakeWordPowerTier {
    /** Always run the full MFCC/DTW/neural path on every 10 ms hop. */
    ALWAYS_ON_NPU,

    /** Cheap RMS VAD gate: only run FFT + scoring when above the noise floor. */
    LOW_POWER_VAD_GATED,

    /** Never auto-detect; only [WakeWordSpotter.pushToTalk] listens on demand. */
    PUSH_ONLY,
}

enum class WakeWordStatus {
    IDLE,
    LISTENING,
    COOLDOWN,
    SUPPRESSED_TTS,
    PUSH_ONLY,
}

enum class WakeRejection {
    NONE,
    BELOW_THRESHOLD,
    TTS_ACTIVE,
    COOLDOWN,
    LOW_SNR,
    NOT_SUSTAINED,
    GATE_CLOSED,
    STANDBY,
}

// ---------------------------------------------------------------------------
// Pre-wake audio ring buffer (1.2 s of 16 kHz PCM by default)
// ---------------------------------------------------------------------------

/**
 * Lock-free-by-convention circular PCM buffer. The spotter calls [push] from
 * its single audio thread while a snapshot is only materialised on a wake
 * trigger, so steady-state capture performs zero allocations.
 */
class PreWakeAudioRingBuffer(
    val sampleRate: Int = WAKE_SAMPLE_RATE,
    val capacityMs: Int = 1_200,
) {
    init {
        require(sampleRate == WAKE_SAMPLE_RATE) { "PreWakeAudioRingBuffer requires 16 kHz PCM, got $sampleRate" }
        require(capacityMs in 1..10_000) { "capacityMs must be in 1..10000, got $capacityMs" }
    }

    val capacitySamples: Int = sampleRate * capacityMs / 1000

    private val buffer = ShortArray(capacitySamples)
    private var writeIndex = 0
    private var count = 0

    val size: Int get() = count
    val isEmpty: Boolean get() = count == 0
    val durationMs: Int get() = count * 1000 / sampleRate

    fun push(sample: Short) {
        buffer[writeIndex] = sample
        writeIndex++
        if (writeIndex == capacitySamples) writeIndex = 0
        if (count < capacitySamples) count++
    }

    fun write(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) {
            "Invalid slice offset=$offset length=$length size=${samples.size}"
        }
        var i = offset
        val end = offset + length
        while (i < end) {
            push(samples[i])
            i++
        }
    }

    /** Returns retained PCM oldest -> newest. Allocates only here, never during capture. */
    fun snapshot(): ShortArray {
        if (count == 0) return ShortArray(0)
        val out = ShortArray(count)
        var start = writeIndex - count
        if (start < 0) start += capacitySamples
        val firstChunk = min(count, capacitySamples - start)
        System.arraycopy(buffer, start, out, 0, firstChunk)
        if (firstChunk < count) {
            System.arraycopy(buffer, 0, out, firstChunk, count - firstChunk)
        }
        return out
    }

    fun clear() {
        writeIndex = 0
        count = 0
    }
}

// ---------------------------------------------------------------------------
// DSP front-end: Hann-windowed radix-2 FFT -> 16-band log-mel -> RMS/flatness
// ---------------------------------------------------------------------------

/**
 * Reusable output of [WakeAcousticFeatureExtractor]. The extractor owns one
 * instance and overwrites it in place on every frame; callers must copy values
 * they intend to retain past the next [WakeAcousticFeatureExtractor.extract].
 */
class WakeAcousticFrame internal constructor() {
    val logMelEnergies: FloatArray = FloatArray(WAKE_MEL_BANDS)

    var rms: Float = 0f
        internal set
    var rmsDb: Float = -120f
        internal set
    var spectralFlatness: Float = 0f
        internal set
    var frameIndex: Long = 0L
        internal set

    fun copyLogMel(): FloatArray = logMelEnergies.copyOf()

    fun copyLogMelInto(destination: FloatArray, offset: Int = 0) {
        require(offset >= 0 && offset + WAKE_MEL_BANDS <= destination.size) {
            "Destination too small for $WAKE_MEL_BANDS mel bands at offset $offset"
        }
        System.arraycopy(logMelEnergies, 0, destination, offset, WAKE_MEL_BANDS)
    }
}

/**
 * Zero-per-frame-allocation acoustic feature extractor:
 *  - 16 kHz mono input, 25 ms Hann window (400 samples), 10 ms hop (160 samples)
 *  - 512-point radix-2 FFT (zero-padded), 257-bin power spectrum
 *  - 16 triangular mel filterbank energies in natural log domain
 *  - normalized RMS energy (linear + dBFS) and spectral flatness (Wiener entropy)
 *
 * All FFT, power, filterbank, window and scratch buffers are preallocated in
 * the constructor. [extract] performs no allocations and returns the same
 * [WakeAcousticFrame] instance every call.
 */
class WakeAcousticFeatureExtractor(val sampleRate: Int = WAKE_SAMPLE_RATE) {
    init {
        require(sampleRate == WAKE_SAMPLE_RATE) {
            "WakeAcousticFeatureExtractor requires $WAKE_SAMPLE_RATE Hz, got $sampleRate"
        }
    }

    private val hannWindow = FloatArray(WAKE_WINDOW_SAMPLES) { n ->
        0.5f * (1f - cos(2.0 * PI * n / (WAKE_WINDOW_SAMPLES - 1)).toFloat())
    }
    private val bitReversal = IntArray(WAKE_FFT_SIZE)
    private val cosTable = FloatArray(WAKE_FFT_SIZE / 2)
    private val sinTable = FloatArray(WAKE_FFT_SIZE / 2)
    private val real = FloatArray(WAKE_FFT_SIZE)
    private val imag = FloatArray(WAKE_FFT_SIZE)
    private val power = FloatArray(WAKE_SPECTRUM_BINS)
    private val melWeights = FloatArray(WAKE_MEL_BANDS * WAKE_SPECTRUM_BINS)

    val frame: WakeAcousticFrame = WakeAcousticFrame()
    private var frameCounter = 0L

    init {
        val bits = Integer.numberOfTrailingZeros(WAKE_FFT_SIZE)
        for (i in 0 until WAKE_FFT_SIZE) {
            var reversed = 0
            for (b in 0 until bits) {
                if ((i shr b) and 1 == 1) reversed = reversed or (1 shl (bits - 1 - b))
            }
            bitReversal[i] = reversed
        }
        for (i in 0 until WAKE_FFT_SIZE / 2) {
            val angle = 2.0 * PI * i / WAKE_FFT_SIZE
            cosTable[i] = cos(angle).toFloat()
            sinTable[i] = sin(angle).toFloat()
        }
        buildMelFilterbank()
    }

    /**
     * Extracts features from the 400-sample window starting at [offset].
     * Requires `samples.size >= offset + 400`.
     *
     * The returned [WakeAcousticFrame] is a reusable view owned by this
     * extractor; do not retain it across calls.
     */
    fun extract(samples: ShortArray, offset: Int = 0): WakeAcousticFrame {
        require(offset >= 0 && offset + WAKE_WINDOW_SAMPLES <= samples.size) {
            "Need $WAKE_WINDOW_SAMPLES samples at offset $offset, got size ${samples.size}"
        }

        var sumSquares = 0f
        for (i in 0 until WAKE_WINDOW_SAMPLES) {
            val normalized = samples[offset + i] / 32768f
            sumSquares += normalized * normalized
            real[i] = normalized * hannWindow[i]
            imag[i] = 0f
        }
        for (i in WAKE_WINDOW_SAMPLES until WAKE_FFT_SIZE) {
            real[i] = 0f
            imag[i] = 0f
        }

        val rms = sqrt(sumSquares / WAKE_WINDOW_SAMPLES)
        val rmsDb = rmsToDb(rms)

        fft()

        for (bin in 0 until WAKE_SPECTRUM_BINS) {
            val re = real[bin]
            val im = imag[bin]
            power[bin] = re * re + im * im
        }

        var powerSum = 0f
        var logPowerSum = 0f
        for (bin in 1 until WAKE_SPECTRUM_BINS) {
            val p = power[bin]
            powerSum += p
            logPowerSum += ln(p + 1e-12f)
        }
        val binCount = WAKE_SPECTRUM_BINS - 1
        val arithmeticMean = powerSum / binCount
        val geometricMean = exp(logPowerSum / binCount)
        val flatness = if (arithmeticMean > 1e-12f) {
            (geometricMean / arithmeticMean).coerceIn(0f, 1f)
        } else {
            1f
        }

        for (band in 0 until WAKE_MEL_BANDS) {
            val weightBase = band * WAKE_SPECTRUM_BINS
            var energy = 0f
            for (bin in 0 until WAKE_SPECTRUM_BINS) {
                energy += power[bin] * melWeights[weightBase + bin]
            }
            frame.logMelEnergies[band] = ln(max(energy, 1e-10f))
        }

        frame.rms = rms
        frame.rmsDb = rmsDb
        frame.spectralFlatness = flatness
        frame.frameIndex = frameCounter++
        return frame
    }

    private fun fft() {
        val n = WAKE_FFT_SIZE
        for (i in 0 until n) {
            val j = bitReversal[i]
            if (j > i) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size shr 1
            val step = n / size
            var block = 0
            while (block < n) {
                var k = 0
                while (k < half) {
                    val twiddle = k * step
                    val c = cosTable[twiddle]
                    val s = sinTable[twiddle]
                    val a = block + k
                    val b = a + half
                    val tr = real[b] * c + imag[b] * s
                    val ti = -real[b] * s + imag[b] * c
                    real[b] = real[a] - tr
                    imag[b] = imag[a] - ti
                    real[a] += tr
                    imag[a] += ti
                    k++
                }
                block += size
            }
            size = size shl 1
        }
    }

    private fun buildMelFilterbank() {
        val bandCount = WAKE_MEL_BANDS
        val lowMel = hzToMel(0.0)
        val highMel = hzToMel(sampleRate / 2.0)
        val centersHz = DoubleArray(bandCount + 2) { i ->
            val mel = lowMel + (highMel - lowMel) * (i + 1) / (bandCount + 1)
            melToHz(mel)
        }
        val binWidthHz = sampleRate.toDouble() / WAKE_FFT_SIZE
        for (band in 0 until bandCount) {
            val left = centersHz[band]
            val center = centersHz[band + 1]
            val right = centersHz[band + 2]
            val base = band * WAKE_SPECTRUM_BINS
            for (bin in 0 until WAKE_SPECTRUM_BINS) {
                val freq = bin * binWidthHz
                val weight = when {
                    freq <= left || freq >= right -> 0.0
                    freq <= center -> (freq - left) / (center - left)
                    else -> (right - freq) / (right - center)
                }
                melWeights[base + bin] = weight.toFloat()
            }
        }
    }

    companion object {
        const val SAMPLE_RATE: Int = WAKE_SAMPLE_RATE
        const val WINDOW_MS: Int = WAKE_WINDOW_MS
        const val HOP_MS: Int = WAKE_HOP_MS
        const val WINDOW_SAMPLES: Int = WAKE_WINDOW_SAMPLES
        const val HOP_SAMPLES: Int = WAKE_HOP_SAMPLES
        const val MEL_BANDS: Int = WAKE_MEL_BANDS
        const val FFT_SIZE: Int = WAKE_FFT_SIZE

        private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)

        private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

        /** Cheap non-allocating normalized RMS over [length] samples. */
        fun computeRms(
            samples: ShortArray,
            offset: Int = 0,
            length: Int = WAKE_WINDOW_SAMPLES,
        ): Float {
            require(offset >= 0 && length >= 1 && offset + length <= samples.size) {
                "Invalid RMS slice offset=$offset length=$length size=${samples.size}"
            }
            var sumSquares = 0f
            val end = offset + length
            var i = offset
            while (i < end) {
                val v = samples[i] / 32768f
                sumSquares += v * v
                i++
            }
            return sqrt(sumSquares / length)
        }

        fun rmsToDb(rms: Float): Float = 20f * log10(max(rms, 1e-6f))
    }
}

// ---------------------------------------------------------------------------
// Enrolled mel template + DTW scoring + neural posterior fusion
// ---------------------------------------------------------------------------

internal fun normalizeLogMelInto(source: FloatArray, destination: FloatArray, destinationOffset: Int): Float {
    var mean = 0f
    for (i in 0 until WAKE_MEL_BANDS) mean += source[i]
    mean /= WAKE_MEL_BANDS
    var sumSquares = 0f
    for (i in 0 until WAKE_MEL_BANDS) {
        val v = source[i] - mean
        destination[destinationOffset + i] = v
        sumSquares += v * v
    }
    val norm = sqrt(sumSquares)
    if (norm < NORM_EPSILON) {
        for (i in 0 until WAKE_MEL_BANDS) destination[destinationOffset + i] = 0f
        return 0f
    }
    val inv = 1f / norm
    for (i in 0 until WAKE_MEL_BANDS) destination[destinationOffset + i] *= inv
    return norm
}

/**
 * Enrolled wake phrase built from mean-subtracted, L2-normalized log-mel frames.
 * Immutable after construction and safe to share between spotters.
 */
class WakeTemplate internal constructor(
    val phrase: String,
    val frameCount: Int,
    /** Row-major `frameCount * 16` mean-subtracted L2-normalized log-mel frames. Treat as read-only. */
    val normalizedFrames: FloatArray,
    /** Original L2 norm of each frame before normalization; zero denotes a silent frame. */
    val norms: FloatArray,
) {
    init {
        require(phrase.isNotBlank()) { "Template phrase must not be blank" }
        require(frameCount in 1..MAX_FRAMES) { "Template frameCount=$frameCount outside 1..$MAX_FRAMES" }
        require(normalizedFrames.size == frameCount * WAKE_MEL_BANDS) {
            "normalizedFrames size ${normalizedFrames.size} does not match $frameCount frames"
        }
        require(norms.size == frameCount) { "norms size ${norms.size} does not match $frameCount frames" }
    }

    companion object {
        const val MAX_FRAMES: Int = MAX_TEMPLATE_FRAMES

        /** Enrolls a phrase directly from 16 kHz PCM (must contain at least one 25 ms frame). */
        fun fromPcm(phrase: String, pcm: ShortArray, sampleRate: Int = WAKE_SAMPLE_RATE): WakeTemplate {
            require(phrase.isNotBlank()) { "Template phrase must not be blank" }
            require(sampleRate == WAKE_SAMPLE_RATE) {
                "Wake templates require $WAKE_SAMPLE_RATE Hz PCM, got $sampleRate"
            }
            require(pcm.size >= WAKE_WINDOW_SAMPLES) {
                "Need at least $WAKE_WINDOW_SAMPLES samples to enroll, got ${pcm.size}"
            }
            val extractor = WakeAcousticFeatureExtractor()
            val totalFrames = (pcm.size - WAKE_WINDOW_SAMPLES) / WAKE_HOP_SAMPLES + 1
            val selectedCount = min(totalFrames, MAX_FRAMES)
            val values = FloatArray(selectedCount * WAKE_MEL_BANDS)
            val norms = FloatArray(selectedCount)
            for (k in 0 until selectedCount) {
                val sourceFrameIndex = if (totalFrames <= MAX_FRAMES) {
                    k
                } else {
                    ((k.toLong() * (totalFrames - 1)) / max(1, selectedCount - 1)).toInt()
                }
                val frame = extractor.extract(pcm, sourceFrameIndex * WAKE_HOP_SAMPLES)
                norms[k] = normalizeLogMelInto(
                    frame.logMelEnergies,
                    values,
                    k * WAKE_MEL_BANDS,
                )
            }
            return WakeTemplate(phrase.trim(), selectedCount, values, norms)
        }

        /** Enrolls a phrase from already-computed log-mel frames (e.g. offline ONNX export). */
        fun fromLogMelFrames(phrase: String, logMelFrames: List<FloatArray>): WakeTemplate {
            require(phrase.isNotBlank()) { "Template phrase must not be blank" }
            require(logMelFrames.isNotEmpty()) { "At least one log-mel frame is required" }
            logMelFrames.forEach { require(it.size >= WAKE_MEL_BANDS) { "Each frame needs $WAKE_MEL_BANDS bands" } }
            val selectedCount = min(logMelFrames.size, MAX_FRAMES)
            val values = FloatArray(selectedCount * WAKE_MEL_BANDS)
            val norms = FloatArray(selectedCount)
            for (k in 0 until selectedCount) {
                val sourceFrameIndex = if (logMelFrames.size <= MAX_FRAMES) {
                    k
                } else {
                    ((k.toLong() * (logMelFrames.size - 1)) / max(1, selectedCount - 1)).toInt()
                }
                norms[k] = normalizeLogMelInto(
                    logMelFrames[sourceFrameIndex],
                    values,
                    k * WAKE_MEL_BANDS,
                )
            }
            return WakeTemplate(phrase.trim(), selectedCount, values, norms)
        }
    }
}

/**
 * Pluggable ONNX / NPU wake-word posterior head. Implementations must return a
 * score in `[0, 1]` and must not retain [frame] or its arrays after returning.
 * The scorer fuses this posterior with DTW template similarity.
 */
fun interface WakeNeuralScorer {
    fun scoreFrame(frame: WakeAcousticFrame): Float
}

data class WakeScorerConfig(
    val sensitivity: Float = 0.7f,
    val consecutiveFrames: Int = 3,
    val cooldownMs: Long = 1_500L,
    val snrMarginDb: Float = 8f,
    val dtwWeight: Float = 0.65f,
    val neuralWeight: Float = 0.35f,
    val initialNoiseFloorDb: Float = -60f,
    val floorMinDb: Float = -80f,
    val floorMaxDb: Float = -20f,
    val noiseFloorRiseAlpha: Float = 0.02f,
    val noiseFloorFallAlpha: Float = 0.25f,
    val minThreshold: Float = 0.86f,
    val maxThreshold: Float = 0.995f,
    val vadGateMarginDb: Float = 3f,
) {
    init {
        require(sensitivity in 0f..1f) { "sensitivity must be in 0..1, got $sensitivity" }
        require(consecutiveFrames >= 1) { "consecutiveFrames must be >= 1" }
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0" }
        require(snrMarginDb >= 0f) { "snrMarginDb must be >= 0" }
        require(dtwWeight >= 0f && neuralWeight >= 0f && dtwWeight + neuralWeight > 0f) {
            "At least one positive fusion weight is required"
        }
        require(floorMinDb < floorMaxDb) { "floorMinDb must be < floorMaxDb" }
        require(initialNoiseFloorDb in floorMinDb..floorMaxDb) {
            "initialNoiseFloorDb must be within [$floorMinDb, $floorMaxDb]"
        }
        require(noiseFloorRiseAlpha in 0f..1f && noiseFloorFallAlpha in 0f..1f) {
            "Noise floor alphas must be in 0..1"
        }
        require(minThreshold in 0f..1f && maxThreshold in 0f..1f && minThreshold < maxThreshold) {
            "Thresholds must satisfy 0 <= minThreshold < maxThreshold <= 1"
        }
    }
}

data class WakeScore(
    val dtwScore: Float,
    val neuralScore: Float,
    val fusedScore: Float,
    val threshold: Float,
    val bestPhrase: String?,
    val consecutiveAboveThreshold: Int,
    val snrDb: Float,
    val noiseFloorDb: Float,
    val triggered: Boolean,
    val rejection: WakeRejection,
)

/**
 * DTW cosine-similarity matcher + neural posterior fusion + false-trigger guard.
 *
 * Scoring works over a sliding history of the latest [MAX_HISTORY_FRAMES] frames.
 * Subsequence DTW aligns every enrolled template anywhere inside the recent
 * window with free start and free end, so a completed phrase stays above
 * threshold for several consecutive 10 ms hops and can satisfy the 3-frame
 * sustain rule even when the user immediately continues with a command.
 *
 * False-trigger guard, checked before emitting a trigger:
 *  1. Self-echo suppression while NeuTTS is speaking (also clears history).
 *  2. >= [WakeScorerConfig.consecutiveFrames] consecutive frames above threshold.
 *  3. SNR of the current frame >= [WakeScorerConfig.snrMarginDb] above the
 *     adaptive ambient noise floor.
 *  4. Refractory cooldown of [WakeScorerConfig.cooldownMs] after a trigger.
 */
class WakeWordScorer(
    val config: WakeScorerConfig = WakeScorerConfig(),
    val neuralScorer: WakeNeuralScorer? = null,
) {
    private val templates = LinkedHashMap<String, WakeTemplate>()
    private val history = FloatArray(MAX_HISTORY_FRAMES * WAKE_MEL_BANDS)
    private val historyNorms = FloatArray(MAX_HISTORY_FRAMES)
    private val historyRmsDb = FloatArray(MAX_HISTORY_FRAMES)
    private val windowIndices = IntArray(MAX_HISTORY_FRAMES)
    private val localCost = FloatArray(MAX_TEMPLATE_FRAMES * MAX_HISTORY_FRAMES)
    private val dtwCost = FloatArray(MAX_TEMPLATE_FRAMES * MAX_TEMPLATE_FRAMES)
    private val dtwPathLength = IntArray(MAX_TEMPLATE_FRAMES * MAX_TEMPLATE_FRAMES)
    private val normalizeScratch = FloatArray(WAKE_MEL_BANDS)

    private var historyWritePos = 0
    private var historyCount = 0
    private var consecutiveAbove = 0
    private var lastTriggerTimestampMs = -1L
    private var lastBestDtw = 0f
    private var lastBestPhrase: String? = null

    var sensitivity: Float = config.sensitivity.coerceIn(0f, 1f)
        private set
    var currentThreshold: Float = thresholdForSensitivity(sensitivity)
        private set
    var noiseFloorDb: Float = config.initialNoiseFloorDb
        private set
    var triggerCount: Int = 0
        private set
    var lastRejection: WakeRejection = WakeRejection.NONE
        private set

    val phrases: List<String> get() = templates.values.map { it.phrase }
    val templateCount: Int get() = templates.size
    val consecutiveFramesAboveThreshold: Int get() = consecutiveAbove

    @Synchronized
    fun thresholdForSensitivity(sensitivity: Float): Float {
        val s = sensitivity.coerceIn(0f, 1f)
        val range = config.maxThreshold - config.minThreshold
        return (config.maxThreshold - range * s).coerceIn(0f, 1f)
    }

    @Synchronized
    fun setSensitivity(value: Float) {
        sensitivity = value.coerceIn(0f, 1f)
        currentThreshold = thresholdForSensitivity(sensitivity)
    }

    @Synchronized
    fun enrollPhrase(phrase: String, template: WakeTemplate) {
        val key = BuiltInWakePhrases.canonicalPhrase(phrase)
        require(key.isNotEmpty()) { "Phrase must not be blank" }
        templates[key] = template
    }

    @Synchronized
    fun enrollFromPcm(phrase: String, pcm: ShortArray, sampleRate: Int = WAKE_SAMPLE_RATE): Boolean {
        if (phrase.isBlank() || sampleRate != WAKE_SAMPLE_RATE) return false
        if (pcm.size < WAKE_WINDOW_SAMPLES) return false
        return runCatching {
            enrollPhrase(phrase, WakeTemplate.fromPcm(phrase, pcm, sampleRate))
        }.isSuccess
    }

    @Synchronized
    fun removePhrase(phrase: String): Boolean {
        val key = BuiltInWakePhrases.canonicalPhrase(phrase)
        return templates.remove(key) != null
    }

    @Synchronized
    fun hasPhrase(phrase: String): Boolean = templates.containsKey(BuiltInWakePhrases.canonicalPhrase(phrase))

    @Synchronized
    fun clearTemplates() {
        templates.clear()
    }

    /** Clears rolling history and sustain counter, keeping cooldown/floor/templates. */
    @Synchronized
    fun resetHistory() {
        historyWritePos = 0
        historyCount = 0
        consecutiveAbove = 0
        lastRejection = WakeRejection.NONE
    }

    /** Full reset of runtime detector state (templates are preserved). */
    @Synchronized
    fun reset() {
        resetHistory()
        noiseFloorDb = config.initialNoiseFloorDb
        lastTriggerTimestampMs = -1L
        triggerCount = 0
        lastBestDtw = 0f
        lastBestPhrase = null
        lastRejection = WakeRejection.NONE
    }

    @Synchronized
    fun isInCooldown(timestampMs: Long): Boolean {
        return lastTriggerTimestampMs >= 0L &&
            timestampMs - lastTriggerTimestampMs < config.cooldownMs
    }

    @Synchronized
    fun cooldownRemainingMs(timestampMs: Long): Int {
        if (!isInCooldown(timestampMs)) return 0
        val remaining = config.cooldownMs - (timestampMs - lastTriggerTimestampMs)
        return remaining.coerceAtLeast(0L).toInt()
    }

    /** Arms the cooldown after an external/manual trigger (e.g. push-to-talk). */
    @Synchronized
    fun markTrigger(timestampMs: Long) {
        lastTriggerTimestampMs = timestampMs
        triggerCount++
        consecutiveAbove = 0
    }

    /**
     * Evaluates one extracted acoustic frame. Returns a [WakeScore] describing
     * current DTW/neural fusion plus whether this frame committed a trigger.
     */
    @Synchronized
    fun evaluate(
        frame: WakeAcousticFrame,
        timestampMs: Long,
        assistantSpeaking: Boolean = false,
    ): WakeScore {
        if (assistantSpeaking) {
            // Self-echo suppression: never score NeuTTS output and discard stale echo frames.
            resetHistory()
            lastRejection = WakeRejection.TTS_ACTIVE
            val snr = frame.rmsDb - noiseFloorDb
            return WakeScore(
                dtwScore = 0f,
                neuralScore = 0f,
                fusedScore = 0f,
                threshold = currentThreshold,
                bestPhrase = null,
                consecutiveAboveThreshold = 0,
                snrDb = snr,
                noiseFloorDb = noiseFloorDb,
                triggered = false,
                rejection = WakeRejection.TTS_ACTIVE,
            )
        }

        updateNoiseFloor(frame.rmsDb)
        pushHistoryFrame(frame.logMelEnergies, frame.rmsDb)
        val snrDb = recentWindowSnrDb()

        val dtwScore = scoreTemplates()
        val neuralScore = neuralScorer?.scoreFrame(frame)?.coerceIn(0f, 1f) ?: 0f
        val fusedScore = fuse(dtwScore, neuralScore)
        val threshold = currentThreshold

        if (fusedScore >= threshold) {
            consecutiveAbove++
        } else {
            consecutiveAbove = 0
        }

        var triggered = false
        var rejection: WakeRejection
        when {
            consecutiveAbove == 0 -> rejection = WakeRejection.BELOW_THRESHOLD
            consecutiveAbove < config.consecutiveFrames -> rejection = WakeRejection.NOT_SUSTAINED
            snrDb < config.snrMarginDb -> {
                rejection = WakeRejection.LOW_SNR
                consecutiveAbove = 0
            }
            isInCooldown(timestampMs) -> {
                rejection = WakeRejection.COOLDOWN
                // Discard candidate/echo frames so the same phrase cannot
                // re-trigger the instant the refractory window expires.
                resetHistory()
            }
            else -> {
                triggered = true
                rejection = WakeRejection.NONE
                lastTriggerTimestampMs = timestampMs
                triggerCount++
                // Clear the matched phrase from rolling history so tail frames
                // cannot re-trigger after the cooldown expires.
                resetHistory()
            }
        }
        lastRejection = rejection

        return WakeScore(
            dtwScore = dtwScore,
            neuralScore = neuralScore,
            fusedScore = fusedScore,
            threshold = threshold,
            bestPhrase = lastBestPhrase,
            consecutiveAboveThreshold = if (triggered) config.consecutiveFrames else consecutiveAbove,
            snrDb = snrDb,
            noiseFloorDb = noiseFloorDb,
            triggered = triggered,
            rejection = rejection,
        )
    }

    /**
     * VAD-gated / standby frame path: no FFT or scoring was performed. Updates
     * the ambient noise floor (unless TTS is speaking), pushes a silent
     * history frame so DTW timing stays aligned, and resets sustain counting.
     */
    @Synchronized
    fun skipFrame(
        rms: Float,
        timestampMs: Long,
        assistantSpeaking: Boolean = false,
        gateClosed: Boolean = true,
    ): WakeScore {
        val rmsDb = WakeAcousticFeatureExtractor.rmsToDb(rms)
        if (assistantSpeaking) {
            resetHistory()
            lastRejection = WakeRejection.TTS_ACTIVE
            return WakeScore(
                dtwScore = 0f,
                neuralScore = 0f,
                fusedScore = 0f,
                threshold = currentThreshold,
                bestPhrase = null,
                consecutiveAboveThreshold = 0,
                snrDb = rmsDb - noiseFloorDb,
                noiseFloorDb = noiseFloorDb,
                triggered = false,
                rejection = WakeRejection.TTS_ACTIVE,
            )
        }
        updateNoiseFloor(rmsDb)
        pushSilentHistoryFrame(rmsDb)
        consecutiveAbove = 0
        lastBestDtw = 0f
        lastBestPhrase = null
        val rejection = if (gateClosed) WakeRejection.GATE_CLOSED else WakeRejection.STANDBY
        lastRejection = rejection
        return WakeScore(
            dtwScore = 0f,
            neuralScore = 0f,
            fusedScore = 0f,
            threshold = currentThreshold,
            bestPhrase = null,
            consecutiveAboveThreshold = 0,
            snrDb = rmsDb - noiseFloorDb,
            noiseFloorDb = noiseFloorDb,
            triggered = false,
            rejection = rejection,
        )
    }

    private fun updateNoiseFloor(rmsDb: Float) {
        val alpha = if (rmsDb < noiseFloorDb) config.noiseFloorFallAlpha else config.noiseFloorRiseAlpha
        noiseFloorDb = (noiseFloorDb + (rmsDb - noiseFloorDb) * alpha)
            .coerceIn(config.floorMinDb, config.floorMaxDb)
    }

    private fun pushHistoryFrame(logMel: FloatArray, rmsDb: Float) {
        val norm = normalizeLogMelInto(logMel, normalizeScratch, 0)
        val base = historyWritePos * WAKE_MEL_BANDS
        System.arraycopy(normalizeScratch, 0, history, base, WAKE_MEL_BANDS)
        historyNorms[historyWritePos] = norm
        historyRmsDb[historyWritePos] = rmsDb
        historyWritePos++
        if (historyWritePos == MAX_HISTORY_FRAMES) historyWritePos = 0
        if (historyCount < MAX_HISTORY_FRAMES) historyCount++
    }

    private fun pushSilentHistoryFrame(rmsDb: Float) {
        val base = historyWritePos * WAKE_MEL_BANDS
        for (i in 0 until WAKE_MEL_BANDS) history[base + i] = 0f
        historyNorms[historyWritePos] = 0f
        historyRmsDb[historyWritePos] = rmsDb
        historyWritePos++
        if (historyWritePos == MAX_HISTORY_FRAMES) historyWritePos = 0
        if (historyCount < MAX_HISTORY_FRAMES) historyCount++
    }

    /**
     * Peak frame energy over the recent ~300 ms window relative to the
     * adaptive ambient noise floor. Using a short window lets a wake phrase
     * with a silent tail still pass the +8 dB SNR guard while rejecting
     * sustained low-level speech/noise that never clears the floor.
     */
    private fun recentWindowSnrDb(): Float {
        if (historyCount == 0) return -120f
        val framesToScan = min(historyCount, RECENT_SNR_FRAMES)
        var peakDb = -120f
        var idx = historyWritePos - 1
        var scanned = 0
        while (scanned < framesToScan) {
            if (idx < 0) idx = MAX_HISTORY_FRAMES - 1
            val db = historyRmsDb[idx]
            if (db > peakDb) peakDb = db
            idx--
            scanned++
        }
        return peakDb - noiseFloorDb
    }

    private fun scoreTemplates(): Float {
        var bestScore = 0f
        var bestPhrase: String? = null
        var bestFrames = 0
        for (template in templates.values) {
            if (historyCount < template.frameCount) continue
            val score = dtwSimilarity(template)
            val clearlyBetter = score > bestScore + PHRASE_TIE_TOLERANCE
            val tieButLonger = abs(score - bestScore) <= PHRASE_TIE_TOLERANCE &&
                template.frameCount > bestFrames && score > 0f
            if (clearlyBetter || tieButLonger) {
                bestScore = score
                bestPhrase = template.phrase
                bestFrames = template.frameCount
            }
        }
        lastBestDtw = bestScore
        lastBestPhrase = bestPhrase
        return bestScore
    }

    private fun dtwSimilarity(template: WakeTemplate): Float {
        val templateFrames = template.frameCount
        if (historyCount < templateFrames) return 0f
        val maxWindow = (templateFrames + DTW_EXTRA_FRAMES).coerceAtMost(MAX_HISTORY_FRAMES)
        val windowCount = min(historyCount, maxWindow)
        if (windowCount < templateFrames) return 0f

        var start = historyWritePos - windowCount
        if (start < 0) start += MAX_HISTORY_FRAMES
        for (j in 0 until windowCount) {
            var idx = start + j
            if (idx >= MAX_HISTORY_FRAMES) idx -= MAX_HISTORY_FRAMES
            windowIndices[j] = idx
        }

        val stride = MAX_HISTORY_FRAMES
        val templateValues = template.normalizedFrames
        val templateNorms = template.norms

        // Local cosine costs (1 - cosine similarity) into preallocated scratch.
        for (i in 0 until templateFrames) {
            val tBase = i * WAKE_MEL_BANDS
            val tNorm = templateNorms[i]
            val rowBase = i * stride
            for (j in 0 until windowCount) {
                val hSlot = windowIndices[j]
                val hNorm = historyNorms[hSlot]
                val similarity: Float = when {
                    tNorm < NORM_EPSILON && hNorm < NORM_EPSILON -> 1f
                    tNorm < NORM_EPSILON || hNorm < NORM_EPSILON -> 0f
                    else -> {
                        val hBase = hSlot * WAKE_MEL_BANDS
                        var dot = 0f
                        for (b in 0 until WAKE_MEL_BANDS) {
                            dot += templateValues[tBase + b] * history[hBase + b]
                        }
                        dot.coerceIn(0f, 1f)
                    }
                }
                localCost[rowBase + j] = 1f - similarity
            }
        }

        // Sliding-window banded DTW: align the full template against every
        // contiguous T-frame subwindow of the recent history with an anchored
        // start/end and a Sakoe-Chiba band. Anchoring prevents a template from
        // collapsing onto a single convenient frame, while scanning offsets
        // keeps a completed phrase scoring high for several consecutive hops.
        val band = max(2, templateFrames / 8)
        val dpStride = MAX_TEMPLATE_FRAMES
        val offsetCount = windowCount - templateFrames + 1
        var minAverageCost = Float.POSITIVE_INFINITY
        for (offset in 0 until offsetCount) {
            var valid = true
            for (i in 0 until templateFrames) {
                val rowBase = i * dpStride
                val localRowBase = i * stride
                val jMin = max(0, i - band)
                val jMax = min(templateFrames - 1, i + band)
                for (j in jMin..jMax) {
                    val local = localCost[localRowBase + offset + j]
                    if (i == 0 && j == 0) {
                        dtwCost[rowBase + j] = local
                        dtwPathLength[rowBase + j] = 1
                        continue
                    }
                    var bestCost = Float.POSITIVE_INFINITY
                    var bestLen = 0
                    if (i > 0 && abs((i - 1) - j) <= band) {
                        val c = dtwCost[(i - 1) * dpStride + j]
                        if (c < bestCost) {
                            bestCost = c
                            bestLen = dtwPathLength[(i - 1) * dpStride + j]
                        }
                    }
                    if (j > 0 && abs(i - (j - 1)) <= band) {
                        val c = dtwCost[rowBase + j - 1]
                        if (c < bestCost) {
                            bestCost = c
                            bestLen = dtwPathLength[rowBase + j - 1]
                        }
                    }
                    if (i > 0 && j > 0 && abs((i - 1) - (j - 1)) <= band) {
                        val c = dtwCost[(i - 1) * dpStride + j - 1]
                        if (c <= bestCost) {
                            bestCost = c
                            bestLen = dtwPathLength[(i - 1) * dpStride + j - 1]
                        }
                    }
                    if (bestCost == Float.POSITIVE_INFINITY) {
                        valid = false
                        break
                    }
                    dtwCost[rowBase + j] = bestCost + local
                    dtwPathLength[rowBase + j] = bestLen + 1
                }
                if (!valid) break
            }
            if (!valid) continue
            val endIndex = (templateFrames - 1) * dpStride + (templateFrames - 1)
            val length = dtwPathLength[endIndex]
            if (length <= 0) continue
            val avg = dtwCost[endIndex] / length
            if (avg < minAverageCost) minAverageCost = avg
        }
        if (minAverageCost == Float.POSITIVE_INFINITY) return 0f
        return (1f - minAverageCost).coerceIn(0f, 1f)
    }

    private fun fuse(dtwScore: Float, neuralScore: Float): Float {
        val hasTemplates = templates.isNotEmpty()
        val hasNeural = neuralScorer != null
        val fused = when {
            hasTemplates && hasNeural -> {
                val total = config.dtwWeight + config.neuralWeight
                (dtwScore * config.dtwWeight + neuralScore * config.neuralWeight) / total
            }
            hasTemplates -> dtwScore
            hasNeural -> neuralScore
            else -> 0f
        }
        return fused.coerceIn(0f, 1f)
    }
}

// ---------------------------------------------------------------------------
// Deterministic built-in template synthesis + built-in phrases
// ---------------------------------------------------------------------------

/**
 * Pure-Kotlin deterministic formant/noise synthesiser used to bootstrap
 * built-in wake templates before a user enrolls their own voice. It produces
 * short vowel formants, sonorant tones and consonant noise bursts at 16 kHz.
 */
object WakePhraseSynthesizer {
    private const val SEGMENT_MS = 55
    private const val SPACE_MS = 35
    private const val LEAD_MS = 20
    private const val TAIL_MS = 30

    fun synthesize(phrase: String, sampleRate: Int = WAKE_SAMPLE_RATE): ShortArray {
        require(sampleRate == WAKE_SAMPLE_RATE) { "Only 16 kHz synthesis is supported, got $sampleRate" }
        val text = phrase.trim().lowercase()
        require(text.isNotEmpty()) { "Phrase must not be blank" }

        var totalMs = LEAD_MS + TAIL_MS
        for (ch in text) {
            totalMs += if (ch.isWhitespace()) SPACE_MS else SEGMENT_MS
        }
        val out = ShortArray(totalMs * sampleRate / 1000)
        var cursor = LEAD_MS * sampleRate / 1000
        val segmentSamples = SEGMENT_MS * sampleRate / 1000
        val spaceSamples = SPACE_MS * sampleRate / 1000

        for (ch in text) {
            if (ch.isWhitespace()) {
                cursor += spaceSamples
                continue
            }
            if (!ch.isLetter()) continue
            if (cursor + segmentSamples > out.size) break
            when {
                ch in "aeiouy" -> synthesizeVowel(out, cursor, segmentSamples, ch, sampleRate)
                ch in "rlmnw" -> synthesizeSonorant(out, cursor, segmentSamples, ch, sampleRate)
                else -> synthesizeConsonant(out, cursor, segmentSamples, ch)
            }
            cursor += segmentSamples
        }
        return out
    }

    private fun synthesizeVowel(out: ShortArray, start: Int, count: Int, ch: Char, sampleRate: Int) {
        val (f1, f2) = when (ch) {
            'a' -> 730f to 1090f
            'e' -> 530f to 1840f
            'i' -> 270f to 2290f
            'o' -> 570f to 840f
            'u' -> 300f to 870f
            else -> 320f to 2000f // y
        }
        val f0 = 128f + (ch.code % 7) * 4f
        val fade = (0.008f * sampleRate).toInt().coerceAtLeast(1)
        val twoPi = 2.0 * PI
        for (n in 0 until count) {
            val t = n / sampleRate.toFloat()
            var acc = 0f
            for (h in 1..18) {
                val freq = h * f0
                if (freq > 7200f) break
                val gain = formantGain(freq, f1, f2)
                if (gain < 0.004f) continue
                acc += (gain / h) * sin(twoPi * freq * t).toFloat()
            }
            val env = envelope(n, count, fade)
            setSample(out, start + n, acc * 0.24f * env)
        }
    }

    private fun synthesizeSonorant(out: ShortArray, start: Int, count: Int, ch: Char, sampleRate: Int) {
        val (f1, f2) = when (ch) {
            'r' -> 480f to 1350f
            'l' -> 360f to 1300f
            'm' -> 280f to 1000f
            'n' -> 300f to 1500f
            else -> 320f to 760f // w
        }
        val f0 = 118f + (ch.code % 5) * 3f
        val fade = (0.010f * sampleRate).toInt().coerceAtLeast(1)
        val twoPi = 2.0 * PI
        for (n in 0 until count) {
            val t = n / sampleRate.toFloat()
            var acc = 0f
            for (h in 1..12) {
                val freq = h * f0
                if (freq > 6000f) break
                val gain = formantGain(freq, f1, f2)
                acc += (gain / h) * sin(twoPi * freq * t).toFloat()
            }
            val env = envelope(n, count, fade)
            setSample(out, start + n, acc * 0.16f * env)
        }
    }

    private fun synthesizeConsonant(out: ShortArray, start: Int, count: Int, ch: Char) {
        var seed = ch.code * 2654435761.toInt() + 0x9E3779B9.toInt()
        val fade = (0.006f * WAKE_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val highpass = ch in "sftkscxzh"
        var previous = 0f
        for (n in 0 until count) {
            seed = seed * 1664525 + 1013904223
            val raw = ((seed ushr 16) and 0x7FFF) / 16384f - 1f
            val shape = if (highpass) raw - previous else raw * 0.85f
            previous = raw
            val env = envelope(n, count, fade)
            setSample(out, start + n, shape * 0.17f * env)
        }
    }

    private fun formantGain(freq: Float, f1: Float, f2: Float): Float {
        val g1 = 1f / (1f + ((freq - f1) / 85f) * ((freq - f1) / 85f))
        val g2 = 0.65f / (1f + ((freq - f2) / 120f) * ((freq - f2) / 120f))
        val g3 = 0.20f / (1f + ((freq - 2600f) / 220f) * ((freq - 2600f) / 220f))
        return g1 + g2 + g3
    }

    private fun envelope(index: Int, count: Int, fade: Int): Float {
        val attack = min(index, fade).toFloat() / fade
        val release = min(count - index, fade).toFloat() / fade
        return min(attack, release).coerceIn(0f, 1f)
    }

    private fun setSample(out: ShortArray, index: Int, value: Float) {
        val clamped = value.coerceIn(-1f, 1f)
        out[index] = (clamped * 32767f).toInt().toShort()
    }
}

object BuiltInWakePhrases {
    val DEFAULT_PHRASES: List<String> = listOf("Hey Aura", "Okay Aura", "Aura")

    private val whitespace = Regex("\\s+")
    private val templateCache = HashMap<String, WakeTemplate>()

    fun canonicalPhrase(phrase: String): String = phrase.trim().lowercase().replace(whitespace, " ")

    fun isBuiltIn(phrase: String): Boolean {
        val key = canonicalPhrase(phrase)
        return DEFAULT_PHRASES.any { canonicalPhrase(it) == key }
    }

    @Synchronized
    fun templateFor(phrase: String): WakeTemplate {
        val key = canonicalPhrase(phrase)
        require(key.isNotEmpty()) { "Phrase must not be blank" }
        templateCache[key]?.let { return it }
        val display = DEFAULT_PHRASES.firstOrNull { canonicalPhrase(it) == key } ?: phrase.trim()
        val pcm = WakePhraseSynthesizer.synthesize(display)
        val template = WakeTemplate.fromPcm(display, pcm)
        templateCache[key] = template
        return template
    }
}

// ---------------------------------------------------------------------------
// Detection event, state and telemetry models
// ---------------------------------------------------------------------------

data class WakeDetectionEvent(
    val phrase: String,
    val timestampMs: Long,
    val fusedScore: Float,
    val dtwScore: Float,
    val neuralScore: Float,
    val snrDb: Float,
    val consecutiveFrames: Int,
    val powerTier: WakeWordPowerTier,
    /** Retained 16 kHz mono PCM including the wake phrase for seamless STT handoff. */
    val preWakePcm: ShortArray,
    val preWakeSampleRate: Int,
    val preWakeDurationMs: Int,
    val manualPush: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WakeDetectionEvent) return false
        return phrase == other.phrase &&
            timestampMs == other.timestampMs &&
            fusedScore == other.fusedScore &&
            dtwScore == other.dtwScore &&
            neuralScore == other.neuralScore &&
            snrDb == other.snrDb &&
            consecutiveFrames == other.consecutiveFrames &&
            powerTier == other.powerTier &&
            preWakePcm.contentEquals(other.preWakePcm) &&
            preWakeSampleRate == other.preWakeSampleRate &&
            preWakeDurationMs == other.preWakeDurationMs &&
            manualPush == other.manualPush
    }

    override fun hashCode(): Int {
        var result = phrase.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + fusedScore.hashCode()
        result = 31 * result + dtwScore.hashCode()
        result = 31 * result + neuralScore.hashCode()
        result = 31 * result + snrDb.hashCode()
        result = 31 * result + consecutiveFrames
        result = 31 * result + powerTier.hashCode()
        result = 31 * result + preWakePcm.contentHashCode()
        result = 31 * result + preWakeSampleRate
        result = 31 * result + preWakeDurationMs
        result = 31 * result + manualPush.hashCode()
        return result
    }
}

data class WakeWordState(
    val status: WakeWordStatus = WakeWordStatus.IDLE,
    val powerTier: WakeWordPowerTier = WakeWordPowerTier.LOW_POWER_VAD_GATED,
    val sensitivity: Float = 0.7f,
    val threshold: Float = 0.9005f,
    val phrases: List<String> = emptyList(),
    val customPhrases: List<String> = emptyList(),
    val lastDetectionPhrase: String? = null,
    val lastDetectionTimestampMs: Long? = null,
)

data class WakeWordTelemetry(
    val totalFrames: Long = 0L,
    val activeFrames: Long = 0L,
    val vadGatedFrames: Long = 0L,
    val triggerCount: Int = 0,
    val falseAlarmCount: Int = 0,
    val rejectedTtsFrames: Long = 0L,
    val rejectedCooldownFrames: Long = 0L,
    val rejectedLowSnrFrames: Long = 0L,
    val rejectedSmoothingFrames: Long = 0L,
    val rejectedBelowThresholdFrames: Long = 0L,
    val lastTriggerTimestampMs: Long? = null,
    val lastTriggerPhrase: String? = null,
    val lastFalseAlarmTimestampMs: Long? = null,
    val lastSnrDb: Float = 0f,
    val noiseFloorDb: Float = -60f,
    val lastFusedScore: Float = 0f,
    val lastDtwScore: Float = 0f,
    val lastNeuralScore: Float = 0f,
    val lastThreshold: Float = 0f,
    val lastRejection: WakeRejection = WakeRejection.NONE,
)

data class WakeWordSpotterConfig(
    val sampleRate: Int = WAKE_SAMPLE_RATE,
    val sensitivity: Float = 0.7f,
    val powerTier: WakeWordPowerTier = WakeWordPowerTier.LOW_POWER_VAD_GATED,
    val preWakeBufferMs: Int = 1_200,
    val consecutiveFrames: Int = 3,
    val cooldownMs: Long = 1_500L,
    val snrMarginDb: Float = 8f,
    val dtwWeight: Float = 0.65f,
    val neuralWeight: Float = 0.35f,
    val vadGateMarginDb: Float = 3f,
    val registerBuiltInPhrases: Boolean = true,
) {
    init {
        require(sampleRate == WAKE_SAMPLE_RATE) {
            "WakeWordSpotter requires $WAKE_SAMPLE_RATE Hz PCM, got $sampleRate"
        }
        require(sensitivity in 0f..1f) { "sensitivity must be in 0..1, got $sensitivity" }
        require(preWakeBufferMs in 100..10_000) { "preWakeBufferMs=$preWakeBufferMs outside 100..10000" }
        require(consecutiveFrames >= 1) { "consecutiveFrames must be >= 1" }
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0" }
        require(snrMarginDb >= 0f) { "snrMarginDb must be >= 0" }
        require(dtwWeight >= 0f && neuralWeight >= 0f && dtwWeight + neuralWeight > 0f) {
            "At least one positive fusion weight is required"
        }
        require(vadGateMarginDb >= 0f) { "vadGateMarginDb must be >= 0" }
    }
}

// ---------------------------------------------------------------------------
// WakeWordSpotter: streaming PCM -> detections, state, events and telemetry
// ---------------------------------------------------------------------------

/**
 * Local "Hey Aura" wake-word spotter for XREAL Aura.
 *
 * Feed 16 kHz mono 16-bit PCM through [process] (or call [pushToTalk] for
 * physical-button wake). The spotter:
 *  - continuously retains the latest [WakeWordSpotterConfig.preWakeBufferMs]
 *    of audio in a ring buffer, delivered with every [WakeDetectionEvent] so
 *    "Hey Aura, open YouTube" reaches STT without a pause;
 *  - honours [WakeWordPowerTier] duty cycling;
 *  - suppresses triggers while NeuTTS is speaking (self-echo guard);
 *  - enforces sustained 3-frame threshold crossing, SNR margin and 1500 ms
 *    refractory cooldown;
 *  - publishes [state], [events] and false-trigger/trigger [telemetry].
 */
class WakeWordSpotter(
    val config: WakeWordSpotterConfig = WakeWordSpotterConfig(),
    neuralScorer: WakeNeuralScorer? = null,
    private val assistantSpeakingProvider: () -> Boolean = { false },
) : Closeable {

    private val lock = Any()
    private val scorer = WakeWordScorer(
        config = WakeScorerConfig(
            sensitivity = config.sensitivity,
            consecutiveFrames = config.consecutiveFrames,
            cooldownMs = config.cooldownMs,
            snrMarginDb = config.snrMarginDb,
            dtwWeight = config.dtwWeight,
            neuralWeight = config.neuralWeight,
            vadGateMarginDb = config.vadGateMarginDb,
        ),
        neuralScorer = neuralScorer,
    )
    private val extractor = WakeAcousticFeatureExtractor(config.sampleRate)
    private val ringBuffer = PreWakeAudioRingBuffer(config.sampleRate, config.preWakeBufferMs)
    private val window = ShortArray(WAKE_WINDOW_SAMPLES)
    private var windowFilled = 0
    private var absoluteSamples = 0L

    private var running = false
    private var powerTier = config.powerTier
    private val customPhraseMap = LinkedHashMap<String, String>()

    @Volatile
    private var assistantSpeakingOverride = false

    private val _state = MutableStateFlow(
        WakeWordState(
            status = WakeWordStatus.IDLE,
            powerTier = config.powerTier,
            sensitivity = config.sensitivity,
            threshold = scorer.currentThreshold,
        ),
    )
    val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<WakeDetectionEvent>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<WakeDetectionEvent> = _events.asSharedFlow()

    private var telemetryAccumulator = WakeWordTelemetry(
        noiseFloorDb = scorer.noiseFloorDb,
        lastThreshold = scorer.currentThreshold,
    )
    private val _telemetry = MutableStateFlow(telemetryAccumulator)
    val telemetry: StateFlow<WakeWordTelemetry> = _telemetry.asStateFlow()

    val currentThreshold: Float get() = scorer.currentThreshold
    val isRunning: Boolean get() = synchronized(lock) { running }
    val enrolledPhrases: List<String> get() = synchronized(lock) { scorer.phrases }

    init {
        if (config.registerBuiltInPhrases) {
            for (phrase in BuiltInWakePhrases.DEFAULT_PHRASES) {
                scorer.enrollPhrase(phrase, BuiltInWakePhrases.templateFor(phrase))
            }
        }
        publishStateSnapshot()
    }

    // --------------------------- lifecycle / config ---------------------------

    /** Starts listening. Idempotent; resets framing and pre-wake history when newly started. */
    fun start(timestampMs: Long? = null) {
        synchronized(lock) {
            if (running) return
            running = true
            resetFraming()
            scorer.resetHistory()
            ringBuffer.clear()
            absoluteSamples = timestampMs?.let { it * config.sampleRate / 1000 } ?: 0L
            publishStatus(desiredStatus(currentTimestampMs(), isAssistantSpeaking()))
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            resetFraming()
            publishStatus(WakeWordStatus.IDLE)
        }
    }

    override fun close() = stop()

    fun setPowerTier(tier: WakeWordPowerTier) {
        synchronized(lock) {
            if (powerTier == tier) return
            powerTier = tier
            resetFraming()
            scorer.resetHistory()
            publishStateSnapshot()
        }
    }

    fun setSensitivity(value: Float) {
        synchronized(lock) {
            scorer.setSensitivity(value.coerceIn(0f, 1f))
            publishStateSnapshot()
        }
    }

    /** Direct override for NeuTTS speaking state (OR'ed with the provider). */
    fun setAssistantSpeaking(speaking: Boolean) {
        synchronized(lock) {
            assistantSpeakingOverride = speaking
            if (speaking) scorer.resetHistory()
            if (running) {
                publishStatus(desiredStatus(currentTimestampMs(), isAssistantSpeaking()))
            }
        }
    }

    // --------------------------- phrase registration ---------------------------

    /**
     * Registers (or re-enrolls) a wake phrase from 16 kHz PCM. Returns false for
     * blank/short audio, unsupported sample rate or synthesis failure.
     */
    fun registerCustomWakePhrase(
        phrase: String,
        pcm: ShortArray,
        sampleRate: Int = WAKE_SAMPLE_RATE,
    ): Boolean {
        val trimmed = phrase.trim()
        if (trimmed.length < 2 || trimmed.none { it.isLetter() }) return false
        if (sampleRate != WAKE_SAMPLE_RATE) return false
        if (pcm.size < WAKE_WINDOW_SAMPLES + 2 * WAKE_HOP_SAMPLES) return false
        synchronized(lock) {
            val template = runCatching { WakeTemplate.fromPcm(trimmed, pcm, sampleRate) }.getOrNull()
                ?: return false
            scorer.enrollPhrase(trimmed, template)
            val key = BuiltInWakePhrases.canonicalPhrase(trimmed)
            if (!BuiltInWakePhrases.isBuiltIn(trimmed)) {
                customPhraseMap[key] = trimmed
            }
            publishStateSnapshot()
            return true
        }
    }

    /** Removes a custom phrase. Built-in phrases cannot be removed. */
    fun removeCustomWakePhrase(phrase: String): Boolean {
        if (BuiltInWakePhrases.isBuiltIn(phrase)) return false
        synchronized(lock) {
            val key = BuiltInWakePhrases.canonicalPhrase(phrase)
            val removed = scorer.removePhrase(phrase)
            customPhraseMap.remove(key)
            publishStateSnapshot()
            return removed
        }
    }

    // --------------------------- audio processing ---------------------------

    /**
     * Consumes 16 kHz mono PCM. Frames are scored every 10 ms hop and at most
     * one event is returned per call (the most recent trigger), also emitted on
     * [events]. Pass [timestampMs] to align the audio clock for cooldown tests
     * or external capture timestamps.
     */
    fun process(
        samples: ShortArray,
        offset: Int = 0,
        length: Int = samples.size - offset,
        timestampMs: Long? = null,
    ): WakeDetectionEvent? {
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) {
            "Invalid slice offset=$offset length=$length size=${samples.size}"
        }
        synchronized(lock) {
            if (!running) return null
            if (timestampMs != null) {
                absoluteSamples = timestampMs * config.sampleRate / 1000
            }
            if (powerTier == WakeWordPowerTier.PUSH_ONLY) {
                var i = offset
                val end = offset + length
                while (i < end) {
                    ringBuffer.push(samples[i])
                    i++
                }
                absoluteSamples += length
                return null
            }

            var lastEvent: WakeDetectionEvent? = null
            var i = offset
            val end = offset + length
            while (i < end) {
                val sample = samples[i++]
                ringBuffer.push(sample)
                window[windowFilled++] = sample
                absoluteSamples++
                if (windowFilled == WAKE_WINDOW_SAMPLES) {
                    val frameTimestampMs = absoluteSamples * 1000L / config.sampleRate
                    val event = processWindow(frameTimestampMs)
                    if (event != null) lastEvent = event
                    System.arraycopy(
                        window,
                        WAKE_HOP_SAMPLES,
                        window,
                        0,
                        WAKE_WINDOW_SAMPLES - WAKE_HOP_SAMPLES,
                    )
                    windowFilled = WAKE_WINDOW_SAMPLES - WAKE_HOP_SAMPLES
                }
            }
            return lastEvent
        }
    }

    /** Manual push-to-talk / physical button wake. Bypasses acoustic thresholds. */
    fun pushToTalk(timestampMs: Long? = null): WakeDetectionEvent? {
        synchronized(lock) {
            if (!running) return null
            val ts = timestampMs ?: currentTimestampMs()
            if (isAssistantSpeaking()) {
                publishStatus(WakeWordStatus.SUPPRESSED_TTS)
                val updated = telemetryAccumulator.copy(
                    rejectedTtsFrames = telemetryAccumulator.rejectedTtsFrames + 1,
                    lastRejection = WakeRejection.TTS_ACTIVE,
                )
                telemetryAccumulator = updated
                _telemetry.value = updated
                return null
            }
            scorer.markTrigger(ts)
            val pcmSnapshot = ringBuffer.snapshot()
            val event = WakeDetectionEvent(
                phrase = PUSH_TO_TALK_PHRASE,
                timestampMs = ts,
                fusedScore = 1f,
                dtwScore = 1f,
                neuralScore = 0f,
                snrDb = telemetryAccumulator.lastSnrDb,
                consecutiveFrames = 1,
                powerTier = powerTier,
                preWakePcm = pcmSnapshot,
                preWakeSampleRate = config.sampleRate,
                preWakeDurationMs = ringBuffer.durationMs,
                manualPush = true,
            )
            commitEvent(event)
            return event
        }
    }

    fun snapshotPreWakeAudio(): ShortArray = synchronized(lock) { ringBuffer.snapshot() }

    fun preWakeBufferSizeSamples(): Int = synchronized(lock) { ringBuffer.size }

    fun clearPreWakeBuffer() {
        synchronized(lock) { ringBuffer.clear() }
    }

    /** Reports a user-confirmed false alarm for the false-alarm telemetry counter. */
    fun reportFalseAlarm(timestampMs: Long? = null) {
        synchronized(lock) {
            val ts = timestampMs ?: currentTimestampMs()
            val updated = telemetryAccumulator.copy(
                falseAlarmCount = telemetryAccumulator.falseAlarmCount + 1,
                lastFalseAlarmTimestampMs = ts,
            )
            telemetryAccumulator = updated
            _telemetry.value = updated
        }
    }

    // --------------------------- internals ---------------------------

    private fun processWindow(frameTimestampMs: Long): WakeDetectionEvent? {
        val speaking = isAssistantSpeaking()

        if (powerTier == WakeWordPowerTier.LOW_POWER_VAD_GATED) {
            val rms = WakeAcousticFeatureExtractor.computeRms(window, 0)
            if (speaking) {
                val score = scorer.skipFrame(rms, frameTimestampMs, assistantSpeaking = true)
                publishTelemetry(score, gated = true)
                publishStatus(desiredStatus(frameTimestampMs, speaking = true))
                return null
            }
            val rmsDb = WakeAcousticFeatureExtractor.rmsToDb(rms)
            val gateDb = scorer.noiseFloorDb + config.vadGateMarginDb
            if (rmsDb < gateDb && scorer.consecutiveFramesAboveThreshold == 0) {
                val score = scorer.skipFrame(rms, frameTimestampMs, assistantSpeaking = false, gateClosed = true)
                publishTelemetry(score, gated = true)
                publishStatus(desiredStatus(frameTimestampMs, speaking = false))
                return null
            }
        }

        val frame = extractor.extract(window, 0)
        val score = scorer.evaluate(frame, frameTimestampMs, assistantSpeaking = speaking)
        publishTelemetry(score, gated = false)

        if (!score.triggered) {
            publishStatus(desiredStatus(frameTimestampMs, speaking))
            return null
        }

        val pcmSnapshot = ringBuffer.snapshot()
        val event = WakeDetectionEvent(
            phrase = score.bestPhrase ?: "neural",
            timestampMs = frameTimestampMs,
            fusedScore = score.fusedScore,
            dtwScore = score.dtwScore,
            neuralScore = score.neuralScore,
            snrDb = score.snrDb,
            consecutiveFrames = score.consecutiveAboveThreshold,
            powerTier = powerTier,
            preWakePcm = pcmSnapshot,
            preWakeSampleRate = config.sampleRate,
            preWakeDurationMs = ringBuffer.durationMs,
            manualPush = false,
        )
        commitEvent(event)
        return event
    }

    private fun commitEvent(event: WakeDetectionEvent) {
        val updated = telemetryAccumulator.copy(
            triggerCount = telemetryAccumulator.triggerCount + 1,
            lastTriggerTimestampMs = event.timestampMs,
            lastTriggerPhrase = event.phrase,
            lastRejection = WakeRejection.NONE,
        )
        telemetryAccumulator = updated
        _telemetry.value = updated
        _events.tryEmit(event)
        val current = _state.value
        _state.value = current.copy(
            status = desiredStatus(event.timestampMs, isAssistantSpeaking()),
            lastDetectionPhrase = event.phrase,
            lastDetectionTimestampMs = event.timestampMs,
        )
    }

    private fun publishTelemetry(score: WakeScore, gated: Boolean) {
        val prev = telemetryAccumulator
        val updated = prev.copy(
            totalFrames = prev.totalFrames + 1,
            activeFrames = prev.activeFrames + if (gated) 0 else 1,
            vadGatedFrames = prev.vadGatedFrames + if (gated) 1 else 0,
            rejectedTtsFrames = prev.rejectedTtsFrames +
                if (score.rejection == WakeRejection.TTS_ACTIVE) 1 else 0,
            rejectedCooldownFrames = prev.rejectedCooldownFrames +
                if (score.rejection == WakeRejection.COOLDOWN) 1 else 0,
            rejectedLowSnrFrames = prev.rejectedLowSnrFrames +
                if (score.rejection == WakeRejection.LOW_SNR) 1 else 0,
            rejectedSmoothingFrames = prev.rejectedSmoothingFrames +
                if (score.rejection == WakeRejection.NOT_SUSTAINED) 1 else 0,
            rejectedBelowThresholdFrames = prev.rejectedBelowThresholdFrames +
                if (score.rejection == WakeRejection.BELOW_THRESHOLD) 1 else 0,
            lastSnrDb = score.snrDb,
            noiseFloorDb = score.noiseFloorDb,
            lastFusedScore = score.fusedScore,
            lastDtwScore = score.dtwScore,
            lastNeuralScore = score.neuralScore,
            lastThreshold = score.threshold,
            lastRejection = score.rejection,
        )
        telemetryAccumulator = updated
        _telemetry.value = updated
    }

    private fun resetFraming() {
        windowFilled = 0
        for (i in window.indices) window[i] = 0
    }

    private fun isAssistantSpeaking(): Boolean {
        return assistantSpeakingOverride || runCatching { assistantSpeakingProvider() }.getOrDefault(false)
    }

    private fun currentTimestampMs(): Long = absoluteSamples * 1000L / config.sampleRate

    private fun desiredStatus(timestampMs: Long, speaking: Boolean): WakeWordStatus {
        if (!running) return WakeWordStatus.IDLE
        if (powerTier == WakeWordPowerTier.PUSH_ONLY) return WakeWordStatus.PUSH_ONLY
        if (speaking) return WakeWordStatus.SUPPRESSED_TTS
        if (scorer.isInCooldown(timestampMs)) return WakeWordStatus.COOLDOWN
        return WakeWordStatus.LISTENING
    }

    private fun publishStatus(status: WakeWordStatus) {
        val current = _state.value
        if (current.status != status) {
            _state.value = current.copy(status = status)
        }
    }

    private fun publishStateSnapshot() {
        val current = _state.value
        val newState = current.copy(
            status = if (running) desiredStatus(currentTimestampMs(), isAssistantSpeaking()) else WakeWordStatus.IDLE,
            powerTier = powerTier,
            sensitivity = scorer.sensitivity,
            threshold = scorer.currentThreshold,
            phrases = scorer.phrases,
            customPhrases = customPhraseMap.values.toList(),
        )
        if (newState != current) _state.value = newState
    }
}

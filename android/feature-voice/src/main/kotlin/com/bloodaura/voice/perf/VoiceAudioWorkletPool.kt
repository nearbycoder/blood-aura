package com.bloodaura.voice.perf

import kotlinx.serialization.Serializable
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** Samples in one 20 ms worklet frame at 24 kHz (float worklet path). */
const val VOICE_WORKLET_24K_FRAME_SAMPLES: Int = 480

/** Samples in one 20 ms worklet frame at 48 kHz (PCM16 playback/capture path). */
const val VOICE_WORKLET_48K_FRAME_SAMPLES: Int = 960

/** Canonical worklet frame duration in milliseconds. */
const val VOICE_WORKLET_FRAME_DURATION_MS: Int = 20

/** Default number of pre-allocated buffers kept per sample type. */
const val VOICE_WORKLET_DEFAULT_CAPACITY: Int = 16

/** Scale applied when decoding a signed 16-bit PCM sample into [-1, 1]. */
private const val PCM16_FULL_SCALE: Float = 32768f

/** Maximum signed 16-bit PCM value. */
private const val PCM16_MAX: Int = 32_767

/** Minimum signed 16-bit PCM value. */
private const val PCM16_MIN: Int = -32_768

/**
 * Snapshot of [VoiceAudioWorkletPool] allocation and privacy counters.
 *
 * All counters are monotonic since construction or the last
 * [VoiceAudioWorkletPool.resetMetrics] call, except the `*InUse` / `*Available`
 * gauges, which describe the pool at snapshot time.
 *
 * @property floatHits number of [VoiceAudioWorkletPool.acquireFloat] calls served from the free list.
 * @property floatMisses number of [VoiceAudioWorkletPool.acquireFloat] calls that had to allocate.
 * @property shortHits number of [VoiceAudioWorkletPool.acquireShort] calls served from the free list.
 * @property shortMisses number of [VoiceAudioWorkletPool.acquireShort] calls that had to allocate.
 * @property floatHighWatermark peak number of simultaneously checked-out float buffers.
 * @property shortHighWatermark peak number of simultaneously checked-out short buffers.
 * @property totalHighWatermark peak number of simultaneously checked-out buffers across both types.
 * @property doubleReleaseRejections number of release calls rejected because the buffer was not checked out.
 * @property wipedChunks number of released buffers zero-filled for privacy.
 * @property droppedReleases number of wiped buffers discarded because the fixed slab was full.
 */
@Serializable
data class AudioPoolMetrics(
    val floatCapacity: Int = 0,
    val shortCapacity: Int = 0,
    val floatChunkSamples: Int = 0,
    val shortChunkSamples: Int = 0,
    val wipeOnRelease: Boolean = true,
    val floatHits: Long = 0L,
    val floatMisses: Long = 0L,
    val shortHits: Long = 0L,
    val shortMisses: Long = 0L,
    val floatInUse: Int = 0,
    val shortInUse: Int = 0,
    val floatAvailable: Int = 0,
    val shortAvailable: Int = 0,
    val floatHighWatermark: Int = 0,
    val shortHighWatermark: Int = 0,
    val totalHighWatermark: Int = 0,
    val doubleReleaseRejections: Long = 0L,
    val wipedChunks: Long = 0L,
    val droppedReleases: Long = 0L,
) {
    /** Total pool hits across float and PCM16 buffers. */
    val hits: Long get() = floatHits + shortHits

    /** Total pool misses across float and PCM16 buffers. */
    val misses: Long get() = floatMisses + shortMisses

    /** Total acquire calls served by the pool or by a fallback allocation. */
    val totalAcquisitions: Long get() = hits + misses

    /** Fraction of float acquires served from the free list, or 0.0 when none occurred. */
    val floatHitRate: Double
        get() {
            val total = floatHits + floatMisses
            return if (total == 0L) 0.0 else floatHits.toDouble() / total
        }

    /** Fraction of PCM16 acquires served from the free list, or 0.0 when none occurred. */
    val shortHitRate: Double
        get() {
            val total = shortHits + shortMisses
            return if (total == 0L) 0.0 else shortHits.toDouble() / total
        }

    /** Fraction of all acquires served from the free list, or 0.0 when none occurred. */
    val hitRate: Double
        get() = if (totalAcquisitions == 0L) 0.0 else hits.toDouble() / totalAcquisitions

    /** Alias for [hitRate]. */
    val poolHitRate: Double get() = hitRate

    /** Highest per-type concurrency watermark. */
    val highWatermark: Int get() = maxOf(floatHighWatermark, shortHighWatermark)

    /** Total buffers currently checked out. */
    val totalInUse: Int get() = floatInUse + shortInUse

    /** Alias for [doubleReleaseRejections]. */
    val doubleReleaseCount: Long get() = doubleReleaseRejections

    /** True if every acquire so far was a pool hit and the pool never had to allocate. */
    val isZeroAllocationSteadyState: Boolean get() = misses == 0L && totalAcquisitions > 0L
}

/**
 * Single-pass peak / RMS level reading returned by the pool's energy meters.
 *
 * [peak] and [rms] are normalized amplitudes where 1.0 is full scale. NaN input
 * samples are rejected as silence and counted in [nanSampleCount].
 *
 * @property peak maximum absolute sample value in the measured range.
 * @property rms root-mean-square level over [sampleCount] (NaN samples count as 0).
 * @property sampleCount number of samples included in the measurement.
 * @property clippedSampleCount samples at or beyond full scale (+/-1.0 or PCM16 rails).
 * @property nanSampleCount float samples rejected because they were NaN.
 */
@Serializable
data class AudioEnergyMetrics(
    val peak: Float = 0f,
    val rms: Float = 0f,
    val sampleCount: Int = 0,
    val clippedSampleCount: Int = 0,
    val nanSampleCount: Int = 0,
) {
    /** Peak level in dBFS, or negative infinity for silence. */
    val peakDbfs: Double get() = amplitudeToDbfs(peak)

    /** RMS level in dBFS, or negative infinity for silence. */
    val rmsDbfs: Double get() = amplitudeToDbfs(rms)

    /** True when every measured sample is zero. */
    val isSilent: Boolean get() = peak == 0f

    /** Mean energy (RMS squared) across the measured range. */
    val energy: Double get() = rms.toDouble() * rms.toDouble()

    companion object {
        /** Converts a normalized amplitude to dBFS. */
        fun amplitudeToDbfs(amplitude: Float): Double =
            if (amplitude <= 0f || amplitude.isNaN()) {
                Double.NEGATIVE_INFINITY
            } else {
                20.0 * log10(amplitude.toDouble())
            }
    }
}

/**
 * Pre-allocated fixed-size slab pool of reusable float and PCM16 audio worklet frames.
 *
 * Defaults match 20 ms frames on the two voice paths: 480 [FloatArray] samples at
 * 24 kHz and 960 [ShortArray] samples at 48 kHz. [capacity] buffers of each type are
 * allocated in the constructor and recycled through LIFO free lists; if every slab
 * buffer is checked out, an acquire misses and allocates a temporary replacement rather
 * than blocking the audio path. Replacement buffers are wiped and dropped on release once
 * the slab free list is full.
 *
 * Privacy: with [wipeOnRelease] enabled (the default) every released buffer is zero-filled
 * before it can be handed to another consumer, and newly allocated buffers are already
 * zeroed. Releasing the same buffer twice (or releasing a foreign buffer) is rejected and
 * counted in [AudioPoolMetrics.doubleReleaseRejections].
 *
 * All pool operations are thread-safe. The converters and meters are pure, allocation-free
 * loops safe to call from any thread.
 */
class VoiceAudioWorkletPool(
    val capacity: Int = VOICE_WORKLET_DEFAULT_CAPACITY,
    val floatChunkSamples: Int = VOICE_WORKLET_24K_FRAME_SAMPLES,
    val shortChunkSamples: Int = VOICE_WORKLET_48K_FRAME_SAMPLES,
    val wipeOnRelease: Boolean = true,
) {
    init {
        require(capacity > 0) { "capacity must be positive, was $capacity" }
        require(floatChunkSamples > 0) {
            "floatChunkSamples must be positive, was $floatChunkSamples"
        }
        require(shortChunkSamples > 0) {
            "shortChunkSamples must be positive, was $shortChunkSamples"
        }
    }

    private val lock = Any()
    private val freeFloat = ArrayDeque<FloatArray>(capacity)
    private val freeShort = ArrayDeque<ShortArray>(capacity)
    private val inUseFloat: MutableSet<FloatArray> =
        Collections.newSetFromMap(IdentityHashMap<FloatArray, Boolean>())
    private val inUseShort: MutableSet<ShortArray> =
        Collections.newSetFromMap(IdentityHashMap<ShortArray, Boolean>())

    private var floatHits: Long = 0L
    private var floatMisses: Long = 0L
    private var shortHits: Long = 0L
    private var shortMisses: Long = 0L
    private var floatHighWatermark: Int = 0
    private var shortHighWatermark: Int = 0
    private var totalHighWatermark: Int = 0
    private var doubleReleaseRejections: Long = 0L
    private var wipedChunks: Long = 0L
    private var droppedReleases: Long = 0L

    init {
        repeat(capacity) {
            freeFloat.addLast(FloatArray(floatChunkSamples))
            freeShort.addLast(ShortArray(shortChunkSamples))
        }
    }

    /**
     * Checks out a zeroed float frame of length [floatChunkSamples].
     * Prefers a recycled slab buffer; allocates a replacement on a miss.
     */
    fun acquireFloat(): FloatArray = synchronized(lock) {
        val buffer: FloatArray
        if (freeFloat.isEmpty()) {
            floatMisses += 1L
            buffer = FloatArray(floatChunkSamples)
        } else {
            floatHits += 1L
            buffer = freeFloat.removeLast()
        }
        inUseFloat.add(buffer)
        val inUse = inUseFloat.size
        if (inUse > floatHighWatermark) floatHighWatermark = inUse
        val totalInUse = inUseFloat.size + inUseShort.size
        if (totalInUse > totalHighWatermark) totalHighWatermark = totalInUse
        buffer
    }

    /**
     * Returns a buffer previously obtained from [acquireFloat]. Wipes it when
     * [wipeOnRelease] is enabled. Returns false (and ignores the call) if [buffer]
     * is not currently checked out, guarding against double release.
     */
    fun releaseFloat(buffer: FloatArray): Boolean = synchronized(lock) {
        if (!inUseFloat.remove(buffer)) {
            doubleReleaseRejections += 1L
            return@synchronized false
        }
        if (wipeOnRelease) {
            buffer.fill(0f)
            wipedChunks += 1L
        }
        if (freeFloat.size < capacity) {
            freeFloat.addLast(buffer)
        } else {
            droppedReleases += 1L
        }
        true
    }

    /**
     * Checks out a zeroed PCM16 frame of length [shortChunkSamples].
     * Prefers a recycled slab buffer; allocates a replacement on a miss.
     */
    fun acquireShort(): ShortArray = synchronized(lock) {
        val buffer: ShortArray
        if (freeShort.isEmpty()) {
            shortMisses += 1L
            buffer = ShortArray(shortChunkSamples)
        } else {
            shortHits += 1L
            buffer = freeShort.removeLast()
        }
        inUseShort.add(buffer)
        val inUse = inUseShort.size
        if (inUse > shortHighWatermark) shortHighWatermark = inUse
        val totalInUse = inUseFloat.size + inUseShort.size
        if (totalInUse > totalHighWatermark) totalHighWatermark = totalInUse
        buffer
    }

    /**
     * Returns a buffer previously obtained from [acquireShort]. Wipes it when
     * [wipeOnRelease] is enabled. Returns false (and ignores the call) if [buffer]
     * is not currently checked out, guarding against double release.
     */
    fun releaseShort(buffer: ShortArray): Boolean = synchronized(lock) {
        if (!inUseShort.remove(buffer)) {
            doubleReleaseRejections += 1L
            return@synchronized false
        }
        if (wipeOnRelease) {
            buffer.fill(0)
            wipedChunks += 1L
        }
        if (freeShort.size < capacity) {
            freeShort.addLast(buffer)
        } else {
            droppedReleases += 1L
        }
        true
    }

    /** True when [buffer] is currently checked out from this pool. */
    fun isFloatInUse(buffer: FloatArray): Boolean = synchronized(lock) {
        inUseFloat.contains(buffer)
    }

    /** True when [buffer] is currently checked out from this pool. */
    fun isShortInUse(buffer: ShortArray): Boolean = synchronized(lock) {
        inUseShort.contains(buffer)
    }

    /** Returns an immutable snapshot of pool telemetry. */
    fun metrics(): AudioPoolMetrics = snapshot()

    /** Returns an immutable snapshot of pool telemetry. */
    fun snapshot(): AudioPoolMetrics = synchronized(lock) { snapshotLocked() }

    /** Current telemetry snapshot as a property. */
    val currentMetrics: AudioPoolMetrics get() = snapshot()

    /**
     * Resets cumulative telemetry counters (hits, misses, wipes, rejections and
     * high-watermarks). Checked-out buffers and free slab contents are untouched.
     */
    fun resetMetrics(): AudioPoolMetrics = synchronized(lock) {
        floatHits = 0L
        floatMisses = 0L
        shortHits = 0L
        shortMisses = 0L
        doubleReleaseRejections = 0L
        wipedChunks = 0L
        droppedReleases = 0L
        floatHighWatermark = inUseFloat.size
        shortHighWatermark = inUseShort.size
        totalHighWatermark = inUseFloat.size + inUseShort.size
        snapshotLocked()
    }

    /** Wipes every currently free buffer in place, useful when tearing down a session. */
    fun wipeFreeBuffers() = synchronized(lock) {
        for (buffer in freeFloat) buffer.fill(0f)
        for (buffer in freeShort) buffer.fill(0)
    }

    /**
     * Converts [count] float samples in [-1, 1] to signed 16-bit PCM in [dst],
     * clamping out-of-range input and rejecting NaN as silence. Allocation-free.
     */
    fun floatToPcm16(
        src: FloatArray,
        dst: ShortArray,
        count: Int = minOf(src.size, dst.size),
    ) {
        Pcm16Conversion.floatToPcm16(src, dst, count)
    }

    /**
     * Converts [count] signed 16-bit PCM samples in [src] to floats in [-1, 1] in [dst].
     * Allocation-free.
     */
    fun pcm16ToFloat(
        src: ShortArray,
        dst: FloatArray,
        count: Int = minOf(src.size, dst.size),
    ) {
        Pcm16Conversion.pcm16ToFloat(src, dst, count)
    }

    /** Single-pass peak / RMS measurement over [count] float samples. */
    fun measureEnergy(
        samples: FloatArray,
        count: Int = samples.size,
    ): AudioEnergyMetrics = Pcm16Conversion.measureFloat(samples, count)

    /** Single-pass peak / RMS measurement over [count] signed 16-bit PCM samples. */
    fun measurePcm16Energy(
        samples: ShortArray,
        count: Int = samples.size,
    ): AudioEnergyMetrics = Pcm16Conversion.measurePcm16(samples, count)

    /** Alias for [measureEnergy]. */
    fun measureFloat(samples: FloatArray, count: Int = samples.size): AudioEnergyMetrics =
        measureEnergy(samples, count)

    /** Alias for [measurePcm16Energy]. */
    fun measureShort(samples: ShortArray, count: Int = samples.size): AudioEnergyMetrics =
        measurePcm16Energy(samples, count)

    /** Alias for [measureEnergy]. */
    fun meterFloat(samples: FloatArray, count: Int = samples.size): AudioEnergyMetrics =
        measureEnergy(samples, count)

    /** Alias for [measurePcm16Energy]. */
    fun meterPcm16(samples: ShortArray, count: Int = samples.size): AudioEnergyMetrics =
        measurePcm16Energy(samples, count)

    private fun snapshotLocked(): AudioPoolMetrics = AudioPoolMetrics(
        floatCapacity = capacity,
        shortCapacity = capacity,
        floatChunkSamples = floatChunkSamples,
        shortChunkSamples = shortChunkSamples,
        wipeOnRelease = wipeOnRelease,
        floatHits = floatHits,
        floatMisses = floatMisses,
        shortHits = shortHits,
        shortMisses = shortMisses,
        floatInUse = inUseFloat.size,
        shortInUse = inUseShort.size,
        floatAvailable = freeFloat.size,
        shortAvailable = freeShort.size,
        floatHighWatermark = floatHighWatermark,
        shortHighWatermark = shortHighWatermark,
        totalHighWatermark = totalHighWatermark,
        doubleReleaseRejections = doubleReleaseRejections,
        wipedChunks = wipedChunks,
        droppedReleases = droppedReleases,
    )

    companion object {
        const val DEFAULT_CAPACITY: Int = VOICE_WORKLET_DEFAULT_CAPACITY
        const val DEFAULT_FLOAT_CHUNK_SAMPLES: Int = VOICE_WORKLET_24K_FRAME_SAMPLES
        const val DEFAULT_SHORT_CHUNK_SAMPLES: Int = VOICE_WORKLET_48K_FRAME_SAMPLES
    }
}

/**
 * Converts [count] float samples to signed 16-bit PCM, clamping out-of-range values to
 * the PCM16 rails and rejecting NaN as silence. Writes only the first [count] entries.
 */
fun floatToPcm16(
    src: FloatArray,
    dst: ShortArray,
    count: Int = minOf(src.size, dst.size),
) {
    Pcm16Conversion.floatToPcm16(src, dst, count)
}

/**
 * Converts [count] signed 16-bit PCM samples to floats normalized by 32768, so
 * [Short.MIN_VALUE] maps to -1.0 and [Short.MAX_VALUE] to 32767/32768.
 */
fun pcm16ToFloat(
    src: ShortArray,
    dst: FloatArray,
    count: Int = minOf(src.size, dst.size),
) {
    Pcm16Conversion.pcm16ToFloat(src, dst, count)
}

/** Allocation-free PCM conversion and energy metering kernels. */
internal object Pcm16Conversion {

    fun floatToPcm16(src: FloatArray, dst: ShortArray, count: Int) {
        requireCount(count, src.size, dst.size, "floatToPcm16")
        for (i in 0 until count) {
            val value = src[i]
            dst[i] = when {
                value.isNaN() -> 0
                value >= 1f -> PCM16_MAX.toShort()
                value <= -1f -> PCM16_MIN.toShort()
                else -> {
                    val scaled = value * PCM16_FULL_SCALE
                    val rounded = if (scaled >= 0f) {
                        (scaled + 0.5f).toInt()
                    } else {
                        (scaled - 0.5f).toInt()
                    }
                    rounded.coerceIn(PCM16_MIN, PCM16_MAX).toShort()
                }
            }
        }
    }

    fun pcm16ToFloat(src: ShortArray, dst: FloatArray, count: Int) {
        requireCount(count, src.size, dst.size, "pcm16ToFloat")
        for (i in 0 until count) {
            dst[i] = src[i] / PCM16_FULL_SCALE
        }
    }

    fun measureFloat(samples: FloatArray, count: Int): AudioEnergyMetrics {
        requireCount(count, samples.size, samples.size, "measureEnergy")
        if (count == 0) return AudioEnergyMetrics()
        var peak = 0f
        var sumSquares = 0.0
        var clipped = 0
        var nanCount = 0
        for (i in 0 until count) {
            val value = samples[i]
            if (value.isNaN()) {
                nanCount += 1
                continue
            }
            val magnitude = abs(value)
            if (magnitude > peak) peak = magnitude
            if (magnitude >= 1f) clipped += 1
            sumSquares += magnitude.toDouble() * magnitude.toDouble()
        }
        val rms = sqrt(sumSquares / count).toFloat()
        return AudioEnergyMetrics(
            peak = peak,
            rms = rms,
            sampleCount = count,
            clippedSampleCount = clipped,
            nanSampleCount = nanCount,
        )
    }

    fun measurePcm16(samples: ShortArray, count: Int): AudioEnergyMetrics {
        requireCount(count, samples.size, samples.size, "measurePcm16Energy")
        if (count == 0) return AudioEnergyMetrics()
        var peakRaw = 0
        var sumSquares = 0.0
        var clipped = 0
        for (i in 0 until count) {
            val raw = samples[i].toInt()
            val magnitude = if (raw < 0) -raw else raw
            if (magnitude > peakRaw) peakRaw = magnitude
            if (raw >= PCM16_MAX || raw <= PCM16_MIN) clipped += 1
            val normalized = raw / PCM16_FULL_SCALE
            sumSquares += normalized.toDouble() * normalized.toDouble()
        }
        val rms = sqrt(sumSquares / count).toFloat()
        return AudioEnergyMetrics(
            peak = peakRaw / PCM16_FULL_SCALE,
            rms = rms,
            sampleCount = count,
            clippedSampleCount = clipped,
            nanSampleCount = 0,
        )
    }

    private fun requireCount(count: Int, srcSize: Int, dstSize: Int, operation: String) {
        require(count >= 0) { "$operation count must be non-negative, was $count" }
        require(count <= srcSize) {
            "$operation count $count exceeds source size $srcSize"
        }
        require(count <= dstSize) {
            "$operation count $count exceeds destination size $dstSize"
        }
    }
}

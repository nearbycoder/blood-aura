package com.bloodaura.core.perf

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Allocation-free primitive ring buffers and 120 Hz frame budget guard for
 * XREAL Aura's hot paths (26-joint hand tracking, spatial audio and frame
 * telemetry).
 *
 * Every buffer here stores raw primitives in flat arrays; no boxed values,
 * iterator objects, collections or lambdas are created during push/read/stat
 * operations. A pre-allocated scratch array is reused for percentile sorts so
 * statistics never allocate either.
 *
 * Threading model: each buffer is a single-producer/single-consumer (SPSC)
 * lock-free ring. The producer only publishes [writeSeq] after writing its
 * slot, the consumer only publishes [readSeq] after copying, and both use
 * `@Volatile` long sequences for acquire/release visibility (Aura's Snapdragon
 * Reality Elite is 64-bit). Statistics are intended to be read from the
 * consumer/hot-path owner thread.
 */

/**
 * Fixed-capacity float ring buffer for audio levels, tracking confidence and
 * other 120 Hz scalar telemetry.
 *
 * In the default overwrite mode the ring always retains the newest [capacity]
 * unread samples and [push] always succeeds. With `overwrite = false` the
 * buffer behaves as a bounded SPSC queue: [push] returns `false` when full and
 * [read] drains oldest-first.
 */
class PrimitiveFloatRingBuffer(
    val capacity: Int,
    val overwrite: Boolean = true,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val values = FloatArray(capacity)
    private val scratch = FloatArray(capacity)

    @Volatile
    private var writeSeq: Long = 0L

    @Volatile
    private var readSeq: Long = 0L

    /** Number of retained unread samples, at most [capacity]. */
    val size: Int
        get() {
            val unread = writeSeq - readSeq
            if (unread <= 0L) return 0
            return if (unread > capacity) capacity else unread.toInt()
        }

    val isEmpty: Boolean get() = size == 0

    val isNotEmpty: Boolean get() = size != 0

    /** Total number of samples ever pushed (monotonic). */
    val totalPushes: Long get() = writeSeq

    /** Total number of samples drained through [read]. */
    val totalReads: Long get() = readSeq

    /**
     * Pushes [value]. When overwrite is enabled the oldest sample is logically
     * discarded if the ring is full; otherwise returns `false` without writing.
     */
    fun push(value: Float): Boolean {
        val w = writeSeq
        if (!overwrite && w - readSeq >= capacity) return false
        values[(w % capacity).toInt()] = value
        writeSeq = w + 1L
        return true
    }

    /** Alias for [push]. */
    fun add(value: Float): Boolean = push(value)

    /**
     * Non-overwriting push: returns `false` when full even in overwrite mode.
     * Useful when the caller wants explicit back-pressure while keeping latest
     * window semantics for the retained contents.
     */
    fun tryPush(value: Float): Boolean {
        val w = writeSeq
        if (w - readSeq >= capacity) return false
        values[(w % capacity).toInt()] = value
        writeSeq = w + 1L
        return true
    }

    /**
     * Bulk-reads up to [count] oldest retained samples into [dest] starting at
     * [offset], FIFO order, and advances the consumer read cursor. Returns the
     * number of samples copied (zero when empty) and never allocates.
     */
    fun read(dest: FloatArray, offset: Int = 0, count: Int = dest.size - offset): Int {
        require(offset >= 0 && count >= 0 && count <= dest.size - offset) {
            "offset/count out of bounds for destination of size ${dest.size}"
        }
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) return 0

        // In overwrite mode the oldest entries were logically dropped; jump the
        // consumer cursor over them first so only retained samples are read.
        val start = if (unread > capacity) w - capacity else r
        val available = if (unread > capacity) capacity.toLong() else unread
        val n = minOf(available, count.toLong()).toInt()
        if (n <= 0) return 0

        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            dest[offset + i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        readSeq = start + n
        return n
    }

    /** Alias for [read]. */
    fun drain(dest: FloatArray, offset: Int = 0, count: Int = dest.size - offset): Int =
        read(dest, offset, count)

    /**
     * Copies up to [maxCount] newest retained samples (chronological order,
     * oldest of the selected tail first) into [dest] without advancing the
     * consumer cursor.
     */
    fun copyLatest(dest: FloatArray, offset: Int = 0, maxCount: Int = dest.size - offset): Int {
        require(offset >= 0 && maxCount >= 0 && maxCount <= dest.size - offset) {
            "offset/maxCount out of bounds for destination of size ${dest.size}"
        }
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) return 0

        val start = if (unread > capacity) w - capacity else r
        val available = if (unread > capacity) capacity.toLong() else unread
        val n = minOf(available, maxCount.toLong()).toInt()
        if (n <= 0) return 0

        // Select the newest `n` samples from the retained window.
        var seq = start + (available - n)
        var slot = (seq % capacity).toInt()
        var i = 0
        while (i < n) {
            dest[offset + i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        return n
    }

    /** Logical access: index 0 is the oldest retained sample, `size - 1` newest. */
    operator fun get(index: Int): Float {
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) throw IndexOutOfBoundsException("buffer is empty")
        val start = if (unread > capacity) w - capacity else r
        val n = if (unread > capacity) capacity else unread.toInt()
        if (index < 0 || index >= n) {
            throw IndexOutOfBoundsException("index $index out of bounds for size $n")
        }
        return values[((start + index) % capacity).toInt()]
    }

    /** Newest retained sample; throws [NoSuchElementException] when empty. */
    fun latest(): Float {
        val w = writeSeq
        if (w - readSeq <= 0L) throw NoSuchElementException("buffer is empty")
        return values[(((w - 1L) % capacity).toInt())]
    }

    /** Newest retained sample or [default] when empty. */
    fun latestOr(default: Float): Float {
        val w = writeSeq
        if (w - readSeq <= 0L) return default
        return values[(((w - 1L) % capacity).toInt())]
    }

    /** Arithmetic mean of retained samples, or 0 when empty. */
    fun mean(): Float {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0f
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var sum = 0.0
        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            sum += values[slot].toDouble()
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        return (sum / n).toFloat()
    }

    /** Root-mean-square of retained samples, or 0 when empty. */
    fun rms(): Float {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0f
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var sumSquares = 0.0
        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            val v = values[slot].toDouble()
            sumSquares += v * v
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        return sqrt(sumSquares / n).toFloat()
    }

    /** Minimum retained sample, or 0 when empty. */
    fun min(): Float {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0f
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var result = values[slot]
        var i = 1
        while (i < n) {
            slot++
            if (slot == capacity) slot = 0
            val v = values[slot]
            if (v < result) result = v
            i++
        }
        return result
    }

    /** Maximum retained sample, or 0 when empty. */
    fun max(): Float {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0f
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var result = values[slot]
        var i = 1
        while (i < n) {
            slot++
            if (slot == capacity) slot = 0
            val v = values[slot]
            if (v > result) result = v
            i++
        }
        return result
    }

    /**
     * Percentile of retained samples using linear interpolation between order
     * statistics (same definition as the native Blood XR frame pacer).
     *
     * [percentile] is a fraction in `[0, 1]`; values in `(1, 100]` are treated
     * as percentages for convenience. Returns 0 when empty.
     */
    fun percentile(percentile: Float): Float {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0f
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            scratch[i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        Arrays.sort(scratch, 0, n)
        return percentileFromSortedFloats(scratch, n, percentile)
    }

    fun p50(): Float = percentile(0.50f)

    fun p95(): Float = percentile(0.95f)

    fun p99(): Float = percentile(0.99f)

    /** Clears retained contents and resets cursors. */
    fun clear() {
        readSeq = 0L
        writeSeq = 0L
    }

    /** Alias for [clear]. */
    fun reset() = clear()
}

/**
 * Fixed-capacity long ring buffer for nanosecond frame durations.
 *
 * Supports overwrite (default) or bounded non-overwriting SPSC push, FIFO bulk
 * drain, and allocation-free p50/p95/p99 calculation using a pre-allocated
 * scratch array.
 */
class PrimitiveLongRingBuffer(
    val capacity: Int,
    val overwrite: Boolean = true,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val values = LongArray(capacity)
    private val scratch = LongArray(capacity)

    @Volatile
    private var writeSeq: Long = 0L

    @Volatile
    private var readSeq: Long = 0L

    /** Number of retained unread samples, at most [capacity]. */
    val size: Int
        get() {
            val unread = writeSeq - readSeq
            if (unread <= 0L) return 0
            return if (unread > capacity) capacity else unread.toInt()
        }

    val isEmpty: Boolean get() = size == 0

    val isNotEmpty: Boolean get() = size != 0

    val totalPushes: Long get() = writeSeq

    val totalReads: Long get() = readSeq

    fun push(value: Long): Boolean {
        val w = writeSeq
        if (!overwrite && w - readSeq >= capacity) return false
        values[(w % capacity).toInt()] = value
        writeSeq = w + 1L
        return true
    }

    /** Alias for [push]. */
    fun add(value: Long): Boolean = push(value)

    /** Non-overwriting push that returns `false` when full. */
    fun tryPush(value: Long): Boolean {
        val w = writeSeq
        if (w - readSeq >= capacity) return false
        values[(w % capacity).toInt()] = value
        writeSeq = w + 1L
        return true
    }

    /** Bulk-drains up to [count] oldest retained values into [dest]. */
    fun read(dest: LongArray, offset: Int = 0, count: Int = dest.size - offset): Int {
        require(offset >= 0 && count >= 0 && count <= dest.size - offset) {
            "offset/count out of bounds for destination of size ${dest.size}"
        }
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) return 0
        val start = if (unread > capacity) w - capacity else r
        val available = if (unread > capacity) capacity.toLong() else unread
        val n = minOf(available, count.toLong()).toInt()
        if (n <= 0) return 0

        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            dest[offset + i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        readSeq = start + n
        return n
    }

    /** Alias for [read]. */
    fun drain(dest: LongArray, offset: Int = 0, count: Int = dest.size - offset): Int =
        read(dest, offset, count)

    /** Copies up to [maxCount] newest retained values without consuming them. */
    fun copyLatest(dest: LongArray, offset: Int = 0, maxCount: Int = dest.size - offset): Int {
        require(offset >= 0 && maxCount >= 0 && maxCount <= dest.size - offset) {
            "offset/maxCount out of bounds for destination of size ${dest.size}"
        }
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) return 0
        val start = if (unread > capacity) w - capacity else r
        val available = if (unread > capacity) capacity.toLong() else unread
        val n = minOf(available, maxCount.toLong()).toInt()
        if (n <= 0) return 0
        val seq = start + (available - n)
        var slot = (seq % capacity).toInt()
        var i = 0
        while (i < n) {
            dest[offset + i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        return n
    }

    /** Logical access: index 0 is oldest retained, `size - 1` newest. */
    operator fun get(index: Int): Long {
        val w = writeSeq
        val r = readSeq
        val unread = w - r
        if (unread <= 0L) throw IndexOutOfBoundsException("buffer is empty")
        val start = if (unread > capacity) w - capacity else r
        val n = if (unread > capacity) capacity else unread.toInt()
        if (index < 0 || index >= n) {
            throw IndexOutOfBoundsException("index $index out of bounds for size $n")
        }
        return values[((start + index) % capacity).toInt()]
    }

    /** Newest retained value; throws [NoSuchElementException] when empty. */
    fun latest(): Long {
        val w = writeSeq
        if (w - readSeq <= 0L) throw NoSuchElementException("buffer is empty")
        return values[((w - 1L) % capacity).toInt()]
    }

    /** Newest retained value or [default] when empty. */
    fun latestOr(default: Long): Long {
        val w = writeSeq
        if (w - readSeq <= 0L) return default
        return values[((w - 1L) % capacity).toInt()]
    }

    /** Mean of retained values (same unit as stored values), or 0 when empty. */
    fun mean(): Double {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0.0
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var sum = 0.0
        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            sum += values[slot].toDouble()
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        return sum / n
    }

    /** Mean in milliseconds, assuming stored values are nanoseconds. */
    fun meanMs(): Float = (mean() / 1_000_000.0).toFloat()

    /** Minimum retained value, or 0 when empty. */
    fun min(): Long {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0L
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var result = values[slot]
        var i = 1
        while (i < n) {
            slot++
            if (slot == capacity) slot = 0
            val v = values[slot]
            if (v < result) result = v
            i++
        }
        return result
    }

    /** Maximum retained value, or 0 when empty. */
    fun max(): Long {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0L
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var result = values[slot]
        var i = 1
        while (i < n) {
            slot++
            if (slot == capacity) slot = 0
            val v = values[slot]
            if (v > result) result = v
            i++
        }
        return result
    }

    fun minMs(): Float = min() / 1_000_000f

    fun maxMs(): Float = max() / 1_000_000f

    /**
     * Percentile with linear interpolation between order statistics, rounded
     * to the nearest stored unit. [percentile] is in `[0, 1]`; values in
     * `(1, 100]` are treated as percentages.
     */
    fun percentile(percentile: Float): Long {
        val w = writeSeq
        val unread = w - readSeq
        if (unread <= 0L) return 0L
        val start = if (unread > capacity) w - capacity else readSeq
        val n = if (unread > capacity) capacity else unread.toInt()
        var slot = (start % capacity).toInt()
        var i = 0
        while (i < n) {
            scratch[i] = values[slot]
            slot++
            if (slot == capacity) slot = 0
            i++
        }
        Arrays.sort(scratch, 0, n)
        return percentileFromSortedLongs(scratch, n, percentile)
    }

    /** Median frame duration in nanoseconds. */
    fun p50(): Long = percentile(0.50f)

    /** 95th percentile frame duration in nanoseconds. */
    fun p95(): Long = percentile(0.95f)

    /** 99th percentile frame duration in nanoseconds. */
    fun p99(): Long = percentile(0.99f)

    fun p50Ms(): Float = p50() / 1_000_000f

    fun p95Ms(): Float = p95() / 1_000_000f

    fun p99Ms(): Float = p99() / 1_000_000f

    /** Clears retained contents and resets cursors. */
    fun clear() {
        readSeq = 0L
        writeSeq = 0L
    }

    /** Alias for [clear]. */
    fun reset() = clear()
}

/**
 * Fixed-capacity pose history stored as a single flat `FloatArray` with
 * stride 8: `[tSec, px, py, pz, qx, qy, qz, qw]`.
 *
 * Poses are sampled with linear position interpolation and shortest-path
 * quaternion slerp. [sampleX1sPredicted] (and [predictX1s]) extrapolates a
 * sampled pose forward by the XREAL X1S co-processor's ~3 ms motion-to-photon
 * stabilization window using constant linear/angular velocity estimated from
 * adjacent history samples, mirroring the native Blood XR predictor.
 *
 * All sampling methods write into a caller-provided [FloatArray] (stride 8) so
 * steering / rendering hot paths remain allocation-free.
 */
class PoseHistoryBuffer(val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val data = FloatArray(capacity * STRIDE)

    @Volatile
    private var writeSeq: Long = 0L

    /** Number of retained samples, at most [capacity]. */
    val size: Int
        get() {
            val w = writeSeq
            return if (w >= capacity) capacity else w.toInt()
        }

    val isEmpty: Boolean get() = writeSeq == 0L

    val isNotEmpty: Boolean get() = writeSeq != 0L

    /**
     * Appends a pose sample. Non-finite timestamps/positions and timestamps
     * older than the newest retained sample are rejected (`false`) to preserve
     * chronological order. Quaternions are normalized on entry; an invalid or
     * zero quaternion falls back to identity `(0, 0, 0, 1)`.
     */
    fun push(
        timestampSeconds: Float,
        px: Float,
        py: Float,
        pz: Float,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
    ): Boolean {
        if (!timestampSeconds.isFinite() || !px.isFinite() || !py.isFinite() || !pz.isFinite()) {
            return false
        }
        val w = writeSeq
        if (w > 0L) {
            val lastT = data[(((w - 1L) % capacity) * STRIDE).toInt()]
            if (timestampSeconds < lastT) return false
        }

        var nqx: Float
        var nqy: Float
        var nqz: Float
        var nqw: Float
        if (qx.isFinite() && qy.isFinite() && qz.isFinite() && qw.isFinite()) {
            val norm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
            if (norm.isFinite() && norm > 1e-8f) {
                val inv = 1f / norm
                nqx = qx * inv
                nqy = qy * inv
                nqz = qz * inv
                nqw = qw * inv
            } else {
                nqx = 0f
                nqy = 0f
                nqz = 0f
                nqw = 1f
            }
        } else {
            nqx = 0f
            nqy = 0f
            nqz = 0f
            nqw = 1f
        }

        val base = ((w % capacity) * STRIDE).toInt()
        data[base] = timestampSeconds
        data[base + 1] = px
        data[base + 2] = py
        data[base + 3] = pz
        data[base + 4] = nqx
        data[base + 5] = nqy
        data[base + 6] = nqz
        data[base + 7] = nqw
        writeSeq = w + 1L
        return true
    }

    /** Appends a stride-8 pose from [pose] at [offset]; `pose[offset]` is tSec. */
    fun push(pose: FloatArray, offset: Int = 0): Boolean {
        require(offset >= 0 && offset + STRIDE <= pose.size) {
            "pose array too small for stride-$STRIDE sample at offset $offset"
        }
        return push(
            pose[offset],
            pose[offset + 1],
            pose[offset + 2],
            pose[offset + 3],
            pose[offset + 4],
            pose[offset + 5],
            pose[offset + 6],
            pose[offset + 7],
        )
    }

    /**
     * Convenience overload with an explicit timestamp and a stride-8 position +
     * quaternion phrase held in [pose] beginning at [offset] (first element is
     * ignored in favour of [timestampSeconds]).
     */
    fun push(timestampSeconds: Float, pose: FloatArray, offset: Int = 0): Boolean {
        require(offset >= 0 && offset + STRIDE <= pose.size) {
            "pose array too small for stride-$STRIDE sample at offset $offset"
        }
        return push(
            timestampSeconds,
            pose[offset + 1],
            pose[offset + 2],
            pose[offset + 3],
            pose[offset + 4],
            pose[offset + 5],
            pose[offset + 6],
            pose[offset + 7],
        )
    }

    /**
     * Samples the pose at [timeSec], interpolating linearly for position and
     * with shortest-path slerp for orientation. Times outside the retained
     * history clamp to the oldest/newest sample. Writes the stride-8 sample
     * into `out[outOffset..outOffset+7]`; `out[outOffset]` is the effective
     * sample timestamp. Returns `false` when history is empty.
     */
    fun sampleAt(timeSec: Float, out: FloatArray, outOffset: Int = 0): Boolean {
        require(outOffset >= 0 && outOffset + STRIDE <= out.size) {
            "output array too small for stride-$STRIDE sample at offset $outOffset"
        }
        val w = writeSeq
        if (w <= 0L) return false
        val n = if (w >= capacity) capacity else w.toInt()
        writeSampleAt(timeSec, out, outOffset, w, n)
        return true
    }

    /** Alias for [sampleAt]. */
    fun interpolate(timeSec: Float, out: FloatArray, outOffset: Int = 0): Boolean =
        sampleAt(timeSec, out, outOffset)

    /** Alias for [sampleAt]. */
    fun sample(timeSec: Float, out: FloatArray, outOffset: Int = 0): Boolean =
        sampleAt(timeSec, out, outOffset)

    /**
     * Samples at [timeSec] and predicts forward by [horizonMs] (default 3 ms
     * for X1S motion-to-photon stabilization, clamped to [0, 10] ms) using
     * constant linear/angular velocity estimated from history. The predicted
     * sample timestamp is the clamped base sample time plus the horizon.
     * Returns `false` when history is empty.
     */
    fun sampleX1sPredicted(
        timeSec: Float,
        out: FloatArray,
        outOffset: Int = 0,
        horizonMs: Float = X1S_PREDICTION_MS,
    ): Boolean {
        require(outOffset >= 0 && outOffset + STRIDE <= out.size) {
            "output array too small for stride-$STRIDE sample at offset $outOffset"
        }
        val w = writeSeq
        if (w <= 0L) return false
        val n = if (w >= capacity) capacity else w.toInt()
        val baseTime = writeSampleAt(timeSec, out, outOffset, w, n)

        val horizon = when {
            !horizonMs.isFinite() || horizonMs <= 0f -> 0f
            horizonMs > MAX_PREDICTION_MS -> MAX_PREDICTION_MS
            else -> horizonMs
        }
        val horizonSeconds = horizon / 1000f
        out[outOffset] = baseTime + horizonSeconds
        if (horizon <= 0f || n < 2) return true

        val oldest = w - n
        // Find a pair of samples with distinct timestamps bracketing the base
        // time; at the newest end use the latest two distinct-timestamp poses.
        var seqA: Long
        var seqB: Long
        val lowerIdx = findLowerIndex(baseTime, w, n)
        val lowerSeq = oldest + lowerIdx
        if (lowerIdx < n - 1 &&
            seqTimestamp(lowerSeq) < seqTimestamp(lowerSeq + 1L)
        ) {
            seqA = lowerSeq
            seqB = lowerSeq + 1L
        } else {
            seqB = w - 1L
            val tB = seqTimestamp(seqB)
            var j = n - 2
            while (j >= 0 && seqTimestamp(oldest + j) >= tB) j--
            if (j < 0) return true
            seqA = oldest + j
        }

        val tA = seqTimestamp(seqA)
        val tB = seqTimestamp(seqB)
        val dt = tB - tA
        if (!dt.isFinite() || dt <= 1e-6f) return true

        val baseA = ((seqA % capacity) * STRIDE).toInt()
        val baseB = ((seqB % capacity) * STRIDE).toInt()

        // Linear velocity (m/s) extrapolated along constant velocity.
        val invDt = 1f / dt
        val vx = (data[baseB + 1] - data[baseA + 1]) * invDt
        val vy = (data[baseB + 2] - data[baseA + 2]) * invDt
        val vz = (data[baseB + 3] - data[baseA + 3]) * invDt
        out[outOffset + 1] += vx * horizonSeconds
        out[outOffset + 2] += vy * horizonSeconds
        out[outOffset + 3] += vz * horizonSeconds

        // Angular velocity from qDelta = qB * conjugate(qA), then integrate
        // the exact half-angle rotation over the horizon.
        val ax = data[baseA + 4]
        val ay = data[baseA + 5]
        val az = data[baseA + 6]
        val aw = data[baseA + 7]
        val bx = data[baseB + 4]
        val by = data[baseB + 5]
        val bz = data[baseB + 6]
        val bw = data[baseB + 7]

        var dw = bw * aw + bx * ax + by * ay + bz * az
        var dx = -bw * ax + bx * aw - by * az + bz * ay
        var dy = -bw * ay + bx * az + by * aw - bz * ax
        var dz = -bw * az - bx * ay + by * ax + bz * aw
        var dNorm = sqrt(dx * dx + dy * dy + dz * dz + dw * dw)
        if (dNorm.isFinite() && dNorm > 1e-8f) {
            val inv = 1f / dNorm
            dx *= inv
            dy *= inv
            dz *= inv
            dw *= inv
            if (dw < 0f) {
                // Shortest-arc representation.
                dx = -dx
                dy = -dy
                dz = -dz
                dw = -dw
            }
            val sinHalf = sqrt((1f - dw * dw).coerceAtLeast(0f))
            if (sinHalf > 1e-6f) {
                val angle = 2f * acos(dw.coerceIn(-1f, 1f))
                val halfAngle = 0.5f * angle * (horizonSeconds * invDt)
                val scale = sin(halfAngle) / sinHalf
                val fx = dx * scale
                val fy = dy * scale
                val fz = dz * scale
                val fw = cos(halfAngle)

                // qPred = qForward * qBase
                val qx = out[outOffset + 4]
                val qy = out[outOffset + 5]
                val qz = out[outOffset + 6]
                val qw = out[outOffset + 7]
                var rx = fw * qx + fx * qw + fy * qz - fz * qy
                var ry = fw * qy - fx * qz + fy * qw + fz * qx
                var rz = fw * qz + fx * qy - fy * qx + fz * qw
                var rw = fw * qw - fx * qx - fy * qy - fz * qz
                val rNorm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
                if (rNorm.isFinite() && rNorm > 1e-8f) {
                    val inv = 1f / rNorm
                    rx *= inv
                    ry *= inv
                    rz *= inv
                    rw *= inv
                } else {
                    rx = 0f
                    ry = 0f
                    rz = 0f
                    rw = 1f
                }
                out[outOffset + 4] = rx
                out[outOffset + 5] = ry
                out[outOffset + 6] = rz
                out[outOffset + 7] = rw
            }
        }
        return true
    }

    /** Alias for [sampleX1sPredicted]. */
    fun predictX1s(
        timeSec: Float,
        out: FloatArray,
        outOffset: Int = 0,
        horizonMs: Float = X1S_PREDICTION_MS,
    ): Boolean = sampleX1sPredicted(timeSec, out, outOffset, horizonMs)

    /** Convenience alias for [sampleX1sPredicted]. */
    fun predict(
        timeSec: Float,
        out: FloatArray,
        outOffset: Int = 0,
        horizonMs: Float = X1S_PREDICTION_MS,
    ): Boolean = sampleX1sPredicted(timeSec, out, outOffset, horizonMs)

    /**
     * Predicts the newest stored pose forward by [horizonMs] (default 3 ms).
     */
    fun predictLatestX1s(
        out: FloatArray,
        outOffset: Int = 0,
        horizonMs: Float = X1S_PREDICTION_MS,
    ): Boolean {
        val w = writeSeq
        if (w <= 0L) return false
        val latestTime = seqTimestamp(w - 1L)
        return sampleX1sPredicted(latestTime, out, outOffset, horizonMs)
    }

    /** Copies the newest raw sample (no interpolation) into [out]. */
    fun latest(out: FloatArray, outOffset: Int = 0): Boolean {
        require(outOffset >= 0 && outOffset + STRIDE <= out.size) {
            "output array too small for stride-$STRIDE sample at offset $outOffset"
        }
        val w = writeSeq
        if (w <= 0L) return false
        val base = (((w - 1L) % capacity) * STRIDE).toInt()
        var i = 0
        while (i < STRIDE) {
            out[outOffset + i] = data[base + i]
            i++
        }
        return true
    }

    /** Timestamp of the newest sample in seconds, or `NaN` when empty. */
    fun latestTimestampSeconds(): Float {
        val w = writeSeq
        return if (w <= 0L) Float.NaN else data[(((w - 1L) % capacity) * STRIDE).toInt()]
    }

    /** Clears pose history. */
    fun clear() {
        writeSeq = 0L
    }

    /** Alias for [clear]. */
    fun reset() = clear()

    // ── Internal helpers ────────────────────────────────────────────────────

    private fun seqSlot(seq: Long): Int = ((seq % capacity) * STRIDE).toInt()

    private fun seqTimestamp(seq: Long): Float = data[seqSlot(seq)]

    private fun findLowerIndex(timeSec: Float, w: Long, n: Int): Int {
        val oldest = w - n
        var lo = 0
        var hi = n - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            val tMid = seqTimestamp(oldest + mid)
            if (tMid <= timeSec) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun copySeq(seq: Long, out: FloatArray, outOffset: Int) {
        val base = seqSlot(seq)
        var i = 0
        while (i < STRIDE) {
            out[outOffset + i] = data[base + i]
            i++
        }
    }

    /**
     * Writes the sample at [timeSec] (clamped or interpolated) into [out] and
     * returns the effective base timestamp used.
     */
    private fun writeSampleAt(
        timeSec: Float,
        out: FloatArray,
        outOffset: Int,
        w: Long,
        n: Int,
    ): Float {
        val oldest = w - n
        val newest = w - 1L
        val tOldest = seqTimestamp(oldest)
        val tNewest = seqTimestamp(newest)

        if (!timeSec.isFinite() || timeSec >= tNewest) {
            copySeq(newest, out, outOffset)
            return tNewest
        }
        if (timeSec <= tOldest) {
            copySeq(oldest, out, outOffset)
            return tOldest
        }

        val rel = findLowerIndex(timeSec, w, n)
        val seq0 = oldest + rel
        val seq1 = seq0 + 1L
        val t0 = seqTimestamp(seq0)
        val t1 = seqTimestamp(seq1)
        val u = if (t1 > t0) ((timeSec - t0) / (t1 - t0)).coerceIn(0f, 1f) else 1f
        writeInterpolated(timeSec, seq0, seq1, u, out, outOffset)
        return timeSec
    }

    private fun writeInterpolated(
        outTime: Float,
        seq0: Long,
        seq1: Long,
        u: Float,
        out: FloatArray,
        outOffset: Int,
    ) {
        val base0 = seqSlot(seq0)
        val base1 = seqSlot(seq1)

        // Snapshot the two source samples as locals so a concurrent overwrite
        // of the ring slots cannot mix fields between reads.
        val px0 = data[base0 + 1]
        val py0 = data[base0 + 2]
        val pz0 = data[base0 + 3]
        val ax = data[base0 + 4]
        val ay = data[base0 + 5]
        val az = data[base0 + 6]
        val aw = data[base0 + 7]

        val px1 = data[base1 + 1]
        val py1 = data[base1 + 2]
        val pz1 = data[base1 + 3]
        var bx = data[base1 + 4]
        var by = data[base1 + 5]
        var bz = data[base1 + 6]
        var bw = data[base1 + 7]

        out[outOffset] = outTime
        out[outOffset + 1] = px0 + (px1 - px0) * u
        out[outOffset + 2] = py0 + (py1 - py0) * u
        out[outOffset + 3] = pz0 + (pz1 - pz0) * u

        // Shortest-path slerp with nlerp fallback near identical rotations.
        var dot = ax * bx + ay * by + az * bz + aw * bw
        if (dot < 0f) {
            bx = -bx
            by = -by
            bz = -bz
            bw = -bw
            dot = -dot
        }

        var rx: Float
        var ry: Float
        var rz: Float
        var rw: Float
        if (dot > 0.9995f) {
            rx = ax + (bx - ax) * u
            ry = ay + (by - ay) * u
            rz = az + (bz - az) * u
            rw = aw + (bw - aw) * u
        } else {
            val clampedDot = dot.coerceIn(-1f, 1f)
            val theta = acos(clampedDot)
            val sinTheta = sin(theta)
            if (sinTheta > 1e-6f) {
                val w0 = sin((1f - u) * theta) / sinTheta
                val w1 = sin(u * theta) / sinTheta
                rx = ax * w0 + bx * w1
                ry = ay * w0 + by * w1
                rz = az * w0 + bz * w1
                rw = aw * w0 + bw * w1
            } else {
                rx = ax + (bx - ax) * u
                ry = ay + (by - ay) * u
                rz = az + (bz - az) * u
                rw = aw + (bw - aw) * u
            }
        }
        val norm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
        if (norm.isFinite() && norm > 1e-8f) {
            val inv = 1f / norm
            out[outOffset + 4] = rx * inv
            out[outOffset + 5] = ry * inv
            out[outOffset + 6] = rz * inv
            out[outOffset + 7] = rw * inv
        } else {
            out[outOffset + 4] = 0f
            out[outOffset + 5] = 0f
            out[outOffset + 6] = 0f
            out[outOffset + 7] = 1f
        }
    }

    companion object {
        const val STRIDE: Int = 8
        const val DEFAULT_CAPACITY: Int = 240
        /** XREAL X1S co-processor motion-to-photon stabilization window. */
        const val X1S_PREDICTION_MS: Float = 3f
        /** Hard clamp for extrapolation to avoid runaway prediction. */
        const val MAX_PREDICTION_MS: Float = 10f
    }
}

/**
 * 120 Hz frame budget guard for XREAL Aura's render loop.
 *
 * Tracks per-stage timings (input / layout / render / audio), rolling frame
 * durations at nanosecond precision, flags over-budget frames, computes
 * p50/p95/p99 frame statistics, and emits thermal/perf downgrade suggestions
 * along the Aura refresh ladder (120 -> 90 -> 72 Hz). The hot path methods
 * ([recordStage], [endFrame], [recordFrame], [recordFrameNanos]) are
 * allocation-free; suggestion objects are only built when polled, reported, or
 * delivered to an installed listener.
 */
class FrameBudgetGuard @JvmOverloads constructor(
    targetHz: Int = DEFAULT_TARGET_HZ,
    val historyCapacity: Int = DEFAULT_HISTORY_CAPACITY,
    val p95BudgetRatio: Float = DEFAULT_P95_BUDGET_RATIO,
    val p99BudgetRatio: Float = DEFAULT_P99_BUDGET_RATIO,
    val sustainedOverBudgetFrames: Int = DEFAULT_SUSTAINED_OVER_BUDGET_FRAMES,
    val thermalWarningC: Float = DEFAULT_THERMAL_WARNING_C,
    val thermalThrottleC: Float = DEFAULT_THERMAL_THROTTLE_C,
) {
    /** Stage index for per-frame timing breakdown (input / layout / render / audio). */
    enum class Stage(val index: Int) {
        INPUT(0),
        LAYOUT(1),
        RENDER(2),
        AUDIO(3),
        ;

        companion object {
            const val COUNT: Int = 4
        }
    }

    init {
        require(targetHz > 0) { "targetHz must be > 0" }
        require(historyCapacity > 0) { "historyCapacity must be > 0" }
        require(p95BudgetRatio > 0f && p95BudgetRatio.isFinite()) { "p95BudgetRatio must be > 0" }
        require(p99BudgetRatio > 0f && p99BudgetRatio.isFinite()) { "p99BudgetRatio must be > 0" }
        require(sustainedOverBudgetFrames > 0) { "sustainedOverBudgetFrames must be > 0" }
        require(thermalThrottleC >= thermalWarningC) { "thermalThrottleC must be >= thermalWarningC" }
    }

    /** Target panel refresh rate in Hz (Aura: 72, 90, or 120). */
    var targetHz: Int = targetHz
        set(value) {
            require(value > 0) { "targetHz must be > 0" }
            if (field != value) {
                field = value
                consecutiveOverBudgetFrames = 0
                lastFrameOverBudget = false
                refreshSuggestionState()
            }
        }

    /** Target frame interval in milliseconds (8.333 ms at 120 Hz). */
    val frameBudgetMs: Float get() = 1000f / targetHz

    /** Target frame interval in nanoseconds. */
    val frameBudgetNanos: Long get() = Math.round(1_000_000_000.0 / targetHz)

    /** Number of frames recorded (through either staged or total-only path). */
    var frameCount: Long = 0L
        private set

    /** Cumulative frames whose total exceeded [frameBudgetMs]. */
    var overBudgetFrames: Long = 0L
        private set

    /** Consecutive over-budget frames; resets on an in-budget frame. */
    var consecutiveOverBudgetFrames: Int = 0
        private set

    /** Whether the most recently finalized frame exceeded the budget. */
    var lastFrameOverBudget: Boolean = false
        private set

    /** Total duration of the most recent frame in nanoseconds. */
    var lastFrameTotalNanos: Long = 0L
        private set

    /** Total duration of the most recent frame in milliseconds. */
    val lastFrameTotalMs: Float get() = lastFrameTotalNanos / 1_000_000f

    /** Fraction of recorded frames that were over budget, or 0 with no frames. */
    val overBudgetRate: Float
        get() = if (frameCount == 0L) 0f else overBudgetFrames.toFloat() / frameCount.toFloat()

    // ── Rolling frame history ───────────────────────────────────────────────

    private val frameNanos = PrimitiveLongRingBuffer(historyCapacity)

    val p50Ms: Float get() = frameNanos.p50Ms()
    val p95Ms: Float get() = frameNanos.p95Ms()
    val p99Ms: Float get() = frameNanos.p99Ms()
    val meanMs: Float get() = frameNanos.meanMs()
    val minMs: Float get() = frameNanos.minMs()
    val maxMs: Float get() = frameNanos.maxMs()
    val p50Nanos: Long get() = frameNanos.p50()
    val p95Nanos: Long get() = frameNanos.p95()
    val p99Nanos: Long get() = frameNanos.p99()
    val sampleCount: Int get() = frameNanos.size

    // ── Per-stage timings ───────────────────────────────────────────────────

    private val stageCurrentNanos = LongArray(Stage.COUNT)
    private val stageLastNanos = LongArray(Stage.COUNT)
    private val stageCumulativeNanos = DoubleArray(Stage.COUNT)
    private var stageFrameCount: Long = 0L
    private var frameActive: Boolean = false

    /** Nanoseconds recorded for [stage] in the current in-progress frame. */
    fun currentStageNanos(stage: Stage): Long = stageCurrentNanos[stage.index]

    /** Milliseconds recorded for [stage] in the current in-progress frame. */
    fun currentStageMs(stage: Stage): Float = stageCurrentNanos[stage.index] / 1_000_000f

    /** Nanoseconds recorded for [stage] in the most recently finished frame. */
    fun lastStageNanos(stage: Stage): Long = stageLastNanos[stage.index]

    /** Milliseconds recorded for [stage] in the most recently finished frame. */
    fun lastStageMs(stage: Stage): Float = stageLastNanos[stage.index] / 1_000_000f

    /** Rolling mean milliseconds for [stage] across staged frames. */
    fun meanStageMs(stage: Stage): Float {
        if (stageFrameCount == 0L) return 0f
        return (stageCumulativeNanos[stage.index] / stageFrameCount / 1_000_000.0).toFloat()
    }

    /** Alias for [meanStageMs]. */
    fun stageMeanMs(stage: Stage): Float = meanStageMs(stage)

    // ── Thermal state ───────────────────────────────────────────────────────

    private var hasThermalReading: Boolean = false
    private var thermalTempC: Float = 0f

    val hasThermalTemp: Boolean get() = hasThermalReading

    /** Latest thermal reading in Celsius, or 0 when none has been supplied. */
    val currentThermalTempC: Float get() = if (hasThermalReading) thermalTempC else 0f

    val isThermalWarning: Boolean get() = hasThermalReading && thermalTempC >= thermalWarningC

    val isThermalThrottling: Boolean get() = hasThermalReading && thermalTempC >= thermalThrottleC

    // ── Budget / threshold flags ────────────────────────────────────────────

    val isP95OverBudget: Boolean
        get() = frameNanos.isNotEmpty && p95Ms > frameBudgetMs * p95BudgetRatio

    val isP99OverBudget: Boolean
        get() = frameNanos.isNotEmpty && p99Ms > frameBudgetMs * p99BudgetRatio

    val isSustainedOverBudget: Boolean
        get() = consecutiveOverBudgetFrames >= sustainedOverBudgetFrames

    /** True when any budget/thermal condition calls for a refresh step-down. */
    val shouldDowngrade: Boolean
        get() = isP95OverBudget || isP99OverBudget || isSustainedOverBudget ||
            isThermalWarning || isThermalThrottling

    /** Recommended panel refresh rate given current pacing and thermal state. */
    val recommendedRefreshHz: Int
        get() = if (shouldDowngrade) nextLowerRefreshRate(targetHz) else targetHz

    // ── Suggestion emission state (allocation-free hot path) ────────────────

    private var activeReasonMask: Int = 0
    private var activeFromHz: Int = targetHz
    private var activeToHz: Int = targetHz
    private var notifiedReasonKey: Long = 0L
    private var consumedReasonKey: Long = 0L

    /**
     * Optional listener invoked (once per distinct downgrade state) when a
     * thermal/perf step-down suggestion becomes active. The suggestion object
     * is only allocated when a listener is installed.
     */
    var onDowngradeSuggested: ((ThermalDowngradeSuggestion) -> Unit)? = null
        set(value) {
            field = value
            if (value != null && activeReasonMask != 0) notifiedReasonKey = 0L
        }

    /** True while an unconsumed downgrade suggestion is pending. */
    val hasPendingDowngradeSuggestion: Boolean
        get() {
            if (activeReasonMask == 0 || activeFromHz <= activeToHz) return false
            return reasonKey(activeReasonMask, activeFromHz, activeToHz) != consumedReasonKey
        }

    /** Current pending suggestion without consuming it, or `null`. */
    val pendingDowngradeSuggestion: ThermalDowngradeSuggestion?
        get() = if (hasPendingDowngradeSuggestion) buildSuggestion() else null

    /**
     * Current downgrade suggestion if conditions warrant a step-down right now,
     * regardless of whether it was already consumed (allocates only when
     * non-null).
     */
    fun downgradeSuggestion(): ThermalDowngradeSuggestion? {
        val mask = computeReasonMask()
        val to = if (mask != 0) nextLowerRefreshRate(targetHz) else targetHz
        if (mask == 0 || to >= targetHz) return null
        return buildSuggestion(mask, targetHz, to)
    }

    /**
     * Returns and consumes the pending downgrade suggestion, or `null` if none
     * is pending / conditions recovered.
     */
    fun takeDowngradeSuggestion(): ThermalDowngradeSuggestion? {
        if (!hasPendingDowngradeSuggestion) return null
        consumedReasonKey = reasonKey(activeReasonMask, activeFromHz, activeToHz)
        return buildSuggestion()
    }

    /** Alias for [takeDowngradeSuggestion]. */
    fun pollDowngradeSuggestion(): ThermalDowngradeSuggestion? = takeDowngradeSuggestion()

    // ── Frame recording ─────────────────────────────────────────────────────

    /** Starts (or restarts) a frame, zeroing in-progress stage accumulators. */
    fun beginFrame() {
        var i = 0
        while (i < Stage.COUNT) {
            stageCurrentNanos[i] = 0L
            i++
        }
        frameActive = true
    }

    /** Records elapsed milliseconds for [stage] in the current frame. */
    fun recordStage(stage: Stage, durationMs: Float) {
        if (!durationMs.isFinite() || durationMs < 0f) return
        if (!frameActive) beginFrame()
        stageCurrentNanos[stage.index] += msToNanos(durationMs)
    }

    /** Records elapsed nanoseconds for [stage] in the current frame. */
    fun recordStageNanos(stage: Stage, durationNanos: Long) {
        if (durationNanos < 0L) return
        if (!frameActive) beginFrame()
        stageCurrentNanos[stage.index] += durationNanos
    }

    /**
     * Finalizes the current frame from accumulated stage timings, updates
     * rolling statistics and flags, and returns whether it was over budget.
     * Returns `false` without recording when no frame is active.
     */
    fun endFrame(): Boolean {
        if (!frameActive) return false
        frameActive = false

        var totalNanos = 0L
        var i = 0
        while (i < Stage.COUNT) {
            val stageNanos = stageCurrentNanos[i]
            stageLastNanos[i] = stageNanos
            stageCumulativeNanos[i] += stageNanos.toDouble()
            stageCurrentNanos[i] = 0L
            totalNanos += stageNanos
            i++
        }
        stageFrameCount++
        return finishFrameNanos(totalNanos)
    }

    /**
     * Records a complete frame with per-stage timing breakdown in one call.
     * Returns whether the frame exceeded the target budget.
     */
    fun recordFrame(
        inputMs: Float,
        layoutMs: Float,
        renderMs: Float,
        audioMs: Float,
    ): Boolean {
        val input = sanitizeMsToNanos(inputMs)
        val layout = sanitizeMsToNanos(layoutMs)
        val render = sanitizeMsToNanos(renderMs)
        val audio = sanitizeMsToNanos(audioMs)
        return recordFrameNanos(input, layout, render, audio)
    }

    /**
     * Records a complete frame with per-stage nanosecond timings. Returns
     * whether the frame exceeded the target budget.
     */
    fun recordFrameNanos(
        inputNanos: Long,
        layoutNanos: Long,
        renderNanos: Long,
        audioNanos: Long,
    ): Boolean {
        frameActive = false
        stageCurrentNanos[Stage.INPUT.index] = inputNanos.coerceAtLeast(0L)
        stageCurrentNanos[Stage.LAYOUT.index] = layoutNanos.coerceAtLeast(0L)
        stageCurrentNanos[Stage.RENDER.index] = renderNanos.coerceAtLeast(0L)
        stageCurrentNanos[Stage.AUDIO.index] = audioNanos.coerceAtLeast(0L)
        frameActive = true
        return endFrame()
    }

    /**
     * Records a pre-aggregated frame total (no per-stage breakdown). Returns
     * whether the frame exceeded the target budget.
     */
    fun recordFrame(totalMs: Float): Boolean {
        if (!totalMs.isFinite() || totalMs < 0f) return false
        // Discard any half-started staged frame; one recording style per frame.
        if (frameActive) {
            var i = 0
            while (i < Stage.COUNT) {
                stageCurrentNanos[i] = 0L
                i++
            }
            frameActive = false
        }
        return finishFrameNanos(msToNanos(totalMs))
    }

    /** Records a pre-aggregated frame total in nanoseconds. */
    fun recordFrameNanos(totalNanos: Long): Boolean {
        if (totalNanos < 0L) return false
        if (frameActive) {
            var i = 0
            while (i < Stage.COUNT) {
                stageCurrentNanos[i] = 0L
                i++
            }
            frameActive = false
        }
        return finishFrameNanos(totalNanos)
    }

    private fun finishFrameNanos(totalNanos: Long): Boolean {
        frameNanos.push(totalNanos)
        frameCount++
        lastFrameTotalNanos = totalNanos
        val over = totalNanos > frameBudgetNanos
        lastFrameOverBudget = over
        if (over) {
            overBudgetFrames++
            consecutiveOverBudgetFrames++
        } else {
            consecutiveOverBudgetFrames = 0
        }
        refreshSuggestionState()
        return over
    }

    // ── Thermal updates ─────────────────────────────────────────────────────

    /**
     * Supplies the latest compute-puck temperature in Celsius. Non-finite input
     * clears the thermal reading (matching the native frame pacer).
     */
    fun updateThermalTempC(tempC: Float) {
        if (!tempC.isFinite()) {
            clearThermalTemp()
            return
        }
        hasThermalReading = true
        thermalTempC = tempC
        refreshSuggestionState()
    }

    /** Alias for [updateThermalTempC]. */
    fun setThermalTempC(tempC: Float) = updateThermalTempC(tempC)

    /** Alias for [updateThermalTempC]. */
    fun updateThermalTemp(tempC: Float) = updateThermalTempC(tempC)

    /** Clears the thermal reading and re-evaluates suggestions. */
    fun clearThermalTemp() {
        hasThermalReading = false
        thermalTempC = 0f
        refreshSuggestionState()
    }

    // ── Report / reset ──────────────────────────────────────────────────────

    /** Builds a point-in-time report of pacing, stage and thermal state. */
    fun evaluate(): FrameBudgetReport {
        val mask = computeReasonMask()
        val to = if (mask != 0) nextLowerRefreshRate(targetHz) else targetHz
        val suggestion = if (mask != 0 && to < targetHz) {
            buildSuggestion(mask, targetHz, to)
        } else {
            null
        }
        return FrameBudgetReport(
            targetHz = targetHz,
            recommendedRefreshHz = to,
            frameBudgetMs = frameBudgetMs,
            frameCount = frameCount,
            overBudgetFrames = overBudgetFrames,
            consecutiveOverBudgetFrames = consecutiveOverBudgetFrames,
            overBudgetRate = overBudgetRate,
            lastFrameMs = lastFrameTotalMs,
            lastFrameOverBudget = lastFrameOverBudget,
            p50Ms = frameNanos.p50Ms(),
            p95Ms = frameNanos.p95Ms(),
            p99Ms = frameNanos.p99Ms(),
            meanMs = frameNanos.meanMs(),
            minMs = frameNanos.minMs(),
            maxMs = frameNanos.maxMs(),
            inputMs = lastStageMs(Stage.INPUT),
            layoutMs = lastStageMs(Stage.LAYOUT),
            renderMs = lastStageMs(Stage.RENDER),
            audioMs = lastStageMs(Stage.AUDIO),
            inputMeanMs = meanStageMs(Stage.INPUT),
            layoutMeanMs = meanStageMs(Stage.LAYOUT),
            renderMeanMs = meanStageMs(Stage.RENDER),
            audioMeanMs = meanStageMs(Stage.AUDIO),
            hasThermalReading = hasThermalReading,
            thermalTempC = currentThermalTempC,
            thermalWarning = isThermalWarning,
            thermalThrottling = isThermalThrottling,
            p95OverBudget = (mask and REASON_P95) != 0,
            p99OverBudget = (mask and REASON_P99) != 0,
            sustainedOverBudget = (mask and REASON_SUSTAINED) != 0,
            shouldDowngrade = mask != 0,
            suggestion = suggestion,
        )
    }

    /** Alias for [evaluate]. */
    fun snapshot(): FrameBudgetReport = evaluate()

    /** Clears all frame history, stage stats, counters and thermal state. */
    fun reset() {
        frameNanos.clear()
        frameCount = 0L
        overBudgetFrames = 0L
        consecutiveOverBudgetFrames = 0
        lastFrameOverBudget = false
        lastFrameTotalNanos = 0L
        var i = 0
        while (i < Stage.COUNT) {
            stageCurrentNanos[i] = 0L
            stageLastNanos[i] = 0L
            stageCumulativeNanos[i] = 0.0
            i++
        }
        stageFrameCount = 0L
        frameActive = false
        hasThermalReading = false
        thermalTempC = 0f
        activeReasonMask = 0
        activeFromHz = targetHz
        activeToHz = targetHz
        notifiedReasonKey = 0L
        consumedReasonKey = 0L
    }

    // ── Internal suggestion machinery ───────────────────────────────────────

    private fun computeReasonMask(): Int {
        var mask = 0
        if (frameNanos.isNotEmpty) {
            val budget = frameBudgetMs
            if (frameNanos.p95Ms() > budget * p95BudgetRatio) mask = mask or REASON_P95
            if (frameNanos.p99Ms() > budget * p99BudgetRatio) mask = mask or REASON_P99
        }
        if (consecutiveOverBudgetFrames >= sustainedOverBudgetFrames) mask = mask or REASON_SUSTAINED
        if (hasThermalReading) {
            if (thermalTempC >= thermalWarningC) mask = mask or REASON_THERMAL_WARNING
            if (thermalTempC >= thermalThrottleC) mask = mask or REASON_THERMAL_THROTTLE
        }
        return mask
    }

    private fun refreshSuggestionState() {
        val mask = computeReasonMask()
        val to = if (mask != 0) nextLowerRefreshRate(targetHz) else targetHz
        if (mask == 0 || to >= targetHz) {
            activeReasonMask = 0
            activeFromHz = targetHz
            activeToHz = targetHz
            notifiedReasonKey = 0L
            consumedReasonKey = 0L
            return
        }
        val key = reasonKey(mask, targetHz, to)
        activeReasonMask = mask
        activeFromHz = targetHz
        activeToHz = to
        if (key != notifiedReasonKey) {
            notifiedReasonKey = key
            consumedReasonKey = 0L
            val listener = onDowngradeSuggested
            if (listener != null) listener(buildSuggestion())
        }
    }

    private fun buildSuggestion(
        mask: Int = activeReasonMask,
        from: Int = activeFromHz,
        to: Int = activeToHz,
    ): ThermalDowngradeSuggestion {
        val p95 = frameNanos.p95Ms()
        val p99 = frameNanos.p99Ms()
        val budget = 1000f / from
        val reason = buildString {
            var first = true
            if ((mask and REASON_P95) != 0) {
                append("p95 ").append(formatMs(p95)).append(" ms > budget ratio ")
                    .append(formatMs(budget * p95BudgetRatio)).append(" ms")
                first = false
            }
            if ((mask and REASON_P99) != 0) {
                if (!first) append("; ")
                append("p99 ").append(formatMs(p99)).append(" ms > budget ")
                    .append(formatMs(budget * p99BudgetRatio)).append(" ms")
                first = false
            }
            if ((mask and REASON_SUSTAINED) != 0) {
                if (!first) append("; ")
                append(consecutiveOverBudgetFrames).append(" consecutive over-budget frames")
                first = false
            }
            if ((mask and REASON_THERMAL_WARNING) != 0) {
                if (!first) append("; ")
                append("thermal warning ").append(formatMs(thermalTempC)).append(" C")
                first = false
            }
            if ((mask and REASON_THERMAL_THROTTLE) != 0) {
                if (!first) append("; ")
                append("thermal throttling ").append(formatMs(thermalTempC)).append(" C")
            }
        }
        return ThermalDowngradeSuggestion(
            reason = reason,
            currentHz = from,
            suggestedHz = to,
            p95Ms = p95,
            p99Ms = p99,
            frameBudgetMs = budget,
            consecutiveOverBudgetFrames = consecutiveOverBudgetFrames,
            overBudgetFrames = overBudgetFrames,
            thermalTempC = currentThermalTempC,
            thermalWarning = isThermalWarning,
            thermalThrottling = isThermalThrottling,
        )
    }

    private fun reasonKey(mask: Int, fromHz: Int, toHz: Int): Long =
        (mask.toLong() shl 32) or ((fromHz.toLong() and 0xFFFFL) shl 16) or
            (toHz.toLong() and 0xFFFFL)

    private fun formatMs(value: Float): String {
        // Manual one-decimal formatting without java.util.Formatter overhead.
        val scaled = Math.round(value * 10f)
        val whole = scaled / 10
        val frac = abs(scaled % 10)
        return "$whole.$frac"
    }

    /**
     * Outcome snapshot from [evaluate] / [snapshot].
     */
    data class FrameBudgetReport(
        val targetHz: Int,
        val recommendedRefreshHz: Int,
        val frameBudgetMs: Float,
        val frameCount: Long,
        val overBudgetFrames: Long,
        val consecutiveOverBudgetFrames: Int,
        val overBudgetRate: Float,
        val lastFrameMs: Float,
        val lastFrameOverBudget: Boolean,
        val p50Ms: Float,
        val p95Ms: Float,
        val p99Ms: Float,
        val meanMs: Float,
        val minMs: Float,
        val maxMs: Float,
        val inputMs: Float,
        val layoutMs: Float,
        val renderMs: Float,
        val audioMs: Float,
        val inputMeanMs: Float,
        val layoutMeanMs: Float,
        val renderMeanMs: Float,
        val audioMeanMs: Float,
        val hasThermalReading: Boolean,
        val thermalTempC: Float,
        val thermalWarning: Boolean,
        val thermalThrottling: Boolean,
        val p95OverBudget: Boolean,
        val p99OverBudget: Boolean,
        val sustainedOverBudget: Boolean,
        val shouldDowngrade: Boolean,
        val suggestion: ThermalDowngradeSuggestion?,
    )

    /**
     * Thermal / pacing step-down suggestion along the Aura refresh ladder.
     */
    data class ThermalDowngradeSuggestion(
        val reason: String,
        val currentHz: Int,
        val suggestedHz: Int,
        val p95Ms: Float,
        val p99Ms: Float,
        val frameBudgetMs: Float,
        val consecutiveOverBudgetFrames: Int,
        val overBudgetFrames: Long,
        val thermalTempC: Float,
        val thermalWarning: Boolean,
        val thermalThrottling: Boolean,
    ) {
        val fromHz: Int get() = currentHz
        val toHz: Int get() = suggestedHz
        val recommendedRefreshHz: Int get() = suggestedHz
        val isThermal: Boolean get() = thermalWarning || thermalThrottling
    }

    companion object {
        const val DEFAULT_TARGET_HZ: Int = 120
        const val DEFAULT_HISTORY_CAPACITY: Int = 240
        const val DEFAULT_P95_BUDGET_RATIO: Float = 0.95f
        const val DEFAULT_P99_BUDGET_RATIO: Float = 1.0f
        const val DEFAULT_SUSTAINED_OVER_BUDGET_FRAMES: Int = 5
        const val DEFAULT_THERMAL_WARNING_C: Float = 42f
        const val DEFAULT_THERMAL_THROTTLE_C: Float = 47f

        /** Aura panel refresh ladder, fastest to slowest. */
        val REFRESH_LADDER_HZ: List<Int> = listOf(120, 90, 72)

        private const val REASON_P95: Int = 1
        private const val REASON_P99: Int = 2
        private const val REASON_SUSTAINED: Int = 4
        private const val REASON_THERMAL_WARNING: Int = 8
        private const val REASON_THERMAL_THROTTLE: Int = 16

        fun frameBudgetMs(targetHz: Int): Float = 1000f / targetHz.coerceAtLeast(1)

        fun frameBudgetNanos(targetHz: Int): Long =
            Math.round(1_000_000_000.0 / targetHz.coerceAtLeast(1))

        /** Next lower step on the 120 -> 90 -> 72 Hz Aura refresh ladder. */
        fun nextLowerRefreshRate(targetHz: Int): Int = when {
            targetHz > 90 -> 90
            targetHz > 72 -> 72
            else -> targetHz
        }

        /** Normalizes an arbitrary refresh request to the Aura panel ladder. */
        fun normalizeRefreshRate(requestedHz: Int): Int = when {
            requestedHz >= 105 -> 120
            requestedHz >= 80 -> 90
            else -> 72
        }

        private fun msToNanos(ms: Float): Long = Math.round(ms * 1_000_000.0)

        private fun sanitizeMsToNanos(ms: Float): Long =
            if (!ms.isFinite() || ms <= 0f) 0L else msToNanos(ms)
    }
}

/** Top-level alias for [FrameBudgetGuard.ThermalDowngradeSuggestion]. */
typealias ThermalDowngradeSuggestion = FrameBudgetGuard.ThermalDowngradeSuggestion

/** Top-level alias for [FrameBudgetGuard.FrameBudgetReport]. */
typealias FrameBudgetReport = FrameBudgetGuard.FrameBudgetReport

/** Top-level alias for [FrameBudgetGuard.Stage]. */
typealias FrameStage = FrameBudgetGuard.Stage

// ── Shared percentile helpers (allocation-free) ─────────────────────────────

private fun normalizePercentile(percentile: Float): Double {
    if (!percentile.isFinite()) return 0.0
    val raw = when {
        percentile <= 0f -> 0.0
        percentile >= 100f -> 1.0
        percentile > 1f -> percentile.toDouble() / 100.0
        else -> percentile.toDouble()
    }
    // Quantize to 6 decimals to strip Float representation noise so 0.95f
    // behaves like 0.95 and p95 stays exact for nanosecond buckets.
    val quantized = Math.round(raw * 1_000_000.0) / 1_000_000.0
    return quantized.coerceIn(0.0, 1.0)
}

private fun percentileFromSortedFloats(sorted: FloatArray, n: Int, percentile: Float): Float {
    if (n <= 0) return 0f
    if (n == 1) return sorted[0]
    val q = normalizePercentile(percentile)
    val rank = q * (n - 1)
    val lower = floor(rank).toInt()
    val upper = minOf(ceil(rank).toInt(), n - 1)
    val weight = (rank - lower).toFloat()
    return sorted[lower] * (1f - weight) + sorted[upper] * weight
}

private fun percentileFromSortedLongs(sorted: LongArray, n: Int, percentile: Float): Long {
    if (n <= 0) return 0L
    if (n == 1) return sorted[0]
    val q = normalizePercentile(percentile)
    val rank = q * (n - 1)
    val lower = floor(rank).toInt()
    val upper = minOf(ceil(rank).toInt(), n - 1)
    val weight = rank - lower
    if (lower == upper || weight <= 0.0) return sorted[lower]
    val lo = sorted[lower].toDouble()
    val hi = sorted[upper].toDouble()
    return Math.round(lo + (hi - lo) * weight)
}

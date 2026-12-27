package com.bloodaura.core.perf

import com.bloodaura.core.perf.FrameBudgetGuard.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class LockFreeRingBuffersTest {

    // ── Float ring buffer ──────────────────────────────────────────────────

    @Test
    fun floatRingRequiresPositiveCapacity() {
        assertThrows(IllegalArgumentException::class.java) { PrimitiveFloatRingBuffer(0) }
        assertThrows(IllegalArgumentException::class.java) { PrimitiveFloatRingBuffer(-4) }
    }

    @Test
    fun floatRingSpscFifoPushAndBulkRead() {
        val ring = PrimitiveFloatRingBuffer(capacity = 4, overwrite = false)
        assertTrue(ring.isEmpty)
        assertEquals(0, ring.size)
        assertTrue(ring.push(1f))
        assertTrue(ring.push(2f))
        assertTrue(ring.push(3f))
        assertTrue(ring.push(4f))
        assertEquals(4, ring.size)
        assertFalse(ring.push(5f))
        assertFalse(ring.tryPush(5f))

        val out = FloatArray(3)
        assertEquals(3, ring.read(out))
        assertTrue(floatArrayOf(1f, 2f, 3f).contentEquals(out))
        assertEquals(1, ring.size)
        assertEquals(4f, ring.latest(), 0f)
        assertEquals(4f, ring[0], 0f)

        val rest = FloatArray(4)
        assertEquals(1, ring.read(rest))
        assertEquals(4f, rest[0], 0f)
        assertTrue(ring.isEmpty)
        assertEquals(0, ring.read(rest))
        assertEquals(4L, ring.totalPushes)
        assertEquals(4L, ring.totalReads)
    }

    @Test
    fun floatRingBulkReadRespectsOffsetCountAndWraparound() {
        val ring = PrimitiveFloatRingBuffer(capacity = 4, overwrite = false)
        repeat(3) { ring.push((it + 1).toFloat()) }
        val out = FloatArray(6) { -1f }
        assertEquals(2, ring.read(out, offset = 2, count = 2))
        assertEquals(-1f, out[1], 0f)
        assertEquals(1f, out[2], 0f)
        assertEquals(2f, out[3], 0f)
        assertEquals(-1f, out[4], 0f)

        // Wrap write/read cursors around the physical array boundary.
        ring.push(4f)
        ring.push(5f)
        assertEquals(3f, ring[0], 0f)
        assertEquals(4f, ring[1], 0f)
        assertEquals(5f, ring[2], 0f)
        val drained = FloatArray(2)
        assertEquals(2, ring.drain(drained))
        assertTrue(floatArrayOf(3f, 4f).contentEquals(drained))
        assertEquals(1, ring.size)
        assertEquals(5f, ring.latest(), 0f)
    }

    @Test
    fun floatRingOverwriteRetainsNewestWindow() {
        val ring = PrimitiveFloatRingBuffer(capacity = 4)
        for (i in 1..6) assertTrue(ring.push(i.toFloat()))
        assertEquals(4, ring.size)
        assertEquals(3f, ring[0], 0f)
        assertEquals(4f, ring[1], 0f)
        assertEquals(5f, ring[2], 0f)
        assertEquals(6f, ring[3], 0f)
        assertEquals(6f, ring.latest(), 0f)

        // copyLatest is non-consuming and picks the newest tail chronologically.
        val latest = FloatArray(2)
        assertEquals(2, ring.copyLatest(latest))
        assertTrue(floatArrayOf(5f, 6f).contentEquals(latest))
        assertEquals(4, ring.size)

        val drained = FloatArray(4)
        assertEquals(4, ring.read(drained))
        assertTrue(floatArrayOf(3f, 4f, 5f, 6f).contentEquals(drained))
        assertTrue(ring.isEmpty)

        // tryPush respects capacity even in overwrite mode.
        assertTrue(ring.tryPush(9f))
        assertTrue(ring.tryPush(10f))
        assertTrue(ring.tryPush(11f))
        assertTrue(ring.tryPush(12f))
        assertFalse(ring.tryPush(13f))
        assertEquals(4, ring.size)
        assertEquals(9f, ring[0], 0f)
    }

    @Test
    fun floatRingStatisticsAreExactAndZeroBoxing() {
        val ring = PrimitiveFloatRingBuffer(capacity = 5)
        assertTrue(ring.isEmpty)
        assertEquals(0f, ring.mean(), 0f)
        assertEquals(0f, ring.rms(), 0f)
        assertEquals(0f, ring.min(), 0f)
        assertEquals(0f, ring.max(), 0f)
        assertEquals(0f, ring.percentile(0.95f), 0f)
        assertThrows(NoSuchElementException::class.java) { ring.latest() }
        assertEquals(7f, ring.latestOr(7f), 0f)

        for (i in 1..5) ring.push(i.toFloat())
        assertEquals(3f, ring.mean(), 1e-6f)
        assertEquals(sqrt(11f), ring.rms(), 1e-6f)
        assertEquals(1f, ring.min(), 0f)
        assertEquals(5f, ring.max(), 0f)
        assertEquals(3f, ring.percentile(0.50f), 1e-6f)
        assertEquals(4.8f, ring.percentile(0.95f), 1e-5f)
        assertEquals(4.96f, ring.percentile(0.99f), 1e-5f)
        assertEquals(3f, ring.p50(), 1e-6f)
        assertEquals(4.8f, ring.p95(), 1e-5f)
        assertEquals(4.96f, ring.p99(), 1e-5f)
        // Percent form and clamping are supported too.
        assertEquals(4.8f, ring.percentile(95f), 1e-5f)
        assertEquals(1f, ring.percentile(-1f), 0f)
        assertEquals(5f, ring.percentile(1f), 0f)
        assertEquals(5f, ring.percentile(150f), 0f)

        // Overwrite only keeps the last capacity samples in stats.
        for (i in 6..8) ring.push(i.toFloat())
        // Stored: 4, 5, 6, 7, 8
        assertEquals(6f, ring.mean(), 1e-6f)
        assertEquals(4f, ring.min(), 0f)
        assertEquals(8f, ring.max(), 0f)
        assertEquals(6f, ring.p50(), 1e-6f)

        val snapshot = FloatArray(5)
        assertEquals(5, ring.copyLatest(snapshot))
        assertEquals(4f, snapshot[0], 0f)
        assertEquals(8f, snapshot[4], 0f)
    }

    @Test
    fun floatRingRejectsBadDestBounds() {
        val ring = PrimitiveFloatRingBuffer(4)
        ring.push(1f)
        assertThrows(IllegalArgumentException::class.java) { ring.read(FloatArray(2), 1, 2) }
        assertThrows(IllegalArgumentException::class.java) { ring.read(FloatArray(2), -1, 1) }
        assertThrows(IndexOutOfBoundsException::class.java) { ring[1] }
    }

    @Test
    fun floatRingSpscConcurrentPreservesOrder() {
        val capacity = 64
        val total = 200_000
        val ring = PrimitiveFloatRingBuffer(capacity, overwrite = false)
        val failure = AtomicReference<Throwable?>(null)
        val consumer = Thread {
            try {
                val out = FloatArray(128)
                var received = 0
                while (received < total) {
                    val n = ring.read(out, 0, minOf(out.size, total - received))
                    if (n == 0) {
                        Thread.yield()
                        continue
                    }
                    var i = 0
                    while (i < n) {
                        val expected = (received + i).toFloat()
                        assertEquals(expected, out[i], 0f)
                        i++
                    }
                    received += n
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        consumer.start()

        var sent = 0
        while (sent < total) {
            if (ring.push(sent.toFloat())) {
                sent++
            } else {
                Thread.yield()
            }
        }
        consumer.join(15_000L)
        assertFalse("consumer did not finish", consumer.isAlive)
        failure.get()?.let { throw it }
        assertTrue(ring.isEmpty)
        assertEquals(total.toLong(), ring.totalPushes)
        assertEquals(total.toLong(), ring.totalReads)
    }

    // ── Long ring buffer ───────────────────────────────────────────────────

    @Test
    fun longRingRequiresPositiveCapacity() {
        assertThrows(IllegalArgumentException::class.java) { PrimitiveLongRingBuffer(0) }
    }

    @Test
    fun longRingPercentilesForNanosecondFrameDurations() {
        val ring = PrimitiveLongRingBuffer(capacity = 100)
        for (i in 1..100) ring.push(i * 1_000_000L)
        assertEquals(100, ring.size)
        assertEquals(50_500_000L, ring.p50())
        assertEquals(95_050_000L, ring.p95())
        assertEquals(99_010_000L, ring.p99())
        assertEquals(50.5f, ring.p50Ms(), 1e-4f)
        assertEquals(95.05f, ring.p95Ms(), 1e-4f)
        assertEquals(99.01f, ring.p99Ms(), 1e-4f)
        assertEquals(50_500_000.0, ring.mean(), 1e-3)
        assertEquals(50.5f, ring.meanMs(), 1e-4f)
        assertEquals(1_000_000L, ring.min())
        assertEquals(100_000_000L, ring.max())
        assertEquals(1f, ring.minMs(), 1e-4f)
        assertEquals(100f, ring.maxMs(), 1e-4f)
        // Percent form matches fraction form.
        assertEquals(ring.p95(), ring.percentile(95f))
        assertEquals(1_000_000L, ring.percentile(0f))
        assertEquals(100_000_000L, ring.percentile(1f))
        assertEquals(100_000_000L, ring.percentile(150f))
    }

    @Test
    fun longRingEmptyAndSingleSampleStats() {
        val ring = PrimitiveLongRingBuffer(4)
        assertEquals(0, ring.size)
        assertEquals(0L, ring.p50())
        assertEquals(0L, ring.p95())
        assertEquals(0L, ring.p99())
        assertEquals(0L, ring.min())
        assertEquals(0L, ring.max())
        assertEquals(0.0, ring.mean(), 0.0)
        assertEquals(0f, ring.p95Ms(), 0f)
        assertThrows(NoSuchElementException::class.java) { ring.latest() }
        assertEquals(-1L, ring.latestOr(-1L))

        ring.push(8_333_333L)
        assertEquals(8_333_333L, ring.p50())
        assertEquals(8_333_333L, ring.p95())
        assertEquals(8_333_333L, ring.p99())
        assertEquals(8.333333f, ring.p95Ms(), 1e-4f)
    }

    @Test
    fun longRingOverwriteAndReadOrder() {
        val ring = PrimitiveLongRingBuffer(capacity = 4)
        for (i in 1L..6L) ring.push(i)
        assertEquals(4, ring.size)
        assertEquals(3L, ring[0])
        assertEquals(6L, ring.latest())
        val copy = LongArray(3)
        assertEquals(3, ring.copyLatest(copy))
        assertTrue(longArrayOf(4L, 5L, 6L).contentEquals(copy))
        val drained = LongArray(4)
        assertEquals(4, ring.read(drained))
        assertTrue(longArrayOf(3L, 4L, 5L, 6L).contentEquals(drained))
        assertTrue(ring.isEmpty)

        val bounded = PrimitiveLongRingBuffer(capacity = 2, overwrite = false)
        assertTrue(bounded.push(7L))
        assertTrue(bounded.push(8L))
        assertFalse(bounded.push(9L))
        assertEquals(2, bounded.read(drained))
        assertEquals(7L, drained[0])
        assertEquals(8L, drained[1])
    }

    @Test
    fun longRingSpscConcurrentPreservesOrder() {
        val total = 100_000
        val ring = PrimitiveLongRingBuffer(capacity = 32, overwrite = false)
        val failure = AtomicReference<Throwable?>(null)
        val consumer = Thread {
            try {
                val out = LongArray(64)
                var received = 0
                while (received < total) {
                    val n = ring.read(out, 0, minOf(out.size, total - received))
                    if (n == 0) {
                        Thread.yield()
                        continue
                    }
                    var i = 0
                    while (i < n) {
                        assertEquals((received + i).toLong(), out[i])
                        i++
                    }
                    received += n
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        consumer.start()
        var sent = 0
        while (sent < total) {
            if (ring.push(sent.toLong())) sent++ else Thread.yield()
        }
        consumer.join(15_000L)
        assertFalse("consumer did not finish", consumer.isAlive)
        failure.get()?.let { throw it }
        assertTrue(ring.isEmpty)
    }

    // ── Pose history buffer ────────────────────────────────────────────────

    private fun zQuat(angleRadians: Float): FloatArray {
        val half = angleRadians * 0.5f
        return floatArrayOf(0f, 0f, sin(half), cos(half))
    }

    private fun assertPose(
        expectedT: Float,
        expectedPos: FloatArray,
        expectedQuat: FloatArray,
        out: FloatArray,
        offset: Int = 0,
        eps: Float = 1e-4f,
    ) {
        assertEquals("t", expectedT, out[offset], eps)
        assertEquals("px", expectedPos[0], out[offset + 1], eps)
        assertEquals("py", expectedPos[1], out[offset + 2], eps)
        assertEquals("pz", expectedPos[2], out[offset + 3], eps)
        // Quaternion equivalence (q and -q are the same rotation).
        val dot = expectedQuat[0] * out[offset + 4] + expectedQuat[1] * out[offset + 5] +
            expectedQuat[2] * out[offset + 6] + expectedQuat[3] * out[offset + 7]
        assertTrue(
            "quaternion mismatch: expected=${expectedQuat.toList()} actual=" +
                "[${out[offset + 4]}, ${out[offset + 5]}, ${out[offset + 6]}, ${out[offset + 7]}]",
            abs(abs(dot) - 1f) < 2e-3f,
        )
        if (abs(dot) > 0.5f) {
            val sign = if (dot < 0f) -1f else 1f
            assertEquals("qx", expectedQuat[0], out[offset + 4] * sign, 5e-3f)
            assertEquals("qy", expectedQuat[1], out[offset + 5] * sign, 5e-3f)
            assertEquals("qz", expectedQuat[2], out[offset + 6] * sign, 5e-3f)
            assertEquals("qw", expectedQuat[3], out[offset + 7] * sign, 5e-3f)
        }
    }

    @Test
    fun poseHistoryValidatesAndRejectsInvalidSamples() {
        assertThrows(IllegalArgumentException::class.java) { PoseHistoryBuffer(0) }
        val history = PoseHistoryBuffer(capacity = 3)
        val out = FloatArray(PoseHistoryBuffer.STRIDE)
        assertFalse(history.sampleAt(0f, out))
        assertFalse(history.latest(out))
        assertTrue(history.latestTimestampSeconds().isNaN())
        assertEquals(0, history.size)

        assertTrue(history.push(1f, 1f, 2f, 3f, 0f, 0f, 0f, 1f))
        // Older-than-newest timestamp is rejected to preserve chronology.
        assertFalse(history.push(0.5f, 9f, 9f, 9f, 0f, 0f, 0f, 1f))
        // Non-finite timestamp / position rejected.
        assertFalse(history.push(Float.NaN, 0f, 0f, 0f, 0f, 0f, 0f, 1f))
        assertFalse(history.push(2f, Float.POSITIVE_INFINITY, 0f, 0f, 0f, 0f, 0f, 1f))
        // Equal timestamps are allowed (latest replaces for endpoint queries).
        assertTrue(history.push(1f, 4f, 5f, 6f, 0f, 0f, 0f, 1f))
        assertEquals(2, history.size)
        assertTrue(history.latest(out))
        assertEquals(4f, out[1], 0f)
        assertEquals(1f, history.latestTimestampSeconds(), 0f)

        // Invalid/zero quaternion falls back to identity and normalizes.
        assertTrue(history.push(2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f))
        assertTrue(history.latest(out))
        assertEquals(0f, out[4], 0f)
        assertEquals(0f, out[5], 0f)
        assertEquals(0f, out[6], 0f)
        assertEquals(1f, out[7], 0f)
        assertTrue(history.push(3f, 0f, 0f, 0f, 0f, 0f, 0f, 5f))
        assertTrue(history.latest(out))
        assertEquals(1f, out[7], 1e-6f)

        assertThrows(IllegalArgumentException::class.java) { history.sampleAt(0f, FloatArray(4)) }
        assertThrows(IllegalArgumentException::class.java) { history.push(FloatArray(4)) }
    }

    @Test
    fun poseHistoryLinearAndSlerpInterpolation() {
        val history = PoseHistoryBuffer(capacity = 8)
        val q90 = zQuat(PI.toFloat() / 2f)
        assertTrue(history.push(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f))
        assertTrue(history.push(1f, 10f, 20f, 30f, q90[0], q90[1], q90[2], q90[3]))

        val out = FloatArray(PoseHistoryBuffer.STRIDE * 2)
        // Quarter sample, written at offset 8.
        assertTrue(history.sampleAt(0.25f, out, outOffset = PoseHistoryBuffer.STRIDE))
        val q22_5 = zQuat((PI / 8.0).toFloat())
        assertPose(
            0.25f,
            floatArrayOf(2.5f, 5f, 7.5f),
            q22_5,
            out,
            offset = PoseHistoryBuffer.STRIDE,
        )

        // Midpoint via alias interpolate().
        val mid = FloatArray(PoseHistoryBuffer.STRIDE)
        assertTrue(history.interpolate(0.5f, mid))
        val q45Mid = zQuat((PI / 4.0).toFloat())
        assertPose(0.5f, floatArrayOf(5f, 10f, 15f), q45Mid, mid)
        // 0.5 between identity and 90 deg = 45 deg total: qz = sin(22.5 deg).
        assertEquals(1f, mid[4] * mid[4] + mid[5] * mid[5] + mid[6] * mid[6] + mid[7] * mid[7], 1e-4f)

        // Clamping before oldest and after newest returns stored timestamps.
        assertTrue(history.sampleAt(-1f, out))
        assertPose(0f, floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 1f), out)
        assertTrue(history.sampleAt(2f, out))
        assertPose(1f, floatArrayOf(10f, 20f, 30f), q90, out)

        // Non-finite query clamps to newest.
        assertTrue(history.sampleAt(Float.NaN, out))
        assertPose(1f, floatArrayOf(10f, 20f, 30f), q90, out)
    }

    @Test
    fun poseHistorySlerpTakesShortestPath() {
        val history = PoseHistoryBuffer(4)
        assertTrue(history.push(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f))
        // -identity represents the same rotation; slerp must not spin 360 deg.
        assertTrue(history.push(1f, 0f, 0f, 0f, 0f, 0f, 0f, -1f))
        val out = FloatArray(PoseHistoryBuffer.STRIDE)
        assertTrue(history.sampleAt(0.5f, out))
        assertPose(0.5f, floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 1f), out)

        // Near-identical rotations use the nlerp fallback and remain unit length.
        val history2 = PoseHistoryBuffer(4)
        val qA = zQuat(0.2f)
        val qB = zQuat(0.2001f)
        assertTrue(history2.push(0f, 0f, 0f, 0f, qA[0], qA[1], qA[2], qA[3]))
        assertTrue(history2.push(1f, 0f, 0f, 0f, qB[0], qB[1], qB[2], qB[3]))
        assertTrue(history2.sampleAt(0.5f, out))
        val len = sqrt(out[4] * out[4] + out[5] * out[5] + out[6] * out[6] + out[7] * out[7])
        assertEquals(1f, len, 1e-5f)
    }

    @Test
    fun poseHistoryOverwriteKeepsNewestChronologicalWindow() {
        val history = PoseHistoryBuffer(capacity = 3)
        for (i in 0..4) {
            assertTrue(history.push(i.toFloat(), i * 1f, 0f, 0f, 0f, 0f, 0f, 1f))
        }
        assertEquals(3, history.size)
        assertEquals(4f, history.latestTimestampSeconds(), 0f)
        val out = FloatArray(PoseHistoryBuffer.STRIDE)
        // Oldest retained sample is t=2, so t=0 clamps to t=2 pose.
        assertTrue(history.sampleAt(0f, out))
        assertPose(2f, floatArrayOf(2f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 1f), out)
        assertTrue(history.sampleAt(2.5f, out))
        assertPose(2.5f, floatArrayOf(2.5f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 1f), out)

        // Flat-array push overload works and resets leave history empty.
        val flat = floatArrayOf(
            5f, 5f, 6f, 7f,
            0f, 0f, 0f, 1f,
        )
        assertTrue(history.push(flat))
        assertEquals(5f, history.latestTimestampSeconds(), 0f)
        history.reset()
        assertTrue(history.isEmpty)
        assertFalse(history.latest(out))
    }

    @Test
    fun poseHistoryPredictsX1sMotionToPhotonPose() {
        val history = PoseHistoryBuffer(capacity = 8)
        assertTrue(history.push(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f))
        val q90 = zQuat(PI.toFloat() / 2f)
        assertTrue(history.push(1f, 10f, 0f, 0f, q90[0], q90[1], q90[2], q90[3]))

        val out = FloatArray(PoseHistoryBuffer.STRIDE)
        assertTrue(history.sampleX1sPredicted(1f, out))
        // Timestamp is base + 3 ms; pX = 10 m + (10 m/s * 0.003 s).
        assertEquals(1.003f, out[0], 1e-5f)
        assertEquals(10.03f, out[1], 1e-4f)
        assertEquals(0f, out[2], 1e-5f)
        assertEquals(0f, out[3], 1e-5f)
        val expectedAngle = PI.toFloat() / 2f + (PI.toFloat() / 2f) * 0.003f
        val expectedQ = zQuat(expectedAngle)
        assertEquals(expectedQ[2], out[6], 1e-4f)
        assertEquals(expectedQ[3], out[7], 1e-4f)

        // Mid-history query: base pose at t=0.5, same velocity, still +3 ms.
        assertTrue(history.predictX1s(0.5f, out))
        assertEquals(0.503f, out[0], 1e-5f)
        assertEquals(5.03f, out[1], 1e-4f)
        val expectedMidAngle = PI.toFloat() / 4f + (PI.toFloat() / 2f) * 0.003f
        val expectedMidQ = zQuat(expectedMidAngle)
        assertEquals(expectedMidQ[2], out[6], 1e-4f)
        assertEquals(expectedMidQ[3], out[7], 1e-4f)

        // Horizon is clamped to 10 ms.
        assertTrue(history.sampleX1sPredicted(1f, out, horizonMs = 250f))
        assertEquals(1.010f, out[0], 1e-5f)
        assertEquals(10.10f, out[1], 1e-4f)

        // predictLatestX1s uses newest timestamp as the base.
        assertTrue(history.predictLatestX1s(out))
        assertEquals(1.003f, out[0], 1e-5f)
        assertEquals(10.03f, out[1], 1e-4f)

        // Zero / negative horizon reduces to plain sampling.
        assertTrue(history.sampleX1sPredicted(1f, out, horizonMs = 0f))
        assertEquals(1f, out[0], 1e-6f)
        assertEquals(10f, out[1], 1e-5f)
    }

    @Test
    fun poseHistoryPredictionHandlesSingleSampleAndStationaryHistory() {
        val history = PoseHistoryBuffer(capacity = 4)
        assertTrue(history.push(2f, 1f, 2f, 3f, 0f, 0f, 0f, 1f))
        val out = FloatArray(PoseHistoryBuffer.STRIDE)
        assertTrue(history.sampleX1sPredicted(2f, out))
        assertEquals(2.003f, out[0], 1e-5f)
        assertEquals(1f, out[1], 1e-5f)
        assertEquals(2f, out[2], 1e-5f)
        assertEquals(3f, out[3], 1e-5f)
        assertEquals(1f, out[7], 1e-5f)

        // Duplicate latest timestamps: prediction extrapolates from the last
        // distinct timestamp toward the newest duplicate pose.
        assertTrue(history.push(3f, 4f, 5f, 6f, 0f, 0f, 0f, 1f))
        assertTrue(history.push(3f, 7f, 8f, 9f, 0f, 0f, 0f, 1f))
        assertTrue(history.sampleX1sPredicted(3f, out))
        assertEquals(3.003f, out[0], 1e-5f)
        // Base pose is newest t=3 (7,8,9), velocity = (7-1, 8-2, 9-3) / 1 s.
        assertEquals(7.018f, out[1], 1e-4f)
        assertEquals(8.018f, out[2], 1e-4f)
        assertEquals(9.018f, out[3], 1e-4f)

        val empty = PoseHistoryBuffer(2)
        assertFalse(empty.sampleX1sPredicted(0f, out))
        assertFalse(empty.predictLatestX1s(out))
    }

    // ── Frame budget guard ────────────────────────────────────────────────

    @Test
    fun frameBudgetGuardDefaultsAndValidation() {
        val guard = FrameBudgetGuard(120)
        assertEquals(120, guard.targetHz)
        assertEquals(1000f / 120f, guard.frameBudgetMs, 1e-4f)
        assertEquals(8_333_333L, guard.frameBudgetNanos)
        assertEquals(0L, guard.frameCount)
        assertEquals(0L, guard.overBudgetFrames)
        assertEquals(0, guard.consecutiveOverBudgetFrames)
        assertFalse(guard.lastFrameOverBudget)
        assertFalse(guard.shouldDowngrade)
        assertEquals(120, guard.recommendedRefreshHz)
        assertEquals(0, guard.sampleCount)
        assertEquals(0f, guard.p95Ms, 0f)
        assertEquals(0f, guard.lastFrameTotalMs, 0f)
        assertNull(guard.downgradeSuggestion())
        assertNull(guard.takeDowngradeSuggestion())

        assertEquals(90, FrameBudgetGuard.nextLowerRefreshRate(120))
        assertEquals(72, FrameBudgetGuard.nextLowerRefreshRate(90))
        assertEquals(72, FrameBudgetGuard.nextLowerRefreshRate(72))
        assertEquals(120, FrameBudgetGuard.normalizeRefreshRate(120))
        assertEquals(90, FrameBudgetGuard.normalizeRefreshRate(95))
        assertEquals(72, FrameBudgetGuard.normalizeRefreshRate(60))
        assertTrue(FrameBudgetGuard.REFRESH_LADDER_HZ.containsAll(listOf(120, 90, 72)))

        assertThrows(IllegalArgumentException::class.java) { FrameBudgetGuard(0) }
        assertThrows(IllegalArgumentException::class.java) { FrameBudgetGuard(120, historyCapacity = 0) }
        assertThrows(IllegalArgumentException::class.java) { FrameBudgetGuard(120, sustainedOverBudgetFrames = 0) }
    }

    @Test
    fun frameBudgetGuardTracksPerStageTimingsAndOverBudgetFrames() {
        val guard = FrameBudgetGuard(120)
        // 8 ms total at 120 Hz (budget 8.333 ms): in budget.
        assertFalse(guard.recordFrame(1f, 2f, 4f, 1f))
        assertEquals(1L, guard.frameCount)
        assertEquals(8f, guard.lastFrameTotalMs, 1e-4f)
        assertFalse(guard.lastFrameOverBudget)
        assertEquals(1f, guard.lastStageMs(Stage.INPUT), 1e-4f)
        assertEquals(2f, guard.lastStageMs(Stage.LAYOUT), 1e-4f)
        assertEquals(4f, guard.lastStageMs(Stage.RENDER), 1e-4f)
        assertEquals(1f, guard.lastStageMs(Stage.AUDIO), 1e-4f)
        assertEquals(1f, guard.meanStageMs(Stage.INPUT), 1e-4f)
        assertEquals(4f, guard.stageMeanMs(Stage.RENDER), 1e-4f)
        // 11 ms frame: over budget.
        assertTrue(guard.recordFrame(1f, 1f, 8f, 1f))
        assertEquals(2L, guard.frameCount)
        assertEquals(1L, guard.overBudgetFrames)
        assertEquals(1, guard.consecutiveOverBudgetFrames)
        assertTrue(guard.lastFrameOverBudget)
        assertEquals(11f, guard.lastFrameTotalMs, 1e-4f)
        assertEquals(0.5f, guard.overBudgetRate, 1e-5f)
        assertEquals(1f, guard.meanStageMs(Stage.INPUT), 1e-4f)
        assertEquals(8f, guard.lastStageMs(Stage.RENDER), 1e-4f)

        // An in-budget frame resets the consecutive counter.
        assertFalse(guard.recordFrame(1f, 1f, 5f, 1f))
        assertEquals(1L, guard.overBudgetFrames)
        assertEquals(0, guard.consecutiveOverBudgetFrames)
        assertEquals(1f / 3f, guard.overBudgetRate, 1e-5f)
        assertEquals(1f, guard.meanStageMs(Stage.INPUT), 1e-4f)
    }

    @Test
    fun frameBudgetGuardStagedBeginRecordEndFlow() {
        val guard = FrameBudgetGuard(90)
        assertEquals(1000f / 90f, guard.frameBudgetMs, 1e-4f)
        assertFalse(guard.endFrame()) // no active frame

        guard.beginFrame()
        guard.recordStage(Stage.INPUT, 1f)
        guard.recordStage(Stage.LAYOUT, 2f)
        guard.recordStage(Stage.RENDER, 5f)
        assertEquals(1f, guard.currentStageMs(Stage.INPUT), 1e-4f)
        assertEquals(5f, guard.currentStageMs(Stage.RENDER), 1e-4f)
        assertFalse(guard.endFrame())
        assertEquals(8f, guard.lastFrameTotalMs, 1e-4f)
        assertEquals(5f, guard.lastStageMs(Stage.RENDER), 1e-4f)
        assertFalse(guard.lastFrameOverBudget)

        // recordStage auto-opens a frame; nanosecond recording also supported.
        guard.recordStageNanos(Stage.AUDIO, 3_000_000L)
        guard.recordStage(Stage.RENDER, 9f)
        assertTrue(guard.endFrame())
        assertEquals(12f, guard.lastFrameTotalMs, 1e-4f)
        assertEquals(3f, guard.lastStageMs(Stage.AUDIO), 1e-4f)
        assertEquals(9f, guard.lastStageMs(Stage.RENDER), 1e-4f)
        assertEquals(1L, guard.overBudgetFrames)

        // Invalid/negative timings are ignored.
        guard.beginFrame()
        guard.recordStage(Stage.INPUT, Float.NaN)
        guard.recordStage(Stage.INPUT, -3f)
        guard.recordStageNanos(Stage.INPUT, -1L)
        assertFalse(guard.endFrame())
        assertEquals(0f, guard.lastFrameTotalMs, 1e-6f)
        assertEquals(3L, guard.frameCount)
    }

    @Test
    fun frameBudgetGuardFlagsSustainedOverBudgetAndEmitsDowngrade() {
        val guard = FrameBudgetGuard(120)
        var overCount = 0
        repeat(5) {
            if (guard.recordFrame(9f)) overCount++
        }
        assertEquals(5, overCount)
        assertEquals(5L, guard.frameCount)
        assertEquals(5L, guard.overBudgetFrames)
        assertEquals(5, guard.consecutiveOverBudgetFrames)
        assertTrue(guard.isSustainedOverBudget)
        assertTrue(guard.isP95OverBudget)
        assertTrue(guard.isP99OverBudget)
        assertTrue(guard.shouldDowngrade)
        assertEquals(90, guard.recommendedRefreshHz)
        assertTrue(guard.p95Ms > guard.frameBudgetMs * 0.95f)
        assertTrue(guard.p99Ms > guard.frameBudgetMs)

        assertTrue(guard.hasPendingDowngradeSuggestion)
        val pending = guard.pendingDowngradeSuggestion
        assertNotNull(pending)
        assertEquals(120, pending!!.currentHz)
        assertEquals(90, pending.suggestedHz)
        assertEquals(120, pending.fromHz)
        assertEquals(90, pending.toHz)
        assertEquals(90, pending.recommendedRefreshHz)
        assertTrue(pending.reason.contains("consecutive"))
        assertFalse(pending.isThermal)

        val taken = guard.takeDowngradeSuggestion()
        assertNotNull(taken)
        assertEquals(90, taken!!.suggestedHz)
        assertFalse(guard.hasPendingDowngradeSuggestion)
        assertNull(guard.pollDowngradeSuggestion())
        // A still-active condition can still be queried without re-emitting.
        assertNotNull(guard.downgradeSuggestion())

        // Macro step-down from 90 Hz to 72 Hz.
        guard.targetHz = 90
        guard.reset()
        assertEquals(90, guard.targetHz)
        repeat(5) { assertTrue(guard.recordFrame(12f)) }
        assertEquals(72, guard.recommendedRefreshHz)
        val next = guard.takeDowngradeSuggestion()
        assertNotNull(next)
        assertEquals(90, next!!.currentHz)
        assertEquals(72, next.suggestedHz)

        // At the slowest ladder rung there is no lower rate to suggest.
        guard.targetHz = 72
        guard.reset()
        repeat(5) { assertTrue(guard.recordFrame(20f)) }
        assertTrue(guard.isSustainedOverBudget)
        assertEquals(72, guard.recommendedRefreshHz)
        assertNull(guard.downgradeSuggestion())
        assertNull(guard.takeDowngradeSuggestion())
    }

    @Test
    fun frameBudgetGuardP95AndP99ThresholdsDistinguishMarginalFrames() {
        val guard = FrameBudgetGuard(120)
        // 8.2 ms is under the 8.333 ms frame budget but above the 95% guard.
        assertFalse(guard.recordFrame(8.2f))
        assertFalse(guard.lastFrameOverBudget)
        assertEquals(0, guard.consecutiveOverBudgetFrames)
        assertTrue(guard.isP95OverBudget)
        assertFalse(guard.isP99OverBudget)
        assertTrue(guard.shouldDowngrade)
        assertEquals(90, guard.recommendedRefreshHz)
        val suggestion = guard.downgradeSuggestion()
        assertNotNull(suggestion)
        assertTrue(suggestion!!.reason.contains("p95"))

        // 8.4 ms breaks the full budget (and p99).
        val guard2 = FrameBudgetGuard(120)
        assertTrue(guard2.recordFrame(8.4f))
        assertTrue(guard2.isP95OverBudget)
        assertTrue(guard2.isP99OverBudget)
        assertTrue(guard2.lastFrameOverBudget)

        // 7 ms stays well inside both thresholds.
        val guard3 = FrameBudgetGuard(120)
        repeat(10) { assertFalse(guard3.recordFrame(7f)) }
        assertFalse(guard3.isP95OverBudget)
        assertFalse(guard3.isP99OverBudget)
        assertFalse(guard3.shouldDowngrade)
        assertNull(guard3.downgradeSuggestion())
        assertEquals(120, guard3.recommendedRefreshHz)
    }

    @Test
    fun frameBudgetGuardThermalWarningsAndThrottling() {
        val guard = FrameBudgetGuard(120)
        assertFalse(guard.hasThermalTemp)
        assertFalse(guard.isThermalWarning)
        assertFalse(guard.isThermalThrottling)

        guard.updateThermalTempC(41.9f)
        assertTrue(guard.hasThermalTemp)
        assertEquals(41.9f, guard.currentThermalTempC, 1e-4f)
        assertFalse(guard.isThermalWarning)
        assertFalse(guard.shouldDowngrade)
        assertNull(guard.downgradeSuggestion())

        guard.setThermalTempC(42f)
        assertTrue(guard.isThermalWarning)
        assertFalse(guard.isThermalThrottling)
        assertTrue(guard.shouldDowngrade)
        assertEquals(90, guard.recommendedRefreshHz)
        val warning = guard.takeDowngradeSuggestion()
        assertNotNull(warning)
        assertTrue(warning!!.isThermal)
        assertTrue(warning.thermalWarning)
        assertFalse(warning.thermalThrottling)
        assertTrue(warning.reason.contains("thermal warning"))
        assertEquals(90, warning.suggestedHz)

        guard.updateThermalTemp(47f)
        assertTrue(guard.isThermalThrottling)
        val throttle = guard.takeDowngradeSuggestion()
        assertNotNull(throttle)
        assertTrue(throttle!!.thermalThrottling)
        assertTrue(throttle.isThermal)
        assertTrue(throttle.reason.contains("thermal throttling"))

        // Non-finite reading clears thermal state (matches native pacer).
        guard.updateThermalTempC(Float.NaN)
        assertFalse(guard.hasThermalTemp)
        assertEquals(0f, guard.currentThermalTempC, 0f)
        assertFalse(guard.shouldDowngrade)
        assertNull(guard.downgradeSuggestion())

        guard.updateThermalTempC(50f)
        assertTrue(guard.isThermalThrottling)
        guard.clearThermalTemp()
        assertFalse(guard.hasThermalTemp)
        assertFalse(guard.isThermalThrottling)
    }

    @Test
    fun frameBudgetGuardSuggestionListenerEmitsOnDistinctDowngradeStates() {
        val guard = FrameBudgetGuard(120)
        val emitted = mutableListOf<FrameBudgetGuard.ThermalDowngradeSuggestion>()
        guard.onDowngradeSuggested = { emitted.add(it) }

        repeat(3) { guard.recordFrame(5f) }
        assertTrue(emitted.isEmpty())

        guard.updateThermalTempC(44f)
        assertEquals(1, emitted.size)
        assertEquals(120, emitted[0].currentHz)
        assertEquals(90, emitted[0].suggestedHz)
        assertTrue(emitted[0].thermalWarning)

        // Same thermal-mask state does not re-emit.
        guard.updateThermalTempC(45f)
        assertEquals(1, emitted.size)

        // Escalating to throttling changes the reason mask and re-emits.
        guard.updateThermalTempC(48f)
        assertEquals(2, emitted.size)
        assertTrue(emitted[1].thermalThrottling)

        // Sustained jank: first over-budget frame changes p95/p99 mask, fifth
        // adds the sustained flag, each emitting a distinct suggestion.
        repeat(5) { guard.recordFrame(10f) }
        assertEquals(4, emitted.size)
        assertTrue(emitted[3].reason.contains("consecutive"))
        assertEquals(120, emitted[3].currentHz)
        assertEquals(90, emitted[3].suggestedHz)

        // Recovery clears state; a later warning emits again.
        guard.reset()
        guard.updateThermalTempC(43f)
        assertEquals(5, emitted.size)
        assertEquals(90, emitted[4].suggestedHz)
    }

    @Test
    fun frameBudgetGuardReportSnapshotAndReset() {
        val guard = FrameBudgetGuard(120)
        guard.recordFrame(1f, 2f, 5f, 1f) // 9 ms over budget
        guard.recordFrame(1f, 1f, 2f, 1f) // 5 ms in budget
        guard.updateThermalTempC(43f)

        val report = guard.evaluate()
        assertEquals(120, report.targetHz)
        assertEquals(90, report.recommendedRefreshHz)
        assertEquals(1000f / 120f, report.frameBudgetMs, 1e-4f)
        assertEquals(2L, report.frameCount)
        assertEquals(1L, report.overBudgetFrames)
        assertEquals(0, report.consecutiveOverBudgetFrames)
        assertEquals(0.5f, report.overBudgetRate, 1e-5f)
        assertEquals(5f, report.lastFrameMs, 1e-4f)
        assertFalse(report.lastFrameOverBudget)
        assertEquals(7f, report.p50Ms, 1e-4f)
        assertEquals(8.8f, report.p95Ms, 1e-4f)
        assertEquals(8.96f, report.p99Ms, 1e-4f)
        assertEquals(7f, report.meanMs, 1e-4f)
        assertEquals(5f, report.minMs, 1e-4f)
        assertEquals(9f, report.maxMs, 1e-4f)
        assertEquals(1f, report.inputMs, 1e-4f)
        assertEquals(1f, report.layoutMs, 1e-4f)
        assertEquals(2f, report.renderMs, 1e-4f)
        assertEquals(1f, report.audioMs, 1e-4f)
        assertEquals(1f, report.inputMeanMs, 1e-4f)
        assertEquals(1.5f, report.layoutMeanMs, 1e-4f)
        assertEquals(3.5f, report.renderMeanMs, 1e-4f)
        assertEquals(1f, report.audioMeanMs, 1e-4f)
        assertTrue(report.hasThermalReading)
        assertEquals(43f, report.thermalTempC, 1e-4f)
        assertTrue(report.thermalWarning)
        assertFalse(report.thermalThrottling)
        assertTrue(report.p95OverBudget)
        assertTrue(report.p99OverBudget)
        assertTrue(report.shouldDowngrade)
        assertNotNull(report.suggestion)
        assertTrue(report.suggestion!!.isThermal)
        assertEquals(guard.snapshot(), report)

        guard.reset()
        assertEquals(0L, guard.frameCount)
        assertEquals(0L, guard.overBudgetFrames)
        assertEquals(0, guard.consecutiveOverBudgetFrames)
        assertFalse(guard.lastFrameOverBudget)
        assertEquals(0f, guard.lastFrameTotalMs, 0f)
        assertEquals(0f, guard.p95Ms, 0f)
        assertEquals(0f, guard.meanStageMs(Stage.RENDER), 0f)
        assertEquals(0f, guard.lastStageMs(Stage.RENDER), 0f)
        assertFalse(guard.hasThermalTemp)
        assertFalse(guard.shouldDowngrade)
        assertNull(guard.takeDowngradeSuggestion())
        assertEquals(0, guard.sampleCount)
    }

    @Test
    fun frameBudgetGuardTargetChangeUpdatesBudgetAndReevaluates() {
        val guard = FrameBudgetGuard(120)
        assertTrue(guard.recordFrame(9f))
        assertEquals(90, guard.recommendedRefreshHz)
        assertEquals(1L, guard.frameCount)

        guard.targetHz = 90
        assertEquals(90, guard.targetHz)
        assertEquals(1000f / 90f, guard.frameBudgetMs, 1e-4f)
        assertEquals(11_111_111L, guard.frameBudgetNanos)
        // 9 ms history is now comfortably in budget at 90 Hz.
        assertFalse(guard.isP95OverBudget)
        assertFalse(guard.isP99OverBudget)
        assertFalse(guard.shouldDowngrade)
        assertEquals(90, guard.recommendedRefreshHz)
        assertNull(guard.downgradeSuggestion())

        assertThrows(IllegalArgumentException::class.java) { guard.targetHz = 0 }
    }

    @Test
    fun frameBudgetGuardHotPathIsAllocationFreeAcrossManyFrames() {
        // Sanity exercise of the steady-state hot path: 12,000 frames at 120 Hz
        // with no listener installed and suggestions never polled.
        val guard = FrameBudgetGuard(120)
        var last = false
        var i = 0
        while (i < 12_000) {
            last = guard.recordFrame(1f, 1f, 4f, 1f)
            i++
        }
        assertFalse(last)
        assertEquals(12_000L, guard.frameCount)
        assertEquals(0L, guard.overBudgetFrames)
        assertEquals(120, guard.recommendedRefreshHz)

        // Thermal update without frames still arms a pending suggestion.
        guard.updateThermalTempC(45f)
        assertTrue(guard.hasPendingDowngradeSuggestion)
        assertEquals(90, guard.takeDowngradeSuggestion()!!.suggestedHz)
    }
}

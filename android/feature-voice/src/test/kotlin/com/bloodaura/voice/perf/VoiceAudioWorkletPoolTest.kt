package com.bloodaura.voice.perf

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceAudioWorkletPoolTest {

    // ------------------------------------------------------------------ defaults / construction

    @Test
    fun defaultPoolUses20msFramesAt24kAnd48k() {
        val pool = VoiceAudioWorkletPool()
        assertEquals(16, pool.capacity)
        assertEquals(480, pool.floatChunkSamples)
        assertEquals(960, pool.shortChunkSamples)
        assertTrue(pool.wipeOnRelease)

        val metrics = pool.metrics()
        assertEquals(16, metrics.floatCapacity)
        assertEquals(16, metrics.shortCapacity)
        assertEquals(480, metrics.floatChunkSamples)
        assertEquals(960, metrics.shortChunkSamples)
        assertEquals(16, metrics.floatAvailable)
        assertEquals(16, metrics.shortAvailable)
        assertEquals(0, metrics.floatInUse)
        assertEquals(0, metrics.shortInUse)
        assertEquals(0L, metrics.hits)
        assertEquals(0L, metrics.misses)
        assertEquals(0.0, metrics.hitRate, 0.0)
        assertEquals(0, metrics.highWatermark)
        assertTrue(metrics.wipeOnRelease)

        val f = pool.acquireFloat()
        val s = pool.acquireShort()
        assertEquals(480, f.size)
        assertEquals(960, s.size)
        assertTrue(f.all { it == 0f })
        assertTrue(s.all { it == 0.toShort() })
        assertTrue(pool.releaseFloat(f))
        assertTrue(pool.releaseShort(s))
    }

    @Test
    fun invalidConstructionArgumentsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { VoiceAudioWorkletPool(capacity = 0) }
        assertThrows(IllegalArgumentException::class.java) { VoiceAudioWorkletPool(capacity = -2) }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceAudioWorkletPool(floatChunkSamples = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VoiceAudioWorkletPool(shortChunkSamples = -1)
        }
    }

    // ------------------------------------------------------------------ acquire / release / reuse

    @Test
    fun floatAcquireReleaseReusesSameSlabBufferWithHitTelemetry() {
        val pool = VoiceAudioWorkletPool(capacity = 2, floatChunkSamples = 8, shortChunkSamples = 16)
        val first = pool.acquireFloat()
        val second = pool.acquireFloat()
        assertNotSame(first, second)

        var metrics = pool.metrics()
        assertEquals(2L, metrics.floatHits)
        assertEquals(0L, metrics.floatMisses)
        assertEquals(2, metrics.floatInUse)
        assertEquals(0, metrics.floatAvailable) // both slab buffers are checked out
        assertEquals(2, metrics.floatHighWatermark)
        assertTrue(pool.isFloatInUse(first))
        assertFalse(pool.isFloatInUse(FloatArray(8)))

        assertTrue(pool.releaseFloat(first))
        assertFalse(pool.isFloatInUse(first))
        metrics = pool.metrics()
        assertEquals(1, metrics.floatInUse)
        assertEquals(1, metrics.floatAvailable)
        assertEquals(1L, metrics.wipedChunks)

        val reused = pool.acquireFloat()
        assertSame(first, reused)
        metrics = pool.metrics()
        assertEquals(3L, metrics.floatHits)
        assertEquals(0L, metrics.floatMisses)
        assertEquals(1.0, metrics.floatHitRate, 0.0)
        assertEquals(16, pool.acquireShort().size)
        assertEquals(8, reused.size)
    }

    @Test
    fun shortAcquireReleaseReusesSameSlabBufferWithHitTelemetry() {
        val pool = VoiceAudioWorkletPool(capacity = 3, shortChunkSamples = 64)
        val a = pool.acquireShort()
        val b = pool.acquireShort()
        assertNotSame(a, b)
        assertEquals(64, a.size)
        assertEquals(2L, pool.metrics().shortHits)
        assertTrue(pool.releaseShort(a))
        val aAgain = pool.acquireShort()
        assertSame(a, aAgain)
        val metrics = pool.metrics()
        assertEquals(3L, metrics.shortHits)
        assertEquals(0L, metrics.shortMisses)
        assertEquals(1.0, metrics.shortHitRate, 0.0)
        assertEquals(2, metrics.shortInUse)
        assertEquals(1, metrics.shortAvailable)
        assertTrue(metrics.highWatermark >= 2)
        assertTrue(pool.releaseShort(aAgain))
        assertTrue(pool.releaseShort(b))
        assertEquals(0, pool.metrics().shortInUse)
        assertEquals(3, pool.metrics().shortAvailable)
    }

    @Test
    fun exhaustedPoolMissesAllocatesFallbackAndCapsFreeSlabOnRelease() {
        val pool = VoiceAudioWorkletPool(capacity = 2, floatChunkSamples = 4, shortChunkSamples = 6)
        val f1 = pool.acquireFloat()
        val f2 = pool.acquireFloat()
        val f3 = pool.acquireFloat()
        assertEquals(3, setOf(f1, f2, f3).size)

        var metrics = pool.metrics()
        assertEquals(2L, metrics.floatHits)
        assertEquals(1L, metrics.floatMisses)
        assertEquals(3, metrics.floatInUse)
        assertEquals(0, metrics.floatAvailable)
        assertEquals(3, metrics.floatHighWatermark)
        assertEquals(3, metrics.highWatermark)
        assertEquals(3, metrics.totalHighWatermark)
        assertEquals(3L, metrics.totalAcquisitions)
        assertFalse(metrics.isZeroAllocationSteadyState)

        assertTrue(pool.releaseFloat(f3))
        assertTrue(pool.releaseFloat(f2))
        assertTrue(pool.releaseFloat(f1))
        metrics = pool.metrics()
        assertEquals(0, metrics.floatInUse)
        assertEquals(2, metrics.floatAvailable) // fixed slab never grows past capacity
        assertEquals(1L, metrics.droppedReleases)
        assertEquals(0L, metrics.doubleReleaseRejections)

        // A subsequent acquire is served from the retained slab and does not allocate.
        val after = pool.acquireFloat()
        assertEquals(4, after.size)
        assertEquals(3L, pool.metrics().floatHits)
        assertEquals(1L, pool.metrics().floatMisses)
        assertTrue(pool.releaseFloat(after))
    }

    @Test
    fun shortPoolMissAndHighWatermarkAreTrackedSeparately() {
        val pool = VoiceAudioWorkletPool(capacity = 1, shortChunkSamples = 4)
        val s1 = pool.acquireShort()
        val s2 = pool.acquireShort()
        val metrics = pool.metrics()
        assertEquals(1L, metrics.shortHits)
        assertEquals(1L, metrics.shortMisses)
        assertEquals(2, metrics.shortHighWatermark)
        assertEquals(0, metrics.floatHighWatermark)
        // Per-type max is 2 because both short buffers are checked out.
        assertEquals(2, metrics.highWatermark)
        assertEquals(2, metrics.totalHighWatermark)
        assertTrue(pool.releaseShort(s1))
        assertTrue(pool.releaseShort(s2))
    }

    // ------------------------------------------------------------------ privacy / zero wipe

    @Test
    fun wipeOnReleaseZeroesEntireFloatAndShortBuffersBeforeReuse() {
        val pool = VoiceAudioWorkletPool(capacity = 1, floatChunkSamples = 12, shortChunkSamples = 10)
        val f = pool.acquireFloat()
        for (i in f.indices) f[i] = 0.25f * (i + 1)
        f[f.lastIndex] = -0.75f
        assertTrue(pool.releaseFloat(f))
        assertTrue("released float buffer must be zeroed", f.all { it == 0f })
        assertEquals(1L, pool.metrics().wipedChunks)

        val fReused = pool.acquireFloat()
        assertSame(f, fReused)
        assertTrue("reused float buffer must be zeroed", fReused.all { it == 0f })

        val s = pool.acquireShort()
        for (i in s.indices) s[i] = (1000 + i * 777).toShort()
        s[s.lastIndex] = Short.MIN_VALUE
        assertTrue(pool.releaseShort(s))
        assertTrue("released short buffer must be zeroed", s.all { it == 0.toShort() })
        assertEquals(2L, pool.metrics().wipedChunks)

        val sReused = pool.acquireShort()
        assertSame(s, sReused)
        assertTrue("reused short buffer must be zeroed", sReused.all { it == 0.toShort() })
    }

    @Test
    fun overflowReleasedBuffersAreStillWipedEvenWhenDroppedFromSlab() {
        val pool = VoiceAudioWorkletPool(capacity = 1, floatChunkSamples = 8, shortChunkSamples = 8)
        val held = pool.acquireFloat()
        val overflow = pool.acquireFloat()
        assertNotSame(held, overflow)
        overflow.fill(0.9f)
        assertTrue(pool.releaseFloat(overflow))
        assertTrue(overflow.all { it == 0f })
        assertTrue(pool.releaseFloat(held))
        val metrics = pool.metrics()
        assertEquals(2L, metrics.wipedChunks)
        assertEquals(1L, metrics.droppedReleases)
    }

    @Test
    fun wipeOnReleaseDisabledPreservesDataForReuse() {
        val pool = VoiceAudioWorkletPool(
            capacity = 1,
            floatChunkSamples = 4,
            shortChunkSamples = 4,
            wipeOnRelease = false,
        )
        val f = pool.acquireFloat()
        f[1] = 0.5f
        assertTrue(pool.releaseFloat(f))
        assertEquals(0.5f, f[1], 0f)
        val fAgain = pool.acquireFloat()
        assertSame(f, fAgain)
        assertEquals(0.5f, fAgain[1], 0f)
        assertEquals(0L, pool.metrics().wipedChunks)
        assertFalse(pool.metrics().wipeOnRelease)

        val s = pool.acquireShort()
        s[2] = 12345
        assertTrue(pool.releaseShort(s))
        assertEquals(12345.toShort(), pool.acquireShort()[2])
        assertEquals(0L, pool.metrics().wipedChunks)
    }

    @Test
    fun wipeFreeBuffersZeroesRetainedSlabContents() {
        val pool = VoiceAudioWorkletPool(capacity = 2, floatChunkSamples = 4, shortChunkSamples = 4)
        val f = pool.acquireFloat()
        f[0] = 0.9f
        val s = pool.acquireShort()
        s[0] = 9999
        assertTrue(pool.releaseFloat(f))
        assertTrue(pool.releaseShort(s))
        // Scrubbing free buffers after a release keeps the slab clean even if wipe
        // semantics are later bypassed by a test hook or future reuse path.
        pool.wipeFreeBuffers()
        val reusedF = pool.acquireFloat()
        val reusedS = pool.acquireShort()
        assertTrue(reusedF.all { it == 0f })
        assertTrue(reusedS.all { it == 0.toShort() })
    }

    // ------------------------------------------------------------------ double release guard

    @Test
    fun doubleReleaseOfFloatIsRejectedWithoutDuplicatingBuffer() {
        val pool = VoiceAudioWorkletPool(capacity = 1, floatChunkSamples = 4, shortChunkSamples = 4)
        val f = pool.acquireFloat()
        assertTrue(pool.releaseFloat(f))
        assertFalse("second release must be rejected", pool.releaseFloat(f))
        assertFalse(pool.releaseFloat(f))
        var metrics = pool.metrics()
        assertEquals(2L, metrics.doubleReleaseRejections)
        assertEquals(2L, metrics.doubleReleaseCount)
        assertEquals(0, metrics.floatInUse)
        assertEquals(1, metrics.floatAvailable)

        // The slab must still contain exactly one buffer: the first reacquire is a hit,
        // the second must miss instead of handing out the same array twice.
        val a = pool.acquireFloat()
        assertSame(f, a)
        val b = pool.acquireFloat()
        assertNotSame(a, b)
        metrics = pool.metrics()
        assertEquals(2L, metrics.floatHits)
        assertEquals(1L, metrics.floatMisses)
        assertEquals(2, metrics.floatInUse)
    }

    @Test
    fun doubleReleaseOfShortAndForeignBuffersAreRejected() {
        val pool = VoiceAudioWorkletPool(capacity = 2, shortChunkSamples = 4, floatChunkSamples = 4)
        val s = pool.acquireShort()
        assertTrue(pool.releaseShort(s))
        assertFalse(pool.releaseShort(s))
        assertFalse(pool.releaseFloat(FloatArray(4)))
        assertFalse(pool.releaseShort(ShortArray(4)))
        val metrics = pool.metrics()
        assertEquals(3L, metrics.doubleReleaseRejections)
        assertEquals(0, metrics.shortInUse)
        assertEquals(0, metrics.floatInUse)
    }

    @Test
    fun staleReleaseAfterReacquireDoesNotCorruptPoolAccounting() {
        val pool = VoiceAudioWorkletPool(capacity = 1, floatChunkSamples = 4, shortChunkSamples = 4)
        val first = pool.acquireFloat()
        assertTrue(pool.releaseFloat(first))
        val second = pool.acquireFloat()
        assertSame(first, second)
        // Releasing the live checkout succeeds once; a stale duplicate fails.
        assertTrue(pool.releaseFloat(second))
        assertFalse(pool.releaseFloat(first))
        assertEquals(1L, pool.metrics().doubleReleaseRejections)
        assertEquals(1, pool.metrics().floatAvailable)
    }

    // ------------------------------------------------------------------ converters

    @Test
    fun floatToPcm16ClampsRailsRejectsNanAndRoundsToNearest() {
        val pool = VoiceAudioWorkletPool(capacity = 2)
        val src = floatArrayOf(
            0f, 0.5f, -0.5f, 0.25f, -0.25f,
            1f, -1f, 1.5f, -1.5f, Float.NaN,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.99999f, -0.99999f,
        )
        val dst = ShortArray(src.size + 2) { 777 }
        pool.floatToPcm16(src, dst, src.size)
        assertEquals(0, dst[0].toInt())
        assertEquals(16384, dst[1].toInt())
        assertEquals(-16384, dst[2].toInt())
        assertEquals(8192, dst[3].toInt())
        assertEquals(-8192, dst[4].toInt())
        assertEquals(32767, dst[5].toInt())
        assertEquals(-32768, dst[6].toInt())
        assertEquals(32767, dst[7].toInt())
        assertEquals(-32768, dst[8].toInt())
        assertEquals(0, dst[9].toInt()) // NaN -> silence
        assertEquals(32767, dst[10].toInt())
        assertEquals(-32768, dst[11].toInt())
        assertEquals(32767, dst[12].toInt())
        assertEquals(-32768, dst[13].toInt())
        assertEquals(777, dst[14].toInt()) // untouched tail
        assertEquals(777, dst[15].toInt())

        // Top-level converter matches pool member converter.
        val topDst = ShortArray(src.size)
        floatToPcm16(src, topDst, src.size)
        assertEquals(dst.take(src.size), topDst.toList())
    }

    @Test
    fun pcm16ToFloatNormalizesFullScaleRangeWithoutAllocation() {
        val pool = VoiceAudioWorkletPool(capacity = 2)
        val src = shortArrayOf(0, 16384, -16384, 32767, -32768, 1, -1)
        val dst = FloatArray(src.size + 1) { 123f }
        pool.pcm16ToFloat(src, dst, src.size)
        assertEquals(0f, dst[0], 0f)
        assertEquals(0.5f, dst[1], 0f)
        assertEquals(-0.5f, dst[2], 0f)
        assertEquals(32767f / 32768f, dst[3], 0f)
        assertEquals(-1f, dst[4], 0f)
        assertEquals(1f / 32768f, dst[5], 0f)
        assertEquals(-1f / 32768f, dst[6], 0f)
        assertEquals(123f, dst[7], 0f)

        val topDst = FloatArray(src.size)
        pcm16ToFloat(src, topDst, src.size)
        assertEquals(dst.take(src.size), topDst.toList())
    }

    @Test
    fun roundTripFloatToPcm16AndBackStaysWithinOneLsb() {
        val pool = VoiceAudioWorkletPool(capacity = 2, floatChunkSamples = 1024, shortChunkSamples = 1024)
        val sampleCount = 1001
        val src = FloatArray(sampleCount) { index ->
            val t = index / (sampleCount - 1f)
            // Sweep from just under -1 through 0 to just under +1.
            (t * 2f - 1f) * 0.999f
        }
        val pcm = ShortArray(sampleCount)
        val decoded = FloatArray(sampleCount)
        pool.floatToPcm16(src, pcm, sampleCount)
        pool.pcm16ToFloat(pcm, decoded, sampleCount)

        val maxError = 1f / 32768f + 1e-7f
        for (i in 0 until sampleCount) {
            assertEquals("sample $i roundtrip", src[i], decoded[i], maxError)
        }

        // Exact dyadic amplitudes and rails survive the roundtrip at full precision.
        val exact = floatArrayOf(0f, 0.25f, -0.25f, 0.5f, -0.5f, 0.75f, -0.75f, -1f)
        val exactPcm = ShortArray(exact.size)
        val exactBack = FloatArray(exact.size)
        pool.floatToPcm16(exact, exactPcm, exact.size)
        pool.pcm16ToFloat(exactPcm, exactBack, exact.size)
        for (i in exact.indices) {
            assertEquals(exact[i], exactBack[i], 0f)
        }
        // +1.0 clamps to the positive rail, one LSB below unity on decode.
        val one = floatArrayOf(1f)
        val onePcm = ShortArray(1)
        val oneBack = FloatArray(1)
        pool.floatToPcm16(one, onePcm, 1)
        pool.pcm16ToFloat(onePcm, oneBack, 1)
        assertEquals(32767.toShort(), onePcm[0])
        assertEquals(32767f / 32768f, oneBack[0], 0f)
    }

    @Test
    fun convertersDefaultToShorterLengthAndValidateCount() {
        val pool = VoiceAudioWorkletPool(capacity = 1)
        val src = floatArrayOf(0.5f, -0.5f, 1f, -1f)
        val dst = ShortArray(2) { 55 }
        pool.floatToPcm16(src, dst)
        assertEquals(16384.toShort(), dst[0])
        assertEquals((-16384).toShort(), dst[1])

        val srcF = ShortArray(2) { 16384 }
        val dstS = FloatArray(4) { 9f }
        pool.pcm16ToFloat(srcF, dstS)
        assertEquals(0.5f, dstS[0], 0f)
        assertEquals(0.5f, dstS[1], 0f)
        assertEquals(9f, dstS[2], 0f)

        assertThrows(IllegalArgumentException::class.java) {
            pool.floatToPcm16(FloatArray(2), ShortArray(2), -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.floatToPcm16(FloatArray(2), ShortArray(2), 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.pcm16ToFloat(ShortArray(2), FloatArray(1), 2)
        }
    }

    // ------------------------------------------------------------------ peak / RMS metering

    @Test
    fun floatEnergyMeterComputesPeakAndRmsInOneReading() {
        val pool = VoiceAudioWorkletPool(capacity = 1)
        val constant = floatArrayOf(0.5f, -0.5f, 0.5f, -0.5f)
        val reading = pool.measureEnergy(constant)
        assertEquals(0.5f, reading.peak, 1e-7f)
        assertEquals(0.5f, reading.rms, 1e-7f)
        assertEquals(4, reading.sampleCount)
        assertEquals(0, reading.clippedSampleCount)
        assertEquals(0, reading.nanSampleCount)
        assertEquals(0.25, reading.energy, 1e-6)
        assertFalse(reading.isSilent)
        assertEquals(20.0 * log10(0.5), reading.peakDbfs, 1e-6)
        assertEquals(20.0 * log10(0.5), reading.rmsDbfs, 1e-6)
        assertEquals(reading, pool.measureFloat(constant))
        assertEquals(reading, pool.meterFloat(constant))
    }

    @Test
    fun sineWaveEnergyMatchesTheoreticalPeakAndRms() {
        val pool = VoiceAudioWorkletPool(capacity = 1)
        val count = 480
        val amplitude = 0.8f
        val samples = FloatArray(count) { i ->
            (amplitude * sin(2.0 * PI * 1000.0 * i / 24_000.0)).toFloat()
        }
        val reading = pool.measureEnergy(samples, count)
        assertEquals(count, reading.sampleCount)
        assertEquals(amplitude.toDouble(), reading.peak.toDouble(), 0.01)
        assertEquals(
            (amplitude / sqrt(2.0)).toDouble(),
            reading.rms.toDouble(),
            0.005,
        )
        assertEquals(0, reading.nanSampleCount)
        assertEquals(0, reading.clippedSampleCount)
    }

    @Test
    fun floatEnergyMeterRejectsNanCountsClipsAndRespectsCountRange() {
        val pool = VoiceAudioWorkletPool(capacity = 1)
        val samples = floatArrayOf(0.5f, Float.NaN, -0.25f, 0.5f, 2f, Float.NEGATIVE_INFINITY)
        val reading = pool.measureEnergy(samples, 4)
        assertEquals(4, reading.sampleCount)
        assertEquals(1, reading.nanSampleCount)
        assertEquals(0.5f, reading.peak, 1e-7f)
        // sum squares = 0.25 + 0 + 0.0625 + 0.25 = 0.5625 -> /4 = 0.140625.
        assertEquals(sqrt(0.140625).toFloat(), reading.rms, 1e-6f)
        assertEquals(0, reading.clippedSampleCount)

        val clipped = pool.measureEnergy(samples, samples.size)
        assertEquals(6, clipped.sampleCount)
        assertEquals(2, clipped.clippedSampleCount) // 2f and -Infinity
        assertEquals(Float.POSITIVE_INFINITY, clipped.peak, 0f)

        val empty = pool.measureEnergy(samples, 0)
        assertEquals(AudioEnergyMetrics(), empty)
        assertTrue(empty.isSilent)
        assertEquals(Double.NEGATIVE_INFINITY, empty.peakDbfs, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, empty.rmsDbfs, 0.0)
    }

    @Test
    fun pcm16EnergyMeterNormalizesPeakRmsAndCountsRails() {
        val pool = VoiceAudioWorkletPool(capacity = 1)
        val constant = shortArrayOf(16384, -16384, 16384, -16384)
        val reading = pool.measurePcm16Energy(constant)
        assertEquals(0.5f, reading.peak, 1e-6f)
        assertEquals(0.5f, reading.rms, 1e-6f)
        assertEquals(4, reading.sampleCount)
        assertEquals(0, reading.clippedSampleCount)
        assertEquals(0, reading.nanSampleCount)
        assertEquals(reading, pool.measureShort(constant))
        assertEquals(reading, pool.meterPcm16(constant))

        val rails = shortArrayOf(32767, -32768, 0, 0)
        val railReading = pool.measurePcm16Energy(rails)
        assertEquals(1.0f, railReading.peak, 0f) // |-32768| / 32768
        assertEquals(2, railReading.clippedSampleCount)
        val expectedRms = sqrt(
            (32767.0 / 32768.0) * (32767.0 / 32768.0) + 1.0,
        ) / sqrt(4.0)
        assertEquals(expectedRms, railReading.rms.toDouble(), 1e-6)

        val partial = pool.measurePcm16Energy(shortArrayOf(16384, 16384), 1)
        assertEquals(1, partial.sampleCount)
        assertEquals(0.5f, partial.rms, 1e-6f)

        assertThrows(IllegalArgumentException::class.java) {
            pool.measurePcm16Energy(constant, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.measurePcm16Energy(constant, 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.measureEnergy(floatArrayOf(0f), 2)
        }
    }

    // ------------------------------------------------------------------ metrics / serialization

    @Test
    fun metricsSnapshotIsStableAndResetMetricsZeroesCountersKeepingLiveState() {
        val pool = VoiceAudioWorkletPool(capacity = 2, floatChunkSamples = 4, shortChunkSamples = 4)
        val held = pool.acquireFloat()
        val f2 = pool.acquireFloat()
        val f3 = pool.acquireFloat() // miss, high watermark 3
        pool.releaseFloat(f2)
        pool.releaseFloat(f2) // double release rejection
        pool.releaseFloat(f3)

        var metrics = pool.metrics()
        assertEquals(2L, metrics.floatHits)
        assertEquals(1L, metrics.floatMisses)
        assertEquals(1L, metrics.doubleReleaseRejections)
        assertEquals(1, metrics.floatInUse)
        assertEquals(2, metrics.floatAvailable)
        assertEquals(3, metrics.floatHighWatermark)
        assertEquals(3, metrics.totalHighWatermark)
        assertEquals(3L, metrics.totalAcquisitions)
        assertFalse(metrics.isZeroAllocationSteadyState)

        // Snapshot is a value and does not mutate after later pool activity.
        val snapshot = pool.snapshot()
        pool.releaseFloat(held)
        assertEquals(1, snapshot.floatInUse)
        assertEquals(0, pool.metrics().floatInUse)

        val reset = pool.resetMetrics()
        assertEquals(0L, reset.floatHits)
        assertEquals(0L, reset.floatMisses)
        assertEquals(0L, reset.doubleReleaseRejections)
        assertEquals(0L, reset.wipedChunks)
        assertEquals(0L, reset.droppedReleases)
        assertEquals(0, reset.floatInUse)
        assertEquals(0, reset.floatHighWatermark)
        assertEquals(2, reset.floatAvailable)

        // Without any acquisition, hit rate is defined as 0.0.
        assertEquals(0.0, reset.hitRate, 0.0)
        pool.acquireShort()
        assertEquals(1.0, pool.metrics().shortHitRate, 0.0)
    }

    @Test
    fun metricsAndEnergyReadingsRoundTripThroughKotlinxSerialization() {
        val pool = VoiceAudioWorkletPool(capacity = 3, floatChunkSamples = 480, shortChunkSamples = 960)
        repeat(4) {
            val f = pool.acquireFloat()
            val s = pool.acquireShort()
            f[0] = 0.5f
            s[0] = 16384
            pool.releaseFloat(f)
            pool.releaseShort(s)
        }
        val metrics = pool.metrics()
        val metricsJson = Json.encodeToString(AudioPoolMetrics.serializer(), metrics)
        val decodedMetrics = Json.decodeFromString(AudioPoolMetrics.serializer(), metricsJson)
        assertEquals(metrics, decodedMetrics)
        assertEquals(4L, metrics.floatHits)
        assertEquals(0L, metrics.floatMisses)
        assertEquals(4L, metrics.shortHits)
        assertTrue(metricsJson.contains("\"floatHits\":4"))
        assertTrue(metricsJson.contains("\"shortHits\":4"))
        assertTrue(metricsJson.contains("\"wipedChunks\":8"))

        val one = pool.acquireFloat()
        one[0] = 0.5f
        val energy = pool.measureEnergy(one)
        pool.releaseFloat(one)
        val energyJson = Json.encodeToString(AudioEnergyMetrics.serializer(), energy)
        val decodedEnergy = Json.decodeFromString(AudioEnergyMetrics.serializer(), energyJson)
        assertEquals(energy, decodedEnergy)
        assertEquals(0.5f, decodedEnergy.peak, 1e-7f)
        assertEquals(480, decodedEnergy.sampleCount)
    }

    @Test
    fun audioEnergyMetricsKnownDbfsValues() {
        val halfJson = Json.encodeToString(
            AudioEnergyMetrics.serializer(),
            AudioEnergyMetrics(peak = 0.5f, rms = 0.5f, sampleCount = 10),
        )
        assertTrue(halfJson.contains("\"peak\":0.5"))
        assertEquals(-6.020599913, AudioEnergyMetrics.amplitudeToDbfs(0.5f), 1e-6)
        assertEquals(0.0, AudioEnergyMetrics.amplitudeToDbfs(1.0f), 1e-9)
        assertEquals(Double.NEGATIVE_INFINITY, AudioEnergyMetrics.amplitudeToDbfs(0f), 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, AudioEnergyMetrics.amplitudeToDbfs(Float.NaN), 0.0)
    }

    // ------------------------------------------------------------------ concurrency stress

    @Test
    fun multiThreadedAcquireReleaseStressKeepsPoolConsistentAndWiped() {
        val capacity = 4
        val pool = VoiceAudioWorkletPool(
            capacity = capacity,
            floatChunkSamples = 480,
            shortChunkSamples = 960,
        )
        val threadCount = 8
        val iterations = 400
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val successfulReleases = AtomicInteger(0)
        val executor = Executors.newFixedThreadPool(threadCount)

        try {
            repeat(threadCount) { threadId ->
                executor.execute {
                    try {
                        startGate.await()
                        for (round in 0 until iterations) {
                            val f = pool.acquireFloat()
                            val s = pool.acquireShort()
                            check(f.size == 480) { "unexpected float size ${f.size}" }
                            check(s.size == 960) { "unexpected short size ${s.size}" }
                            // Every checkout must arrive zeroed (fresh or previously wiped).
                            if (f.any { it != 0f }) error("float checkout not zeroed")
                            if (s.any { it != 0.toShort() }) error("short checkout not zeroed")

                            val marker = ((threadId + 1) * 101 + round) / 1000f
                            f[0] = marker
                            f[f.lastIndex] = -marker
                            s[0] = (threadId * 1000 + round).toShort()
                            s[s.lastIndex] = Short.MIN_VALUE

                            // Exercise converters/metering on checked-out buffers concurrently.
                            val pcm = ShortArray(64)
                            val back = FloatArray(64)
                            pool.floatToPcm16(f, pcm, 64)
                            pool.pcm16ToFloat(pcm, back, 64)
                            val reading = pool.measureEnergy(f)
                            check(reading.sampleCount == 480)

                            if (!pool.releaseFloat(f)) error("float release unexpectedly rejected")
                            if (!pool.releaseShort(s)) error("short release unexpectedly rejected")
                            successfulReleases.addAndGet(2)
                        }
                    } catch (t: Throwable) {
                        failures.add(t)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("stress workers timed out", doneGate.await(30, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        val failure = failures.firstOrNull()
        if (failure != null) throw AssertionError("worker failed", failure)

        assertEquals(threadCount * iterations * 2, successfulReleases.get())
        val metrics = pool.metrics()
        assertEquals(0, metrics.floatInUse)
        assertEquals(0, metrics.shortInUse)
        assertEquals(0, metrics.totalInUse)
        assertEquals(capacity, metrics.floatAvailable)
        assertEquals(capacity, metrics.shortAvailable)
        assertEquals(0L, metrics.doubleReleaseRejections)
        // Every buffer is checked back in at quiescence: the slab retains `capacity`
        // buffers and each fallback allocation beyond that is wiped and dropped.
        assertEquals(metrics.misses, metrics.droppedReleases)
        assertEquals((threadCount * iterations).toLong(), metrics.totalAcquisitions / 2)
        assertEquals(metrics.totalAcquisitions, metrics.floatHits + metrics.floatMisses + metrics.shortHits + metrics.shortMisses)
        assertEquals(metrics.floatHits + metrics.floatMisses, (threadCount * iterations).toLong())
        assertEquals(metrics.shortHits + metrics.shortMisses, (threadCount * iterations).toLong())
        assertTrue(metrics.floatHighWatermark in 1..threadCount)
        assertTrue(metrics.shortHighWatermark in 1..threadCount)
        assertTrue(metrics.totalHighWatermark in 2..(threadCount * 2))
        assertTrue(metrics.wipedChunks >= (threadCount * iterations).toLong())
    }

    @Test
    fun concurrentDoubleReleaseNeverDuplicatesABuffer() {
        val pool = VoiceAudioWorkletPool(capacity = 1, floatChunkSamples = 4, shortChunkSamples = 4)
        val buffer = pool.acquireFloat()
        val threads = 8
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        val successes = AtomicInteger(0)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val executor = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) {
                executor.execute {
                    try {
                        startGate.await()
                        if (pool.releaseFloat(buffer)) successes.incrementAndGet()
                    } catch (t: Throwable) {
                        failures.add(t)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
        if (failures.isNotEmpty()) throw AssertionError("release race failed", failures.first())
        assertEquals(1, successes.get())
        val metrics = pool.metrics()
        assertEquals((threads - 1).toLong(), metrics.doubleReleaseRejections)
        assertEquals(1, metrics.floatAvailable)
        assertEquals(0, metrics.floatInUse)
        assertTrue(abs(metrics.hitRate) <= 1.0)
    }
}

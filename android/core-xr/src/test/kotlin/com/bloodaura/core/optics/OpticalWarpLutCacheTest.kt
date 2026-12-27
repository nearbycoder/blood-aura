package com.bloodaura.core.optics

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OpticalWarpLutCacheTest {

    private fun config(
        ipdMm: Float = OpticalWarpConfig.IPD_NOMINAL_MM,
        eyeReliefMm: Float = OpticalWarpConfig.EYE_RELIEF_NOMINAL_MM,
        gridResolution: Int = OpticalWarpConfig.DEFAULT_GRID_RESOLUTION,
    ): OpticalWarpConfig = OpticalWarpConfig(
        ipdMm = ipdMm,
        eyeReliefMm = eyeReliefMm,
        gridResolution = gridResolution,
    )

    private fun sample(
        cache: OpticalWarpLutCache,
        eye: WarpEye,
        u: Float,
        v: Float,
    ): FloatArray {
        val out = FloatArray(6)
        cache.sampleRgbUv(eye, u, v, out)
        return out
    }

    private fun radialDistance(out: FloatArray, channelOffset: Int): Float {
        val du = out[channelOffset] - 0.5f
        val dv = out[channelOffset + 1] - 0.5f
        return hypot(du, dv)
    }

    private fun radiusForUv(u: Float, v: Float): Float {
        val nx = (u - 0.5f) * 2f
        val ny = (v - 0.5f) * 2f
        return hypot(nx, ny)
    }

    // ── Config defaults, sanitisation, serialization ────────────────────────

    @Test
    fun defaultConfigMatchesAuraSpecsAndChromaticOrdering() {
        val c = OpticalWarpConfig()
        assertEquals(63f, c.ipdMm, 0f)
        assertEquals(18f, c.eyeReliefMm, 0f)
        assertEquals(33, c.gridResolution)
        assertEquals(0.5f, c.ipdBucketStepMm, 0f)
        assertEquals(0.5f, c.eyeReliefBucketStepMm, 0f)

        assertTrue(c.k1Red < c.k1Green)
        assertTrue(c.k1Green < c.k1Blue)
        assertTrue(c.k2Red < c.k2Green)
        assertTrue(c.k2Green < c.k2Blue)
        assertEquals(c, c.sanitized())
    }

    @Test
    fun sanitizeClampsIpdEyeReliefGridAndCoefficients() {
        val low = OpticalWarpConfig(
            ipdMm = 10f,
            eyeReliefMm = -5f,
            gridResolution = 0,
            k1Red = Float.NaN,
            k1Green = 5f,
            k1Blue = -5f,
            k2Red = -Float.POSITIVE_INFINITY,
            k2Green = Float.POSITIVE_INFINITY,
            k2Blue = 0.25f,
            ipdBucketStepMm = 0f,
            eyeReliefBucketStepMm = 99f,
        ).sanitized()
        assertEquals(OpticalWarpConfig.IPD_MIN_MM, low.ipdMm, 0f)
        assertEquals(OpticalWarpConfig.EYE_RELIEF_MIN_MM, low.eyeReliefMm, 0f)
        assertEquals(OpticalWarpConfig.MIN_GRID_RESOLUTION, low.gridResolution)
        assertEquals(OpticalWarpConfig.DEFAULT_K1_RED, low.k1Red, 0f)
        assertEquals(OpticalWarpConfig.MAX_ABS_COEFFICIENT, low.k1Green, 0f)
        assertEquals(-OpticalWarpConfig.MAX_ABS_COEFFICIENT, low.k1Blue, 0f)
        assertEquals(OpticalWarpConfig.DEFAULT_K2_RED, low.k2Red, 0f)
        assertEquals(OpticalWarpConfig.DEFAULT_K2_GREEN, low.k2Green, 0f)
        assertEquals(0.25f, low.k2Blue, 0f)
        assertEquals(OpticalWarpConfig.MIN_BUCKET_STEP_MM, low.ipdBucketStepMm, 0f)
        assertEquals(OpticalWarpConfig.MAX_BUCKET_STEP_MM, low.eyeReliefBucketStepMm, 0f)

        val high = OpticalWarpConfig(
            ipdMm = 99f,
            eyeReliefMm = 99f,
            gridResolution = 9999,
        ).sanitized()
        assertEquals(74f, high.ipdMm, 0f)
        assertEquals(24f, high.eyeReliefMm, 0f)
        assertEquals(OpticalWarpConfig.MAX_GRID_RESOLUTION, high.gridResolution)
    }

    @Test
    fun ipdBucketsQuantizeToNearestHalfMillimetreAndClamp() {
        assertEquals(
            63.0f,
            OpticalWarpConfig.quantizeBucket(63.1f, 63f, 54f, 74f, 0.5f),
            0f,
        )
        assertEquals(
            63.5f,
            OpticalWarpConfig.quantizeBucket(63.4f, 63f, 54f, 74f, 0.5f),
            0f,
        )
        assertEquals(
            54.0f,
            OpticalWarpConfig.quantizeBucket(1f, 63f, 54f, 74f, 0.5f),
            0f,
        )
        assertEquals(
            74.0f,
            OpticalWarpConfig.quantizeBucket(100f, 63f, 54f, 74f, 0.5f),
            0f,
        )
        assertEquals(
            63.0f,
            OpticalWarpConfig.quantizeBucket(Float.NaN, 63f, 54f, 74f, 0.5f),
            0f,
        )
    }

    @Test
    fun configAndStatsRoundTripThroughJson() {
        val cfg = OpticalWarpConfig(
            ipdMm = 66.5f,
            eyeReliefMm = 20.5f,
            gridResolution = 41,
            k1Red = 0.05f,
            k1Green = 0.07f,
            k1Blue = 0.09f,
            k2Red = 0.011f,
            k2Green = 0.014f,
            k2Blue = 0.021f,
        )
        val cfgJson = Json.encodeToString(cfg)
        assertEquals(cfg, Json.decodeFromString<OpticalWarpConfig>(cfgJson))

        val cache = OpticalWarpLutCache(maxEntries = 3)
        cache.getOrBuild(cfg)
        val stats = cache.stats()
        assertEquals(1L, stats.misses)
        val statsJson = Json.encodeToString(stats)
        assertEquals(stats, Json.decodeFromString<OpticalWarpStats>(statsJson))
    }

    // ── Center-axis identity ────────────────────────────────────────────────

    @Test
    fun centerAxisIsIdentityForBothEyesAndEveryChannel() {
        val configs = listOf(
            config(),
            config(ipdMm = 54f, eyeReliefMm = 12f),
            config(ipdMm = 74f, eyeReliefMm = 24f),
            config(ipdMm = 68.25f, eyeReliefMm = 15.5f, gridResolution = 17),
            config(gridResolution = 64), // even grid still interpolates centre symmetrically
        )
        for (c in configs) {
            val cache = OpticalWarpLutCache()
            cache.getOrBuild(c)
            for (eye in WarpEye.values()) {
                val out = sample(cache, eye, 0.5f, 0.5f)
                for (i in 0 until 6) {
                    assertEquals("channel index $i for $eye / $c", 0.5f, out[i], 1e-6f)
                }
            }
        }
    }

    @Test
    fun lazilyInitializedDefaultLutAlsoHasIdentityCenter() {
        val cache = OpticalWarpLutCache()
        val left = sample(cache, WarpEye.LEFT, 0.5f, 0.5f)
        val right = sample(cache, WarpEye.RIGHT, 0.5f, 0.5f)
        assertArrayEquals(FloatArray(6) { 0.5f }, left, 1e-6f)
        assertArrayEquals(FloatArray(6) { 0.5f }, right, 1e-6f)
        val stats = cache.stats()
        assertEquals(1L, stats.builds)
        assertEquals(1, stats.entries)
    }

    // ── Radial symmetry ─────────────────────────────────────────────────────

    @Test
    fun cardinalPointsAtEqualRadiusHaveEqualWarpMagnitude() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(gridResolution = 33))

        // All four offsets land exactly on grid vertices at radius 0.5 (normalized).
        val right = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
        val left = sample(cache, WarpEye.LEFT, 0.25f, 0.5f)
        val up = sample(cache, WarpEye.LEFT, 0.5f, 0.75f)
        val down = sample(cache, WarpEye.LEFT, 0.5f, 0.25f)

        for (channel in intArrayOf(0, 2, 4)) {
            val rRight = radialDistance(right, channel)
            val rLeft = radialDistance(left, channel)
            val rUp = radialDistance(up, channel)
            val rDown = radialDistance(down, channel)
            assertTrue("$channel right radius should be positive", rRight > 0f)
            assertEquals("channel $channel right/left", rRight, rLeft, 1e-6f)
            assertEquals("channel $channel right/up", rRight, rUp, 1e-6f)
            assertEquals("channel $channel right/down", rRight, rDown, 1e-6f)
        }

        // Reflection leaves the perpendicular axis unchanged while flipping the radial axis.
        assertEquals(0.5f, right[1], 1e-6f)
        assertEquals(0.5f, left[1], 1e-6f)
        assertEquals(0.5f, up[0], 1e-6f)
        assertEquals(0.5f, down[0], 1e-6f)
        assertEquals(0.5f - left[0], right[0] - 0.5f, 1e-6f)
        assertEquals(0.5f - down[1], up[1] - 0.5f, 1e-6f)
    }

    @Test
    fun radialSymmetryHoldsAcrossDiagonalsAndArbitraryInteriorPoints() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(gridResolution = 33))

        // Same radius from centre, cardinal vs diagonal (offset/√2 on both axes).
        val angleOffsets = listOf(
            0.20f to 0.0f,
            -0.20f to 0.0f,
            0.0f to 0.20f,
            0.0f to -0.20f,
            0.20f / sqrt(2f) to 0.20f / sqrt(2f),
            0.20f / sqrt(2f) to -0.20f / sqrt(2f),
            -0.20f / sqrt(2f) to 0.20f / sqrt(2f),
            -0.20f / sqrt(2f) to -0.20f / sqrt(2f),
        )
        val samples = angleOffsets.map { (du, dv) ->
            sample(cache, WarpEye.RIGHT, 0.5f + du, 0.5f + dv)
        }
        val expectedRadius = radiusForUv(0.5f + 0.20f, 0.5f)
        for ((du, dv) in angleOffsets) {
            assertEquals(
                "test point ($du,$dv) must sit on the same source radius",
                expectedRadius,
                radiusForUv(0.5f + du, 0.5f + dv),
                1e-6f,
            )
        }
        for (channel in intArrayOf(0, 2, 4)) {
            val baseline = radialDistance(samples[0], channel)
            for (i in 1 until samples.size) {
                assertEquals(
                    "channel $channel radial symmetry point $i",
                    baseline,
                    radialDistance(samples[i], channel),
                    2e-4f,
                )
            }
        }
    }

    @Test
    fun nominalLeftAndRightEyesShareIdenticalMeshesAndSamples() {
        val cache = OpticalWarpLutCache()
        val lut = cache.getOrBuild(config(ipdMm = 63f, eyeReliefMm = 18f, gridResolution = 33))
        assertArrayEquals(lut.leftMesh, lut.rightMesh, 0f)

        val left = sample(cache, WarpEye.LEFT, 0.72f, 0.31f)
        val right = sample(cache, WarpEye.RIGHT, 0.72f, 0.31f)
        assertArrayEquals(left, right, 1e-6f)
    }

    // ── Chromatic aberration ordering ───────────────────────────────────────

    @Test
    fun chromaticChannelsHaveStrictOrderingRedGreenBlue() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(gridResolution = 33))

        // Grid vertex (u = 0.75, v = 0.5) avoids any bilinear error.
        val out = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
        val rRed = radialDistance(out, 0)
        val rGreen = radialDistance(out, 2)
        val rBlue = radialDistance(out, 4)

        assertTrue("red should be displaced outward of centre", rRed > 0.25f)
        assertTrue("red < green, got $rRed vs $rGreen", rRed < rGreen)
        assertTrue("green < blue, got $rGreen vs $rBlue", rGreen < rBlue)
        assertTrue("R/G chromatic separation must be resolvable", rGreen - rRed > 5e-4f)
        assertTrue("G/B chromatic separation must be resolvable", rBlue - rGreen > 5e-4f)
        assertNotEquals(out[0], out[2])
        assertNotEquals(out[2], out[4])

        // Vertical axis shows the same ordering because the radius is isotropic.
        val vertical = sample(cache, WarpEye.RIGHT, 0.5f, 0.25f)
        val vRed = radialDistance(vertical, 0)
        val vGreen = radialDistance(vertical, 2)
        val vBlue = radialDistance(vertical, 4)
        assertTrue(vRed < vGreen)
        assertTrue(vGreen < vBlue)

        // At the axis all three converge exactly.
        val center = sample(cache, WarpEye.LEFT, 0.5f, 0.5f)
        assertEquals(center[0], center[2], 0f)
        assertEquals(center[2], center[4], 0f)
        assertEquals(center[1], center[3], 0f)
        assertEquals(center[3], center[5], 0f)
    }

    @Test
    fun customPerChannelCoefficientsDriveChannelResponse() {
        val cache = OpticalWarpLutCache()
        val cfg = OpticalWarpConfig(
            gridResolution = 33,
            k1Red = 0.0f,
            k1Green = 0.05f,
            k1Blue = 0.10f,
            k2Red = 0.0f,
            k2Green = 0.0f,
            k2Blue = 0.0f,
        )
        cache.getOrBuild(cfg)
        val out = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
        assertEquals(0.75f, out[0], 1e-6f) // neutral red maps grid vertex to itself
        assertEquals(0.5f, out[1], 1e-6f)
        assertTrue(radialDistance(out, 0) < radialDistance(out, 2))
        assertTrue(radialDistance(out, 2) < radialDistance(out, 4))
    }

    // ── IPD & eye-relief offsets ────────────────────────────────────────────

    @Test
    fun ipdShiftIsMonotonicAndOppositePerEye() {
        val cache = OpticalWarpLutCache(maxEntries = 32)
        val rightUs = mutableListOf<Float>()
        val leftUs = mutableListOf<Float>()
        val nominalCache = OpticalWarpLutCache()
        nominalCache.getOrBuild(config(ipdMm = 63f, eyeReliefMm = 18f, gridResolution = 33))
        val nominalU = sample(nominalCache, WarpEye.RIGHT, 0.75f, 0.5f)[0]

        var ipd = 54f
        while (ipd <= 74.001f) {
            cache.getOrBuild(config(ipdMm = ipd, eyeReliefMm = 18f, gridResolution = 33))
            val right = sample(cache, WarpEye.RIGHT, 0.75f, 0.5f)
            val left = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
            rightUs += right[0]
            leftUs += left[0]

            // Wider IPD expands right-eye sampling and contracts left-eye sampling.
            assertEquals(
                "per-eye IPD symmetry around nominal at $ipd mm",
                nominalU,
                (right[0] + left[0]) * 0.5f,
                1e-5f,
            )
            ipd += 2f
        }

        for (i in 1 until rightUs.size) {
            assertTrue(
                "right-eye u should increase with IPD: ${rightUs[i - 1]} -> ${rightUs[i]}",
                rightUs[i] > rightUs[i - 1] + 1e-5f,
            )
            assertTrue(
                "left-eye u should decrease with IPD: ${leftUs[i - 1]} -> ${leftUs[i]}",
                leftUs[i] < leftUs[i - 1] - 1e-5f,
            )
        }
        assertTrue(rightUs.first() < nominalU && rightUs.last() > nominalU)
        assertTrue(leftUs.first() > nominalU && leftUs.last() < nominalU)
    }

    @Test
    fun eyeReliefMonotonicallyScalesBothEyesSymmetrically() {
        val cache = OpticalWarpLutCache(maxEntries = 32)
        var previous = Float.POSITIVE_INFINITY
        var relief = 12f
        while (relief <= 24.001f) {
            cache.getOrBuild(config(ipdMm = 63f, eyeReliefMm = relief, gridResolution = 33))
            val left = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
            val right = sample(cache, WarpEye.RIGHT, 0.75f, 0.5f)
            assertArrayEquals(left, right, 1e-6f)
            assertTrue(
                "larger eye relief should pull sampling inward at $relief mm: $previous -> ${left[0]}",
                left[0] < previous - 1e-5f,
            )
            previous = left[0]
            relief += 2f
        }
    }

    // ── Finite clamped bounds & bilinear sampling ───────────────────────────

    @Test
    fun allSamplesStayFiniteAndWithinUnitUvSquare() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(ipdMm = 54f, eyeReliefMm = 24f, gridResolution = 33))
        val inputs = listOf(
            -100f,
            -0.25f,
            0f,
            0.25f,
            0.5f,
            0.75f,
            1f,
            1.25f,
            100f,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
        )
        for (eye in WarpEye.values()) {
            for (u in inputs) {
                for (v in inputs) {
                    val out = sample(cache, eye, u, v)
                    for (i in 0 until 6) {
                        assertTrue("non-finite output at ($u,$v) idx $i", out[i].isFinite())
                        assertTrue(
                            "output out of [0,1] at ($u,$v) idx $i = ${out[i]}",
                            out[i] >= 0f && out[i] <= 1f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun extremeCornersClampToPanelEdges() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(ipdMm = 74f, eyeReliefMm = 12f, gridResolution = 33))
        for (eye in WarpEye.values()) {
            for ((u, v, expU, expV) in listOf(
                listOf(0f, 0f, 0f, 0f),
                listOf(1f, 0f, 1f, 0f),
                listOf(0f, 1f, 0f, 1f),
                listOf(1f, 1f, 1f, 1f),
            )) {
                val out = sample(cache, eye, u as Float, v as Float)
                for (channel in intArrayOf(0, 2, 4)) {
                    assertEquals(expU as Float, out[channel], 1e-6f)
                    assertEquals(expV as Float, out[channel + 1], 1e-6f)
                }
            }
        }
    }

    @Test
    fun meshMatchesBrownConradyEquationAtGridVertex() {
        val cache = OpticalWarpLutCache()
        val cfg = config(gridResolution = 33)
        val lut = cache.getOrBuild(cfg)
        assertEquals(33 * 33 * 6, lut.leftMesh.size)
        assertEquals(33 * 33 * 6, lut.rightMesh.size)
        assertEquals(33 * 33, lut.vertexCount)
        assertEquals(33 * 33 * 6, lut.floatsPerEye)
        assertSame(lut.leftMesh, lut.meshFor(WarpEye.LEFT))
        assertSame(lut.rightMesh, lut.meshFor(WarpEye.RIGHT))

        // Grid vertex u = 24/32 = 0.75, v = 16/32 = 0.5.
        val x = 24
        val y = 16
        val base = (y * 33 + x) * 6
        val r2 = 0.25f
        val r4 = 0.0625f
        val expected = floatArrayOf(
            0.5f + 0.5f * 0.5f * (1f + cfg.k1Red * r2 + cfg.k2Red * r4),
            0.5f,
            0.5f + 0.5f * 0.5f * (1f + cfg.k1Green * r2 + cfg.k2Green * r4),
            0.5f,
            0.5f + 0.5f * 0.5f * (1f + cfg.k1Blue * r2 + cfg.k2Blue * r4),
            0.5f,
        )
        for (i in 0 until 6) {
            assertEquals("mesh component $i", expected[i], lut.leftMesh[base + i], 1e-6f)
        }

        val out = FloatArray(6)
        cache.sampleRgbUv(WarpEye.LEFT, 0.75f, 0.5f, out)
        assertArrayEquals(expected, out, 1e-6f)
    }

    @Test
    fun bilinearSampleInterpolatesBetweenGridVerticesAndIgnoresTailSlots() {
        val cache = OpticalWarpLutCache()
        val cfg = config(gridResolution = 17)
        val lut = cache.getOrBuild(cfg)

        // Sample halfway between two horizontal grid vertices on the centre row.
        val out = FloatArray(8) { -7f }
        val returned = cache.sampleRgbUv(WarpEye.LEFT, 0.5f, 0.5f, out)
        assertSame(out, returned)
        for (i in 0 until 6) assertEquals(0.5f, out[i], 1e-6f)
        assertEquals(-7f, out[6], 0f)
        assertEquals(-7f, out[7], 0f)

        val gridLeft = FloatArray(6)
        val gridRight = FloatArray(6)
        cache.sampleRgbUv(WarpEye.LEFT, 8f / 16f, 8f / 16f, gridLeft)
        cache.sampleRgbUv(WarpEye.LEFT, 9f / 16f, 8f / 16f, gridRight)
        // Sample at the horizontal midpoint (17th grid spacing / 2).
        val mid = FloatArray(6)
        cache.sampleRgbUv(WarpEye.LEFT, 8.5f / 16f, 8f / 16f, mid)
        // The warp is linear enough on a tiny cell that midpoint is close to average;
        // allow a slightly wider tolerance for radial curvature.
        for (i in 0 until 6) {
            assertEquals((gridLeft[i] + gridRight[i]) * 0.5f, mid[i], 1e-3f)
        }
    }

    @Test
    fun undersizedOutputArrayIsRejected() {
        val cache = OpticalWarpLutCache()
        cache.getOrBuild(config(gridResolution = 17))
        try {
            cache.sampleRgbUv(WarpEye.LEFT, 0.5f, 0.5f, FloatArray(5))
            fail("expected IllegalArgumentException for a 5-float output array")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("at least 6"))
        }
    }

    @Test
    fun lutSampleDirectlyMatchesCacheSample() {
        val cache = OpticalWarpLutCache()
        val lut = cache.getOrBuild(config(ipdMm = 68f, eyeReliefMm = 21f, gridResolution = 33))
        val viaCache = sample(cache, WarpEye.RIGHT, 0.63f, 0.42f)
        val viaLut = lut.sampleRgbUv(WarpEye.RIGHT, 0.63f, 0.42f)
        assertArrayEquals(viaCache, viaLut, 1e-6f)
        assertFalse(viaCache.contentEquals(FloatArray(6) { 0.5f }))
    }

    // ── LRU cache behaviour ─────────────────────────────────────────────────

    @Test
    fun cacheHitsReuseLutForSameAndSameBucketConfigs() {
        val cache = OpticalWarpLutCache(maxEntries = 4)
        val a = config(ipdMm = 63f, eyeReliefMm = 18f, gridResolution = 33)

        val first = cache.getOrBuild(a)
        val afterFirst = cache.stats()
        assertEquals(0L, afterFirst.hits)
        assertEquals(1L, afterFirst.misses)
        assertEquals(1L, afterFirst.builds)
        assertEquals(1, afterFirst.entries)
        assertEquals(63f, afterFirst.lastKeyIpdMmBucket, 0f)
        assertEquals(18f, afterFirst.lastKeyEyeReliefMmBucket, 0f)
        assertEquals(33, afterFirst.lastKeyGridResolution)
        assertTrue(afterFirst.lastBuildNanos >= 0L)

        val second = cache.getOrBuild(a)
        assertSame(first, second)
        assertEquals(1L, cache.stats().hits)
        assertEquals(1L, cache.stats().misses)
        assertEquals(1L, cache.stats().builds)

        // 63.2 mm and 18.1 mm round into the same (63.0, 18.0) buckets.
        val sameBucket = cache.getOrBuild(config(ipdMm = 63.2f, eyeReliefMm = 18.1f, gridResolution = 33))
        assertSame(first, sameBucket)
        assertEquals(2L, cache.stats().hits)
        assertEquals(1L, cache.stats().misses)
        assertEquals(1L, cache.stats().builds)
        assertEquals(1, cache.stats().entries)

        // Different grid resolution is a distinct key.
        val differentGrid = cache.getOrBuild(config(ipdMm = 63f, eyeReliefMm = 18f, gridResolution = 17))
        assertNotSame(first, differentGrid)
        assertEquals(17, differentGrid.gridResolution)
        assertEquals(2, cache.stats().entries)
        assertEquals(2L, cache.stats().misses)
    }

    @Test
    fun leastRecentlyUsedEntryIsEvictedAndCounted() {
        val cache = OpticalWarpLutCache(maxEntries = 2)
        val a = config(ipdMm = 63f)
        val b = config(ipdMm = 64f)
        val c = config(ipdMm = 65f)

        val lutA = cache.getOrBuild(a)
        val lutB = cache.getOrBuild(b)
        assertNotSame(lutA, lutB)
        assertEquals(2, cache.stats().entries)

        // Touch A so B becomes the least-recently-used entry.
        assertSame(lutA, cache.getOrBuild(a))
        assertEquals(1L, cache.stats().hits)

        val lutC = cache.getOrBuild(c)
        assertNotSame(lutA, lutC)
        assertNotSame(lutB, lutC)
        var stats = cache.stats()
        assertEquals(2, stats.entries)
        assertEquals(2, stats.capacity)
        assertEquals(1L, stats.evictions)
        assertEquals(3L, stats.misses)
        assertEquals(3L, stats.builds)

        // B was evicted; requesting it again must rebuild.
        val rebuiltB = cache.getOrBuild(b)
        assertNotSame(lutB, rebuiltB)
        stats = cache.stats()
        assertEquals(4L, stats.misses)
        assertEquals(4L, stats.builds)
        assertEquals(2L, stats.evictions)
        assertEquals(2, stats.entries)

        // A hit survives for the most recently used entry (B).
        assertSame(rebuiltB, cache.getOrBuild(b))
        assertEquals(2L, cache.stats().hits)
    }

    @Test
    fun differentOpticalCoefficientsRebuildUnderSameBucket() {
        val cache = OpticalWarpLutCache(maxEntries = 2)
        val base = OpticalWarpConfig(ipdMm = 63f, eyeReliefMm = 18f, gridResolution = 33)
        val custom = base.copy(k1Blue = 0.15f)
        val lutA = cache.getOrBuild(base)
        val lutB = cache.getOrBuild(custom)
        assertNotSame(lutA, lutB)
        assertEquals(1, cache.stats().entries)
        assertEquals(2L, cache.stats().misses)
        assertEquals(2L, cache.stats().builds)
        // The returned mesh reflects the custom coefficient.
        val out = sample(cache, WarpEye.LEFT, 0.75f, 0.5f)
        val outBase = (0.5f + 0.5f * 0.5f * (1f + base.k1Blue * 0.25f + base.k2Blue * 0.0625f))
        assertTrue(out[4] > outBase + 1e-4f)
    }

    @Test
    fun sampleWithConfigUsesActiveLutWithoutRebuildingAndSwitchOnMiss() {
        val cache = OpticalWarpLutCache(maxEntries = 4)
        val cfg = config(ipdMm = 66f, eyeReliefMm = 20f, gridResolution = 33)

        val direct = cache.sampleRgbUv(cfg, WarpEye.LEFT, 0.6f, 0.4f, FloatArray(6))
        assertEquals(1L, cache.stats().misses)
        assertEquals(1L, cache.stats().builds)

        // Same bucket (66.1 rounds to 66.0, 19.9 rounds to 20.0) should not
        // touch the LRU/build counters on the active fast path.
        val near = cfg.copy(ipdMm = 66.1f, eyeReliefMm = 19.9f)
        val viaNear = cache.sampleRgbUv(near, WarpEye.LEFT, 0.6f, 0.4f, FloatArray(6))
        assertArrayEquals(direct, viaNear, 1e-6f)
        assertEquals(1L, cache.stats().misses)
        assertEquals(1L, cache.stats().builds)
        assertEquals(0L, cache.stats().hits)

        // Explicit lookup of the active config is a hit.
        val lut = cache.getOrBuild(cfg)
        assertEquals(1L, cache.stats().hits)
        assertArrayEquals(direct, lut.sampleRgbUv(WarpEye.LEFT, 0.6f, 0.4f), 1e-6f)

        // Different IPD bucket misses, builds, and switches the active LUT.
        val other = cfg.copy(ipdMm = 68f)
        val viaOther = cache.sampleRgbUv(other, WarpEye.LEFT, 0.6f, 0.4f, FloatArray(6))
        assertFalse(viaOther.contentEquals(direct))
        assertEquals(2L, cache.stats().misses)
        assertEquals(2L, cache.stats().builds)
        assertEquals(2, cache.stats().entries)
    }

    @Test
    fun clearResetsEntriesCountersAndActivePointer() {
        val cache = OpticalWarpLutCache(maxEntries = 2)
        val a = config(ipdMm = 63f)
        val b = config(ipdMm = 64f)
        val first = cache.getOrBuild(a)
        cache.getOrBuild(b)
        cache.getOrBuild(a)
        assertEquals(2, cache.entryCount())
        assertEquals(1L, cache.stats().hits)

        cache.clear()
        var stats = cache.stats()
        assertEquals(0, stats.entries)
        assertEquals(0L, stats.hits)
        assertEquals(0L, stats.misses)
        assertEquals(0L, stats.evictions)
        assertEquals(0L, stats.builds)
        assertEquals(0, cache.entryCount())

        // Active pointer was cleared too, so sampling relazily builds default config.
        val out = sample(cache, WarpEye.LEFT, 0.5f, 0.5f)
        assertArrayEquals(FloatArray(6) { 0.5f }, out, 1e-6f)
        stats = cache.stats()
        assertEquals(1, stats.entries)
        assertEquals(1L, stats.misses)
        assertEquals(1L, stats.builds)

        // Old entry was dropped, so requesting A builds a fresh LUT.
        val rebuilt = cache.getOrBuild(a)
        assertNotSame(first, rebuilt)
    }

    @Test
    fun zeroMaxEntriesIsSanitizedToUnitCapacity() {
        val cache = OpticalWarpLutCache(maxEntries = 0)
        cache.getOrBuild(config(ipdMm = 63f))
        assertEquals(1, cache.stats().capacity)
        cache.getOrBuild(config(ipdMm = 64f))
        val stats = cache.stats()
        assertEquals(1, stats.entries)
        assertEquals(1L, stats.evictions)
        assertEquals(2L, stats.builds)
        // Only the newest bucket remains.
        assertEquals(64f, stats.lastKeyIpdMmBucket, 0f)
    }

    @Test
    fun aliasesAndStatsAccessorsAgree() {
        val cache = OpticalWarpLutCache(maxEntries = 3)
        val cfg = config(ipdMm = 63f)
        val lut = cache.lutFor(cfg)
        assertSame(lut, cache.prepare(cfg))
        assertSame(lut, cache.warmUp(cfg))
        val stats = cache.stats()
        assertEquals(2L, cache.getStats().hits)
        assertEquals(stats, cache.getStats())
        assertEquals(3L, stats.lookupCount)
        assertEquals(1L, stats.buildCount)
        assertEquals(0f, stats.hits.toFloat() / stats.lookupCount - stats.hitRate, 1e-6f)
        assertTrue(abs(stats.hitRate - (2f / 3f)) < 1e-5f)
    }
}

package com.bloodaura.workspace.devtools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpatialDevInspectorHudTest {

    private fun assertClose(expected: Float, actual: Float, delta: Float = 0.001f) {
        assertTrue(
            "Expected $expected but was $actual",
            abs(expected - actual) <= delta,
        )
    }

    // ── FrameTimeSparklineRing ──────────────────────────────────────────────

    @Test
    fun defaultRingUses120HzAnd120Samples() {
        val ring = FrameTimeSparklineRing()
        assertEquals(120, ring.capacity)
        assertEquals(120, ring.targetHz)
        assertClose(1000f / 120f, ring.targetFrameBudgetMs)
        assertEquals(0, ring.sampleCount)
        assertEquals(0L, ring.totalDroppedFrames)
    }

    @Test
    fun refreshRateProfilesHaveExpectedBudgets() {
        assertEquals(120, DevRefreshRate.HZ_120.hz)
        assertEquals(90, DevRefreshRate.HZ_90.hz)
        assertEquals(72, DevRefreshRate.HZ_72.hz)
        assertClose(8.3333f, DevRefreshRate.HZ_120.frameBudgetMs, 0.001f)
        assertClose(11.1111f, DevRefreshRate.HZ_90.frameBudgetMs, 0.001f)
        assertClose(13.8889f, DevRefreshRate.HZ_72.frameBudgetMs, 0.001f)
    }

    @Test
    fun refreshRateFromHzMapsSupportedRates() {
        assertEquals(DevRefreshRate.HZ_120, DevRefreshRate.fromHz(120))
        assertEquals(DevRefreshRate.HZ_90, DevRefreshRate.fromHz(90))
        assertEquals(DevRefreshRate.HZ_72, DevRefreshRate.fromHz(72))
        assertNull(DevRefreshRate.fromHz(60))
        assertNull(DevRefreshRate.fromHz(0))
    }

    @Test
    fun ringRejectsInvalidFrameSamples() {
        val ring = FrameTimeSparklineRing()
        assertFalse(ring.record(-1f, 2f, 3f, 1, 2, 3))
        assertFalse(ring.record(1f, Float.NaN, 3f, 1, 2, 3))
        assertFalse(ring.record(1f, 2f, Float.POSITIVE_INFINITY, 1, 2, 3))
        assertFalse(ring.record(Float.NaN, 2f, 3f, 1, 2, 3))
        assertEquals(0, ring.sampleCount)
        assertEquals(0L, ring.totalDroppedFrames)
    }

    @Test
    fun ringRecordsAndReportsLatestCounts() {
        val ring = FrameTimeSparklineRing(targetHz = 120)
        assertTrue(ring.record(4f, 6f, 12f, 88, 420, 1_200_000))
        assertEquals(1, ring.sampleCount)
        val stats = ring.stats()
        assertEquals(1, stats.sampleCount)
        assertClose(4f, stats.latestCpuMs)
        assertClose(6f, stats.latestGpuMs)
        assertClose(12f, stats.latestMtpMs)
        assertEquals(88, stats.latestDrawCalls)
        assertEquals(420, stats.latestInstances)
        assertEquals(1_200_000, stats.latestTriangles)
    }

    @Test
    fun ringClampsNegativeRenderCountsToZero() {
        val ring = FrameTimeSparklineRing()
        assertTrue(ring.record(2f, 2f, 2f, -5, -10, -20))
        val stats = ring.stats()
        assertEquals(0, stats.latestDrawCalls)
        assertEquals(0, stats.latestInstances)
        assertEquals(0, stats.latestTriangles)
    }

    @Test
    fun ringWrapsAndKeepsNewestSamples() {
        val ring = FrameTimeSparklineRing(targetHz = 100, capacity = 4)
        for (i in 1..6) {
            assertTrue(ring.record(i.toFloat(), 0f, 0f, i, 0, 0))
        }
        assertEquals(4, ring.sampleCount)
        val stats = ring.stats()
        assertEquals(4, stats.sampleCount)
        // Window now holds frames 3, 4, 5, 6 -> mean 4.5 ms -> 222.2 fps.
        assertClose(4.5f, stats.averageFrameMs)
        assertClose(1000f / 4.5f, stats.fps, 0.01f)
        assertEquals(6, stats.latestDrawCalls)
        assertEquals(4, stats.sparkline.size)
    }

    @Test
    fun ringComputesFpsFromMeanFrameTime() {
        val ring = FrameTimeSparklineRing(targetHz = 120)
        ring.record(4f, 8f, 10f, 0, 0, 0) // frame = 8
        ring.record(6f, 4f, 10f, 0, 0, 0) // frame = 6
        // Mean frame time = 7 ms -> 142.857 fps.
        assertClose(7f, ring.averageFrameMs())
        assertClose(1000f / 7f, ring.fps(), 0.01f)
    }

    @Test
    fun ringComputesNearestRankPercentiles() {
        val ring = FrameTimeSparklineRing(targetHz = 100, capacity = 100)
        for (i in 1..100) {
            ring.record(i.toFloat(), 0f, 0f, 0, 0, 0)
        }
        assertClose(50f, ring.percentile(0.50f))
        assertClose(95f, ring.percentile(0.95f))
        assertClose(99f, ring.percentile(0.99f))
        val stats = ring.stats()
        assertClose(50f, stats.p50Ms)
        assertClose(95f, stats.p95Ms)
        assertClose(99f, stats.p99Ms)
    }

    @Test
    fun ringPercentileHandlesEmptyWindow() {
        val ring = FrameTimeSparklineRing()
        assertEquals(0f, ring.percentile(0.99f))
        val stats = ring.stats()
        assertEquals(0, stats.sampleCount)
        assertEquals(0f, stats.fps)
        assertEquals(0f, stats.p50Ms)
        assertEquals(0f, stats.p95Ms)
        assertEquals(0f, stats.p99Ms)
        assertTrue(stats.sparkline.isEmpty())
    }

    @Test
    fun ringPercentileClampsFraction() {
        val ring = FrameTimeSparklineRing(targetHz = 100)
        ring.record(3f, 0f, 0f, 0, 0, 0)
        ring.record(7f, 0f, 0f, 0, 0, 0)
        assertClose(3f, ring.percentile(-1f))
        assertClose(7f, ring.percentile(2f))
        assertClose(3f, ring.percentile(Float.NaN))
    }

    @Test
    fun ringCountsDroppedFramesInWindowAndLifetime() {
        val ring = FrameTimeSparklineRing(targetHz = 100, capacity = 3)
        ring.record(15f, 2f, 5f, 0, 0, 0) // dropped
        ring.record(2f, 5f, 5f, 0, 0, 0)  // ok
        ring.record(5f, 12f, 5f, 0, 0, 0) // dropped via GPU
        var stats = ring.stats()
        assertEquals(2, stats.droppedFrames)
        assertEquals(2L, stats.totalDroppedFrames)
        // Wraps out the first dropped frame.
        ring.record(1f, 1f, 1f, 0, 0, 0)
        stats = ring.stats()
        assertEquals(1, stats.droppedFrames)
        assertEquals(2L, stats.totalDroppedFrames)
    }

    @Test
    fun ringDroppedFrameRequiresStrictExceedance() {
        val ring = FrameTimeSparklineRing(targetHz = 100, capacity = 4)
        ring.record(10f, 10f, 10f, 0, 0, 0) // exactly budget -> not dropped
        assertEquals(0L, ring.totalDroppedFrames)
        ring.record(10.01f, 0f, 0f, 0, 0, 0)
        assertEquals(1L, ring.totalDroppedFrames)
    }

    @Test
    fun ringSparklineNormalizesAgainstTwiceBudget() {
        val ring = FrameTimeSparklineRing(targetHz = 100)
        ring.record(5f, 0f, 0f, 0, 0, 0)  // 5 / 20 = 0.25
        ring.record(10f, 0f, 0f, 0, 0, 0) // 10 / 20 = 0.5
        ring.record(40f, 0f, 0f, 0, 0, 0) // clamped to 1.0
        val sparkline = ring.sparkline()
        assertEquals(3, sparkline.size)
        assertClose(0.25f, sparkline[0])
        assertClose(0.5f, sparkline[1])
        assertClose(1f, sparkline[2])
        assertTrue(sparkline.all { it in 0f..1f })
    }

    @Test
    fun ringSparklineIsChronologicalAfterWrap() {
        val ring = FrameTimeSparklineRing(targetHz = 100, capacity = 4)
        for (i in 1..6) {
            ring.record(i.toFloat(), 0f, 0f, 0, 0, 0)
        }
        val sparkline = ring.sparkline()
        assertEquals(4, sparkline.size)
        assertClose(3f / 20f, sparkline[0])
        assertClose(4f / 20f, sparkline[1])
        assertClose(5f / 20f, sparkline[2])
        assertClose(6f / 20f, sparkline[3])
        assertEquals(4, ring.stats().sparkline.size)
    }

    @Test
    fun ringSparklineIntoReturnsWrittenCountAndUsesMostRecent() {
        val ring = FrameTimeSparklineRing(targetHz = 100)
        for (i in 1..5) {
            ring.record(i.toFloat(), 0f, 0f, 0, 0, 0)
        }
        val out = FloatArray(3)
        val written = ring.sparklineInto(out)
        assertEquals(3, written)
        assertClose(3f / 20f, out[0])
        assertClose(4f / 20f, out[1])
        assertClose(5f / 20f, out[2])

        val large = FloatArray(8)
        assertEquals(5, ring.sparklineInto(large))
        assertClose(1f / 20f, large[0])
        assertEquals(0, ring.sparklineInto(FloatArray(0)))
    }

    @Test
    fun ringSparklineEmptyWhenNoSamples() {
        val ring = FrameTimeSparklineRing()
        assertEquals(0, ring.sparkline().size)
        val out = FloatArray(4) { 9f }
        assertEquals(0, ring.sparklineInto(out))
        assertEquals(9f, out[0])
    }

    @Test
    fun ringStatsEmptyAreZeroSafe() {
        val ring = FrameTimeSparklineRing(targetHz = 90, capacity = 30)
        val stats = ring.stats()
        assertEquals(0, stats.sampleCount)
        assertEquals(30, stats.capacity)
        assertEquals(90, stats.targetHz)
        assertClose(90f.let { 1000f / it }, stats.targetFrameBudgetMs)
        assertEquals(0f, stats.averageFrameMs)
        assertEquals(0f, stats.fps)
        assertEquals(0, stats.droppedFrames)
        assertEquals(0L, stats.totalDroppedFrames)
    }

    @Test
    fun ringResetClearsEverything() {
        val ring = FrameTimeSparklineRing(targetHz = 100)
        ring.record(50f, 40f, 30f, 10, 20, 30)
        ring.record(1f, 1f, 1f, 1, 2, 3)
        ring.reset()
        assertEquals(0, ring.sampleCount)
        assertEquals(0L, ring.totalDroppedFrames)
        assertEquals(0f, ring.averageFrameMs())
        assertEquals(0f, ring.fps())
        val stats = ring.stats()
        assertEquals(0, stats.sampleCount)
        assertEquals(0f, stats.latestCpuMs)
        assertEquals(0, stats.latestTriangles)
        assertEquals(0, ring.sparkline().size)
    }

    @Test
    fun ringStatsIncludesLatestRenderCounts() {
        val ring = FrameTimeSparklineRing(targetHz = 120)
        ring.record(5f, 7f, 20f, 120, 900, 2_500_000)
        val stats = ring.stats()
        assertEquals(120, stats.latestDrawCalls)
        assertEquals(900, stats.latestInstances)
        assertEquals(2_500_000, stats.latestTriangles)
        assertClose(20f, stats.latestMtpMs)
    }

    @Test
    fun ringAverageFrameMsAndFpsEmptyZero() {
        val ring = FrameTimeSparklineRing()
        assertEquals(0f, ring.averageFrameMs())
        assertEquals(0f, ring.fps())
    }

    @Test
    fun ringStatsP99BudgetFraction() {
        val ring = FrameTimeSparklineRing(targetHz = 100)
        ring.record(8f, 0f, 0f, 0, 0, 0)
        val stats = ring.stats()
        assertClose(0.8f, stats.p99BudgetFraction)
    }

    // ── MemoryThermalTracker ────────────────────────────────────────────────

    @Test
    fun trackerDefaultsTo16GbAnd120Warmup() {
        val tracker = MemoryThermalTracker()
        assertEquals(16, tracker.puckRamCeilingGb)
        assertEquals(120, tracker.warmupFrames)
        assertClose(16384f, tracker.puckRamCeilingMb)
        assertFalse(tracker.warmupComplete)
    }

    @Test
    fun trackerRejectsInvalidCeilingAndWarmup() {
        var threw = false
        try {
            MemoryThermalTracker(puckRamCeilingGb = 8)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            MemoryThermalTracker(warmupFrames = -1)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun trackerSanitizesInvalidReadings() {
        val tracker = MemoryThermalTracker()
        tracker.record(
            jvmHeapMb = -10f,
            nativeHeapMb = Float.NaN,
            wasmLinearMemoryPages = -5,
            puckRamUsedMb = Float.POSITIVE_INFINITY,
            socTemperatureC = -1f,
            batteryDrawMw = Float.NaN,
        )
        val snap = tracker.snapshot()
        assertEquals(0f, snap.jvmHeapMb)
        assertEquals(0f, snap.nativeHeapMb)
        assertEquals(0, snap.wasmLinearMemoryPages)
        assertEquals(0f, snap.puckRamUsedMb)
        assertEquals(0f, snap.socTemperatureC)
        assertEquals(0f, snap.batteryDrawMw)
    }

    @Test
    fun trackerComputesRamUsageFor16GbCeiling() {
        val tracker = MemoryThermalTracker(puckRamCeilingGb = 16)
        tracker.record(512f, 128f, 2, 8192f, 36f, 2100f)
        val snap = tracker.snapshot()
        assertEquals(16, snap.puckRamCeilingGb)
        assertClose(16384f, snap.puckRamCeilingMb)
        assertClose(0.5f, snap.puckRamUsageFraction)
        assertClose(512f, snap.jvmHeapMb)
        assertClose(128f, snap.nativeHeapMb)
        assertEquals(2, snap.wasmLinearMemoryPages)
        assertClose(2100f, snap.batteryDrawMw)
    }

    @Test
    fun trackerComputesRamUsageFor12GbCeiling() {
        val tracker = MemoryThermalTracker(puckRamCeilingGb = 12)
        tracker.record(100f, 50f, 1, 3072f, 34f, 1800f)
        val snap = tracker.snapshot()
        assertEquals(12, snap.puckRamCeilingGb)
        assertClose(12288f, snap.puckRamCeilingMb)
        assertClose(0.25f, snap.puckRamUsageFraction)
    }

    @Test
    fun trackerClampsRamUsageOverCeiling() {
        val tracker = MemoryThermalTracker(puckRamCeilingGb = 12)
        tracker.record(0f, 0f, 0, 20000f, 30f, 100f)
        assertClose(1f, tracker.snapshot().puckRamUsageFraction)
    }

    @Test
    fun thermalTierBoundaries() {
        assertEquals(ThermalThrottleTier.NOMINAL, ThermalThrottleTier.fromTemperature(39.9f))
        assertEquals(ThermalThrottleTier.MODERATE, ThermalThrottleTier.fromTemperature(40f))
        assertEquals(ThermalThrottleTier.MODERATE, ThermalThrottleTier.fromTemperature(42.99f))
        assertEquals(ThermalThrottleTier.ELEVATED, ThermalThrottleTier.fromTemperature(43f))
        assertEquals(ThermalThrottleTier.ELEVATED, ThermalThrottleTier.fromTemperature(45.99f))
        assertEquals(ThermalThrottleTier.CRITICAL, ThermalThrottleTier.fromTemperature(46f))
        assertEquals(ThermalThrottleTier.NOMINAL, ThermalThrottleTier.fromTemperature(Float.NaN))
    }

    @Test
    fun trackerComputesThermalHeatmapFraction() {
        val tracker = MemoryThermalTracker()
        tracker.record(0f, 0f, 0, 0f, 30f, 0f)
        assertClose(0f, tracker.snapshot().thermalLoadFraction)
        tracker.record(0f, 0f, 0, 0f, 40f, 0f)
        assertClose(0.5f, tracker.snapshot().thermalLoadFraction)
        tracker.record(0f, 0f, 0, 0f, 50f, 0f)
        assertClose(1f, tracker.snapshot().thermalLoadFraction)
        tracker.record(0f, 0f, 0, 0f, 60f, 0f)
        assertClose(1f, tracker.snapshot().thermalLoadFraction)
    }

    @Test
    fun trackerAutoWarmupCapturesBaselineAfterConfiguredFrames() {
        val tracker = MemoryThermalTracker(warmupFrames = 2)
        tracker.record(0f, 0f, 10, 0f, 30f, 0f)
        assertFalse(tracker.warmupComplete)
        tracker.record(0f, 0f, 20, 0f, 30f, 0f)
        assertTrue(tracker.warmupComplete)
        assertEquals(20, tracker.wasmBaselinePages)
        assertEquals(20, tracker.wasmLinearMemoryPages)
        assertFalse(tracker.wasmPagesGrewAfterWarmup)
        val snap = tracker.snapshot()
        assertTrue(snap.warmupComplete)
        assertEquals(2, snap.warmupSamples)
        assertEquals(0, snap.wasmGrowthPages)
    }

    @Test
    fun trackerWasmGrowthBeforeWarmupNotFlagged() {
        val tracker = MemoryThermalTracker(warmupFrames = 3)
        tracker.record(0f, 0f, 10, 0f, 30f, 0f)
        tracker.recordWasmPages(25)
        assertFalse(tracker.warmupComplete)
        assertFalse(tracker.wasmPagesGrewAfterWarmup)
        assertFalse(tracker.snapshot().wasmPagesGrewAfterWarmup)
    }

    @Test
    fun trackerWasmGrowthAfterWarmupFlagged() {
        val tracker = MemoryThermalTracker(warmupFrames = 1)
        tracker.record(0f, 0f, 20, 0f, 30f, 0f)
        assertTrue(tracker.warmupComplete)
        tracker.recordWasmPages(26)
        assertTrue(tracker.wasmPagesGrewAfterWarmup)
        assertEquals(6, tracker.wasmGrowthPages)
        val snap = tracker.snapshot()
        assertTrue(snap.wasmPagesGrewAfterWarmup)
        assertEquals(20, snap.wasmBaselinePages)
        assertEquals(26, snap.wasmLinearMemoryPages)
        assertEquals(6, snap.wasmGrowthPages)
    }

    @Test
    fun trackerWasmShrinkAfterWarmupIsNotGrowth() {
        val tracker = MemoryThermalTracker(warmupFrames = 1)
        tracker.record(0f, 0f, 30, 0f, 30f, 0f)
        tracker.recordWasmPages(12)
        assertFalse(tracker.wasmPagesGrewAfterWarmup)
        assertEquals(0, tracker.wasmGrowthPages)
        val snap = tracker.snapshot()
        assertFalse(snap.wasmPagesGrewAfterWarmup)
        assertEquals(0, snap.wasmGrowthPages)
    }

    @Test
    fun trackerManualCompleteWarmupCapturesBaseline() {
        val tracker = MemoryThermalTracker(warmupFrames = 0)
        tracker.record(0f, 0f, 14, 0f, 30f, 0f)
        assertFalse(tracker.warmupComplete)
        tracker.completeWarmup()
        assertTrue(tracker.warmupComplete)
        assertEquals(14, tracker.wasmBaselinePages)
        tracker.recordWasmPages(15)
        assertTrue(tracker.wasmPagesGrewAfterWarmup)
        assertEquals(1, tracker.wasmGrowthPages)
    }

    @Test
    fun trackerResetClearsWarmupAndReadings() {
        val tracker = MemoryThermalTracker(warmupFrames = 1)
        tracker.record(500f, 100f, 20, 4096f, 44f, 2500f)
        tracker.recordWasmPages(30)
        tracker.reset()
        assertFalse(tracker.warmupComplete)
        assertEquals(0, tracker.wasmLinearMemoryPages)
        assertEquals(0, tracker.wasmBaselinePages)
        assertEquals(0f, tracker.socTemperatureC)
        assertEquals(0, tracker.wasmGrowthPages)
        val snap = tracker.snapshot()
        assertEquals(0f, snap.jvmHeapMb)
        assertEquals(0f, snap.batteryDrawMw)
        assertEquals(0, snap.warmupSamples)
    }

    @Test
    fun trackerRecordWasmPagesDoesNotCountWarmupSamples() {
        val tracker = MemoryThermalTracker(warmupFrames = 2)
        tracker.recordWasmPages(5)
        tracker.recordWasmPages(9)
        assertFalse(tracker.warmupComplete)
        tracker.record(0f, 0f, 9, 0f, 30f, 0f)
        assertEquals(1, tracker.snapshot().warmupSamples)
        assertFalse(tracker.warmupComplete)
    }

    @Test
    fun trackerSnapshotPassesThroughAllMemoryFields() {
        val tracker = MemoryThermalTracker(puckRamCeilingGb = 12)
        tracker.record(640f, 256f, 48, 6144f, 44.5f, 3200f)
        tracker.completeWarmup()
        val snap = tracker.snapshot()
        assertClose(640f, snap.jvmHeapMb)
        assertClose(256f, snap.nativeHeapMb)
        assertEquals(48, snap.wasmLinearMemoryPages)
        assertClose(6144f, snap.puckRamUsedMb)
        assertClose(44.5f, snap.socTemperatureC)
        assertClose(3200f, snap.batteryDrawMw)
        assertEquals(ThermalThrottleTier.ELEVATED, snap.thermalTier)
    }

    // ── SpatialAnchorDebugModel ─────────────────────────────────────────────

    @Test
    fun anchorModelSanitizesAndClampsValues() {
        val model = SpatialAnchorDebugModel()
        assertTrue(
            model.upsertAnchor(
                AnchorDebugInfo(
                    id = "anchor-1",
                    position = SpatialDebugVector3(Float.NaN, 1f, Float.POSITIVE_INFINITY),
                    driftMm = -4f,
                    confidence = 1.7f,
                    trackingState = AnchorTrackingState.LIMITED,
                )
            )
        )
        val anchor = model.anchors().single()
        assertClose(0f, anchor.position.x)
        assertClose(1f, anchor.position.y)
        assertClose(0f, anchor.position.z)
        assertClose(0f, anchor.driftMm)
        assertClose(1f, anchor.confidence)
        assertEquals(AnchorTrackingState.LIMITED, anchor.trackingState)
    }

    @Test
    fun anchorModelRejectsBlankId() {
        val model = SpatialAnchorDebugModel()
        assertFalse(model.upsertAnchor(AnchorDebugInfo(id = "  ")))
        assertFalse(model.upsertAnchor(AnchorDebugInfo(id = "")))
        assertTrue(model.anchors().isEmpty())
    }

    @Test
    fun anchorModelTracksActiveAnchors() {
        val model = SpatialAnchorDebugModel(
            listOf(
                AnchorDebugInfo(id = "a", isActive = true),
                AnchorDebugInfo(id = "b", isActive = false),
                AnchorDebugInfo(id = "c", isActive = true),
            )
        )
        assertEquals(3, model.anchors().size)
        assertEquals(listOf("a", "c"), model.activeAnchors().map { it.id })
    }

    @Test
    fun anchorModelUpsertReplacesByIdAndKeepsOrder() {
        val model = SpatialAnchorDebugModel()
        model.upsertAnchor(AnchorDebugInfo(id = "a", driftMm = 2f))
        model.upsertAnchor(AnchorDebugInfo(id = "b", driftMm = 3f))
        model.upsertAnchor(AnchorDebugInfo(id = "a", driftMm = 9f))
        assertEquals(listOf("a", "b"), model.anchors().map { it.id })
        assertClose(9f, model.anchors().first().driftMm)
    }

    @Test
    fun anchorModelRemoveAndClear() {
        val model = SpatialAnchorDebugModel(
            listOf(AnchorDebugInfo(id = "a"), AnchorDebugInfo(id = "b"))
        )
        assertTrue(model.removeAnchor("a"))
        assertFalse(model.removeAnchor("missing"))
        assertEquals(listOf("b"), model.anchors().map { it.id })
        model.clearAnchors()
        assertTrue(model.anchors().isEmpty())
    }

    @Test
    fun anchorModelSetAnchorsReplacesCollection() {
        val model = SpatialAnchorDebugModel(listOf(AnchorDebugInfo(id = "old")))
        model.setAnchors(listOf(AnchorDebugInfo(id = "new-1"), AnchorDebugInfo(id = "new-2")))
        assertEquals(listOf("new-1", "new-2"), model.anchors().map { it.id })
    }

    @Test
    fun overlayFlagsToggleIndependently() {
        val model = SpatialAnchorDebugModel()
        assertFalse(model.flags.wireframeBoundingBoxes)
        assertFalse(model.flags.raycastRays)
        assertTrue(model.flags.anchorLabels)

        model.setWireframeBoundingBoxes(true)
        assertTrue(model.flags.wireframeBoundingBoxes)
        assertFalse(model.flags.raycastRays)

        model.setRaycastRays(true)
        model.setAnchorLabels(false)
        assertTrue(model.flags.raycastRays)
        assertFalse(model.flags.anchorLabels)

        model.setFlags(AnchorOverlayFlags())
        assertFalse(model.flags.wireframeBoundingBoxes)
        assertTrue(model.flags.anchorLabels)
    }

    // ── AlertRuleEngine ─────────────────────────────────────────────────────

    private fun emptyStats(targetHz: Int = 120): FrameTimeWindowStats =
        FrameTimeWindowStats(
            sampleCount = 0,
            targetHz = targetHz,
            targetFrameBudgetMs = 1000f / targetHz,
        )

    private fun statsWithP99(p99Ms: Float, targetHz: Int = 120): FrameTimeWindowStats =
        FrameTimeWindowStats(
            sampleCount = 30,
            targetHz = targetHz,
            targetFrameBudgetMs = 1000f / targetHz,
            p99Ms = p99Ms,
        )

    private fun cleanMemory(targetC: Float = 36f): MemoryThermalSnapshot =
        MemoryThermalSnapshot(socTemperatureC = targetC)

    private fun alertCodes(alerts: List<DevInspectorAlert>): List<DevAlertCode> =
        alerts.map { it.code }

    @Test
    fun cleanTelemetryProducesNoAlerts() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(
            frameStats = statsWithP99(4f),
            memoryThermal = cleanMemory(),
            anchors = listOf(AnchorDebugInfo(id = "a", driftMm = 4f)),
        )
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun p99Over80PercentRaisesAlert() {
        val engine = AlertRuleEngine()
        // 120 Hz budget = 8.333 ms; 80% = 6.667 ms.
        val alerts = engine.evaluate(statsWithP99(7.5f), cleanMemory(), emptyList())
        assertEquals(1, alerts.size)
        val alert = alerts.first()
        assertEquals(DevAlertCode.P99_FRAME_BUDGET, alert.code)
        assertEquals(DevAlertSeverity.WARNING, alert.severity)
        assertClose(7.5f, alert.observed)
        assertClose((1000f / 120f) * 0.8f, alert.threshold)
    }

    @Test
    fun p99Exactly80PercentDoesNotAlert() {
        val engine = AlertRuleEngine()
        val budget = 1000f / 120f
        val alerts = engine.evaluate(statsWithP99(budget * 0.8f), cleanMemory(), emptyList())
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun p99AlertThresholdScalesWithRefreshRate() {
        val engine = AlertRuleEngine()
        // 9.5 ms is above 120 Hz 80% limit (6.67 ms) but below 72 Hz limit (11.11 ms).
        assertTrue(engine.evaluate(statsWithP99(9.5f, 120), cleanMemory(), emptyList()).isNotEmpty())
        assertTrue(engine.evaluate(statsWithP99(9.5f, 72), cleanMemory(), emptyList()).isEmpty())
    }

    @Test
    fun p99AlertSkippedWhenNoSamples() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(emptyStats(), cleanMemory(), emptyList())
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun wasmGrowthAlertOnlyAfterWarmup() {
        val engine = AlertRuleEngine()
        val notWarm = MemoryThermalSnapshot(
            wasmLinearMemoryPages = 40,
            wasmBaselinePages = 10,
            wasmGrowthPages = 30,
            wasmPagesGrewAfterWarmup = false,
            warmupComplete = false,
        )
        assertTrue(engine.evaluate(emptyStats(), notWarm, emptyList()).isEmpty())

        val grown = notWarm.copy(
            wasmPagesGrewAfterWarmup = true,
            warmupComplete = true,
        )
        val alerts = engine.evaluate(emptyStats(), grown, emptyList())
        assertEquals(1, alerts.size)
        assertEquals(DevAlertCode.WASM_PAGES_GROWTH, alerts.first().code)
        assertClose(40f, alerts.first().observed)
        assertClose(10f, alerts.first().threshold)
    }

    @Test
    fun thermalAlertStrictlyAbove43() {
        val engine = AlertRuleEngine()
        assertTrue(engine.evaluate(emptyStats(), cleanMemory(43f), emptyList()).isEmpty())
        val alerts = engine.evaluate(emptyStats(), cleanMemory(43.1f), emptyList())
        assertEquals(1, alerts.size)
        assertEquals(DevAlertCode.THERMAL_HIGH, alerts.first().code)
        assertEquals(DevAlertSeverity.WARNING, alerts.first().severity)
        assertClose(43f, alerts.first().threshold)
    }

    @Test
    fun thermalCriticalSeverityAt46() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(emptyStats(), cleanMemory(46f), emptyList())
        assertEquals(1, alerts.size)
        assertEquals(DevAlertSeverity.CRITICAL, alerts.first().severity)
    }

    @Test
    fun anchorDriftAlertStrictlyAbove15() {
        val engine = AlertRuleEngine()
        assertTrue(
            engine.evaluate(
                emptyStats(),
                cleanMemory(),
                listOf(AnchorDebugInfo(id = "a", driftMm = 15f)),
            ).isEmpty()
        )
        val alerts = engine.evaluate(
            emptyStats(),
            cleanMemory(),
            listOf(AnchorDebugInfo(id = "a", driftMm = 15.5f)),
        )
        assertEquals(1, alerts.size)
        assertEquals(DevAlertCode.ANCHOR_DRIFT, alerts.first().code)
        assertEquals("a", alerts.first().anchorId)
        assertEquals(DevAlertSeverity.WARNING, alerts.first().severity)
    }

    @Test
    fun inactiveAnchorDriftIgnored() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(
            emptyStats(),
            cleanMemory(),
            listOf(AnchorDebugInfo(id = "a", driftMm = 99f, isActive = false)),
        )
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun anchorDriftCriticalAtDoubleThreshold() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(
            emptyStats(),
            cleanMemory(),
            listOf(AnchorDebugInfo(id = "a", driftMm = 30f)),
        )
        assertEquals(DevAlertSeverity.CRITICAL, alerts.single().severity)
    }

    @Test
    fun driftingAnchorsRaisePerAnchorAlerts() {
        val engine = AlertRuleEngine()
        val alerts = engine.evaluate(
            emptyStats(),
            cleanMemory(),
            listOf(
                AnchorDebugInfo(id = "a", driftMm = 16f),
                AnchorDebugInfo(id = "b", driftMm = 4f),
                AnchorDebugInfo(id = "c", driftMm = 20f),
            ),
        )
        assertEquals(2, alerts.size)
        assertEquals(listOf("a", "c"), alerts.map { it.anchorId })
        assertTrue(alerts.all { it.code == DevAlertCode.ANCHOR_DRIFT })
    }

    @Test
    fun customThresholdsOverrideDefaults() {
        val engine = AlertRuleEngine(
            DevAlertThresholds(
                p99BudgetFraction = 0.5f,
                thermalCelsius = 35f,
                thermalCriticalCelsius = 40f,
                anchorDriftMm = 5f,
            )
        )
        val alerts = engine.evaluate(
            frameStats = statsWithP99(5f),
            memoryThermal = cleanMemory(36f),
            anchors = listOf(AnchorDebugInfo(id = "a", driftMm = 6f)),
        )
        assertEquals(
            listOf(
                DevAlertCode.P99_FRAME_BUDGET,
                DevAlertCode.THERMAL_HIGH,
                DevAlertCode.ANCHOR_DRIFT,
            ),
            alertCodes(alerts),
        )
    }

    @Test
    fun thresholdsValidationRejectsBadValues() {
        val invalidCases = listOf(
            { DevAlertThresholds(p99BudgetFraction = 0f) },
            { DevAlertThresholds(thermalCelsius = -1f) },
            { DevAlertThresholds(thermalCelsius = 44f, thermalCriticalCelsius = 40f) },
            { DevAlertThresholds(anchorDriftMm = 0f) },
            { DevAlertThresholds(anchorDriftMm = Float.NaN) },
        )
        for (build in invalidCases) {
            var threw = false
            try {
                build()
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected threshold validation to throw", threw)
        }
    }

    // ── DevHudLayout ────────────────────────────────────────────────────────

    @Test
    fun hiddenLayoutHidesEverything() {
        val layout = DevHudLayout.forMode(DevHudLayoutMode.HIDDEN)
        assertEquals(DevHudLayoutMode.HIDDEN, layout.mode)
        assertFalse(layout.visible)
        assertFalse(layout.showFps)
        assertFalse(layout.showMtpLatency)
        assertFalse(layout.showBattery)
        assertFalse(layout.showSparkline)
        assertFalse(layout.showFrameBreakdown)
        assertFalse(layout.showMemoryThermal)
        assertFalse(layout.showAnchors)
        assertFalse(layout.showAlerts)
    }

    @Test
    fun compactPillShowsOnlyFpsMtpBattery() {
        val layout = DevHudLayout.forMode(DevHudLayoutMode.COMPACT_PILL)
        assertTrue(layout.visible)
        assertTrue(layout.showFps)
        assertTrue(layout.showMtpLatency)
        assertTrue(layout.showBattery)
        assertFalse(layout.showSparkline)
        assertFalse(layout.showFrameBreakdown)
        assertFalse(layout.showMemoryThermal)
        assertFalse(layout.showAnchors)
        assertFalse(layout.showAlerts)
    }

    @Test
    fun graphStripShowsSparklineAndFrameBreakdown() {
        val layout = DevHudLayout.forMode(DevHudLayoutMode.GRAPH_STRIP)
        assertTrue(layout.visible)
        assertTrue(layout.showFps)
        assertTrue(layout.showMtpLatency)
        assertTrue(layout.showSparkline)
        assertTrue(layout.showFrameBreakdown)
        assertTrue(layout.showAlerts)
        assertFalse(layout.showBattery)
        assertFalse(layout.showMemoryThermal)
        assertFalse(layout.showAnchors)
    }

    @Test
    fun fullDiagnosticsShowsAllWidgets() {
        val layout = DevHudLayout.forMode(DevHudLayoutMode.FULL_DIAGNOSTICS)
        assertTrue(layout.visible)
        assertTrue(layout.showFps)
        assertTrue(layout.showMtpLatency)
        assertTrue(layout.showBattery)
        assertTrue(layout.showSparkline)
        assertTrue(layout.showFrameBreakdown)
        assertTrue(layout.showMemoryThermal)
        assertTrue(layout.showAnchors)
        assertTrue(layout.showAlerts)
    }

    @Test
    fun layoutModesExposeWireNames() {
        assertEquals("hidden", DevHudLayoutMode.HIDDEN.wire)
        assertEquals("compact_pill", DevHudLayoutMode.COMPACT_PILL.wire)
        assertEquals("graph_strip", DevHudLayoutMode.GRAPH_STRIP.wire)
        assertEquals("full_diagnostics", DevHudLayoutMode.FULL_DIAGNOSTICS.wire)
        assertEquals(4, DevHudLayoutMode.entries.size)
    }

    // ── SpatialDevInspectorHud + StateFlow + export ─────────────────────────

    @Test
    fun hudInitialStateReflectsConfig() {
        val hud = SpatialDevInspectorHud(
            DevInspectorConfig(
                refreshRate = DevRefreshRate.HZ_90,
                puckRamCeilingGb = 12,
                initialLayoutMode = DevHudLayoutMode.GRAPH_STRIP,
                initialOverlayFlags = AnchorOverlayFlags(wireframeBoundingBoxes = true),
            )
        )
        val state = hud.state.value
        assertEquals(90, state.refreshRateHz)
        assertClose(1000f / 90f, state.targetFrameBudgetMs)
        assertEquals(12, state.memoryThermal.puckRamCeilingGb)
        assertEquals(DevHudLayoutMode.GRAPH_STRIP, state.layoutMode)
        assertEquals(DevHudLayoutMode.GRAPH_STRIP, state.layout.mode)
        assertTrue(state.overlayFlags.wireframeBoundingBoxes)
        assertFalse(state.hasAlerts)
        assertEquals(0L, state.updatedAtMillis)
    }

    @Test
    fun hudRecordFrameDoesNotPublishUntilPublishState() {
        val hud = SpatialDevInspectorHud()
        assertTrue(hud.recordFrame(4f, 5f, 11f, 64, 200, 500_000))
        assertEquals(0, hud.current.frameStats.sampleCount)
        assertEquals(1, hud.ring.sampleCount)

        val published = hud.publishState()
        assertEquals(1, published.frameStats.sampleCount)
        assertClose(4f, published.frameStats.latestCpuMs)
        assertClose(5f, published.frameStats.latestGpuMs)
        assertClose(11f, published.frameStats.latestMtpMs)
        assertEquals(1, hud.state.value.frameStats.sampleCount)
        assertFalse(hud.recordFrame(-1f, 1f, 1f, 0, 0, 0))
    }

    @Test
    fun hudPublishStateEmitsFrameStatsAndTimestamp() {
        var now = 1234L
        val hud = SpatialDevInspectorHud(clock = { now })
        hud.recordFrame(2f, 3f, 4f, 10, 20, 30)
        val state = hud.publishState()
        assertEquals(1234L, state.updatedAtMillis)
        assertEquals(1, state.frameStats.sampleCount)
        now = 5678L
        hud.recordFrame(2f, 3f, 4f, 10, 20, 30)
        assertEquals(5678L, hud.publishState().updatedAtMillis)
    }

    @Test
    fun hudRecordEnvironmentPublishesMemoryThermal() {
        val hud = SpatialDevInspectorHud(
            DevInspectorConfig(puckRamCeilingGb = 16, warmupFrames = 1)
        )
        hud.recordEnvironment(1024f, 256f, 32, 8192f, 38f, 2400f)
        val state = hud.publishState()
        val mem = state.memoryThermal
        assertClose(1024f, mem.jvmHeapMb)
        assertClose(256f, mem.nativeHeapMb)
        assertEquals(32, mem.wasmLinearMemoryPages)
        assertClose(0.5f, mem.puckRamUsageFraction)
        assertClose(38f, mem.socTemperatureC)
        assertClose(2400f, mem.batteryDrawMw)
        assertEquals(ThermalThrottleTier.NOMINAL, mem.thermalTier)
        assertTrue(mem.warmupComplete)
    }

    @Test
    fun hudWarmupGrowthProducesAlertInState() {
        val hud = SpatialDevInspectorHud(DevInspectorConfig(warmupFrames = 1))
        hud.recordEnvironment(0f, 0f, 10, 0f, 35f, 1000f)
        hud.updateWasmPages(16)
        val state = hud.publishState()
        assertEquals(listOf(DevAlertCode.WASM_PAGES_GROWTH), state.alerts.map { it.code })
    }

    @Test
    fun hudUpsertAnchorPublishesAndAlerts() {
        val hud = SpatialDevInspectorHud()
        assertTrue(hud.upsertAnchor(AnchorDebugInfo(id = "anchor-1", driftMm = 4f)))
        assertEquals(1, hud.current.anchors.size)
        assertTrue(hud.current.alerts.isEmpty())

        hud.upsertAnchor(AnchorDebugInfo(id = "anchor-1", driftMm = 22f))
        val state = hud.current
        assertEquals(1, state.anchors.size)
        assertEquals(22f, state.anchors.single().driftMm)
        assertEquals(DevAlertCode.ANCHOR_DRIFT, state.alerts.single().code)
        assertEquals("anchor-1", state.alerts.single().anchorId)
        assertFalse(hud.upsertAnchor(AnchorDebugInfo(id = " ")))
    }

    @Test
    fun hudSetAnchorsAndRemovePublishImmediately() {
        val hud = SpatialDevInspectorHud()
        hud.setAnchors(
            listOf(
                AnchorDebugInfo(id = "a", isActive = true),
                AnchorDebugInfo(id = "b", isActive = false),
            )
        )
        assertEquals(2, hud.current.anchors.size)
        assertEquals(1, hud.current.activeAnchorCount)
        assertTrue(hud.removeAnchor("a"))
        assertFalse(hud.removeAnchor("missing"))
        assertEquals(listOf("b"), hud.current.anchors.map { it.id })
        hud.clearAnchors()
        assertTrue(hud.current.anchors.isEmpty())
    }

    @Test
    fun hudSetLayoutModeUpdatesLayoutImmediately() {
        val hud = SpatialDevInspectorHud()
        assertEquals(DevHudLayoutMode.FULL_DIAGNOSTICS, hud.current.layoutMode)
        hud.setLayoutMode(DevHudLayoutMode.COMPACT_PILL)
        assertEquals(DevHudLayoutMode.COMPACT_PILL, hud.current.layoutMode)
        assertTrue(hud.current.layout.showFps)
        assertFalse(hud.current.layout.showSparkline)
        hud.setLayoutMode(DevHudLayoutMode.HIDDEN)
        assertFalse(hud.current.layout.visible)
    }

    @Test
    fun hudOverlayTogglesPublishFlags() {
        val hud = SpatialDevInspectorHud()
        hud.setWireframeBoundingBoxes(true)
        assertTrue(hud.current.overlayFlags.wireframeBoundingBoxes)
        hud.setRaycastRays(true)
        assertTrue(hud.current.overlayFlags.raycastRays)
        hud.setAnchorLabels(false)
        assertFalse(hud.current.overlayFlags.anchorLabels)
        hud.setOverlayFlags(AnchorOverlayFlags(wireframeBoundingBoxes = false))
        assertFalse(hud.current.overlayFlags.wireframeBoundingBoxes)
    }

    @Test
    fun hudResetRestoresInitialConfigState() {
        val hud = SpatialDevInspectorHud(
            DevInspectorConfig(
                refreshRate = DevRefreshRate.HZ_72,
                initialLayoutMode = DevHudLayoutMode.COMPACT_PILL,
                initialAnchors = listOf(AnchorDebugInfo(id = "init")),
                initialOverlayFlags = AnchorOverlayFlags(anchorLabels = false),
            )
        )
        hud.recordFrame(20f, 20f, 20f, 10, 20, 30)
        hud.recordEnvironment(100f, 100f, 8, 1000f, 45f, 3000f)
        hud.upsertAnchor(AnchorDebugInfo(id = "extra", driftMm = 50f))
        hud.setLayoutMode(DevHudLayoutMode.FULL_DIAGNOSTICS)
        hud.setWireframeBoundingBoxes(true)

        hud.reset()
        val state = hud.current
        assertEquals(0, state.frameStats.sampleCount)
        assertEquals(0f, state.memoryThermal.socTemperatureC)
        assertEquals(listOf("init"), state.anchors.map { it.id })
        assertEquals(DevHudLayoutMode.COMPACT_PILL, state.layoutMode)
        assertTrue(state.overlayFlags.anchorLabels.not())
        assertFalse(state.overlayFlags.wireframeBoundingBoxes)
        assertTrue(state.alerts.isEmpty())
    }

    @Test
    fun hudExportJsonIsValidAndComplete() {
        val hud = SpatialDevInspectorHud(DevInspectorConfig(warmupFrames = 1))
        hud.recordFrame(4.5f, 5.5f, 12f, 100, 500, 900_000)
        hud.recordEnvironment(800f, 200f, 24, 4096f, 39f, 2200f)
        hud.upsertAnchor(AnchorDebugInfo(id = "anchor-1", driftMm = 2f))
        hud.setLayoutMode(DevHudLayoutMode.GRAPH_STRIP)
        val json = hud.exportJson(prettyPrint = true)
        assertTrue(json.contains("\n"))
        val root = Json.parseToJsonElement(json).jsonObject
        assertNotNull(root["frameStats"])
        assertNotNull(root["memoryThermal"])
        assertNotNull(root["anchors"])
        assertNotNull(root["alerts"])
        assertNotNull(root["layoutMode"])
        assertNotNull(root["layout"])
        assertEquals("\"GRAPH_STRIP\"", root["layoutMode"].toString())
        val compact = hud.exportJson(prettyPrint = false)
        assertFalse(compact.contains("\n"))
        assertEquals(120, hud.state.value.refreshRateHz)
    }

    @Test
    fun hudExportCsvHasHeaderAndSingleRow() {
        val hud = SpatialDevInspectorHud(DevInspectorConfig(puckRamCeilingGb = 12, warmupFrames = 1))
        hud.recordFrame(4f, 6f, 12f, 88, 420, 1_200_000)
        hud.recordFrame(5f, 7f, 13f, 90, 430, 1_250_000)
        hud.recordEnvironment(640f, 128f, 18, 3072f, 41f, 1900f)
        hud.updateWasmPages(20)
        hud.upsertAnchor(AnchorDebugInfo(id = "a", driftMm = 20f))
        val csv = hud.exportCsv()
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals(2, lines.size)
        val header = lines[0].split(',')
        val row = lines[1].split(',')
        assertEquals(header.size, row.size)
        assertTrue(header.contains("fps"))
        assertTrue(header.contains("socTempC"))
        assertTrue(header.contains("sparkline"))
        assertTrue(header.contains("alertCodes"))
        assertEquals("12", row[header.indexOf("puckRamCeilingGb")])
        assertTrue(row[header.indexOf("alertCodes")].contains("wasm"))
        assertTrue(row[header.indexOf("sparkline")].contains(";"))
        assertTrue(row[header.indexOf("socTempC")].toFloat() > 40f)
    }

    @Test
    fun hudConfigValidationRejectsInvalidSettings() {
        var threw = false
        try {
            DevInspectorConfig(ringCapacity = 0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            DevInspectorConfig(puckRamCeilingGb = 24)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            DevInspectorConfig(warmupFrames = -5)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun hudMultipleAlertsAreOrderedDeterministically() {
        val hud = SpatialDevInspectorHud(
            DevInspectorConfig(
                refreshRate = DevRefreshRate.HZ_120,
                warmupFrames = 1,
                initialAnchors = listOf(
                    AnchorDebugInfo(id = "anchor-1", driftMm = 40f),
                ),
            )
        )
        // p99 over budget: single sample of 10 ms > 6.667 ms.
        hud.recordFrame(10f, 2f, 5f, 0, 0, 0)
        // Thermal > 43 C and completes warmup at 8 pages.
        hud.recordEnvironment(0f, 0f, 8, 1000f, 44f, 2500f)
        // WASM pages grow after warmup.
        hud.updateWasmPages(12)
        val state = hud.publishState()
        assertEquals(
            listOf(
                DevAlertCode.P99_FRAME_BUDGET,
                DevAlertCode.WASM_PAGES_GROWTH,
                DevAlertCode.THERMAL_HIGH,
                DevAlertCode.ANCHOR_DRIFT,
            ),
            state.alerts.map { it.code },
        )
        assertEquals(DevAlertSeverity.CRITICAL, state.alerts.last().severity)
        assertTrue(state.hasAlerts)
    }

    @Test
    fun exporterDirectJsonRoundTripContainsAllSections() {
        val state = DevInspectorState(
            refreshRateHz = 90,
            targetFrameBudgetMs = 1000f / 90f,
            frameStats = FrameTimeWindowStats(
                sampleCount = 1,
                targetHz = 90,
                targetFrameBudgetMs = 1000f / 90f,
                p99Ms = 12f,
                sparkline = listOf(0.5f),
            ),
            memoryThermal = MemoryThermalSnapshot(
                socTemperatureC = 41f,
                thermalTier = ThermalThrottleTier.MODERATE,
                batteryDrawMw = 1500f,
            ),
            layoutMode = DevHudLayoutMode.COMPACT_PILL,
            layout = DevHudLayout.forMode(DevHudLayoutMode.COMPACT_PILL),
            updatedAtMillis = 77L,
        )
        val json = DevInspectorSnapshotExporter.toJson(state, prettyPrint = false)
        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals("90", root["refreshRateHz"].toString())
        assertEquals("77", root["updatedAtMillis"].toString())
        val csv = DevInspectorSnapshotExporter.toCsv(state)
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("compact_pill"))
        assertTrue(lines[1].contains("moderate"))
        assertTrue(lines[1].contains("0.5"))
    }
}

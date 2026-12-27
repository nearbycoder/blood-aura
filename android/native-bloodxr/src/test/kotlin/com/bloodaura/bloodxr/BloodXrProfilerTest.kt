package com.bloodaura.bloodxr

import com.bloodaura.bloodxr.telemetry.BloodXrProfiler
import com.bloodaura.bloodxr.telemetry.BloodXrProfilerConfig
import com.bloodaura.bloodxr.telemetry.BloodXrRefreshTier
import com.bloodaura.bloodxr.telemetry.BloodXrWarningFlags
import com.bloodaura.bloodxr.telemetry.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrProfilerTest {

    @Test
    fun refreshTiers_supportedLadderAndFallback() {
        assertEquals(listOf(120, 90, 72), BloodXrRefreshTier.supportedHz)
        assertEquals(BloodXrRefreshTier.HZ_120, BloodXrRefreshTier.fromHz(120))
        assertEquals(BloodXrRefreshTier.HZ_90, BloodXrRefreshTier.fromHz(90))
        assertEquals(BloodXrRefreshTier.HZ_72, BloodXrRefreshTier.fromHz(72))
        assertNull(BloodXrRefreshTier.fromHz(75))
        assertEquals(BloodXrRefreshTier.HZ_120, BloodXrRefreshTier.nearest(115))
        assertEquals(BloodXrRefreshTier.HZ_90, BloodXrRefreshTier.nearest(100))
        assertEquals(BloodXrRefreshTier.HZ_72, BloodXrRefreshTier.nearest(50))
        assertEquals(BloodXrRefreshTier.HZ_90, BloodXrRefreshTier.HZ_120.nextLower())
        assertEquals(BloodXrRefreshTier.HZ_72, BloodXrRefreshTier.HZ_90.nextLower())
        assertEquals(BloodXrRefreshTier.HZ_72, BloodXrRefreshTier.HZ_72.nextLower())
    }

    @Test
    fun frameBudget_matches72_90_120HzIntervals() {
        assertEquals(8.333333, BloodXrProfiler.frameBudgetMsFor(120), 1e-4)
        assertEquals(11.111111, BloodXrProfiler.frameBudgetMsFor(90), 1e-4)
        assertEquals(13.888889, BloodXrProfiler.frameBudgetMsFor(72), 1e-4)
        assertEquals(0.0, BloodXrProfiler.frameBudgetMsFor(0), 0.0)
        assertEquals(0.0, BloodXrProfiler.frameBudgetMsFor(-1), 0.0)

        val profiler = BloodXrProfiler()
        assertEquals(120, profiler.targetRefreshHz)
        assertEquals(BloodXrRefreshTier.HZ_120, profiler.targetTier)
        assertEquals(8.333333f, profiler.frameBudgetMs, 1e-4f)
    }

    @Test
    fun thermalTiers_mapTemperaturesAndRefreshRecommendations() {
        assertEquals(ThermalTier.NOMINAL, BloodXrProfiler.thermalTierForTemperature(41.99f))
        assertEquals(ThermalTier.WARM, BloodXrProfiler.thermalTierForTemperature(42f))
        assertEquals(ThermalTier.WARM, BloodXrProfiler.thermalTierForTemperature(46.99f))
        assertEquals(ThermalTier.HOT, BloodXrProfiler.thermalTierForTemperature(47f))
        assertEquals(ThermalTier.HOT, BloodXrProfiler.thermalTierForTemperature(60f))
        assertEquals(120, ThermalTier.NOMINAL.recommendedHz)
        assertEquals(90, ThermalTier.WARM.recommendedHz)
        assertEquals(72, ThermalTier.HOT.recommendedHz)

        assertEquals(
            120,
            BloodXrProfiler.recommendedRefreshHz(120, 30f, sustainedOverBudget = false),
        )
        assertEquals(
            90,
            BloodXrProfiler.recommendedRefreshHz(120, 43f, sustainedOverBudget = false),
        )
        assertEquals(
            90,
            BloodXrProfiler.recommendedRefreshHz(120, 50f, sustainedOverBudget = false),
        )
        assertEquals(
            72,
            BloodXrProfiler.recommendedRefreshHz(90, 50f, sustainedOverBudget = false),
        )
        assertEquals(
            72,
            BloodXrProfiler.recommendedRefreshHz(72, 50f, sustainedOverBudget = true),
        )
        assertEquals(
            90,
            BloodXrProfiler.recommendedRefreshHz(120, 30f, sustainedOverBudget = true),
        )
        assertEquals(
            72,
            BloodXrProfiler.recommendedRefreshHz(90, 30f, sustainedOverBudget = true),
        )
    }

    @Test
    fun initialSnapshot_isEmptyAndNominal() {
        val profiler = BloodXrProfiler()
        val snapshot = profiler.snapshot()

        assertEquals(120, snapshot.targetRefreshHz)
        assertEquals(120, snapshot.recommendedRefreshHz)
        assertEquals(8.333333f, snapshot.frameBudgetMs, 1e-4f)
        assertEquals(0L, snapshot.totalFrames)
        assertEquals(0, snapshot.windowSamples)
        assertEquals(0f, snapshot.frameLastMs, 0f)
        assertEquals(0f, snapshot.frameP50Ms, 0f)
        assertEquals(0f, snapshot.frameP95Ms, 0f)
        assertEquals(0f, snapshot.frameP99Ms, 0f)
        assertEquals(0f, snapshot.frameMinMs, 0f)
        assertEquals(0f, snapshot.frameMaxMs, 0f)
        assertEquals(0f, snapshot.frameAvgMs, 0f)
        assertEquals(0f, snapshot.p95Utilization, 0f)
        assertEquals(0f, snapshot.p99Utilization, 0f)
        assertFalse(snapshot.p95OverBudget)
        assertFalse(snapshot.p99OverBudget)
        assertEquals(0L, snapshot.missedFrameCount)
        assertEquals(0f, snapshot.missedFrameRatio, 0f)
        assertEquals(0, snapshot.consecutiveOverBudgetFrames)
        assertEquals(0f, snapshot.drawsAvg, 0f)
        assertEquals(0, snapshot.drawsMax)
        assertEquals(0, snapshot.drawsLast)
        assertEquals(0f, snapshot.instancesAvg, 0f)
        assertEquals(0, snapshot.instancesMax)
        assertEquals(0, snapshot.instancesLast)
        assertEquals(0f, snapshot.trianglesAvg, 0f)
        assertEquals(0, snapshot.trianglesLast)
        assertEquals(0L, snapshot.zeroAllocFrameCount)
        assertEquals(0L, snapshot.allocatedFrameCount)
        assertEquals(0L, snapshot.totalAllocatedBytes)
        assertEquals(0L, snapshot.maxAllocatedBytes)
        assertEquals(0f, snapshot.zeroAllocRatio, 0f)
        assertFalse(snapshot.zeroAllocVerified)
        assertFalse(profiler.isZeroAllocVerified)
        assertEquals(0f, snapshot.x1sMotionToPhotonP50Ms, 0f)
        assertEquals(0f, snapshot.x1sMotionToPhotonP95Ms, 0f)
        assertEquals(0f, snapshot.x1sMotionToPhotonMaxMs, 0f)
        assertEquals(3.5f, snapshot.x1sLatencyBudgetMs, 0f)
        assertFalse(snapshot.x1sLatencyExceeded)
        assertEquals(0L, snapshot.x1sExceededFrameCount)
        assertFalse(snapshot.hasThermalReading)
        assertEquals(ThermalTier.NOMINAL, snapshot.thermalTier)
        assertFalse(snapshot.thermalWarning)
        assertFalse(snapshot.thermalThrottling)
        assertEquals(0, snapshot.autoStepCount)
        assertEquals(BloodXrWarningFlags.NONE, snapshot.warningFlags)
        assertEquals(0, profiler.autoStepDownCount)
    }

    @Test
    fun rollingFrameStats_percentilesForKnownWindow() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 10,
                targetRefreshHz = 120,
                autoStepDown = false,
            ),
        )
        for (i in 1..10) {
            assertFalse(profiler.recordFrame(i.toFloat(), draws = 1, instances = 1))
        }
        val snapshot = profiler.snapshot()

        assertEquals(10L, snapshot.totalFrames)
        assertEquals(10, snapshot.windowSamples)
        assertEquals(10f, snapshot.frameLastMs, 0f)
        assertEquals(1f, snapshot.frameMinMs, 0f)
        assertEquals(10f, snapshot.frameMaxMs, 0f)
        assertEquals(5.5f, snapshot.frameAvgMs, 1e-4f)
        assertEquals(5.5f, snapshot.frameP50Ms, 1e-4f)
        assertEquals(9.55f, snapshot.frameP95Ms, 1e-4f)
        assertEquals(9.91f, snapshot.frameP99Ms, 1e-4f)
    }

    @Test
    fun rollingWindow_wrapsAndEvictsOldestSamples() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 4,
                targetRefreshHz = 120,
                autoStepDown = false,
            ),
        )
        for (value in 1..8) {
            profiler.recordFrame(value.toFloat(), draws = value, instances = value * 10)
        }
        val snapshot = profiler.snapshot()

        assertEquals(8L, snapshot.totalFrames)
        assertEquals(4, snapshot.windowSamples)
        assertEquals(8f, snapshot.frameLastMs, 0f)
        assertEquals(5f, snapshot.frameMinMs, 0f)
        assertEquals(8f, snapshot.frameMaxMs, 0f)
        assertEquals(6.5f, snapshot.frameAvgMs, 1e-4f)
        assertEquals(6.5f, snapshot.frameP50Ms, 1e-4f)
        assertEquals(7.85f, snapshot.frameP95Ms, 1e-4f)
        assertEquals(7.97f, snapshot.frameP99Ms, 1e-4f)
        // Draw/instance averages use the same last-4 rolling window.
        assertEquals(6.5f, snapshot.drawsAvg, 1e-4f)
        assertEquals(8, snapshot.drawsMax)
        assertEquals(8, snapshot.drawsLast)
        assertEquals(65f, snapshot.instancesAvg, 1e-4f)
        assertEquals(80, snapshot.instancesMax)
        assertEquals(80, snapshot.instancesLast)
    }

    @Test
    fun drawInstanceAndTriangleCounts_trackAverageMaxAndLast() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 4,
                targetRefreshHz = 90,
                autoStepDown = false,
            ),
        )
        profiler.recordFrame(5f, draws = 10, instances = 100, triangles = 1_000)
        profiler.recordFrame(5f, draws = 20, instances = 200, triangles = 2_000)
        profiler.recordFrame(5f, draws = 30, instances = 300, triangles = 3_000)
        profiler.recordFrame(5f, draws = 40, instances = 400, triangles = 4_000)

        var snapshot = profiler.snapshot()
        assertEquals(25f, snapshot.drawsAvg, 1e-4f)
        assertEquals(40, snapshot.drawsMax)
        assertEquals(40, snapshot.drawsLast)
        assertEquals(250f, snapshot.instancesAvg, 1e-4f)
        assertEquals(400, snapshot.instancesMax)
        assertEquals(400, snapshot.instancesLast)
        assertEquals(2_500f, snapshot.trianglesAvg, 1e-4f)
        assertEquals(4_000, snapshot.trianglesLast)

        profiler.recordFrame(5f, draws = 50, instances = 500, triangles = 5_000)
        snapshot = profiler.snapshot()
        assertEquals(5L, snapshot.totalFrames)
        assertEquals(35f, snapshot.drawsAvg, 1e-4f)
        assertEquals(50, snapshot.drawsMax)
        assertEquals(50, snapshot.drawsLast)
        assertEquals(350f, snapshot.instancesAvg, 1e-4f)
        assertEquals(500, snapshot.instancesMax)
        assertEquals(500, snapshot.instancesLast)
        assertEquals(3_500f, snapshot.trianglesAvg, 1e-4f)
        assertEquals(5_000, snapshot.trianglesLast)
    }

    @Test
    fun missedFrames_andBudgetUtilization_areReported() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 10,
                targetRefreshHz = 120,
                autoStepDown = false,
                overBudgetStepFrames = 12,
            ),
        )
        repeat(6) { profiler.recordFrame(8.0f, draws = 2, instances = 4) }
        repeat(4) { profiler.recordFrame(12.0f, draws = 2, instances = 4) }

        val snapshot = profiler.snapshot()
        assertEquals(10L, snapshot.totalFrames)
        assertEquals(4L, snapshot.missedFrameCount)
        assertEquals(0.4f, snapshot.missedFrameRatio, 1e-4f)
        assertEquals(4, snapshot.consecutiveOverBudgetFrames)
        assertEquals(8f, snapshot.frameMinMs, 0f)
        assertEquals(12f, snapshot.frameMaxMs, 0f)
        assertEquals(9.6f, snapshot.frameAvgMs, 1e-4f)
        assertEquals(8f, snapshot.frameP50Ms, 1e-4f)
        assertEquals(12f, snapshot.frameP95Ms, 1e-4f)
        assertEquals(12f, snapshot.frameP99Ms, 1e-4f)
        assertEquals(12f / 8.333333f, snapshot.p95Utilization, 1e-3f)
        assertEquals(12f / 8.333333f, snapshot.p99Utilization, 1e-3f)
        assertTrue(snapshot.p95OverBudget)
        assertTrue(snapshot.p99OverBudget)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.P95_OVER_BUDGET))
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.P99_OVER_BUDGET))
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.SUSTAINED_OVER_BUDGET))
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
    }

    @Test
    fun frameWithinBudget_resetsConsecutiveOverBudgetCounter() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = false,
            ),
        )
        repeat(3) { profiler.recordFrame(9f, draws = 1, instances = 1) }
        assertEquals(3, profiler.snapshot().consecutiveOverBudgetFrames)
        profiler.recordFrame(8f, draws = 1, instances = 1)

        val snapshot = profiler.snapshot()
        assertEquals(0, snapshot.consecutiveOverBudgetFrames)
        assertEquals(3L, snapshot.missedFrameCount)
        assertEquals(0.75f, snapshot.missedFrameRatio, 1e-4f)
    }

    @Test
    fun sustainedOverBudget_autoStepsDown120To90To72() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 20,
                targetRefreshHz = 120,
                autoStepDown = true,
                overBudgetStepFrames = 3,
                stepCooldownFrames = 2,
            ),
        )
        val steppedAt120 = listOf(
            profiler.recordFrame(9f, draws = 4, instances = 40),
            profiler.recordFrame(9f, draws = 4, instances = 40),
            profiler.recordFrame(9f, draws = 4, instances = 40),
        )
        assertEquals(listOf(false, false, true), steppedAt120)
        assertEquals(90, profiler.targetRefreshHz)
        assertEquals(BloodXrRefreshTier.HZ_90, profiler.targetTier)
        assertEquals(1, profiler.autoStepDownCount)
        assertEquals(3L, profiler.snapshot().missedFrameCount)
        assertEquals(90, profiler.snapshot().recommendedRefreshHz)

        // 12 ms now exceeds the 90 Hz budget (11.11 ms), then steps to 72 Hz.
        val steppedAt90 = listOf(
            profiler.recordFrame(12f, draws = 4, instances = 40),
            profiler.recordFrame(12f, draws = 4, instances = 40),
            profiler.recordFrame(12f, draws = 4, instances = 40),
        )
        assertEquals(listOf(false, false, true), steppedAt90)
        assertEquals(72, profiler.targetRefreshHz)
        assertEquals(2, profiler.autoStepDownCount)
        assertEquals(72, profiler.snapshot().recommendedRefreshHz)

        // 72 Hz is the floor; further slow frames never step below it.
        repeat(5) {
            assertFalse(profiler.recordFrame(20f, draws = 4, instances = 40))
        }
        val snapshot = profiler.snapshot()
        assertEquals(72, snapshot.targetRefreshHz)
        assertEquals(72, snapshot.recommendedRefreshHz)
        assertEquals(2, snapshot.autoStepCount)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.SUSTAINED_OVER_BUDGET))
        assertEquals(13.888889f, snapshot.frameBudgetMs, 1e-4f)
    }

    @Test
    fun thermalTiers_autoStepOneRungPerCooldown() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = true,
                overBudgetStepFrames = 100,
                stepCooldownFrames = 3,
                thermalWarmC = 42f,
                thermalHotC = 47f,
            ),
        )
        // Fast frames never trigger pacing steps; thermal tier WARM steps 120 -> 90 -> 72.
        assertTrue(profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 43f))
        assertFalse(profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 43f))
        assertFalse(profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 43f))
        assertTrue(profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 43f))
        val snapshot = profiler.snapshot()

        assertEquals(72, snapshot.targetRefreshHz)
        assertEquals(2, snapshot.autoStepCount)
        assertEquals(72, snapshot.recommendedRefreshHz)
        assertEquals(43f, snapshot.thermalTemperatureC, 0f)
        assertTrue(snapshot.hasThermalReading)
        assertEquals(ThermalTier.WARM, snapshot.thermalTier)
        assertTrue(snapshot.thermalWarning)
        assertFalse(snapshot.thermalThrottling)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))
        assertEquals(0L, snapshot.missedFrameCount)
    }

    @Test
    fun updateThermalTemperature_stepsDownAndTracksHotThrottling() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = true,
                overBudgetStepFrames = 100,
                stepCooldownFrames = 2,
                thermalWarmC = 42f,
                thermalHotC = 47f,
            ),
        )
        assertTrue(profiler.updateThermalTemperature(48f))
        assertEquals(90, profiler.targetRefreshHz)
        val hot = profiler.snapshot()
        assertEquals(ThermalTier.HOT, hot.thermalTier)
        assertTrue(hot.thermalWarning)
        assertTrue(hot.thermalThrottling)
        assertTrue(hot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
        assertTrue(hot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))
        assertEquals(72, hot.recommendedRefreshHz)

        // No frames elapsed yet, so cooldown prevents the second rung immediately.
        assertFalse(profiler.updateThermalTemperature(48f))
        assertFalse(profiler.recordFrame(5f, draws = 1, instances = 1))
        assertTrue(profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 48f))
        assertEquals(72, profiler.targetRefreshHz)
        assertEquals(2, profiler.autoStepDownCount)
    }

    @Test
    fun autoStepDisabled_recommendsWithoutChangingTarget() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = false,
                overBudgetStepFrames = 2,
            ),
        )
        repeat(3) { profiler.recordFrame(10f, draws = 2, instances = 8) }
        var snapshot = profiler.snapshot()
        assertEquals(120, snapshot.targetRefreshHz)
        assertEquals(90, snapshot.recommendedRefreshHz)
        assertEquals(0, snapshot.autoStepCount)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.SUSTAINED_OVER_BUDGET))
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.P95_OVER_BUDGET))
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.P99_OVER_BUDGET))

        profiler.updateThermalTemperature(50f)
        snapshot = profiler.snapshot()
        assertEquals(120, snapshot.targetRefreshHz)
        assertEquals(90, snapshot.recommendedRefreshHz)
        assertEquals(ThermalTier.HOT, snapshot.thermalTier)
        assertTrue(snapshot.thermalThrottling)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))
        assertEquals(0, profiler.autoStepDownCount)
    }

    @Test
    fun zeroAllocVerification_tracksZeroAndNonZeroAllocationFrames() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = false,
            ),
        )
        repeat(3) {
            assertFalse(
                profiler.recordFrame(6f, draws = 8, instances = 16, allocatedBytes = 0L),
            )
        }
        var snapshot = profiler.snapshot()
        assertEquals(3L, snapshot.zeroAllocFrameCount)
        assertEquals(0L, snapshot.allocatedFrameCount)
        assertEquals(0L, snapshot.totalAllocatedBytes)
        assertEquals(0L, snapshot.maxAllocatedBytes)
        assertEquals(1f, snapshot.zeroAllocRatio, 0f)
        assertTrue(snapshot.zeroAllocVerified)
        assertTrue(profiler.isZeroAllocVerified)
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.NON_ZERO_ALLOC_FRAME))

        profiler.recordFrame(6f, draws = 8, instances = 16, allocatedBytes = 128L)
        snapshot = profiler.snapshot()
        assertEquals(3L, snapshot.zeroAllocFrameCount)
        assertEquals(1L, snapshot.allocatedFrameCount)
        assertEquals(128L, snapshot.totalAllocatedBytes)
        assertEquals(128L, snapshot.maxAllocatedBytes)
        assertEquals(0.75f, snapshot.zeroAllocRatio, 1e-4f)
        assertFalse(snapshot.zeroAllocVerified)
        assertFalse(profiler.isZeroAllocVerified)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.NON_ZERO_ALLOC_FRAME))

        profiler.recordFrame(6f, draws = 8, instances = 16, allocatedBytes = 64L)
        snapshot = profiler.snapshot()
        assertEquals(3L, snapshot.zeroAllocFrameCount)
        assertEquals(2L, snapshot.allocatedFrameCount)
        assertEquals(192L, snapshot.totalAllocatedBytes)
        assertEquals(128L, snapshot.maxAllocatedBytes)
        assertEquals(0.6f, snapshot.zeroAllocRatio, 1e-4f)
        assertFalse(snapshot.zeroAllocVerified)
    }

    @Test
    fun x1sMotionToPhoton_tracksPercentilesAndBudgetExceedance() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 5,
                targetRefreshHz = 120,
                autoStepDown = false,
                x1sLatencyBudgetMs = 3.5f,
            ),
        )
        profiler.recordFrame(6f, draws = 1, instances = 1)
        var snapshot = profiler.snapshot()
        assertEquals(3.0f, snapshot.x1sMotionToPhotonP50Ms, 0f)
        assertEquals(3.0f, snapshot.x1sMotionToPhotonP95Ms, 0f)
        assertEquals(3.0f, snapshot.x1sMotionToPhotonMaxMs, 0f)
        assertFalse(snapshot.x1sLatencyExceeded)
        assertEquals(0L, snapshot.x1sExceededFrameCount)
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.X1S_LATENCY_EXCEEDED))

        val latencies = listOf(2.8f, 3.0f, 3.2f, 3.4f, 4.0f)
        val profiler2 = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 5,
                targetRefreshHz = 120,
                autoStepDown = false,
                x1sLatencyBudgetMs = 3.5f,
            ),
        )
        for (latency in latencies) {
            profiler2.recordFrame(6f, draws = 1, instances = 1, x1sMotionToPhotonMs = latency)
        }
        snapshot = profiler2.snapshot()
        assertEquals(3.2f, snapshot.x1sMotionToPhotonP50Ms, 1e-4f)
        assertEquals(3.88f, snapshot.x1sMotionToPhotonP95Ms, 1e-4f)
        assertEquals(4.0f, snapshot.x1sMotionToPhotonMaxMs, 0f)
        assertTrue(snapshot.x1sLatencyExceeded)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.X1S_LATENCY_EXCEEDED))
        assertEquals(1L, snapshot.x1sExceededFrameCount)
        assertEquals(3.5f, snapshot.x1sLatencyBudgetMs, 0f)
        assertEquals(3.0f, BloodXrProfiler.X1S_MOTION_TO_PHOTON_MS, 0f)
    }

    @Test
    fun thermalFlags_updateWithReadingsAndPersistAcrossFrames() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 8,
                targetRefreshHz = 120,
                autoStepDown = false,
                thermalWarmC = 42f,
                thermalHotC = 47f,
            ),
        )
        profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 41.9f)
        var snapshot = profiler.snapshot()
        assertEquals(41.9f, snapshot.thermalTemperatureC, 0f)
        assertTrue(snapshot.hasThermalReading)
        assertEquals(ThermalTier.NOMINAL, snapshot.thermalTier)
        assertFalse(snapshot.thermalWarning)
        assertFalse(snapshot.thermalThrottling)

        // A frame without a temperature sample keeps the previous puck reading.
        profiler.recordFrame(5f, draws = 1, instances = 1)
        snapshot = profiler.snapshot()
        assertEquals(41.9f, snapshot.thermalTemperatureC, 0f)
        assertEquals(ThermalTier.NOMINAL, snapshot.thermalTier)

        profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 42f)
        snapshot = profiler.snapshot()
        assertEquals(ThermalTier.WARM, snapshot.thermalTier)
        assertTrue(snapshot.thermalWarning)
        assertFalse(snapshot.thermalThrottling)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))

        profiler.recordFrame(5f, draws = 1, instances = 1, temperatureC = 47f)
        snapshot = profiler.snapshot()
        assertEquals(ThermalTier.HOT, snapshot.thermalTier)
        assertTrue(snapshot.thermalWarning)
        assertTrue(snapshot.thermalThrottling)
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
        assertTrue(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))

        profiler.updateThermalTemperature(30f)
        snapshot = profiler.snapshot()
        assertEquals(30f, snapshot.thermalTemperatureC, 0f)
        assertTrue(snapshot.hasThermalReading)
        assertEquals(ThermalTier.NOMINAL, snapshot.thermalTier)
        assertFalse(snapshot.thermalWarning)
        assertFalse(snapshot.thermalThrottling)
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_WARNING))
        assertFalse(snapshot.hasWarning(BloodXrWarningFlags.THERMAL_THROTTLING))
    }

    @Test
    fun windowSizeOne_percentilesReturnSingleSample() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 1,
                targetRefreshHz = 90,
                autoStepDown = false,
            ),
        )
        profiler.recordFrame(7f, draws = 2, instances = 3, triangles = 4)
        var snapshot = profiler.snapshot()
        assertEquals(1, snapshot.windowSamples)
        assertEquals(7f, snapshot.frameP50Ms, 0f)
        assertEquals(7f, snapshot.frameP95Ms, 0f)
        assertEquals(7f, snapshot.frameP99Ms, 0f)
        assertEquals(7f, snapshot.frameMinMs, 0f)
        assertEquals(7f, snapshot.frameMaxMs, 0f)
        assertEquals(7f, snapshot.frameAvgMs, 0f)
        assertEquals(2f, snapshot.drawsAvg, 0f)
        assertEquals(2, snapshot.drawsMax)
        assertEquals(3f, snapshot.instancesAvg, 0f)
        assertEquals(3, snapshot.instancesMax)

        profiler.recordFrame(9f, draws = 5, instances = 6, triangles = 7)
        snapshot = profiler.snapshot()
        assertEquals(2L, snapshot.totalFrames)
        assertEquals(1, snapshot.windowSamples)
        assertEquals(9f, snapshot.frameP50Ms, 0f)
        assertEquals(9f, snapshot.frameP95Ms, 0f)
        assertEquals(9f, snapshot.frameP99Ms, 0f)
        assertEquals(9f, snapshot.frameAvgMs, 0f)
        assertEquals(5f, snapshot.drawsAvg, 0f)
        assertEquals(5, snapshot.drawsMax)
        assertEquals(5, snapshot.drawsLast)
        assertEquals(6f, snapshot.instancesAvg, 0f)
        assertEquals(6, snapshot.instancesMax)
        assertEquals(6, snapshot.instancesLast)
        assertEquals(7, snapshot.trianglesLast)
    }

    @Test
    fun reset_clearsWindowsCountersThermalAndAutoStepState() {
        val profiler = BloodXrProfiler(
            BloodXrProfilerConfig(
                windowSize = 4,
                targetRefreshHz = 90,
                autoStepDown = true,
                overBudgetStepFrames = 1,
                stepCooldownFrames = 0,
                thermalWarmC = 42f,
                thermalHotC = 47f,
            ),
        )
        assertTrue(
            profiler.recordFrame(
                12f,
                draws = 5,
                instances = 25,
                triangles = 100,
                allocatedBytes = 16L,
                x1sMotionToPhotonMs = 4f,
                temperatureC = 48f,
            ),
        )
        var snapshot = profiler.snapshot()
        assertEquals(72, snapshot.targetRefreshHz)
        assertEquals(1, snapshot.autoStepCount)
        assertEquals(1L, snapshot.totalFrames)
        assertEquals(1L, snapshot.allocatedFrameCount)
        assertEquals(1L, snapshot.x1sExceededFrameCount)
        assertEquals(ThermalTier.HOT, snapshot.thermalTier)

        profiler.reset()
        snapshot = profiler.snapshot()
        assertEquals(90, snapshot.targetRefreshHz)
        assertEquals(90, snapshot.recommendedRefreshHz)
        assertEquals(0, snapshot.autoStepCount)
        assertEquals(0L, snapshot.totalFrames)
        assertEquals(0, snapshot.windowSamples)
        assertEquals(0f, snapshot.frameP50Ms, 0f)
        assertEquals(0f, snapshot.frameP95Ms, 0f)
        assertEquals(0f, snapshot.frameP99Ms, 0f)
        assertEquals(0f, snapshot.frameAvgMs, 0f)
        assertEquals(0f, snapshot.frameLastMs, 0f)
        assertEquals(0L, snapshot.missedFrameCount)
        assertEquals(0, snapshot.consecutiveOverBudgetFrames)
        assertEquals(0f, snapshot.drawsAvg, 0f)
        assertEquals(0, snapshot.drawsMax)
        assertEquals(0, snapshot.drawsLast)
        assertEquals(0f, snapshot.instancesAvg, 0f)
        assertEquals(0, snapshot.instancesMax)
        assertEquals(0, snapshot.instancesLast)
        assertEquals(0f, snapshot.trianglesAvg, 0f)
        assertEquals(0, snapshot.trianglesLast)
        assertEquals(0L, snapshot.zeroAllocFrameCount)
        assertEquals(0L, snapshot.allocatedFrameCount)
        assertEquals(0L, snapshot.totalAllocatedBytes)
        assertEquals(0L, snapshot.maxAllocatedBytes)
        assertEquals(0f, snapshot.zeroAllocRatio, 0f)
        assertFalse(snapshot.zeroAllocVerified)
        assertEquals(0L, snapshot.x1sExceededFrameCount)
        assertFalse(snapshot.hasThermalReading)
        assertEquals(ThermalTier.NOMINAL, snapshot.thermalTier)
        assertFalse(snapshot.thermalWarning)
        assertEquals(0, snapshot.warningFlags)
        assertEquals(0, profiler.autoStepDownCount)
    }

    @Test
    fun setTargetRefreshHz_switchesBudgetAndRejectsUnsupportedRates() {
        val profiler = BloodXrProfiler()
        profiler.setTargetRefreshHz(90)
        assertEquals(90, profiler.targetRefreshHz)
        assertEquals(11.111111f, profiler.frameBudgetMs, 1e-4f)
        profiler.setTargetRefreshHz(72)
        assertEquals(72, profiler.targetRefreshHz)
        assertEquals(13.888889f, profiler.frameBudgetMs, 1e-4f)
        profiler.setTargetRefreshHz(120)
        assertEquals(120, profiler.targetRefreshHz)
        assertThrows(IllegalArgumentException::class.java) {
            profiler.setTargetRefreshHz(60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.setTargetRefreshHz(144)
        }
    }

    @Test
    fun recordFrame_rejectsInvalidArguments() {
        val profiler = BloodXrProfiler()

        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(0f, draws = 1, instances = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(-1f, draws = 1, instances = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(Float.NaN, draws = 1, instances = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(Float.POSITIVE_INFINITY, draws = 1, instances = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = -1, instances = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = 1, instances = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = 1, instances = 1, triangles = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = 1, instances = 1, allocatedBytes = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = 1, instances = 1, x1sMotionToPhotonMs = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(5f, draws = 1, instances = 1, x1sMotionToPhotonMs = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.recordFrame(
                5f,
                draws = 1,
                instances = 1,
                temperatureC = Float.POSITIVE_INFINITY,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            profiler.updateThermalTemperature(Float.NaN)
        }
        assertEquals(0L, profiler.snapshot().totalFrames)
    }

    @Test
    fun configValidation_rejectsInvalidThresholdsAndSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(windowSize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(targetRefreshHz = 75)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(overBudgetStepFrames = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(stepCooldownFrames = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(thermalWarmC = 47f, thermalHotC = 47f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(thermalWarmC = 50f, thermalHotC = 42f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(x1sLatencyBudgetMs = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(p95BudgetFraction = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrProfilerConfig(p99BudgetFraction = -0.5f)
        }

        assertNotNull(
            BloodXrProfiler(
                BloodXrProfilerConfig(
                    windowSize = 16,
                    targetRefreshHz = 72,
                    autoStepDown = false,
                    thermalWarmC = 40f,
                    thermalHotC = 45f,
                ),
            ),
        )
    }
}

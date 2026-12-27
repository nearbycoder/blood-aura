package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LowLatencyFramePacerProTest {

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun sample(
        rttMs: Float = 12f,
        jitterMs: Float = 1f,
        decodeMs: Float = 5f,
        compositorMs: Float = 2f,
        dropRatio: Float = 0f,
        brightness: Float = 1f,
        bfiRequested: Boolean = true,
    ) = LatencyInputSample(
        networkRttMs = rttMs,
        jitterMs = jitterMs,
        videoDecodeMs = decodeMs,
        compositorSubmitMs = compositorMs,
        frameDropRatio = dropRatio,
        brightnessHeadroom = brightness,
        bfiRequested = bfiRequested,
    )

    private fun pacer(
        windowSize: Int = LowLatencyFramePacerPro.DEFAULT_WINDOW_SIZE,
        warpMs: Float = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
        maxRefreshHz: Int = 120,
        now: Long = 1_000L,
    ) = LowLatencyFramePacerPro(
        windowSize = windowSize,
        x1sOpticalWarpMs = warpMs,
        maxRefreshHz = maxRefreshHz,
        clock = { now },
    )

    // ── Constants & hardware contract ──────────────────────────────────────

    @Test
    fun hardwareContract_usesX1sThreeMillisecondWarpAndSupportedRefreshRates() {
        assertEquals(3.0f, AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS, 0f)
        assertEquals(3.0f, LowLatencyFramePacerPro.X1S_OPTICAL_WARP_MS, 0f)
        assertEquals(3.0f, LatencyBreakdown(0f, 0f, 0f, 0f).x1sOpticalWarpMs, 0f)
        assertEquals(0, LowLatencyFramePacerPro.MIN_JITTER_BUFFER_FRAMES)
        assertEquals(2, LowLatencyFramePacerPro.MAX_JITTER_BUFFER_FRAMES)
        assertEquals(18f, LowLatencyFramePacerPro.COMPETITIVE_A_PLUS_LIMIT_MS, 0f)
        assertEquals(28f, LowLatencyFramePacerPro.RESPONSIVE_A_LIMIT_MS, 0f)
        assertEquals(45f, LowLatencyFramePacerPro.PLAYABLE_B_LIMIT_MS, 0f)
    }

    @Test
    fun breakdown_sumsAllFiveStagesIncludingX1sWarp() {
        val breakdown = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 20f,
            jitterBufferFrames = 1,
            refreshHz = 120,
            videoDecodeMs = 4f,
            compositorSubmitMs = 2f,
        )
        assertEquals(10f, breakdown.networkHalfRttMs, 1e-4f)
        assertEquals(1000f / 120f, breakdown.jitterBufferMs, 1e-4f)
        assertEquals(4f, breakdown.videoDecodeMs, 1e-4f)
        assertEquals(2f, breakdown.compositorSubmitMs, 1e-4f)
        assertEquals(3f, breakdown.x1sOpticalWarpMs, 1e-4f)
        assertEquals(1, breakdown.jitterBufferFrames)
        assertEquals(120, breakdown.refreshHz)
        assertEquals(10f + 1000f / 120f + 4f + 2f + 3f, breakdown.totalMs, 1e-4f)
        assertEquals(LatencyGrade.RESPONSIVE_A, breakdown.grade())
    }

    @Test
    fun breakdown_jitterBufferScalesWithFramesAndRefreshRate() {
        val oneAt72 = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 0f,
            jitterBufferFrames = 1,
            refreshHz = 72,
            videoDecodeMs = 0f,
            compositorSubmitMs = 0f,
            x1sOpticalWarpMs = 0f,
        )
        val twoAt120 = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 0f,
            jitterBufferFrames = 2,
            refreshHz = 120,
            videoDecodeMs = 0f,
            compositorSubmitMs = 0f,
            x1sOpticalWarpMs = 0f,
        )
        val zero = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 0f,
            jitterBufferFrames = 0,
            refreshHz = 90,
            videoDecodeMs = 0f,
            compositorSubmitMs = 0f,
            x1sOpticalWarpMs = 0f,
        )
        assertEquals(1000f / 72f, oneAt72.jitterBufferMs, 1e-4f)
        assertEquals(2f * (1000f / 120f), twoAt120.jitterBufferMs, 1e-4f)
        assertEquals(0f, zero.jitterBufferMs, 0f)
        assertTrue(twoAt120.jitterBufferMs > oneAt72.jitterBufferMs)
    }

    @Test
    fun breakdown_clampsJitterFramesToZeroThroughTwo() {
        val tooMany = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 0f,
            jitterBufferFrames = 7,
            refreshHz = 90,
            videoDecodeMs = 0f,
            compositorSubmitMs = 0f,
            x1sOpticalWarpMs = 0f,
        )
        val negative = LowLatencyFramePacerPro.breakdownFor(
            networkRttMs = 0f,
            jitterBufferFrames = -4,
            refreshHz = 90,
            videoDecodeMs = 0f,
            compositorSubmitMs = 0f,
            x1sOpticalWarpMs = 0f,
        )
        assertEquals(2, tooMany.jitterBufferFrames)
        assertEquals(2f * (1000f / 90f), tooMany.jitterBufferMs, 1e-4f)
        assertEquals(0, negative.jitterBufferFrames)
        assertEquals(0f, negative.jitterBufferMs, 0f)
    }

    // ── Latency grading ────────────────────────────────────────────────────

    @Test
    fun gradeThresholds_matchCompetitiveResponsivePlayableDegraded() {
        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, LatencyGrade.fromLatencyMs(0f))
        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, LatencyGrade.fromLatencyMs(17.99f))
        assertEquals(LatencyGrade.RESPONSIVE_A, LatencyGrade.fromLatencyMs(18f))
        assertEquals(LatencyGrade.RESPONSIVE_A, LatencyGrade.fromLatencyMs(27.99f))
        assertEquals(LatencyGrade.PLAYABLE_B, LatencyGrade.fromLatencyMs(28f))
        assertEquals(LatencyGrade.PLAYABLE_B, LatencyGrade.fromLatencyMs(44.99f))
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromLatencyMs(45f))
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromLatencyMs(120f))
    }

    @Test
    fun grade_nonFiniteOrNegativeLatencyIsDegraded() {
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromLatencyMs(Float.NaN))
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromLatencyMs(Float.POSITIVE_INFINITY))
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromLatencyMs(-1f))
    }

    @Test
    fun grade_labelsAndWireNamesMatchSpec() {
        assertEquals("COMPETITIVE_A+", LatencyGrade.COMPETITIVE_A_PLUS.label)
        assertEquals("RESPONSIVE_A", LatencyGrade.RESPONSIVE_A.label)
        assertEquals("PLAYABLE_B", LatencyGrade.PLAYABLE_B.label)
        assertEquals("DEGRADED_C", LatencyGrade.DEGRADED_C.label)

        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, LatencyGrade.fromWire("competitive_a_plus"))
        assertEquals(LatencyGrade.RESPONSIVE_A, LatencyGrade.fromWire("RESPONSIVE_A"))
        assertEquals(LatencyGrade.PLAYABLE_B, LatencyGrade.fromWire("playable-b"))
        assertEquals(LatencyGrade.DEGRADED_C, LatencyGrade.fromWire("degraded_c"))
        assertNull(LatencyGrade.fromWire("unknown"))
        assertNull(LatencyGrade.fromWire(null))
    }

    @Test
    fun grade_matchesRejectsOutOfRangeSamples() {
        assertTrue(LatencyGrade.COMPETITIVE_A_PLUS.matches(17.9f))
        assertFalse(LatencyGrade.COMPETITIVE_A_PLUS.matches(18f))
        assertFalse(LatencyGrade.COMPETITIVE_A_PLUS.matches(-1f))
        assertTrue(LatencyGrade.RESPONSIVE_A.matches(18f))
        assertFalse(LatencyGrade.RESPONSIVE_A.matches(17.9f))
        assertTrue(LatencyGrade.PLAYABLE_B.matches(28f))
        assertTrue(LatencyGrade.DEGRADED_C.matches(45f))
        assertTrue(LatencyGrade.DEGRADED_C.matches(Float.NaN))
    }

    // ── Jitter buffer recommendations ──────────────────────────────────────

    @Test
    fun jitterBuffer_zeroFramesForLowJitter() {
        val rec = pacer().recommend(sample(jitterMs = 0f))
        assertEquals(0, rec.jitterBufferFrames)
        assertEquals(120, rec.targetRefreshHz)
        assertEquals(0f, rec.jitterBufferMs, 0f)
    }

    @Test
    fun jitterBuffer_zeroFramesWhenJitterBelowQuarterFrame() {
        // At 120 Hz the frame interval is 8.333 ms; a quarter frame is ~2.083 ms.
        val rec = pacer().recommend(sample(jitterMs = 2f))
        assertEquals(120, rec.targetRefreshHz)
        assertEquals(0, rec.jitterBufferFrames)
        assertEquals(0f, rec.jitterBufferMs, 0f)
    }

    @Test
    fun jitterBuffer_recommendsOneAndTwoFramesAsJitterGrows() {
        val engine = pacer()
        val one = engine.recommend(sample(jitterMs = 3f))
        val two = engine.recommend(sample(jitterMs = 9f))
        assertEquals(120, one.targetRefreshHz)
        assertEquals(1, one.jitterBufferFrames)
        assertEquals(1000f / 120f, one.jitterBufferMs, 1e-4f)
        assertEquals(2, two.jitterBufferFrames)
        assertEquals(2f * (1000f / 120f), two.jitterBufferMs, 1e-4f)
    }

    @Test
    fun jitterBuffer_neverExceedsTwoFrames() {
        val rec = pacer().recommend(sample(jitterMs = 500f))
        assertTrue(rec.jitterBufferFrames in 0..2)
        assertEquals(2, rec.jitterBufferFrames)
        assertEquals(2f * rec.frameIntervalMs, rec.jitterBufferMs, 1e-4f)
    }

    @Test
    fun jitterBuffer_depthUsesChosenRefreshRateInterval() {
        // Heavy decode forces 72 Hz (13.889 ms interval); 10 ms jitter -> 1 frame at 72 Hz.
        val engine = pacer()
        val rec = engine.recommend(sample(jitterMs = 10f, decodeMs = 9f, compositorMs = 3f))
        assertEquals(72, rec.targetRefreshHz)
        assertEquals(1, rec.jitterBufferFrames)
        assertEquals(1000f / 72f, rec.jitterBufferMs, 1e-4f)
    }

    // ── Refresh rate recommendations ───────────────────────────────────────

    @Test
    fun refresh_lightProcessingPicks120Hz() {
        val rec = pacer().recommend(sample(decodeMs = 4f, compositorMs = 2f))
        assertEquals(120, rec.targetRefreshHz)
        assertEquals(1000f / 120f, rec.frameIntervalMs, 1e-4f)
    }

    @Test
    fun refresh_moderateProcessingStepsDownTo90Hz() {
        val rec = pacer().recommend(sample(decodeMs = 5f, compositorMs = 2.1f))
        assertEquals(90, rec.targetRefreshHz)
        assertEquals(1000f / 90f, rec.frameIntervalMs, 1e-4f)
    }

    @Test
    fun refresh_heavyProcessingStepsDownTo72Hz() {
        val rec = pacer().recommend(sample(decodeMs = 9f, compositorMs = 3f))
        assertEquals(72, rec.targetRefreshHz)
        assertEquals(1000f / 72f, rec.frameIntervalMs, 1e-4f)
    }

    @Test
    fun refresh_frameDropsDowngrade120To90To72() {
        val engine = pacer()
        assertEquals(120, engine.recommend(sample(dropRatio = 0.05f)).targetRefreshHz)
        assertEquals(90, engine.recommend(sample(dropRatio = 0.06f)).targetRefreshHz)
        assertEquals(90, engine.recommend(sample(dropRatio = 0.12f)).targetRefreshHz)
        assertEquals(72, engine.recommend(sample(dropRatio = 0.13f)).targetRefreshHz)
    }

    @Test
    fun refresh_respectsConfiguredMaxRefreshRate() {
        val capped90 = pacer(maxRefreshHz = 90)
        assertEquals(90, capped90.maxRefreshHz)
        assertEquals(90, capped90.recommend(sample(decodeMs = 1f, compositorMs = 0.5f)).targetRefreshHz)

        val capped72 = pacer(maxRefreshHz = 72)
        assertEquals(72, capped72.maxRefreshHz)
        assertEquals(72, capped72.recommend(sample(decodeMs = 1f, compositorMs = 0.5f)).targetRefreshHz)
    }

    @Test
    fun refresh_nonStandardCapSnapsToHighestSupportedRateAtOrBelowCap() {
        assertEquals(90, pacer(maxRefreshHz = 100).maxRefreshHz)
        assertEquals(72, pacer(maxRefreshHz = 60).maxRefreshHz)
        assertEquals(120, pacer(maxRefreshHz = 240).maxRefreshHz)
    }

    // ── BFI eligibility ────────────────────────────────────────────────────

    @Test
    fun bfi_eligibleWhenRequestedWithHeadroomAndLowDrops() {
        val rec = pacer().recommend(sample(bfiRequested = true, dropRatio = 0f, brightness = 1f))
        assertTrue(rec.bfiEligible)
        assertNull(rec.bfiBlockReason)
        assertTrue(rec.bfiBlockReasons.isEmpty())
    }

    @Test
    fun bfi_disabledByFrameDrops() {
        val rec = pacer().recommend(sample(dropRatio = 0.03f, brightness = 1f))
        assertFalse(rec.bfiEligible)
        assertEquals(BfiBlockReason.FRAME_DROPS, rec.bfiBlockReason)
        assertEquals(listOf(BfiBlockReason.FRAME_DROPS), rec.bfiBlockReasons)
    }

    @Test
    fun bfi_disabledByInsufficientBrightnessHeadroom() {
        val rec = pacer().recommend(sample(dropRatio = 0f, brightness = 0.2f))
        assertFalse(rec.bfiEligible)
        assertEquals(BfiBlockReason.INSUFFICIENT_BRIGHTNESS, rec.bfiBlockReason)
        assertEquals(listOf(BfiBlockReason.INSUFFICIENT_BRIGHTNESS), rec.bfiBlockReasons)
    }

    @Test
    fun bfi_disabledWhenNotRequested() {
        val rec = pacer().recommend(sample(bfiRequested = false))
        assertFalse(rec.bfiEligible)
        assertEquals(BfiBlockReason.NOT_REQUESTED, rec.bfiBlockReason)
        assertEquals(listOf(BfiBlockReason.NOT_REQUESTED), rec.bfiBlockReasons)
    }

    @Test
    fun bfi_collectsAllBlockingReasonsInPriorityOrder() {
        val rec = pacer().recommend(
            sample(bfiRequested = false, dropRatio = 0.5f, brightness = 0.1f),
        )
        assertFalse(rec.bfiEligible)
        assertEquals(BfiBlockReason.NOT_REQUESTED, rec.bfiBlockReason)
        assertEquals(
            listOf(
                BfiBlockReason.NOT_REQUESTED,
                BfiBlockReason.FRAME_DROPS,
                BfiBlockReason.INSUFFICIENT_BRIGHTNESS,
            ),
            rec.bfiBlockReasons,
        )
    }

    @Test
    fun bfi_boundaryThresholdsAreInclusiveForEligibility() {
        val engine = pacer()
        assertTrue(engine.recommend(sample(dropRatio = 0.02f, brightness = 0.35f)).bfiEligible)
        assertFalse(engine.recommend(sample(dropRatio = 0.0201f, brightness = 0.35f)).bfiEligible)
        assertFalse(engine.recommend(sample(dropRatio = 0.02f, brightness = 0.3499f)).bfiEligible)
    }

    @Test
    fun bfi_blockReasonWireRoundTrip() {
        assertEquals(BfiBlockReason.NOT_REQUESTED, BfiBlockReason.fromWire("not_requested"))
        assertEquals(BfiBlockReason.FRAME_DROPS, BfiBlockReason.fromWire("FRAME_DROPS"))
        assertEquals(BfiBlockReason.INSUFFICIENT_BRIGHTNESS, BfiBlockReason.fromWire("insufficient-brightness"))
        assertNull(BfiBlockReason.fromWire("other"))
    }

    @Test
    fun bfi_doesNotChangeModeledLatency() {
        val engine = pacer()
        val withBfi = engine.modelLatency(sample(bfiRequested = true))
        val withoutBfi = engine.modelLatency(sample(bfiRequested = false))
        assertEquals(withBfi.totalMs, withoutBfi.totalMs, 0f)
    }

    // ── Recording, snapshots and rolling quantiles ─────────────────────────

    @Test
    fun record_singleFrameSnapshotSummarizesBreakdownAndRecommendation() {
        val engine = pacer(now = 42_000L)
        val snapshot = engine.record(sample(rttMs = 20f, jitterMs = 9f, decodeMs = 5f, compositorMs = 2f))
        val expectedJitterMs = 2f * (1000f / 120f)
        val expectedTotal = 10f + expectedJitterMs + 5f + 2f + 3f

        assertEquals(1, snapshot.sampleCount)
        assertEquals(120, snapshot.windowSize)
        assertEquals(expectedTotal, snapshot.p50LatencyMs, 1e-4f)
        assertEquals(expectedTotal, snapshot.p95LatencyMs, 1e-4f)
        assertEquals(expectedTotal, snapshot.p99LatencyMs, 1e-4f)
        assertEquals(expectedTotal, snapshot.latestLatencyMs, 1e-4f)
        assertEquals(LatencyGrade.PLAYABLE_B, snapshot.grade)
        assertEquals(LatencyGrade.PLAYABLE_B, snapshot.latestGrade)
        assertEquals(42_000L, snapshot.generatedAtMillis)
        assertTrue(snapshot.hasSamples)

        assertNotNull(snapshot.latestBreakdown)
        val breakdown = snapshot.latestBreakdown!!
        assertEquals(10f, breakdown.networkHalfRttMs, 1e-4f)
        assertEquals(expectedJitterMs, breakdown.jitterBufferMs, 1e-4f)
        assertEquals(2, breakdown.jitterBufferFrames)
        assertEquals(120, breakdown.refreshHz)
        assertEquals(5f, breakdown.videoDecodeMs, 1e-4f)
        assertEquals(2f, breakdown.compositorSubmitMs, 1e-4f)
        assertEquals(3f, breakdown.x1sOpticalWarpMs, 1e-4f)

        val rec = snapshot.recommendation!!
        assertEquals(120, rec.targetRefreshHz)
        assertEquals(2, rec.jitterBufferFrames)
        assertTrue(rec.bfiEligible)
    }

    @Test
    fun record_stateFlowPublishesLatestSnapshot() {
        val engine = pacer()
        assertTrue(engine.snapshot.value.sampleCount == 0)
        assertEquals(engine.snapshot.value, engine.currentSnapshot())

        val first = engine.record(sample())
        assertEquals(1, first.sampleCount)
        assertEquals(first, engine.snapshot.value)

        val second = engine.record(sample(decodeMs = 6f))
        assertEquals(2, second.sampleCount)
        assertEquals(second, engine.snapshot.value)
    }

    @Test
    fun emptySnapshot_hasZeroesAndNoGradeOrRecommendation() {
        val snapshot = pacer().currentSnapshot()
        assertEquals(0, snapshot.sampleCount)
        assertEquals(120, snapshot.windowSize)
        assertFalse(snapshot.hasSamples)
        assertNull(snapshot.grade)
        assertNull(snapshot.latestGrade)
        assertNull(snapshot.latestBreakdown)
        assertNull(snapshot.recommendation)
        assertEquals(0f, snapshot.p50LatencyMs, 0f)
        assertEquals(0f, snapshot.p95LatencyMs, 0f)
        assertEquals(0f, snapshot.p99LatencyMs, 0f)
        assertEquals(0f, snapshot.latestLatencyMs, 0f)
        assertEquals(0f, snapshot.avgFrameDropRatio, 0f)
    }

    @Test
    fun rollingQuantiles_nearestRankMatchesTelemetryConvention() {
        val values = (1..100).map { it.toFloat() }
        assertEquals(50f, LowLatencyFramePacerPro.percentile(values, 50f), 0f)
        assertEquals(95f, LowLatencyFramePacerPro.percentile(values, 95f), 0f)
        assertEquals(99f, LowLatencyFramePacerPro.percentile(values, 99f), 0f)
        assertEquals(1f, LowLatencyFramePacerPro.percentile(values, 0f), 0f)
        assertEquals(100f, LowLatencyFramePacerPro.percentile(values, 100f), 0f)
        assertEquals(100f, LowLatencyFramePacerPro.percentile(values, 250f), 0f)
    }

    @Test
    fun percentile_handlesEmptyAndNonFiniteInputs() {
        assertEquals(0f, LowLatencyFramePacerPro.percentile(emptyList(), 95f), 0f)
        assertEquals(0f, LowLatencyFramePacerPro.percentile(listOf(Float.NaN), 95f), 0f)
        assertEquals(1f, LowLatencyFramePacerPro.percentile(listOf(1f, 2f), Float.NaN), 0f)
        assertEquals(2f, LowLatencyFramePacerPro.percentile(listOf(2f, 1f, Float.NaN), 100f), 0f)
    }

    @Test
    fun rollingSnapshot_tracksP50P95P99AcrossManyFrames() {
        val engine = pacer(windowSize = 120, warpMs = 0f)
        var snapshot: LatencyPipelineSnapshot? = null
        for (latency in 1..100) {
            snapshot = engine.record(
                sample(rttMs = 0f, jitterMs = 0f, decodeMs = latency.toFloat(), compositorMs = 0f),
            )
        }
        val finalSnapshot = snapshot!!
        assertEquals(100, finalSnapshot.sampleCount)
        assertEquals(50f, finalSnapshot.p50LatencyMs, 1e-4f)
        assertEquals(95f, finalSnapshot.p95LatencyMs, 1e-4f)
        assertEquals(99f, finalSnapshot.p99LatencyMs, 1e-4f)
        assertEquals(100f, finalSnapshot.latestLatencyMs, 1e-4f)
        // Rolling grade is based on p95, not the 100 ms latest spike or p99.
        assertEquals(95f, finalSnapshot.p95LatencyMs, 1e-4f)
        assertEquals(LatencyGrade.DEGRADED_C, finalSnapshot.grade)
        assertEquals(LatencyGrade.DEGRADED_C, finalSnapshot.latestGrade)
    }

    @Test
    fun rollingSnapshot_gradeUsesP95ForCompetitiveWindow() {
        // 19 frames at 1 ms and 1 spike at 50 ms: p95 = 1 ms -> COMPETITIVE_A+.
        val engine = pacer(windowSize = 20, warpMs = 0f)
        var snapshot: LatencyPipelineSnapshot? = null
        repeat(19) { snapshot = engine.record(sample(rttMs = 0f, jitterMs = 0f, decodeMs = 1f, compositorMs = 0f)) }
        snapshot = engine.record(sample(rttMs = 0f, jitterMs = 0f, decodeMs = 50f, compositorMs = 0f))

        val finalSnapshot = snapshot!!
        assertEquals(20, finalSnapshot.sampleCount)
        assertEquals(1f, finalSnapshot.p50LatencyMs, 0f)
        assertEquals(1f, finalSnapshot.p95LatencyMs, 0f)
        assertEquals(50f, finalSnapshot.p99LatencyMs, 1e-4f)
        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, finalSnapshot.grade)
        assertEquals(LatencyGrade.DEGRADED_C, finalSnapshot.latestGrade)
    }

    @Test
    fun rollingWindow_evictsOldestSamplesBeyondWindowSize() {
        val engine = pacer(windowSize = 5, warpMs = 0f)
        var snapshot: LatencyPipelineSnapshot? = null
        for (latency in 1..7) {
            snapshot = engine.record(
                sample(rttMs = 0f, jitterMs = 0f, decodeMs = latency.toFloat(), compositorMs = 0f),
            )
        }
        val finalSnapshot = snapshot!!
        assertEquals(5, finalSnapshot.sampleCount)
        assertEquals(5, finalSnapshot.windowSize)
        // Remaining window: [3, 4, 5, 6, 7].
        assertEquals(5f, finalSnapshot.p50LatencyMs, 1e-4f)
        assertEquals(7f, finalSnapshot.p95LatencyMs, 1e-4f)
        assertEquals(7f, finalSnapshot.p99LatencyMs, 1e-4f)
        assertEquals(7f, finalSnapshot.latestLatencyMs, 1e-4f)
        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, finalSnapshot.grade)
    }

    @Test
    fun rollingSnapshot_averagesFrameDropRatioAcrossWindow() {
        val engine = pacer(windowSize = 4)
        engine.record(sample(dropRatio = 0f))
        engine.record(sample(dropRatio = 0.02f))
        val snapshot = engine.record(sample(dropRatio = 0.06f))
        // Window: 0, 0.02, 0.06 -> average 0.0266667.
        assertEquals(0.08f / 3f, snapshot.avgFrameDropRatio, 1e-5f)
    }

    @Test
    fun record_moreJitterProducesHigherRecordedLatency() {
        val engine = pacer(warpMs = 0f)
        val low = engine.record(sample(rttMs = 10f, jitterMs = 0f, decodeMs = 4f, compositorMs = 2f))
        val high = engine.record(sample(rttMs = 10f, jitterMs = 30f, decodeMs = 4f, compositorMs = 2f))
        assertTrue(high.latestLatencyMs > low.latestLatencyMs)
        assertEquals(0, low.recommendation!!.jitterBufferFrames)
        assertEquals(2, high.recommendation!!.jitterBufferFrames)
    }

    @Test
    fun record_usesRecommendedRefreshAndJitterForBreakdown() {
        val engine = pacer(warpMs = 0f)
        // decode 9 + comp 3 forces 72 Hz; jitter 10 ms at 72 Hz = 1 frame.
        val snapshot = engine.record(
            sample(rttMs = 30f, jitterMs = 10f, decodeMs = 9f, compositorMs = 3f),
        )
        val breakdown = snapshot.latestBreakdown!!
        assertEquals(72, breakdown.refreshHz)
        assertEquals(1, breakdown.jitterBufferFrames)
        assertEquals(15f, breakdown.networkHalfRttMs, 1e-4f)
        assertEquals(1000f / 72f, breakdown.jitterBufferMs, 1e-4f)
        assertEquals(15f + 1000f / 72f + 9f + 3f, snapshot.latestLatencyMs, 1e-4f)
    }

    @Test
    fun record_sanitizesNegativeAndNonFiniteInputs() {
        val engine = pacer(warpMs = 3f)
        val snapshot = engine.record(
            sample(
                rttMs = Float.NaN,
                jitterMs = -5f,
                decodeMs = -3f,
                compositorMs = Float.POSITIVE_INFINITY,
                dropRatio = 2f,
                brightness = -1f,
            ),
        )
        val breakdown = snapshot.latestBreakdown!!
        assertEquals(0f, breakdown.networkHalfRttMs, 0f)
        assertEquals(0f, breakdown.jitterBufferMs, 0f)
        assertEquals(0f, breakdown.videoDecodeMs, 0f)
        assertEquals(0f, breakdown.compositorSubmitMs, 0f)
        assertEquals(3f, breakdown.x1sOpticalWarpMs, 0f)
        assertEquals(3f, snapshot.latestLatencyMs, 0f)
        assertEquals(LatencyGrade.COMPETITIVE_A_PLUS, snapshot.latestGrade)

        val rec = snapshot.recommendation!!
        assertEquals(0, rec.jitterBufferFrames)
        // Drop ratio clamped to 1.0 forces the lowest refresh rate.
        assertEquals(72, rec.targetRefreshHz)
        assertFalse(rec.bfiEligible)
        assertEquals(BfiBlockReason.FRAME_DROPS, rec.bfiBlockReason)
        assertTrue(BfiBlockReason.INSUFFICIENT_BRIGHTNESS in rec.bfiBlockReasons)
        assertEquals(1f, snapshot.avgFrameDropRatio, 0f)
    }

    @Test
    fun modelLatency_matchesRecordedLatestBreakdown() {
        val engine = pacer()
        val input = sample(rttMs = 18f, jitterMs = 4f, decodeMs = 5f, compositorMs = 2f)
        val modeled = engine.modelLatency(input)
        val recorded = engine.record(input).latestBreakdown!!
        assertEquals(modeled.totalMs, recorded.totalMs, 1e-4f)
        assertEquals(modeled.networkHalfRttMs, recorded.networkHalfRttMs, 1e-4f)
        assertEquals(modeled.jitterBufferMs, recorded.jitterBufferMs, 1e-4f)
        assertEquals(modeled.jitterBufferFrames, recorded.jitterBufferFrames)
        assertEquals(modeled.refreshHz, recorded.refreshHz)
    }

    @Test
    fun reset_clearsWindowAndReturnsEmptySnapshot() {
        val engine = pacer(now = 5_000L)
        engine.record(sample())
        engine.record(sample())
        assertEquals(2, engine.snapshot.value.sampleCount)

        val cleared = engine.reset()
        assertEquals(0, cleared.sampleCount)
        assertNull(cleared.grade)
        assertNull(cleared.recommendation)
        assertEquals(0f, cleared.latestLatencyMs, 0f)
        assertEquals(cleared, engine.snapshot.value)
    }

    @Test
    fun constructor_rejectsInvalidWindowAndWarpValues() {
        assertThrows(IllegalArgumentException::class.java) {
            LowLatencyFramePacerPro(windowSize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LowLatencyFramePacerPro(x1sOpticalWarpMs = -1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LowLatencyFramePacerPro(x1sOpticalWarpMs = Float.NaN)
        }
    }

    // ── Serialization ──────────────────────────────────────────────────────

    @Test
    fun snapshot_roundTripsThroughJson() {
        val engine = pacer(now = 77_000L)
        val snapshot = engine.record(
            sample(
                rttMs = 24f,
                jitterMs = 9f,
                decodeMs = 5f,
                compositorMs = 2f,
                dropRatio = 0.01f,
                brightness = 0.5f,
                bfiRequested = true,
            ),
        )
        val json = LowLatencyFramePacerPro.encodeSnapshot(snapshot)
        assertTrue(json.contains("\"grade\""))
        assertTrue(json.contains("p95LatencyMs"))
        assertTrue(json.contains("recommendation"))

        val restored = LowLatencyFramePacerPro.decodeSnapshot(json)
        assertEquals(snapshot, restored)
        assertEquals(snapshot.recommendation, restored!!.recommendation)
        assertEquals(snapshot.latestBreakdown, restored.latestBreakdown)
    }

    @Test
    fun snapshot_prettyPrintRoundTripsAndEmptySnapshotSerializes() {
        val empty = pacer(now = 123L).currentSnapshot()
        val pretty = LowLatencyFramePacerPro.encodeSnapshot(empty, prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(empty, LowLatencyFramePacerPro.decodeSnapshot(pretty))
    }

    @Test
    fun decodeSnapshot_returnsNullOnMalformedJson() {
        assertNull(LowLatencyFramePacerPro.decodeSnapshot("not-json"))
        assertNull(LowLatencyFramePacerPro.decodeSnapshot(""))
        assertNull(LowLatencyFramePacerPro.decodeSnapshot("{}"))
    }

    @Test
    fun snapshot_ignoresUnknownJsonFieldsAndRepairsMissingOptionalFields() {
        val json = """
            {
              "sampleCount": 1,
              "windowSize": 120,
              "p50LatencyMs": 16.0,
              "p95LatencyMs": 16.0,
              "p99LatencyMs": 16.0,
              "latestLatencyMs": 16.0,
              "futureField": "ignored"
            }
        """.trimIndent()
        val parsed = LowLatencyFramePacerPro.decodeSnapshot(json)
        assertNotNull(parsed)
        assertEquals(16f, parsed!!.p95LatencyMs, 0f)
        assertNull(parsed.grade)
        assertNull(parsed.latestBreakdown)
    }
}

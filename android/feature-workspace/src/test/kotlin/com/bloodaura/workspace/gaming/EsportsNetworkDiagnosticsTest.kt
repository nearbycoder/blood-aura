package com.bloodaura.workspace.gaming

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EsportsNetworkDiagnosticsTest {

    private fun diagnostics(
        capacity: Int = EsportsNetworkDiagnostics.WINDOW_CAPACITY,
        now: () -> Long = { 1_000L },
    ) = EsportsNetworkDiagnostics(clock = now, windowCapacity = capacity)

    private fun EsportsNetworkDiagnostics.feed(
        rtts: List<Float>,
        startSeq: Int = 1,
        throughputMbps: Float = 0f,
        atMillis: Long = 1_000L,
    ) {
        var seq = startSeq
        for (rtt in rtts) recordProbe(rtt, seq++, throughputMbps, atMillis)
    }

    private fun assertTipsContain(tips: List<String>, token: String) {
        assertTrue("Expected a tip containing \"$token\" in $tips", tips.any { it.contains(token) })
    }

    // ── Rolling window basics ───────────────────────────────────────────────

    @Test
    fun initialState_isEmptyAndUnstable() {
        val engine = diagnostics()
        val snapshot = engine.state.value
        assertEquals(0, snapshot.sampleCount)
        assertFalse(snapshot.hasSamples)
        assertEquals(120, snapshot.windowCapacity)
        assertEquals(0f, snapshot.currentRttMs, 0f)
        assertEquals(0f, snapshot.avgRttMs, 0f)
        assertEquals(0f, snapshot.p50RttMs, 0f)
        assertEquals(0f, snapshot.p95RttMs, 0f)
        assertEquals(0f, snapshot.p99RttMs, 0f)
        assertEquals(0f, snapshot.smoothedJitterMs, 0f)
        assertEquals(0f, snapshot.packetLossPercent, 0f)
        assertEquals(1f, snapshot.mos, 0f)
        assertEquals(GamingMosGrade.F_UNSTABLE, snapshot.grade)
        assertFalse(snapshot.isTournamentReady)
        assertFalse(snapshot.bufferbloat.hasBaseline)
        assertNull(snapshot.link)
        assertEquals(0L, snapshot.updatedAtMillis)
    }

    @Test
    fun windowCapacityConstant_is120() {
        assertEquals(120, EsportsNetworkDiagnostics.WINDOW_CAPACITY)
        assertEquals(120, RollingProbeWindow().capacity)
        assertEquals(40, EsportsNetworkDiagnostics.DEFAULT_SPARKLINE_POINTS)
    }

    @Test
    fun recordProbe_updatesLatestAndStats() {
        var now = 100L
        val engine = EsportsNetworkDiagnostics(clock = { now })
        val snapshot = engine.recordProbe(20f, 1)
        assertEquals(1, snapshot.sampleCount)
        assertEquals(20f, snapshot.currentRttMs, 0f)
        assertEquals(20f, snapshot.avgRttMs, 0f)
        assertEquals(20f, snapshot.minRttMs, 0f)
        assertEquals(20f, snapshot.maxRttMs, 0f)
        assertEquals(20f, snapshot.p50RttMs, 0f)
        assertEquals(20f, snapshot.p95RttMs, 0f)
        assertEquals(20f, snapshot.p99RttMs, 0f)
        assertEquals(100L, snapshot.updatedAtMillis)
        assertEquals(snapshot, engine.state.value)
        now = 250L
        val second = engine.recordProbe(30f, 2)
        assertEquals(250L, second.updatedAtMillis)
        assertEquals(30f, second.currentRttMs, 0f)
    }

    @Test
    fun recordProbe_honorsExplicitTimestamp() {
        val engine = diagnostics()
        val snapshot = engine.recordProbe(10f, 1, atMillis = 555L)
        assertEquals(555L, snapshot.updatedAtMillis)
    }

    @Test
    fun invalidProbes_areIgnored() {
        val engine = diagnostics()
        engine.recordProbe(20f, 1, atMillis = 100L)
        val neg = engine.recordProbe(-1f, 2, atMillis = 200L)
        val nan = engine.recordProbe(Float.NaN, 3, atMillis = 300L)
        val inf = engine.recordProbe(Float.POSITIVE_INFINITY, 4, atMillis = 400L)
        assertEquals(1, neg.sampleCount)
        assertEquals(1, nan.sampleCount)
        assertEquals(1, inf.sampleCount)
        assertEquals(1, engine.current.receivedPackets)
        assertEquals(100L, engine.current.updatedAtMillis)
    }

    @Test
    fun rtt_isClampedToMax() {
        val engine = diagnostics()
        val snapshot = engine.recordProbe(50_000f, 1)
        assertEquals(EsportsNetworkDiagnostics.MAX_RTT_MS, snapshot.maxRttMs, 0f)
        assertEquals(EsportsNetworkDiagnostics.MAX_RTT_MS, snapshot.currentRttMs, 0f)
        assertEquals(10_000f, snapshot.minRttMs, 0f)
    }

    @Test
    fun ringBuffer_keepsLast120Samples() {
        val engine = diagnostics()
        engine.feed((1..150).map { it.toFloat() })
        val snapshot = engine.current
        assertEquals(120, snapshot.sampleCount)
        assertEquals(150f, snapshot.currentRttMs, 0f)
        assertEquals(31f, snapshot.minRttMs, 0f)
        assertEquals(150f, snapshot.maxRttMs, 0f)
        assertEquals(90.5f, snapshot.avgRttMs, 0.001f)
        assertEquals(90f, snapshot.p50RttMs, 0f)
        assertEquals(144f, snapshot.p95RttMs, 0f)
        assertEquals(149f, snapshot.p99RttMs, 0f)
        assertEquals(120, engine.probeWindow.count)
    }

    @Test
    fun ringBuffer_customCapacityRollsCorrectly() {
        val engine = diagnostics(capacity = 4)
        engine.feed(listOf(10f, 20f, 30f, 40f, 50f))
        val snapshot = engine.current
        assertEquals(4, snapshot.sampleCount)
        assertEquals(50f, snapshot.currentRttMs, 0f)
        assertEquals(20f, snapshot.minRttMs, 0f)
        assertEquals(50f, snapshot.maxRttMs, 0f)
        assertEquals(35f, snapshot.avgRttMs, 0f)
        assertEquals(30f, snapshot.p50RttMs, 0f)
    }

    @Test
    fun rollingWindow_rejectsInvalidRtt() {
        val window = RollingProbeWindow(4)
        assertFalse(window.record(-5f, 1))
        assertFalse(window.record(Float.NaN, 2))
        assertFalse(window.record(Float.POSITIVE_INFINITY, 3))
        assertEquals(0, window.count)
        assertEquals(0, window.receivedPackets)
    }

    @Test
    fun rollingWindow_zeroCapacityThrows() {
        var threw = false
        try {
            RollingProbeWindow(0)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun repeatedPercentileCalls_areStableAndNonMutating() {
        val engine = diagnostics()
        engine.feed((1..10).map { it.toFloat() })
        val firstP95 = engine.current.p95RttMs
        assertEquals(10f, firstP95, 0f)
        engine.recordProbe(15f, 11)
        val snapshot = engine.current
        val p95 = snapshot.p95RttMs
        val avg = snapshot.avgRttMs
        assertEquals(p95, engine.probeWindow.percentileRtt(95f), 0f)
        assertEquals(avg, snapshot.avgRttMs, 0f)
        assertEquals(15f, snapshot.maxRttMs, 0f)
    }

    // ── RFC 3550 interarrival jitter ────────────────────────────────────────

    @Test
    fun constantRtt_producesZeroJitter() {
        val engine = diagnostics()
        engine.feed(List(30) { 25f })
        val snapshot = engine.current
        assertEquals(0f, snapshot.smoothedJitterMs, 0f)
        assertEquals(0f, snapshot.avgJitterMs, 0f)
        assertEquals(0f, snapshot.maxJitterMs, 0f)
    }

    @Test
    fun firstProbe_hasZeroJitter() {
        val engine = diagnostics()
        engine.recordProbe(20f, 1)
        assertEquals(0f, engine.current.smoothedJitterMs, 0f)
    }

    @Test
    fun singleStep_rfc3550JitterIsOneSixteenthOfDelta() {
        val engine = diagnostics()
        engine.feed(listOf(20f, 40f))
        val snapshot = engine.current
        assertEquals(20f / 16f, snapshot.smoothedJitterMs, 0.0001f)
        assertEquals(0.625f, snapshot.avgJitterMs, 0.0001f)
        assertEquals(1.25f, snapshot.maxJitterMs, 0.0001f)
    }

    @Test
    fun twoSteps_followRfc3550Weighting() {
        val engine = diagnostics()
        engine.feed(listOf(20f, 40f, 40f))
        // J1 = 1.25, J2 = 1.25 + (0 - 1.25) / 16 = 1.171875
        assertEquals(1.171875f, engine.current.smoothedJitterMs, 0.0001f)
    }

    @Test
    fun jitter_usesAbsoluteTransitDeltaForRisingAndFallingRtt() {
        val engine = diagnostics()
        engine.feed(listOf(30f, 50f, 40f))
        // J1 = 20/16 = 1.25, J2 = 1.25 + (10 - 1.25)/16 = 1.796875
        assertEquals(1.796875f, engine.current.smoothedJitterMs, 0.0001f)
    }

    @Test
    fun jitter_convergesToConstantDelta() {
        val engine = diagnostics()
        val alternating = (1..200).map { if (it % 2 == 1) 10f else 30f }
        engine.feed(alternating)
        assertEquals(20f, engine.current.smoothedJitterMs, 0.01f)
        assertEquals(20f, engine.current.maxJitterMs, 0.01f)
        assertTrue(engine.current.avgJitterMs > 18f)
        assertTrue(engine.current.avgJitterMs < 20f)
    }

    @Test
    fun jitter_recordsPerSampleSeriesForSparkline() {
        val engine = diagnostics()
        engine.feed(listOf(20f, 20f, 20f, 100f))
        val snapshot = engine.current
        assertEquals(5f, snapshot.smoothedJitterMs, 0.0001f)
        assertEquals(1.25f, snapshot.avgJitterMs, 0.0001f)
        assertEquals(5f, snapshot.maxJitterMs, 0.0001f)
        assertArrayEquals(
            floatArrayOf(0f, 0f, 0f, 1f),
            engine.jitterSparklineNormalized(points = 10),
            0.0001f,
        )
    }

    @Test
    fun jitter_resetsWhenWindowResets() {
        val engine = diagnostics()
        engine.feed(listOf(10f, 90f))
        assertTrue(engine.current.smoothedJitterMs > 0f)
        engine.reset()
        engine.recordProbe(40f, 1)
        assertEquals(0f, engine.current.smoothedJitterMs, 0f)
        assertEquals(1, engine.current.receivedPackets)
        assertEquals(1, engine.current.sampleCount)
    }

    // ── Percentiles & RTT stats ─────────────────────────────────────────────

    @Test
    fun percentiles_knownHundredValues() {
        val engine = diagnostics()
        engine.feed((1..100).map { it.toFloat() })
        val snapshot = engine.current
        assertEquals(1f, snapshot.minRttMs, 0f)
        assertEquals(100f, snapshot.maxRttMs, 0f)
        assertEquals(50f, snapshot.p50RttMs, 0f)
        assertEquals(95f, snapshot.p95RttMs, 0f)
        assertEquals(99f, snapshot.p99RttMs, 0f)
        assertEquals(50.5f, snapshot.avgRttMs, 0.001f)
    }

    @Test
    fun percentile_nearestRankEvenSample() {
        val engine = diagnostics()
        engine.feed(listOf(10f, 20f, 30f, 40f))
        val snapshot = engine.current
        assertEquals(20f, snapshot.p50RttMs, 0f)
        assertEquals(40f, snapshot.p95RttMs, 0f)
        assertEquals(40f, snapshot.p99RttMs, 0f)
    }

    @Test
    fun percentile_singleSample() {
        val engine = diagnostics()
        engine.recordProbe(33f, 1)
        val snapshot = engine.current
        assertEquals(33f, snapshot.p50RttMs, 0f)
        assertEquals(33f, snapshot.p95RttMs, 0f)
        assertEquals(33f, snapshot.p99RttMs, 0f)
    }

    @Test
    fun percentile_tenSamples_p99IsMax() {
        val engine = diagnostics()
        engine.feed((1..10).map { it.toFloat() })
        val snapshot = engine.current
        assertEquals(5f, snapshot.p50RttMs, 0f)
        assertEquals(10f, snapshot.p95RttMs, 0f)
        assertEquals(10f, snapshot.p99RttMs, 0f)
    }

    @Test
    fun percentile_clampsOutOfRangeArguments() {
        val window = RollingProbeWindow(16)
        for (i in 1..10) window.record(i.toFloat(), i)
        assertEquals(1f, window.percentileRtt(-5f), 0f)
        assertEquals(10f, window.percentileRtt(150f), 0f)
        assertEquals(0f, RollingProbeWindow(16).percentileRtt(95f), 0f)
    }

    @Test
    fun percentiles_ignoreEvictedSamples() {
        val engine = diagnostics(capacity = 5)
        engine.feed((1..8).map { it.toFloat() })
        val snapshot = engine.current
        // Window holds 4,5,6,7,8.
        assertEquals(4f, snapshot.minRttMs, 0f)
        assertEquals(8f, snapshot.maxRttMs, 0f)
        assertEquals(6f, snapshot.p50RttMs, 0f)
        assertEquals(8f, snapshot.p95RttMs, 0f)
        assertEquals(6f, snapshot.avgRttMs, 0f)
    }

    // ── Sequence tracking: loss / out-of-order / duplicate ─────────────────

    @Test
    fun sequentialPackets_haveNoLossOrReorder() {
        val engine = diagnostics()
        engine.feed(List(20) { 12f })
        val snapshot = engine.current
        assertEquals(20, snapshot.receivedPackets)
        assertEquals(0, snapshot.lostPackets)
        assertEquals(0, snapshot.duplicatePackets)
        assertEquals(0, snapshot.outOfOrderPackets)
        assertEquals(0, snapshot.burstLossMaxStreak)
        assertEquals(0f, snapshot.packetLossPercent, 0f)
    }

    @Test
    fun singleMissingSequence_countsOneLoss() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 4)
        val snapshot = engine.current
        assertEquals(3, snapshot.receivedPackets)
        assertEquals(1, snapshot.lostPackets)
        assertEquals(1, snapshot.burstLossMaxStreak)
        assertEquals(25f, snapshot.packetLossPercent, 0.001f)
    }

    @Test
    fun burstGap_countsMaxStreak() {
        val engine = diagnostics()
        engine.recordProbe(10f, 10)
        engine.recordProbe(10f, 16)
        val snapshot = engine.current
        assertEquals(2, snapshot.receivedPackets)
        assertEquals(5, snapshot.lostPackets)
        assertEquals(5, snapshot.burstLossMaxStreak)
        assertEquals(5f / 7f * 100f, snapshot.packetLossPercent, 0.01f)
    }

    @Test
    fun outOfOrderLatePacket_recoversLoss() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 5)
        assertEquals(2, engine.current.lostPackets)
        assertEquals(2, engine.current.burstLossMaxStreak)
        engine.recordProbe(10f, 3)
        val snapshot = engine.current
        assertEquals(1, snapshot.outOfOrderPackets)
        assertEquals(4, snapshot.receivedPackets)
        assertEquals(1, snapshot.lostPackets)
        assertEquals(2, snapshot.burstLossMaxStreak)
        assertEquals(20f, snapshot.packetLossPercent, 0.001f)
    }

    @Test
    fun outOfOrderBeforeHighest_doesNotInferLoss() {
        val engine = diagnostics()
        engine.recordProbe(10f, 5)
        engine.recordProbe(10f, 3)
        val snapshot = engine.current
        assertEquals(2, snapshot.receivedPackets)
        assertEquals(0, snapshot.lostPackets)
        assertEquals(1, snapshot.outOfOrderPackets)
        assertEquals(0f, snapshot.packetLossPercent, 0f)
        assertEquals(0, snapshot.burstLossMaxStreak)
    }

    @Test
    fun immediateDuplicate_isDetectedAndExcludedFromReceived() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(12f, 1)
        val snapshot = engine.current
        assertEquals(2, snapshot.sampleCount)
        assertEquals(1, snapshot.receivedPackets)
        assertEquals(1, snapshot.duplicatePackets)
        assertEquals(0, snapshot.outOfOrderPackets)
        assertEquals(0, snapshot.lostPackets)
        assertEquals(0f, snapshot.packetLossPercent, 0f)
        assertEquals(12f, snapshot.currentRttMs, 0f)
        assertEquals(11f, snapshot.avgRttMs, 0f)
    }

    @Test
    fun lateDuplicateBelowHighest_isDuplicateNotOutOfOrder() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 1)
        val snapshot = engine.current
        assertEquals(3, snapshot.sampleCount)
        assertEquals(2, snapshot.receivedPackets)
        assertEquals(1, snapshot.duplicatePackets)
        assertEquals(0, snapshot.outOfOrderPackets)
        assertEquals(0, snapshot.lostPackets)
    }

    @Test
    fun duplicateSequence_excludedFromLossDenominator() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 4)
        val snapshot = engine.current
        assertEquals(3, snapshot.receivedPackets)
        assertEquals(1, snapshot.lostPackets)
        assertEquals(1, snapshot.duplicatePackets)
        assertEquals(25f, snapshot.packetLossPercent, 0.001f)
    }

    @Test
    fun duplicateAfterWindowEviction_isOutOfOrder() {
        val engine = diagnostics(capacity = 4)
        engine.feed(listOf(10f, 10f, 10f, 10f, 10f), startSeq = 1)
        engine.recordProbe(10f, 1)
        val snapshot = engine.current
        assertEquals(6, snapshot.receivedPackets)
        assertEquals(0, snapshot.duplicatePackets)
        assertEquals(1, snapshot.outOfOrderPackets)
        assertEquals(0, snapshot.lostPackets)
    }

    @Test
    fun largeGap_doesNotRecoverOutsideWindow() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 500)
        assertEquals(498, engine.current.lostPackets)
        assertEquals(498, engine.current.burstLossMaxStreak)
        engine.recordProbe(10f, 2)
        val snapshot = engine.current
        assertEquals(1, snapshot.outOfOrderPackets)
        assertEquals(3, snapshot.receivedPackets)
        assertEquals(498, snapshot.lostPackets)
        assertEquals(498f / 501f * 100f, snapshot.packetLossPercent, 0.01f)
    }

    @Test
    fun multipleGaps_sumLossesAndTrackMaxBurst() {
        val engine = diagnostics()
        for (seq in listOf(1, 3, 4, 8, 10)) engine.recordProbe(10f, seq)
        val snapshot = engine.current
        assertEquals(5, snapshot.receivedPackets)
        assertEquals(5, snapshot.lostPackets)
        assertEquals(3, snapshot.burstLossMaxStreak)
        assertEquals(50f, snapshot.packetLossPercent, 0.001f)
    }

    @Test
    fun fillingEarlierGaps_lowersLossButPreservesBurstPeak() {
        val engine = diagnostics()
        for (seq in listOf(1, 5, 2, 3)) engine.recordProbe(10f, seq)
        val snapshot = engine.current
        assertEquals(4, snapshot.receivedPackets)
        assertEquals(1, snapshot.lostPackets)
        assertEquals(2, snapshot.outOfOrderPackets)
        assertEquals(3, snapshot.burstLossMaxStreak)
        assertEquals(20f, snapshot.packetLossPercent, 0.001f)
    }

    @Test
    fun packetLossPercent_zeroOnEmptyWindow() {
        assertEquals(0f, RollingProbeWindow(8).packetLossPercent(), 0f)
    }

    @Test
    fun negativeSequenceNumbers_areSupported() {
        val engine = diagnostics()
        engine.recordProbe(10f, -2)
        engine.recordProbe(10f, -1)
        engine.recordProbe(10f, 0)
        engine.recordProbe(10f, -1)
        val snapshot = engine.current
        assertEquals(3, snapshot.receivedPackets)
        assertEquals(1, snapshot.duplicatePackets)
        assertEquals(0, snapshot.lostPackets)
        assertEquals(0, snapshot.outOfOrderPackets)
    }

    @Test
    fun windowReset_clearsSequenceAndSampleState() {
        val engine = diagnostics()
        engine.feed(listOf(10f, 50f, 20f), startSeq = 1)
        engine.recordProbe(10f, 9)
        val reset = engine.reset(atMillis = 42L)
        assertEquals(0, reset.sampleCount)
        assertEquals(0, reset.receivedPackets)
        assertEquals(0, reset.lostPackets)
        assertEquals(0, reset.duplicatePackets)
        assertEquals(0, reset.outOfOrderPackets)
        assertEquals(0, reset.burstLossMaxStreak)
        assertEquals(42L, reset.updatedAtMillis)
        assertEquals(reset, engine.state.value)
    }

    // ── E-Model Gaming MOS & grade ──────────────────────────────────────────

    @Test
    fun idealConnection_scoresTournamentMos() {
        val engine = diagnostics()
        engine.feed(List(20) { 10f })
        val snapshot = engine.current
        assertTrue(snapshot.mos in 4.3f..4.5f)
        assertEquals(GamingMosGrade.S_TOURNAMENT, snapshot.grade)
        assertTrue(snapshot.isTournamentReady)
    }

    @Test
    fun computeGamingMos_staysWithinOneToFive() {
        val cases = listOf(
            Triple(0f, 0f, 0f),
            Triple(10_000f, 10_000f, 100f),
            Triple(500f, 50f, 80f),
            Triple(-5f, -2f, -10f),
            Triple(Float.NaN, Float.NaN, Float.NaN),
            Triple(Float.POSITIVE_INFINITY, 5f, 5f),
        )
        for ((rtt, jitter, loss) in cases) {
            val mos = EsportsNetworkDiagnostics.computeGamingMos(rtt, jitter, loss)
            assertTrue("MOS out of range: $mos", mos.isFinite())
            assertTrue(mos >= 1f && mos <= 5f)
        }
    }

    @Test
    fun computeGamingMos_degradesWithLoss() {
        val clean = EsportsNetworkDiagnostics.computeGamingMos(20f, 2f, 0f)
        val low = EsportsNetworkDiagnostics.computeGamingMos(20f, 2f, 2f)
        val mid = EsportsNetworkDiagnostics.computeGamingMos(20f, 2f, 10f)
        val high = EsportsNetworkDiagnostics.computeGamingMos(20f, 2f, 40f)
        assertTrue(clean > low)
        assertTrue(low > mid)
        assertTrue(mid > high)
    }

    @Test
    fun computeGamingMos_degradesWithLatency() {
        val a = EsportsNetworkDiagnostics.computeGamingMos(10f, 0f, 0f)
        val b = EsportsNetworkDiagnostics.computeGamingMos(40f, 0f, 0f)
        val c = EsportsNetworkDiagnostics.computeGamingMos(100f, 0f, 0f)
        val d = EsportsNetworkDiagnostics.computeGamingMos(200f, 0f, 0f)
        assertTrue(a > b)
        assertTrue(b > c)
        assertTrue(c > d)
    }

    @Test
    fun computeGamingMos_degradesWithJitter() {
        val a = EsportsNetworkDiagnostics.computeGamingMos(30f, 0f, 0f)
        val b = EsportsNetworkDiagnostics.computeGamingMos(30f, 10f, 0f)
        val c = EsportsNetworkDiagnostics.computeGamingMos(30f, 40f, 0f)
        assertTrue(a > b)
        assertTrue(b > c)
    }

    @Test
    fun computeGamingMos_matchesWorkedFormula() {
        // p95=10, jitter=0, loss=0 -> d_eff=40, Id=0.96, R=92.24
        val mos = EsportsNetworkDiagnostics.computeGamingMos(10f, 0f, 0f)
        val expected = 1f + 0.035f * 92.24f + 92.24f * (92.24f - 60f) * (100f - 92.24f) * 7e-6f
        assertEquals(expected, mos, 0.001f)
    }

    @Test
    fun gradeThresholds_mapExactBoundaries() {
        assertEquals(GamingMosGrade.S_TOURNAMENT, GamingMosGrade.fromMos(5f))
        assertEquals(GamingMosGrade.S_TOURNAMENT, GamingMosGrade.fromMos(4.1f))
        assertEquals(GamingMosGrade.A_COMPETITIVE, GamingMosGrade.fromMos(4.099f))
        assertEquals(GamingMosGrade.A_COMPETITIVE, GamingMosGrade.fromMos(3.6f))
        assertEquals(GamingMosGrade.B_PLAYABLE, GamingMosGrade.fromMos(3.599f))
        assertEquals(GamingMosGrade.B_PLAYABLE, GamingMosGrade.fromMos(3.1f))
        assertEquals(GamingMosGrade.C_DEGRADED, GamingMosGrade.fromMos(3.099f))
        assertEquals(GamingMosGrade.C_DEGRADED, GamingMosGrade.fromMos(2.4f))
        assertEquals(GamingMosGrade.F_UNSTABLE, GamingMosGrade.fromMos(2.399f))
        assertEquals(GamingMosGrade.F_UNSTABLE, GamingMosGrade.fromMos(1f))
        assertEquals(GamingMosGrade.F_UNSTABLE, GamingMosGrade.fromMos(0.5f))
        assertEquals(GamingMosGrade.F_UNSTABLE, GamingMosGrade.fromMos(Float.NaN))
    }

    @Test
    fun engineSnapshot_matchesMosFormula() {
        val engine = diagnostics()
        var seq = 1
        val base = listOf(12f, 18f, 15f, 22f, 14f, 90f, 16f)
        repeat(8) {
            for (rtt in base) {
                if (seq == 20) seq++
                engine.recordProbe(rtt, seq++)
            }
        }
        val snapshot = engine.current
        val expected = EsportsNetworkDiagnostics.computeGamingMos(
            snapshot.p95RttMs,
            snapshot.smoothedJitterMs,
            snapshot.packetLossPercent,
        )
        assertEquals(expected, snapshot.mos, 0.0001f)
        assertEquals(EsportsNetworkDiagnostics.gradeForMos(snapshot.mos), snapshot.grade)
    }

    @Test
    fun poorConnection_gradesUnstable() {
        val engine = diagnostics()
        engine.feed((1..30).map { if (it % 2 == 1) 150f else 220f })
        val snapshot = engine.current
        assertTrue(snapshot.mos <= 1.01f)
        assertEquals(GamingMosGrade.F_UNSTABLE, snapshot.grade)
    }

    @Test
    fun lossyConnection_dropsGradeToPlayable() {
        val engine = diagnostics()
        for (seq in 1..20) {
            if (seq in 8..10) continue
            engine.recordProbe(15f, seq)
        }
        val snapshot = engine.current
        assertEquals(17, snapshot.receivedPackets)
        assertEquals(3, snapshot.lostPackets)
        assertEquals(15f, snapshot.packetLossPercent, 0.001f)
        assertTrue(snapshot.mos in 3.1f..3.6f)
        assertEquals(GamingMosGrade.B_PLAYABLE, snapshot.grade)
    }

    @Test
    fun isTournamentReady_requiresNoBufferbloat() {
        val engine = diagnostics()
        engine.feed(List(20) { 10f })
        assertTrue(engine.current.isTournamentReady)
        engine.recordBaselineRtt(10f)
        engine.recordLoadedRtt(60f, 80f)
        val snapshot = engine.current
        assertEquals(GamingMosGrade.S_TOURNAMENT, snapshot.grade)
        assertTrue(snapshot.bufferbloat.bufferbloatDetected)
        assertFalse(snapshot.isTournamentReady)
    }

    // ── Bufferbloat detector ────────────────────────────────────────────────

    @Test
    fun bufferbloat_defaultReportIsEmpty() {
        val report = BufferbloatDetector().report()
        assertFalse(report.hasBaseline)
        assertFalse(report.hasLoaded)
        assertEquals(BufferbloatGrade.NONE, report.grade)
        assertEquals(0f, report.latencyPenaltyMs, 0f)
        assertFalse(report.bufferbloatDetected)
        assertFalse(report.sqmRecommended)
        assertFalse(report.isRouterSqmIssue)
        assertTrue(report.recommendation.isNotBlank())
    }

    @Test
    fun bufferbloat_noPenaltyWhenLoadedEqualsBaseline() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(15f)
        detector.recordLoaded(15f, 80f)
        val report = detector.report()
        assertEquals(0f, report.latencyPenaltyMs, 0f)
        assertEquals(BufferbloatGrade.NONE, report.grade)
        assertFalse(report.bufferbloatDetected)
        assertFalse(report.sqmRecommended)
        assertTrue(report.recommendation.contains("No bufferbloat"))
        assertEquals(15f, report.baselineRttMs, 0f)
        assertEquals(15f, report.loadedRttMs, 0f)
        assertEquals(80f, report.throughputMbps, 0f)
    }

    @Test
    fun bufferbloat_loadedBelowBaselineClampsPenaltyToZero() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(30f)
        detector.recordLoaded(20f, 40f)
        val report = detector.report()
        assertEquals(0f, report.latencyPenaltyMs, 0f)
        assertEquals(BufferbloatGrade.NONE, report.grade)
        assertFalse(report.bufferbloatDetected)
    }

    @Test
    fun bufferbloat_minorPenaltyDetectedWithoutSqmFlag() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(15f)
        detector.recordLoaded(24f, 60f)
        val report = detector.report()
        assertEquals(9f, report.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.MINOR, report.grade)
        assertTrue(report.bufferbloatDetected)
        assertFalse(report.sqmRecommended)
        assertFalse(report.isRouterSqmIssue)
        assertTipsContain(listOf(report.recommendation), "SQM")
    }

    @Test
    fun bufferbloat_moderatePenaltyRecommendsSqm() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(15f)
        detector.recordLoaded(50f, 75f)
        val report = detector.report()
        assertEquals(35f, report.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.MODERATE, report.grade)
        assertTrue(report.bufferbloatDetected)
        assertTrue(report.sqmRecommended)
        assertTrue(report.isRouterSqmIssue)
        assertTrue(report.recommendation.contains("35 ms"))
        assertTrue(report.recommendation.contains("75 Mbps"))
        assertTrue(report.recommendation.contains("CAKE/fq_codel"))
        assertEquals(35f / 15f * 100f, report.latencyPenaltyPercent, 0.01f)
    }

    @Test
    fun bufferbloat_severePenaltyFlagsRouterSqm() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(20f)
        detector.recordLoaded(150f, 100f)
        val report = detector.report()
        assertEquals(130f, report.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.SEVERE, report.grade)
        assertTrue(report.sqmRecommended)
        assertTrue(report.recommendation.contains("Severe"))
        assertTrue(report.recommendation.contains("CAKE/fq_codel"))
    }

    @Test
    fun bufferbloatGrade_boundaries() {
        assertEquals(BufferbloatGrade.NONE, BufferbloatGrade.fromPenalty(-10f))
        assertEquals(BufferbloatGrade.NONE, BufferbloatGrade.fromPenalty(0f))
        assertEquals(BufferbloatGrade.NONE, BufferbloatGrade.fromPenalty(4.99f))
        assertEquals(BufferbloatGrade.MINOR, BufferbloatGrade.fromPenalty(5f))
        assertEquals(BufferbloatGrade.MINOR, BufferbloatGrade.fromPenalty(29.9f))
        assertEquals(BufferbloatGrade.MODERATE, BufferbloatGrade.fromPenalty(30f))
        assertEquals(BufferbloatGrade.MODERATE, BufferbloatGrade.fromPenalty(79.9f))
        assertEquals(BufferbloatGrade.SEVERE, BufferbloatGrade.fromPenalty(80f))
        assertEquals(BufferbloatGrade.NONE, BufferbloatGrade.fromPenalty(Float.NaN))
    }

    @Test
    fun bufferbloat_averagesMultipleSamples() {
        val detector = BufferbloatDetector()
        detector.recordBaseline(10f)
        detector.recordBaseline(20f)
        detector.recordLoaded(20f, 60f)
        detector.recordLoaded(40f, 100f)
        val report = detector.report()
        assertEquals(15f, report.baselineRttMs, 0.001f)
        assertEquals(30f, report.loadedRttMs, 0.001f)
        assertEquals(15f, report.latencyPenaltyMs, 0.001f)
        assertEquals(80f, report.throughputMbps, 0.001f)
        assertEquals(BufferbloatGrade.MINOR, report.grade)
        assertTrue(report.bufferbloatDetected)
        assertFalse(report.sqmRecommended)
    }

    @Test
    fun bufferbloat_rejectsInvalidSamples() {
        val detector = BufferbloatDetector()
        assertFalse(detector.recordBaseline(-1f))
        assertFalse(detector.recordBaseline(Float.NaN))
        assertFalse(detector.recordLoaded(Float.NaN, 50f))
        assertFalse(detector.recordLoaded(-3f, 50f))
        val report = detector.report()
        assertFalse(report.hasBaseline)
        assertFalse(report.hasLoaded)
    }

    @Test
    fun bufferbloat_ringBoundsKeepMostRecentSamples() {
        val detector = BufferbloatDetector(capacity = 2)
        detector.recordBaseline(10f)
        detector.recordBaseline(20f)
        detector.recordBaseline(30f)
        detector.recordLoaded(50f, 50f)
        detector.recordLoaded(60f, 50f)
        detector.recordLoaded(70f, 50f)
        val report = detector.report()
        assertEquals(25f, report.baselineRttMs, 0.001f)
        assertEquals(65f, report.loadedRttMs, 0.001f)
        assertEquals(40f, report.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.MODERATE, report.grade)
    }

    @Test
    fun engine_recordProbeRoutesThroughputIntoBufferbloatDetector() {
        val engine = diagnostics()
        val baseline = engine.recordProbe(20f, 1, throughputMbps = 2f)
        assertTrue(baseline.bufferbloat.hasBaseline)
        assertFalse(baseline.bufferbloat.hasLoaded)
        assertEquals(20f, baseline.bufferbloat.baselineRttMs, 0f)
        assertEquals(2f, baseline.streamThroughputMbps, 0.001f)
        val loaded = engine.recordProbe(60f, 2, throughputMbps = 50f)
        assertTrue(loaded.bufferbloat.hasLoaded)
        assertEquals(60f, loaded.bufferbloat.loadedRttMs, 0f)
        assertEquals(40f, loaded.bufferbloat.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.MODERATE, loaded.bufferbloat.grade)
        assertTrue(loaded.bufferbloat.sqmRecommended)
        assertEquals(2, loaded.sampleCount)
        assertEquals(16.4f, loaded.streamThroughputMbps, 0.01f)
    }

    @Test
    fun engine_explicitBufferbloatDoesNotTouchProbeWindow() {
        val engine = diagnostics()
        engine.recordBaselineRtt(15f)
        val snapshot = engine.recordLoadedRtt(25f, 80f)
        assertEquals(0, snapshot.sampleCount)
        assertFalse(snapshot.hasSamples)
        assertTrue(snapshot.bufferbloat.hasBaseline)
        assertTrue(snapshot.bufferbloat.hasLoaded)
        assertEquals(10f, snapshot.bufferbloat.latencyPenaltyMs, 0.001f)
        assertEquals(BufferbloatGrade.MINOR, snapshot.bufferbloat.grade)
        assertTrue(snapshot.bufferbloat.bufferbloatDetected)
        assertEquals(80f, snapshot.streamThroughputMbps, 0.001f)
    }

    @Test
    fun engine_bufferbloatIgnoresInvalidSamples() {
        val engine = diagnostics()
        engine.recordBaselineRtt(-5f)
        engine.recordBaselineRtt(Float.NaN)
        engine.recordLoadedRtt(Float.NaN, 50f)
        engine.recordLoadedRtt(-2f, 50f)
        val snapshot = engine.current
        assertFalse(snapshot.bufferbloat.hasBaseline)
        assertFalse(snapshot.bufferbloat.hasLoaded)
        assertEquals(0f, snapshot.streamThroughputMbps, 0f)
    }

    // ── Link transport analyzer ─────────────────────────────────────────────

    @Test
    fun link_2_4GHzProducesSwitchTo6GHzWifi7Tip() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_2_4_GHZ,
            rssiDbm = -50,
            linkSpeedMbps = 144,
            channelWidthMhz = 40,
        )
        assertEquals(LinkTransport.WIFI_2_4GHZ, profile.transport)
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertEquals(
            "Switch from 2.4 GHz to 6 GHz / Wi-Fi 7 for 120Hz Moonlight",
            analysis.tips[0],
        )
        assertFalse(analysis.supports120HzMoonlight)
        assertEquals(LinkTransport.WIFI_7, analysis.recommendedTransport)
        assertTrue(analysis.qualityScore <= 10)
        assertTrue(analysis.latencyEstimateMs >= 12f)
    }

    @Test
    fun link_wifi7On6GHz320MHzIsTournamentGrade() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_6_GHZ,
            rssiDbm = -45,
            linkSpeedMbps = 5764,
            channelWidthMhz = 320,
        )
        assertEquals(LinkTransport.WIFI_7, profile.transport)
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertTrue(analysis.supports120HzMoonlight)
        assertEquals(LinkTransport.WIFI_7, analysis.recommendedTransport)
        assertTrue(analysis.qualityScore >= 90)
        assertEquals("TOURNAMENT", analysis.gradeLabel)
        assertEquals(1, analysis.tips.size)
        assertTipsContain(analysis.tips, "Wi-Fi 7")
        assertTipsContain(analysis.tips, "tournament-grade")
        assertEquals(analysis.tips.first(), analysis.primaryTip)
    }

    @Test
    fun link_wifi6EStrongSignalIsReady() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_6_GHZ,
            rssiDbm = -50,
            linkSpeedMbps = 2401,
            channelWidthMhz = 160,
        )
        assertEquals(LinkTransport.WIFI_6E, profile.transport)
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertTrue(analysis.supports120HzMoonlight)
        assertEquals(LinkTransport.WIFI_6E, analysis.recommendedTransport)
        assertEquals(86, analysis.qualityScore)
        assertEquals("TOURNAMENT", analysis.gradeLabel)
        assertEquals(1, analysis.tips.size)
        assertTipsContain(analysis.tips, "Wi-Fi 6E")
        assertTipsContain(analysis.tips, "tournament-ready")
    }

    @Test
    fun link_wifi6EWeakSignalFlagsRssiAndChannelWidth() {
        val weak = LinkTransportProfile.wifi(
            band = LinkBand.BAND_6_GHZ,
            rssiDbm = -78,
            linkSpeedMbps = 1200,
            channelWidthMhz = 80,
        )
        val strong = LinkTransportProfile.wifi(
            band = LinkBand.BAND_6_GHZ,
            rssiDbm = -50,
            linkSpeedMbps = 1200,
            channelWidthMhz = 160,
        )
        val weakAnalysis = LinkTransportAnalyzer.analyze(weak)
        val strongAnalysis = LinkTransportAnalyzer.analyze(strong)
        assertFalse(weakAnalysis.supports120HzMoonlight)
        assertTipsContain(weakAnalysis.tips, "RSSI -78 dBm")
        assertTipsContain(weakAnalysis.tips, "160 MHz")
        assertTrue(weakAnalysis.qualityScore in 40..65)
        assertTrue(weakAnalysis.qualityScore < strongAnalysis.qualityScore)
        assertTrue(weakAnalysis.latencyEstimateMs > strongAnalysis.latencyEstimateMs)
    }

    @Test
    fun link_wifi5GHzAddsUpgradeAndNarrowChannelTips() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_5_GHZ,
            rssiDbm = -60,
            linkSpeedMbps = 866,
            channelWidthMhz = 40,
        )
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertEquals(LinkTransport.WIFI_5GHZ, profile.transport)
        assertTrue(analysis.supports120HzMoonlight)
        assertEquals(LinkTransport.WIFI_7, analysis.recommendedTransport)
        assertTipsContain(analysis.tips, "Upgrade from 5 GHz to Wi-Fi 6E / Wi-Fi 7")
        assertTipsContain(analysis.tips, "Widen the 5 GHz channel from 40 MHz to 80/160 MHz")
        assertEquals(45, analysis.qualityScore)
        assertEquals("DEGRADED", analysis.gradeLabel)
    }

    @Test
    fun link_wifi5GHzLowLinkSpeedAddsHeadroomTip() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_5_GHZ,
            rssiDbm = -55,
            linkSpeedMbps = 200,
            channelWidthMhz = 80,
            targetBitrateMbps = 80,
        )
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertTipsContain(analysis.tips, "below the 300 Mbps headroom")
        assertFalse(analysis.supports120HzMoonlight)
        assertTrue(analysis.qualityScore < 50)
    }

    @Test
    fun link_wifi7NarrowChannelTipsWidth() {
        val profile = LinkTransportProfile.wifi(
            band = LinkBand.BAND_6_GHZ,
            rssiDbm = -50,
            linkSpeedMbps = 2882,
            channelWidthMhz = 80,
        )
        assertEquals(LinkTransport.WIFI_7, profile.transport)
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertTrue(analysis.supports120HzMoonlight)
        assertTipsContain(analysis.tips, "160/320 MHz")
        assertEquals(92, analysis.qualityScore)
    }

    @Test
    fun link_usbCTetherGigabitIsOptimal() {
        val profile = LinkTransportProfile.usbCTether(linkSpeedMbps = 1000)
        val analysis = LinkTransportAnalyzer.analyze(profile)
        assertTrue(profile.isTether)
        assertEquals(LinkTransport.USB_C_TETHER, profile.transport)
        assertEquals(LinkBand.WIRED, profile.band)
        assertEquals(0, profile.frequencyMhz)
        assertEquals(100, profile.signalPercent)
        assertEquals("1000 Mbps wired", profile.bandwidthLabel)
        assertTrue(analysis.supports120HzMoonlight)
        assertEquals(96, analysis.qualityScore)
        assertEquals(LinkTransport.USB_C_TETHER, analysis.recommendedTransport)
        assertEquals(0.8f, analysis.latencyEstimateMs, 0.001f)
        assertEquals(1, analysis.tips.size)
        assertTipsContain(analysis.tips, "USB-C tether is optimal")
    }

    @Test
    fun link_usbCTether100MbpsIsUsableButTipsGigabit() {
        val analysis = LinkTransportAnalyzer.analyze(LinkTransportProfile.usbCTether(linkSpeedMbps = 100))
        assertTrue(analysis.supports120HzMoonlight)
        assertEquals(91, analysis.qualityScore)
        assertTipsContain(analysis.tips, "100 Mbps")
        assertTipsContain(analysis.tips, "gigabit")
        assertEquals(1.8f, analysis.latencyEstimateMs, 0.001f)
    }

    @Test
    fun link_usbCTether10MbpsIsUnsupported() {
        val analysis = LinkTransportAnalyzer.analyze(LinkTransportProfile.usbCTether(linkSpeedMbps = 10))
        assertFalse(analysis.supports120HzMoonlight)
        assertEquals(56, analysis.qualityScore)
        assertTipsContain(analysis.tips, "10 Mbps")
        assertTipsContain(analysis.tips, "reseat")
        assertEquals(4.5f, analysis.latencyEstimateMs, 0.001f)
    }

    @Test
    fun link_inferRulesMapBandWidthAndRate() {
        assertEquals(LinkTransport.WIFI_2_4GHZ, LinkTransport.infer(LinkBand.BAND_2_4_GHZ, 40, 300))
        assertEquals(LinkTransport.WIFI_5GHZ, LinkTransport.infer(LinkBand.BAND_5_GHZ, 160, 2402))
        assertEquals(LinkTransport.WIFI_6E, LinkTransport.infer(LinkBand.BAND_6_GHZ, 160, 2401))
        assertEquals(LinkTransport.WIFI_7, LinkTransport.infer(LinkBand.BAND_6_GHZ, 160, 2882))
        assertEquals(LinkTransport.WIFI_7, LinkTransport.infer(LinkBand.BAND_6_GHZ, 320, 2401))
        assertEquals(LinkTransport.USB_C_TETHER, LinkTransport.infer(LinkBand.WIRED, 0, 1000))
    }

    @Test
    fun link_profileFactoryMapsWiredBandToTether() {
        val profile = LinkTransportProfile.wifi(LinkBand.WIRED, 0, 1000, 0)
        assertEquals(LinkTransport.USB_C_TETHER, profile.transport)
        assertTrue(profile.isTether)
    }

    @Test
    fun link_profileExposesSignalPercentFrequencyAndLabels() {
        val profile = LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -55, 2401, 160)
        assertEquals(64, profile.signalPercent)
        assertEquals(5955, profile.frequencyMhz)
        assertTrue(profile.bandwidthLabel.contains("2401 Mbps"))
        assertTrue(profile.bandwidthLabel.contains("160 MHz"))
        assertTrue(profile.bandwidthLabel.contains("6 GHz"))
        val custom = profile.copy(frequencyMhz = 6105)
        assertEquals(6105, custom.frequencyMhz)
        assertEquals(0, LinkTransportProfile.wifi(LinkBand.BAND_2_4_GHZ, -100, 10, 20).signalPercent)
        assertEquals(100, LinkTransportProfile.wifi(LinkBand.BAND_2_4_GHZ, -20, 10, 20).signalPercent)
    }

    @Test
    fun link_qualityScoreClampsToZeroThroughHundred() {
        val terrible = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_2_4_GHZ, -95, 20, 20),
        )
        assertEquals(0, terrible.qualityScore)
        assertEquals("UNSTABLE", terrible.gradeLabel)
        val best = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -20, 5764, 320),
        )
        assertEquals(96, best.qualityScore)
        assertEquals("TOURNAMENT", best.gradeLabel)
    }

    @Test
    fun link_latencyOrderingAcrossTransports() {
        val tether = LinkTransportAnalyzer.analyze(LinkTransportProfile.usbCTether(1000)).latencyEstimateMs
        val wifi7 = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -45, 5764, 320),
        ).latencyEstimateMs
        val wifi6e = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -50, 2401, 160),
        ).latencyEstimateMs
        val wifi5 = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_5_GHZ, -50, 866, 80),
        ).latencyEstimateMs
        val wifi24 = LinkTransportAnalyzer.analyze(
            LinkTransportProfile.wifi(LinkBand.BAND_2_4_GHZ, -50, 144, 40),
        ).latencyEstimateMs
        assertTrue(tether < wifi7)
        assertTrue(wifi7 < wifi6e)
        assertTrue(wifi6e < wifi5)
        assertTrue(wifi5 < wifi24)
    }

    @Test
    fun link_tipsAreAlwaysNonEmpty() {
        val profiles = listOf(
            LinkTransportProfile.wifi(LinkBand.BAND_2_4_GHZ, -80, 72, 20),
            LinkTransportProfile.wifi(LinkBand.BAND_5_GHZ, -55, 866, 80),
            LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -55, 2401, 160),
            LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -45, 5764, 320),
            LinkTransportProfile.usbCTether(1000),
            LinkTransportProfile.usbCTether(10),
        )
        for (profile in profiles) {
            val analysis = LinkTransportAnalyzer.analyze(profile)
            assertTrue("No tips for ${profile.transport}", analysis.tips.isNotEmpty())
            assertEquals(analysis.tips.first(), analysis.primaryTip)
        }
    }

    @Test
    fun link_analyzeIsPureAndUpdatePublishesSnapshot() {
        val engine = diagnostics()
        val profile = LinkTransportProfile.wifi(LinkBand.BAND_6_GHZ, -50, 2401, 160)
        val analysis = engine.analyzeLink(profile)
        assertNull(engine.current.link)
        val published = engine.updateLinkProfile(profile, atMillis = 321L)
        assertEquals(analysis, published)
        assertNotNull(engine.current.link)
        assertEquals(analysis, engine.current.link)
        assertEquals(321L, engine.current.updatedAtMillis)
        engine.clearLinkProfile(atMillis = 322L)
        assertNull(engine.current.link)
        assertEquals(322L, engine.current.updatedAtMillis)
    }

    // ── Sparkline builder ───────────────────────────────────────────────────

    @Test
    fun sparkline_emptyWindowReturnsEmpty() {
        val engine = diagnostics()
        assertEquals(0, engine.sparklineNormalized().size)
        assertEquals(0, engine.sparklineNormalized(points = 10).size)
    }

    @Test
    fun sparkline_singleSampleIsCentered() {
        val engine = diagnostics()
        engine.recordProbe(42f, 1)
        assertArrayEquals(floatArrayOf(0.5f), engine.sparklineNormalized(), 0.0001f)
    }

    @Test
    fun sparkline_flatSeriesCenteredAtHalf() {
        val engine = diagnostics()
        engine.feed(List(10) { 25f })
        val line = engine.sparklineNormalized(points = 10)
        assertEquals(10, line.size)
        for (v in line) assertEquals(0.5f, v, 0.0001f)
    }

    @Test
    fun sparkline_normalizesAscendingSeries() {
        val engine = diagnostics()
        engine.feed(listOf(10f, 20f, 30f, 40f, 50f))
        val line = engine.sparklineNormalized(points = 10)
        assertArrayEquals(floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), line, 0.0001f)
    }

    @Test
    fun sparkline_usesMostRecentPointsOldestToNewest() {
        val engine = diagnostics()
        engine.feed((1..10).map { it.toFloat() })
        val line = engine.sparklineNormalized(points = 4)
        assertEquals(4, line.size)
        assertArrayEquals(
            floatArrayOf(0f, 1f / 3f, 2f / 3f, 1f),
            line,
            0.0001f,
        )
    }

    @Test
    fun sparkline_defaultsTo40Points() {
        val engine = diagnostics()
        engine.feed((1..100).map { it.toFloat() })
        val line = engine.sparklineNormalized()
        assertEquals(40, line.size)
        assertEquals(0f, line[0], 0.0001f)
        assertEquals(1f / 39f, line[1], 0.0001f)
        assertEquals(1f, line[39], 0.0001f)
        assertEquals(10, engine.sparklineNormalized(points = 10).size)
    }

    @Test
    fun sparkline_nonPositivePointsReturnsEmpty() {
        val engine = diagnostics()
        engine.feed(listOf(10f, 20f))
        assertEquals(0, engine.sparklineNormalized(points = 0).size)
        assertEquals(0, engine.sparklineNormalized(points = -5).size)
        assertEquals(0, engine.jitterSparklineNormalized(points = 0).size)
    }

    @Test
    fun sparkline_valuesStayWithinZeroOne() {
        val engine = diagnostics()
        engine.feed(listOf(18f, 22f, 120f, 14f, 16f, 95f, 20f, 18f, 30f, 11f))
        val line = engine.sparklineNormalized(points = 40)
        assertEquals(10, line.size)
        for (v in line) assertTrue(v in 0f..1f)
        assertEquals(0f, line.minOrNull() ?: -1f, 0.0001f)
        assertEquals(1f, line.maxOrNull() ?: -1f, 0.0001f)
    }

    @Test
    fun sparkline_respectsWindowRollover() {
        val engine = diagnostics()
        engine.feed((1..150).map { it.toFloat() })
        val line = engine.sparklineNormalized(points = 120)
        assertEquals(120, line.size)
        assertEquals(0f, line[0], 0.0001f)
        assertEquals(60f / 119f, line[60], 0.0001f)
        assertEquals(1f, line[119], 0.0001f)
    }

    @Test
    fun jitterSparkline_flatRttIsCentered() {
        val engine = diagnostics()
        engine.feed(List(5) { 20f })
        val line = engine.jitterSparklineNormalized(points = 5)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f), line, 0.0001f)
    }

    // ── StateFlow / snapshot wiring ─────────────────────────────────────────

    @Test
    fun stateFlow_tracksClockAndLatestSnapshot() {
        var now = 500L
        val engine = EsportsNetworkDiagnostics(clock = { now })
        assertEquals(0, engine.state.value.sampleCount)
        val first = engine.recordProbe(12f, 1)
        assertEquals(500L, first.updatedAtMillis)
        assertEquals(first, engine.state.value)
        assertEquals(first, engine.current)
        now = 700L
        val second = engine.recordProbe(14f, 2)
        assertEquals(700L, second.updatedAtMillis)
        assertEquals(second, engine.state.value)
    }

    @Test
    fun snapshot_lossPercentLabelFormatsOneDecimal() {
        val engine = diagnostics()
        engine.recordProbe(10f, 1)
        engine.recordProbe(10f, 2)
        engine.recordProbe(10f, 4)
        assertEquals(25f, engine.current.packetLossPercent, 0.001f)
        assertEquals("25.0%", engine.current.lossPercentLabel)
    }

    @Test
    fun customWindowCapacity_isReflectedInSnapshotAndWindow() {
        val engine = diagnostics(capacity = 8)
        engine.feed((1..10).map { it.toFloat() })
        val snapshot = engine.current
        assertEquals(8, snapshot.windowCapacity)
        assertEquals(8, snapshot.sampleCount)
        assertEquals(8, engine.probeWindow.count)
        assertEquals(3f, snapshot.minRttMs, 0f)
        assertEquals(10f, snapshot.maxRttMs, 0f)
    }

    @Test
    fun engineReset_clearsWindowBufferbloatAndLink() {
        val engine = diagnostics()
        engine.feed(listOf(15f, 45f, 20f))
        engine.recordBaselineRtt(15f)
        engine.recordLoadedRtt(80f, 90f)
        engine.updateLinkProfile(LinkTransportProfile.usbCTether(1000))
        assertNotNull(engine.current.link)
        assertTrue(engine.current.bufferbloat.hasLoaded)

        val reset = engine.reset(atMillis = 9_999L)
        assertEquals(0, reset.sampleCount)
        assertEquals(1f, reset.mos, 0f)
        assertEquals(GamingMosGrade.F_UNSTABLE, reset.grade)
        assertNull(reset.link)
        assertFalse(reset.bufferbloat.hasBaseline)
        assertFalse(reset.bufferbloat.hasLoaded)
        assertEquals(0f, reset.streamThroughputMbps, 0f)
        assertEquals(9_999L, reset.updatedAtMillis)
        assertEquals(0, engine.sparklineNormalized().size)
        assertEquals(0, engine.probeWindow.count)
    }
}

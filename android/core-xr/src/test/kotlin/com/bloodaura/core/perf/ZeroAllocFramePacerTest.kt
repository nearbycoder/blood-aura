package com.bloodaura.core.perf

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ZeroAllocFramePacerTest {

    private fun recordWork(
        pacer: ZeroAllocFramePacer,
        workNanos: Long,
        vsyncNanos: Long = 0L,
    ): FramePacingAction = pacer.recordFrame(workNanos, 0L, 0L, vsyncNanos)

    private fun testPercentile(sorted: LongArray, percentile: Double): Long {
        if (sorted.isEmpty()) return 0L
        if (percentile <= 0.0) return sorted[0]
        if (percentile >= 100.0) return sorted[sorted.size - 1]
        var rank = ceil(percentile * 0.01 * sorted.size.toDouble()).toInt()
        if (rank < 1) rank = 1
        if (rank > sorted.size) rank = sorted.size
        return sorted[rank - 1]
    }

    // ── Exact budgets and refresh ladder ─────────────────────────────────────

    @Test
    fun exactFrameBudgetsForAllThreeRefreshTiers() {
        assertEquals(8_333_333L, ZeroAllocFramePacer.budgetNanosForHz(120))
        assertEquals(11_111_111L, ZeroAllocFramePacer.budgetNanosForHz(90))
        assertEquals(13_888_889L, ZeroAllocFramePacer.budgetNanosForHz(72))

        assertEquals(ZeroAllocFramePacer.BUDGET_120HZ_NANOS, ZeroAllocFramePacer.budgetNanosForHz(120))
        assertEquals(ZeroAllocFramePacer.BUDGET_90HZ_NANOS, ZeroAllocFramePacer.budgetNanosForHz(90))
        assertEquals(ZeroAllocFramePacer.BUDGET_72HZ_NANOS, ZeroAllocFramePacer.budgetNanosForHz(72))

        assertEquals(8_333_333L, ZeroAllocFramePacer(targetHz = 120).frameBudgetNanos)
        assertEquals(11_111_111L, ZeroAllocFramePacer(targetHz = 90).frameBudgetNanos)
        assertEquals(13_888_889L, ZeroAllocFramePacer(targetHz = 72).frameBudgetNanos)

        // Generic fallback for non-ladder rates.
        assertEquals(16_666_667L, ZeroAllocFramePacer.budgetNanosForHz(60))
    }

    @Test
    fun refreshLadderTransitions() {
        assertEquals(90, ZeroAllocFramePacer.nextLowerHz(120))
        assertEquals(72, ZeroAllocFramePacer.nextLowerHz(90))
        assertEquals(72, ZeroAllocFramePacer.nextLowerHz(72))

        assertEquals(90, ZeroAllocFramePacer.nextHigherHz(72))
        assertEquals(120, ZeroAllocFramePacer.nextHigherHz(90))
        assertEquals(120, ZeroAllocFramePacer.nextHigherHz(120))
    }

    @Test
    fun constructorDefaultsAndStageBreakdown() {
        val pacer = ZeroAllocFramePacer()
        assertEquals(120, pacer.targetHz)
        assertEquals(128, pacer.capacity)
        assertEquals(128, pacer.ringCapacity)
        assertEquals(0, pacer.sampleCount)
        assertEquals(1f, pacer.resolutionScale, 0f)
        assertEquals(120, pacer.recommendedRefreshHz)
        assertEquals(FramePacingAction.HOLD, pacer.lastAction)

        val action = pacer.recordFrame(
            cpuNanos = 1_000_000L,
            gpuNanos = 2_000_000L,
            wasmNanos = 3_000_000L,
            vsyncNanos = 8_333_333L,
        )
        assertEquals(FramePacingAction.HOLD, action)
        assertEquals(6_000_000L, pacer.lastFrameNanos)
        assertEquals(1_000_000L, pacer.lastCpuNanos)
        assertEquals(2_000_000L, pacer.lastGpuNanos)
        assertEquals(3_000_000L, pacer.lastWasmNanos)
        assertEquals(8_333_333L, pacer.lastVsyncNanos)
        assertEquals(0L, pacer.missedDeadlines)

        val snap = pacer.snapshot()
        assertEquals(120, snap.targetHz)
        assertEquals(8_333_333L, snap.targetBudgetNanos)
        assertEquals(1, snap.sampleCount)
        assertEquals(128, snap.capacity)
        assertEquals(6_000_000L, snap.p50Nanos)
        assertEquals(6_000_000L, snap.p95Nanos)
        assertEquals(6_000_000L, snap.p99Nanos)
        assertEquals(6_000_000L, snap.maxFrameNanos)
        assertEquals(1L, snap.totalFrames)
        assertEquals(0L, snap.missedDeadlines)
        assertEquals(0, snap.consecutiveMissedDeadlines)
        assertEquals(0f, snap.missedDeadlineRate, 0f)
        assertEquals(FramePacingAction.HOLD, snap.action)
        assertEquals(snap.targetBudgetNanos - snap.headroomMarginNanos, snap.effectiveDeadlineNanos)
        assertTrue("margin must be positive", snap.headroomMarginNanos > 0L)
        assertTrue("deadline must sit below budget", snap.effectiveDeadlineNanos < snap.targetBudgetNanos)
    }

    // ── Miss detection, effects reduction and tier step-down ────────────────

    @Test
    fun singleMissDoesNotDegradeButResetsOnHealthyFrame() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        repeat(10) {
            assertEquals(
                FramePacingAction.HOLD,
                recordWork(pacer, 7_000_000L, 8_333_333L),
            )
        }
        assertEquals(0L, pacer.missedDeadlines)
        assertEquals(0, pacer.consecutiveMissedDeadlines)

        // 7.8 ms exceeds the effective 120 Hz deadline (~7.67 ms with 8% headroom).
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 7_800_000L, 8_333_333L))
        assertEquals(1L, pacer.missedDeadlines)
        assertEquals(1, pacer.consecutiveMissedDeadlines)
        assertEquals(120, pacer.targetHz)
        assertEquals(1f, pacer.resolutionScale, 0f)

        // Next healthy frame clears the consecutive streak.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 7_000_000L, 8_333_333L))
        assertEquals(1L, pacer.missedDeadlines)
        assertEquals(0, pacer.consecutiveMissedDeadlines)
    }

    @Test
    fun consecutiveMissesReduceEffectsThenStepDownFrom120To90() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        val actions = ArrayList<FramePacingAction>()

        // 8.0 ms sustained misses the 120 Hz effective deadline.
        repeat(8) {
            actions.add(recordWork(pacer, 8_000_000L, 8_333_333L))
        }

        assertEquals(FramePacingAction.HOLD, actions[0])
        assertEquals(FramePacingAction.HOLD, actions[1])
        assertEquals(FramePacingAction.REDUCE_EFFECTS, actions[2])
        assertEquals(FramePacingAction.HOLD, actions[3])
        assertEquals(FramePacingAction.HOLD, actions[4])
        assertEquals(FramePacingAction.REDUCE_EFFECTS, actions[5])
        assertEquals(FramePacingAction.HOLD, actions[6])
        assertEquals(FramePacingAction.STEP_DOWN_HZ, actions[7])

        assertEquals(90, pacer.targetHz)
        assertEquals(90, pacer.recommendedRefreshHz)
        assertEquals(11_111_111L, pacer.frameBudgetNanos)
        assertEquals(8L, pacer.missedDeadlines)
        assertEquals(0, pacer.consecutiveMissedDeadlines)
        assertEquals(0.8f, pacer.resolutionScale, 1e-5f)
        assertEquals(FramePacingAction.STEP_DOWN_HZ, pacer.lastAction)

        val snap = pacer.snapshot()
        assertEquals(90, snap.targetHz)
        assertEquals(11_111_111L, snap.targetBudgetNanos)
        assertEquals(FramePacingAction.STEP_DOWN_HZ, snap.action)
        assertEquals(90, snap.recommendedRefreshHz)
    }

    @Test
    fun stepDownFrom90To72AndBudgetUpdate() {
        val pacer = ZeroAllocFramePacer(targetHz = 90)
        repeat(4) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 9_000_000L, 11_111_111L))
        }
        assertEquals(0L, pacer.missedDeadlines)

        // 10.5 ms exceeds the 90 Hz effective deadline (~10.22 ms) but fits 72 Hz.
        var last = FramePacingAction.HOLD
        repeat(8) {
            last = recordWork(pacer, 10_500_000L, 11_111_111L)
        }
        assertEquals(FramePacingAction.STEP_DOWN_HZ, last)
        assertEquals(72, pacer.targetHz)
        assertEquals(13_888_889L, pacer.frameBudgetNanos)

        // 12 ms is healthy at 72 Hz (~12.78 ms effective deadline).
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 12_000_000L, 13_888_889L))
        assertEquals(0, pacer.consecutiveMissedDeadlines)
    }

    @Test
    fun seventyTwoHzIsTheFloorAndKeepsReducingEffects() {
        val pacer = ZeroAllocFramePacer(targetHz = 72)
        // 13.5 ms misses the 72 Hz effective deadline (~12.78 ms).
        val actions = ArrayList<FramePacingAction>()
        repeat(15) {
            actions.add(recordWork(pacer, 13_500_000L, 13_888_889L))
        }

        assertEquals(72, pacer.targetHz)
        assertEquals(13_888_889L, pacer.frameBudgetNanos)
        // Effects reductions happen at misses 3, 6, 9, 12 and 15 until the 0.5 floor.
        for (i in 0 until 15) {
            val expected = if ((i + 1) % 3 == 0) {
                FramePacingAction.REDUCE_EFFECTS
            } else {
                FramePacingAction.HOLD
            }
            assertEquals("miss ${i + 1}", expected, actions[i])
        }
        assertEquals(0.5f, pacer.resolutionScale, 1e-5f)
        assertEquals(15L, pacer.missedDeadlines)
        assertEquals(72, pacer.recommendedRefreshHz)

        // At the floor tier and resolution floor further misses hold steady.
        repeat(6) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 13_500_000L, 13_888_889L))
        }
        assertEquals(0.5f, pacer.resolutionScale, 1e-5f)
    }

    // ── Spike recovery and vsync recovery ───────────────────────────────────

    @Test
    fun isolatedSpikeDoesNotStepDownAndRecoversVsyncAfterHealthyStreak() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        repeat(25) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        }

        // A single 20 ms hitch increments the streak but must not degrade the tier.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 20_000_000L, 8_333_333L))
        assertEquals(1L, pacer.missedDeadlines)
        assertEquals(1, pacer.consecutiveMissedDeadlines)
        assertEquals(120, pacer.targetHz)
        assertEquals(1f, pacer.resolutionScale, 0f)

        // Healthy frames clear the streak immediately.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        assertEquals(0, pacer.consecutiveMissedDeadlines)
        repeat(28) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        }
        // 30th consecutive healthy frame emits the recovery signal once.
        assertEquals(
            FramePacingAction.RECOVER_VSYNC,
            recordWork(pacer, 4_000_000L, 8_333_333L),
        )
        assertEquals(FramePacingAction.RECOVER_VSYNC, pacer.lastAction)

        var recoveryCount = 1
        repeat(150) {
            val action = recordWork(pacer, 4_000_000L, 8_333_333L)
            if (action == FramePacingAction.RECOVER_VSYNC) recoveryCount += 1
            assertEquals(FramePacingAction.HOLD, action)
        }
        assertEquals(1, recoveryCount)
        assertEquals(120, pacer.targetHz)
        assertEquals(1L, pacer.missedDeadlines)
        assertEquals(1f, pacer.resolutionScale, 0f)
    }

    @Test
    fun lateVsyncCountsAsMissAndToleranceAcceptsJitter() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)

        // Within the vsync tolerance: work is light and vsync jitter is small.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_700_000L))
        assertEquals(0L, pacer.missedDeadlines)

        // Missed vblank (one full 120 Hz period late) counts as a missed deadline.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 16_666_666L))
        assertEquals(1L, pacer.missedDeadlines)
        assertEquals(1, pacer.consecutiveMissedDeadlines)
        assertEquals(16_666_666L, pacer.lastVsyncNanos)

        // Recover after 30 healthy frames.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        repeat(28) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        }
        assertEquals(
            FramePacingAction.RECOVER_VSYNC,
            recordWork(pacer, 4_000_000L, 8_333_333L),
        )
        // Further healthy frames are plain HOLD.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
    }

    // ── Hysteresis against oscillation ──────────────────────────────────────

    @Test
    fun hysteresisPreventsStepUpWhenWorkDoesNotFitHigherTier() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)

        // Drive 120 Hz into sustained misses and step down to 90 Hz.
        repeat(8) {
            recordWork(pacer, 9_000_000L, 8_333_333L)
        }
        assertEquals(90, pacer.targetHz)
        assertEquals(0.8f, pacer.resolutionScale, 1e-5f)

        // 9 ms is healthy at 90 Hz (effective deadline ~10.22 ms) but cannot fit
        // 120 Hz (effective deadline ~7.67 ms), so no amount of healthy frames
        // may step the tier back up.
        var recoveryCount = 0
        repeat(400) {
            val action = recordWork(pacer, 9_000_000L, 11_111_111L)
            assertFalse(
                "must not oscillate back to 120 Hz for 9 ms frames",
                action == FramePacingAction.STEP_UP_HZ,
            )
            if (action == FramePacingAction.RECOVER_VSYNC) recoveryCount += 1
        }
        // 0.8 -> 0.9 -> 1.0 across two recovery streaks.
        assertEquals(2, recoveryCount)
        assertEquals(90, pacer.targetHz)
        assertEquals(1f, pacer.resolutionScale, 1e-5f)
        assertEquals(FramePacingAction.HOLD, pacer.lastAction)

        // Now workload drops to 5 ms; step-up must wait for the rolling p95 to
        // clear the 120 Hz deadline, not fire immediately on the first frame.
        repeat(100) {
            val action = recordWork(pacer, 5_000_000L, 11_111_111L)
            assertFalse(
                "step-up fired before p95 cleared the higher tier",
                action == FramePacingAction.STEP_UP_HZ,
            )
        }

        var stepUpFrame = -1
        for (i in 100 until 400) {
            val action = recordWork(pacer, 5_000_000L, 11_111_111L)
            if (action == FramePacingAction.STEP_UP_HZ) {
                stepUpFrame = i
                break
            }
            assertEquals(FramePacingAction.HOLD, action)
        }
        assertTrue("expected step-up once p95 dropped, got $stepUpFrame", stepUpFrame in 100 until 200)
        assertEquals(120, pacer.targetHz)
        assertEquals(8_333_333L, pacer.frameBudgetNanos)

        // Once back at 120 Hz with 5 ms frames, the pacer stays stable.
        repeat(200) {
            val action = recordWork(pacer, 5_000_000L, 8_333_333L)
            assertEquals(FramePacingAction.HOLD, action)
        }
        assertEquals(120, pacer.targetHz)
        assertEquals(1f, pacer.resolutionScale, 1e-5f)
    }

    @Test
    fun recoveryRestoresResolutionOneStepPerStreakAndThenStepsUp() {
        val pacer = ZeroAllocFramePacer(
            targetHz = 90,
            capacity = 20,
            effectReduceThreshold = 2,
            stepDownThreshold = 80,
            recoveryThreshold = 10,
            stepUpThreshold = 20,
        )

        // Two separate reductions before stepping: 1.0 -> 0.9 -> 0.8.
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 10_800_000L, 11_111_111L))
        assertEquals(FramePacingAction.REDUCE_EFFECTS, recordWork(pacer, 10_800_000L, 11_111_111L))
        assertEquals(0.9f, pacer.resolutionScale, 1e-5f)
        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 10_800_000L, 11_111_111L))
        assertEquals(FramePacingAction.REDUCE_EFFECTS, recordWork(pacer, 10_800_000L, 11_111_111L))
        assertEquals(0.8f, pacer.resolutionScale, 1e-5f)
        assertEquals(90, pacer.targetHz)

        // A healthy frame clears misses, then recovery takes 10-frame streaks.
        repeat(9) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 11_111_111L))
        }
        assertEquals(
            FramePacingAction.RECOVER_VSYNC,
            recordWork(pacer, 4_000_000L, 11_111_111L),
        )
        assertEquals(0.9f, pacer.resolutionScale, 1e-5f)
        assertEquals(90, pacer.targetHz)

        repeat(9) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 11_111_111L))
        }
        assertEquals(
            FramePacingAction.RECOVER_VSYNC,
            recordWork(pacer, 4_000_000L, 11_111_111L),
        )
        assertEquals(1f, pacer.resolutionScale, 1e-5f)

        // 4 ms fits 120 Hz, so after the full 20-frame healthy streak it steps up.
        repeat(19) {
            assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 11_111_111L))
        }
        assertEquals(
            FramePacingAction.STEP_UP_HZ,
            recordWork(pacer, 4_000_000L, 11_111_111L),
        )
        assertEquals(120, pacer.targetHz)
    }

    // ── Dynamic headroom margin ─────────────────────────────────────────────

    @Test
    fun headroomMarginGrowsWithJitterAndStaysClamped() {
        val steady = ZeroAllocFramePacer(
            targetHz = 120,
            baseHeadroomRatio = 0.08f,
            minHeadroomRatio = 0.03f,
            maxHeadroomRatio = 0.25f,
        )
        repeat(50) {
            recordWork(steady, 5_000_000L, 8_333_333L)
        }
        val steadyMargin = steady.headroomMarginNanos
        // Base 8% of 8,333,333 ns ~= 666,667 ns; with zero jitter it stays there.
        assertTrue(abs(steadyMargin - 666_667L) <= 2L)

        val jittery = ZeroAllocFramePacer(
            targetHz = 120,
            baseHeadroomRatio = 0.08f,
            minHeadroomRatio = 0.03f,
            maxHeadroomRatio = 0.25f,
        )
        repeat(200) {
            // Alternating 2 ms / 6 ms creates sustained frame-time deviation.
            val work = if (it % 2 == 0) 2_000_000L else 6_000_000L
            recordWork(jittery, work, 8_333_333L)
        }
        val jitterMargin = jittery.headroomMarginNanos
        assertTrue(
            "jitter margin ($jitterMargin) should exceed steady margin ($steadyMargin)",
            jitterMargin > steadyMargin,
        )
        val budget = 8_333_333L
        assertTrue(
            "margin must stay within max clamp",
            jitterMargin <= Math.round(budget * 0.25) + 1,
        )
        assertEquals(budget - jitterMargin, jittery.effectiveDeadlineNanos)

        val extreme = ZeroAllocFramePacer(
            targetHz = 120,
            baseHeadroomRatio = 0.08f,
            minHeadroomRatio = 0.03f,
            maxHeadroomRatio = 0.25f,
        )
        repeat(200) {
            // Huge swings saturate the margin at the 25% clamp.
            val work = if (it % 2 == 0) 100_000L else 40_000_000L
            recordWork(extreme, work, 8_333_333L)
        }
        assertEquals(Math.round(budget * 0.25), extreme.headroomMarginNanos)
        assertEquals(
            budget - extreme.headroomMarginNanos,
            extreme.effectiveDeadlineNanos,
        )
    }

    // ── Percentile accuracy and primitive ring behaviour ────────────────────

    @Test
    fun percentilesExactForHundredSequentialFrames() {
        val pacer = ZeroAllocFramePacer(
            targetHz = 120,
            capacity = 100,
            effectReduceThreshold = 1_000,
            stepDownThreshold = 2_000,
            recoveryThreshold = 1_000,
            stepUpThreshold = 2_000,
        )
        for (i in 1..100) {
            recordWork(pacer, i * 100_000L)
        }
        assertEquals(100, pacer.sampleCount)

        // Values are 100_000 .. 10_000_000 ns; nearest-rank positions 50, 95, 99.
        assertEquals(5_000_000L, pacer.p50Nanos)
        assertEquals(9_500_000L, pacer.p95Nanos)
        assertEquals(9_900_000L, pacer.p99Nanos)
        assertEquals(100_000L, pacer.percentileNanos(0.0))
        assertEquals(10_000_000L, pacer.percentileNanos(100.0))
        assertEquals(5_000_000L, pacer.percentileNanos(50.0))

        // Repeated reads reuse scratch without altering the ring.
        assertEquals(5_000_000L, pacer.p50Nanos)
        assertEquals(9_500_000L, pacer.p95Nanos)
        assertEquals(9_900_000L, pacer.p99Nanos)

        val snap = pacer.snapshot()
        assertEquals(5_000_000L, snap.p50Nanos)
        assertEquals(9_500_000L, snap.p95Nanos)
        assertEquals(9_900_000L, snap.p99Nanos)
        assertEquals(10_000_000L, snap.maxFrameNanos)
        assertEquals(100, snap.sampleCount)
        assertEquals(100L, snap.totalFrames)
    }

    @Test
    fun percentilesUseNearestRankForNonHundredCounts() {
        val pacer = ZeroAllocFramePacer(
            targetHz = 120,
            capacity = 20,
            effectReduceThreshold = 1_000,
            stepDownThreshold = 2_000,
            recoveryThreshold = 1_000,
            stepUpThreshold = 2_000,
        )
        for (i in 1..20) {
            recordWork(pacer, i * 1_000L)
        }
        // Sorted 1_000..20_000: ranks ceil(10)=10, ceil(19)=19, ceil(19.8)=20.
        assertEquals(10_000L, pacer.p50Nanos)
        assertEquals(19_000L, pacer.p95Nanos)
        assertEquals(20_000L, pacer.p99Nanos)
        // Nearest rank ceil(77.75% * 20) = ceil(15.55) = 16 -> 16_000 ns.
        assertEquals(16_000L, pacer.percentileNanos(77.75))
        assertEquals(20_000L, pacer.snapshot().maxFrameNanos)
    }

    @Test
    fun emptyRingReportsZeroPercentiles() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        assertEquals(0L, pacer.p50Nanos)
        assertEquals(0L, pacer.p95Nanos)
        assertEquals(0L, pacer.p99Nanos)
        assertEquals(0L, pacer.percentileNanos(95.0))

        val snap = pacer.snapshot()
        assertEquals(0, snap.sampleCount)
        assertEquals(0L, snap.p50Nanos)
        assertEquals(0L, snap.p95Nanos)
        assertEquals(0L, snap.p99Nanos)
        assertEquals(0L, snap.maxFrameNanos)
        assertEquals(0f, snap.missedDeadlineRate, 0f)
    }

    @Test
    fun ringWrapEvictsOldestFramesAndPercentilesMatchWindow() {
        val pacer = ZeroAllocFramePacer(
            targetHz = 120,
            capacity = 8,
            effectReduceThreshold = 1_000,
            stepDownThreshold = 2_000,
            recoveryThreshold = 1_000,
            stepUpThreshold = 2_000,
        )
        for (i in 1..12) {
            recordWork(pacer, i * 1_000_000L)
        }
        assertEquals(8, pacer.sampleCount)
        assertEquals(12L, pacer.totalFrames)
        assertEquals(12_000_000L, pacer.lastFrameNanos)

        // Window holds 5 ms .. 12 ms.
        assertEquals(8_000_000L, pacer.p50Nanos)
        assertEquals(12_000_000L, pacer.p95Nanos)
        assertEquals(12_000_000L, pacer.p99Nanos)
        assertEquals(5_000_000L, pacer.percentileNanos(0.0))

        val snap = pacer.snapshot()
        assertEquals(8, snap.sampleCount)
        assertEquals(8, snap.capacity)
        assertEquals(12L, snap.totalFrames)
        assertEquals(8_000_000L, snap.p50Nanos)
        assertEquals(12_000_000L, snap.maxFrameNanos)
    }

    // ── Input clamping ──────────────────────────────────────────────────────

    @Test
    fun negativeInputsAreClampedToZero() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        val action = pacer.recordFrame(-1_000L, -2_000L, -3_000L, -4_000L)
        assertEquals(FramePacingAction.HOLD, action)
        assertEquals(0L, pacer.lastCpuNanos)
        assertEquals(0L, pacer.lastGpuNanos)
        assertEquals(0L, pacer.lastWasmNanos)
        assertEquals(0L, pacer.lastVsyncNanos)
        assertEquals(0L, pacer.lastFrameNanos)
        assertEquals(0L, pacer.missedDeadlines)
        assertEquals(1L, pacer.totalFrames)
    }

    // ── Snapshot, reset, serialization and validation ───────────────────────

    @Test
    fun snapshotRoundTripsThroughJson() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        recordWork(pacer, 5_000_000L, 8_333_333L)
        recordWork(pacer, 6_000_000L, 8_333_333L)
        recordWork(pacer, 9_500_000L, 8_333_333L)

        val snap = pacer.snapshot()
        assertEquals(FramePacingAction.HOLD, snap.action)
        assertEquals(9_500_000L, snap.maxFrameNanos)
        assertEquals(1L, snap.missedDeadlines)

        val json = Json.encodeToString(snap)
        val decoded = Json.decodeFromString<FramePacingSnapshot>(json)
        assertEquals(snap, decoded)
        assertEquals(FramePacingAction.HOLD, decoded.action)
        assertEquals(128, decoded.capacity)
    }

    @Test
    fun resetRestoresInitialConfigurationAndClearsTelemetry() {
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        repeat(8) {
            recordWork(pacer, 9_000_000L, 8_333_333L)
        }
        assertEquals(90, pacer.targetHz)
        assertEquals(0.8f, pacer.resolutionScale, 1e-5f)
        assertEquals(8L, pacer.missedDeadlines)

        pacer.reset()

        assertEquals(120, pacer.targetHz)
        assertEquals(8_333_333L, pacer.frameBudgetNanos)
        assertEquals(1f, pacer.resolutionScale, 0f)
        assertEquals(0L, pacer.missedDeadlines)
        assertEquals(0, pacer.consecutiveMissedDeadlines)
        assertEquals(0, pacer.sampleCount)
        assertEquals(0L, pacer.totalFrames)
        assertEquals(0L, pacer.lastFrameNanos)
        assertEquals(FramePacingAction.HOLD, pacer.lastAction)
        assertEquals(0L, pacer.p95Nanos)
        assertTrue(abs(pacer.headroomMarginNanos - 666_667L) <= 2L)
        assertEquals(120, pacer.snapshot().targetHz)

        assertEquals(FramePacingAction.HOLD, recordWork(pacer, 4_000_000L, 8_333_333L))
        assertEquals(1L, pacer.totalFrames)
        assertEquals(1, pacer.sampleCount)
    }

    @Test
    fun invalidConstructorArgumentsAndRatesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(targetHz = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(targetHz = -120)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(capacity = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(effectReduceThreshold = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(stepDownThreshold = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(effectReduceThreshold = 9, stepDownThreshold = 8)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(recoveryThreshold = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(stepUpThreshold = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(baseHeadroomRatio = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(baseHeadroomRatio = 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(
                baseHeadroomRatio = 0.08f,
                minHeadroomRatio = 0.10f,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(
                baseHeadroomRatio = 0.08f,
                maxHeadroomRatio = 0.05f,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(minResolutionScale = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(minResolutionScale = 1.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer(resolutionScaleStep = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer.budgetNanosForHz(0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZeroAllocFramePacer.budgetNanosForHz(-72)
        }
    }

    // ── 10,000-frame ring soak ──────────────────────────────────────────────

    @Test
    fun tenThousandFrameRingSoakMatchesReferencePercentiles() {
        val capacity = ZeroAllocFramePacer.DEFAULT_CAPACITY
        val pacer = ZeroAllocFramePacer(targetHz = 120)
        val mirror = LongArray(capacity)
        var mirrorIndex = 0

        fun workAt(i: Int): Long {
            val sawtooth = 3_000_000L + ((i * 37) % 100) * 50_000L
            // Periodic 15 ms spikes exercise step-down/recovery alongside eviction.
            return if (i > 0 && i % 97 == 0) 15_000_000L else sawtooth
        }

        var previousAction: FramePacingAction? = null
        for (i in 0 until 10_000) {
            val work = workAt(i)
            val cpu = work / 2L
            val gpu = work / 3L
            val wasm = work - cpu - gpu
            val action = pacer.recordFrame(cpu, gpu, wasm, 8_333_333L)
            assertNotNull(action)
            previousAction = action
            mirror[mirrorIndex] = work
            mirrorIndex = (mirrorIndex + 1) % capacity
            assertTrue("sample count must never exceed capacity", pacer.sampleCount <= capacity)
        }

        val sorted = mirror.copyOf()
        Arrays.sort(sorted)
        val snap = pacer.snapshot()

        assertEquals(128, snap.capacity)
        assertEquals(128, snap.sampleCount)
        assertEquals(10_000L, snap.totalFrames)
        assertEquals(workAt(9_999), snap.lastFrameNanos)
        assertEquals(previousAction, snap.action)
        assertEquals(snap.targetBudgetNanos, ZeroAllocFramePacer.budgetNanosForHz(snap.targetHz))
        assertEquals(snap.targetBudgetNanos - snap.headroomMarginNanos, snap.effectiveDeadlineNanos)
        assertEquals(snap.recommendedRefreshHz, snap.targetHz)
        assertEquals(snap.recommendedResolutionScale, snap.resolutionScale, 0f)

        assertEquals(testPercentile(sorted, 50.0), snap.p50Nanos)
        assertEquals(testPercentile(sorted, 95.0), snap.p95Nanos)
        assertEquals(testPercentile(sorted, 99.0), snap.p99Nanos)
        assertEquals(sorted[sorted.size - 1], snap.maxFrameNanos)
        assertEquals(15_000_000L, snap.maxFrameNanos)
        assertTrue(snap.p50Nanos <= snap.p95Nanos)
        assertTrue(snap.p95Nanos <= snap.p99Nanos)
        assertTrue(snap.p99Nanos <= snap.maxFrameNanos)

        // Reading via the public percentile helpers agrees with the snapshot.
        assertEquals(snap.p50Nanos, pacer.p50Nanos)
        assertEquals(snap.p95Nanos, pacer.p95Nanos)
        assertEquals(snap.p99Nanos, pacer.p99Nanos)

        assertTrue("soak should observe at least one missed deadline", snap.missedDeadlines > 0L)
        assertTrue(snap.missedDeadlines <= snap.totalFrames)
        assertEquals(
            snap.missedDeadlines.toFloat() / snap.totalFrames.toFloat(),
            snap.missedDeadlineRate,
            1e-6f,
        )
        assertTrue(snap.targetHz == 72 || snap.targetHz == 90 || snap.targetHz == 120)
        assertTrue(snap.resolutionScale >= 0.5f - 1e-5f && snap.resolutionScale <= 1f + 1e-5f)

        val budget = snap.targetBudgetNanos.toDouble()
        assertTrue(
            "headroom margin must respect min clamp",
            snap.headroomMarginNanos.toDouble() >= budget * 0.03 - 1.0,
        )
        assertTrue(
            "headroom margin must respect max clamp",
            snap.headroomMarginNanos.toDouble() <= budget * 0.25 + 1.0,
        )
    }
}

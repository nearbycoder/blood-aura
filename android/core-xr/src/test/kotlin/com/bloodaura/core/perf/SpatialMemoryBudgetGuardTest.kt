package com.bloodaura.core.perf

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialMemoryBudgetGuardTest {

    private fun guard(ceiling: Long = 1_000L): SpatialMemoryBudgetGuard =
        SpatialMemoryBudgetGuard(ceiling)

    private fun MemoryBudgetReport.pool(kind: MemoryPoolKind): MemoryPoolSnapshot =
        pools.first { it.kind == kind }

    // ── Defaults & ceiling ───────────────────────────────────────────────────

    @Test
    fun defaultCeilingIs512MiBAndTracksAllFivePools() {
        val guard = SpatialMemoryBudgetGuard()
        assertEquals(512L * 1024L * 1024L, SpatialMemoryBudgetGuard.DEFAULT_CEILING_BYTES)
        assertEquals(SpatialMemoryBudgetGuard.DEFAULT_CEILING_BYTES, guard.ceilingBytes)

        val report = guard.report.value
        assertEquals(512L * 1024L * 1024L, report.totalCeilingBytes)
        assertEquals(0L, report.totalUsedBytes)
        assertEquals(0L, report.totalEvictableBytes)
        assertEquals(512L * 1024L * 1024L, report.headroomBytes)
        assertEquals(0.0, report.utilizationPercent, 0.0)
        assertEquals(MemoryPressureTier.NORMAL, report.pressureTier)
        assertEquals(0L, report.revision)
        assertFalse(report.activeWasmWorld)
        assertEquals(0, report.activeFocusWindowCount)

        assertEquals(MemoryPoolKind.values().size, report.pools.size)
        assertEquals(5, report.pools.size)
        val kinds = report.pools.map { it.kind }.toSet()
        assertEquals(
            setOf(
                MemoryPoolKind.TEXTURE_ATLAS,
                MemoryPoolKind.WASM_LINEAR_MEMORY,
                MemoryPoolKind.AUDIO_PCM_CACHE,
                MemoryPoolKind.WINDOW_SURFACES,
                MemoryPoolKind.AI_MODEL_WEIGHTS,
            ),
            kinds,
        )
        for (snapshot in report.pools) {
            assertTrue(snapshot.budgetBytes > 0L)
            assertEquals(0L, snapshot.usedBytes)
            assertEquals(0L, snapshot.evictableBytes)
            assertFalse(snapshot.pinned)
            assertFalse(snapshot.protectedByActiveWork)
            assertFalse(snapshot.evictionProtected)
        }

        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.NORMAL, plan.tier)
        assertEquals(0L, plan.requiredBytes)
        assertEquals(0L, plan.plannedBytes)
        assertEquals(0L, plan.deficitBytes)
        assertTrue(plan.feasible)
        assertTrue(plan.stages.isEmpty())
    }

    @Test
    fun defaultPoolBudgetsSumToConfiguredCeiling() {
        val guard = guard(1_000L)
        val report = guard.report.value
        assertEquals(400L, report.pool(MemoryPoolKind.TEXTURE_ATLAS).budgetBytes)
        assertEquals(150L, report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY).budgetBytes)
        assertEquals(100L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).budgetBytes)
        assertEquals(200L, report.pool(MemoryPoolKind.WINDOW_SURFACES).budgetBytes)
        assertEquals(150L, report.pool(MemoryPoolKind.AI_MODEL_WEIGHTS).budgetBytes)
        assertEquals(1_000L, report.pools.sumOf { it.budgetBytes })
    }

    @Test
    fun ceilingUpdateRescalesDefaultBudgetsAndPreservesExplicitOnes() {
        val guard = guard(1_000L)
        guard.setPoolBudget(MemoryPoolKind.TEXTURE_ATLAS, 123L)
        assertEquals(123L, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).budgetBytes)

        guard.setCeilingBytes(2_000L)
        val report = guard.report.value
        assertEquals(2_000L, guard.ceilingBytes)
        assertEquals(2_000L, report.totalCeilingBytes)
        assertEquals(123L, report.pool(MemoryPoolKind.TEXTURE_ATLAS).budgetBytes)
        assertEquals(300L, report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY).budgetBytes)
        assertEquals(200L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).budgetBytes)
        assertEquals(400L, report.pool(MemoryPoolKind.WINDOW_SURFACES).budgetBytes)
        assertEquals(300L, report.pool(MemoryPoolKind.AI_MODEL_WEIGHTS).budgetBytes)

        guard.resetPoolBudget(MemoryPoolKind.TEXTURE_ATLAS)
        assertEquals(800L, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).budgetBytes)

        assertThrows(IllegalArgumentException::class.java) { guard.setCeilingBytes(0L) }
        assertThrows(IllegalArgumentException::class.java) { guard.setCeilingBytes(-5L) }
        assertThrows(IllegalArgumentException::class.java) { SpatialMemoryBudgetGuard(0L) }
        assertThrows(IllegalArgumentException::class.java) { SpatialMemoryBudgetGuard(-1L) }
    }

    @Test
    fun explicitPoolBudgetAndSnapshotUtilization() {
        val guard = guard(1_000L)
        guard.setPoolBudget(MemoryPoolKind.TEXTURE_ATLAS, 500L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 200L, 100L)

        val report = guard.report.value
        val tex = report.pool(MemoryPoolKind.TEXTURE_ATLAS)
        assertEquals(200L, tex.usedBytes)
        assertEquals(100L, tex.evictableBytes)
        assertEquals(500L, tex.budgetBytes)
        assertEquals(20, tex.priority)
        assertEquals(40.0, tex.utilizationPercent, 1e-9)
        assertEquals(200L, report.totalUsedBytes)
        assertEquals(100L, report.totalEvictableBytes)
        assertEquals(800L, report.headroomBytes)
        assertEquals(20.0, report.utilizationPercent, 1e-9)
        assertEquals(MemoryPressureTier.NORMAL, report.pressureTier)
        assertEquals(2L, report.revision)

        assertThrows(IllegalArgumentException::class.java) {
            guard.setPoolBudget(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
    }

    // ── Pressure tiers ───────────────────────────────────────────────────────

    @Test
    fun tierBoundariesAreInclusiveAtLowerBounds() {
        assertEquals(MemoryPressureTier.NORMAL, SpatialMemoryBudgetGuard.tierFor(0L, 1_000L))
        assertEquals(MemoryPressureTier.NORMAL, SpatialMemoryBudgetGuard.tierFor(699L, 1_000L))
        assertEquals(MemoryPressureTier.NORMAL, SpatialMemoryBudgetGuard.tierFor(699_999L, 1_000_000L))
        assertEquals(MemoryPressureTier.MODERATE, SpatialMemoryBudgetGuard.tierFor(700L, 1_000L))
        assertEquals(MemoryPressureTier.MODERATE, SpatialMemoryBudgetGuard.tierFor(849L, 1_000L))
        assertEquals(MemoryPressureTier.MODERATE, SpatialMemoryBudgetGuard.tierFor(84_999L, 100_000L))
        assertEquals(MemoryPressureTier.LOW, SpatialMemoryBudgetGuard.tierFor(850L, 1_000L))
        assertEquals(MemoryPressureTier.LOW, SpatialMemoryBudgetGuard.tierFor(949L, 1_000L))
        assertEquals(MemoryPressureTier.LOW, SpatialMemoryBudgetGuard.tierFor(94_999L, 100_000L))
        assertEquals(MemoryPressureTier.CRITICAL, SpatialMemoryBudgetGuard.tierFor(950L, 1_000L))
        assertEquals(MemoryPressureTier.CRITICAL, SpatialMemoryBudgetGuard.tierFor(1_000L, 1_000L))
        assertEquals(MemoryPressureTier.CRITICAL, SpatialMemoryBudgetGuard.tierFor(25_000L, 1_000L))
        // Negative usage defensively classifies as normal.
        assertEquals(MemoryPressureTier.NORMAL, SpatialMemoryBudgetGuard.tierFor(-10L, 1_000L))
        assertThrows(IllegalArgumentException::class.java) {
            SpatialMemoryBudgetGuard.tierFor(100L, 0L)
        }
    }

    @Test
    fun reportTracksTierTransitionsAcrossThresholds() {
        val guard = guard(1_000L)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 699L, 0L)
        assertEquals(MemoryPressureTier.NORMAL, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 700L, 0L)
        assertEquals(MemoryPressureTier.MODERATE, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 849L, 0L)
        assertEquals(MemoryPressureTier.MODERATE, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 850L, 0L)
        assertEquals(MemoryPressureTier.LOW, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 949L, 0L)
        assertEquals(MemoryPressureTier.LOW, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 950L, 0L)
        assertEquals(MemoryPressureTier.CRITICAL, guard.report.value.pressureTier)

        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 1_200L, 0L)
        assertEquals(MemoryPressureTier.CRITICAL, guard.report.value.pressureTier)
        assertEquals(0L, guard.report.value.headroomBytes)
    }

    // ── Accounting safety ────────────────────────────────────────────────────

    @Test
    fun allocateAndReleaseClampWithoutNegativeOrStaleEvictable() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)

        assertEquals(150L, guard.allocate(MemoryPoolKind.AUDIO_PCM_CACHE, 50L))
        var pool = guard.report.value.pool(MemoryPoolKind.AUDIO_PCM_CACHE)
        assertEquals(150L, pool.usedBytes)
        // Newly allocated bytes are not automatically evictable.
        assertEquals(100L, pool.evictableBytes)

        // Releasing below evictable clamps evictable to remaining usage.
        assertEquals(120L, guard.release(MemoryPoolKind.AUDIO_PCM_CACHE, 120L))
        pool = guard.report.value.pool(MemoryPoolKind.AUDIO_PCM_CACHE)
        assertEquals(30L, pool.usedBytes)
        assertEquals(30L, pool.evictableBytes)

        // Over-release reports only the bytes actually released and stops at 0.
        assertEquals(30L, guard.release(MemoryPoolKind.AUDIO_PCM_CACHE, 999L))
        pool = guard.report.value.pool(MemoryPoolKind.AUDIO_PCM_CACHE)
        assertEquals(0L, pool.usedBytes)
        assertEquals(0L, pool.evictableBytes)
        assertEquals(0L, guard.report.value.totalUsedBytes)
    }

    @Test
    fun evictableBytesAreClampedToUsedBytes() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 100L, 500L)
        assertEquals(100L, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).evictableBytes)

        guard.setEvictableBytes(MemoryPoolKind.TEXTURE_ATLAS, 999L)
        assertEquals(100L, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).evictableBytes)

        guard.setEvictableBytes(MemoryPoolKind.TEXTURE_ATLAS, 40L)
        assertEquals(40L, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).evictableBytes)
        assertEquals(40L, guard.report.value.totalEvictableBytes)
    }

    @Test
    fun negativeArgumentsAreRejected() {
        val guard = guard(1_000L)
        assertThrows(IllegalArgumentException::class.java) {
            guard.allocate(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.release(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 10L, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setEvictableBytes(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setPoolBudget(MemoryPoolKind.TEXTURE_ATLAS, -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setPoolPriority(MemoryPoolKind.TEXTURE_ATLAS, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.setActiveFocusWindowCount(-1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            guard.applyEvictionPlan(guard.report.value.evictionPlan, maxStages = -1)
        }
        // State untouched by all rejected calls.
        assertEquals(0L, guard.report.value.totalUsedBytes)
        assertEquals(0L, guard.report.value.revision)
    }

    @Test
    fun allocationAndTotalUsageSaturateInsteadOfOverflowing() {
        val guard = guard(1_000L)
        assertEquals(Long.MAX_VALUE, guard.allocate(MemoryPoolKind.TEXTURE_ATLAS, Long.MAX_VALUE))
        assertEquals(
            Long.MAX_VALUE,
            guard.allocate(MemoryPoolKind.TEXTURE_ATLAS, Long.MAX_VALUE),
        )
        assertEquals(
            Long.MAX_VALUE,
            guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).usedBytes,
        )

        // Sum across pools also saturates rather than wrapping negative.
        assertEquals(Long.MAX_VALUE, guard.allocate(MemoryPoolKind.AUDIO_PCM_CACHE, Long.MAX_VALUE))
        val report = guard.report.value
        assertEquals(Long.MAX_VALUE, report.totalUsedBytes)
        assertEquals(0L, report.headroomBytes)
        assertEquals(MemoryPressureTier.CRITICAL, report.pressureTier)
        assertFalse(report.evictionPlan.feasible)
        assertTrue(report.evictionPlan.deficitBytes > 0L)
        assertEquals(Long.MAX_VALUE - 650L, report.evictionPlan.requiredBytes)

        // Release still recovers cleanly from saturation to a representable value.
        assertEquals(Long.MAX_VALUE, guard.release(MemoryPoolKind.AUDIO_PCM_CACHE, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, guard.report.value.totalUsedBytes)
        assertEquals(100L, guard.release(MemoryPoolKind.TEXTURE_ATLAS, 100L))
        assertEquals(
            Long.MAX_VALUE - 100L,
            guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).usedBytes,
        )
        assertEquals(Long.MAX_VALUE - 100L, guard.report.value.totalUsedBytes)
    }

    @Test
    fun hugeCeilingDoesNotOverflowPercentComputation() {
        val guard = SpatialMemoryBudgetGuard(Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, guard.report.value.totalCeilingBytes)
        assertTrue(guard.report.value.pools.all { it.budgetBytes > 0L })
        for (kind in MemoryPoolKind.values()) {
            guard.setPoolUsage(kind, Long.MAX_VALUE / 5L, 0L)
        }
        val report = guard.report.value
        assertEquals(MemoryPressureTier.CRITICAL, report.pressureTier)
        assertTrue(report.totalUsedBytes > 0L)
    }

    // ── Eviction plans ───────────────────────────────────────────────────────

    @Test
    fun normalPressureProducesEmptyPlan() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 300L, 300L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 399L, 399L)
        val report = guard.report.value
        assertEquals(699L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.NORMAL, report.pressureTier)
        val plan = report.evictionPlan
        assertEquals(0L, plan.requiredBytes)
        assertEquals(0L, plan.plannedBytes)
        assertEquals(0L, plan.deficitBytes)
        assertTrue(plan.feasible)
        assertTrue(plan.stages.isEmpty())
    }

    @Test
    fun moderatePlanTargets65PercentAndEvictsLowestPriorityFirst() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 300L, 300L)
        guard.setPoolUsage(MemoryPoolKind.AI_MODEL_WEIGHTS, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 100L, 100L)

        val report = guard.report.value
        assertEquals(800L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.MODERATE, report.pressureTier)

        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.MODERATE, plan.tier)
        assertEquals(150L, plan.requiredBytes) // 800 - 650
        assertEquals(150L, plan.plannedBytes)
        assertEquals(0L, plan.deficitBytes)
        assertTrue(plan.feasible)
        assertTrue(plan.protectedPools.isEmpty())
        assertEquals(1, plan.stages.size)

        val stage = plan.stages[0]
        assertEquals(0, stage.stageIndex)
        assertEquals(10, stage.priority)
        assertEquals(150L, stage.reclaimBytes)
        assertEquals(150L, stage.cumulativeReclaimBytes)
        assertEquals(0L, stage.remainingAfterStageBytes)
        assertEquals(1, stage.steps.size)
        assertEquals(
            EvictionStep(MemoryPoolKind.AUDIO_PCM_CACHE, 10, 150L),
            stage.steps[0],
        )
    }

    @Test
    fun moderatePlanAdvancesThroughStagesWhenFirstPoolIsInsufficient() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 600L)

        val plan = guard.report.value.evictionPlan
        assertEquals(700L, guard.report.value.totalUsedBytes)
        assertEquals(MemoryPressureTier.MODERATE, plan.tier)
        assertEquals(50L, plan.requiredBytes)
        assertEquals(50L, plan.plannedBytes)
        assertEquals(0L, plan.deficitBytes)
        assertTrue(plan.feasible)
        assertEquals(1, plan.stages.size)
        val stage = plan.stages[0]
        assertEquals(10, stage.priority)
        assertEquals(50L, stage.reclaimBytes)
        assertEquals(50L, stage.cumulativeReclaimBytes)
        assertEquals(0L, stage.remainingAfterStageBytes)
        assertEquals(MemoryPoolKind.AUDIO_PCM_CACHE, stage.steps[0].kind)

        // Now require more than AUDIO can provide.
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 50L, 50L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 700L, 700L)
        val plan2 = guard.report.value.evictionPlan
        assertEquals(750L, guard.report.value.totalUsedBytes)
        assertEquals(100L, plan2.requiredBytes) // 750 - 650
        assertEquals(2, plan2.stages.size)
        assertEquals(10, plan2.stages[0].priority)
        assertEquals(50L, plan2.stages[0].reclaimBytes)
        assertEquals(20, plan2.stages[1].priority)
        assertEquals(50L, plan2.stages[1].reclaimBytes)
        assertEquals(100L, plan2.stages[1].cumulativeReclaimBytes)
        assertEquals(0L, plan2.stages[1].remainingAfterStageBytes)
    }

    @Test
    fun lowTierTargets80Percent() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 300L, 300L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 600L)

        val report = guard.report.value
        assertEquals(MemoryPressureTier.LOW, report.pressureTier)
        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.LOW, plan.tier)
        assertEquals(100L, plan.requiredBytes) // 900 - 800
        assertEquals(100L, plan.plannedBytes)
        assertTrue(plan.feasible)
        assertEquals(1, plan.stages.size)
        assertEquals(10, plan.stages[0].priority)
        assertEquals(100L, plan.stages[0].reclaimBytes)
        assertEquals(MemoryPoolKind.AUDIO_PCM_CACHE, plan.stages[0].steps[0].kind)
    }

    @Test
    fun criticalPlanStagesAllPoolsInPriorityOrder() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.AI_MODEL_WEIGHTS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 260L, 260L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 200L, 200L)

        val report = guard.report.value
        assertEquals(960L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.CRITICAL, report.pressureTier)

        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.CRITICAL, plan.tier)
        assertEquals(310L, plan.requiredBytes) // 960 - 650
        assertEquals(310L, plan.plannedBytes)
        assertEquals(0L, plan.deficitBytes)
        assertTrue(plan.feasible)
        assertEquals(3, plan.stages.size)

        assertEquals(10, plan.stages[0].priority)
        assertEquals(100L, plan.stages[0].reclaimBytes)
        assertEquals(100L, plan.stages[0].cumulativeReclaimBytes)
        assertEquals(210L, plan.stages[0].remainingAfterStageBytes)
        assertEquals(
            listOf(MemoryPoolKind.AUDIO_PCM_CACHE),
            plan.stages[0].steps.map { it.kind },
        )

        assertEquals(20, plan.stages[1].priority)
        assertEquals(200L, plan.stages[1].reclaimBytes)
        assertEquals(300L, plan.stages[1].cumulativeReclaimBytes)
        assertEquals(10L, plan.stages[1].remainingAfterStageBytes)
        assertEquals(
            listOf(MemoryPoolKind.TEXTURE_ATLAS),
            plan.stages[1].steps.map { it.kind },
        )

        assertEquals(30, plan.stages[2].priority)
        assertEquals(10L, plan.stages[2].reclaimBytes)
        assertEquals(310L, plan.stages[2].cumulativeReclaimBytes)
        assertEquals(0L, plan.stages[2].remainingAfterStageBytes)
        assertEquals(
            EvictionStep(MemoryPoolKind.AI_MODEL_WEIGHTS, 30, 10L),
            plan.stages[2].steps.single(),
        )
    }

    @Test
    fun planReportsUnreclaimableDeficitWhenCachesAreNotEvictable() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 300L, 0L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 0L)

        val plan = guard.report.value.evictionPlan
        assertEquals(MemoryPressureTier.LOW, plan.tier)
        assertEquals(100L, plan.requiredBytes)
        assertEquals(0L, plan.plannedBytes)
        assertEquals(100L, plan.deficitBytes)
        assertFalse(plan.feasible)
        assertTrue(plan.stages.isEmpty())
    }

    @Test
    fun planReportsPartialDeficitWhenEvictableBytesAreInsufficient() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 300L, 20L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 30L)

        val plan = guard.report.value.evictionPlan
        assertEquals(MemoryPressureTier.LOW, plan.tier)
        assertEquals(100L, plan.requiredBytes)
        assertEquals(50L, plan.plannedBytes)
        assertEquals(50L, plan.deficitBytes)
        assertFalse(plan.feasible)
        assertEquals(2, plan.stages.size)
        assertEquals(20L, plan.stages[0].reclaimBytes)
        assertEquals(30L, plan.stages[1].reclaimBytes)
        assertEquals(50L, plan.stages[1].cumulativeReclaimBytes)
        assertEquals(50L, plan.stages[1].remainingAfterStageBytes)
    }

    // ── Protection rules ─────────────────────────────────────────────────────

    @Test
    fun activeFocusWindowsProtectWindowSurfacePool() {
        val guard = guard(1_000L)
        guard.setActiveFocusWindowCount(2)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 900L, 900L)

        val report = guard.report.value
        assertEquals(2, report.activeFocusWindowCount)
        val snapshot = report.pool(MemoryPoolKind.WINDOW_SURFACES)
        assertTrue(snapshot.protectedByActiveWork)
        assertTrue(snapshot.evictionProtected)
        assertTrue(guard.isPoolProtected(MemoryPoolKind.WINDOW_SURFACES))

        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.LOW, plan.tier)
        assertEquals(100L, plan.requiredBytes)
        assertEquals(0L, plan.plannedBytes)
        assertEquals(100L, plan.deficitBytes)
        assertFalse(plan.feasible)
        assertTrue(plan.stages.isEmpty())
        assertTrue(plan.protectedPools.contains(MemoryPoolKind.WINDOW_SURFACES))

        guard.setActiveFocusWindowCount(0)
        val released = guard.report.value
        val snapshotAfter = released.pool(MemoryPoolKind.WINDOW_SURFACES)
        assertFalse(snapshotAfter.protectedByActiveWork)
        assertFalse(snapshotAfter.evictionProtected)
        assertFalse(guard.isPoolProtected(MemoryPoolKind.WINDOW_SURFACES))
        val planAfter = released.evictionPlan
        assertTrue(planAfter.feasible)
        assertEquals(100L, planAfter.plannedBytes)
        assertEquals(1, planAfter.stages.size)
        assertEquals(MemoryPoolKind.WINDOW_SURFACES, planAfter.stages[0].steps[0].kind)
        assertEquals(100L, planAfter.stages[0].steps[0].reclaimBytes)
    }

    @Test
    fun activeWasmWorldProtectsWasmLinearMemory() {
        val guard = guard(1_000L)
        guard.setActiveWasmWorld(true)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 950L, 950L)

        val report = guard.report.value
        assertTrue(report.activeWasmWorld)
        val snapshot = report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY)
        assertTrue(snapshot.protectedByActiveWork)
        assertTrue(snapshot.evictionProtected)
        assertTrue(guard.isPoolProtected(MemoryPoolKind.WASM_LINEAR_MEMORY))

        val plan = report.evictionPlan
        assertEquals(MemoryPressureTier.CRITICAL, plan.tier)
        assertEquals(300L, plan.requiredBytes) // 950 - 650
        assertEquals(0L, plan.plannedBytes)
        assertEquals(300L, plan.deficitBytes)
        assertFalse(plan.feasible)
        assertTrue(plan.protectedPools.contains(MemoryPoolKind.WASM_LINEAR_MEMORY))
        assertTrue(plan.stages.isEmpty())

        guard.setActiveWasmWorld(false)
        val planAfter = guard.report.value.evictionPlan
        assertTrue(planAfter.feasible)
        assertEquals(300L, planAfter.plannedBytes)
        assertEquals(1, planAfter.stages.size)
        assertEquals(50, planAfter.stages[0].priority)
        assertEquals(MemoryPoolKind.WASM_LINEAR_MEMORY, planAfter.stages[0].steps[0].kind)
        assertEquals(300L, planAfter.stages[0].steps[0].reclaimBytes)
    }

    @Test
    fun pinnedPoolIsSkippedEvenWhenItHasLowestPriority() {
        val guard = guard(1_000L)
        guard.setPoolPinned(MemoryPoolKind.AUDIO_PCM_CACHE, true)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 500L, 500L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 400L, 400L)

        val report = guard.report.value
        assertEquals(MemoryPressureTier.LOW, report.pressureTier)
        val audio = report.pool(MemoryPoolKind.AUDIO_PCM_CACHE)
        assertTrue(audio.pinned)
        assertFalse(audio.protectedByActiveWork)
        assertTrue(audio.evictionProtected)

        val plan = report.evictionPlan
        assertEquals(100L, plan.requiredBytes)
        assertEquals(100L, plan.plannedBytes)
        assertTrue(plan.feasible)
        assertTrue(plan.protectedPools.contains(MemoryPoolKind.AUDIO_PCM_CACHE))
        assertEquals(1, plan.stages.size)
        assertEquals(20, plan.stages[0].priority)
        assertEquals(MemoryPoolKind.TEXTURE_ATLAS, plan.stages[0].steps[0].kind)
        assertEquals(100L, plan.stages[0].steps[0].reclaimBytes)

        guard.setPoolPinned(MemoryPoolKind.AUDIO_PCM_CACHE, false)
        val planAfter = guard.report.value.evictionPlan
        assertEquals(10, planAfter.stages[0].priority)
        assertEquals(MemoryPoolKind.AUDIO_PCM_CACHE, planAfter.stages[0].steps[0].kind)
        assertTrue(planAfter.protectedPools.isEmpty())
    }

    @Test
    fun priorityOverrideChangesEvictionOrder() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 600L)
        assertEquals(
            MemoryPoolKind.AUDIO_PCM_CACHE,
            guard.report.value.evictionPlan.stages[0].steps[0].kind,
        )

        guard.setPoolPriority(MemoryPoolKind.TEXTURE_ATLAS, 5)
        val plan = guard.report.value.evictionPlan
        assertEquals(1, plan.stages.size)
        assertEquals(5, plan.stages[0].priority)
        assertEquals(MemoryPoolKind.TEXTURE_ATLAS, plan.stages[0].steps[0].kind)
        assertEquals(50L, plan.stages[0].steps[0].reclaimBytes)
        assertEquals(5, guard.report.value.pool(MemoryPoolKind.TEXTURE_ATLAS).priority)
    }

    @Test
    fun equalPrioritiesAreGroupedIntoOneStage() {
        val guard = guard(1_000L)
        guard.setPoolPriority(MemoryPoolKind.AUDIO_PCM_CACHE, 15)
        guard.setPoolPriority(MemoryPoolKind.TEXTURE_ATLAS, 15)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 600L)

        val plan = guard.report.value.evictionPlan
        assertEquals(50L, plan.requiredBytes)
        // One stage at priority 15; enum ordinal tie-break picks TEXTURE_ATLAS first.
        assertEquals(1, plan.stages.size)
        assertEquals(15, plan.stages[0].priority)
        assertEquals(listOf(MemoryPoolKind.TEXTURE_ATLAS), plan.stages[0].steps.map { it.kind })
        assertEquals(50L, plan.stages[0].steps[0].reclaimBytes)

        // Require enough to consume TEXTURE_ATLAS and spill into AUDIO_PCM_CACHE.
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 580L, 20L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 200L, 200L)
        val plan2 = guard.report.value.evictionPlan
        // total 780 -> moderate required 130; TEXTURE has 20 evictable, AUDIO 200.
        assertEquals(130L, plan2.requiredBytes)
        assertEquals(1, plan2.stages.size)
        assertEquals(
            listOf(MemoryPoolKind.TEXTURE_ATLAS, MemoryPoolKind.AUDIO_PCM_CACHE),
            plan2.stages[0].steps.map { it.kind },
        )
        assertEquals(listOf(20L, 110L), plan2.stages[0].steps.map { it.reclaimBytes })
    }

    // ── Applying eviction plans ──────────────────────────────────────────────

    @Test
    fun applyEvictionPlanAppliesOneStageAtATime() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.AI_MODEL_WEIGHTS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 260L, 260L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 200L, 200L)

        val plan = guard.report.value.evictionPlan
        val revisionBefore = guard.report.value.revision
        assertEquals(0L, guard.applyEvictionPlan(plan, maxStages = 0))
        assertEquals(revisionBefore, guard.report.value.revision)

        val first = guard.applyEvictionPlan(plan, maxStages = 1)
        assertEquals(100L, first)
        var report = guard.report.value
        assertEquals(860L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.LOW, report.pressureTier)
        assertEquals(0L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).usedBytes)
        assertEquals(0L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).evictableBytes)
        assertEquals(200L, report.pool(MemoryPoolKind.TEXTURE_ATLAS).usedBytes)
        assertEquals(revisionBefore + 1L, report.revision)

        // Re-evaluate from the fresh report and apply the next stage.
        val nextPlan = report.evictionPlan
        assertEquals(MemoryPressureTier.LOW, nextPlan.tier)
        assertEquals(60L, nextPlan.requiredBytes) // 860 - 800
        assertEquals(60L, guard.applyEvictionPlan(nextPlan, maxStages = 1))
        report = guard.report.value
        assertEquals(800L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.MODERATE, report.pressureTier)
        assertEquals(140L, report.pool(MemoryPoolKind.TEXTURE_ATLAS).usedBytes)
        assertEquals(0L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).usedBytes)
    }

    @Test
    fun applyFullPlanRelievesCriticalPressureToNormal() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.AI_MODEL_WEIGHTS, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 260L, 260L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 200L, 200L)

        val plan = guard.report.value.evictionPlan
        val evicted = guard.applyEvictionPlan(plan)
        assertEquals(310L, evicted)

        val report = guard.report.value
        assertEquals(650L, report.totalUsedBytes)
        assertEquals(MemoryPressureTier.NORMAL, report.pressureTier)
        assertEquals(350L, report.headroomBytes)
        assertEquals(0L, report.pool(MemoryPoolKind.AUDIO_PCM_CACHE).usedBytes)
        assertEquals(0L, report.pool(MemoryPoolKind.TEXTURE_ATLAS).usedBytes)
        assertEquals(190L, report.pool(MemoryPoolKind.AI_MODEL_WEIGHTS).usedBytes)
        assertEquals(260L, report.pool(MemoryPoolKind.WINDOW_SURFACES).usedBytes)
        assertEquals(200L, report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY).usedBytes)
        assertTrue(report.evictionPlan.stages.isEmpty())
        assertTrue(report.evictionPlan.feasible)
        assertEquals(650L, report.totalEvictableBytes)
    }

    @Test
    fun applyEvictionRespectsProtectionEnabledAfterPlanWasBuilt() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 950L, 950L)
        val plan = guard.report.value.evictionPlan
        assertEquals(1, plan.stages.size)
        assertEquals(MemoryPoolKind.WASM_LINEAR_MEMORY, plan.stages[0].steps[0].kind)

        // A WASM world becomes active after the plan was emitted.
        guard.setActiveWasmWorld(true)
        val revisionBefore = guard.report.value.revision
        assertEquals(0L, guard.applyEvictionPlan(plan))
        val report = guard.report.value
        assertEquals(950L, report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY).usedBytes)
        assertEquals(950L, report.pool(MemoryPoolKind.WASM_LINEAR_MEMORY).evictableBytes)
        assertTrue(report.evictionPlan.protectedPools.contains(MemoryPoolKind.WASM_LINEAR_MEMORY))
        assertTrue(report.revision >= revisionBefore)
    }

    @Test
    fun applyEvictionRespectsPinnedProtectionEnabledAfterPlanWasBuilt() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 950L, 950L)
        val plan = guard.report.value.evictionPlan
        assertEquals(MemoryPoolKind.AUDIO_PCM_CACHE, plan.stages[0].steps[0].kind)

        guard.setPoolPinned(MemoryPoolKind.AUDIO_PCM_CACHE, true)
        assertEquals(0L, guard.applyEvictionPlan(plan))
        assertEquals(950L, guard.report.value.pool(MemoryPoolKind.AUDIO_PCM_CACHE).usedBytes)
    }

    @Test
    fun applyEvictionClampsToAvailableEvictableBytesIfUsageShrank() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 300L, 300L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 600L, 600L)
        val plan = guard.report.value.evictionPlan
        assertEquals(100L, plan.requiredBytes)

        // Pool usage shrinks between plan creation and application.
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 10L, 10L)
        val evicted = guard.applyEvictionPlan(plan, maxStages = 1)
        assertEquals(10L, evicted)
        assertEquals(0L, guard.report.value.pool(MemoryPoolKind.AUDIO_PCM_CACHE).usedBytes)
    }

    // ── StateFlow & serialization ────────────────────────────────────────────

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stateFlowEmitsEachPublishedReport() = runTest {
        val guard = guard(1_000L)
        val observed = mutableListOf<Long>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            guard.report.collect { observed.add(it.totalUsedBytes) }
        }
        guard.allocate(MemoryPoolKind.TEXTURE_ATLAS, 500L)
        guard.allocate(MemoryPoolKind.AUDIO_PCM_CACHE, 250L)
        guard.release(MemoryPoolKind.TEXTURE_ATLAS, 100L)
        job.cancel()

        assertTrue(observed.contains(0L))
        assertTrue(observed.contains(500L))
        assertTrue(observed.contains(750L))
        assertTrue(observed.contains(650L))
        assertEquals(650L, guard.report.value.totalUsedBytes)
        assertEquals(3L, guard.report.value.revision)
        assertNotEquals(0L, guard.evaluate().revision)
    }

    @Test
    fun evaluateReturnsFreshReportWithoutPublishing() {
        val guard = guard(1_000L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 700L, 200L)
        val published = guard.report.value
        val evaluated = guard.evaluate()
        assertEquals(published, evaluated)
        assertEquals(published.revision, guard.report.value.revision)
        assertEquals(MemoryPressureTier.MODERATE, evaluated.pressureTier)
    }

    @Test
    fun reportSerializesAndDeserializesRoundTrip() {
        val guard = guard(1_000L)
        guard.setActiveFocusWindowCount(1)
        guard.setActiveWasmWorld(true)
        guard.setPoolUsage(MemoryPoolKind.AUDIO_PCM_CACHE, 100L, 100L)
        guard.setPoolUsage(MemoryPoolKind.TEXTURE_ATLAS, 300L, 300L)
        guard.setPoolUsage(MemoryPoolKind.AI_MODEL_WEIGHTS, 200L, 100L)
        guard.setPoolUsage(MemoryPoolKind.WINDOW_SURFACES, 200L, 200L)
        guard.setPoolUsage(MemoryPoolKind.WASM_LINEAR_MEMORY, 100L, 100L)

        val report = guard.report.value
        assertEquals(MemoryPressureTier.LOW, report.pressureTier)
        assertNotNull(report.evictionPlan)

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(report)
        val decoded = json.decodeFromString<MemoryBudgetReport>(encoded)
        assertEquals(report, decoded)
        assertEquals(report.pools, decoded.pools)
        assertEquals(report.evictionPlan, decoded.evictionPlan)
        assertEquals(report.evictionPlan.stages, decoded.evictionPlan.stages)
        assertTrue(encoded.contains("TEXTURE_ATLAS"))
        assertTrue(encoded.contains("AI_MODEL_WEIGHTS"))
    }
}

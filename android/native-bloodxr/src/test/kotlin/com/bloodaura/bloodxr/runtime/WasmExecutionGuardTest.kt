package com.bloodaura.bloodxr.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WasmExecutionGuardTest {

    private fun devConfig(
        warmupFrames: Int = 0,
        leakFrames: Int = 3,
        maxPages: Int = 128,
        hardCapPages: Int = 512,
        overrunFrames: Int = 5,
        terminateOnFloor: Boolean = true,
    ) = WasmGuardConfig(
        targetRefreshHz = 120,
        maxPages = maxPages,
        hardCapPages = hardCapPages,
        memoryStrictness = WasmMemoryStrictness.DEV_PERMISSIVE,
        memoryWarmupFrames = warmupFrames,
        leakConsecutiveGrowthFrames = leakFrames,
        sustainedOverrunFrames = overrunFrames,
        terminateOnFloorSustainedOverrun = terminateOnFloor,
    )

    private fun prodConfig(
        warmupFrames: Int = 0,
        leakFrames: Int = 3,
        maxPages: Int = 128,
        hardCapPages: Int = 512,
    ) = WasmGuardConfig(
        targetRefreshHz = 120,
        maxPages = maxPages,
        hardCapPages = hardCapPages,
        memoryStrictness = WasmMemoryStrictness.PROD_STRICT,
        memoryWarmupFrames = warmupFrames,
        leakConsecutiveGrowthFrames = leakFrames,
    )

    // ---- Linear memory ceiling & leak detector ----

    @Test
    fun constantsMatchAuraComputePuckPolicy() {
        assertEquals(65_536L, WasmExecutionGuard.PAGE_SIZE_BYTES)
        assertEquals(128, WasmExecutionGuard.DEFAULT_MAX_PAGES)
        assertEquals(512, WasmExecutionGuard.MAX_HARD_CAP_PAGES)
    }

    @Test
    fun defaultSnapshotExposesMemoryCeilings() {
        val guard = WasmExecutionGuard()
        val snap = guard.snapshot()
        assertEquals(128, snap.maxMemoryPages)
        assertEquals(512, snap.hardCapMemoryPages)
        assertEquals(8L * 1024L * 1024L, snap.memoryCeilingBytes)
        assertEquals(32L * 1024L * 1024L, snap.hardCapBytes)
        assertEquals(0, snap.initialMemoryPages)
        assertEquals(0, snap.currentMemoryPages)
        assertEquals(0L, snap.currentMemoryBytes)
        assertFalse(snap.terminated)
        assertTrue(snap.violations.isEmpty())
    }

    @Test
    fun recordModuleLoadedTracksInitialWarmupAndCurrentPages() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 10))
        val snap = guard.recordModuleLoaded(16)
        assertTrue(snap.moduleLoaded)
        assertEquals(16, snap.initialMemoryPages)
        assertEquals(16, snap.warmupMemoryPages)
        assertEquals(16, snap.currentMemoryPages)
        assertEquals(16, snap.peakMemoryPages)
        assertEquals(16L * 65_536L, snap.currentMemoryBytes)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP).not())
    }

    @Test
    fun moduleLoadedAboveSoftCeilingViolatesAndTerminates() {
        val guard = WasmExecutionGuard(WasmGuardConfig(maxPages = 64, hardCapPages = 512))
        val snap = guard.recordModuleLoaded(65)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_LIMIT_EXCEEDED))
        assertTrue(snap.terminated)
        assertTrue(guard.shouldTerminate())
        assertEquals(WasmViolation.MEMORY_LIMIT_EXCEEDED, guard.terminationReasons().single())
    }

    @Test
    fun moduleLoadedAboveHardCapViolatesAndTerminates() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordModuleLoaded(513)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED))
        assertTrue(snap.terminated)
        assertTrue(guard.shouldTerminate())
    }

    @Test
    fun memoryGrowthDuringWarmupIsAllowedInProdAndUpdatesWarmupBaseline() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 10))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 16)
        assertEquals(10, snap.initialMemoryPages)
        assertEquals(16, snap.warmupMemoryPages)
        assertEquals(16, snap.currentMemoryPages)
        assertFalse(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun memoryGrowthAfterWarmupFlagsViolationAndTerminatesInProd() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 2))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 10)
        guard.recordFrameExecution(1_000L, memoryPages = 11)
        assertFalse(guard.shouldTerminate())
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 12)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertTrue(guard.shouldTerminate())
        assertEquals(11, snap.warmupMemoryPages)
        assertEquals(12, snap.currentMemoryPages)
    }

    @Test
    fun memoryGrowthAfterWarmupIsPermittedInDev() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 10))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 14)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 14)
        assertFalse(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertFalse(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
        assertFalse(guard.shouldTerminate())
        assertEquals(14, snap.currentMemoryPages)
        assertEquals(1L, snap.leakGrowthEvents)
    }

    @Test
    fun warmupBoundaryIsRespectedExactly() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 2))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 11) // frame 1: warmup
        guard.recordFrameExecution(1_000L, memoryPages = 12) // frame 2: warmup (inclusive)
        assertFalse(guard.shouldTerminate())
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 13) // frame 3: post-warmup
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertEquals(12, snap.warmupMemoryPages)
    }

    @Test
    fun steadyPageCreepFlagsMemoryLeakInDev() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 3))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 11)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        assertFalse(guard.shouldTerminate())
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 13)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
        assertEquals(3, snap.pageGrowthFrames)
        assertTrue(guard.shouldTerminate())
        assertTrue(WasmViolation.MEMORY_LEAK_DETECTED in guard.terminationReasons())
    }

    @Test
    fun steadyPageCreepFlagsMemoryLeakInProdToo() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 0, leakFrames = 3))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 11)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 13)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
    }

    @Test
    fun nonConsecutiveGrowthDoesNotTriggerLeakButIsCounted() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 3))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 11)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        guard.recordFrameExecution(1_000L, memoryPages = 13)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 14)
        assertEquals(2, snap.pageGrowthFrames)
        assertFalse(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
        assertFalse(guard.shouldTerminate())
        assertEquals(4L, snap.leakGrowthEvents)
    }

    @Test
    fun shrinkingMemoryResetsGrowthStreak() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 3))
        guard.recordModuleLoaded(10)
        guard.recordFrameExecution(1_000L, memoryPages = 11)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        val shrunk = guard.recordFrameExecution(1_000L, memoryPages = 11)
        assertEquals(0, shrunk.pageGrowthFrames)
        guard.recordFrameExecution(1_000L, memoryPages = 12)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 13)
        assertEquals(2, snap.pageGrowthFrames)
        assertFalse(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
    }

    @Test
    fun exceedingSoftCeilingMidRunFlagsMemoryLimitExceeded() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 10, maxPages = 16))
        guard.recordModuleLoaded(16)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 17)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_LIMIT_EXCEEDED))
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED).not())
        assertTrue(guard.shouldTerminate())
        assertEquals(17, snap.currentMemoryPages)
        assertEquals(17L * 65_536L, snap.currentMemoryBytes)
    }

    @Test
    fun exceedingHardCapMidRunFlagsHardLimitExceeded() {
        val guard = WasmExecutionGuard(devConfig(warmupFrames = 0, leakFrames = 10, maxPages = 20, hardCapPages = 20))
        guard.recordModuleLoaded(20)
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 21)
        assertTrue(snap.hasViolation(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED))
        assertTrue(guard.shouldTerminate())
        assertTrue(WasmViolation.MEMORY_HARD_LIMIT_EXCEEDED in guard.terminationReasons())
    }

    @Test
    fun memoryUtilizationAndHeadroomAreComputed() {
        val guard = WasmExecutionGuard(WasmGuardConfig(maxPages = 100, hardCapPages = 512))
        val snap = guard.recordModuleLoaded(25)
        assertEquals(0.25f, snap.memoryUtilization, 0.0001f)
        assertEquals(75, snap.memoryHeadroomPages)
        assertEquals(25L * 65_536L, snap.currentMemoryBytes)
    }

    @Test
    fun recordMemoryPagesBeforeLoadInitializesBaseline() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 0))
        val snap = guard.recordMemoryPages(8)
        assertTrue(snap.moduleLoaded)
        assertEquals(8, snap.initialMemoryPages)
        assertEquals(8, snap.currentMemoryPages)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun frameExecutionMemoryObservationCountsWarmupFrames() {
        val guard = WasmExecutionGuard(prodConfig(warmupFrames = 1))
        val snap = guard.recordFrameExecution(1_000L, memoryPages = 5)
        assertEquals(5, snap.initialMemoryPages)
        assertEquals(5, snap.warmupMemoryPages)
        guard.recordFrameExecution(1_000L, memoryPages = 6) // post-warmup growth by 1
        assertTrue(guard.shouldTerminate())
        assertTrue(guard.snapshot().hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
    }

    @Test
    fun resetClearsMemoryViolationsAndTermination() {
        val guard = WasmExecutionGuard()
        guard.recordModuleLoaded(600)
        assertTrue(guard.shouldTerminate())
        guard.reset()
        val snap = guard.snapshot()
        assertFalse(guard.shouldTerminate())
        assertTrue(snap.violations.isEmpty())
        assertTrue(guard.terminationReasons().isEmpty())
        assertEquals(0, snap.currentMemoryPages)
        assertEquals(0, snap.initialMemoryPages)
        assertEquals(0L, snap.frameIndex)
    }

    @Test
    fun negativeMemoryPagesAreRejected() {
        val guard = WasmExecutionGuard()
        assertThrows(IllegalArgumentException::class.java) { guard.recordModuleLoaded(-1) }
        assertThrows(IllegalArgumentException::class.java) { guard.recordMemoryPages(-1) }
        assertThrows(IllegalArgumentException::class.java) {
            guard.recordFrameExecution(1_000L, memoryPages = -2)
        }
    }

    @Test
    fun configFactoriesSelectDevAndProdStrictness() {
        val prod = WasmGuardConfig.production(90)
        assertTrue(prod.strictNoGrowthAfterWarmup)
        assertEquals(90, prod.targetRefreshHz)
        val dev = WasmGuardConfig.development(72)
        assertFalse(dev.strictNoGrowthAfterWarmup)
        assertEquals(72, dev.targetRefreshHz)
        assertFalse(WasmGuardConfig.forEnvironment(true).strictNoGrowthAfterWarmup)
        assertTrue(WasmGuardConfig.forEnvironment(false).strictNoGrowthAfterWarmup)
    }

    @Test
    fun invalidMemoryConfigurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(maxPages = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(maxPages = 200, hardCapPages = 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(hardCapPages = 513)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(memoryWarmupFrames = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(leakConsecutiveGrowthFrames = 0)
        }
    }

    // ---- Instruction fuel budgeter ----

    @Test
    fun baseFuelMatchesRefreshTiers() {
        assertEquals(4_000_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(120))
        assertEquals(5_500_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(90))
        assertEquals(7_000_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(72))
    }

    @Test
    fun refreshRateNormalizationSnapsToSupportedTiers() {
        assertEquals(120, WasmExecutionGuard.normalizeRefreshRate(120))
        assertEquals(90, WasmExecutionGuard.normalizeRefreshRate(90))
        assertEquals(72, WasmExecutionGuard.normalizeRefreshRate(72))
        assertEquals(120, WasmExecutionGuard.normalizeRefreshRate(115))
        assertEquals(90, WasmExecutionGuard.normalizeRefreshRate(105))
        assertEquals(72, WasmExecutionGuard.normalizeRefreshRate(80))
        assertEquals(72, WasmExecutionGuard.normalizeRefreshRate(30))
        assertEquals(120, WasmExecutionGuard.normalizeRefreshRate(144))
    }

    @Test
    fun fuelAllowanceReservesDefaultTenPercentHeadroom() {
        val guard = WasmExecutionGuard()
        val snap = guard.snapshot()
        assertEquals(4_000_000L, snap.baseFuelAllowance)
        assertEquals(3_600_000L, snap.effectiveFuelAllowance)
        assertEquals(3_600_000L, guard.effectiveFuelAllowance())
    }

    @Test
    fun zeroHeadroomYieldsExactBaseAllowance() {
        val guard = WasmExecutionGuard(WasmGuardConfig(fuelSafetyHeadroomFraction = 0f))
        assertEquals(4_000_000L, guard.snapshot().effectiveFuelAllowance)
        assertEquals(4_000_000L, WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.NOMINAL, 0f))
    }

    @Test
    fun thermalPressureGraduallyReducesFuel() {
        val nominal = WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.NOMINAL, 0.10f)
        val warm = WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.WARM, 0.10f)
        val hot = WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.HOT, 0.10f)
        val critical = WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.CRITICAL, 0.10f)
        assertEquals(3_600_000L, nominal)
        assertEquals(3_060_000L, warm)
        assertEquals(2_340_000L, hot)
        assertEquals(1_440_000L, critical)
        assertTrue(critical < hot && hot < warm && warm < nominal)
    }

    @Test
    fun updateThermalPressureChangesSnapshotAllowanceAndScale() {
        val guard = WasmExecutionGuard()
        guard.updateThermalPressure(WasmThermalPressure.HOT)
        val snap = guard.snapshot()
        assertEquals(WasmThermalPressure.HOT, snap.thermalPressure)
        assertEquals(0.65f, snap.thermalFuelScale, 0.0001f)
        assertEquals(2_340_000L, snap.effectiveFuelAllowance)
    }

    @Test
    fun thermalPressureCanBePassedPerFrame() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(1_000L, fuelConsumed = 100L, thermalPressure = WasmThermalPressure.WARM)
        assertEquals(WasmThermalPressure.WARM, snap.thermalPressure)
        assertEquals(3_060_000L, snap.effectiveFuelAllowance)
        assertEquals(100L, snap.fuelConsumedLast)
        assertEquals(3_059_900L, snap.fuelRemaining)
    }

    @Test
    fun consumingWithinAllowanceIsClean() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(1_000L, fuelConsumed = 3_600_000L)
        assertFalse(snap.hasViolation(WasmViolation.FUEL_EXHAUSTED))
        assertEquals(0L, snap.fuelRemaining)
        assertEquals(0, snap.consecutiveFuelExhaustions)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun singleFuelExhaustionFlagsViolationWithoutImmediateTermination() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(1_000L, fuelConsumed = 3_600_001L)
        assertTrue(snap.hasViolation(WasmViolation.FUEL_EXHAUSTED))
        assertFalse(snap.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(1, snap.consecutiveFuelExhaustions)
        assertEquals(0L, snap.fuelRemaining)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun consecutiveFuelExhaustionResetsAfterCleanFrame() {
        val guard = WasmExecutionGuard()
        guard.recordFrameExecution(1_000L, fuelConsumed = 3_700_000L)
        guard.recordFrameExecution(1_000L, fuelConsumed = 3_700_000L)
        guard.recordFrameExecution(1_000L, fuelConsumed = 1_000L)
        val snap = guard.recordFrameExecution(1_000L, fuelConsumed = 3_700_000L)
        assertEquals(1, snap.consecutiveFuelExhaustions)
        assertFalse(snap.hasViolation(WasmViolation.FUEL_STARVATION))
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun sustainedFuelExhaustionTriggersStarvationAndTermination() {
        val guard = WasmExecutionGuard()
        guard.recordFrameExecution(1_000L, fuelConsumed = 4_000_000L)
        guard.recordFrameExecution(1_000L, fuelConsumed = 4_000_000L)
        assertFalse(guard.shouldTerminate())
        val snap = guard.recordFrameExecution(1_000L, fuelConsumed = 4_000_000L)
        assertTrue(snap.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(3, snap.consecutiveFuelExhaustions)
        assertTrue(guard.shouldTerminate())
        assertTrue(WasmViolation.FUEL_STARVATION in guard.terminationReasons())
    }

    @Test
    fun stepDownRefreshRaisesFuelAllowanceForSlowerTier() {
        val guard = WasmExecutionGuard()
        repeat(5) { guard.recordFrameExecution(9_000L) }
        val snap = guard.snapshot()
        assertEquals(90, snap.recommendedRefreshHz)
        assertEquals(5_500_000L, snap.baseFuelAllowance)
        assertEquals(4_950_000L, snap.effectiveFuelAllowance)
    }

    @Test
    fun seventyTwoHzAllowsMoreFuelThanNinetyAndOneTwenty() {
        assertEquals(7_000_000L, WasmExecutionGuard.fuelAllowanceFor(72, WasmThermalPressure.NOMINAL, 0f))
        assertEquals(5_500_000L, WasmExecutionGuard.fuelAllowanceFor(90, WasmThermalPressure.NOMINAL, 0f))
        assertEquals(4_000_000L, WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.NOMINAL, 0f))
    }

    @Test
    fun invalidFuelConfigurationAndArgumentsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(fuelSafetyHeadroomFraction = 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(fuelSafetyHeadroomFraction = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(maxConsecutiveFuelExhaustions = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmExecutionGuard.fuelAllowanceFor(120, WasmThermalPressure.NOMINAL, 0.75f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(targetRefreshHz = 0)
        }
    }

    // ---- 120 Hz frame-time watchdog ----

    @Test
    fun frameBudgetAt120HzIs8333Micros() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(1_000L)
        assertEquals(1_000_000.0 / 120.0, snap.frameBudgetMicros, 0.001)
        assertEquals(1_000L, snap.frameLastMicros)
        assertEquals(1, snap.rollingFrameCount)
    }

    @Test
    fun healthyFrameProducesNoViolations() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(4_000L)
        assertTrue(snap.violations.isEmpty())
        assertEquals(0, snap.consecutiveOverrunFrames)
        assertEquals(0L, snap.spikeFrameCount)
        assertEquals(0L, snap.totalOverrunFrames)
        assertFalse(guard.shouldTerminate())
        assertEquals(4_000f / (1_000_000f / 120f), snap.frameUtilization, 0.0001f)
    }

    @Test
    fun zeroMicrosFrameIsAcceptedAndNegativeRejected() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(0L)
        assertEquals(0L, snap.frameLastMicros)
        assertFalse(snap.terminated)
        assertThrows(IllegalArgumentException::class.java) { guard.recordFrameExecution(-1L) }
        assertThrows(IllegalArgumentException::class.java) {
            guard.recordFrameExecution(1_000L, fuelConsumed = -5L)
        }
    }

    @Test
    fun frameAboveHalfBudgetButWithinBudgetIsSpikeOnly() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(5_000L)
        assertTrue(snap.hasViolation(WasmViolation.FRAME_SPIKE))
        assertFalse(snap.hasViolation(WasmViolation.FRAME_OVERRUN))
        assertEquals(1L, snap.spikeFrameCount)
        assertEquals(0L, snap.totalOverrunFrames)
        assertEquals(0, snap.consecutiveOverrunFrames)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun exactlyHalfBudgetDoesNotFlagSpike() {
        val guard = WasmExecutionGuard(WasmGuardConfig(targetRefreshHz = 120, spikeFraction = 0.5))
        val half = 4_166L // < 4166.6667 = 50% of 8333.333
        val snap = guard.recordFrameExecution(half)
        assertFalse(snap.hasViolation(WasmViolation.FRAME_SPIKE))
        assertFalse(snap.hasViolation(WasmViolation.FRAME_OVERRUN))
        assertFalse(snap.terminated)
    }

    @Test
    fun singleOverrunFlagsFrameOverrun() {
        val guard = WasmExecutionGuard()
        val snap = guard.recordFrameExecution(9_000L)
        assertTrue(snap.hasViolation(WasmViolation.FRAME_OVERRUN))
        assertEquals(1L, snap.totalOverrunFrames)
        assertEquals(1, snap.consecutiveOverrunFrames)
        assertFalse(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun fourConsecutiveOverrunsDoNotTriggerSustainedOverrun() {
        val guard = WasmExecutionGuard()
        repeat(4) { guard.recordFrameExecution(9_000L) }
        val snap = guard.snapshot()
        assertEquals(4, snap.consecutiveOverrunFrames)
        assertFalse(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
        assertEquals(120, snap.recommendedRefreshHz)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun cleanFrameResetsConsecutiveOverrunCounter() {
        val guard = WasmExecutionGuard()
        repeat(4) { guard.recordFrameExecution(9_000L) }
        guard.recordFrameExecution(2_000L)
        val snap = guard.snapshot()
        assertEquals(0, snap.consecutiveOverrunFrames)
        assertFalse(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
    }

    @Test
    fun fiveConsecutiveOverrunsStepDownFrom120To90() {
        val guard = WasmExecutionGuard()
        repeat(4) { guard.recordFrameExecution(9_000L) }
        val snap = guard.recordFrameExecution(9_000L)
        assertTrue(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
        assertTrue(snap.hasViolation(WasmViolation.REFRESH_STEP_DOWN_RECOMMENDED))
        assertEquals(90, snap.recommendedRefreshHz)
        assertEquals(1, snap.refreshStepDowns)
        assertEquals(0, snap.consecutiveOverrunFrames)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun sustainedOverrunStepsDownFrom90To72() {
        val guard = WasmExecutionGuard()
        repeat(5) { guard.recordFrameExecution(9_000L) }
        assertEquals(90, guard.snapshot().recommendedRefreshHz)
        repeat(5) { guard.recordFrameExecution(12_000L) }
        val snap = guard.snapshot()
        assertEquals(72, snap.recommendedRefreshHz)
        assertEquals(2, snap.refreshStepDowns)
        assertEquals(10L, snap.totalOverrunFrames)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun sustainedOverrunAt72HzTerminates() {
        val guard = WasmExecutionGuard()
        repeat(5) { guard.recordFrameExecution(9_000L) }
        repeat(5) { guard.recordFrameExecution(12_000L) }
        assertFalse(guard.shouldTerminate())
        repeat(4) { guard.recordFrameExecution(15_000L) }
        assertFalse(guard.shouldTerminate())
        val snap = guard.recordFrameExecution(15_000L)
        assertTrue(snap.terminated)
        assertTrue(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
        assertTrue(guard.shouldTerminate())
        assertEquals(72, snap.recommendedRefreshHz)
        assertTrue(WasmViolation.SUSTAINED_OVERRUN in guard.terminationReasons())
    }

    @Test
    fun floorSustainedOverrunCanBeConfiguredNonTerminating() {
        val guard = WasmExecutionGuard(
            WasmGuardConfig(targetRefreshHz = 72, terminateOnFloorSustainedOverrun = false),
        )
        repeat(6) { guard.recordFrameExecution(15_000L) }
        val snap = guard.snapshot()
        assertTrue(snap.hasViolation(WasmViolation.SUSTAINED_OVERRUN))
        assertEquals(72, snap.recommendedRefreshHz)
        assertEquals(0, snap.refreshStepDowns)
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun startingAt90HzStepsDownTo72ThenTerminates() {
        val guard = WasmExecutionGuard(WasmGuardConfig(targetRefreshHz = 90))
        assertEquals(5_500_000L, guard.snapshot().baseFuelAllowance)
        repeat(5) { guard.recordFrameExecution(12_000L) }
        assertEquals(72, guard.snapshot().recommendedRefreshHz)
        assertEquals(1, guard.snapshot().refreshStepDowns)
        assertFalse(guard.shouldTerminate())
        repeat(5) { guard.recordFrameExecution(15_000L) }
        assertTrue(guard.shouldTerminate())
    }

    @Test
    fun startingAt72HzTerminatesAfterSustainedOverrunWithoutStepDown() {
        val guard = WasmExecutionGuard(WasmGuardConfig(targetRefreshHz = 72))
        repeat(4) { guard.recordFrameExecution(15_000L) }
        assertFalse(guard.shouldTerminate())
        repeat(1) { guard.recordFrameExecution(15_000L) }
        assertTrue(guard.shouldTerminate())
        assertEquals(0, guard.snapshot().refreshStepDowns)
    }

    @Test
    fun stepDownUsesNewFrameBudgetOnFollowingFrames() {
        val guard = WasmExecutionGuard()
        repeat(5) { guard.recordFrameExecution(9_000L) }
        val stepped = guard.snapshot()
        assertEquals(1_000_000.0 / 120.0, stepped.frameBudgetMicros, 0.001)
        val next = guard.recordFrameExecution(10_000L)
        assertEquals(1_000_000.0 / 90.0, next.frameBudgetMicros, 0.001)
        assertEquals(0, next.consecutiveOverrunFrames)
    }

    @Test
    fun rollingWindowTracksAverageP95AndMax() {
        val guard = WasmExecutionGuard(WasmGuardConfig(rollingWindowFrames = 4))
        guard.recordFrameExecution(1_000L)
        guard.recordFrameExecution(2_000L)
        guard.recordFrameExecution(3_000L)
        val snap = guard.recordFrameExecution(4_000L)
        assertEquals(4, snap.rollingFrameCount)
        assertEquals(2_500.0, snap.rollingAvgMicros, 0.001)
        assertEquals(4_000.0, snap.rollingP95Micros, 0.001)
        assertEquals(4_000L, snap.rollingMaxMicros)
    }

    @Test
    fun rollingWindowIsBoundedAndDropsOldestSamples() {
        val guard = WasmExecutionGuard(WasmGuardConfig(rollingWindowFrames = 3))
        guard.recordFrameExecution(1_000L)
        guard.recordFrameExecution(2_000L)
        guard.recordFrameExecution(3_000L)
        val snap = guard.recordFrameExecution(4_000L)
        assertEquals(3, snap.rollingFrameCount)
        assertEquals(3_000.0, snap.rollingAvgMicros, 0.001)
        assertEquals(4_000.0, snap.rollingP95Micros, 0.001)
        assertEquals(4_000L, snap.rollingMaxMicros)
    }

    @Test
    fun rollingP95NearestRankIsComputedCorrectly() {
        val guard = WasmExecutionGuard(WasmGuardConfig(rollingWindowFrames = 20))
        for (i in 1..20) {
            guard.recordFrameExecution((i * 100).toLong())
        }
        val snap = guard.snapshot()
        assertEquals(20, snap.rollingFrameCount)
        assertEquals(1_050.0, snap.rollingAvgMicros, 0.001)
        assertEquals(1_900.0, snap.rollingP95Micros, 0.001)
        assertEquals(2_000L, snap.rollingMaxMicros)
    }

    @Test
    fun spikeCountAccumulatesAcrossFrames() {
        val guard = WasmExecutionGuard(WasmGuardConfig(rollingWindowFrames = 10))
        guard.recordFrameExecution(5_000L)
        guard.recordFrameExecution(2_000L)
        guard.recordFrameExecution(6_000L)
        val snap = guard.recordFrameExecution(1_000L)
        assertEquals(2L, snap.spikeFrameCount)
        assertTrue(snap.hasViolation(WasmViolation.FRAME_SPIKE))
    }

    @Test
    fun resetClearsWatchdogStateAndRestoresTargetRefresh() {
        val guard = WasmExecutionGuard()
        repeat(5) { guard.recordFrameExecution(9_000L) }
        guard.updateThermalPressure(WasmThermalPressure.HOT)
        assertEquals(90, guard.snapshot().recommendedRefreshHz)
        guard.reset()
        val snap = guard.snapshot()
        assertEquals(120, snap.recommendedRefreshHz)
        assertEquals(120, snap.targetRefreshHz)
        assertEquals(0, snap.rollingFrameCount)
        assertEquals(0L, snap.frameIndex)
        assertEquals(0, snap.refreshStepDowns)
        assertEquals(WasmThermalPressure.NOMINAL, snap.thermalPressure)
        assertTrue(snap.violations.isEmpty())
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun invalidWatchdogConfigurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(sustainedOverrunFrames = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(spikeFraction = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(spikeFraction = 1.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WasmGuardConfig(rollingWindowFrames = 0)
        }
    }

    // ---- Capability sandbox ----

    @Test
    fun standardPolicyClassifiesAndAllowsAllSafeCapabilities() {
        val policy = WasmCapabilityPolicy.standard()
        assertEquals(WasmCapability.CLOCK, policy.classifyImport("env.clock_time_get"))
        assertEquals(WasmCapability.HAND_TRACKING, policy.classifyImport("xr.hand_tracking"))
        assertEquals(WasmCapability.AUDIO_EVENTS, policy.classifyImport("env.audio_emit"))
        assertEquals(WasmCapability.PERSISTENT_KV, policy.classifyImport("env.kv_get"))
        assertTrue(policy.isImportAllowed("env.clock_time_get"))
        assertTrue(policy.isImportAllowed("xr.hand_tracking"))
        assertTrue(policy.isImportAllowed("env.audio_emit"))
        assertTrue(policy.isImportAllowed("env.kv_get"))
    }

    @Test
    fun networkImportsAreAlwaysClassifiedAsNetworkDenied() {
        val policy = WasmCapabilityPolicy.standard()
        val names = listOf(
            "env.network_connect",
            "wasi_snapshot_preview1.sock_accept",
            "env.http_get",
            "env.tcp_send",
            "net.open",
            "https://example.com/x",
        )
        for (name in names) {
            assertEquals("expected NETWORK_DENIED for $name", WasmCapability.NETWORK_DENIED, policy.classifyImport(name))
            assertFalse(policy.isImportAllowed(name))
        }
    }

    @Test
    fun clockOnlyPolicyDeniesOtherCapabilities() {
        val policy = WasmCapabilityPolicy.clockOnly()
        assertTrue(policy.isImportAllowed("env.clock_time_get"))
        assertFalse(policy.isImportAllowed("xr.hand_tracking"))
        assertFalse(policy.isImportAllowed("env.audio_emit"))
        assertFalse(policy.isImportAllowed("env.kv_get"))
    }

    @Test
    fun pureComputePolicyDeniesEveryHostImport() {
        val policy = WasmCapabilityPolicy.pureCompute()
        assertFalse(policy.isImportAllowed("env.clock_time_get"))
        assertFalse(policy.isImportAllowed("xr.hand_tracking"))
        assertFalse(policy.isImportAllowed("env.audio_emit"))
        assertFalse(policy.isImportAllowed("env.kv_get"))
        assertTrue(policy.allowedCapabilities.isEmpty())
    }

    @Test
    fun networkDeniedCapabilityCannotBeGrantedByPolicy() {
        assertThrows(IllegalArgumentException::class.java) {
            WasmCapabilityPolicy(setOf(WasmCapability.CLOCK, WasmCapability.NETWORK_DENIED))
        }
        val policy = WasmCapabilityPolicy.standard()
        assertFalse(policy.isGranted(WasmCapability.NETWORK_DENIED))
    }

    @Test
    fun validatingValidImportTableAcceptsModule() {
        val guard = WasmExecutionGuard()
        val validation = guard.validateImportTable(
            listOf("env.clock_time_get", "xr.hand_tracking", "env.audio_emit", "env.kv_get"),
        )
        assertTrue(validation.accepted)
        assertEquals(4, validation.allowedImports.size)
        assertTrue(validation.deniedImports.isEmpty())
        assertFalse(validation.networkAccessRequested)
        assertEquals(
            setOf(
                WasmCapability.CLOCK,
                WasmCapability.HAND_TRACKING,
                WasmCapability.AUDIO_EVENTS,
                WasmCapability.PERSISTENT_KV,
            ),
            validation.grantedCapabilities,
        )
        assertTrue(validation.isImportAllowed("xr.hand_tracking"))
        assertTrue(validation.hasCapability(WasmCapability.AUDIO_EVENTS))
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun validatingEmptyImportTableAcceptsModule() {
        val guard = WasmExecutionGuard()
        val validation = guard.validateImportTable(emptyList())
        assertTrue(validation.accepted)
        assertTrue(validation.allowedImports.isEmpty())
        assertTrue(validation.grantedCapabilities.isEmpty())
        assertFalse(guard.shouldTerminate())
    }

    @Test
    fun unknownImportsAreDeniedDefault() {
        val policy = WasmCapabilityPolicy.standard()
        assertNotNull(policy)
        for (name in listOf("env.memory", "env.random_get", "env.abort", "wasi_snapshot_preview1.fd_write", " ")) {
            assertFalse("expected denial for $name", policy.isImportAllowed(name))
        }
    }

    @Test
    fun networkImportInTableRejectsAndTerminatesModule() {
        val guard = WasmExecutionGuard()
        val validation = guard.validateImportTable(
            listOf("env.clock_time_get", "wasi_snapshot_preview1.sock_accept"),
        )
        assertFalse(validation.accepted)
        assertTrue(validation.networkAccessRequested)
        assertEquals(listOf("env.clock_time_get"), validation.allowedImports)
        assertEquals(listOf("wasi_snapshot_preview1.sock_accept"), validation.deniedImports)
        assertTrue(guard.shouldTerminate())
        val snap = guard.snapshot()
        assertTrue(snap.hasViolation(WasmViolation.NETWORK_ACCESS_DENIED))
        assertTrue(snap.hasViolation(WasmViolation.DISALLOWED_IMPORT))
        assertEquals(listOf("wasi_snapshot_preview1.sock_accept"), snap.deniedImports)
        assertTrue(WasmViolation.NETWORK_ACCESS_DENIED in guard.terminationReasons())
    }

    @Test
    fun disallowedNonNetworkImportRejectsAndTerminatesModule() {
        val guard = WasmExecutionGuard(WasmGuardConfig(), WasmCapabilityPolicy.clockOnly())
        val validation = guard.validateImportTable(listOf("env.kv_get"))
        assertFalse(validation.accepted)
        assertFalse(validation.networkAccessRequested)
        assertEquals(listOf("env.kv_get"), validation.deniedImports)
        assertTrue(guard.shouldTerminate())
        assertTrue(guard.snapshot().hasViolation(WasmViolation.DISALLOWED_IMPORT))
        assertFalse(guard.snapshot().hasViolation(WasmViolation.NETWORK_ACCESS_DENIED))
    }

    @Test
    fun deniedImportsAccumulateInSnapshot() {
        val guard = WasmExecutionGuard()
        guard.validateImportTable(listOf("env.random_get"))
        guard.validateImportTable(listOf("env.memory"))
        assertEquals(listOf("env.random_get", "env.memory"), guard.snapshot().deniedImports)
    }

    @Test
    fun resetClearsImportViolationsAndTermination() {
        val guard = WasmExecutionGuard()
        guard.validateImportTable(listOf("env.network_connect"))
        assertTrue(guard.shouldTerminate())
        guard.reset()
        assertFalse(guard.shouldTerminate())
        assertTrue(guard.snapshot().deniedImports.isEmpty())
        assertTrue(guard.snapshot().violations.isEmpty())
    }

    @Test
    fun shouldTerminateIsFalseBeforeAnyViolation() {
        val guard = WasmExecutionGuard()
        assertFalse(guard.shouldTerminate())
        assertTrue(guard.terminationReasons().isEmpty())
        assertEquals(120, guard.activeRefreshHz)
    }
}

package com.bloodaura.bloodxr.hardening

import com.bloodaura.bloodxr.abi.BxrAbi
import com.bloodaura.bloodxr.abi.BxrAbiFrameBuffers
import com.bloodaura.bloodxr.abi.BxrAbiFrameValidator
import com.bloodaura.bloodxr.abi.BxrAbiViolation
import com.bloodaura.bloodxr.abi.BxrFrameLimits
import com.bloodaura.bloodxr.catalog.BloodXrWorldCatalog
import com.bloodaura.bloodxr.dev.BloodXrHotReloadClient
import com.bloodaura.bloodxr.dev.BloodXrWorldLoader
import com.bloodaura.bloodxr.dev.HotReloadClientConfig
import com.bloodaura.bloodxr.dev.HotReloadCrypto
import com.bloodaura.bloodxr.dev.HotReloadErrorCodes
import com.bloodaura.bloodxr.dev.HotReloadErrorStage
import com.bloodaura.bloodxr.dev.HotReloadFrameSink
import com.bloodaura.bloodxr.dev.HotReloadMessage
import com.bloodaura.bloodxr.dev.HotReloadProtocol
import com.bloodaura.bloodxr.dev.HotReloadState
import com.bloodaura.bloodxr.dev.WorldBootOutcome
import com.bloodaura.bloodxr.materials.AdditiveMaterialCompiler
import com.bloodaura.bloodxr.materials.AdditiveMaterialPreset
import com.bloodaura.bloodxr.materials.RgbColor
import com.bloodaura.bloodxr.perf.AURA_LOD_PIXELS_PER_DEGREE
import com.bloodaura.bloodxr.perf.BxrBlendMode
import com.bloodaura.bloodxr.perf.BxrSortKey
import com.bloodaura.bloodxr.perf.LodCamera
import com.bloodaura.bloodxr.perf.LodObject
import com.bloodaura.bloodxr.perf.LodTier
import com.bloodaura.bloodxr.perf.LodVec3
import com.bloodaura.bloodxr.perf.MeshBatchScheduler
import com.bloodaura.bloodxr.perf.SpatialLodController
import com.bloodaura.bloodxr.perf.ThermalLodTier
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeAbi
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeBackend
import com.bloodaura.bloodxr.runtime.BloodXrSupervisorConfig
import com.bloodaura.bloodxr.runtime.BloodXrWorldSupervisor
import com.bloodaura.bloodxr.runtime.WasmExecutionGuard
import com.bloodaura.bloodxr.runtime.WasmGuardConfig
import com.bloodaura.bloodxr.runtime.WasmMemoryStrictness
import com.bloodaura.bloodxr.runtime.WasmThermalPressure
import com.bloodaura.bloodxr.runtime.WasmViolation
import com.bloodaura.bloodxr.runtime.WorldFaultReason
import com.bloodaura.bloodxr.runtime.WorldLifecycleState
import com.bloodaura.bloodxr.runtime.WorldStateSnapshot
import com.bloodaura.bloodxr.vulkan.CompositorLayer
import com.bloodaura.bloodxr.vulkan.CompositorLayerPose
import com.bloodaura.bloodxr.vulkan.CompositorLayerType
import com.bloodaura.bloodxr.vulkan.CompositorRequest
import com.bloodaura.bloodxr.vulkan.MAX_LAYERS
import com.bloodaura.bloodxr.vulkan.OpenXrLayerComposer
import com.bloodaura.bloodxr.vulkan.VulkanStaging
import com.bloodaura.bloodxr.vulkan.VulkanStagingTracker
import kotlin.math.round
import kotlin.math.tan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrRuntimeHardeningTest {

    // =========================================================================
    // Shared test fixtures
    // =========================================================================

    private fun writeAbiInstance(
        frame: BxrAbiFrameBuffers,
        index: Int,
        px: Float = 0f,
        py: Float = 0f,
        pz: Float = 0f,
        colorBits: Int = 0xFF3B5CFF.toInt(),
        qx: Float = 0f,
        qy: Float = 0f,
        qz: Float = 0f,
        qw: Float = 1f,
        sx: Float = 1f,
        sy: Float = 1f,
        sz: Float = 1f,
        param: Float = 0.5f,
    ) {
        val base = index * BxrAbi.INSTANCE_STRIDE
        frame.inst[base + BxrAbi.INST_POS] = px
        frame.inst[base + BxrAbi.INST_POS + 1] = py
        frame.inst[base + BxrAbi.INST_POS + 2] = pz
        frame.inst[base + BxrAbi.INST_COLOR] = Float.fromBits(colorBits)
        frame.inst[base + BxrAbi.INST_ROT] = qx
        frame.inst[base + BxrAbi.INST_ROT + 1] = qy
        frame.inst[base + BxrAbi.INST_ROT + 2] = qz
        frame.inst[base + BxrAbi.INST_ROT + 3] = qw
        frame.inst[base + BxrAbi.INST_SCALE] = sx
        frame.inst[base + BxrAbi.INST_SCALE + 1] = sy
        frame.inst[base + BxrAbi.INST_SCALE + 2] = sz
        frame.inst[base + BxrAbi.INST_PARAM] = param
    }

    private fun validAbiFrame(limits: BxrFrameLimits): BxrAbiFrameBuffers =
        BxrAbiFrameBuffers.allocate(limits).also { frame ->
            frame.out[BxrAbi.OUT_INSTANCES] = 1
            frame.out[BxrAbi.OUT_DRAWS] = 1
            writeAbiInstance(frame, 0)
            frame.draws[BxrAbi.DRAW_FIRST] = 0
            frame.draws[BxrAbi.DRAW_COUNT] = 1
        }

    private fun corruptAbiFrame(limits: BxrFrameLimits): BxrAbiFrameBuffers =
        BxrAbiFrameBuffers.allocate(limits).also { frame ->
            frame.out[BxrAbi.OUT_DRAWS] = limits.maxDraws + 97
        }

    // =========================================================================
    // 1. BxrAbiFrameValidator hardening
    // =========================================================================

    @Test
    fun abiValidator_sanitizesNaNAndInfMatricesAndPreservesPackedColorBits() {
        val limits = BxrFrameLimits(maxInstances = 8, maxDraws = 4, maxEvents = 2)
        val validator = BxrAbiFrameValidator(
            limits = limits,
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
            quarantineThreshold = 5,
        )
        val frame = BxrAbiFrameBuffers.allocate(limits)
        frame.out[BxrAbi.OUT_INSTANCES] = 4
        frame.out[BxrAbi.OUT_DRAWS] = 1
        frame.out[BxrAbi.OUT_EVENTS] = 0

        // Instance 0: clean, but color word 0xffffffff has NaN float bit pattern.
        writeAbiInstance(frame, 0, colorBits = 0xFFFFFFFF.toInt())
        // Instance 1: every float lane family poisoned.
        writeAbiInstance(
            frame,
            1,
            px = Float.NaN,
            py = Float.POSITIVE_INFINITY,
            pz = Float.NEGATIVE_INFINITY,
            qx = Float.NaN,
            qy = Float.POSITIVE_INFINITY,
            qz = 0f,
            qw = Float.NaN,
            sx = Float.POSITIVE_INFINITY,
            sy = Float.NEGATIVE_INFINITY,
            sz = Float.NaN,
            param = Float.NaN,
        )
        // Instance 2: zero-length quaternion is invalid even when finite.
        writeAbiInstance(frame, 2, qx = 0f, qy = 0f, qz = 0f, qw = 0f)
        // Instance 3: clean.
        writeAbiInstance(frame, 3)

        frame.draws[BxrAbi.DRAW_FIRST] = 0
        frame.draws[BxrAbi.DRAW_COUNT] = 4

        frame.env[0] = Float.NaN
        frame.env[1] = Float.POSITIVE_INFINITY
        frame.env[3] = Float.NaN
        frame.env[11] = Float.NEGATIVE_INFINITY
        frame.env[50] = Float.NaN

        val result = validator.validateFrame(frame, floatArrayOf(0f, 0f, 0f, 0f))

        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_NON_FINITE))
        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_ROTATION_INVALID))
        assertTrue(result.hasViolation(BxrAbiViolation.ENVIRONMENT_NON_FINITE))
        assertFalse(result.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertEquals(4, result.instanceCount)
        assertEquals(1, result.drawCount)
        assertEquals(0, result.eventCount)
        assertEquals(2, result.sanitizedInstances)
        assertEquals(5, result.sanitizedEnvironmentValues)
        assertFalse(validator.isQuarantined)

        // White packed color (0xffffffff) is not a float lane and must survive untouched.
        assertEquals(
            0xFFFFFFFF.toInt(),
            frame.inst[BxrAbi.INST_COLOR].toRawBits(),
        )

        // Instance 1 fully sanitized.
        val base1 = BxrAbi.INSTANCE_STRIDE
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_POS], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_POS + 1], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_POS + 2], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_ROT], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_ROT + 1], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_ROT + 2], 0f)
        assertEquals(1f, frame.inst[base1 + BxrAbi.INST_ROT + 3], 0f)
        assertEquals(1f, frame.inst[base1 + BxrAbi.INST_SCALE], 0f)
        assertEquals(1f, frame.inst[base1 + BxrAbi.INST_SCALE + 1], 0f)
        assertEquals(1f, frame.inst[base1 + BxrAbi.INST_SCALE + 2], 0f)
        assertEquals(0f, frame.inst[base1 + BxrAbi.INST_PARAM], 0f)

        // Instance 2's zero quaternion was replaced by identity.
        val base2 = 2 * BxrAbi.INSTANCE_STRIDE
        assertEquals(0f, frame.inst[base2 + BxrAbi.INST_ROT], 0f)
        assertEquals(0f, frame.inst[base2 + BxrAbi.INST_ROT + 1], 0f)
        assertEquals(0f, frame.inst[base2 + BxrAbi.INST_ROT + 2], 0f)
        assertEquals(1f, frame.inst[base2 + BxrAbi.INST_ROT + 3], 0f)

        // Environment fallbacks match the ABI contract.
        assertEquals(BxrAbi.environmentFallback(0), frame.env[0], 0f)
        assertEquals(1f, frame.env[1], 0f)
        assertEquals(1f, frame.env[3], 0f)
        assertEquals(52f, frame.env[11], 0f)
        assertEquals(0f, frame.env[50], 0f)

        val revalidated = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits,
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
            clearColor = floatArrayOf(0f, 0f, 0f, 0f),
        )
        assertTrue(revalidated.isClean)
        assertEquals(0, revalidated.sanitizedInstances)
        assertEquals(0, revalidated.sanitizedEnvironmentValues)
    }

    @Test
    fun abiValidator_clampsOutOfRangeDrawAndInstanceCountsAndRanges() {
        val limits = BxrFrameLimits(maxInstances = 4, maxDraws = 3, maxEvents = 2)
        val frame = BxrAbiFrameBuffers.allocate(limits)
        for (index in 0 until 4) writeAbiInstance(frame, index)
        frame.out[BxrAbi.OUT_INSTANCES] = 99
        frame.out[BxrAbi.OUT_DRAWS] = 20
        frame.out[BxrAbi.OUT_EVENTS] = -1

        frame.draws[0 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST] = 2
        frame.draws[0 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT] = 5
        frame.draws[1 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST] = -3
        frame.draws[1 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT] = -2
        frame.draws[2 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST] = 10
        frame.draws[2 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT] = 1

        val validator = BxrAbiFrameValidator(limits = limits, quarantineThreshold = 4)
        val result = validator.validateFrame(frame)

        assertTrue(result.hasViolation(BxrAbiViolation.INSTANCE_COUNT_OUT_OF_BOUNDS))
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_COUNT_OUT_OF_BOUNDS))
        assertTrue(result.hasViolation(BxrAbiViolation.EVENT_COUNT_OUT_OF_BOUNDS))
        assertTrue(result.hasViolation(BxrAbiViolation.DRAW_RANGE_OUT_OF_BOUNDS))

        assertEquals(4, result.instanceCount)
        assertEquals(3, result.drawCount)
        assertEquals(0, result.eventCount)
        assertEquals(4, frame.out[BxrAbi.OUT_INSTANCES])
        assertEquals(3, frame.out[BxrAbi.OUT_DRAWS])
        assertEquals(0, frame.out[BxrAbi.OUT_EVENTS])

        assertEquals(2, frame.draws[0 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST])
        assertEquals(2, frame.draws[0 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT])
        assertEquals(0, frame.draws[1 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST])
        assertEquals(0, frame.draws[1 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT])
        assertEquals(4, frame.draws[2 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_FIRST])
        assertEquals(0, frame.draws[2 * BxrAbi.DRAW_STRIDE + BxrAbi.DRAW_COUNT])

        // Re-running validation after clamping must now be clean.
        val clean = BxrAbiFrameValidator.validateAndSanitizeFrame(frame, limits)
        assertTrue(clean.isClean)
        assertFalse(validator.isQuarantined)
    }

    @Test
    fun abiValidator_forcesNonZeroArAndAdditiveClearColorsToBlack() {
        val limits = BxrFrameLimits(maxInstances = 2, maxDraws = 1, maxEvents = 1)
        val frame = BxrAbiFrameBuffers.allocate(limits)
        val validator = BxrAbiFrameValidator(
            limits = limits,
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
            quarantineThreshold = 10,
        )

        val nonBlack = floatArrayOf(0.4f, 0.3f, 0.2f, 1f)
        val result = validator.validateFrame(frame, nonBlack)
        assertTrue(result.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), result.sanitizedClearColor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), nonBlack, 0f)

        // NaN coloured clear is rejected even in VR mode when additive blending is active.
        val nanClear = floatArrayOf(Float.NaN, 1f, 0f, 1f)
        val nanResult = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits,
            mode = BxrAbi.MODE_VR,
            blend = BxrAbi.BLEND_ADDITIVE,
            clearColor = nanClear,
        )
        assertTrue(nanResult.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), nanResult.sanitizedClearColor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), nanClear, 0f)

        // Pure black RGB with non-zero alpha is valid and sanitized to fully transparent black.
        val blackWithAlpha = floatArrayOf(0f, 0f, 0f, 0.9f)
        val blackResult = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits,
            mode = BxrAbi.MODE_AR,
            blend = BxrAbi.BLEND_ADDITIVE,
            clearColor = blackWithAlpha,
        )
        assertFalse(blackResult.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), blackResult.sanitizedClearColor, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f), blackWithAlpha, 0f)

        // Non-additive VR may preserve its requested clear color.
        val vrClear = floatArrayOf(0.4f, 0.3f, 0.2f, 1f)
        val vrResult = BxrAbiFrameValidator.validateAndSanitizeFrame(
            frame = frame,
            limits = limits,
            mode = BxrAbi.MODE_VR,
            blend = BxrAbi.BLEND_ALPHA,
            clearColor = vrClear,
        )
        assertFalse(vrResult.hasViolation(BxrAbiViolation.AR_CLEAR_NOT_BLACK))
        assertTrue(vrResult.isClean)
        assertArrayEquals(floatArrayOf(0.4f, 0.3f, 0.2f, 1f), vrResult.sanitizedClearColor, 0f)
    }

    @Test
    fun abiValidator_repeatedViolationsQuarantineLatchesAndReleasesCleanly() {
        val limits = BxrFrameLimits(maxInstances = 4, maxDraws = 2, maxEvents = 2)
        val validator = BxrAbiFrameValidator(limits = limits, quarantineThreshold = 3)
        val valid = validAbiFrame(limits)

        val firstClean = validator.validateFrame(valid)
        assertTrue(firstClean.isClean)
        assertFalse(validator.isQuarantined)
        assertEquals(1L, validator.quarantine.totalFrames)

        val c1 = validator.validateFrame(corruptAbiFrame(limits))
        assertFalse(c1.isClean)
        assertFalse(validator.isQuarantined)
        assertEquals(1, validator.consecutiveCorruptFrames)

        val c2 = validator.validateFrame(corruptAbiFrame(limits))
        assertFalse(c2.isClean)
        assertFalse(validator.isQuarantined)
        assertEquals(2, validator.consecutiveCorruptFrames)
        assertEquals(0, validator.quarantine.quarantineCount)

        val c3 = validator.validateFrame(corruptAbiFrame(limits))
        assertFalse(c3.isClean)
        assertTrue(validator.isQuarantined)
        assertEquals(3, validator.consecutiveCorruptFrames)
        assertEquals(1, validator.quarantine.quarantineCount)
        assertEquals(4L, validator.quarantine.totalFrames)
        assertEquals(3L, validator.quarantine.totalCorruptFrames)

        // Further corrupt frames keep the quarantine latched without re-counting a new quarantine.
        validator.validateFrame(corruptAbiFrame(limits))
        assertTrue(validator.isQuarantined)
        assertEquals(1, validator.quarantine.quarantineCount)
        assertEquals(3, validator.consecutiveCorruptFrames)
        assertEquals(4L, validator.quarantine.totalCorruptFrames)

        // Clean frames do not silently drop the latch.
        validator.validateFrame(valid)
        assertTrue(validator.isQuarantined)

        validator.releaseQuarantine()
        assertFalse(validator.isQuarantined)
        assertEquals(0, validator.consecutiveCorruptFrames)
        assertEquals(1, validator.quarantine.quarantineCount)

        validator.validateFrame(valid)
        assertFalse(validator.isQuarantined)
        validator.validateFrame(corruptAbiFrame(limits))
        assertFalse(validator.isQuarantined)
        assertEquals(1, validator.consecutiveCorruptFrames)

        validator.reset()
        assertFalse(validator.isQuarantined)
        assertEquals(0, validator.consecutiveCorruptFrames)
        assertEquals(0L, validator.quarantine.totalFrames)
        assertEquals(0L, validator.quarantine.totalCorruptFrames)
        assertEquals(0, validator.quarantine.quarantineCount)
    }

    // =========================================================================
    // 2. WasmExecutionGuard hardening
    // =========================================================================

    @Test
    fun wasmGuard_postWarmupPageCreepTriggersMemoryLeakDetection() {
        val guard = WasmExecutionGuard(
            WasmGuardConfig(
                targetRefreshHz = 120,
                maxPages = 64,
                hardCapPages = 512,
                memoryStrictness = WasmMemoryStrictness.DEV_PERMISSIVE,
                memoryWarmupFrames = 2,
                leakConsecutiveGrowthFrames = 4,
                fuelSafetyHeadroomFraction = 0.10f,
            ),
        )
        guard.recordModuleLoaded(initialPages = 4)

        // Frames 1 and 2 are still inside the warmup window.
        guard.recordFrameExecution(frameMicros = 1_000L, fuelConsumed = 1_000L, memoryPages = 4)
        val warmupSnap = guard.recordFrameExecution(
            frameMicros = 1_000L,
            fuelConsumed = 1_000L,
            memoryPages = 4,
        )
        assertFalse(warmupSnap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
        assertEquals(4, warmupSnap.warmupMemoryPages)

        // Four consecutive post-warmup page growths: 4 -> 5 -> 6 -> 7 -> 8.
        for (pages in 5..7) {
            val snap = guard.recordFrameExecution(
                frameMicros = 1_000L,
                fuelConsumed = 1_000L,
                memoryPages = pages,
            )
            assertFalse(snap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
            assertFalse(guard.shouldTerminate())
        }
        val leakSnap = guard.recordFrameExecution(
            frameMicros = 1_000L,
            fuelConsumed = 1_000L,
            memoryPages = 8,
        )

        assertTrue(leakSnap.hasViolation(WasmViolation.MEMORY_LEAK_DETECTED))
        assertFalse(leakSnap.hasViolation(WasmViolation.MEMORY_GROWTH_AFTER_WARMUP))
        assertEquals(4, leakSnap.pageGrowthFrames)
        assertEquals(4L, leakSnap.leakGrowthEvents)
        assertEquals(8, leakSnap.currentMemoryPages)
        assertEquals(8, leakSnap.peakMemoryPages)
        assertTrue(guard.shouldTerminate())
        assertTrue(WasmViolation.MEMORY_LEAK_DETECTED in guard.terminationReasons())
    }

    @Test
    fun wasmGuard_consecutiveFuelExhaustionTriggersFuelStarvation() {
        val guard = WasmExecutionGuard(
            WasmGuardConfig(
                targetRefreshHz = 120,
                maxConsecutiveFuelExhaustions = 3,
            ),
        )
        guard.recordModuleLoaded(initialPages = 4)
        val allowance = guard.effectiveFuelAllowance()
        assertEquals(3_600_000L, allowance)
        val overFuel = allowance + 1L

        val exhaust1 = guard.recordFrameExecution(1_000L, fuelConsumed = overFuel)
        assertTrue(exhaust1.hasViolation(WasmViolation.FUEL_EXHAUSTED))
        assertFalse(exhaust1.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(1, exhaust1.consecutiveFuelExhaustions)
        assertFalse(guard.shouldTerminate())

        val exhaust2 = guard.recordFrameExecution(1_000L, fuelConsumed = overFuel)
        assertTrue(exhaust2.hasViolation(WasmViolation.FUEL_EXHAUSTED))
        assertFalse(exhaust2.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(2, exhaust2.consecutiveFuelExhaustions)
        assertFalse(guard.shouldTerminate())

        // A frame exactly at the allowance resets the consecutive exhaustion streak.
        val recovered = guard.recordFrameExecution(1_000L, fuelConsumed = allowance)
        assertFalse(recovered.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(0, recovered.consecutiveFuelExhaustions)
        assertFalse(guard.shouldTerminate())

        guard.recordFrameExecution(1_000L, fuelConsumed = overFuel)
        val secondStreak = guard.recordFrameExecution(1_000L, fuelConsumed = overFuel)
        assertFalse(secondStreak.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(2, secondStreak.consecutiveFuelExhaustions)

        val starved = guard.recordFrameExecution(1_000L, fuelConsumed = overFuel)
        assertTrue(starved.hasViolation(WasmViolation.FUEL_STARVATION))
        assertEquals(3, starved.consecutiveFuelExhaustions)
        assertTrue(starved.terminated)
        assertTrue(guard.shouldTerminate())
        assertTrue(WasmViolation.FUEL_STARVATION in guard.terminationReasons())

        guard.reset()
        guard.recordModuleLoaded(initialPages = 4)
        assertFalse(guard.shouldTerminate())
        assertTrue(guard.snapshot().violations.isEmpty())
    }

    @Test
    fun wasmGuard_thermalTransitionsSafelyScaleFuelAcrossRefreshTiers() {
        val expected = mapOf(
            120 to mapOf(
                WasmThermalPressure.NOMINAL to 3_600_000L,
                WasmThermalPressure.WARM to 3_060_000L,
                WasmThermalPressure.HOT to 2_340_000L,
                WasmThermalPressure.CRITICAL to 1_440_000L,
            ),
            90 to mapOf(
                WasmThermalPressure.NOMINAL to 4_950_000L,
                WasmThermalPressure.WARM to 4_207_500L,
                WasmThermalPressure.HOT to 3_217_500L,
                WasmThermalPressure.CRITICAL to 1_980_000L,
            ),
            72 to mapOf(
                WasmThermalPressure.NOMINAL to 6_300_000L,
                WasmThermalPressure.WARM to 5_355_000L,
                WasmThermalPressure.HOT to 4_095_000L,
                WasmThermalPressure.CRITICAL to 2_520_000L,
            ),
        )
        val pressures = listOf(
            WasmThermalPressure.NOMINAL,
            WasmThermalPressure.WARM,
            WasmThermalPressure.HOT,
            WasmThermalPressure.CRITICAL,
        )

        // Base rates rise as refresh rate falls: 120 -> 4M, 90 -> 5.5M, 72 -> 7M.
        assertEquals(4_000_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(120))
        assertEquals(5_500_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(90))
        assertEquals(7_000_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(72))

        for (refreshHz in listOf(120, 90, 72)) {
            val base = WasmExecutionGuard.baseFuelAllowanceForRefresh(refreshHz).toDouble()
            var previous = Long.MAX_VALUE
            for (pressure in pressures) {
                val expectedAllowance = round(base * pressure.fuelScale.toDouble() * 0.9).toLong()
                assertEquals(expected[refreshHz]!![pressure]!!, expectedAllowance)
                val actual = WasmExecutionGuard.fuelAllowanceFor(refreshHz, pressure, 0.10f)
                assertEquals(expectedAllowance, actual)
                assertTrue("thermal tier must not increase allowance", actual < previous)
                previous = actual

                val guard = WasmExecutionGuard(WasmGuardConfig(targetRefreshHz = refreshHz))
                guard.recordModuleLoaded(initialPages = 4)
                guard.updateThermalPressure(pressure)
                assertEquals(actual, guard.effectiveFuelAllowance())

                val atLimit = guard.recordFrameExecution(
                    frameMicros = 1_000L,
                    fuelConsumed = actual,
                )
                assertEquals(pressure, atLimit.thermalPressure)
                assertEquals(pressure.fuelScale, atLimit.thermalFuelScale, 0f)
                assertEquals(actual, atLimit.effectiveFuelAllowance)
                assertFalse(atLimit.hasViolation(WasmViolation.FUEL_EXHAUSTED))
                assertFalse(guard.shouldTerminate())

                val overLimit = guard.recordFrameExecution(
                    frameMicros = 1_000L,
                    fuelConsumed = actual + 1L,
                )
                assertTrue(overLimit.hasViolation(WasmViolation.FUEL_EXHAUSTED))
            }
        }

        // Per-frame thermal override is applied immediately.
        val guard = WasmExecutionGuard(WasmGuardConfig(targetRefreshHz = 120))
        guard.recordModuleLoaded(initialPages = 4)
        val criticalSnap = guard.recordFrameExecution(
            frameMicros = 1_000L,
            fuelConsumed = 1_000L,
            thermalPressure = WasmThermalPressure.CRITICAL,
        )
        assertEquals(WasmThermalPressure.CRITICAL, criticalSnap.thermalPressure)
        assertEquals(0.40f, criticalSnap.thermalFuelScale, 0f)
        assertEquals(1_440_000L, criticalSnap.effectiveFuelAllowance)

        val hotSnap = guard.recordFrameExecution(
            frameMicros = 1_000L,
            fuelConsumed = 1_000L,
            thermalPressure = WasmThermalPressure.HOT,
        )
        assertEquals(WasmThermalPressure.HOT, hotSnap.thermalPressure)
        assertEquals(2_340_000L, hotSnap.effectiveFuelAllowance)
    }

    // =========================================================================
    // 3. BloodXrWorldSupervisor leak/eviction hardening
    // =========================================================================

    private class SupervisorBackend : BloodXrRuntimeBackend {
        var nextHandle: Long = 0x1000L
        val handleWorld = HashMap<Long, String>()
        val allHandles = ArrayList<Long>()
        val liveHandles = LinkedHashSet<Long>()
        val freeCounts = HashMap<Long, Int>()
        val doubleFrees = ArrayList<Long>()
        val bootCounts = HashMap<String, Int>()
        val zeroOnNextBoot = HashSet<String>()
        val throwOnNextBoot = HashSet<String>()
        val badAbiOnNextBoot = HashSet<String>()
        val stepFailureMode = HashMap<String, Int>()
        var pagesPerWorld: Int = 8

        override fun boot(worldId: String, configWords: IntArray): Long {
            require(configWords.isNotEmpty())
            require(configWords[BloodXrRuntimeAbi.CFG_VERSION_INDEX] == BloodXrRuntimeAbi.VERSION)
            if (zeroOnNextBoot.remove(worldId)) return 0L
            if (throwOnNextBoot.remove(worldId)) {
                throw IllegalStateException("injected boot trap for $worldId")
            }
            val handle = nextHandle++
            handleWorld[handle] = worldId
            allHandles += handle
            liveHandles += handle
            bootCounts[worldId] = (bootCounts[worldId] ?: 0) + 1
            return handle
        }

        override fun stepFrame(handle: Long, frameTimeMillis: Float): Int {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            return when (stepFailureMode.remove(worldId)) {
                1 -> 7
                2 -> throw IllegalStateException("injected step trap for $worldId")
                else -> BloodXrRuntimeBackend.FRAME_OK
            }
        }

        override fun free(handle: Long) {
            if (handle !in liveHandles) doubleFrees += handle
            liveHandles.remove(handle)
            freeCounts[handle] = (freeCounts[handle] ?: 0) + 1
        }

        override fun readConfigWords(handle: Long): IntArray {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            if (badAbiOnNextBoot.remove(worldId)) return intArrayOf(999)
            return intArrayOf(BloodXrRuntimeAbi.VERSION)
        }

        override fun memoryPages(handle: Long): Int = pagesPerWorld

        override fun readState(handle: Long): WorldStateSnapshot =
            WorldStateSnapshot(customStateWords = listOf(handle.toInt()))

        override fun restoreState(handle: Long, snapshot: WorldStateSnapshot): Boolean = true
    }

    private fun verifySupervisorInvariants(
        supervisor: BloodXrWorldSupervisor,
        backend: SupervisorBackend,
        previousResident: Set<Long>,
        maxWarmWorlds: Int,
    ): Set<Long> {
        val state = supervisor.state.value
        assertTrue(
            "warm LRU pool exceeded maxWarmWorlds: ${state.warmWorldIds.size} > $maxWarmWorlds",
            state.warmWorldIds.size <= maxWarmWorlds,
        )
        assertEquals(state.warmWorldIds.size, state.warmWorlds.size)
        assertTrue(
            "warm slot count exceeded maxWarmWorlds",
            state.worlds.values.count { it.isWarm } <= maxWarmWorlds,
        )

        val resident = state.worlds.values
            .mapNotNull { it.handle }
            .filter { it != 0L }
            .toSet()
        assertEquals("backend live handles must match resident slots", resident, backend.liveHandles.toSet())

        // Every handle that vanished from resident slots must have been freed exactly once.
        for (handle in previousResident - resident) {
            assertEquals("handle $handle must be freed exactly once", 1, backend.freeCounts[handle] ?: 0)
        }
        for (handle in resident) {
            assertEquals("resident handle $handle must not be freed", 0, backend.freeCounts[handle] ?: 0)
        }
        for ((handle, count) in backend.freeCounts) {
            assertEquals("handle $handle freed $count times", 1, count)
        }
        assertTrue("double frees detected: ${backend.doubleFrees}", backend.doubleFrees.isEmpty())
        return resident
    }

    @Test
    fun supervisor_rapid50WorldSwapsWithFaultsNeverLeakHandlesOrOverflowLru() {
        val backend = SupervisorBackend()
        val maxWarm = 3
        var nanos = 10_000_000_000L
        var millis = 1_700_000_000_000L
        val supervisor = BloodXrWorldSupervisor(
            backend = backend,
            config = BloodXrSupervisorConfig(
                maxWarmWorlds = maxWarm,
                maxMemoryPages = 64,
                fallbackWorldId = BloodXrWorldSupervisor.DEFAULT_FALLBACK_WORLD_ID,
            ),
            nanoTime = { nanos },
            wallClockMillis = { millis },
        )
        val worlds = BloodXrWorldCatalog.builtInWorlds.map { it.id }
        assertEquals(BloodXrWorldCatalog.BUILT_IN_WORLD_COUNT, worlds.size)
        val fallbackId = BloodXrWorldSupervisor.DEFAULT_FALLBACK_WORLD_ID

        var previousResident = emptySet<Long>()
        var failedSwitchFaults = 0
        var stepFaults = 0

        for (iteration in 0 until 50) {
            val target = worlds[iteration % worlds.size]
            nanos += 1_000_000L
            millis += 1L

            // Deterministically inject boot-time faults for fresh targets.
            if (iteration % 7 == 0 && !supervisor.isWarm(target)) {
                when ((iteration / 7) % 3) {
                    0 -> backend.zeroOnNextBoot += target
                    1 -> backend.throwOnNextBoot += target
                    else -> backend.badAbiOnNextBoot += target
                }
            }

            val switched = supervisor.switchWorld(target)
            if (!switched) {
                failedSwitchFaults++
                val fault = requireNotNull(supervisor.state.value.lastFault) {
                    "failed switch must record diagnostics"
                }
                fault.faultedHandle?.let { handle ->
                    assertEquals(1, backend.freeCounts[handle] ?: 0)
                }
            }
            previousResident = verifySupervisorInvariants(
                supervisor = supervisor,
                backend = backend,
                previousResident = previousResident,
                maxWarmWorlds = maxWarm,
            )

            // Periodically fault the active world through the step crash guard.
            if (iteration % 4 == 0) {
                val activeId = supervisor.state.value.activeWorldId
                if (activeId != null) {
                    backend.stepFailureMode[activeId] =
                        if ((iteration / 4) % 2 == 0) 1 else 2
                    val frameResult = supervisor.stepFrame(16.6f)
                    assertFalse(frameResult.ok)
                    assertEquals(activeId, frameResult.worldId)
                    val fault = requireNotNull(frameResult.fault)
                    assertEquals(WorldFaultReason.WASM_TRAP, fault.reason)
                    val faultedHandle = requireNotNull(fault.faultedHandle) {
                        "live active world fault must report its handle"
                    }
                    assertEquals(1, backend.freeCounts[faultedHandle] ?: 0)
                    assertFalse(backend.liveHandles.contains(faultedHandle))
                    stepFaults++
                    if (activeId != fallbackId) {
                        assertEquals(fallbackId, frameResult.activeWorldId)
                    } else {
                        assertNull(frameResult.activeWorldId)
                    }
                    previousResident = verifySupervisorInvariants(
                        supervisor = supervisor,
                        backend = backend,
                        previousResident = previousResident,
                        maxWarmWorlds = maxWarm,
                    )
                }
            }
        }

        val midState = supervisor.state.value
        assertTrue("expected rapid swaps", midState.swapCount > 0)
        assertTrue("expected evictions to exercise LRU", midState.evictionCount > 0)
        assertTrue("expected injected faults", midState.faultCount > 0)
        assertTrue("expected failed switch faults", failedSwitchFaults > 0)
        assertTrue("expected step trap faults", stepFaults > 0)
        assertTrue(
            "every built-in world must have booted at least once",
            backend.bootCounts.keys.containsAll(worlds),
        )

        supervisor.dispose()
        val disposedState = supervisor.state.value
        assertTrue(supervisor.isDisposed)
        assertNull(disposedState.activeWorldId)
        assertTrue(disposedState.warmWorldIds.isEmpty())
        assertTrue(backend.liveHandles.isEmpty())
        assertTrue(
            disposedState.worlds.values.all {
                it.lifecycle == WorldLifecycleState.DISPOSED && it.handle == null
            },
        )
        assertEquals(backend.allHandles.toSet(), backend.freeCounts.keys)
        for (handle in backend.allHandles) {
            assertEquals("handle $handle leaked or double-freed", 1, backend.freeCounts[handle])
        }
        assertEquals(backend.allHandles.size, backend.freeCounts.values.sum())
        assertTrue(backend.doubleFrees.isEmpty())

        // dispose() is idempotent and must not issue extra frees.
        val freeCallsBeforeSecondDispose = backend.freeCounts.values.sum()
        supervisor.dispose()
        assertEquals(freeCallsBeforeSecondDispose, backend.freeCounts.values.sum())
        assertFalse(supervisor.switchWorld(worlds.first()))
        assertFalse(supervisor.stepFrame().ok)
    }

    // =========================================================================
    // 4. BloodXrHotReloadClient atomic rollback hardening
    // =========================================================================

    private class RecordingWorldLoader : BloodXrWorldLoader {
        var nextHandle = 100L
        val booted = ArrayList<Triple<String, Long, ByteArray>>()
        val destroyed = ArrayList<Long>()

        override fun boot(worldId: String, buildSeq: Long, wasm: ByteArray): WorldBootOutcome {
            booted += Triple(worldId, buildSeq, wasm)
            val handle = nextHandle++
            return WorldBootOutcome.Booted(handle = handle)
        }

        override fun destroy(handle: Long) {
            destroyed += handle
        }
    }

    private fun hardeningWasm(payload: ByteArray = byteArrayOf(1, 2, 3, 4)): ByteArray =
        byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00) + payload

    private fun pushValidBuild(
        client: BloodXrHotReloadClient,
        buildSeq: Long,
        bytes: ByteArray,
    ) {
        assertNull(
            client.handleMessage(
                HotReloadMessage.BuildStarted(worldId = "aura-hub", buildSeq = buildSeq),
            ),
        )
        assertNull(
            client.handleMessage(
                HotReloadMessage.BinaryReady(
                    worldId = "aura-hub",
                    buildSeq = buildSeq,
                    sha256Hex = HotReloadCrypto.sha256Hex(bytes),
                    byteSize = bytes.size,
                    chunkCount = 1,
                ),
            ),
        )
        val report = client.handleMessage(
            HotReloadMessage.BinaryChunk(
                buildSeq = buildSeq,
                chunkIndex = 0,
                payload = bytes,
            ),
        )
        assertNull(report)
    }

    @Test
    fun hotReloadClient_badPayloadsAndPublicEndpointRollBackAtomically() {
        var nowMs = 1_000L
        val loader = RecordingWorldLoader()
        val client = BloodXrHotReloadClient(
            config = HotReloadClientConfig(worldId = "aura-hub"),
            worldLoader = loader,
            clockMs = { nowMs },
            sink = HotReloadFrameSink { },
        )
        val endpoint = "ws://192.168.1.42:8765"
        assertTrue(client.connect(endpoint, nowMs))
        assertTrue(client.onTransportConnected(nowMs))
        nowMs += 10L

        // Establish a known-good running world.
        val goodWasm = hardeningWasm()
        pushValidBuild(client, buildSeq = 1L, bytes = goodWasm)
        val preserved = requireNotNull(client.activeWorld)
        assertEquals(1L, preserved.buildSeq)
        assertEquals(1, loader.booted.size)
        assertTrue(loader.destroyed.isEmpty())

        fun assertPreservedAfterFailure(
            expectedStage: HotReloadErrorStage,
            expectedCode: String,
        ) {
            assertEquals(preserved, client.activeWorld)
            assertEquals(preserved.buildSeq, client.activeWorld?.buildSeq)
            assertFalse(loader.destroyed.contains(preserved.handle))
            val state = client.state.value
            assertTrue("expected Error state but was $state", state is HotReloadState.Error)
            val report = (state as HotReloadState.Error).report
            assertEquals(expectedStage, report.stage)
            assertEquals(expectedCode, report.code)
            assertTrue(report.rollbackPerformed)
            assertEquals(preserved.buildSeq, report.preservedBuildSeq)
        }

        fun reconnect() {
            nowMs += 5L
            assertTrue(client.connect(endpoint, nowMs))
            assertTrue(client.onTransportConnected(nowMs))
        }

        // (a) Corrupted SHA-256 digest: reassembler rejects before any boot/swap.
        reconnect()
        assertNull(
            client.handleMessage(
                HotReloadMessage.BuildStarted(worldId = "aura-hub", buildSeq = 2L),
            ),
        )
        assertNull(
            client.handleMessage(
                HotReloadMessage.BinaryReady(
                    worldId = "aura-hub",
                    buildSeq = 2L,
                    sha256Hex = "0".repeat(64),
                    byteSize = goodWasm.size,
                    chunkCount = 1,
                ),
            ),
        )
        val shaReport = requireNotNull(
            client.handleMessage(
                HotReloadMessage.BinaryChunk(
                    buildSeq = 2L,
                    chunkIndex = 0,
                    payload = goodWasm,
                ),
            ),
        )
        assertEquals("SHA256_MISMATCH", shaReport.code)
        assertPreservedAfterFailure(HotReloadErrorStage.REASSEMBLY, "SHA256_MISMATCH")
        assertEquals(1, loader.booted.size)

        // (b) Non-\0asm payload with a valid SHA-256 for the bad bytes.
        reconnect()
        val badMagic = byteArrayOf(0x42, 0x41, 0x44, 0x21, 0x01, 0x00, 0x00, 0x00, 0x7F)
        assertNull(
            client.handleMessage(
                HotReloadMessage.BuildStarted(worldId = "aura-hub", buildSeq = 3L),
            ),
        )
        assertNull(
            client.handleMessage(
                HotReloadMessage.BinaryReady(
                    worldId = "aura-hub",
                    buildSeq = 3L,
                    sha256Hex = HotReloadCrypto.sha256Hex(badMagic),
                    byteSize = badMagic.size,
                    chunkCount = 1,
                ),
            ),
        )
        val magicReport = requireNotNull(
            client.handleMessage(
                HotReloadMessage.BinaryChunk(
                    buildSeq = 3L,
                    chunkIndex = 0,
                    payload = badMagic,
                ),
            ),
        )
        assertEquals("INVALID_WASM_MAGIC", magicReport.code)
        assertPreservedAfterFailure(HotReloadErrorStage.REASSEMBLY, "INVALID_WASM_MAGIC")
        assertEquals(1, loader.booted.size)

        // (c) >16 MB declared payload is rejected at metadata time without allocation or boot.
        reconnect()
        assertNull(
            client.handleMessage(
                HotReloadMessage.BuildStarted(worldId = "aura-hub", buildSeq = 4L),
            ),
        )
        val oversizeReport = requireNotNull(
            client.handleMessage(
                HotReloadMessage.BinaryReady(
                    worldId = "aura-hub",
                    buildSeq = 4L,
                    sha256Hex = "a".repeat(64),
                    byteSize = HotReloadProtocol.MAX_WASM_BYTES + 1,
                    chunkCount = 1,
                ),
            ),
        )
        assertEquals("SIZE_LIMIT_EXCEEDED", oversizeReport.code)
        assertPreservedAfterFailure(HotReloadErrorStage.REASSEMBLY, "SIZE_LIMIT_EXCEEDED")
        assertEquals(1, loader.booted.size)

        // (d) Public-internet endpoint is refused at ENDPOINT without touching the active world.
        val bootsBeforePublicReject = loader.booted.size
        assertFalse(client.connect("ws://8.8.8.8:8765", nowMs + 1L))
        assertPreservedAfterFailure(HotReloadErrorStage.ENDPOINT, HotReloadErrorCodes.HOST_NOT_LAN)
        assertEquals(bootsBeforePublicReject, loader.booted.size)
        val publicError = requireNotNull(client.lastError.value)
        assertEquals(HotReloadErrorCodes.HOST_NOT_LAN, publicError.code)

        // A subsequent valid build still swaps atomically and only then retires the old handle.
        reconnect()
        val nextWasm = hardeningWasm(byteArrayOf(9, 8, 7, 6, 5))
        pushValidBuild(client, buildSeq = 5L, bytes = nextWasm)
        val active = requireNotNull(client.activeWorld)
        assertEquals(5L, active.buildSeq)
        assertTrue(active.handle != preserved.handle)
        assertEquals(2, loader.booted.size)
        assertEquals(listOf(preserved.handle), loader.destroyed)
        assertTrue(client.state.value.phase == com.bloodaura.bloodxr.dev.HotReloadPhase.CONNECTED)
    }

    // =========================================================================
    // 5. Perf / Vulkan / material combined hardening
    // =========================================================================

    @Test
    fun meshBatchScheduler_1000InstanceOverflowStressKeepsBatchesSortedAndBounded() {
        val scheduler = MeshBatchScheduler(maxInstances = 512, maxBatches = 128)
        val acceptedPayloads = HashSet<Int>()
        for (i in 0 until 1_000) {
            val accepted = scheduler.submitInstance(
                renderPass = i % 2,
                blendMode = if (i % 2 == 0) BxrBlendMode.OPAQUE else BxrBlendMode.ADDITIVE,
                materialId = i % 3,
                meshId = i % 4,
                depthQuantized = (i * 131) and 0xFFFF,
                flags = i and 0x0FFF,
                payload = i,
            )
            if (i < 512) {
                assertTrue(accepted)
                acceptedPayloads += i
            } else {
                assertFalse(accepted)
            }
        }
        assertEquals(512, scheduler.instanceCount)
        assertEquals(512, acceptedPayloads.size)
        assertEquals(1_000, scheduler.submissionAttempts)
        assertEquals(488, scheduler.rejectedInstanceCount)

        val summary = scheduler.buildBatches()
        assertEquals(1_000, summary.submissionAttempts)
        assertEquals(512, summary.instanceCount)
        assertEquals(488, summary.rejectedInstanceCount)
        assertTrue(summary.overflowed)
        assertTrue(summary.drawBatchCount in 1..128)
        assertEquals(summary.drawBatchCount, scheduler.batchCount)
        assertEquals(summary.drawBatchCount, summary.totalBatchRunCount)
        assertEquals(0, summary.batchOverflowCount)
        assertEquals(512, summary.opaqueInstanceCount + summary.transparentInstanceCount)
        assertEquals(summary.drawBatchCount, summary.opaqueBatchCount + summary.transparentBatchCount)
        assertEquals(512, summary.naiveDrawCallCount)
        assertEquals(512 - summary.drawBatchCount, summary.drawCallsSaved)
        assertTrue(summary.drawCallReductionRatio > 0f)
        assertTrue(summary.drawCallReductionRatio < 1f)
        assertTrue(summary.averageInstancesPerBatch > 1f)
        assertFalse(summary.isEmpty)

        // Sorted keys are unsigned-ascending with deterministic ordinal tie-breaking.
        val seenKeys = LongArray(scheduler.instanceCount)
        val seenOrdinals = HashSet<Int>()
        val seenPayloads = HashSet<Int>()
        var previousKey = 0L
        for (index in 0 until scheduler.instanceCount) {
            val key = scheduler.sortedSortKeyAt(index)
            if (index > 0) {
                assertTrue(BxrSortKey.compareUnsigned(previousKey, key) <= 0)
            }
            previousKey = key
            seenKeys[index] = key
            seenOrdinals += scheduler.sortedOrdinalAt(index)
            seenPayloads += scheduler.sortedPayloadAt(index)
        }
        assertEquals(512, seenOrdinals.size)
        assertEquals(acceptedPayloads, seenPayloads)
        assertTrue(seenKeys.any { BxrSortKey.renderPass(it) == 1 })

        // Batches partition the sorted instance array contiguously.
        var cursor = 0
        for (batchIndex in 0 until scheduler.batchCount) {
            val batch = scheduler.batchAt(batchIndex)
            assertEquals(cursor, batch.firstInstance)
            assertTrue(batch.instanceCount > 0)
            assertEquals(batch.meshId, scheduler.batchMeshId(batchIndex))
            assertEquals(batch.materialId, scheduler.batchMaterialId(batchIndex))
            assertEquals(batch.blendMode, scheduler.batchBlendMode(batchIndex))
            assertEquals(batch.renderPass, scheduler.batchRenderPass(batchIndex))
            assertEquals(batch.firstInstance, scheduler.batchFirstInstance(batchIndex))
            assertEquals(batch.instanceCount, scheduler.batchInstanceCount(batchIndex))
            cursor += batch.instanceCount
        }
        assertEquals(512, cursor)

        // Batch-cap overflow is tracked separately from instance-cap overflow.
        val batchOverflow = MeshBatchScheduler(maxInstances = 1_024, maxBatches = 4)
        for (i in 0 until 1_000) {
            assertTrue(
                batchOverflow.submitInstance(
                    renderPass = 0,
                    blendMode = BxrBlendMode.OPAQUE,
                    materialId = i % 97,
                    meshId = i,
                    depthQuantized = i,
                    flags = 0,
                    payload = i,
                ),
            )
        }
        val overflowSummary = batchOverflow.buildBatches()
        assertTrue(overflowSummary.overflowed)
        assertEquals(0, overflowSummary.rejectedInstanceCount)
        assertEquals(1_000, overflowSummary.instanceCount)
        assertEquals(4, overflowSummary.drawBatchCount)
        assertEquals(1_000, overflowSummary.totalBatchRunCount)
        assertEquals(996, overflowSummary.batchOverflowCount)
    }

    private fun lodObjectAtDegrees(
        entityId: Int,
        degrees: Float,
        radius: Float = 1f,
    ): LodObject {
        val distance = (radius / tan(Math.toRadians(degrees / 2.0))).toFloat()
        return LodObject(
            entityId = entityId,
            center = LodVec3(0f, 0f, -distance),
            radius = radius,
        )
    }

    @Test
    fun spatialLod_32ppdHysteresisAndThermalTierScaling() {
        assertEquals(32f, AURA_LOD_PIXELS_PER_DEGREE, 0f)
        val camera = LodCamera(
            position = LodVec3(0f, 0f, 0f),
            forward = LodVec3(0f, 0f, -1f),
        )
        val controller = SpatialLodController()
        assertEquals(32f, controller.config.pixelsPerDegree, 0f)

        // Degradation hysteresis across the 12 deg LOD0/LOD1 boundary (hold below 10.56 deg).
        val hero = controller.evaluate(camera, lodObjectAtDegrees(1, 15f))
        assertEquals(LodTier.LOD0_HERO, hero.tier)
        assertEquals(15f, hero.angularDeg, 0.05f)
        assertEquals(hero.angularDeg * 32f, hero.pixelCoverage, 0.05f)
        assertTrue(hero.foveated)
        assertFalse(hero.hysteresisHeld)
        assertTrue(hero.valid)

        val heldHero = controller.evaluate(camera, lodObjectAtDegrees(1, 11f))
        assertEquals(LodTier.LOD0_HERO, heldHero.tier)
        assertEquals(LodTier.LOD0_HERO, heldHero.rawTier)
        assertTrue(heldHero.hysteresisHeld)
        assertEquals(11f, heldHero.angularDeg, 0.05f)
        assertEquals(heldHero.angularDeg * 32f, heldHero.pixelCoverage, 0.05f)

        val droppedToHigh = controller.evaluate(camera, lodObjectAtDegrees(1, 9f))
        assertEquals(LodTier.LOD1_HIGH, droppedToHigh.tier)
        assertFalse(droppedToHigh.hysteresisHeld)

        // Degradation hysteresis across the 4 deg LOD1/LOD2 boundary (hold below 3.52 deg).
        val heldHigh = controller.evaluate(camera, lodObjectAtDegrees(1, 3.7f))
        assertEquals(LodTier.LOD1_HIGH, heldHigh.tier)
        assertTrue(heldHigh.hysteresisHeld)

        val droppedToMedium = controller.evaluate(camera, lodObjectAtDegrees(1, 3.2f))
        assertEquals(LodTier.LOD2_MEDIUM, droppedToMedium.tier)
        assertFalse(droppedToMedium.hysteresisHeld)

        // Upgrade hysteresis: must exceed 4 * 1.12 = 4.48 deg before promoting to LOD1.
        val heldUpgrade = controller.evaluate(camera, lodObjectAtDegrees(1, 4.3f))
        assertEquals(LodTier.LOD2_MEDIUM, heldUpgrade.tier)
        assertTrue(heldUpgrade.hysteresisHeld)
        val promoted = controller.evaluate(camera, lodObjectAtDegrees(1, 5.0f))
        assertEquals(LodTier.LOD1_HIGH, promoted.tier)
        assertFalse(promoted.hysteresisHeld)

        // Upgrade to LOD0 requires clearing 12 * 1.12 = 13.44 deg.
        val heldPromoteHero = controller.evaluate(camera, lodObjectAtDegrees(1, 13.0f))
        assertEquals(LodTier.LOD1_HIGH, heldPromoteHero.tier)
        assertTrue(heldPromoteHero.hysteresisHeld)
        val repromoted = controller.evaluate(camera, lodObjectAtDegrees(1, 14.0f))
        assertEquals(LodTier.LOD0_HERO, repromoted.tier)
        assertFalse(repromoted.hysteresisHeld)

        // Smooth thermal scaling: detail never improves as thermal pressure rises.
        val thermalTiers = listOf(
            ThermalLodTier.NOMINAL,
            ThermalLodTier.MODERATE,
            ThermalLodTier.ELEVATED,
            ThermalLodTier.CRITICAL,
        )
        for ((angleIndex, angle) in listOf(0.5f, 2.0f, 5.5f, 10.0f, 14.5f, 20.0f, 35.0f).withIndex()) {
            var previousOrdinal = -1
            for ((tierIndex, thermalTier) in thermalTiers.withIndex()) {
                val fresh = SpatialLodController()
                val selection = fresh.evaluate(
                    camera,
                    lodObjectAtDegrees(entityId = 100 + angleIndex * 10 + tierIndex, degrees = angle),
                    thermalTier,
                )
                assertTrue(selection.valid)
                assertEquals(angle, selection.angularDeg, 0.05f)
                assertEquals(32f * selection.angularDeg, selection.pixelCoverage, 0.05f)
                assertTrue(selection.foveated)
                assertTrue(selection.rawTier.ordinal >= previousOrdinal)
                previousOrdinal = selection.rawTier.ordinal
            }
        }

        // Fixed 14.5 deg drops from LOD0 under NOMINAL to LOD1 once thermal scaling kicks in.
        val thermalExpected = listOf(
            LodTier.LOD0_HERO,
            LodTier.LOD1_HIGH,
            LodTier.LOD1_HIGH,
            LodTier.LOD1_HIGH,
        )
        for (index in thermalTiers.indices) {
            val selection = SpatialLodController().evaluate(
                camera,
                lodObjectAtDegrees(500 + index, 14.5f),
                thermalTiers[index],
            )
            assertEquals(thermalExpected[index], selection.rawTier)
        }

        // Hysteresis boundaries scale with the MODERATE thermal threshold scale (1.4x).
        val moderate = SpatialLodController()
        val moderateHero = moderate.evaluate(
            camera,
            lodObjectAtDegrees(700, 20f),
            ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD0_HERO, moderateHero.rawTier)
        val moderateHeld = moderate.evaluate(
            camera,
            lodObjectAtDegrees(700, 16f),
            ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD0_HERO, moderateHeld.rawTier)
        assertTrue(moderateHeld.hysteresisHeld)
        val moderateDropped = moderate.evaluate(
            camera,
            lodObjectAtDegrees(700, 14f),
            ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD1_HIGH, moderateDropped.rawTier)
        assertFalse(moderateDropped.hysteresisHeld)
        val moderateHeldUpgrade = moderate.evaluate(
            camera,
            lodObjectAtDegrees(700, 17f),
            ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD1_HIGH, moderateHeldUpgrade.rawTier)
        assertTrue(moderateHeldUpgrade.hysteresisHeld)
        val moderatePromoted = moderate.evaluate(
            camera,
            lodObjectAtDegrees(700, 19.5f),
            ThermalLodTier.MODERATE,
        )
        assertEquals(LodTier.LOD0_HERO, moderatePromoted.rawTier)
        assertFalse(moderatePromoted.hysteresisHeld)
    }

    private fun compositorLayer(
        id: Int,
        type: CompositorLayerType,
        depthM: Float,
        focused: Boolean = false,
    ): CompositorLayer = CompositorLayer(
        id = id,
        type = type,
        focused = focused,
        pose = CompositorLayerPose(
            depthM = depthM,
            widthM = 1f,
            heightM = 1f,
        ),
        textureWidth = 1024,
        textureHeight = 1024,
        luminanceNits = 50f,
    )

    @Test
    fun openXrLayerComposer_evictsOver16HardwareLayersByPriority() {
        assertEquals(16, MAX_LAYERS)
        val composer = OpenXrLayerComposer()

        for (id in 1..20) {
            assertTrue(
                composer.registerLayer(
                    compositorLayer(
                        id = id,
                        type = CompositorLayerType.QUAD_APP_PANEL,
                        depthM = 1.0f + id * 0.1f,
                    ),
                ),
            )
        }
        // Two head-locked HUD layers (highest priority).
        assertTrue(composer.registerLayer(compositorLayer(21, CompositorLayerType.HUD_HEAD_LOCKED, 2.5f)))
        assertTrue(composer.registerLayer(compositorLayer(22, CompositorLayerType.HUD_HEAD_LOCKED, 2.4f)))
        // Two focused app panels (second-highest priority).
        assertTrue(composer.registerLayer(compositorLayer(23, CompositorLayerType.QUAD_APP_PANEL, 1.8f, focused = true)))
        assertTrue(composer.registerLayer(compositorLayer(24, CompositorLayerType.QUAD_APP_PANEL, 1.6f, focused = true)))
        // Stereo projection layer.
        assertTrue(composer.registerLayer(compositorLayer(25, CompositorLayerType.PROJECTION_3D, 5.0f)))

        assertEquals(25, composer.registeredLayerCount)
        val frame = composer.compose(CompositorRequest(dimmingLevel = 2, refreshHz = 120))

        assertEquals(16, frame.hardwareLayers.size)
        val expectedHardwareIds = (1..11).toSet() + setOf(21, 22, 23, 24, 25)
        assertEquals(expectedHardwareIds, frame.hardwareLayers.map { it.id }.toSet())
        assertEquals((12..20).toList(), frame.fallbackLayerIds)

        val stats = frame.stats
        assertEquals(25, stats.registeredLayerCount)
        assertEquals(16, stats.layerCount)
        assertEquals(9, stats.fallbackMergedCount)
        assertEquals(0, stats.rejectedCount)
        assertEquals(0, stats.invisibleCount)
        assertEquals(15, stats.hardwareQuadCount)
        assertEquals(0, stats.hardwareCylinderCount)
        assertEquals(1, stats.hardwareProjectionCount)
        assertTrue(stats.allAdditive)
        assertEquals(120, stats.refreshHz)
        assertEquals(2, stats.dimmingLevel)
        assertEquals(0.80f, stats.luminanceBudgetScale, 0f)

        // Projection submits first; remaining non-projection layers sort far-to-near.
        assertEquals(CompositorLayerType.PROJECTION_3D, frame.hardwareLayers.first().type)
        for (index in 2 until frame.hardwareLayers.size) {
            assertTrue(
                frame.hardwareLayers[index - 1].pose.depthM >= frame.hardwareLayers[index].pose.depthM,
            )
        }

        // Lower hardware caps evict even more layers while keeping the priority order.
        val capped = composer.compose(CompositorRequest(maxHardwareLayers = 4))
        assertEquals(4, capped.hardwareLayers.size)
        assertEquals(setOf(21, 22, 23, 24), capped.hardwareLayers.map { it.id }.toSet())
        assertEquals(21, capped.fallbackLayerIds.size)
        assertEquals(21, capped.stats.fallbackMergedCount)
    }

    @Test
    fun vulkanStagingTracker_tripleBufferedRingWrapsAroundCleanly() {
        assertEquals(3, VulkanStaging.FRAMES_IN_FLIGHT)
        val tracker = VulkanStagingTracker(totalCapacityBytes = 3 * 1024, uniformAlignment = 64)
        assertEquals(3072, tracker.totalCapacityBytes)
        assertEquals(1024, tracker.perFrameCapacityBytes)
        assertEquals(64, tracker.defaultAlignment)

        // 12 cycles = 4 wraps of each of the 3 frame regions.
        for (cycle in 0 until 12) {
            val frame = cycle % 3
            assertTrue(tracker.beginFrame(frame))
            assertEquals(frame, tracker.currentFrame)
            assertEquals(0, tracker.cursor(frame))

            val first = tracker.allocate(sizeBytes = 200, alignment = 64)
            assertTrue(first.valid)
            assertEquals(0, first.offset)
            assertEquals(200, first.size)
            assertEquals(frame, first.frameIndex)

            val second = tracker.allocate(sizeBytes = 100, alignment = 64)
            assertTrue(second.valid)
            assertEquals(256, second.offset)
            assertEquals(100, second.size)

            val third = tracker.allocate(sizeBytes = 400, alignment = 256)
            assertTrue(third.valid)
            assertEquals(512, third.offset)
            assertEquals(400, third.size)
            assertEquals(912, tracker.cursor(frame))
            assertEquals(912, tracker.framePeak(frame))

            // Next allocation would need offset 960 with 200 bytes -> exceeds 1024 byte region.
            val overflow = tracker.allocate(sizeBytes = 200, alignment = 64)
            assertFalse(overflow.valid)
            assertEquals(0, overflow.offset)
            assertEquals(200, overflow.size)
            assertEquals(frame, overflow.frameIndex)
            assertEquals(912, tracker.cursor(frame))
        }

        assertEquals(12L, tracker.framesBegun)
        assertEquals(36L, tracker.totalAllocationCount)
        assertEquals(12L, tracker.totalRejectedCount)
        assertTrue(tracker.overflowed)
        assertEquals(912, tracker.peakWatermarkBytes)
        for (frame in 0 until 3) {
            assertEquals(912, tracker.cursor(frame))
            assertEquals(912, tracker.framePeak(frame))
            assertEquals(12, tracker.frameAllocations(frame))
            assertEquals(4, tracker.frameRejected(frame))
            assertEquals(
                912.0 / 1024.0 * 100.0,
                tracker.utilizationPercent(frame),
                1e-9,
            )
            assertEquals(112, tracker.remainingBytes(frame))
        }
        assertEquals(912.0 / 1024.0 * 100.0, tracker.overallUtilizationPercent(), 1e-9)

        val snapshot = tracker.snapshot()
        assertEquals(3072, snapshot.totalCapacityBytes)
        assertEquals(1024, snapshot.perFrameCapacityBytes)
        assertEquals(3, snapshot.frames.size)
        assertEquals(912, snapshot.peakWatermarkBytes)
        assertEquals(12L, snapshot.framesBegun)
        assertEquals(36L, snapshot.totalAllocations)
        assertEquals(12L, snapshot.totalRejected)
        assertEquals(2, snapshot.activeFrameIndex)
        assertTrue(snapshot.overflowed)
        assertTrue(snapshot.frames.all { it.cursor == 912 && it.peak == 912 })
        assertTrue(snapshot.frames.all { it.allocations == 12 && it.rejected == 4 })

        // beginFrame resets the region cursor so a full 1024 byte frame wraps around.
        assertTrue(tracker.beginFrame(0))
        assertEquals(0, tracker.cursor(0))
        val fullRegion = tracker.allocate(sizeBytes = 1024, alignment = 64)
        assertTrue(fullRegion.valid)
        assertEquals(0, fullRegion.offset)
        assertEquals(1024, fullRegion.size)
        assertEquals(1024, tracker.cursor(0))
        val zeroAtEnd = tracker.allocate(sizeBytes = 0, alignment = 64)
        assertTrue(zeroAtEnd.valid)
        assertEquals(1024, zeroAtEnd.offset)
        assertEquals(0, zeroAtEnd.size)
        assertEquals(1024, tracker.cursor(0))
        val pastEnd = tracker.allocate(sizeBytes = 1, alignment = 64)
        assertFalse(pastEnd.valid)
        assertEquals(5, tracker.frameRejected(0))
        assertEquals(13L, tracker.totalRejectedCount)

        // Independent frame regions do not interfere with each other.
        val small = VulkanStagingTracker(totalCapacityBytes = 3 * 512, uniformAlignment = 128)
        assertEquals(512, small.perFrameCapacityBytes)
        assertEquals(128, small.defaultAlignment)
        assertFalse(small.beginFrame(-1))
        assertFalse(small.beginFrame(3))
        assertTrue(small.beginFrame(0))
        val frame0Slice = small.allocate(128)
        assertTrue(frame0Slice.valid)
        assertEquals(0, frame0Slice.offset)
        assertTrue(small.beginFrame(1))
        val frame1Slice = small.allocate(64)
        assertTrue(frame1Slice.valid)
        assertEquals(0, frame1Slice.offset)
        val frame2Slice = small.allocateForFrame(sizeBytes = 64, alignment = 128, frameIndex = 2)
        assertTrue(frame2Slice.valid)
        assertEquals(0, frame2Slice.offset)
        assertEquals(2, frame2Slice.frameIndex)
        assertEquals(128, small.cursor(0))
        assertEquals(64, small.cursor(1))
        assertEquals(64, small.cursor(2))
        val badAlignment = small.allocate(sizeBytes = 16, alignment = 48)
        assertFalse(badAlignment.valid)
        assertEquals(1, small.frameRejected(1))
        val badFrame = small.allocateForFrame(sizeBytes = 16, alignment = 0, frameIndex = 3)
        assertFalse(badFrame.valid)
        assertEquals(3, badFrame.frameIndex)
        assertEquals(1L, small.totalRejectedCount)

        small.reset()
        assertEquals(0, small.cursor(0))
        assertEquals(0, small.cursor(1))
        assertEquals(0, small.cursor(2))
        assertEquals(0, small.framePeak(0))
        assertEquals(0L, small.framesBegun)
        assertEquals(0L, small.totalAllocationCount)
        assertEquals(0L, small.totalRejectedCount)
        assertFalse(small.overflowed)
    }

    @Test
    fun additiveMaterialCompiler_pureTransparentVoidCompilesToExactBlackZero() {
        val voidSpec = AdditiveMaterialPreset.PURE_TRANSPARENT_VOID.spec
        assertTrue(AdditiveMaterialCompiler.isPureTransparentVoid(voidSpec))
        assertEquals(RgbColor.BLACK, voidSpec.baseColorRgb)
        assertEquals(RgbColor.BLACK, voidSpec.emissiveRgb)
        assertEquals(0f, voidSpec.opacity, 0f)
        assertEquals(0f, voidSpec.fresnelRimStrength, 0f)
        assertEquals(0f, AdditiveMaterialCompiler.relativeLuminance(voidSpec.baseColorRgb), 0f)
        assertEquals(
            0f,
            AdditiveMaterialCompiler.luminanceToNits(
                AdditiveMaterialCompiler.toLinear(voidSpec.emissiveRgb, voidSpec.colorSpace),
            ),
            0f,
        )

        // Every dimming level and AR/VR mode must emit sixteen zero floats.
        for (dimming in 0..5) {
            for (arAdditive in listOf(true, false)) {
                val compiled = AdditiveMaterialCompiler.compile(
                    spec = voidSpec,
                    dimmingLevel = dimming,
                    arAdditiveMode = arAdditive,
                )
                assertEquals(16, compiled.size)
                assertArrayEquals(FloatArray(16), compiled, 0f)
                assertEquals(0f, compiled[0], 0f)
                assertEquals(0f, compiled[1], 0f)
                assertEquals(0f, compiled[2], 0f)
                assertEquals(0f, compiled[3], 0f)
            }
        }

        // compileInto overwrites exactly the void's slot and leaves surrounding floats intact.
        val buffer = FloatArray(40) { 7f }
        val written = AdditiveMaterialCompiler.compileInto(
            spec = voidSpec,
            dimmingLevel = 5,
            arAdditiveMode = true,
            out = buffer,
            outOffset = 8,
        )
        assertEquals(AdditiveMaterialCompiler.FLOATS_PER_MATERIAL, written)
        for (index in 0 until 8) assertEquals(7f, buffer[index], 0f)
        for (index in 8 until 24) assertEquals(0f, buffer[index], 0f)
        for (index in 24 until 40) assertEquals(7f, buffer[index], 0f)

        // Packing alongside emissive materials keeps the void slot purely black.
        val packed = AdditiveMaterialCompiler.pack(
            materials = listOf(
                AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec,
                voidSpec,
                AdditiveMaterialPreset.ZEN_JADE_MIST.spec,
            ),
            dimmingLevel = 3,
            arAdditiveMode = true,
        )
        assertEquals(48, packed.size)
        assertArrayEquals(FloatArray(16), packed.copyOfRange(16, 32), 0f)
        assertTrue(packed.copyOfRange(0, 16).any { it != 0f })
        assertTrue(packed.copyOfRange(32, 48).any { it != 0f })
    }
}

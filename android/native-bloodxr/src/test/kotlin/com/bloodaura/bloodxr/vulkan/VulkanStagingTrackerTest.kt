package com.bloodaura.bloodxr.vulkan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VulkanStagingTrackerTest {

    private fun tracker(
        perFrameBytes: Int = 256 * 1024,
        alignment: Int = VulkanStaging.DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT,
    ): VulkanStagingTracker = VulkanStagingTracker(
        totalCapacityBytes = perFrameBytes * VulkanStaging.FRAMES_IN_FLIGHT,
        uniformAlignment = alignment,
    )

    // ---- Constants & alignment math ----

    @Test
    fun framesInFlightIsTripleBuffered() {
        assertEquals(3, VulkanStaging.FRAMES_IN_FLIGHT)
    }

    @Test
    fun alignmentConstantsMatchVulkanDefaults() {
        assertEquals(64, VulkanStaging.MIN_UNIFORM_BUFFER_OFFSET_ALIGNMENT)
        assertEquals(256, VulkanStaging.DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT)
        assertEquals(16, VulkanStaging.MIN_STORAGE_BUFFER_OFFSET_ALIGNMENT)
        assertEquals(64, VulkanStaging.DEFAULT_STORAGE_BUFFER_OFFSET_ALIGNMENT)
    }

    @Test
    fun instanceWorkloadConstantsAreStable() {
        assertEquals(1024, VulkanStaging.BLOOD_XR_MAX_INSTANCES)
        assertEquals(80, VulkanStaging.BLOOD_XR_INSTANCE_STRIDE_BYTES)
        assertEquals(512, VulkanStaging.BLOOD_XR_MAX_DRAW_DESCRIPTORS)
        assertEquals(32, VulkanStaging.BLOOD_XR_DRAW_DESCRIPTOR_BYTES)
        assertEquals(64, VulkanStaging.BLOOD_XR_MAX_MATERIALS)
        assertEquals(256, VulkanStaging.BLOOD_XR_MATERIAL_UBO_SIZE_BYTES)
    }

    @Test
    fun isPowerOfTwoRecognizesPowersAndRejectsOthers() {
        assertTrue(VulkanStaging.isPowerOfTwo(1))
        assertTrue(VulkanStaging.isPowerOfTwo(16))
        assertTrue(VulkanStaging.isPowerOfTwo(64))
        assertTrue(VulkanStaging.isPowerOfTwo(256))
        assertFalse(VulkanStaging.isPowerOfTwo(0))
        assertFalse(VulkanStaging.isPowerOfTwo(3))
        assertFalse(VulkanStaging.isPowerOfTwo(96))
        assertFalse(VulkanStaging.isPowerOfTwo(-16))
    }

    @Test
    fun alignUpZeroOffsetStaysZero() {
        assertEquals(0, VulkanStaging.alignUp(0, 64))
        assertEquals(0, VulkanStaging.alignUp(0, 256))
    }

    @Test
    fun alignUpAlreadyAlignedIsIdentity() {
        assertEquals(256, VulkanStaging.alignUp(256, 256))
        assertEquals(64, VulkanStaging.alignUp(64, 64))
        assertEquals(16, VulkanStaging.alignUp(16, 16))
    }

    @Test
    fun alignUpRoundsUpToUniformBoundaries() {
        assertEquals(256, VulkanStaging.alignUp(1, 256))
        assertEquals(256, VulkanStaging.alignUp(65, 256))
        assertEquals(256, VulkanStaging.alignUp(255, 256))
        assertEquals(512, VulkanStaging.alignUp(257, 256))
    }

    @Test
    fun alignUpRoundsUpToStorageBoundaries() {
        assertEquals(16, VulkanStaging.alignUp(1, 16))
        assertEquals(64, VulkanStaging.alignUp(49, 64))
        assertEquals(128, VulkanStaging.alignUp(65, 64))
    }

    @Test
    fun alignUpTreatsZeroAndOneAlignmentAsNoOp() {
        assertEquals(37, VulkanStaging.alignUp(37, 0))
        assertEquals(37, VulkanStaging.alignUp(37, 1))
    }

    @Test
    fun alignUpRejectsNonPowerOfTwoAlignment() {
        assertEquals(-1, VulkanStaging.alignUp(10, 3))
        assertEquals(-1, VulkanStaging.alignUp(10, 96))
    }

    @Test
    fun alignUpDetectsIntOverflow() {
        assertEquals(-1, VulkanStaging.alignUp(Int.MAX_VALUE, 256))
    }

    @Test
    fun uniformAndStorageHelpersUseExpectedDefaults() {
        assertEquals(256, VulkanStaging.alignUniformOffset(17))
        assertEquals(64, VulkanStaging.alignStorageOffset(17))
        assertEquals(512, VulkanStaging.alignUniformOffset(300, 512))
        assertEquals(32, VulkanStaging.alignStorageOffset(17, 32))
    }

    @Test
    fun bloodXrFootprintSizesPerFrameBuffers() {
        val fp = VulkanStaging.bloodXrFootprint()
        // 1024 * 80 = 81,920 (already 256-aligned)
        assertEquals(81_920, fp.instancesPerFrame)
        // 512 * 32 = 16,384 (already 256-aligned)
        assertEquals(16_384, fp.drawDescriptorsPerFrame)
        // 64 * 256 = 16,384
        assertEquals(16_384, fp.materialUbosPerFrame)
    }

    @Test
    fun bloodXrFootprintTotalsThreeFrames() {
        val fp = VulkanStaging.bloodXrFootprint()
        assertEquals(
            fp.instancesPerFrame + fp.drawDescriptorsPerFrame + fp.materialUbosPerFrame,
            fp.bytesPerFrame,
        )
        assertEquals(fp.bytesPerFrame * 3, fp.totalBytes)
        assertEquals(3, fp.framesInFlight)
        assertEquals(114_688, fp.bytesPerFrame)
        assertEquals(344_064, fp.totalBytes)
    }

    @Test
    fun bloodXrFootprintRespectsCustomAlignmentAndFallsBackOnInvalid() {
        val aligned32k = VulkanStaging.bloodXrFootprint(32_768)
        assertEquals(98_304, aligned32k.instancesPerFrame) // 81,920 -> 98,304
        assertEquals(32_768, aligned32k.drawDescriptorsPerFrame)
        assertEquals(32_768, aligned32k.materialUbosPerFrame)
        assertEquals(163_840, aligned32k.bytesPerFrame)
        assertEquals(VulkanStaging.bloodXrFootprint(), VulkanStaging.bloodXrFootprint(3))
    }

    @Test
    fun bloodXrFootprintWorksWithMinimumUniformAlignment64() {
        val fp = VulkanStaging.bloodXrFootprint(64)
        assertEquals(81_920, fp.instancesPerFrame)
        assertEquals(16_384, fp.drawDescriptorsPerFrame)
        assertEquals(16_384, fp.materialUbosPerFrame)
        assertEquals(114_688, fp.bytesPerFrame)
    }

    // ---- Tracker construction & capacity ----

    @Test
    fun constructorSplitsCapacityAcrossThreeFrames() {
        val t = tracker(perFrameBytes = 1024)
        assertEquals(3072, t.totalCapacityBytes)
        assertEquals(1024, t.perFrameCapacityBytes)
        assertEquals(256, t.defaultAlignment)
    }

    @Test
    fun constructorFallsBackToDefaultAlignmentWhenInvalid() {
        val t = VulkanStagingTracker(3072, uniformAlignment = 100)
        assertEquals(256, t.defaultAlignment)
    }

    @Test
    fun constructorTruncatesNonDivisibleCapacity() {
        val t = VulkanStagingTracker(1000)
        assertEquals(1000, t.totalCapacityBytes)
        assertEquals(333, t.perFrameCapacityBytes)
    }

    @Test
    fun constructorRejectsNegativeCapacity() {
        try {
            VulkanStagingTracker(-1)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // ---- Basic allocation ----

    @Test
    fun firstAllocationStartsAtOffsetZero() {
        val t = tracker()
        val slice = t.allocate(80, 16)
        assertEquals(0, slice.offset)
        assertEquals(80, slice.size)
        assertEquals(0, slice.frameIndex)
        assertTrue(slice.valid)
    }

    @Test
    fun zeroByteAllocationSucceedsWithoutAdvancingCursor() {
        val t = tracker()
        val slice = t.allocate(0, 256)
        assertTrue(slice.valid)
        assertEquals(0, slice.offset)
        assertEquals(0, slice.size)
        assertEquals(0, t.cursor(0))
        assertEquals(1, t.frameAllocations(0))
    }

    @Test
    fun zeroByteAllocationHonorsAlignmentForOffset() {
        val t = tracker()
        t.allocate(10, 4)
        val slice = t.allocate(0, 256)
        assertTrue(slice.valid)
        assertEquals(256, slice.offset)
        assertEquals(10, t.cursor(0))
    }

    @Test
    fun defaultAlignmentIsAppliedWhenAlignmentOmitted() {
        val t = tracker(alignment = 256)
        t.allocate(1) // offset 0..1
        val second = t.allocate(16)
        assertEquals(256, second.offset)
        assertEquals(272, t.cursor(0))
    }

    @Test
    fun customAlignmentIsAppliedBetweenAllocations() {
        val t = tracker(alignment = 64)
        val a = t.allocate(80, 16)
        val b = t.allocate(64, 64)
        assertEquals(0, a.offset)
        assertEquals(128, b.offset)
        assertEquals(192, t.cursor(0))
    }

    @Test
    fun consecutiveUnalignedAllocationsPackTightlyWhenAlignmentOne() {
        val t = tracker()
        assertEquals(0, t.allocate(10, 1).offset)
        assertEquals(10, t.allocate(20, 1).offset)
        assertEquals(30, t.allocate(5, 1).offset)
        assertEquals(35, t.cursor(0))
    }

    @Test
    fun invalidAlignmentIsRejected() {
        val t = tracker()
        val slice = t.allocate(64, 96)
        assertFalse(slice.valid)
        assertEquals(0, slice.offset)
        assertEquals(64, slice.size)
        assertEquals(1, t.frameRejected(0))
        assertEquals(0, t.cursor(0))
    }

    @Test
    fun negativeSizeIsRejectedInKotlinMirror() {
        val t = tracker()
        val slice = t.allocate(-8, 16)
        assertFalse(slice.valid)
        assertEquals(1, t.frameRejected(0))
    }

    @Test
    fun allocationToExactPerFrameCapacitySucceeds() {
        val t = tracker(perFrameBytes = 1024)
        val slice = t.allocate(1024, 256)
        assertTrue(slice.valid)
        assertEquals(1024, t.cursor(0))
    }

    @Test
    fun allocationOneByteOverCapacityIsRejected() {
        val t = tracker(perFrameBytes = 1024)
        val slice = t.allocate(1025, 256)
        assertFalse(slice.valid)
        assertEquals(1, t.frameRejected(0))
        assertEquals(0, t.cursor(0))
    }

    @Test
    fun overflowAfterPartialUsePreservesExistingCursor() {
        val t = tracker(perFrameBytes = 1024)
        t.allocate(600, 64)
        val slice = t.allocate(500, 64)
        assertFalse(slice.valid)
        assertEquals(600, t.cursor(0))
    }

    @Test
    fun alignmentPaddingCanCauseOverflow() {
        val t = tracker(perFrameBytes = 1024, alignment = 256)
        t.allocate(1, 1) // cursor 1
        // 1 aligned up to 256 leaves 768 bytes: 800 must be rejected.
        val slice = t.allocate(800, 256)
        assertFalse(slice.valid)
        assertEquals(1, t.cursor(0))
    }

    @Test
    fun rejectedAllocationDoesNotConsumeCapacityForNext() {
        val t = tracker(perFrameBytes = 1024)
        assertFalse(t.allocate(2048, 256).valid)
        assertTrue(t.allocate(1024, 256).valid)
    }

    // ---- Frames, beginFrame reset, triple buffering ----

    @Test
    fun beginFrameResetsOnlySelectedFrameInO1() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(0)
        t.allocate(500, 16)
        t.beginFrame(1)
        t.allocate(300, 16)
        t.beginFrame(0)
        assertEquals(0, t.cursor(0))
        assertEquals(300, t.cursor(1))
        assertEquals(0, t.cursor(2))
    }

    @Test
    fun beginFrameUpdatesActiveFrame() {
        val t = tracker()
        assertTrue(t.beginFrame(2))
        assertEquals(2, t.currentFrame)
        assertEquals(1L, t.framesBegun)
        assertTrue(t.beginFrame(1))
        assertEquals(1, t.currentFrame)
        assertEquals(2L, t.framesBegun)
    }

    @Test
    fun beginFrameRejectsOutOfRangeIndices() {
        val t = tracker()
        assertFalse(t.beginFrame(-1))
        assertFalse(t.beginFrame(3))
        assertEquals(0L, t.framesBegun)
        assertEquals(0, t.currentFrame)
    }

    @Test
    fun allocateTagsSliceWithActiveFrameIndex() {
        val t = tracker()
        t.beginFrame(2)
        val slice = t.allocate(64, 64)
        assertEquals(2, slice.frameIndex)
        assertEquals(0, slice.offset)
    }

    @Test
    fun threeFramesHaveIndependentBumpCursors() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(0)
        val s0 = t.allocate(100, 1)
        t.beginFrame(1)
        val s1 = t.allocate(200, 1)
        t.beginFrame(2)
        val s2 = t.allocate(300, 1)
        assertEquals(0, s0.offset)
        assertEquals(0, s1.offset)
        assertEquals(0, s2.offset)
        assertEquals(100, t.cursor(0))
        assertEquals(200, t.cursor(1))
        assertEquals(300, t.cursor(2))
    }

    @Test
    fun allocateForExplicitFrameDoesNotChangeActiveFrame() {
        val t = tracker()
        t.beginFrame(0)
        val slice = t.allocateForFrame(64, 64, frameIndex = 2)
        assertTrue(slice.valid)
        assertEquals(2, slice.frameIndex)
        assertEquals(0, t.currentFrame)
        assertEquals(64, t.cursor(2))
    }

    @Test
    fun allocateForInvalidFrameIsRejectedWithoutCounters() {
        val t = tracker()
        val slice = t.allocateForFrame(64, 64, frameIndex = 3)
        assertFalse(slice.valid)
        assertEquals(3, slice.frameIndex)
        assertEquals(0L, t.totalRejectedCount)
    }

    @Test
    fun simulated120HzTripleBufferedLoopNeverStalls() {
        val t = tracker(perFrameBytes = 128 * 1024)
        val frameBytes = 81_920 // full 1024-instance buffer at 256 alignment
        for (frame in 0 until 360) {
            val slot = frame % 3
            assertTrue(t.beginFrame(slot))
            val slice = t.allocate(frameBytes, 256)
            assertTrue("frame $frame overflowed", slice.valid)
            assertEquals(0, slice.offset)
        }
        assertEquals(360L, t.framesBegun)
        assertEquals(360L, t.totalAllocationCount)
        assertEquals(0L, t.totalRejectedCount)
        assertEquals(frameBytes, t.peakWatermarkBytes)
    }

    @Test
    fun beginFrameKeepsPeakWatermarkHistory() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(0)
        t.allocate(700, 64)
        t.beginFrame(0)
        assertEquals(0, t.cursor(0))
        assertEquals(700, t.framePeak(0))
        assertEquals(700, t.peakWatermarkBytes)
        t.allocate(100, 64)
        assertEquals(700, t.framePeak(0))
        assertEquals(700, t.peakWatermarkBytes)
    }

    @Test
    fun peakWatermarkTracksMaxAcrossAllFrames() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(0)
        t.allocate(400, 1)
        t.beginFrame(1)
        t.allocate(900, 1)
        t.beginFrame(2)
        t.allocate(200, 1)
        assertEquals(400, t.framePeak(0))
        assertEquals(900, t.framePeak(1))
        assertEquals(200, t.framePeak(2))
        assertEquals(900, t.peakWatermarkBytes)
    }

    // ---- Telemetry & utilization ----

    @Test
    fun utilizationPercentReflectsPeakNotCursor() {
        val t = tracker(perFrameBytes = 1000)
        t.beginFrame(0)
        t.allocate(500, 1)
        assertEquals(50.0, t.utilizationPercent(0), 1e-9)
        t.beginFrame(0)
        assertEquals(50.0, t.utilizationPercent(0), 1e-9)
    }

    @Test
    fun utilizationPercentIs100AtExactFill() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(1)
        t.allocate(1024, 1)
        assertEquals(100.0, t.utilizationPercent(1), 1e-9)
        assertEquals(100.0, t.overallUtilizationPercent(), 1e-9)
    }

    @Test
    fun utilizationPercentIsZeroForInvalidFrameOrZeroCapacity() {
        val t = tracker(perFrameBytes = 1024)
        assertEquals(0.0, t.utilizationPercent(-1), 1e-9)
        assertEquals(0.0, t.utilizationPercent(3), 1e-9)
        val empty = VulkanStagingTracker(0)
        assertEquals(0.0, empty.utilizationPercent(0), 1e-9)
        assertEquals(0.0, empty.overallUtilizationPercent(), 1e-9)
    }

    @Test
    fun remainingBytesTracksActiveFrameAndRejectsInvalid() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(2)
        t.allocate(300, 1)
        assertEquals(724, t.remainingBytes())
        assertEquals(300, t.cursor(2))
        assertEquals(0, t.remainingBytes(3))
        assertEquals(0, t.remainingBytes(-1))
    }

    @Test
    fun frameStateAndAccessorsReturnSafeDefaultsForInvalidFrame() {
        val t = tracker()
        assertEquals(0, t.cursor(5))
        assertEquals(0, t.framePeak(5))
        assertEquals(0, t.frameAllocations(5))
        assertEquals(0, t.frameRejected(5))
        assertEquals(FrameAllocatorState(0, 0, 0, 0), t.frameState(5))
    }

    @Test
    fun snapshotCapturesPerFrameTelemetry() {
        val t = tracker(perFrameBytes = 1000)
        t.beginFrame(0)
        t.allocate(250, 1)
        t.allocate(250, 1)
        t.allocate(10_000, 1) // rejected
        t.beginFrame(2)
        t.allocate(500, 1)

        val snap = t.snapshot()
        assertEquals(3000, snap.totalCapacityBytes)
        assertEquals(1000, snap.perFrameCapacityBytes)
        assertEquals(3, snap.frames.size)
        assertEquals(500, snap.peakWatermarkBytes)
        assertEquals(50.0, snap.overallUtilizationPercent, 1e-9)
        assertEquals(2, snap.activeFrameIndex)
        assertEquals(2L, snap.framesBegun)
        assertEquals(3L, snap.totalAllocations)
        assertEquals(1L, snap.totalRejected)
        assertTrue(snap.overflowed)
        assertEquals(FrameAllocatorState(500, 500, 2, 1), snap.frames[0])
        assertEquals(FrameAllocatorState(500, 500, 1, 0), snap.frames[2])
        assertEquals(50.0, snap.frameUtilizationPercent[2], 1e-9)
        assertEquals(0.0, snap.frameUtilizationPercent[1], 1e-9)
    }

    @Test
    fun telemetryCountersAccumulateAcrossFrames() {
        val t = tracker(perFrameBytes = 512)
        t.beginFrame(0)
        t.allocate(256, 1)
        t.allocate(100, 1)
        t.allocate(500, 1) // rejected (cursor 356 + 500 > 512)
        t.allocate(156, 1) // fits exactly to 512
        assertEquals(3L, t.totalAllocationCount)
        assertEquals(1L, t.totalRejectedCount)
        assertEquals(1, t.frameRejected(0))
        assertEquals(512, t.cursor(0))
        assertTrue(t.overflowed)
    }

    @Test
    fun resetClearsAllStateAndCounters() {
        val t = tracker(perFrameBytes = 1024)
        t.beginFrame(1)
        t.allocate(600, 64)
        t.allocate(9999, 64) // rejected
        t.reset()
        assertEquals(0, t.currentFrame)
        assertEquals(0, t.peakWatermarkBytes)
        assertEquals(0L, t.framesBegun)
        assertEquals(0L, t.totalAllocationCount)
        assertEquals(0L, t.totalRejectedCount)
        assertFalse(t.overflowed)
        for (i in 0 until 3) {
            assertEquals(0, t.cursor(i))
            assertEquals(0, t.framePeak(i))
            assertEquals(0, t.frameAllocations(i))
            assertEquals(0, t.frameRejected(i))
        }
        val snap = t.snapshot()
        assertEquals(0.0, snap.overallUtilizationPercent, 1e-9)
    }

    @Test
    fun sliceEqualityAndFieldsAreStable() {
        val t = tracker()
        val a = t.allocate(64, 16)
        assertEquals(StagingSlice(0, 64, 0, true), a)
        assertTrue(a.valid)
        assertEquals(64, a.size)
    }

    @Test
    fun fullBloodXrFrameFootprintFitsInRecommendedRing() {
        val fp = VulkanStaging.bloodXrFootprint()
        val t = VulkanStagingTracker(fp.totalBytes, uniformAlignment = 256)
        t.beginFrame(0)
        val instances = t.allocate(1024 * 80, 256)
        val descriptors = t.allocate(512 * 32, 256)
        val materials = t.allocate(64 * 256, 256)
        assertTrue(instances.valid)
        assertTrue(descriptors.valid)
        assertTrue(materials.valid)
        assertEquals(0, instances.offset)
        assertEquals(81_920, descriptors.offset)
        assertEquals(81_920 + 16_384, materials.offset)
        assertEquals(fp.bytesPerFrame, t.cursor(0))
        assertEquals(100.0, t.utilizationPercent(0), 1e-9)
    }

    @Test
    fun drawDescriptorUploadUsesStorageAlignment64() {
        val t = tracker(perFrameBytes = 4096, alignment = 256)
        val material = t.allocate(192, 256) // cursor 192 (already 64-byte aligned)
        val draw = t.allocate(64, VulkanStaging.DEFAULT_STORAGE_BUFFER_OFFSET_ALIGNMENT)
        assertTrue(draw.valid)
        assertEquals(192, draw.offset)
        assertEquals(256, t.cursor(0))
        assertEquals(0, material.offset)
    }
}

package com.bloodaura.bloodxr.vulkan

/**
 * Triple-buffered Vulkan staging ring allocator mirroring
 * `android/native-bloodxr/src/main/cpp/vulkan/xr_staging_ring.hpp`.
 *
 * Blood XR uploads per-frame instance buffers (1024 × 80 B), draw descriptors
 * and material UBOs into a CPU-visible staging ring. Three independent linear
 * bump regions (FRAMES_IN_FLIGHT = 3) let the CPU write frame N+1 / N+2 while
 * the X1S async warp still reads frame N, avoiding 120 Hz submission bubbles.
 */
object VulkanStaging {
    const val FRAMES_IN_FLIGHT = 3

    const val MIN_UNIFORM_BUFFER_OFFSET_ALIGNMENT = 64
    const val DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT = 256
    const val MIN_STORAGE_BUFFER_OFFSET_ALIGNMENT = 16
    const val DEFAULT_STORAGE_BUFFER_OFFSET_ALIGNMENT = 64

    const val BLOOD_XR_MAX_INSTANCES = 1024
    const val BLOOD_XR_INSTANCE_STRIDE_BYTES = 80
    const val BLOOD_XR_MAX_DRAW_DESCRIPTORS = 512
    const val BLOOD_XR_DRAW_DESCRIPTOR_BYTES = 32
    const val BLOOD_XR_MAX_MATERIALS = 64
    const val BLOOD_XR_MATERIAL_UBO_SIZE_BYTES = 256

    fun isPowerOfTwo(value: Int): Boolean = value > 0 && (value and (value - 1)) == 0

    /**
     * Rounds [offset] up to the next multiple of [alignment]. Returns -1 when
     * [alignment] is non-power-of-two or when unsigned 32-bit math would overflow,
     * mirroring the C++ kInvalidOffset sentinel.
     */
    fun alignUp(offset: Int, alignment: Int): Int {
        if (alignment <= 1) return offset
        if (!isPowerOfTwo(alignment)) return -1
        if (offset < 0) return -1
        val mask = alignment - 1
        val sum = offset.toLong() + mask.toLong()
        if (sum > Int.MAX_VALUE.toLong()) return -1
        return (sum and mask.toLong().inv()).toInt()
    }

    fun alignUniformOffset(
        offset: Int,
        alignment: Int = DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT,
    ): Int = alignUp(offset, alignment)

    fun alignStorageOffset(
        offset: Int,
        alignment: Int = DEFAULT_STORAGE_BUFFER_OFFSET_ALIGNMENT,
    ): Int = alignUp(offset, alignment)

    /** Total staging footprint for a full Blood XR frame across 3 in-flight frames. */
    fun bloodXrFootprint(
        uniformAlignment: Int = DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT,
    ): StagingRingFootprint {
        val align = if (isPowerOfTwo(uniformAlignment)) {
            uniformAlignment
        } else {
            DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT
        }
        val instances = alignUp(
            BLOOD_XR_MAX_INSTANCES * BLOOD_XR_INSTANCE_STRIDE_BYTES,
            align,
        )
        val descriptors = alignUp(
            BLOOD_XR_MAX_DRAW_DESCRIPTORS * BLOOD_XR_DRAW_DESCRIPTOR_BYTES,
            align,
        )
        val materials = alignUp(
            BLOOD_XR_MAX_MATERIALS * BLOOD_XR_MATERIAL_UBO_SIZE_BYTES,
            align,
        )
        val perFrame = instances + descriptors + materials
        return StagingRingFootprint(
            instancesPerFrame = instances,
            drawDescriptorsPerFrame = descriptors,
            materialUbosPerFrame = materials,
            bytesPerFrame = perFrame,
            totalBytes = perFrame * FRAMES_IN_FLIGHT,
            framesInFlight = FRAMES_IN_FLIGHT,
        )
    }
}

data class StagingRingFootprint(
    val instancesPerFrame: Int,
    val drawDescriptorsPerFrame: Int,
    val materialUbosPerFrame: Int,
    val bytesPerFrame: Int,
    val totalBytes: Int,
    val framesInFlight: Int,
)

data class StagingSlice(
    val offset: Int,
    val size: Int,
    val frameIndex: Int,
    val valid: Boolean,
)

data class FrameAllocatorState(
    val cursor: Int,
    val peak: Int,
    val allocations: Int,
    val rejected: Int,
)

/** Immutable per-frame telemetry snapshot for HUD / profiler export. */
data class StagingRingTelemetry(
    val totalCapacityBytes: Int,
    val perFrameCapacityBytes: Int,
    val frames: List<FrameAllocatorState>,
    val peakWatermarkBytes: Int,
    val overallUtilizationPercent: Double,
    val frameUtilizationPercent: List<Double>,
    val framesBegun: Long,
    val totalAllocations: Long,
    val totalRejected: Long,
    val activeFrameIndex: Int,
    val overflowed: Boolean,
)

/**
 * Kotlin mirror of the C++ [bloodxr::vulkan::StagingRing] bump allocator.
 * Not thread-safe, matching a single render thread; call [beginFrame] once per
 * submitted frame to reset that frame's region in O(1).
 */
class VulkanStagingTracker(
    totalCapacityBytes: Int,
    uniformAlignment: Int = VulkanStaging.DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT,
) {
    val totalCapacityBytes: Int = totalCapacityBytes
    val perFrameCapacityBytes: Int = totalCapacityBytes / VulkanStaging.FRAMES_IN_FLIGHT
    val defaultAlignment: Int = if (VulkanStaging.isPowerOfTwo(uniformAlignment)) {
        uniformAlignment
    } else {
        VulkanStaging.DEFAULT_UNIFORM_BUFFER_OFFSET_ALIGNMENT
    }

    private val cursors = IntArray(VulkanStaging.FRAMES_IN_FLIGHT)
    private val peaks = IntArray(VulkanStaging.FRAMES_IN_FLIGHT)
    private val allocations = IntArray(VulkanStaging.FRAMES_IN_FLIGHT)
    private val rejected = IntArray(VulkanStaging.FRAMES_IN_FLIGHT)

    private var activeFrame: Int = 0
    private var peakWatermark: Int = 0
    var framesBegun: Long = 0L
        private set
    private var totalAllocations: Long = 0L
    private var totalRejected: Long = 0L

    init {
        require(totalCapacityBytes >= 0) { "totalCapacityBytes must not be negative" }
    }

    val currentFrame: Int get() = activeFrame
    val peakWatermarkBytes: Int get() = peakWatermark
    val totalAllocationCount: Long get() = totalAllocations
    val totalRejectedCount: Long get() = totalRejected
    val overflowed: Boolean get() = totalRejected > 0L

    /**
     * Resets one frame region's bump cursor in O(1) and makes it active.
     * Returns false for an out-of-range frame index.
     */
    fun beginFrame(frameIndex: Int): Boolean {
        if (frameIndex !in 0 until VulkanStaging.FRAMES_IN_FLIGHT) return false
        activeFrame = frameIndex
        cursors[frameIndex] = 0
        framesBegun += 1L
        return true
    }

    /** Allocates inside the active frame region. */
    fun allocate(
        sizeBytes: Int,
        alignment: Int = 0,
    ): StagingSlice = allocateForFrame(sizeBytes, alignment, activeFrame)

    /** Allocates inside an explicit frame region. */
    fun allocateForFrame(
        sizeBytes: Int,
        alignment: Int = 0,
        frameIndex: Int,
    ): StagingSlice {
        if (frameIndex !in 0 until VulkanStaging.FRAMES_IN_FLIGHT) {
            return StagingSlice(0, maxOf(sizeBytes, 0), frameIndex, false)
        }
        if (sizeBytes < 0) {
            reject(frameIndex)
            return StagingSlice(0, sizeBytes, frameIndex, false)
        }
        val effectiveAlignment = if (alignment == 0) defaultAlignment else alignment
        if (!VulkanStaging.isPowerOfTwo(effectiveAlignment)) {
            reject(frameIndex)
            return StagingSlice(0, sizeBytes, frameIndex, false)
        }
        val aligned = VulkanStaging.alignUp(cursors[frameIndex], effectiveAlignment)
        if (aligned < 0 || aligned > perFrameCapacityBytes) {
            reject(frameIndex)
            return StagingSlice(0, sizeBytes, frameIndex, false)
        }
        if (sizeBytes == 0) {
            allocations[frameIndex] += 1
            totalAllocations += 1L
            return StagingSlice(aligned, 0, frameIndex, true)
        }
        val remaining = perFrameCapacityBytes - aligned
        if (sizeBytes > remaining) {
            reject(frameIndex)
            return StagingSlice(0, sizeBytes, frameIndex, false)
        }
        cursors[frameIndex] = aligned + sizeBytes
        if (cursors[frameIndex] > peaks[frameIndex]) {
            peaks[frameIndex] = cursors[frameIndex]
        }
        if (cursors[frameIndex] > peakWatermark) {
            peakWatermark = cursors[frameIndex]
        }
        allocations[frameIndex] += 1
        totalAllocations += 1L
        return StagingSlice(aligned, sizeBytes, frameIndex, true)
    }

    /** Clears all cursors and telemetry back to initial state. */
    fun reset() {
        cursors.fill(0)
        peaks.fill(0)
        allocations.fill(0)
        rejected.fill(0)
        activeFrame = 0
        peakWatermark = 0
        framesBegun = 0L
        totalAllocations = 0L
        totalRejected = 0L
    }

    fun cursor(frameIndex: Int): Int =
        if (frameIndex in 0 until VulkanStaging.FRAMES_IN_FLIGHT) cursors[frameIndex] else 0

    fun framePeak(frameIndex: Int): Int =
        if (frameIndex in 0 until VulkanStaging.FRAMES_IN_FLIGHT) peaks[frameIndex] else 0

    fun frameAllocations(frameIndex: Int): Int =
        if (frameIndex in 0 until VulkanStaging.FRAMES_IN_FLIGHT) allocations[frameIndex] else 0

    fun frameRejected(frameIndex: Int): Int =
        if (frameIndex in 0 until VulkanStaging.FRAMES_IN_FLIGHT) rejected[frameIndex] else 0

    fun frameState(frameIndex: Int): FrameAllocatorState {
        if (frameIndex !in 0 until VulkanStaging.FRAMES_IN_FLIGHT) {
            return FrameAllocatorState(0, 0, 0, 0)
        }
        return FrameAllocatorState(
            cursor = cursors[frameIndex],
            peak = peaks[frameIndex],
            allocations = allocations[frameIndex],
            rejected = rejected[frameIndex],
        )
    }

    /** Peak utilization in [0, 100] for one frame region. */
    fun utilizationPercent(frameIndex: Int): Double {
        if (frameIndex !in 0 until VulkanStaging.FRAMES_IN_FLIGHT) return 0.0
        if (perFrameCapacityBytes == 0) return 0.0
        return peaks[frameIndex].toDouble() / perFrameCapacityBytes.toDouble() * 100.0
    }

    fun overallUtilizationPercent(): Double {
        if (perFrameCapacityBytes == 0) return 0.0
        return peakWatermark.toDouble() / perFrameCapacityBytes.toDouble() * 100.0
    }

    fun remainingBytes(frameIndex: Int = activeFrame): Int {
        if (frameIndex !in 0 until VulkanStaging.FRAMES_IN_FLIGHT) return 0
        return (perFrameCapacityBytes - cursors[frameIndex]).coerceAtLeast(0)
    }

    /** Immutable telemetry snapshot; allocates only this small data holder. */
    fun snapshot(): StagingRingTelemetry {
        val frames = List(VulkanStaging.FRAMES_IN_FLIGHT) { index -> frameState(index) }
        val utilizations = List(VulkanStaging.FRAMES_IN_FLIGHT) { index ->
            utilizationPercent(index)
        }
        return StagingRingTelemetry(
            totalCapacityBytes = totalCapacityBytes,
            perFrameCapacityBytes = perFrameCapacityBytes,
            frames = frames,
            peakWatermarkBytes = peakWatermark,
            overallUtilizationPercent = overallUtilizationPercent(),
            frameUtilizationPercent = utilizations,
            framesBegun = framesBegun,
            totalAllocations = totalAllocations,
            totalRejected = totalRejected,
            activeFrameIndex = activeFrame,
            overflowed = overflowed,
        )
    }

    private fun reject(frameIndex: Int) {
        rejected[frameIndex] += 1
        totalRejected += 1L
    }
}

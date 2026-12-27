// Header-only C++20 triple-buffered Vulkan staging ring allocator for Blood Aura.
//
// Zero-stall 120 Hz frame submission on XREAL Aura (Snapdragon Reality Elite /
// X1S async warp) needs every per-frame uniform / storage / instance upload to
// live in a CPU-visible staging buffer that is never rewritten while the GPU
// still reads it. This ring keeps three independent linear bump regions
// (FRAMES_IN_FLIGHT = 3) with O(1) begin_frame() reset and zero heap use.
#ifndef BLOODXR_VULKAN_XR_STAGING_RING_HPP
#define BLOODXR_VULKAN_XR_STAGING_RING_HPP

#include <array>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace bloodxr::vulkan {

// Triple buffering hides CPU upload latency behind the X1S async warp stage.
inline constexpr std::size_t kFramesInFlight = 3;

// Vulkan's minimum alignment floor and the Aura-tuned defaults.
inline constexpr std::size_t kMinUniformBufferOffsetAlignmentFloor = 64;
inline constexpr std::size_t kDefaultUniformBufferOffsetAlignment = 256;
inline constexpr std::size_t kMinStorageBufferOffsetAlignmentFloor = 16;
inline constexpr std::size_t kDefaultStorageBufferOffsetAlignment = 64;

// Blood XR per-frame buffer workload.
inline constexpr std::size_t kBloodXrMaxInstances = 1024;
inline constexpr std::size_t kBloodXrInstanceStrideBytes = 80;
inline constexpr std::size_t kBloodXrMaxDrawDescriptors = 512;
inline constexpr std::size_t kBloodXrDrawDescriptorBytes = 32;
inline constexpr std::size_t kBloodXrMaxMaterials = 64;
inline constexpr std::size_t kBloodXrMaterialUboSizeBytes = 256;

inline constexpr std::size_t kInvalidOffset = std::numeric_limits<std::size_t>::max();

inline constexpr bool is_power_of_two(std::size_t value) noexcept {
    return value != 0 && (value & (value - 1)) == 0;
}

// Rounds offset up to the next multiple of alignment. alignment == 0 or 1 is a
// no-op; a non-power-of-two alignment is rejected via kInvalidOffset, as is
// unsigned overflow (matching Vulkan's power-of-two offset alignment rules).
inline constexpr std::size_t align_up(std::size_t offset, std::size_t alignment) noexcept {
    if (alignment <= 1) {
        return offset;
    }
    if (!is_power_of_two(alignment)) {
        return kInvalidOffset;
    }
    const std::size_t mask = alignment - 1;
    if (offset > std::numeric_limits<std::size_t>::max() - mask) {
        return kInvalidOffset;
    }
    return (offset + mask) & ~mask;
}

// Convenience wrappers for Vulkan descriptor buffer alignment rules.
inline constexpr std::size_t align_uniform_offset(
    std::size_t offset,
    std::size_t alignment = kDefaultUniformBufferOffsetAlignment) noexcept {
    return align_up(offset, alignment);
}

inline constexpr std::size_t align_storage_offset(
    std::size_t offset,
    std::size_t alignment = kDefaultStorageBufferOffsetAlignment) noexcept {
    return align_up(offset, alignment);
}

struct StagingSlice {
    std::size_t offset = 0;
    std::size_t size = 0;
    std::uint32_t frame_index = 0;
    bool valid = false;

    constexpr bool operator==(const StagingSlice&) const noexcept = default;
};

struct FrameAllocatorState {
    std::size_t cursor = 0;
    std::size_t peak = 0;
    std::size_t allocations = 0;
    std::size_t rejected = 0;

    constexpr bool operator==(const FrameAllocatorState&) const noexcept = default;
};

struct StagingRingFootprint {
    std::size_t instances_per_frame = 0;
    std::size_t draw_descriptors_per_frame = 0;
    std::size_t material_ubos_per_frame = 0;
    std::size_t bytes_per_frame = 0;
    std::size_t total_bytes = 0;
    std::size_t frames_in_flight = kFramesInFlight;

    constexpr bool operator==(const StagingRingFootprint&) const noexcept = default;
};

// Total staging footprint for a full Blood XR frame, with each sub-buffer
// aligned to the uniform offset alignment and multiplied across 3 in-flight frames.
inline constexpr StagingRingFootprint compute_blood_xr_footprint(
    std::size_t uniform_alignment = kDefaultUniformBufferOffsetAlignment) noexcept {
    StagingRingFootprint fp;
    const std::size_t align = is_power_of_two(uniform_alignment) && uniform_alignment > 0
                                  ? uniform_alignment
                                  : kDefaultUniformBufferOffsetAlignment;
    fp.instances_per_frame =
        align_up(kBloodXrMaxInstances * kBloodXrInstanceStrideBytes, align);
    fp.draw_descriptors_per_frame =
        align_up(kBloodXrMaxDrawDescriptors * kBloodXrDrawDescriptorBytes, align);
    fp.material_ubos_per_frame =
        align_up(kBloodXrMaxMaterials * kBloodXrMaterialUboSizeBytes, align);
    fp.bytes_per_frame =
        fp.instances_per_frame + fp.draw_descriptors_per_frame + fp.material_ubos_per_frame;
    fp.total_bytes = fp.bytes_per_frame * kFramesInFlight;
    fp.frames_in_flight = kFramesInFlight;
    return fp;
}

// Fixed triple-buffered linear bump allocator. Every method is allocation-free
// and O(1); the backing VkBuffer/VkDeviceMemory is owned by the caller.
class StagingRing {
public:
    static constexpr std::size_t frames_in_flight = kFramesInFlight;

    explicit constexpr StagingRing(
        std::size_t total_capacity_bytes,
        std::size_t uniform_alignment = kDefaultUniformBufferOffsetAlignment) noexcept
        : total_capacity_(total_capacity_bytes),
          per_frame_capacity_(total_capacity_bytes / kFramesInFlight),
          default_alignment_(
              is_power_of_two(uniform_alignment) && uniform_alignment > 0
                  ? uniform_alignment
                  : kDefaultUniformBufferOffsetAlignment) {}

    // Resets one frame's bump cursor in O(1). Returns false for out-of-range frames.
    constexpr bool begin_frame(std::uint32_t frame_index) noexcept {
        if (frame_index >= kFramesInFlight) {
            return false;
        }
        current_frame_ = frame_index;
        frames_[frame_index].cursor = 0;
        ++frames_begun_;
        return true;
    }

    // Allocates inside the currently active frame's region.
    constexpr StagingSlice allocate(
        std::size_t size_bytes,
        std::size_t alignment = 0) noexcept {
        return allocate_for_frame(size_bytes, alignment, current_frame_);
    }

    // Allocates inside an explicit frame region (useful for tests and warm-up).
    constexpr StagingSlice allocate_for_frame(
        std::size_t size_bytes,
        std::size_t alignment,
        std::uint32_t frame_index) noexcept {
        StagingSlice slice;
        slice.size = size_bytes;
        slice.frame_index = frame_index;
        if (frame_index >= kFramesInFlight) {
            return slice;
        }
        FrameAllocatorState& frame = frames_[frame_index];
        const std::size_t effective_alignment = alignment == 0 ? default_alignment_ : alignment;
        if (size_bytes == 0) {
            // Zero-byte slices succeed without consuming capacity.
            const std::size_t aligned = align_up(frame.cursor, effective_alignment);
            if (aligned == kInvalidOffset || aligned > per_frame_capacity_) {
                ++frame.rejected;
                ++total_rejected_;
                return slice;
            }
            slice.offset = aligned;
            slice.valid = true;
            ++frame.allocations;
            ++total_allocations_;
            return slice;
        }
        if (!is_power_of_two(effective_alignment)) {
            ++frame.rejected;
            ++total_rejected_;
            return slice;
        }
        const std::size_t aligned = align_up(frame.cursor, effective_alignment);
        if (aligned == kInvalidOffset || aligned > per_frame_capacity_) {
            ++frame.rejected;
            ++total_rejected_;
            return slice;
        }
        const std::size_t remaining = per_frame_capacity_ - aligned;
        if (size_bytes > remaining) {
            ++frame.rejected;
            ++total_rejected_;
            return slice;
        }
        slice.offset = aligned;
        slice.valid = true;
        frame.cursor = aligned + size_bytes;
        if (frame.cursor > frame.peak) {
            frame.peak = frame.cursor;
        }
        if (frame.cursor > peak_watermark_) {
            peak_watermark_ = frame.cursor;
        }
        ++frame.allocations;
        ++total_allocations_;
        return slice;
    }

    // Clears all frame cursors and telemetry back to initial conditions.
    constexpr void reset() noexcept {
        for (auto& frame : frames_) {
            frame = FrameAllocatorState{};
        }
        current_frame_ = 0;
        peak_watermark_ = 0;
        frames_begun_ = 0;
        total_allocations_ = 0;
        total_rejected_ = 0;
    }

    constexpr std::size_t total_capacity() const noexcept { return total_capacity_; }
    constexpr std::size_t per_frame_capacity() const noexcept { return per_frame_capacity_; }
    constexpr std::size_t default_alignment() const noexcept { return default_alignment_; }
    constexpr std::size_t peak_watermark() const noexcept { return peak_watermark_; }
    constexpr std::size_t frames_begun() const noexcept { return frames_begun_; }
    constexpr std::size_t total_allocations() const noexcept { return total_allocations_; }
    constexpr std::size_t total_rejected() const noexcept { return total_rejected_; }
    constexpr std::uint32_t current_frame() const noexcept { return current_frame_; }

    constexpr std::size_t cursor(std::uint32_t frame_index) const noexcept {
        return frame_index < kFramesInFlight ? frames_[frame_index].cursor : 0;
    }

    constexpr std::size_t frame_peak(std::uint32_t frame_index) const noexcept {
        return frame_index < kFramesInFlight ? frames_[frame_index].peak : 0;
    }

    constexpr std::size_t frame_allocations(std::uint32_t frame_index) const noexcept {
        return frame_index < kFramesInFlight ? frames_[frame_index].allocations : 0;
    }

    constexpr std::size_t frame_rejected(std::uint32_t frame_index) const noexcept {
        return frame_index < kFramesInFlight ? frames_[frame_index].rejected : 0;
    }

    constexpr const FrameAllocatorState& frame_state(std::uint32_t frame_index) const noexcept {
        return frames_[frame_index < kFramesInFlight ? frame_index : 0];
    }

    // Peak utilization in [0, 1] for one frame region.
    constexpr double utilization(std::uint32_t frame_index) const noexcept {
        if (frame_index >= kFramesInFlight || per_frame_capacity_ == 0) {
            return 0.0;
        }
        return static_cast<double>(frames_[frame_index].peak) /
               static_cast<double>(per_frame_capacity_);
    }

    constexpr double overall_utilization() const noexcept {
        if (per_frame_capacity_ == 0) {
            return 0.0;
        }
        return static_cast<double>(peak_watermark_) /
               static_cast<double>(per_frame_capacity_);
    }

private:
    std::size_t total_capacity_ = 0;
    std::size_t per_frame_capacity_ = 0;
    std::size_t default_alignment_ = kDefaultUniformBufferOffsetAlignment;
    std::array<FrameAllocatorState, kFramesInFlight> frames_{};
    std::size_t peak_watermark_ = 0;
    std::size_t frames_begun_ = 0;
    std::size_t total_allocations_ = 0;
    std::size_t total_rejected_ = 0;
    std::uint32_t current_frame_ = 0;
};

}  // namespace bloodxr::vulkan

#endif  // BLOODXR_VULKAN_XR_STAGING_RING_HPP

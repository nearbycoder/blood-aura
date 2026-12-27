// Header-only C++20 instanced mesh batcher and sort-key draw-call coalescer
// for Blood XR's 120 Hz Vulkan renderer on XREAL Aura.
//
// Every submitted instance is reduced to one 64-bit packed render key:
//
//   [renderPass:2 | blendMode:2 | materialId:16 | meshId:16 | depthQuantized:16 | flags:12]
//    63          62 61        60 59               44 43            28 27                 12 11       0
//
// Sorting ascending by the raw uint64_t key produces the draw order the
// Snapdragon Reality Elite Adreno GPU wants:
//   * renderPass ascending (color pass before overlay/UI passes),
//   * blendMode ascending (opaque -> alpha blend -> additive),
//   * materialId then meshId ascending so identical draw state is contiguous,
//   * depth ascending (front-to-back) for opaque geometry to maximize early-Z,
//   * depth descending (back-to-front) for alpha/additive geometry. Transparent
//     modes store the bitwise complement of the quantized depth inside the key
//     so a single integer ascending sort yields back-to-front ordering.
//
// Fixed-capacity storage means zero heap allocations per frame. Contiguous
// runs sharing (renderPass, blendMode, materialId, meshId) collapse into one
// BxrDrawBatch suitable for a single vkCmdDrawIndexed(..., instanceCount, ...).
#ifndef BLOODXR_PERF_BXR_MESH_BATCHER_HPP
#define BLOODXR_PERF_BXR_MESH_BATCHER_HPP

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>

namespace bloodxr::perf {

// Bit layout constants (mirrored bit-for-bit by Kotlin's BxrSortKey).
inline constexpr std::uint32_t kSortKeyRenderPassShift = 62;
inline constexpr std::uint32_t kSortKeyBlendModeShift = 60;
inline constexpr std::uint32_t kSortKeyMaterialIdShift = 44;
inline constexpr std::uint32_t kSortKeyMeshIdShift = 28;
inline constexpr std::uint32_t kSortKeyDepthShift = 12;
inline constexpr std::uint32_t kSortKeyFlagsShift = 0;

inline constexpr std::uint64_t kSortKeyRenderPassMask = 0x3ULL;
inline constexpr std::uint64_t kSortKeyBlendModeMask = 0x3ULL;
inline constexpr std::uint64_t kSortKeyMaterialIdMask = 0xFFFFULL;
inline constexpr std::uint64_t kSortKeyMeshIdMask = 0xFFFFULL;
inline constexpr std::uint64_t kSortKeyDepthMask = 0xFFFFULL;
inline constexpr std::uint64_t kSortKeyFlagsMask = 0x0FFFULL;

inline constexpr std::uint16_t kSortKeyMaxDepth = 0xFFFFu;
inline constexpr std::uint16_t kSortKeyMaxFlags = 0x0FFFu;

// Bits [63:28] identify a coalescable draw group (render pass, blend mode,
// material, mesh). Bits [27:0] carry per-instance depth/flags ordering.
inline constexpr std::uint32_t kSortKeyGroupShift = 28;

enum class BxrBlendMode : std::uint8_t {
    kOpaque = 0,
    kAlphaBlend = 1,
    kAdditive = 2,
    kReserved = 3,
};

inline constexpr std::uint8_t kBlendModeOpaque = 0;
inline constexpr std::uint8_t kBlendModeAlphaBlend = 1;
inline constexpr std::uint8_t kBlendModeAdditive = 2;
inline constexpr std::uint8_t kBlendModeReserved = 3;

inline constexpr bool blend_mode_is_transparent(BxrBlendMode mode) noexcept {
    return static_cast<std::uint8_t>(mode) != kBlendModeOpaque;
}

inline constexpr BxrBlendMode blend_mode_from_code(std::uint8_t code) noexcept {
    return static_cast<BxrBlendMode>(code & 0x3u);
}

// Decoded logical fields of a packed sort key. depthQuantized is always the
// logical value supplied to pack_sort_key (0 = near, 65535 = far), regardless
// of the on-key depth complement used for transparent blend modes.
struct BxrSortKeyFields {
    std::uint8_t renderPass = 0;
    BxrBlendMode blendMode = BxrBlendMode::kOpaque;
    std::uint16_t materialId = 0;
    std::uint16_t meshId = 0;
    std::uint16_t depthQuantized = 0;
    std::uint16_t flags = 0;

    constexpr bool operator==(const BxrSortKeyFields&) const noexcept = default;
};

// Packs logical fields into the 64-bit render key. For transparent blend modes
// (alpha/additive/reserved) the quantized depth is complemented in place so
// ascending uint64_t order is back-to-front. Out-of-range fields are masked.
inline constexpr std::uint64_t pack_sort_key(
    std::uint8_t renderPass,
    BxrBlendMode blendMode,
    std::uint16_t materialId,
    std::uint16_t meshId,
    std::uint16_t depthQuantized,
    std::uint16_t flags = 0) noexcept {
    const std::uint32_t rp =
        static_cast<std::uint32_t>(renderPass) & static_cast<std::uint32_t>(kSortKeyRenderPassMask);
    const std::uint32_t bm =
        static_cast<std::uint32_t>(blendMode) & static_cast<std::uint32_t>(kSortKeyBlendModeMask);
    const std::uint32_t depth = static_cast<std::uint32_t>(depthQuantized) & 0xFFFFu;
    const std::uint32_t storedDepth = (bm == kBlendModeOpaque) ? depth : (0xFFFFu - depth);
    const std::uint64_t key =
        (static_cast<std::uint64_t>(rp) << kSortKeyRenderPassShift) |
        (static_cast<std::uint64_t>(bm) << kSortKeyBlendModeShift) |
        (static_cast<std::uint64_t>(materialId) << kSortKeyMaterialIdShift) |
        (static_cast<std::uint64_t>(meshId) << kSortKeyMeshIdShift) |
        (static_cast<std::uint64_t>(storedDepth) << kSortKeyDepthShift) |
        (static_cast<std::uint64_t>(flags) & kSortKeyFlagsMask);
    return key;
}

// Extracts the raw encoded render-pass field (bits [63:62]).
inline constexpr std::uint8_t sort_key_render_pass(std::uint64_t sortKey) noexcept {
    return static_cast<std::uint8_t>(
        (sortKey >> kSortKeyRenderPassShift) & kSortKeyRenderPassMask);
}

// Extracts the encoded blend-mode field (bits [61:60]).
inline constexpr BxrBlendMode sort_key_blend_mode(std::uint64_t sortKey) noexcept {
    return blend_mode_from_code(static_cast<std::uint8_t>(
        (sortKey >> kSortKeyBlendModeShift) & kSortKeyBlendModeMask));
}

// Extracts the material id field (bits [59:44]).
inline constexpr std::uint16_t sort_key_material_id(std::uint64_t sortKey) noexcept {
    return static_cast<std::uint16_t>(
        (sortKey >> kSortKeyMaterialIdShift) & kSortKeyMaterialIdMask);
}

// Extracts the mesh id field (bits [43:28]).
inline constexpr std::uint16_t sort_key_mesh_id(std::uint64_t sortKey) noexcept {
    return static_cast<std::uint16_t>(
        (sortKey >> kSortKeyMeshIdShift) & kSortKeyMeshIdMask);
}

// Extracts the raw on-key depth field (bits [27:12]) without un-complementing.
inline constexpr std::uint16_t sort_key_encoded_depth(std::uint64_t sortKey) noexcept {
    return static_cast<std::uint16_t>(
        (sortKey >> kSortKeyDepthShift) & kSortKeyDepthMask);
}

// Extracts the logical depth (0 = near, 65535 = far) decoded for the blend mode.
inline constexpr std::uint16_t sort_key_depth(std::uint64_t sortKey) noexcept {
    const std::uint32_t encoded = sort_key_encoded_depth(sortKey);
    const bool transparent =
        (sort_key_blend_mode(sortKey) != BxrBlendMode::kOpaque);
    return static_cast<std::uint16_t>(
        transparent ? (0xFFFFu - encoded) : encoded);
}

// Extracts the 12-bit flags field (bits [11:0]).
inline constexpr std::uint16_t sort_key_flags(std::uint64_t sortKey) noexcept {
    return static_cast<std::uint16_t>(sortKey & kSortKeyFlagsMask);
}

// Extracts the coalescing group bits [63:28].
inline constexpr std::uint64_t sort_key_group(std::uint64_t sortKey) noexcept {
    return sortKey >> kSortKeyGroupShift;
}

// Unpacks all logical fields from a 64-bit render key.
inline constexpr BxrSortKeyFields unpack_sort_key(std::uint64_t sortKey) noexcept {
    BxrSortKeyFields fields{};
    fields.renderPass = sort_key_render_pass(sortKey);
    fields.blendMode = sort_key_blend_mode(sortKey);
    fields.materialId = sort_key_material_id(sortKey);
    fields.meshId = sort_key_mesh_id(sortKey);
    fields.depthQuantized = sort_key_depth(sortKey);
    fields.flags = sort_key_flags(sortKey);
    return fields;
}

// Quantizes normalized linear depth [0, 1] (0 = near, 1 = far) to 16 bits.
// NaN maps to the far plane so a broken instance cannot poison early-Z.
inline constexpr std::uint16_t quantize_depth(float normalizedDepth) noexcept {
    if (normalizedDepth != normalizedDepth) {
        return kSortKeyMaxDepth;
    }
    if (!(normalizedDepth > 0.0f)) {
        return 0u;
    }
    if (normalizedDepth >= 1.0f) {
        return kSortKeyMaxDepth;
    }
    return static_cast<std::uint16_t>(normalizedDepth * 65535.0f + 0.5f);
}

// Converts a quantized depth back to normalized [0, 1] float.
inline constexpr float dequantize_depth(std::uint16_t depthQuantized) noexcept {
    return static_cast<float>(depthQuantized) * (1.0f / 65535.0f);
}

// Compact instanced draw batch. One vkCmdDrawIndexed call per batch draws
// instances [firstInstance, firstInstance + instanceCount) of the sorted list.
struct BxrDrawBatch {
    std::uint16_t meshId = 0;
    std::uint16_t materialId = 0;
    BxrBlendMode blendMode = BxrBlendMode::kOpaque;
    std::uint32_t firstInstance = 0;
    std::uint32_t instanceCount = 0;
    std::uint8_t renderPass = 0;

    constexpr bool operator==(const BxrDrawBatch&) const noexcept = default;
};

// One submitted instance: packed render key plus an opaque payload (typically
// the index into the per-frame instance/transform SSBO). sequence preserves
// deterministic submission order for identical keys.
struct BxrMeshInstance {
    std::uint64_t sortKey = 0;
    std::uint32_t payload = 0;
    std::uint32_t sequence = 0;

    constexpr bool operator==(const BxrMeshInstance&) const noexcept = default;
};

template <std::size_t MaxInstances = 1024, std::size_t MaxBatches = 128>
class BxrMeshBatcher {
public:
    static_assert(MaxInstances > 0, "BxrMeshBatcher requires at least one instance slot");
    static_assert(MaxBatches > 0, "BxrMeshBatcher requires at least one batch slot");
    static_assert(MaxInstances <= 0xFFFFFFFFULL, "firstInstance is a 32-bit index");

    static constexpr std::size_t kMaxInstances = MaxInstances;
    static constexpr std::size_t kMaxBatches = MaxBatches;

    // Clears queued instances, built batches and all per-frame telemetry.
    void reset() noexcept {
        instanceCount_ = 0;
        batchCount_ = 0;
        submissionCount_ = 0;
        rejectedInstanceCount_ = 0;
        nextSequence_ = 0;
        clearBatchStats();
    }

    // Submits an instance described by logical fields; packs its sort key.
    bool submit(
        std::uint8_t renderPass,
        BxrBlendMode blendMode,
        std::uint16_t materialId,
        std::uint16_t meshId,
        std::uint16_t depthQuantized,
        std::uint16_t flags = 0,
        std::uint32_t payload = 0) noexcept {
        return append_instance(
            pack_sort_key(renderPass, blendMode, materialId, meshId, depthQuantized, flags),
            payload);
    }

    // Submits an instance whose sort key was packed by the caller.
    bool submit_key(std::uint64_t sortKey, std::uint32_t payload = 0) noexcept {
        return append_instance(sortKey, payload);
    }

    // Sorts queued instances ascending by uint64_t render key and coalesces
    // contiguous draw groups into compact batches. Returns stored batch count;
    // if more than MaxBatches runs exist, the excess is counted in
    // batch_overflow_count() and only the first MaxBatches batches are stored.
    std::size_t build_batches() noexcept {
        batchCount_ = 0;
        clearBatchStats();
        if (instanceCount_ == 0) {
            drawCallReductionRatio_ = 0.0;
            return 0;
        }

        std::sort(
            instances_.begin(),
            instances_.begin() + static_cast<std::ptrdiff_t>(instanceCount_),
            [](const BxrMeshInstance& lhs, const BxrMeshInstance& rhs) noexcept {
                if (lhs.sortKey != rhs.sortKey) {
                    return lhs.sortKey < rhs.sortKey;
                }
                return lhs.sequence < rhs.sequence;
            });

        std::size_t index = 0;
        while (index < instanceCount_) {
            const std::uint64_t group = sort_key_group(instances_[index].sortKey);
            std::size_t end = index + 1;
            while (end < instanceCount_ &&
                   sort_key_group(instances_[end].sortKey) == group) {
                ++end;
            }

            const BxrSortKeyFields fields = unpack_sort_key(instances_[index].sortKey);
            const std::size_t runLength = end - index;
            if (blend_mode_is_transparent(fields.blendMode)) {
                transparentInstanceCount_ += runLength;
            } else {
                opaqueInstanceCount_ += runLength;
            }
            ++totalBatchRunCount_;

            if (batchCount_ < MaxBatches) {
                BxrDrawBatch& batch = batches_[batchCount_];
                batch.meshId = fields.meshId;
                batch.materialId = fields.materialId;
                batch.blendMode = fields.blendMode;
                batch.firstInstance = static_cast<std::uint32_t>(index);
                batch.instanceCount = static_cast<std::uint32_t>(runLength);
                batch.renderPass = fields.renderPass;
                ++batchCount_;
                if (blend_mode_is_transparent(fields.blendMode)) {
                    ++transparentBatchCount_;
                } else {
                    ++opaqueBatchCount_;
                }
            } else {
                ++batchOverflowCount_;
            }
            index = end;
        }

        drawCallReductionRatio_ =
            1.0 - static_cast<double>(batchCount_) / static_cast<double>(instanceCount_);
        if (drawCallReductionRatio_ < 0.0) {
            drawCallReductionRatio_ = 0.0;
        } else if (drawCallReductionRatio_ > 1.0) {
            drawCallReductionRatio_ = 1.0;
        }
        return batchCount_;
    }

    // Queued (and after build_batches(), sorted) instance storage.
    const BxrMeshInstance* instances() const noexcept { return instances_.data(); }
    std::size_t instance_count() const noexcept { return instanceCount_; }
    const BxrMeshInstance* instance_at(std::size_t index) const noexcept {
        return index < instanceCount_ ? &instances_[index] : nullptr;
    }

    // Built batch storage.
    const BxrDrawBatch* batches() const noexcept { return batches_.data(); }
    std::size_t batch_count() const noexcept { return batchCount_; }
    const BxrDrawBatch* batch_at(std::size_t index) const noexcept {
        return index < batchCount_ ? &batches_[index] : nullptr;
    }

    // Telemetry.
    std::size_t submission_count() const noexcept { return submissionCount_; }
    std::size_t rejected_instance_count() const noexcept { return rejectedInstanceCount_; }
    std::size_t total_batch_run_count() const noexcept { return totalBatchRunCount_; }
    std::size_t batch_overflow_count() const noexcept { return batchOverflowCount_; }
    std::size_t opaque_instance_count() const noexcept { return opaqueInstanceCount_; }
    std::size_t transparent_instance_count() const noexcept {
        return transparentInstanceCount_;
    }
    std::size_t opaque_batch_count() const noexcept { return opaqueBatchCount_; }
    std::size_t transparent_batch_count() const noexcept { return transparentBatchCount_; }
    bool overflowed() const noexcept {
        return rejectedInstanceCount_ != 0 || batchOverflowCount_ != 0;
    }

    // Fraction of draw calls eliminated versus one draw per instance:
    // 1 - drawBatches / instances, clamped to [0, 1]; 0 when empty.
    double draw_call_reduction_ratio() const noexcept { return drawCallReductionRatio_; }

private:
    bool append_instance(std::uint64_t sortKey, std::uint32_t payload) noexcept {
        ++submissionCount_;
        if (instanceCount_ >= MaxInstances) {
            ++rejectedInstanceCount_;
            return false;
        }
        instances_[instanceCount_] =
            BxrMeshInstance{sortKey, payload, nextSequence_};
        ++nextSequence_;
        ++instanceCount_;
        return true;
    }

    void clearBatchStats() noexcept {
        totalBatchRunCount_ = 0;
        batchOverflowCount_ = 0;
        opaqueInstanceCount_ = 0;
        transparentInstanceCount_ = 0;
        opaqueBatchCount_ = 0;
        transparentBatchCount_ = 0;
        drawCallReductionRatio_ = 0.0;
    }

    std::array<BxrMeshInstance, MaxInstances> instances_{};
    std::array<BxrDrawBatch, MaxBatches> batches_{};

    std::size_t instanceCount_ = 0;
    std::size_t batchCount_ = 0;
    std::size_t submissionCount_ = 0;
    std::size_t rejectedInstanceCount_ = 0;
    std::size_t totalBatchRunCount_ = 0;
    std::size_t batchOverflowCount_ = 0;
    std::size_t opaqueInstanceCount_ = 0;
    std::size_t transparentInstanceCount_ = 0;
    std::size_t opaqueBatchCount_ = 0;
    std::size_t transparentBatchCount_ = 0;
    std::uint32_t nextSequence_ = 0;
    double drawCallReductionRatio_ = 0.0;
};

}  // namespace bloodxr::perf

#endif  // BLOODXR_PERF_BXR_MESH_BATCHER_HPP

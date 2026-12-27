// Header-only C++20 translucent additive-optics glass-pane sorter for
// Blood XR's 120 Hz Vulkan renderer on XREAL Aura.
//
// Every spatial glass pane is reduced to one 32-bit packed sort key:
//
//   [blendBucket:2 | storedDepth:16 | materialId:8 | layer:6]
//    31        30 29              14 13          6 5       0
//
// Sorting ascending by the raw uint32_t key produces the exact draw order:
//   * blendBucket ascending: opaque -> additive-glass -> alpha-glass,
//   * depth ascending in key space: opaque panes keep their quantized
//     view-space depth (front-to-back for early-Z), while additive and
//     alpha-glass panes store the bitwise complement so ascending key order
//     is back-to-front,
//   * materialId then layer ascending as a deterministic state/panel
//     tie-breaker.
//
// RadixGlassSorter performs an LSD radix sort over the full 32-bit key with
// 8-bit passes (two passes per 16-bit half) using fixed member arrays only:
// zero heap allocations per frame, O(N) time for N <= MaxPanes, and a stable
// order so equal keys preserve submission sequence.
#ifndef BLOODXR_PERF_XR_GLASS_SORTER_HPP
#define BLOODXR_PERF_XR_GLASS_SORTER_HPP

#include <array>
#include <cstddef>
#include <cstdint>
#include <utility>

namespace bloodxr::perf {

// Bit layout constants for the packed glass-pane key.
inline constexpr std::uint32_t kGlassBucketShift = 30;
inline constexpr std::uint32_t kGlassDepthShift = 14;
inline constexpr std::uint32_t kGlassTieShift = 0;
inline constexpr std::uint32_t kGlassMaterialShift = 6;
inline constexpr std::uint32_t kGlassLayerShift = 0;

inline constexpr std::uint32_t kGlassBucketMask = 0x3u;
inline constexpr std::uint32_t kGlassDepthMask = 0xFFFFu;
inline constexpr std::uint32_t kGlassTieMask = 0x3FFFu;
inline constexpr std::uint32_t kGlassMaterialMask = 0xFFu;
inline constexpr std::uint32_t kGlassLayerMask = 0x3Fu;

inline constexpr std::uint16_t kGlassMaxDepth = 0xFFFFu;

enum class GlassBlendBucket : std::uint8_t {
    kOpaque = 0,
    kAdditive = 1,
    kAlphaGlass = 2,
    kReserved = 3,
};

inline constexpr std::uint8_t kGlassBucketOpaque = 0;
inline constexpr std::uint8_t kGlassBucketAdditive = 1;
inline constexpr std::uint8_t kGlassBucketAlphaGlass = 2;

inline constexpr bool glass_bucket_is_translucent(GlassBlendBucket bucket) noexcept {
    return static_cast<std::uint8_t>(bucket) != kGlassBucketOpaque;
}

// Reserved encodings fold into the alpha-glass bucket so the primary ordering
// invariant (opaque -> additive -> alpha-glass) always holds.
inline constexpr std::uint8_t glass_bucket_code(GlassBlendBucket bucket) noexcept {
    const std::uint8_t code = static_cast<std::uint8_t>(bucket);
    return code <= kGlassBucketAlphaGlass ? code : kGlassBucketAlphaGlass;
}

inline constexpr GlassBlendBucket glass_bucket_from_code(std::uint8_t code) noexcept {
    switch (code & 0x3u) {
        case kGlassBucketOpaque:
            return GlassBlendBucket::kOpaque;
        case kGlassBucketAdditive:
            return GlassBlendBucket::kAdditive;
        default:
            return GlassBlendBucket::kAlphaGlass;
    }
}

// Quantizes normalized view-space depth [0, 1] (0 = near, 1 = far) to 16
// bits, matching bxr_mesh_batcher's clamping contract:
//   * NaN and +Inf map to the far plane,
//   * negative values and -Inf map to the near plane,
//   * finite values >= 1 map to the far plane.
inline constexpr std::uint16_t quantize_glass_depth(float normalizedDepth) noexcept {
    if (normalizedDepth != normalizedDepth) {
        return kGlassMaxDepth;
    }
    if (!(normalizedDepth > 0.0f)) {
        return 0u;
    }
    if (normalizedDepth >= 1.0f) {
        return kGlassMaxDepth;
    }
    return static_cast<std::uint16_t>(normalizedDepth * 65535.0f + 0.5f);
}

inline constexpr float dequantize_glass_depth(std::uint16_t depthQuantized) noexcept {
    return static_cast<float>(depthQuantized) * (1.0f / 65535.0f);
}

// Packed glass-pane sort key. Stored depth is complemented for translucent
// buckets (additive and alpha-glass) so ascending key order is back-to-front.
struct GlassPaneKey {
    std::uint32_t sortKey = 0;

    static constexpr GlassPaneKey pack_quantized(
        GlassBlendBucket blendBucket,
        std::uint16_t quantizedDepth,
        std::uint8_t materialId = 0,
        std::uint8_t layer = 0) noexcept {
        const std::uint32_t bucket =
            static_cast<std::uint32_t>(glass_bucket_code(blendBucket)) &
            kGlassBucketMask;
        const std::uint32_t depth =
            static_cast<std::uint32_t>(quantizedDepth) & kGlassDepthMask;
        const std::uint32_t storedDepth =
            (bucket == kGlassBucketOpaque) ? depth : (kGlassMaxDepth - depth);
        const std::uint32_t tie =
            ((static_cast<std::uint32_t>(materialId) & kGlassMaterialMask)
             << kGlassMaterialShift) |
            (static_cast<std::uint32_t>(layer) & kGlassLayerMask);
        const std::uint32_t key =
            (bucket << kGlassBucketShift) |
            (storedDepth << kGlassDepthShift) |
            ((tie & kGlassTieMask) << kGlassTieShift);
        return GlassPaneKey{key};
    }

    static constexpr GlassPaneKey pack(
        GlassBlendBucket blendBucket,
        float normalizedDepth,
        std::uint8_t materialId = 0,
        std::uint8_t layer = 0) noexcept {
        return pack_quantized(
            blendBucket,
            quantize_glass_depth(normalizedDepth),
            materialId,
            layer);
    }

    constexpr GlassBlendBucket bucket() const noexcept {
        return glass_bucket_from_code(static_cast<std::uint8_t>(
            (sortKey >> kGlassBucketShift) & kGlassBucketMask));
    }

    // Raw on-key depth (complemented for translucent buckets).
    constexpr std::uint16_t encoded_depth() const noexcept {
        return static_cast<std::uint16_t>(
            (sortKey >> kGlassDepthShift) & kGlassDepthMask);
    }

    // Logical quantized depth (0 = near, 65535 = far).
    constexpr std::uint16_t depth() const noexcept {
        const std::uint32_t encoded = encoded_depth();
        return static_cast<std::uint16_t>(
            bucket() == GlassBlendBucket::kOpaque
                ? encoded
                : (kGlassMaxDepth - encoded));
    }

    constexpr std::uint8_t material_id() const noexcept {
        return static_cast<std::uint8_t>(
            (sortKey >> (kGlassTieShift + kGlassMaterialShift)) &
            kGlassMaterialMask);
    }

    constexpr std::uint8_t layer() const noexcept {
        return static_cast<std::uint8_t>(
            (sortKey >> (kGlassTieShift + kGlassLayerShift)) &
            kGlassLayerMask);
    }

    constexpr std::uint16_t tie_breaker() const noexcept {
        return static_cast<std::uint16_t>(
            (sortKey >> kGlassTieShift) & kGlassTieMask);
    }

    constexpr bool is_translucent() const noexcept {
        return glass_bucket_is_translucent(bucket());
    }

    constexpr bool operator==(const GlassPaneKey&) const noexcept = default;
};

inline constexpr GlassPaneKey pack_glass_pane_key(
    GlassBlendBucket blendBucket,
    float normalizedDepth,
    std::uint8_t materialId = 0,
    std::uint8_t layer = 0) noexcept {
    return GlassPaneKey::pack(blendBucket, normalizedDepth, materialId, layer);
}

inline constexpr GlassPaneKey pack_glass_pane_key_quantized(
    GlassBlendBucket blendBucket,
    std::uint16_t quantizedDepth,
    std::uint8_t materialId = 0,
    std::uint8_t layer = 0) noexcept {
    return GlassPaneKey::pack_quantized(
        blendBucket, quantizedDepth, materialId, layer);
}

inline constexpr GlassBlendBucket glass_key_bucket(GlassPaneKey key) noexcept {
    return key.bucket();
}

inline constexpr std::uint16_t glass_key_encoded_depth(GlassPaneKey key) noexcept {
    return key.encoded_depth();
}

inline constexpr std::uint16_t glass_key_depth(GlassPaneKey key) noexcept {
    return key.depth();
}

inline constexpr std::uint8_t glass_key_material_id(GlassPaneKey key) noexcept {
    return key.material_id();
}

inline constexpr std::uint8_t glass_key_layer(GlassPaneKey key) noexcept {
    return key.layer();
}

inline constexpr std::uint16_t glass_key_tie_breaker(GlassPaneKey key) noexcept {
    return key.tie_breaker();
}

// One sortable glass pane: packed key plus opaque payload (typically the
// index into the per-frame pane/transform SSBO) and submission sequence.
struct GlassPaneEntry {
    GlassPaneKey key{};
    std::uint32_t payload = 0;
    std::uint32_t sequence = 0;

    constexpr bool operator==(const GlassPaneEntry&) const noexcept = default;
};

// Shader/blend state-transition telemetry across an ordered pane stream.
struct GlassStateSwitchStats {
    std::uint32_t shaderSwitches = 0;
    std::uint32_t blendSwitches = 0;
    std::uint32_t totalSwitches = 0;
    std::uint32_t paneCount = 0;

    constexpr bool operator==(const GlassStateSwitchStats&) const noexcept = default;
};

// Counts adjacent shader (materialId) and blend-bucket transitions. Sorting
// opaque -> additive -> alpha-glass with material tie-breakers collapses the
// blend switches to the bucket boundaries and groups identical materials.
inline constexpr GlassStateSwitchStats count_state_switches(
    const GlassPaneEntry* panes,
    std::size_t count) noexcept {
    GlassStateSwitchStats stats{};
    if (panes == nullptr || count == 0) {
        return stats;
    }
    stats.paneCount = static_cast<std::uint32_t>(count);

    std::uint8_t previousMaterial = panes[0].key.material_id();
    GlassBlendBucket previousBucket = panes[0].key.bucket();
    for (std::size_t i = 1; i < count; ++i) {
        const std::uint8_t material = panes[i].key.material_id();
        const GlassBlendBucket bucket = panes[i].key.bucket();
        const bool shaderChanged = material != previousMaterial;
        const bool blendChanged = bucket != previousBucket;
        if (shaderChanged) {
            ++stats.shaderSwitches;
        }
        if (blendChanged) {
            ++stats.blendSwitches;
        }
        if (shaderChanged || blendChanged) {
            ++stats.totalSwitches;
        }
        previousMaterial = material;
        previousBucket = bucket;
    }
    return stats;
}

// Fixed-capacity counting/radix sorter for translucent additive-optics glass
// panes. All storage is embedded in the object: zero heap allocations.
template <std::size_t MaxPanes = 1024>
class RadixGlassSorter {
public:
    static_assert(MaxPanes > 0, "RadixGlassSorter requires at least one pane slot");
    static_assert(MaxPanes <= 0xFFFFFFFFULL, "pane index is a 32-bit counter");

    static constexpr std::size_t kMaxPanes = MaxPanes;
    static constexpr std::size_t kRadixBins = 256;
    static constexpr std::size_t kRadixPasses = 4;  // 4 x 8-bit covers uint32_t

    // Clears queued panes and all per-frame telemetry.
    void reset() noexcept {
        count_ = 0;
        submissionCount_ = 0;
        rejectedCount_ = 0;
        sortCount_ = 0;
        nextSequence_ = 0;
        sorted_ = false;
    }

    // Submits a pre-packed key. Returns false and counts a rejection once the
    // fixed capacity is reached (callers may keep submitting; panes clamp to
    // MaxPanes and the first MaxPanes accepted entries are retained).
    bool push_key(GlassPaneKey key, std::uint32_t payload = 0) noexcept {
        ++submissionCount_;
        if (count_ >= MaxPanes) {
            ++rejectedCount_;
            return false;
        }
        entries_[count_] = GlassPaneEntry{key, payload, nextSequence_};
        ++nextSequence_;
        ++count_;
        sorted_ = false;
        return true;
    }

    // Submits a pane described by logical fields; packs its 32-bit key.
    bool push(
        GlassBlendBucket blendBucket,
        float normalizedDepth,
        std::uint8_t materialId = 0,
        std::uint8_t layer = 0,
        std::uint32_t payload = 0) noexcept {
        return push_key(
            pack_glass_pane_key(blendBucket, normalizedDepth, materialId, layer),
            payload);
    }

    bool push_quantized(
        GlassBlendBucket blendBucket,
        std::uint16_t quantizedDepth,
        std::uint8_t materialId = 0,
        std::uint8_t layer = 0,
        std::uint32_t payload = 0) noexcept {
        return push_key(
            pack_glass_pane_key_quantized(
                blendBucket, quantizedDepth, materialId, layer),
            payload);
    }

    bool submit(
        GlassBlendBucket blendBucket,
        float normalizedDepth,
        std::uint8_t materialId = 0,
        std::uint8_t layer = 0,
        std::uint32_t payload = 0) noexcept {
        return push(blendBucket, normalizedDepth, materialId, layer, payload);
    }

    bool submit_key(GlassPaneKey key, std::uint32_t payload = 0) noexcept {
        return push_key(key, payload);
    }

    // Stable LSD radix sort over the full 32-bit packed key (8-bit passes).
    // Double-buffered fixed arrays keep the result in entries_ with zero heap
    // allocations. Returns the sorted pane count.
    std::size_t sort() noexcept {
        if (count_ > 1) {
            GlassPaneEntry* src = entries_.data();
            GlassPaneEntry* dst = scratch_.data();
            for (std::uint32_t pass = 0; pass < kRadixPasses; ++pass) {
                const std::uint32_t shift = pass * 8u;
                for (std::uint32_t i = 0; i < kRadixBins; ++i) {
                    counts_[i] = 0;
                }
                for (std::size_t i = 0; i < count_; ++i) {
                    const std::uint32_t digit =
                        (src[i].key.sortKey >> shift) & 0xFFu;
                    ++counts_[digit];
                }
                std::uint32_t running = 0;
                for (std::uint32_t i = 0; i < kRadixBins; ++i) {
                    const std::uint32_t binCount = counts_[i];
                    counts_[i] = running;
                    running += binCount;
                }
                for (std::size_t i = 0; i < count_; ++i) {
                    const std::uint32_t digit =
                        (src[i].key.sortKey >> shift) & 0xFFu;
                    dst[counts_[digit]++] = src[i];
                }
                std::swap(src, dst);
            }
            // Four passes return src to entries_; keep a safety copy for
            // non-even pass counts in case kRadixPasses changes.
            if (src != entries_.data()) {
                for (std::size_t i = 0; i < count_; ++i) {
                    entries_[i] = src[i];
                }
            }
        }
        sorted_ = true;
        ++sortCount_;
        return count_;
    }

    std::size_t build() noexcept { return sort(); }

    // Sorted pane storage (valid after sort(); submission order before).
    const GlassPaneEntry* panes() const noexcept { return entries_.data(); }
    const GlassPaneEntry* data() const noexcept { return entries_.data(); }
    const GlassPaneEntry* entries() const noexcept { return entries_.data(); }
    std::size_t count() const noexcept { return count_; }
    std::size_t size() const noexcept { return count_; }
    static constexpr std::size_t capacity() noexcept { return MaxPanes; }
    bool empty() const noexcept { return count_ == 0; }

    const GlassPaneEntry* pane_at(std::size_t index) const noexcept {
        return index < count_ ? &entries_[index] : nullptr;
    }

    // Telemetry.
    std::size_t submission_count() const noexcept { return submissionCount_; }
    std::size_t rejected_count() const noexcept { return rejectedCount_; }
    std::size_t sort_count() const noexcept { return sortCount_; }
    std::uint32_t next_sequence() const noexcept { return nextSequence_; }
    bool overflowed() const noexcept { return rejectedCount_ != 0; }
    bool is_sorted() const noexcept { return sorted_; }

    GlassStateSwitchStats state_switches() const noexcept {
        return count_state_switches(entries_.data(), count_);
    }

private:
    std::array<GlassPaneEntry, MaxPanes> entries_{};
    std::array<GlassPaneEntry, MaxPanes> scratch_{};
    std::uint32_t counts_[kRadixBins]{};

    std::size_t count_ = 0;
    std::size_t submissionCount_ = 0;
    std::size_t rejectedCount_ = 0;
    std::size_t sortCount_ = 0;
    std::uint32_t nextSequence_ = 0;
    bool sorted_ = false;
};

}  // namespace bloodxr::perf

#endif  // BLOODXR_PERF_XR_GLASS_SORTER_HPP

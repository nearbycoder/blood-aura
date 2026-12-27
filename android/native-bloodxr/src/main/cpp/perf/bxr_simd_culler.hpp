// Header-only C++20 4-wide SIMD stereo frustum culling for XREAL Aura.
//
// Instance data is stored as cache-line aligned structure-of-arrays with every
// channel padded to a multiple of four floats so 4-wide vector loads never read
// past a buffer. cull_stereo_4wide() tests four bounding spheres per iteration
// against both eye frusta and emits packed uint64_t left/right/union visibility
// masks plus a compact ascending list of visible instance indices. The ARM path
// uses NEON intrinsics; x86_64 and other targets use an exact scalar 4-wide
// fallback that produces identical bits. All operations are allocation-free.
#pragma once

#include "bxr_instance_culler.hpp"

#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>
#include <limits>

#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace bloodxr::perf {

inline constexpr std::size_t kCullerLanes = 4;
inline constexpr std::size_t kCullerCacheLineBytes = 64;
inline constexpr std::size_t kCullerPlaneCount = 6;

inline constexpr bool simd_finite_f(float value) noexcept {
    return value == value &&
           value != std::numeric_limits<float>::infinity() &&
           value != -std::numeric_limits<float>::infinity();
}

// constexpr-friendly float square root (C++20 std::sqrt is not constexpr).
// Uses the classic half-exponent bit estimate followed by Newton-Raphson.
inline constexpr float simd_sqrt_f(float value) noexcept {
    if (!(value > 0.0f)) {
        return 0.0f;
    }
    std::uint32_t bits = std::bit_cast<std::uint32_t>(value);
    bits = 0x1fbd1df5u + (bits >> 1);
    float guess = std::bit_cast<float>(bits);
    for (int iteration = 0; iteration < 8; ++iteration) {
        guess = 0.5f * (guess + value / guess);
    }
    return guess;
}

// constexpr plane extraction matching extract_frustum_planes() semantics:
// six inward-facing normalized planes from a column-major clip matrix with
// Vulkan depth [0, w]. Returns valid == false for non-finite or degenerate
// matrices. Usable in constant expressions for table baking and tests.
inline constexpr Frustum extract_frustum_planes_constexpr(
    const Mat4f& clip_from_world) noexcept {
    Frustum frustum{};
    for (std::size_t i = 0; i < clip_from_world.m.size(); ++i) {
        if (!simd_finite_f(clip_from_world.m[i])) {
            return frustum;
        }
    }

    const auto at = [&clip_from_world](std::size_t row, std::size_t col) noexcept {
        return clip_from_world.m[col * 4 + row];
    };
    struct RawPlane {
        float x = 0.0f;
        float y = 0.0f;
        float z = 0.0f;
        float d = 0.0f;
    };
    const auto combine = [&at](std::size_t row_a,
                               std::size_t row_b,
                               float sign) noexcept {
        return RawPlane{
            at(row_a, 0) + sign * at(row_b, 0),
            at(row_a, 1) + sign * at(row_b, 1),
            at(row_a, 2) + sign * at(row_b, 2),
            at(row_a, 3) + sign * at(row_b, 3),
        };
    };

    const std::array<RawPlane, kCullerPlaneCount> raw = {
        combine(3, 0, 1.0f),   // left:   w + x >= 0
        combine(3, 0, -1.0f),  // right:  w - x >= 0
        combine(3, 1, 1.0f),   // bottom: w + y >= 0
        combine(3, 1, -1.0f),  // top:    w - y >= 0
        combine(2, 2, 0.0f),   // near:   z >= 0 (Vulkan)
        combine(3, 2, -1.0f),  // far:    w - z >= 0
    };

    for (std::size_t i = 0; i < raw.size(); ++i) {
        const RawPlane& plane = raw[i];
        const float length_sq =
            plane.x * plane.x + plane.y * plane.y + plane.z * plane.z;
        const float length = simd_sqrt_f(length_sq);
        if (!simd_finite_f(length) || !(length > 1e-12f)) {
            return frustum;
        }
        const float inverse_length = 1.0f / length;
        frustum.planes[i] = Plane{
            Vec3f{
                plane.x * inverse_length,
                plane.y * inverse_length,
                plane.z * inverse_length,
            },
            plane.d * inverse_length,
        };
    }
    frustum.valid = true;
    return frustum;
}

inline constexpr Frustum make_frustum_constexpr(const Mat4f& clip_from_world) noexcept {
    return extract_frustum_planes_constexpr(clip_from_world);
}

// Cache-line aligned structure-of-arrays instance batch. Each channel holds
// kPaddedCount floats (a multiple of four) so 4-wide loads stay in bounds.
template <std::size_t MaxN>
struct alignas(kCullerCacheLineBytes) InstanceBatchSoA {
    static_assert(MaxN > 0, "InstanceBatchSoA requires a positive capacity");
    static constexpr std::size_t kPaddedCount =
        ((MaxN + kCullerLanes - 1) / kCullerLanes) * kCullerLanes;

    alignas(kCullerCacheLineBytes) std::array<float, kPaddedCount> cx{};
    alignas(kCullerCacheLineBytes) std::array<float, kPaddedCount> cy{};
    alignas(kCullerCacheLineBytes) std::array<float, kPaddedCount> cz{};
    alignas(kCullerCacheLineBytes) std::array<float, kPaddedCount> radius{};
    std::size_t count = 0;

    static constexpr std::size_t capacity() noexcept { return MaxN; }
    static constexpr std::size_t padded_capacity() noexcept { return kPaddedCount; }

    constexpr void clear() noexcept {
        for (std::size_t i = 0; i < kPaddedCount; ++i) {
            cx[i] = 0.0f;
            cy[i] = 0.0f;
            cz[i] = 0.0f;
            radius[i] = 0.0f;
        }
        count = 0;
    }

    constexpr bool set(std::size_t index,
                       const Vec3f& center,
                       float sphere_radius) noexcept {
        if (index >= MaxN) {
            return false;
        }
        cx[index] = center.x;
        cy[index] = center.y;
        cz[index] = center.z;
        radius[index] = sphere_radius;
        if (index + 1 > count) {
            count = index + 1;
        }
        return true;
    }

    constexpr bool set(std::size_t index, const BoundingSphere& sphere) noexcept {
        return set(index, sphere.center, sphere.radius);
    }

    constexpr bool push(const Vec3f& center, float sphere_radius) noexcept {
        if (count >= MaxN) {
            return false;
        }
        return set(count, center, sphere_radius);
    }

    constexpr bool push(const BoundingSphere& sphere) noexcept {
        return push(sphere.center, sphere.radius);
    }

    constexpr BoundingSphere at(std::size_t index) const noexcept {
        if (index >= MaxN) {
            return BoundingSphere{};
        }
        return BoundingSphere{
            Vec3f{cx[index], cy[index], cz[index]},
            radius[index],
        };
    }
};

struct StereoCullResult {
    std::uint64_t leftMask = 0;
    std::uint64_t rightMask = 0;
    std::uint64_t unionMask = 0;
    std::size_t visibleCount = 0;
    std::array<std::uint16_t, kMaxPackedSpheres> visibleIndices{};

    constexpr bool operator==(const StereoCullResult&) const noexcept = default;
};

#if defined(__ARM_NEON)
// NEON path: four lanes are four instances; plane coefficients are broadcast.
// Returns a 4-bit mask where bit i is set when lane i is visible in frustum.
inline std::uint32_t cull_frustum_4wide_neon(const Frustum& frustum,
                                             const float* cx,
                                             const float* cy,
                                             const float* cz,
                                             const float* radius) noexcept {
    if (!frustum.valid) {
        return 0xFu;
    }
    const float32x4_t vx = vld1q_f32(cx);
    const float32x4_t vy = vld1q_f32(cy);
    const float32x4_t vz = vld1q_f32(cz);
    const float32x4_t vr = vld1q_f32(radius);

    // NaN and Inf both fail (abs(v) < Inf); negative radius also rejects.
    const float32x4_t vzero = vdupq_n_f32(0.0f);
    const float32x4_t vinf = vdupq_n_f32(std::numeric_limits<float>::infinity());
    const uint32x4_t finite_x = vcltq_f32(vabsq_f32(vx), vinf);
    const uint32x4_t finite_y = vcltq_f32(vabsq_f32(vy), vinf);
    const uint32x4_t finite_z = vcltq_f32(vabsq_f32(vz), vinf);
    const uint32x4_t finite_r = vcltq_f32(vabsq_f32(vr), vinf);
    uint32x4_t alive = vandq_u32(finite_x, finite_y);
    alive = vandq_u32(alive, finite_z);
    alive = vandq_u32(alive, finite_r);
    alive = vandq_u32(alive, vcgeq_f32(vr, vzero));

    uint32x4_t inside = alive;
    for (const Plane& plane : frustum.planes) {
        const float32x4_t nx = vdupq_n_f32(plane.normal.x);
        const float32x4_t ny = vdupq_n_f32(plane.normal.y);
        const float32x4_t nz = vdupq_n_f32(plane.normal.z);
        const float32x4_t nd = vdupq_n_f32(plane.distance);
        float32x4_t distance = vmulq_f32(nx, vx);
        distance = vaddq_f32(distance, vmulq_f32(ny, vy));
        distance = vaddq_f32(distance, vmulq_f32(nz, vz));
        distance = vaddq_f32(distance, nd);
        const float32x4_t neg_radius = vnegq_f32(vr);
        inside = vandq_u32(inside, vcgeq_f32(distance, neg_radius));
    }

    alignas(16) std::uint32_t lanes[kCullerLanes] = {0u, 0u, 0u, 0u};
    vst1q_u32(lanes, inside);
    return (lanes[0] & 1u) | ((lanes[1] & 1u) << 1) |
           ((lanes[2] & 1u) << 2) | ((lanes[3] & 1u) << 3);
}
#endif

// Exact scalar 4-wide fallback. The signed-distance expression and rejection
// order match sphere_visible_in_frustum() bit-for-bit.
inline std::uint32_t cull_frustum_4wide_scalar(const Frustum& frustum,
                                               const float* cx,
                                               const float* cy,
                                               const float* cz,
                                               const float* radius) noexcept {
    if (!frustum.valid) {
        return 0xFu;
    }
    std::uint32_t mask = 0u;
    for (std::size_t lane = 0; lane < kCullerLanes; ++lane) {
        const float x = cx[lane];
        const float y = cy[lane];
        const float z = cz[lane];
        const float r = radius[lane];
        if (!simd_finite_f(x) || !simd_finite_f(y) || !simd_finite_f(z) ||
            !simd_finite_f(r) || r < 0.0f) {
            continue;
        }
        bool visible = true;
        for (const Plane& plane : frustum.planes) {
            const float signed_distance =
                plane.normal.x * x + plane.normal.y * y +
                plane.normal.z * z + plane.distance;
            if (signed_distance < -r) {
                visible = false;
                break;
            }
        }
        if (visible) {
            mask |= (std::uint32_t{1} << lane);
        }
    }
    return mask;
}

inline std::uint32_t cull_frustum_4wide(const Frustum& frustum,
                                        const float* cx,
                                        const float* cy,
                                        const float* cz,
                                        const float* radius) noexcept {
#if defined(__ARM_NEON)
    return cull_frustum_4wide_neon(frustum, cx, cy, cz, radius);
#else
    return cull_frustum_4wide_scalar(frustum, cx, cy, cz, radius);
#endif
}

// Tests up to min(count, MaxN, 64) instances against both eye frusta in
// 4-wide groups. Returns left-eye, right-eye and union bitmasks plus the
// ascending compact list of union-visible instance indices.
template <std::size_t MaxN>
inline StereoCullResult cull_stereo_4wide(
    const Frustum& left_eye,
    const Frustum& right_eye,
    const InstanceBatchSoA<MaxN>& batch,
    std::size_t count) noexcept {
    StereoCullResult result{};
    std::size_t limit = count;
    if (limit > MaxN) {
        limit = MaxN;
    }
    if (limit > kMaxPackedSpheres) {
        limit = kMaxPackedSpheres;
    }

    for (std::size_t base = 0; base < limit; base += kCullerLanes) {
        const std::uint32_t left_bits = cull_frustum_4wide(
            left_eye,
            batch.cx.data() + base,
            batch.cy.data() + base,
            batch.cz.data() + base,
            batch.radius.data() + base);
        const std::uint32_t right_bits = cull_frustum_4wide(
            right_eye,
            batch.cx.data() + base,
            batch.cy.data() + base,
            batch.cz.data() + base,
            batch.radius.data() + base);

        const std::size_t remaining = limit - base;
        const std::uint32_t lane_mask =
            remaining >= kCullerLanes
                ? 0xFu
                : ((std::uint32_t{1} << remaining) - 1u);
        const std::uint32_t left_lanes = left_bits & lane_mask;
        const std::uint32_t right_lanes = right_bits & lane_mask;
        const std::uint32_t union_lanes = left_lanes | right_lanes;

        result.leftMask |= static_cast<std::uint64_t>(left_lanes) << base;
        result.rightMask |= static_cast<std::uint64_t>(right_lanes) << base;
        result.unionMask |= static_cast<std::uint64_t>(union_lanes) << base;
    }

    for (std::size_t i = 0; i < limit; ++i) {
        if ((result.unionMask & (std::uint64_t{1} << i)) != 0ULL) {
            result.visibleIndices[result.visibleCount] =
                static_cast<std::uint16_t>(i);
            ++result.visibleCount;
        }
    }
    return result;
}

template <std::size_t MaxN>
inline StereoCullResult cull_stereo_4wide(
    const Frustum& left_eye,
    const Frustum& right_eye,
    const InstanceBatchSoA<MaxN>& batch) noexcept {
    return cull_stereo_4wide(left_eye, right_eye, batch, batch.count);
}

}  // namespace bloodxr::perf

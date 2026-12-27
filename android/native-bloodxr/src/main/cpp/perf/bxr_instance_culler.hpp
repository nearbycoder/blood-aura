// Header-only C++20 dual-eye frustum instance culling for XREAL Aura.
//
// Aura drives two viewports (one per 1920x1200 micro-OLED eye) at a ~70 degree
// FOV. A sphere that falls outside the left eye's frustum may still be visible
// to the right eye, so instances must be tested against the union of both eyes.
// The helpers below extract six inward-facing planes from column-major
// proj * view matrices (Vulkan clip depth 0..1), test bounding spheres in a
// single pass, and pack up to 64 visibility bits into one uint64_t mask.
#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodxr::perf {

inline constexpr float kAuraDefaultFovDeg = 70.0f;
inline constexpr float kAuraEyeWidth = 1920.0f;
inline constexpr float kAuraEyeHeight = 1200.0f;
inline constexpr float kAuraDefaultEyeAspect = kAuraEyeWidth / kAuraEyeHeight;
inline constexpr std::size_t kMaxPackedSpheres = 64;

struct Vec3f {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;

    constexpr bool operator==(const Vec3f&) const noexcept = default;
};

// Column-major 4x4 matrix: element (row r, column c) is m[c * 4 + r].
struct Mat4f {
    std::array<float, 16> m{};
};

// Inward-facing plane: a point is inside the half-space when
// dot(normal, point) + distance >= 0. normals are unit length after extraction.
struct Plane {
    Vec3f normal{};
    float distance = 0.0f;

    constexpr bool operator==(const Plane&) const noexcept = default;
};

struct Frustum {
    // Order: left, right, bottom, top, near, far.
    std::array<Plane, 6> planes{};
    // False when the source matrix was non-finite or degenerate.
    bool valid = false;

    constexpr bool operator==(const Frustum&) const noexcept = default;
};

struct BoundingSphere {
    Vec3f center{};
    float radius = 0.0f;

    constexpr bool operator==(const BoundingSphere&) const noexcept = default;
};

inline constexpr Mat4f mat4_identity() noexcept {
    Mat4f result{};
    result.m[0] = 1.0f;
    result.m[5] = 1.0f;
    result.m[10] = 1.0f;
    result.m[15] = 1.0f;
    return result;
}

// Returns a * b for column-major matrices (b applied first, then a).
inline Mat4f mat4_multiply(const Mat4f& a, const Mat4f& b) noexcept {
    Mat4f result{};
    for (std::size_t column = 0; column < 4; ++column) {
        for (std::size_t row = 0; row < 4; ++row) {
            float sum = 0.0f;
            for (std::size_t k = 0; k < 4; ++k) {
                sum += a.m[k * 4 + row] * b.m[column * 4 + k];
            }
            result.m[column * 4 + row] = sum;
        }
    }
    return result;
}

inline Mat4f mat4_translation(const Vec3f& translation) noexcept {
    Mat4f result = mat4_identity();
    result.m[12] = translation.x;
    result.m[13] = translation.y;
    result.m[14] = translation.z;
    return result;
}

// Right-handed perspective projection producing Vulkan depth in [0, 1].
// The camera looks down -Z; near_m and far_m must be positive and near < far.
inline Mat4f make_perspective_vulkan(
    float fov_y_deg,
    float aspect,
    float near_m,
    float far_m) noexcept {
    Mat4f result{};
    if (!(fov_y_deg > 0.0f && fov_y_deg < 180.0f) || !(aspect > 0.0f) ||
        !(near_m > 0.0f) || !(far_m > near_m)) {
        return result;
    }
    constexpr float kDegToRad = 3.14159265358979323846f / 180.0f;
    const float f = 1.0f / std::tan(fov_y_deg * kDegToRad * 0.5f);
    result.m[0] = f / aspect;
    result.m[5] = f;
    result.m[10] = far_m / (near_m - far_m);
    result.m[11] = -1.0f;
    result.m[14] = (far_m * near_m) / (near_m - far_m);
    return result;
}

// Builds proj * view for one Aura eye. The eye offset is along +X in world
// space relative to the head origin (left eye negative, right eye positive).
inline Mat4f make_aura_eye_clip_from_world(
    float eye_offset_x_m,
    float near_m = 0.05f,
    float far_m = 100.0f,
    float fov_y_deg = kAuraDefaultFovDeg) noexcept {
    const Mat4f projection =
        make_perspective_vulkan(fov_y_deg, kAuraDefaultEyeAspect, near_m, far_m);
    const Mat4f view = mat4_translation(Vec3f{-eye_offset_x_m, 0.0f, 0.0f});
    return mat4_multiply(projection, view);
}

// Extracts the six clip-space planes from a column-major proj * view matrix
// using the Gribb-Hartmann method with Vulkan clip depth [0, w].
inline Frustum extract_frustum_planes(const Mat4f& clip_from_world) noexcept {
    Frustum frustum{};
    for (const float value : clip_from_world.m) {
        if (!std::isfinite(value)) {
            return frustum;
        }
    }

    const auto row = [&clip_from_world](std::size_t r) noexcept {
        return std::array<float, 4>{
            clip_from_world.m[0 * 4 + r],
            clip_from_world.m[1 * 4 + r],
            clip_from_world.m[2 * 4 + r],
            clip_from_world.m[3 * 4 + r],
        };
    };
    const auto row3 = row(3);
    const auto row0 = row(0);
    const auto row1 = row(1);
    const auto row2 = row(2);

    const auto combine = [](const std::array<float, 4>& lhs,
                            const std::array<float, 4>& rhs,
                            float sign) noexcept {
        return Plane{
            Vec3f{
                lhs[0] + sign * rhs[0],
                lhs[1] + sign * rhs[1],
                lhs[2] + sign * rhs[2],
            },
            lhs[3] + sign * rhs[3],
        };
    };

    const std::array<Plane, 6> raw = {
        combine(row3, row0, 1.0f),   // left:   w + x >= 0
        combine(row3, row0, -1.0f),  // right:  w - x >= 0
        combine(row3, row1, 1.0f),   // bottom: w + y >= 0
        combine(row3, row1, -1.0f),  // top:    w - y >= 0
        combine(row2, row2, 0.0f),   // near:   z >= 0 (Vulkan)
        combine(row3, row2, -1.0f),  // far:    w - z >= 0
    };

    for (std::size_t i = 0; i < raw.size(); ++i) {
        const Plane& plane = raw[i];
        const float length = std::sqrt(
            plane.normal.x * plane.normal.x +
            plane.normal.y * plane.normal.y +
            plane.normal.z * plane.normal.z);
        if (!std::isfinite(length) || !(length > 1e-12f)) {
            return frustum;
        }
        const float inverse_length = 1.0f / length;
        frustum.planes[i] = Plane{
            Vec3f{
                plane.normal.x * inverse_length,
                plane.normal.y * inverse_length,
                plane.normal.z * inverse_length,
            },
            plane.distance * inverse_length,
        };
    }

    frustum.valid = true;
    return frustum;
}

inline Frustum make_frustum(const Mat4f& clip_from_world) noexcept {
    return extract_frustum_planes(clip_from_world);
}

// Conservative bounding-sphere test. Invalid spheres (non-finite values or
// negative radius) are culled. An invalid frustum never culls (returns true)
// so a bad matrix cannot hide the whole scene.
inline bool sphere_visible_in_frustum(
    const Frustum& frustum,
    const Vec3f& center,
    float radius) noexcept {
    if (!frustum.valid) {
        return true;
    }
    if (!std::isfinite(center.x) || !std::isfinite(center.y) ||
        !std::isfinite(center.z) || !std::isfinite(radius) || radius < 0.0f) {
        return false;
    }
    for (const Plane& plane : frustum.planes) {
        const float signed_distance =
            plane.normal.x * center.x +
            plane.normal.y * center.y +
            plane.normal.z * center.z +
            plane.distance;
        if (signed_distance < -radius) {
            return false;
        }
    }
    return true;
}

// Tests up to 64 bounding spheres against both eye frusta in one pass and
// returns a packed visibility bitmask: bit i is set when spheres[i] is visible
// in the left eye OR the right eye. Spheres beyond index 63 are ignored.
inline std::uint64_t cull_dual_eye_spheres(
    const Frustum& left_eye,
    const Frustum& right_eye,
    const BoundingSphere* spheres,
    std::size_t count) noexcept {
    if (spheres == nullptr || count == 0) {
        return 0ULL;
    }
    const std::size_t clamped = count < kMaxPackedSpheres ? count : kMaxPackedSpheres;
    std::uint64_t visible_mask = 0ULL;
    for (std::size_t i = 0; i < clamped; ++i) {
        const BoundingSphere& sphere = spheres[i];
        if (sphere_visible_in_frustum(left_eye, sphere.center, sphere.radius) ||
            sphere_visible_in_frustum(right_eye, sphere.center, sphere.radius)) {
            visible_mask |= (std::uint64_t{1} << i);
        }
    }
    return visible_mask;
}

// Convenience overload for an array of up to 64 spheres.
template <std::size_t N>
inline std::uint64_t cull_dual_eye_spheres(
    const Frustum& left_eye,
    const Frustum& right_eye,
    const std::array<BoundingSphere, N>& spheres) noexcept {
    static_assert(N <= kMaxPackedSpheres, "packed visibility mask holds at most 64 spheres");
    return cull_dual_eye_spheres(left_eye, right_eye, spheres.data(), spheres.size());
}

inline constexpr std::size_t popcount_mask(std::uint64_t mask) noexcept {
    std::size_t count = 0;
    while (mask != 0ULL) {
        mask &= mask - 1ULL;
        ++count;
    }
    return count;
}

}  // namespace bloodxr::perf

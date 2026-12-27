// Header-only C++20 angular screen-space LOD & foveated detail selector for
// XREAL Aura (70 deg diagonal FOV, 1920x1200 per eye, 32 PPD, 120 Hz).
//
// Selection pipeline for one object:
//   1. Project the bounding sphere to an angular diameter:
//          angular_deg = 2 * atan2(radius, distance) * 180 / pi
//      and convert to pixel coverage using 32 PPD (Aura's 1920x1200 eye).
//   2. Classify against four detail tiers plus a sub-pixel cull:
//          LOD0_HERO  >= 12 deg   (>= 384 px)
//          LOD1_HIGH  >=  4 deg   (>= 128 px)
//          LOD2_MEDIUM>=  1 deg   (>=  32 px)
//          LOD3_IMPOSTOR >= 0.15 deg and >= 5 px
//          CULLED_SUBPIXEL below either sub-pixel floor.
//   3. Apply a +/-12% angular hysteresis deadband around every boundary so
//      head micro-sway around a threshold does not cause LOD popping. The
//      hysteresis state stores the *raw* (pre-bias) tier so foveal and thermal
//      biases stay stateless and deterministic.
//   4. Apply a +1 tier foveal bias for objects whose center lies outside the
//      central 20 deg foveal cone (10 deg half-angle around gaze). Peripheral
//      detail loss is imperceptible and saves triangles on Reality Elite.
//   5. Apply a smooth thermal threshold scale for MODERATE / ELEVATED /
//      CRITICAL thermal tiers (thresholds grow smoothly, no discrete jumps).
//
// All functions are noexcept and allocation-free so they can run per object
// inside the 120 Hz frame loop.
#ifndef BXR_LOD_SELECTOR_HPP
#define BXR_LOD_SELECTOR_HPP

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodxr::perf {

// ---------------------------------------------------------------------------
// XREAL Aura display / tuning constants
// ---------------------------------------------------------------------------
inline constexpr float kAuraLodFovDeg = 70.0f;
inline constexpr float kAuraLodEyeWidthPx = 1920.0f;
inline constexpr float kAuraLodEyeHeightPx = 1200.0f;
inline constexpr float kAuraLodPixelsPerDegree = 32.0f;
inline constexpr int kAuraLodRefreshHz = 120;

// "Central 20 degree foveal cone" = full cone angle, i.e. +/-10 deg around gaze.
inline constexpr float kAuraLodFovealFullConeDeg = 20.0f;
inline constexpr float kAuraLodFovealHalfAngleDeg = kAuraLodFovealFullConeDeg * 0.5f;

inline constexpr float kAuraLodSubpixelAngleDeg = 0.15f;
inline constexpr float kAuraLodSubpixelPixels = 5.0f;
inline constexpr float kAuraLodHysteresisFraction = 0.12f;

inline constexpr std::size_t kMaxLodBatchObjects = 256;
inline constexpr std::size_t kLodTierCount = 5;
inline constexpr float kLodRadToDeg = 57.29577951308232f;

// ---------------------------------------------------------------------------
// Enums
// ---------------------------------------------------------------------------
enum class LodTier : std::uint8_t {
    LOD0_HERO = 0,
    LOD1_HIGH = 1,
    LOD2_MEDIUM = 2,
    LOD3_IMPOSTOR = 3,
    CULLED_SUBPIXEL = 4,
};

// Thermal pressure tiers that smoothly scale the LOD distance thresholds.
// Values are intentionally named after thermal pressure, not after the
// telemetry enum, so this header stays self-contained.
enum class ThermalLodTier : std::uint8_t {
    NOMINAL = 0,
    MODERATE = 1,
    ELEVATED = 2,
    CRITICAL = 3,
};

inline constexpr bool lod_tier_is_visible(LodTier tier) noexcept {
    return tier != LodTier::CULLED_SUBPIXEL;
}

inline constexpr int lod_tier_index(LodTier tier) noexcept {
    const int index = static_cast<int>(tier);
    return index < 0 ? 0 : (index > 4 ? 4 : index);
}

inline constexpr LodTier lod_tier_from_index(int index) noexcept {
    if (index <= 0) {
        return LodTier::LOD0_HERO;
    }
    if (index >= 4) {
        return LodTier::CULLED_SUBPIXEL;
    }
    return static_cast<LodTier>(index);
}

// ---------------------------------------------------------------------------
// Configuration
// ---------------------------------------------------------------------------
struct LodSelectorConfig {
    // 1920x1200 per eye with Aura's 70 deg optics => ~32 pixels per degree.
    float pixels_per_degree = kAuraLodPixelsPerDegree;

    // Half-angle of the central foveal cone (20 deg full cone => 10 deg half).
    float foveal_half_angle_deg = kAuraLodFovealHalfAngleDeg;

    // +/- fraction deadband around every angular boundary.
    float hysteresis_fraction = kAuraLodHysteresisFraction;

    // Sub-pixel cull floors (both must be cleared to stay visible).
    float subpixel_angle_deg = kAuraLodSubpixelAngleDeg;
    float subpixel_pixels = kAuraLodSubpixelPixels;

    // Angular diameter thresholds between LOD0/1, LOD1/2 and LOD2/3.
    // Must be descending; the LOD3/cull boundary is subpixel_angle_deg.
    std::array<float, 3> lod_thresholds_deg{12.0f, 4.0f, 1.0f};

    // Smooth threshold scale for NOMINAL / MODERATE / ELEVATED / CRITICAL.
    std::array<float, 4> thermal_threshold_scales{1.0f, 1.4f, 1.9f, 2.6f};

    // Tiers shifted down when an object is outside the foveal cone.
    int foveal_lod_bias = 1;

    // Triangle percentage relative to the LOD0 hero mesh, per LodTier.
    std::array<int, 5> triangle_percent_by_tier{100, 40, 15, 5, 0};

    bool foveation_enabled = true;

    constexpr bool operator==(const LodSelectorConfig&) const noexcept = default;
};

// ---------------------------------------------------------------------------
// Plain data types
// ---------------------------------------------------------------------------
struct LodVec3f {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;

    constexpr bool operator==(const LodVec3f&) const noexcept = default;
};

struct LodCamera {
    LodVec3f position{};
    LodVec3f forward{0.0f, 0.0f, -1.0f};

    constexpr bool operator==(const LodCamera&) const noexcept = default;
};

struct LodObject {
    std::int32_t entity_id = 0;
    LodVec3f center{};
    float radius = 0.0f;
    int base_triangles = 10000;

    constexpr bool operator==(const LodObject&) const noexcept = default;
};

// Per-entity hysteresis state. Stores the raw (pre-bias) tier so foveal and
// thermal biases can change without corrupting the deadband history.
struct LodHysteresisState {
    LodTier raw_tier = LodTier::LOD0_HERO;
    bool initialized = false;

    constexpr bool operator==(const LodHysteresisState&) const noexcept = default;
};

struct LodSelection {
    LodTier tier = LodTier::CULLED_SUBPIXEL;
    LodTier raw_tier = LodTier::CULLED_SUBPIXEL;
    float angular_deg = 0.0f;
    float pixel_coverage = 0.0f;
    float angular_offset_deg = 0.0f;
    bool foveated = false;
    bool hysteresis_held = false;
    bool valid = false;

    constexpr bool operator==(const LodSelection&) const noexcept = default;
};

struct LodBatchSummary {
    std::size_t requested_count = 0;
    std::size_t evaluated_count = 0;
    std::array<std::size_t, kLodTierCount> tier_counts{};
    long long estimated_triangles = 0;
    bool truncated = false;

    constexpr bool operator==(const LodBatchSummary&) const noexcept = default;
};

// ---------------------------------------------------------------------------
// Math helpers (mirrored 1:1 by SpatialLodController.kt)
// ---------------------------------------------------------------------------

// Projected angular diameter of a bounding sphere in degrees:
//   2 * atan2(radius, distance), capped at 180 deg.
// Invalid inputs and non-positive radii return 0. A camera inside the sphere
// (distance <= 0) sees the full 180 deg hemisphere.
inline float projected_angular_diameter_deg(float radius, float distance) noexcept {
    if (!std::isfinite(radius) || !std::isfinite(distance) || !(radius > 0.0f)) {
        return 0.0f;
    }
    const float clamped_distance = distance > 0.0f ? distance : 0.0f;
    const float degrees = 2.0f * std::atan2(radius, clamped_distance) * kLodRadToDeg;
    return degrees > 180.0f ? 180.0f : degrees;
}

// Angular diameter converted to eye pixels at the given density (32 PPD Aura).
inline float pixel_coverage(
    float angular_deg,
    float pixels_per_degree = kAuraLodPixelsPerDegree) noexcept {
    if (!std::isfinite(angular_deg) || !std::isfinite(pixels_per_degree) ||
        !(angular_deg > 0.0f) || !(pixels_per_degree > 0.0f)) {
        return 0.0f;
    }
    return angular_deg * pixels_per_degree;
}

// Angle in degrees between the camera gaze vector and the direction from the
// camera to the object center. Falls back to 0 when either vector is degenerate
// so a bad gaze vector never suppresses detail via a bogus peripheral bias.
inline float angular_offset_deg(const LodCamera& camera, const LodVec3f& center) noexcept {
    const float dx = center.x - camera.position.x;
    const float dy = center.y - camera.position.y;
    const float dz = center.z - camera.position.z;
    const float distance = std::sqrt(dx * dx + dy * dy + dz * dz);
    if (!(distance > 1e-6f) || !std::isfinite(distance)) {
        return 0.0f;
    }

    const float fx = camera.forward.x;
    const float fy = camera.forward.y;
    const float fz = camera.forward.z;
    const float forward_length = std::sqrt(fx * fx + fy * fy + fz * fz);
    if (!(forward_length > 1e-6f) || !std::isfinite(forward_length)) {
        return 0.0f;
    }

    float dot = (dx * fx + dy * fy + dz * fz) / (distance * forward_length);
    if (!std::isfinite(dot)) {
        return 0.0f;
    }
    dot = dot < -1.0f ? -1.0f : (dot > 1.0f ? 1.0f : dot);
    return std::acos(dot) * kLodRadToDeg;
}

// Triangle estimate for one mesh at a given tier using integer percentages so
// the C++ and Kotlin implementations agree bit-for-bit.
inline int estimated_triangles(
    const LodObject& object,
    LodTier tier,
    const LodSelectorConfig& config = LodSelectorConfig{}) noexcept {
    const int base = object.base_triangles > 0 ? object.base_triangles : 0;
    const std::size_t tier_index =
        static_cast<std::size_t>(lod_tier_index(tier));
    int percent = config.triangle_percent_by_tier[tier_index];
    percent = percent < 0 ? 0 : (percent > 100 ? 100 : percent);
    return static_cast<int>((static_cast<long long>(base) * percent) / 100LL);
}

// ---------------------------------------------------------------------------
// Selection
// ---------------------------------------------------------------------------
inline LodSelection evaluate_lod(
    const LodCamera& camera,
    const LodObject& object,
    LodHysteresisState& state,
    const LodSelectorConfig& config = LodSelectorConfig{},
    ThermalLodTier thermal = ThermalLodTier::NOMINAL) noexcept {
    LodSelection selection{};
    if (!std::isfinite(camera.position.x) || !std::isfinite(camera.position.y) ||
        !std::isfinite(camera.position.z) || !std::isfinite(object.center.x) ||
        !std::isfinite(object.center.y) || !std::isfinite(object.center.z) ||
        !std::isfinite(object.radius) || object.radius < 0.0f) {
        // Invalid query: cull without mutating the entity's hysteresis state.
        return selection;
    }
    selection.valid = true;

    const float dx = object.center.x - camera.position.x;
    const float dy = object.center.y - camera.position.y;
    const float dz = object.center.z - camera.position.z;
    const float distance = std::sqrt(dx * dx + dy * dy + dz * dz);

    // Defensive config sanitation keeps the hot path branch-light for valid
    // configs while preventing NaNs from corrupting the hysteresis state.
    float ppd = config.pixels_per_degree;
    if (!std::isfinite(ppd) || !(ppd > 0.0f)) {
        ppd = kAuraLodPixelsPerDegree;
    }

    const float angular_deg = projected_angular_diameter_deg(object.radius, distance);
    const float pixel_cov = pixel_coverage(angular_deg, ppd);
    const float offset_deg = angular_offset_deg(camera, object.center);

    selection.angular_deg = angular_deg;
    selection.pixel_coverage = pixel_cov;
    selection.angular_offset_deg = offset_deg;
    selection.foveated = offset_deg <= config.foveal_half_angle_deg;

    // Smooth thermal scaling of every angular / pixel threshold.
    const std::size_t thermal_index = static_cast<std::size_t>(
        thermal <= ThermalLodTier::NOMINAL
            ? 0
            : (thermal >= ThermalLodTier::CRITICAL
                   ? 3
                   : static_cast<int>(thermal)));
    float thermal_scale = config.thermal_threshold_scales[thermal_index];
    if (!std::isfinite(thermal_scale) || !(thermal_scale > 0.0f)) {
        thermal_scale = 1.0f;
    }

    std::array<float, 3> thresholds = config.lod_thresholds_deg;
    for (std::size_t i = 0; i < thresholds.size(); ++i) {
        if (!std::isfinite(thresholds[i]) || !(thresholds[i] > 0.0f)) {
            thresholds[i] = LodSelectorConfig{}.lod_thresholds_deg[i];
        }
        thresholds[i] *= thermal_scale;
    }
    const float threshold_0 = thresholds[0];
    const float threshold_1 = thresholds[1];
    const float threshold_2 = thresholds[2];

    float cull_angle = config.subpixel_angle_deg;
    if (!std::isfinite(cull_angle) || cull_angle < 0.0f) {
        cull_angle = 0.0f;
    }
    cull_angle *= thermal_scale;

    float cull_pixels = config.subpixel_pixels;
    if (!std::isfinite(cull_pixels) || cull_pixels < 0.0f) {
        cull_pixels = 0.0f;
    }
    cull_pixels *= thermal_scale;

    float hysteresis = config.hysteresis_fraction;
    if (!std::isfinite(hysteresis) || hysteresis < 0.0f) {
        hysteresis = 0.0f;
    } else if (hysteresis > 0.9f) {
        hysteresis = 0.9f;
    }

    const auto nominal_tier = [&]() noexcept -> LodTier {
        if (angular_deg < cull_angle || pixel_cov < cull_pixels) {
            return LodTier::CULLED_SUBPIXEL;
        }
        if (angular_deg >= threshold_0) {
            return LodTier::LOD0_HERO;
        }
        if (angular_deg >= threshold_1) {
            return LodTier::LOD1_HIGH;
        }
        if (angular_deg >= threshold_2) {
            return LodTier::LOD2_MEDIUM;
        }
        return LodTier::LOD3_IMPOSTOR;
    };

    const LodTier candidate = nominal_tier();
    LodTier raw_tier = candidate;
    bool held = false;

    if (state.initialized) {
        const LodTier previous = state.raw_tier;
        if (candidate == previous) {
            raw_tier = previous;
        } else if (lod_tier_index(candidate) > lod_tier_index(previous)) {
            // Degrading (smaller on screen): keep the richer tier until the
            // angular size drops below boundary * (1 - hysteresis).
            bool hold = false;
            if (previous == LodTier::LOD3_IMPOSTOR) {
                hold = angular_deg >= cull_angle * (1.0f - hysteresis) &&
                       pixel_cov >= cull_pixels * (1.0f - hysteresis);
            } else {
                const int previous_index = lod_tier_index(previous);
                const float boundary = previous_index == 0
                                           ? threshold_0
                                           : (previous_index == 1 ? threshold_1
                                                                  : threshold_2);
                hold = angular_deg >= boundary * (1.0f - hysteresis);
            }
            raw_tier = hold ? previous : candidate;
            held = hold;
        } else {
            // Upgrading (larger on screen): stay at the leaner tier until the
            // angular size clears boundary * (1 + hysteresis).
            bool promote = true;
            if (previous == LodTier::CULLED_SUBPIXEL) {
                promote = angular_deg >= cull_angle * (1.0f + hysteresis) &&
                          pixel_cov >= cull_pixels * (1.0f + hysteresis);
            } else {
                const int previous_index = lod_tier_index(previous);
                const float boundary = previous_index == 1
                                           ? threshold_0
                                           : (previous_index == 2 ? threshold_1
                                                                  : threshold_2);
                promote = angular_deg >= boundary * (1.0f + hysteresis);
            }
            raw_tier = promote ? candidate : previous;
            held = !promote;
        }
    }

    state.raw_tier = raw_tier;
    state.initialized = true;

    selection.raw_tier = raw_tier;
    selection.hysteresis_held = held;

    LodTier final_tier = raw_tier;
    if (raw_tier != LodTier::CULLED_SUBPIXEL && config.foveation_enabled &&
        !selection.foveated && config.foveal_lod_bias != 0) {
        const int biased = lod_tier_index(raw_tier) + config.foveal_lod_bias;
        final_tier = lod_tier_from_index(biased);
    }
    selection.tier = final_tier;
    return selection;
}

// Evaluates a batch of up to kMaxLodBatchObjects objects. States are supplied
// by the caller (persistent per entity), results are optional, and excess
// objects beyond 256 are ignored and reported via summary.truncated.
inline LodBatchSummary evaluate_lod_batch(
    const LodCamera& camera,
    const LodObject* objects,
    LodHysteresisState* states,
    std::size_t count,
    const LodSelectorConfig& config = LodSelectorConfig{},
    ThermalLodTier thermal = ThermalLodTier::NOMINAL,
    LodSelection* out_selections = nullptr) noexcept {
    LodBatchSummary summary{};
    summary.requested_count = count;
    if (objects == nullptr || states == nullptr || count == 0) {
        return summary;
    }

    const std::size_t evaluated =
        count < kMaxLodBatchObjects ? count : kMaxLodBatchObjects;
    summary.truncated = count > kMaxLodBatchObjects;

    for (std::size_t i = 0; i < evaluated; ++i) {
        const LodSelection selection =
            evaluate_lod(camera, objects[i], states[i], config, thermal);
        if (out_selections != nullptr) {
            out_selections[i] = selection;
        }
        ++summary.evaluated_count;
        const std::size_t tier_index =
            static_cast<std::size_t>(lod_tier_index(selection.tier));
        ++summary.tier_counts[tier_index];
        summary.estimated_triangles +=
            estimated_triangles(objects[i], selection.tier, config);
    }
    return summary;
}

}  // namespace bloodxr::perf

#endif  // BXR_LOD_SELECTOR_HPP

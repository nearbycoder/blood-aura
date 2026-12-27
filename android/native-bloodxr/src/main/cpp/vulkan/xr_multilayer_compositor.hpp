// Header-only C++20 OpenXR multi-layer additive compositor for XREAL Aura.
//
// Aura's dual 1920x1200 micro-OLED panels sit behind a 32-PPD additive optical
// waveguide stack. To keep Android app text crisp, panels are submitted as
// native OpenXR composition layers (XrCompositionLayerQuad /
// XrCompositionLayerCylinder / XrCompositionLayerProjection) instead of being
// double-sampled through the 3D scene texture.
//
// This header enforces the additive-optics invariants for every submitted
// layer:
//   * additive blend mode only (XR_ENVIRONMENT_BLEND_MODE_ADDITIVE / #000000 floor),
//   * valid premultiplied linear color (0 <= rgb <= a, finite, in [0, 1]),
//   * pure additive-black clear color validated with the sRGB CIE76 Delta E < 3
//     threshold from xr_swapchain_additive.hpp,
//   * luminance budget scaling against the 5-level electrochromic dimming tint
//     (0 = clear passthrough, 5 = cinema blackout),
//   * OpenXR's 16-layer hardware cap with priority eviction
//     (HUD_HEAD_LOCKED > FOCUSED_PANEL > PROJECTION_3D > PERIPHERAL_PANELS).
//
// Layers above the hardware cap are not dropped: they are reported as
// fallback-merged layers that the engine composites into the 3D projection
// scene. Quad and cylinder layers are depth-sorted far-to-near for submission,
// with the projection layer always first.
#ifndef BLOODXR_XR_MULTILAYER_COMPOSITOR_HPP
#define BLOODXR_XR_MULTILAYER_COMPOSITOR_HPP

#include "xr_swapchain_additive.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodxr::xr {

// OpenXR hardware composition layer cap (xrEndFrame accepts at most 16).
inline constexpr std::uint32_t MAX_LAYERS = 16;
inline constexpr std::size_t kMaxCompositorLayers = MAX_LAYERS;

// Number of layers the compositor may track before eviction. Valid layers that
// do not fit into MAX_LAYERS are reported as 3D-projection fallback merges.
inline constexpr std::size_t kMaxRegisteredCompositorLayers = 64;

// Aura display text sharpness target: 32 pixels per degree. 1920 px / 32 PPD =
// 60 degrees horizontal; 1200 px / 32 PPD = 37.5 degrees vertical.
inline constexpr float kAuraPixelsPerDegree = 32.0f;
inline constexpr float kAuraPanelWidthDeg = 60.0f;
inline constexpr float kAuraPanelHeightDeg = 37.5f;
inline constexpr float kCrispTextPpdTolerance = 0.01f;
inline constexpr std::uint32_t kAuraBytesPerPixelRgba8 = 4;

// Five-level electrochromic lens tint: 0 = full clear passthrough, 5 = cinema
// blackout. As the lens tints darker, the additive luminance budget falls so
// emitted light does not blow out the darkened view or waste panel power.
inline constexpr std::uint32_t kMaxElectrochromicDimmingLevel = 5;
inline constexpr float kAuraAdditiveLuminanceBudgetNits = 600.0f;
inline constexpr std::array<float, kMaxElectrochromicDimmingLevel + 1>
    kElectrochromicDimmingLuminanceScale = {1.00f, 0.90f, 0.80f, 0.70f, 0.60f, 0.50f};

// Aura's supported panel refresh ladder for compositor bandwidth telemetry.
inline constexpr std::array<int, 3> kCompositorRefreshRatesHz = {72, 90, 120};

inline constexpr float kPremultipliedAlphaEpsilon = 1e-4f;
inline constexpr float kCompositorTwoPi = 6.28318530717958647692f;

inline constexpr std::uint32_t normalize_dimming_level(std::uint32_t level) noexcept {
    return level > kMaxElectrochromicDimmingLevel ? kMaxElectrochromicDimmingLevel : level;
}

inline constexpr float dimming_luminance_scale(std::uint32_t level) noexcept {
    return kElectrochromicDimmingLuminanceScale[normalize_dimming_level(level)];
}

inline constexpr float luminance_budget_nits(std::uint32_t dimming_level) noexcept {
    return kAuraAdditiveLuminanceBudgetNits * dimming_luminance_scale(dimming_level);
}

inline constexpr bool is_supported_compositor_refresh_hz(int refresh_hz) noexcept {
    return refresh_hz == 72 || refresh_hz == 90 || refresh_hz == 120;
}

// Normalizes any requested rate onto the Aura 120 / 90 / 72 Hz ladder.
inline constexpr int normalize_compositor_refresh_hz(int refresh_hz) noexcept {
    if (refresh_hz >= 105) {
        return 120;
    }
    if (refresh_hz >= 80) {
        return 90;
    }
    return 72;
}

// Layer kinds submitted to the OpenXR compositor.
//
// PROJECTION_3D    -> XrCompositionLayerProjection (stereo scene, 2 views)
// CYLINDER_IMAX    -> XrCompositionLayerCylinder (curved theater screen)
// QUAD_APP_PANEL   -> XrCompositionLayerQuad (crisp Android app panel)
// HUD_HEAD_LOCKED  -> XrCompositionLayerQuad (head-locked HUD overlay)
enum class CompositorLayerType : std::uint32_t {
    kProjection3D = 1,
    kCylinderImax = 2,
    kQuadAppPanel = 3,
    kHudHeadLocked = 4,
};

enum class CompositorShape : std::uint32_t {
    kProjection = 0,
    kQuad = 1,
    kCylinder = 2,
};

// Additive optics only allow additive blending; alpha-blend layers break the
// pure-black transparent floor and are rejected by validation.
enum class CompositorBlendMode : std::uint32_t {
    kAdditive = kXrEnvironmentBlendModeAdditive,
    kAlphaBlend = kXrEnvironmentBlendModeAlphaBlend,
};

// Hardware eviction order: HUD > FOCUSED_PANEL > PROJECTION_3D > PERIPHERAL_PANELS.
// Higher rank is kept first and draws later (on top) at equal depth.
enum class CompositorPriority : std::uint32_t {
    kPeripheralPanels = 0,
    kProjection3D = 1,
    kFocusedPanel = 2,
    kHudHeadLocked = 3,
};

inline constexpr bool is_valid_compositor_layer_type(CompositorLayerType type) noexcept {
    switch (type) {
        case CompositorLayerType::kProjection3D:
        case CompositorLayerType::kCylinderImax:
        case CompositorLayerType::kQuadAppPanel:
        case CompositorLayerType::kHudHeadLocked:
            return true;
    }
    return false;
}

inline constexpr CompositorShape compositor_layer_shape(CompositorLayerType type) noexcept {
    switch (type) {
        case CompositorLayerType::kProjection3D:
            return CompositorShape::kProjection;
        case CompositorLayerType::kCylinderImax:
            return CompositorShape::kCylinder;
        case CompositorLayerType::kQuadAppPanel:
        case CompositorLayerType::kHudHeadLocked:
            return CompositorShape::kQuad;
    }
    return CompositorShape::kProjection;
}

// Pose of a composition layer relative to the viewer. `depth_m` is the
// positive distance in front of the head (OpenXR forward is -Z) used purely for
// far-to-near additive ordering.
struct CompositorLayerPose {
    float position_x = 0.0f;
    float position_y = 0.0f;
    float position_z = -1.5f;
    float orientation_x = 0.0f;
    float orientation_y = 0.0f;
    float orientation_z = 0.0f;
    float orientation_w = 1.0f;
    float width_m = 1.0f;
    float height_m = 1.0f;
    float radius_m = 0.0f;
    float central_angle_rad = 0.0f;
    float aspect_ratio = 1.0f;
    float depth_m = 1.5f;

    constexpr bool operator==(const CompositorLayerPose&) const noexcept = default;
};

struct CompositorLayer {
    std::uint32_t id = 0;
    CompositorLayerType type = CompositorLayerType::kQuadAppPanel;
    bool focused = false;
    CompositorBlendMode blend_mode = CompositorBlendMode::kAdditive;
    bool premultiplied_alpha = true;
    // Premultiplied linear-light tint: 0 <= rgb <= alpha <= 1.
    LinearColor tint{1.0f, 1.0f, 1.0f, 1.0f};
    // Must remain pure additive black (zero alpha, sRGB Delta E < 3 to #000000).
    LinearColor clear_color = kAdditiveTransparentClear;
    CompositorLayerPose pose{};
    std::uint32_t texture_width = 1024;
    std::uint32_t texture_height = 1024;
    // Requested additive panel luminance before dimming-budget scaling.
    float luminance_nits = 100.0f;
    float opacity = 1.0f;
    bool visible = true;

    constexpr bool operator==(const CompositorLayer&) const noexcept = default;
};

// Violation bitmask returned by validate_compositor_layer().
enum class CompositorViolation : std::uint32_t {
    kNone = 0u,
    kUnknownLayerType = 1u << 0,
    kUnsupportedBlendMode = 1u << 1,
    kNotPremultipliedDeclared = 1u << 2,
    kInvalidPremultipliedColor = 1u << 3,
    kBlackFloorViolation = 1u << 4,
    kInvalidClearColor = 1u << 5,
    kInvalidDimensions = 1u << 6,
    kInvalidPose = 1u << 7,
    kInvalidGeometry = 1u << 8,
    kInvalidOpacity = 1u << 9,
    kInvalidLuminance = 1u << 10,
};

inline constexpr CompositorViolation operator|(
    CompositorViolation first,
    CompositorViolation second) noexcept {
    return static_cast<CompositorViolation>(
        static_cast<std::uint32_t>(first) | static_cast<std::uint32_t>(second));
}

inline constexpr CompositorViolation operator&(
    CompositorViolation first,
    CompositorViolation second) noexcept {
    return static_cast<CompositorViolation>(
        static_cast<std::uint32_t>(first) & static_cast<std::uint32_t>(second));
}

inline constexpr bool has_violation(
    CompositorViolation flags,
    CompositorViolation flag) noexcept {
    return (static_cast<std::uint32_t>(flags) & static_cast<std::uint32_t>(flag)) != 0u;
}

// True when every channel is finite, alpha is in [0, 1], rgb is non-negative
// and no channel exceeds alpha (premultiplied alpha invariant).
inline bool is_valid_premultiplied_color(
    const LinearColor& color,
    float epsilon = kPremultipliedAlphaEpsilon) noexcept {
    if (!std::isfinite(color.r) || !std::isfinite(color.g) || !std::isfinite(color.b) ||
        !std::isfinite(color.a)) {
        return false;
    }
    if (!std::isfinite(epsilon) || epsilon < 0.0f) {
        return false;
    }
    if (color.a < 0.0f || color.a > 1.0f) {
        return false;
    }
    if (color.r < 0.0f || color.g < 0.0f || color.b < 0.0f) {
        return false;
    }
    return color.r <= color.a + epsilon && color.g <= color.a + epsilon &&
           color.b <= color.a + epsilon;
}

// Additive-optics transparent floor: light may never be negative, fully
// transparent pixels must be pure #000000 black (sRGB Delta E < 3), and alpha
// must stay within [0, 1].
inline bool satisfies_additive_black_floor(const LinearColor& color) noexcept {
    if (!std::isfinite(color.r) || !std::isfinite(color.g) || !std::isfinite(color.b) ||
        !std::isfinite(color.a)) {
        return false;
    }
    if (color.a < 0.0f || color.a > 1.0f) {
        return false;
    }
    if (color.r < 0.0f || color.g < 0.0f || color.b < 0.0f) {
        return false;
    }
    if (color.a == 0.0f) {
        return is_pure_additive_black(color);
    }
    return true;
}

inline constexpr CompositorPriority effective_compositor_priority(
    const CompositorLayer& layer) noexcept {
    switch (layer.type) {
        case CompositorLayerType::kHudHeadLocked:
            return CompositorPriority::kHudHeadLocked;
        case CompositorLayerType::kQuadAppPanel:
            return layer.focused ? CompositorPriority::kFocusedPanel
                                 : CompositorPriority::kPeripheralPanels;
        case CompositorLayerType::kCylinderImax:
            return layer.focused ? CompositorPriority::kFocusedPanel
                                 : CompositorPriority::kProjection3D;
        case CompositorLayerType::kProjection3D:
            return CompositorPriority::kProjection3D;
    }
    return CompositorPriority::kPeripheralPanels;
}

inline CompositorViolation validate_compositor_layer(const CompositorLayer& layer) noexcept {
    CompositorViolation violations = CompositorViolation::kNone;
    const auto add = [&violations](CompositorViolation violation) noexcept {
        violations = violations | violation;
    };

    if (!is_valid_compositor_layer_type(layer.type)) {
        add(CompositorViolation::kUnknownLayerType);
    }
    if (layer.blend_mode != CompositorBlendMode::kAdditive) {
        add(CompositorViolation::kUnsupportedBlendMode);
    }
    if (!layer.premultiplied_alpha) {
        add(CompositorViolation::kNotPremultipliedDeclared);
    }
    if (!is_valid_premultiplied_color(layer.tint)) {
        add(CompositorViolation::kInvalidPremultipliedColor);
    }
    if (!satisfies_additive_black_floor(layer.tint)) {
        add(CompositorViolation::kBlackFloorViolation);
    }
    if (!is_pure_additive_black(layer.clear_color)) {
        add(CompositorViolation::kInvalidClearColor);
    }
    if (layer.texture_width == 0 || layer.texture_height == 0) {
        add(CompositorViolation::kInvalidDimensions);
    }

    const CompositorLayerPose& pose = layer.pose;
    const bool pose_finite =
        std::isfinite(pose.position_x) && std::isfinite(pose.position_y) &&
        std::isfinite(pose.position_z) && std::isfinite(pose.orientation_x) &&
        std::isfinite(pose.orientation_y) && std::isfinite(pose.orientation_z) &&
        std::isfinite(pose.orientation_w) && std::isfinite(pose.width_m) &&
        std::isfinite(pose.height_m) && std::isfinite(pose.radius_m) &&
        std::isfinite(pose.central_angle_rad) && std::isfinite(pose.aspect_ratio) &&
        std::isfinite(pose.depth_m);
    const float orientation_norm_sq =
        pose.orientation_x * pose.orientation_x + pose.orientation_y * pose.orientation_y +
        pose.orientation_z * pose.orientation_z + pose.orientation_w * pose.orientation_w;
    if (!pose_finite || !std::isfinite(orientation_norm_sq) || orientation_norm_sq <= 1e-12f ||
        pose.depth_m < 0.0f) {
        add(CompositorViolation::kInvalidPose);
    }

    const CompositorShape shape = compositor_layer_shape(layer.type);
    if (shape == CompositorShape::kQuad) {
        if (!(pose.width_m > 0.0f) || !(pose.height_m > 0.0f)) {
            add(CompositorViolation::kInvalidGeometry);
        }
    } else if (shape == CompositorShape::kCylinder) {
        if (!(pose.radius_m > 0.0f) || !(pose.central_angle_rad > 0.0f) ||
            pose.central_angle_rad > kCompositorTwoPi || !(pose.aspect_ratio > 0.0f)) {
            add(CompositorViolation::kInvalidGeometry);
        }
    }

    if (!std::isfinite(layer.opacity) || layer.opacity < 0.0f || layer.opacity > 1.0f) {
        add(CompositorViolation::kInvalidOpacity);
    }
    if (!std::isfinite(layer.luminance_nits) || layer.luminance_nits < 0.0f) {
        add(CompositorViolation::kInvalidLuminance);
    }
    return violations;
}

// Estimated text sharpness for a native quad/cylinder layer. Returns 0 for
// projection layers, which are sampled through the 3D scene camera.
inline float layer_pixels_per_degree(const CompositorLayer& layer) noexcept {
    const float degrees_per_radian = 180.0f / 3.14159265358979323846f;
    const CompositorLayerPose& pose = layer.pose;
    float angular_width_deg = 0.0f;
    switch (compositor_layer_shape(layer.type)) {
        case CompositorShape::kProjection:
            return 0.0f;
        case CompositorShape::kQuad: {
            if (!(pose.depth_m > 0.0f) || !(pose.width_m > 0.0f)) {
                return 0.0f;
            }
            angular_width_deg =
                2.0f * std::atan(pose.width_m / (2.0f * pose.depth_m)) * degrees_per_radian;
            break;
        }
        case CompositorShape::kCylinder: {
            if (!(pose.central_angle_rad > 0.0f)) {
                return 0.0f;
            }
            angular_width_deg = pose.central_angle_rad * degrees_per_radian;
            break;
        }
    }
    if (!(angular_width_deg > 0.0f) || !std::isfinite(angular_width_deg)) {
        return 0.0f;
    }
    return static_cast<float>(layer.texture_width) / angular_width_deg;
}

// True when a native quad/cylinder layer meets Aura's 32-PPD text threshold.
inline bool is_crisp_text_layer(const CompositorLayer& layer) noexcept {
    if (compositor_layer_shape(layer.type) == CompositorShape::kProjection) {
        return false;
    }
    return layer_pixels_per_degree(layer) + kCrispTextPpdTolerance >= kAuraPixelsPerDegree;
}

struct CompositorRequest {
    // Electrochromic dimming level 0..5 (values above 5 are clamped to 5).
    std::uint32_t dimming_level = 0;
    // Requested panel refresh; normalized onto the 72 / 90 / 120 Hz ladder.
    int refresh_hz = 120;
    // Hardware submission cap, clamped to MAX_LAYERS (0 sends all to fallback).
    std::uint32_t max_hardware_layers = MAX_LAYERS;

    constexpr bool operator==(const CompositorRequest&) const noexcept = default;
};

struct CompositorSubmissionStats {
    std::uint32_t registered_layer_count = 0;
    // Hardware layers submitted to xrEndFrame this frame (<= MAX_LAYERS).
    std::uint32_t layer_count = 0;
    // Submitted native quad layers (QUAD_APP_PANEL + HUD_HEAD_LOCKED).
    std::uint32_t hardware_quad_count = 0;
    // Submitted native cylinder layers (CYLINDER_IMAX).
    std::uint32_t hardware_cylinder_count = 0;
    // Submitted stereo projection layers (PROJECTION_3D).
    std::uint32_t hardware_projection_count = 0;
    // Valid layers evicted by the 16-layer cap, merged into the 3D projection.
    std::uint32_t fallback_merged_count = 0;
    // Registered layers discarded for additive-optics invariant violations.
    std::uint32_t rejected_count = 0;
    std::uint32_t invisible_count = 0;
    std::uint32_t crisp_text_layer_count = 0;
    std::uint32_t refresh_hz = 120;
    std::uint32_t dimming_level = 0;
    float luminance_budget_scale = 1.0f;
    float luminance_budget_nits = kAuraAdditiveLuminanceBudgetNits;
    float requested_luminance_nits = 0.0f;
    float applied_luminance_scale = 1.0f;
    float emitted_luminance_nits = 0.0f;
    double frame_bytes = 0.0;
    double bandwidth_hz_72_mbps = 0.0;
    double bandwidth_hz_90_mbps = 0.0;
    double bandwidth_hz_120_mbps = 0.0;
    // Bandwidth at the normalized request refresh rate.
    double estimated_bandwidth_mbps = 0.0;
    bool all_additive = true;

    constexpr double bandwidth_mbps_at(int refresh_hz_request) const noexcept {
        switch (normalize_compositor_refresh_hz(refresh_hz_request)) {
            case 120:
                return bandwidth_hz_120_mbps;
            case 90:
                return bandwidth_hz_90_mbps;
            default:
                return bandwidth_hz_72_mbps;
        }
    }

    constexpr bool operator==(const CompositorSubmissionStats&) const noexcept = default;
};

struct CompositorFrame {
    // Depth-sorted hardware layers for xrEndFrame submission.
    std::array<CompositorLayer, kMaxCompositorLayers> hardware_layers{};
    std::size_t hardware_layer_count = 0;
    // Valid over-cap layers that must be drawn into the 3D projection fallback.
    std::array<std::uint32_t, kMaxRegisteredCompositorLayers> fallback_layer_ids{};
    std::size_t fallback_layer_count = 0;
    CompositorSubmissionStats stats{};
};

// Compositor bandwidth estimate: scanout write of both 1920x1200 eyes plus one
// RGBA8 sample read per submitted hardware layer (projection layers are stereo
// and therefore sampled twice). Returns MB/s using decimal megabytes.
inline double estimate_compositor_bandwidth_mbps(
    double frame_bytes_per_frame,
    int refresh_hz) noexcept {
    if (!std::isfinite(frame_bytes_per_frame) || frame_bytes_per_frame <= 0.0) {
        return 0.0;
    }
    return frame_bytes_per_frame * static_cast<double>(normalize_compositor_refresh_hz(refresh_hz)) /
           1.0e6;
}

// Stateful fixed-capacity multi-layer compositor. compose() performs no heap
// allocation and is safe to call once per XR frame.
class MultilayerCompositor {
public:
    static constexpr std::size_t max_layers = kMaxCompositorLayers;
    static constexpr std::size_t max_registered_layers = kMaxRegisteredCompositorLayers;

    // Registers a layer, or replaces the existing layer with the same id.
    // Returns false only when the registration table is full.
    bool upsert_layer(const CompositorLayer& layer) noexcept {
        for (std::size_t i = 0; i < registered_count_; ++i) {
            if (layers_[i].id == layer.id) {
                layers_[i] = layer;
                return true;
            }
        }
        if (registered_count_ >= kMaxRegisteredCompositorLayers) {
            return false;
        }
        layers_[registered_count_] = layer;
        ++registered_count_;
        return true;
    }

    bool remove_layer(std::uint32_t id) noexcept {
        for (std::size_t i = 0; i < registered_count_; ++i) {
            if (layers_[i].id != id) {
                continue;
            }
            layers_[i] = layers_[registered_count_ - 1];
            --registered_count_;
            return true;
        }
        return false;
    }

    void clear() noexcept { registered_count_ = 0; }

    constexpr std::size_t registered_layer_count() const noexcept { return registered_count_; }

    const CompositorLayer* find_layer(std::uint32_t id) const noexcept {
        for (std::size_t i = 0; i < registered_count_; ++i) {
            if (layers_[i].id == id) {
                return &layers_[i];
            }
        }
        return nullptr;
    }

    CompositorFrame compose(const CompositorRequest& request = {}) const noexcept {
        CompositorFrame frame;
        CompositorSubmissionStats& stats = frame.stats;

        const std::uint32_t dimming = normalize_dimming_level(request.dimming_level);
        const int refresh_hz = normalize_compositor_refresh_hz(request.refresh_hz);
        const std::uint32_t hardware_cap =
            std::min(request.max_hardware_layers, static_cast<std::uint32_t>(MAX_LAYERS));

        stats.registered_layer_count = static_cast<std::uint32_t>(registered_count_);
        stats.dimming_level = dimming;
        stats.refresh_hz = static_cast<std::uint32_t>(refresh_hz);
        stats.luminance_budget_scale = dimming_luminance_scale(dimming);
        stats.luminance_budget_nits = luminance_budget_nits(dimming);

        std::array<std::size_t, kMaxRegisteredCompositorLayers> candidates{};
        std::size_t candidate_count = 0;
        float requested_luminance = 0.0f;

        for (std::size_t i = 0; i < registered_count_; ++i) {
            const CompositorLayer& layer = layers_[i];
            if (!layer.visible) {
                ++stats.invisible_count;
                continue;
            }
            if (validate_compositor_layer(layer) != CompositorViolation::kNone) {
                ++stats.rejected_count;
                continue;
            }
            candidates[candidate_count] = i;
            ++candidate_count;
            requested_luminance += layer.luminance_nits * layer.opacity;
        }

        // Priority eviction order: keep higher priority first; tie-break by
        // nearest layer (smaller depth) and then lowest registration id.
        std::sort(
            candidates.begin(),
            candidates.begin() + static_cast<std::ptrdiff_t>(candidate_count),
            [this](std::size_t a, std::size_t b) noexcept {
                const CompositorLayer& first = layers_[a];
                const CompositorLayer& second = layers_[b];
                const CompositorPriority first_priority =
                    effective_compositor_priority(first);
                const CompositorPriority second_priority =
                    effective_compositor_priority(second);
                if (first_priority != second_priority) {
                    return static_cast<std::uint32_t>(first_priority) >
                           static_cast<std::uint32_t>(second_priority);
                }
                if (first.pose.depth_m != second.pose.depth_m) {
                    return first.pose.depth_m < second.pose.depth_m;
                }
                return first.id < second.id;
            });

        const std::size_t hardware_count =
            std::min<std::size_t>(static_cast<std::size_t>(hardware_cap), candidate_count);
        frame.hardware_layer_count = hardware_count;
        for (std::size_t i = 0; i < hardware_count; ++i) {
            frame.hardware_layers[i] = layers_[candidates[i]];
        }
        for (std::size_t i = hardware_count; i < candidate_count; ++i) {
            frame.fallback_layer_ids[frame.fallback_layer_count] =
                layers_[candidates[i]].id;
            ++frame.fallback_layer_count;
        }
        stats.fallback_merged_count = static_cast<std::uint32_t>(frame.fallback_layer_count);

        // Depth-sort submitted layers: projection first, then quad/cylinder
        // far-to-near. At equal depth, lower priority draws first so HUD/FOCUS
        // end up on top; ties resolve by id for deterministic submission.
        std::sort(
            frame.hardware_layers.begin(),
            frame.hardware_layers.begin() + static_cast<std::ptrdiff_t>(hardware_count),
            [](const CompositorLayer& first, const CompositorLayer& second) noexcept {
                const bool first_projection =
                    compositor_layer_shape(first.type) == CompositorShape::kProjection;
                const bool second_projection =
                    compositor_layer_shape(second.type) == CompositorShape::kProjection;
                if (first_projection != second_projection) {
                    return first_projection;
                }
                if (first.pose.depth_m != second.pose.depth_m) {
                    return first.pose.depth_m > second.pose.depth_m;
                }
                const CompositorPriority first_priority =
                    effective_compositor_priority(first);
                const CompositorPriority second_priority =
                    effective_compositor_priority(second);
                if (first_priority != second_priority) {
                    return static_cast<std::uint32_t>(first_priority) <
                           static_cast<std::uint32_t>(second_priority);
                }
                return first.id < second.id;
            });

        double layer_sample_bytes = 0.0;
        bool all_additive = true;
        for (std::size_t i = 0; i < hardware_count; ++i) {
            const CompositorLayer& layer = frame.hardware_layers[i];
            const CompositorShape shape = compositor_layer_shape(layer.type);
            switch (shape) {
                case CompositorShape::kProjection:
                    ++stats.hardware_projection_count;
                    break;
                case CompositorShape::kCylinder:
                    ++stats.hardware_cylinder_count;
                    break;
                case CompositorShape::kQuad:
                    ++stats.hardware_quad_count;
                    break;
            }
            if (is_crisp_text_layer(layer)) {
                ++stats.crisp_text_layer_count;
            }
            if (layer.blend_mode != CompositorBlendMode::kAdditive) {
                all_additive = false;
            }
            const double pixels =
                static_cast<double>(layer.texture_width) *
                static_cast<double>(layer.texture_height);
            const double view_multiplier =
                shape == CompositorShape::kProjection ? static_cast<double>(kAuraViewCount) : 1.0;
            layer_sample_bytes += pixels * static_cast<double>(kAuraBytesPerPixelRgba8) *
                                  view_multiplier;
        }
        stats.layer_count = static_cast<std::uint32_t>(hardware_count);
        stats.all_additive = all_additive;

        // Luminance coupling to the electrochromic dimming level.
        stats.requested_luminance_nits = requested_luminance;
        const float budget = stats.luminance_budget_nits;
        float applied_scale = 1.0f;
        if (requested_luminance > 0.0f && (requested_luminance > budget || budget <= 0.0f)) {
            applied_scale = budget <= 0.0f ? 0.0f : budget / requested_luminance;
        }
        stats.applied_luminance_scale = applied_scale;
        stats.emitted_luminance_nits = requested_luminance * applied_scale;

        // Bandwidth: both-eye scanout write plus per-layer sample reads.
        const double scanout_bytes =
            static_cast<double>(kAuraEyeWidthPx) * static_cast<double>(kAuraEyeHeightPx) *
            static_cast<double>(kAuraBytesPerPixelRgba8) *
            static_cast<double>(kAuraEyeCount);
        const double frame_bytes = scanout_bytes + layer_sample_bytes;
        stats.frame_bytes = frame_bytes;
        stats.bandwidth_hz_72_mbps = estimate_compositor_bandwidth_mbps(frame_bytes, 72);
        stats.bandwidth_hz_90_mbps = estimate_compositor_bandwidth_mbps(frame_bytes, 90);
        stats.bandwidth_hz_120_mbps = estimate_compositor_bandwidth_mbps(frame_bytes, 120);
        stats.estimated_bandwidth_mbps =
            estimate_compositor_bandwidth_mbps(frame_bytes, refresh_hz);
        return frame;
    }

private:
    std::array<CompositorLayer, kMaxRegisteredCompositorLayers> layers_{};
    std::size_t registered_count_ = 0;
};

}  // namespace bloodxr::xr

#endif  // BLOODXR_XR_MULTILAYER_COMPOSITOR_HPP

// Header-only C++20 utilities for XREAL Aura additive-optics OpenXR/Vulkan rendering.
//
// XREAL Aura uses dual 1920x1200 Sony Micro-OLED panels with additive optical
// see-through. Pure black (0, 0, 0, 0) renders as transparent "clear air", so the
// OpenXR environment blend mode is XR_ENVIRONMENT_BLEND_MODE_ADDITIVE and the
// Vulkan swapchain uses multiview with an sRGB format. The helpers below keep the
// swapchain description, clear-color validation (sRGB Delta E < 3) and Snapdragon
// Reality Elite eye-tracked foveation hints in one dependency-free header.
#pragma once

#include <array>
#include <cmath>
#include <cstdint>
#include <string_view>

namespace bloodxr::xr {

// OpenXR XrEnvironmentBlendMode values.
enum class EnvironmentBlendMode : std::uint32_t {
    kOpaque = 1,
    kAdditive = 2,
    kAlphaBlend = 3,
};

inline constexpr std::uint32_t kXrEnvironmentBlendModeOpaque = 1;
inline constexpr std::uint32_t kXrEnvironmentBlendModeAdditive = 2;
inline constexpr std::uint32_t kXrEnvironmentBlendModeAlphaBlend = 3;
inline constexpr EnvironmentBlendMode kAuraEnvironmentBlendMode = EnvironmentBlendMode::kAdditive;

// XREAL Aura display geometry: dual 1920x1200 micro-OLED panels.
inline constexpr std::uint32_t kAuraEyeWidthPx = 1920;
inline constexpr std::uint32_t kAuraEyeHeightPx = 1200;
inline constexpr std::uint32_t kAuraEyeCount = 2;
inline constexpr std::uint32_t kAuraViewCount = 2;
inline constexpr std::uint32_t kAuraSwapchainArrayLayers = 2;

// Vulkan formats used by Android XR / Vulkan swapchains.
inline constexpr std::uint32_t kVkFormatR8G8B8A8Srgb = 43;
inline constexpr std::uint32_t kVkFormatB8G8R8A8Srgb = 50;
inline constexpr std::uint32_t kAuraSwapchainFormat = kVkFormatB8G8R8A8Srgb;
inline constexpr std::uint32_t kAuraSampleCount = 1;

// OpenXR XrSwapchainCreateFlagBits / XrSwapchainUsageFlags.
inline constexpr std::uint64_t kSwapchainCreateProtectedContentBit = 0x00000001ULL;
inline constexpr std::uint64_t kSwapchainCreateStaticImageBit = 0x00000002ULL;
inline constexpr std::uint64_t kSwapchainCreateVulkanMultiviewBit = 0x00000008ULL;
inline constexpr std::uint64_t kSwapchainUsageColorAttachmentBit = 0x00000001ULL;
inline constexpr std::uint64_t kSwapchainUsageSampledBit = 0x00000002ULL;

// sRGB Delta E threshold for the additive clear color's black-point accuracy.
inline constexpr float kAuraSrgbDeltaEThreshold = 3.0f;

struct LinearColor {
    float r = 0.0f;
    float g = 0.0f;
    float b = 0.0f;
    float a = 0.0f;

    constexpr bool operator==(const LinearColor&) const noexcept = default;
};

// Additive optics clear color: black plus zero alpha disappears in see-through.
inline constexpr LinearColor kAdditiveTransparentClear = {0.0f, 0.0f, 0.0f, 0.0f};

// Linear-light to sRGB transfer function (IEC 61966-2-1).
inline float linear_to_srgb(float linear) noexcept {
    if (!(linear > 0.0f)) {
        return 0.0f;
    }
    if (linear >= 1.0f) {
        return 1.0f;
    }
    if (linear <= 0.0031308f) {
        return linear * 12.92f;
    }
    return 1.055f * std::pow(linear, 1.0f / 2.4f) - 0.055f;
}

// sRGB to linear-light transfer function.
inline float srgb_to_linear(float encoded) noexcept {
    if (!(encoded > 0.0f)) {
        return 0.0f;
    }
    if (encoded >= 1.0f) {
        return 1.0f;
    }
    if (encoded <= 0.04045f) {
        return encoded / 12.92f;
    }
    return std::pow((encoded + 0.055f) / 1.055f, 2.4f);
}

struct LabColor {
    float l = 0.0f;
    float a = 0.0f;
    float b = 0.0f;

    constexpr bool operator==(const LabColor&) const noexcept = default;
};

// Converts linear-light RGB to CIE L*a*b* (D65, 2-degree observer) via sRGB.
inline LabColor linear_rgb_to_lab(const LinearColor& color) noexcept {
    const double r = static_cast<double>(linear_to_srgb(color.r));
    const double g = static_cast<double>(linear_to_srgb(color.g));
    const double b = static_cast<double>(linear_to_srgb(color.b));

    const double x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b;
    const double y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b;
    const double z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b;

    constexpr double kEpsilon = 216.0 / 24389.0;
    constexpr double kKappa = 24389.0 / 27.0;
    const auto f = [](double t) noexcept -> double {
        return t > kEpsilon ? std::cbrt(t) : (kKappa * t + 16.0) / 116.0;
    };

    // D65 reference white.
    const double fx = f(x / 0.95047);
    const double fy = f(y / 1.00000);
    const double fz = f(z / 1.08883);

    LabColor lab;
    lab.l = static_cast<float>(116.0 * fy - 16.0);
    lab.a = static_cast<float>(500.0 * (fx - fy));
    lab.b = static_cast<float>(200.0 * (fy - fz));
    return lab;
}

inline float delta_e_76(const LabColor& first, const LabColor& second) noexcept {
    const double dl = static_cast<double>(first.l) - static_cast<double>(second.l);
    const double da = static_cast<double>(first.a) - static_cast<double>(second.a);
    const double db = static_cast<double>(first.b) - static_cast<double>(second.b);
    return static_cast<float>(std::sqrt(dl * dl + da * da + db * db));
}

// CIE76 color difference between two linear-light colors compared in sRGB Lab.
inline float srgb_delta_e(const LinearColor& first, const LinearColor& second) noexcept {
    return delta_e_76(linear_rgb_to_lab(first), linear_rgb_to_lab(second));
}

inline bool is_pure_additive_black(const LinearColor& color, float max_delta_e = kAuraSrgbDeltaEThreshold) noexcept {
    if (!std::isfinite(color.r) || !std::isfinite(color.g) || !std::isfinite(color.b) ||
        !std::isfinite(color.a)) {
        return false;
    }
    if (color.a != 0.0f) {
        return false;
    }
    if (color.r < 0.0f || color.g < 0.0f || color.b < 0.0f) {
        return false;
    }
    if (!(max_delta_e > 0.0f) || !std::isfinite(max_delta_e)) {
        return false;
    }
    return srgb_delta_e(color, kAdditiveTransparentClear) < max_delta_e;
}

// Description of the OpenXR swapchain backing Blood XR's additive stereo views.
struct AdditiveSwapchainSpec {
    std::uint32_t width = kAuraEyeWidthPx;
    std::uint32_t height = kAuraEyeHeightPx;
    std::uint32_t array_size = kAuraSwapchainArrayLayers;
    std::uint32_t view_count = kAuraViewCount;
    std::uint32_t sample_count = kAuraSampleCount;
    std::uint32_t format = kAuraSwapchainFormat;
    EnvironmentBlendMode blend_mode = kAuraEnvironmentBlendMode;
    std::uint64_t create_flags = kSwapchainCreateVulkanMultiviewBit;
    std::uint64_t usage_flags = kSwapchainUsageColorAttachmentBit | kSwapchainUsageSampledBit;
    bool multiview = true;
    LinearColor clear_color = kAdditiveTransparentClear;

    constexpr bool operator==(const AdditiveSwapchainSpec&) const noexcept = default;
};

inline AdditiveSwapchainSpec make_aura_additive_swapchain() noexcept {
    return AdditiveSwapchainSpec{};
}

struct AdditiveSwapchainCheck {
    bool dimensions_ok = false;
    bool multiview_ok = false;
    bool format_ok = false;
    bool blend_mode_ok = false;
    bool clear_color_ok = false;
    bool usage_ok = false;

    constexpr bool valid() const noexcept {
        return dimensions_ok && multiview_ok && format_ok && blend_mode_ok && clear_color_ok && usage_ok;
    }

    constexpr bool operator==(const AdditiveSwapchainCheck&) const noexcept = default;
};

inline AdditiveSwapchainCheck validate_additive_swapchain(
    const AdditiveSwapchainSpec& spec,
    float delta_e_threshold = kAuraSrgbDeltaEThreshold) noexcept {
    AdditiveSwapchainCheck check;
    check.dimensions_ok = spec.width == kAuraEyeWidthPx && spec.height == kAuraEyeHeightPx &&
                          spec.sample_count == kAuraSampleCount;
    check.multiview_ok = spec.multiview && spec.view_count == kAuraViewCount &&
                         spec.array_size == kAuraSwapchainArrayLayers &&
                         (spec.create_flags & kSwapchainCreateVulkanMultiviewBit) != 0ULL;
    check.format_ok = spec.format == kVkFormatR8G8B8A8Srgb || spec.format == kVkFormatB8G8R8A8Srgb;
    check.blend_mode_ok = spec.blend_mode == EnvironmentBlendMode::kAdditive;
    check.clear_color_ok = is_pure_additive_black(spec.clear_color, delta_e_threshold);
    check.usage_ok = (spec.usage_flags & kSwapchainUsageColorAttachmentBit) != 0ULL;
    return check;
}

// Eye-tracked foveated rendering levels matching XR_FB_foveation_configuration.
enum class FoveationLevel : std::uint32_t {
    kNone = 0,
    kLow = 1,
    kMedium = 2,
    kHigh = 3,
};

// Informational OpenXR extension hints for Aura's Snapdragon Reality Elite pipeline.
inline constexpr std::string_view kAuraFoveationExtension = "XR_META_foveation_eye_tracked";
inline constexpr std::string_view kAuraFoveationConfigurationExtension = "XR_FB_foveation_configuration";
inline constexpr std::string_view kAuraFoveationVulkanExtension = "XR_FB_foveation_vulkan";
inline constexpr std::array<std::string_view, 3> kAuraFoveationExtensionHints = {
    kAuraFoveationExtension,
    kAuraFoveationConfigurationExtension,
    kAuraFoveationVulkanExtension,
};

struct FoveationHint {
    bool enabled = true;
    bool eye_tracked = true;
    bool dynamic = true;
    FoveationLevel level = FoveationLevel::kHigh;
    // Keep the foveal detail inside Aura's 54x34 degree comfort cone.
    float foveal_cone_horizontal_deg = 54.0f;
    float foveal_cone_vertical_deg = 34.0f;
    // Vulkan fragment density map tile size in pixels for Adreno.
    std::uint32_t fragment_density_tile_px = 16;
    bool supports_kernel_async = true;

    constexpr bool operator==(const FoveationHint&) const noexcept = default;
};

// Recommends foveation strength for a target refresh rate and tracking capability.
inline FoveationHint make_aura_foveation_hint(
    int refresh_hz,
    bool eye_tracking_supported = true) noexcept {
    FoveationHint hint;
    hint.eye_tracked = eye_tracking_supported;
    hint.dynamic = eye_tracking_supported;
    if (refresh_hz >= 120) {
        hint.level = FoveationLevel::kHigh;
    } else if (refresh_hz >= 90) {
        hint.level = FoveationLevel::kMedium;
    } else {
        hint.level = FoveationLevel::kLow;
    }
    if (!eye_tracking_supported) {
        // Without eye tracking, keep fixed foveation conservative to avoid
        // visible peripheral aliasing in additive see-through UI.
        hint.level = FoveationLevel::kLow;
    }
    return hint;
}

}  // namespace bloodxr::xr

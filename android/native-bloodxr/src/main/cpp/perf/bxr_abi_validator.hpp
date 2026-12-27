// Header-only C++20 validator and sanitizer for the bxr.abi v1 frame boundary.
//
// Community Blood XR plugins exchange untyped IntArray/FloatArray buffers with
// the host. A buggy plugin can report counts above the configured caps, emit
// non-finite transforms or environment values, point a draw past the instance
// buffer, or request a non-black clear in additive AR. Left unchecked those
// values reach Vulkan and can corrupt draws or flash additive waveguides white.
//
// The helpers below validate the boot config, clamp counts, sanitize bad values
// in place and latch a quarantine counter after repeated corrupt frames. Every
// ABI constant comes from abi.h so the Kotlin mirror stays in lockstep with the
// generated contract.
#ifndef BXR_ABI_VALIDATOR_HPP
#define BXR_ABI_VALIDATOR_HPP

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <span>
#include <string_view>
#include <vector>

#include "../abi.h"

namespace bloodxr::perf {

// Violation report bits. The names and bit positions mirror BxrAbiViolation.
inline constexpr std::uint32_t kViolationNone = 0u;
inline constexpr std::uint32_t kViolationConfigTooShort = 1u << 0;
inline constexpr std::uint32_t kViolationVersionMismatch = 1u << 1;
inline constexpr std::uint32_t kViolationMaxInstancesInvalid = 1u << 2;
inline constexpr std::uint32_t kViolationMaxDrawsInvalid = 1u << 3;
inline constexpr std::uint32_t kViolationMaxEventsInvalid = 1u << 4;
inline constexpr std::uint32_t kViolationTargetHzInvalid = 1u << 5;
inline constexpr std::uint32_t kViolationWantsUnknownBits = 1u << 6;
inline constexpr std::uint32_t kViolationOutHeaderTooShort = 1u << 7;
inline constexpr std::uint32_t kViolationInstanceBufferTooShort = 1u << 8;
inline constexpr std::uint32_t kViolationDrawBufferTooShort = 1u << 9;
inline constexpr std::uint32_t kViolationEventBufferTooShort = 1u << 10;
inline constexpr std::uint32_t kViolationEnvBufferTooShort = 1u << 11;
inline constexpr std::uint32_t kViolationInstanceCountOutOfBounds = 1u << 12;
inline constexpr std::uint32_t kViolationDrawCountOutOfBounds = 1u << 13;
inline constexpr std::uint32_t kViolationEventCountOutOfBounds = 1u << 14;
inline constexpr std::uint32_t kViolationDrawRangeOutOfBounds = 1u << 15;
inline constexpr std::uint32_t kViolationInstanceNonFinite = 1u << 16;
inline constexpr std::uint32_t kViolationInstanceRotationInvalid = 1u << 17;
inline constexpr std::uint32_t kViolationEnvironmentNonFinite = 1u << 18;
inline constexpr std::uint32_t kViolationArClearNotBlack = 1u << 19;

// bxr.abi v1 contract constants, typed and renamed locally.
inline constexpr std::int32_t kAbiVersion = static_cast<std::int32_t>(VERSION);
inline constexpr std::size_t kCfgWords = static_cast<std::size_t>(CFG_WORDS);
inline constexpr std::size_t kCfgVersion = static_cast<std::size_t>(CFG_VERSION);
inline constexpr std::size_t kCfgMaxInstances = static_cast<std::size_t>(CFG_MAX_INSTANCES);
inline constexpr std::size_t kCfgMaxDraws = static_cast<std::size_t>(CFG_MAX_DRAWS);
inline constexpr std::size_t kCfgMaxEvents = static_cast<std::size_t>(CFG_MAX_EVENTS);
inline constexpr std::size_t kCfgWants = static_cast<std::size_t>(CFG_WANTS);
inline constexpr std::size_t kCfgTargetHz = static_cast<std::size_t>(CFG_TARGET_HZ);

inline constexpr std::int32_t kKnownWantsMask = static_cast<std::int32_t>(
    WANT_VR | WANT_AR | WANT_HANDS | WANT_PLANES | WANT_DEPTH | WANT_LIGHT |
    WANT_ANCHORS | WANT_NO_MENU | WANT_MENU_RIGHT | WANT_RUN_ON);

inline constexpr std::size_t kOutWords = static_cast<std::size_t>(OUT_WORDS);
inline constexpr std::size_t kOutDraws = static_cast<std::size_t>(OUT_DRAWS);
inline constexpr std::size_t kOutInstances = static_cast<std::size_t>(OUT_INSTANCES);
inline constexpr std::size_t kOutEvents = static_cast<std::size_t>(OUT_EVENTS);

inline constexpr std::size_t kInstanceStride = static_cast<std::size_t>(INSTANCE_STRIDE);
inline constexpr std::size_t kInstPos = static_cast<std::size_t>(INST_POS);
inline constexpr std::size_t kInstColor = static_cast<std::size_t>(INST_COLOR);
inline constexpr std::size_t kInstRot = static_cast<std::size_t>(INST_ROT);
inline constexpr std::size_t kInstScale = static_cast<std::size_t>(INST_SCALE);
inline constexpr std::size_t kInstParam = static_cast<std::size_t>(INST_PARAM);

inline constexpr std::size_t kDrawStride = static_cast<std::size_t>(DRAW_STRIDE);
inline constexpr std::size_t kDrawFirst = static_cast<std::size_t>(DRAW_FIRST);
inline constexpr std::size_t kDrawCount = static_cast<std::size_t>(DRAW_COUNT);
inline constexpr std::size_t kEventStride = static_cast<std::size_t>(EVENT_STRIDE);
inline constexpr std::size_t kEnvWords = static_cast<std::size_t>(ENV_WORDS);
inline constexpr std::size_t kEnvSunDir = static_cast<std::size_t>(ENV_SUN_DIR);
inline constexpr std::size_t kEnvExposure = static_cast<std::size_t>(ENV_EXPOSURE);
inline constexpr std::size_t kEnvFogEnd = static_cast<std::size_t>(ENV_FOG_END);

inline constexpr std::int32_t kModeVr = static_cast<std::int32_t>(MODE_VR);
inline constexpr std::int32_t kModeAr = static_cast<std::int32_t>(MODE_AR);
inline constexpr std::int32_t kBlendAdditive = static_cast<std::int32_t>(BLEND_ADDITIVE);

// Sane bounds for boot configuration and plugin-provided buffers.
inline constexpr std::int32_t kDefaultMaxInstances = 4096;
inline constexpr std::int32_t kDefaultMaxDraws = 512;
inline constexpr std::int32_t kDefaultMaxEvents = 128;
inline constexpr std::int32_t kDefaultTargetHz = 120;
inline constexpr std::int32_t kMaxInstancesCap = 65536;
inline constexpr std::int32_t kMaxDrawsCap = 16384;
inline constexpr std::int32_t kMaxEventsCap = 4096;
inline constexpr std::int32_t kDefaultQuarantineThreshold = 3;

inline constexpr bool is_supported_target_hz(std::int32_t hz) noexcept {
    return hz == 72 || hz == 90 || hz == 120;
}

// A non-finite environment word is replaced with a dark, safe value. Colors
// fall back to black rather than white so additive waveguides stay dark.
inline constexpr float environment_fallback(std::size_t index) noexcept {
    switch (index) {
        case kEnvSunDir + 1:
            return 1.0f;
        case kEnvExposure:
            return 1.0f;
        case kEnvFogEnd:
            return 52.0f;
        default:
            return 0.0f;
    }
}

inline constexpr std::string_view violation_code(std::uint32_t single_bit) noexcept {
    switch (single_bit) {
        case kViolationConfigTooShort:
            return std::string_view{"CONFIG_TOO_SHORT"};
        case kViolationVersionMismatch:
            return std::string_view{"VERSION_MISMATCH"};
        case kViolationMaxInstancesInvalid:
            return std::string_view{"MAX_INSTANCES_INVALID"};
        case kViolationMaxDrawsInvalid:
            return std::string_view{"MAX_DRAWS_INVALID"};
        case kViolationMaxEventsInvalid:
            return std::string_view{"MAX_EVENTS_INVALID"};
        case kViolationTargetHzInvalid:
            return std::string_view{"TARGET_HZ_INVALID"};
        case kViolationWantsUnknownBits:
            return std::string_view{"WANTS_UNKNOWN_BITS"};
        case kViolationOutHeaderTooShort:
            return std::string_view{"OUT_HEADER_TOO_SHORT"};
        case kViolationInstanceBufferTooShort:
            return std::string_view{"INSTANCE_BUFFER_TOO_SHORT"};
        case kViolationDrawBufferTooShort:
            return std::string_view{"DRAW_BUFFER_TOO_SHORT"};
        case kViolationEventBufferTooShort:
            return std::string_view{"EVENT_BUFFER_TOO_SHORT"};
        case kViolationEnvBufferTooShort:
            return std::string_view{"ENV_BUFFER_TOO_SHORT"};
        case kViolationInstanceCountOutOfBounds:
            return std::string_view{"INSTANCE_COUNT_OUT_OF_BOUNDS"};
        case kViolationDrawCountOutOfBounds:
            return std::string_view{"DRAW_COUNT_OUT_OF_BOUNDS"};
        case kViolationEventCountOutOfBounds:
            return std::string_view{"EVENT_COUNT_OUT_OF_BOUNDS"};
        case kViolationDrawRangeOutOfBounds:
            return std::string_view{"DRAW_RANGE_OUT_OF_BOUNDS"};
        case kViolationInstanceNonFinite:
            return std::string_view{"INSTANCE_NON_FINITE"};
        case kViolationInstanceRotationInvalid:
            return std::string_view{"INSTANCE_ROTATION_INVALID"};
        case kViolationEnvironmentNonFinite:
            return std::string_view{"ENVIRONMENT_NON_FINITE"};
        case kViolationArClearNotBlack:
            return std::string_view{"AR_CLEAR_NOT_BLACK"};
        default:
            return std::string_view{"UNKNOWN"};
    }
}

inline std::vector<std::string_view> violation_codes(std::uint32_t mask) {
    std::vector<std::string_view> codes;
    for (std::uint32_t bit = 1u; bit != 0u; bit <<= 1u) {
        if ((mask & bit) != 0u) {
            codes.push_back(violation_code(bit));
        }
    }
    return codes;
}

struct BootConfigValidation {
    std::uint32_t violations = kViolationNone;
    std::array<std::int32_t, kCfgWords> sanitized{};

    constexpr bool clean() const noexcept { return violations == kViolationNone; }
    constexpr bool has_violation(std::uint32_t bit) const noexcept {
        return (violations & bit) != 0u;
    }
};

inline BootConfigValidation validate_boot_config(
    std::span<const std::int32_t> config) noexcept {
    BootConfigValidation result;

    // Defaults are always valid so a truncated/garbage config still yields a
    // usable boot contract.
    result.sanitized.fill(0);
    result.sanitized[kCfgVersion] = kAbiVersion;
    result.sanitized[kCfgMaxInstances] = kDefaultMaxInstances;
    result.sanitized[kCfgMaxDraws] = kDefaultMaxDraws;
    result.sanitized[kCfgMaxEvents] = kDefaultMaxEvents;
    result.sanitized[kCfgTargetHz] = kDefaultTargetHz;
    result.sanitized[kCfgWants] = 0;

    const std::size_t copy_count = config.size() < kCfgWords ? config.size() : kCfgWords;
    for (std::size_t i = 0; i < copy_count; ++i) {
        result.sanitized[i] = config[i];
    }
    if (config.size() < kCfgWords) {
        result.violations |= kViolationConfigTooShort;
    }

    const auto present = [&config](std::size_t word) noexcept {
        return word < config.size();
    };

    if (present(kCfgVersion) && config[kCfgVersion] != kAbiVersion) {
        result.violations |= kViolationVersionMismatch;
    }
    result.sanitized[kCfgVersion] = kAbiVersion;

    const auto validate_limit = [&](std::size_t word,
                                    std::int32_t fallback,
                                    std::int32_t cap,
                                    std::uint32_t bit) noexcept {
        if (!present(word)) {
            result.sanitized[word] = fallback;
            return;
        }
        const std::int32_t value = config[word];
        if (value <= 0 || value > cap) {
            result.violations |= bit;
            result.sanitized[word] = fallback;
        } else {
            result.sanitized[word] = value;
        }
    };
    validate_limit(kCfgMaxInstances, kDefaultMaxInstances, kMaxInstancesCap,
                   kViolationMaxInstancesInvalid);
    validate_limit(kCfgMaxDraws, kDefaultMaxDraws, kMaxDrawsCap,
                   kViolationMaxDrawsInvalid);
    validate_limit(kCfgMaxEvents, kDefaultMaxEvents, kMaxEventsCap,
                   kViolationMaxEventsInvalid);

    result.sanitized[kCfgTargetHz] = kDefaultTargetHz;
    if (present(kCfgTargetHz)) {
        const std::int32_t hz = config[kCfgTargetHz];
        if (is_supported_target_hz(hz)) {
            result.sanitized[kCfgTargetHz] = hz;
        } else {
            result.violations |= kViolationTargetHzInvalid;
        }
    }

    if (present(kCfgWants)) {
        const std::int32_t wants = config[kCfgWants];
        if (wants < 0 || (wants & ~kKnownWantsMask) != 0) {
            result.violations |= kViolationWantsUnknownBits;
        }
        result.sanitized[kCfgWants] = wants & kKnownWantsMask;
    }

    return result;
}

struct FrameBufferViews {
    std::span<std::int32_t> out;
    std::span<float> inst;
    std::span<std::int32_t> draws;
    std::span<std::int32_t> events;
    std::span<float> env;
};

struct FrameValidationOptions {
    std::int32_t maxInstances = kDefaultMaxInstances;
    std::int32_t maxDraws = kDefaultMaxDraws;
    std::int32_t maxEvents = kDefaultMaxEvents;
    std::int32_t mode = kModeAr;
    std::int32_t blend = kBlendAdditive;
    // Only meaningful when mode == MODE_AR or blend == BLEND_ADDITIVE; AR
    // additive optics require pure black RGB so see-through stays transparent.
    std::array<float, 4> clearColor = {0.0f, 0.0f, 0.0f, 0.0f};
};

inline FrameValidationOptions options_from_boot_config(
    const BootConfigValidation& boot) noexcept {
    FrameValidationOptions options;
    options.maxInstances = boot.sanitized[kCfgMaxInstances];
    options.maxDraws = boot.sanitized[kCfgMaxDraws];
    options.maxEvents = boot.sanitized[kCfgMaxEvents];
    return options;
}

struct FrameValidationResult {
    std::uint32_t violations = kViolationNone;
    std::int32_t instanceCount = 0;
    std::int32_t drawCount = 0;
    std::int32_t eventCount = 0;
    std::int32_t sanitizedInstances = 0;
    std::int32_t sanitizedEnvironmentValues = 0;
    std::array<float, 4> sanitizedClearColor = {0.0f, 0.0f, 0.0f, 0.0f};

    constexpr bool clean() const noexcept { return violations == kViolationNone; }
    constexpr bool has_violation(std::uint32_t bit) const noexcept {
        return (violations & bit) != 0u;
    }
};

inline constexpr bool is_pure_black_rgb(const std::array<float, 4>& color) noexcept {
    return std::isfinite(color[0]) && std::isfinite(color[1]) &&
           std::isfinite(color[2]) && color[0] == 0.0f && color[1] == 0.0f &&
           color[2] == 0.0f;
}

// Validates and sanitizes one bxr.frame output in place.
//
// Clean frames are left byte-for-byte untouched. Bad counts are clamped before
// any indexing, bad transforms/environment words are replaced with safe
// finite values, draw ranges are clamped inside the actual instance count, and
// AR/additive clear colors are forced to pure black. Instance color at
// INST_COLOR is a packed unorm8x4 word (not a float lane), so finiteness is
// intentionally not checked on that word.
inline FrameValidationResult validate_and_sanitize_frame(
    const FrameBufferViews& frame,
    const FrameValidationOptions& options = FrameValidationOptions{}) noexcept {
    FrameValidationResult result;

    const auto sanitize_limit = [&result](std::int32_t value,
                                          std::int32_t fallback,
                                          std::int32_t cap,
                                          std::uint32_t bit) noexcept {
        if (value <= 0 || value > cap) {
            result.violations |= bit;
            return fallback;
        }
        return value;
    };
    const std::int32_t maxInstances =
        sanitize_limit(options.maxInstances, kDefaultMaxInstances, kMaxInstancesCap,
                       kViolationMaxInstancesInvalid);
    const std::int32_t maxDraws =
        sanitize_limit(options.maxDraws, kDefaultMaxDraws, kMaxDrawsCap,
                       kViolationMaxDrawsInvalid);
    const std::int32_t maxEvents =
        sanitize_limit(options.maxEvents, kDefaultMaxEvents, kMaxEventsCap,
                       kViolationMaxEventsInvalid);

    result.sanitizedClearColor = options.clearColor;
    if (options.mode == kModeAr || options.blend == kBlendAdditive) {
        if (!is_pure_black_rgb(options.clearColor)) {
            result.violations |= kViolationArClearNotBlack;
        }
        result.sanitizedClearColor = {0.0f, 0.0f, 0.0f, 0.0f};
    }

    const std::size_t expectedInstWords =
        static_cast<std::size_t>(maxInstances) * kInstanceStride;
    if (frame.inst.size() < expectedInstWords) {
        result.violations |= kViolationInstanceBufferTooShort;
    }
    const std::size_t instCapacityWords = frame.inst.size() / kInstanceStride;
    const std::size_t instCapSize =
        instCapacityWords < static_cast<std::size_t>(maxInstances)
            ? instCapacityWords
            : static_cast<std::size_t>(maxInstances);
    const std::int32_t instCap = static_cast<std::int32_t>(instCapSize);

    if (frame.draws.size() <
        static_cast<std::size_t>(maxDraws) * kDrawStride) {
        result.violations |= kViolationDrawBufferTooShort;
    }
    const std::size_t drawCapacityWords = frame.draws.size() / kDrawStride;
    const std::size_t drawCapSize =
        drawCapacityWords < static_cast<std::size_t>(maxDraws)
            ? drawCapacityWords
            : static_cast<std::size_t>(maxDraws);
    const std::int32_t drawCap = static_cast<std::int32_t>(drawCapSize);

    if (frame.events.size() <
        static_cast<std::size_t>(maxEvents) * kEventStride) {
        result.violations |= kViolationEventBufferTooShort;
    }
    const std::size_t eventCapacityWords = frame.events.size() / kEventStride;
    const std::size_t eventCapSize =
        eventCapacityWords < static_cast<std::size_t>(maxEvents)
            ? eventCapacityWords
            : static_cast<std::size_t>(maxEvents);
    const std::int32_t eventCap = static_cast<std::int32_t>(eventCapSize);

    const std::size_t envAvailableWords =
        frame.env.size() < kEnvWords ? frame.env.size() : kEnvWords;
    if (frame.env.size() < kEnvWords) {
        result.violations |= kViolationEnvBufferTooShort;
    }

    if (frame.out.size() < kOutWords) {
        result.violations |= kViolationOutHeaderTooShort;
    } else {
        const auto clamp_count = [&result](std::int32_t& word,
                                           std::int32_t cap,
                                           std::uint32_t bit) noexcept {
            const std::int32_t value = word;
            if (value < 0) {
                result.violations |= bit;
                word = 0;
                return std::int32_t{0};
            }
            if (value > cap) {
                result.violations |= bit;
                word = cap;
                return cap;
            }
            return value;
        };
        result.instanceCount =
            clamp_count(frame.out[kOutInstances], instCap,
                        kViolationInstanceCountOutOfBounds);
        result.drawCount =
            clamp_count(frame.out[kOutDraws], drawCap,
                        kViolationDrawCountOutOfBounds);
        result.eventCount =
            clamp_count(frame.out[kOutEvents], eventCap,
                        kViolationEventCountOutOfBounds);
    }

    for (std::int32_t i = 0; i < result.instanceCount; ++i) {
        const std::size_t base = static_cast<std::size_t>(i) * kInstanceStride;
        bool modified = false;

        for (std::size_t lane = 0; lane < 3; ++lane) {
            float& value = frame.inst[base + kInstPos + lane];
            if (!std::isfinite(value)) {
                value = 0.0f;
                result.violations |= kViolationInstanceNonFinite;
                modified = true;
            }
        }

        // INST_COLOR is one packed unorm8x4 word shared with the start of the
        // 12-float stride; every bit pattern is a valid RGBA color and a white
        // color (0xffffffff) looks like NaN as a float, so skip it here.

        bool rotation_non_finite = false;
        for (std::size_t lane = 0; lane < 4; ++lane) {
            if (!std::isfinite(frame.inst[base + kInstRot + lane])) {
                rotation_non_finite = true;
                break;
            }
        }
        if (rotation_non_finite) {
            frame.inst[base + kInstRot + 0] = 0.0f;
            frame.inst[base + kInstRot + 1] = 0.0f;
            frame.inst[base + kInstRot + 2] = 0.0f;
            frame.inst[base + kInstRot + 3] = 1.0f;
            result.violations |= kViolationInstanceNonFinite;
            modified = true;
        } else {
            const double x = static_cast<double>(frame.inst[base + kInstRot + 0]);
            const double y = static_cast<double>(frame.inst[base + kInstRot + 1]);
            const double z = static_cast<double>(frame.inst[base + kInstRot + 2]);
            const double w = static_cast<double>(frame.inst[base + kInstRot + 3]);
            const double length_squared = x * x + y * y + z * z + w * w;
            if (!std::isfinite(length_squared) || !(length_squared > 1e-12)) {
                frame.inst[base + kInstRot + 0] = 0.0f;
                frame.inst[base + kInstRot + 1] = 0.0f;
                frame.inst[base + kInstRot + 2] = 0.0f;
                frame.inst[base + kInstRot + 3] = 1.0f;
                result.violations |= kViolationInstanceRotationInvalid;
                modified = true;
            }
        }

        for (std::size_t lane = 0; lane < 3; ++lane) {
            float& value = frame.inst[base + kInstScale + lane];
            if (!std::isfinite(value)) {
                value = 1.0f;
                result.violations |= kViolationInstanceNonFinite;
                modified = true;
            }
        }

        float& param = frame.inst[base + kInstParam];
        if (!std::isfinite(param)) {
            param = 0.0f;
            result.violations |= kViolationInstanceNonFinite;
            modified = true;
        }

        if (modified) {
            ++result.sanitizedInstances;
        }
    }

    for (std::int32_t d = 0; d < result.drawCount; ++d) {
        const std::size_t base = static_cast<std::size_t>(d) * kDrawStride;
        std::int32_t first = frame.draws[base + kDrawFirst];
        std::int32_t count = frame.draws[base + kDrawCount];
        const bool valid = first >= 0 && count >= 0 &&
                           first <= result.instanceCount &&
                           count <= result.instanceCount - first;
        if (!valid) {
            result.violations |= kViolationDrawRangeOutOfBounds;
            if (first < 0) {
                first = 0;
            }
            if (first > result.instanceCount) {
                first = result.instanceCount;
            }
            if (count < 0) {
                count = 0;
            }
            if (count > result.instanceCount - first) {
                count = result.instanceCount - first;
            }
            frame.draws[base + kDrawFirst] = first;
            frame.draws[base + kDrawCount] = count;
        }
    }

    for (std::size_t i = 0; i < envAvailableWords; ++i) {
        if (!std::isfinite(frame.env[i])) {
            frame.env[i] = environment_fallback(i);
            result.violations |= kViolationEnvironmentNonFinite;
            ++result.sanitizedEnvironmentValues;
        }
    }

    return result;
}

// Consecutive corrupt frames from one plugin latch a quarantine. A clean frame
// resets the streak only while the plugin is still trusted; once quarantined it
// stays latched until release_quarantine()/reset() is called explicitly.
struct PluginQuarantine {
    std::int32_t corruptFrameThreshold = kDefaultQuarantineThreshold;
    std::int32_t consecutiveCorruptFrames = 0;
    bool quarantined = false;
    std::uint64_t totalFrames = 0;
    std::uint64_t totalCorruptFrames = 0;
    std::uint32_t quarantineCount = 0;

    explicit PluginQuarantine(std::int32_t threshold = kDefaultQuarantineThreshold) noexcept
        : corruptFrameThreshold(threshold > 0 ? threshold : 1) {}

    bool record_frame(bool clean) noexcept {
        ++totalFrames;
        if (clean) {
            if (!quarantined) {
                consecutiveCorruptFrames = 0;
            }
            return quarantined;
        }
        ++totalCorruptFrames;
        if (!quarantined) {
            if (consecutiveCorruptFrames < corruptFrameThreshold) {
                ++consecutiveCorruptFrames;
            }
            if (consecutiveCorruptFrames >= corruptFrameThreshold) {
                quarantined = true;
                ++quarantineCount;
            }
        }
        return quarantined;
    }

    void release_quarantine() noexcept {
        consecutiveCorruptFrames = 0;
        quarantined = false;
    }

    void reset() noexcept {
        consecutiveCorruptFrames = 0;
        quarantined = false;
        totalFrames = 0;
        totalCorruptFrames = 0;
        quarantineCount = 0;
    }
};

inline bool record_frame(PluginQuarantine& quarantine,
                         const FrameValidationResult& result) noexcept {
    return quarantine.record_frame(result.clean());
}

// Convenience wrapper mirroring the Kotlin validator class: validates with a
// fixed boot configuration and updates quarantine state per frame.
struct AbiFrameValidator {
    FrameValidationOptions options{};
    PluginQuarantine quarantine{};

    explicit AbiFrameValidator(
        FrameValidationOptions validation_options = FrameValidationOptions{},
        std::int32_t quarantine_threshold = kDefaultQuarantineThreshold) noexcept
        : options(validation_options), quarantine(quarantine_threshold) {}

    FrameValidationResult validate(const FrameBufferViews& frame) noexcept {
        const FrameValidationResult result =
            validate_and_sanitize_frame(frame, options);
        quarantine.record_frame(result.clean());
        return result;
    }

    bool is_quarantined() const noexcept { return quarantine.quarantined; }
    void reset_quarantine() noexcept { quarantine.reset(); }
    void release_quarantine() noexcept { quarantine.release_quarantine(); }
};

}  // namespace bloodxr::perf

#endif  // BXR_ABI_VALIDATOR_HPP

// Header-only C++20 frame pacing and latency prediction for XREAL Aura.
//
// Supports the Aura panel refresh ladder (120 / 90 / 72 Hz), rolling p50/p95/p99
// frame-duration statistics over a fixed ring buffer (no heap allocation), the
// XREAL X1S co-processor's ~3 ms motion-to-photon prediction window, and thermal
// budget warning flags for the Snapdragon Reality Elite compute puck.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace bloodxr::xr {

inline constexpr std::array<int, 3> kSupportedRefreshRatesHz = {120, 90, 72};
inline constexpr double kX1sMotionToPhotonMs = 3.0;
inline constexpr std::size_t kDefaultFrameStatsWindow = 240;

// Thermal budget defaults for the actively cooled Reality Elite puck.
inline constexpr double kAuraThermalWarningC = 42.0;
inline constexpr double kAuraThermalThrottleC = 47.0;
inline constexpr double kAuraP95BudgetRatio = 0.95;
inline constexpr double kAuraP99BudgetRatio = 1.00;
inline constexpr double kAuraX1sLatencyBudgetMs = 3.5;
inline constexpr std::size_t kAuraSustainedOverBudgetFrames = 5;

inline constexpr bool is_supported_refresh_rate(int refresh_hz) noexcept {
    return refresh_hz == 120 || refresh_hz == 90 || refresh_hz == 72;
}

inline constexpr int normalize_refresh_rate(int refresh_hz) noexcept {
    if (refresh_hz >= 105) {
        return 120;
    }
    if (refresh_hz >= 80) {
        return 90;
    }
    return 72;
}

// Target frame interval in milliseconds for a refresh rate.
inline constexpr double frame_budget_ms(int refresh_hz) noexcept {
    return refresh_hz > 0 ? 1000.0 / static_cast<double>(refresh_hz) : 0.0;
}

// Next lower supported refresh rate in the 120 -> 90 -> 72 ladder.
inline constexpr int next_lower_refresh_rate(int refresh_hz) noexcept {
    if (refresh_hz > 90) {
        return 90;
    }
    if (refresh_hz > 72) {
        return 72;
    }
    return 72;
}

struct FrameDurationStats {
    double min_ms = 0.0;
    double p50_ms = 0.0;
    double p95_ms = 0.0;
    double p99_ms = 0.0;
    double max_ms = 0.0;
    double mean_ms = 0.0;
    std::size_t samples = 0;

    constexpr bool empty() const noexcept { return samples == 0; }
    constexpr bool operator==(const FrameDurationStats&) const noexcept = default;
};

// Fixed-capacity rolling frame-duration buffer. add() and snapshot() do not allocate.
template <std::size_t Capacity = kDefaultFrameStatsWindow>
class RollingFrameStats {
    static_assert(Capacity > 0, "rolling frame stats capacity must be positive");

public:
    static constexpr std::size_t capacity = Capacity;

    void add(double duration_ms) noexcept {
        if (!std::isfinite(duration_ms) || duration_ms <= 0.0) {
            return;
        }
        samples_[write_index_] = duration_ms;
        write_index_ = (write_index_ + 1) % Capacity;
        if (count_ < Capacity) {
            ++count_;
        }
    }

    void clear() noexcept {
        write_index_ = 0;
        count_ = 0;
    }

    constexpr std::size_t count() const noexcept { return count_; }
    constexpr bool empty() const noexcept { return count_ == 0; }

    double mean_ms() const noexcept {
        if (count_ == 0) {
            return 0.0;
        }
        double sum = 0.0;
        for (std::size_t i = 0; i < count_; ++i) {
            sum += samples_[i];
        }
        return sum / static_cast<double>(count_);
    }

    // Percentile in [0, 1] using linear interpolation between order statistics.
    double percentile_ms(double percentile) const noexcept {
        if (count_ == 0) {
            return 0.0;
        }
        std::array<double, Capacity> sorted{};
        for (std::size_t i = 0; i < count_; ++i) {
            sorted[i] = samples_[i];
        }
        std::sort(sorted.begin(), sorted.begin() + static_cast<std::ptrdiff_t>(count_));
        return percentile_from_sorted(sorted, count_, percentile);
    }

    FrameDurationStats snapshot() const noexcept {
        FrameDurationStats stats;
        stats.samples = count_;
        if (count_ == 0) {
            return stats;
        }
        std::array<double, Capacity> sorted{};
        double sum = 0.0;
        for (std::size_t i = 0; i < count_; ++i) {
            sorted[i] = samples_[i];
            sum += samples_[i];
        }
        std::sort(sorted.begin(), sorted.begin() + static_cast<std::ptrdiff_t>(count_));
        stats.min_ms = sorted[0];
        stats.max_ms = sorted[count_ - 1];
        stats.mean_ms = sum / static_cast<double>(count_);
        stats.p50_ms = percentile_from_sorted(sorted, count_, 0.50);
        stats.p95_ms = percentile_from_sorted(sorted, count_, 0.95);
        stats.p99_ms = percentile_from_sorted(sorted, count_, 0.99);
        return stats;
    }

private:
    static double percentile_from_sorted(
        const std::array<double, Capacity>& sorted,
        std::size_t count,
        double percentile) noexcept {
        if (count == 0) {
            return 0.0;
        }
        if (count == 1) {
            return sorted[0];
        }
        const double clamped = std::clamp(percentile, 0.0, 1.0);
        const double rank = clamped * static_cast<double>(count - 1);
        const auto lower = static_cast<std::size_t>(std::floor(rank));
        auto upper = static_cast<std::size_t>(std::ceil(rank));
        if (upper >= count) {
            upper = count - 1;
        }
        const double weight = rank - static_cast<double>(lower);
        return sorted[lower] * (1.0 - weight) + sorted[upper] * weight;
    }

    std::array<double, Capacity> samples_{};
    std::size_t write_index_ = 0;
    std::size_t count_ = 0;
};

using FramePacingStats = RollingFrameStats<kDefaultFrameStatsWindow>;

struct Vec3 {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;

    constexpr bool operator==(const Vec3&) const noexcept = default;
};

struct Quat {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
    double w = 1.0;

    constexpr bool operator==(const Quat&) const noexcept = default;
};

struct MotionState {
    Vec3 position_m{};
    Quat orientation_xyzw{};
    Vec3 linear_velocity_m_s{};
    // World-frame angular velocity in radians per second.
    Vec3 angular_velocity_rad_s{};
};

struct PredictedPhotonPose {
    Vec3 position_m{};
    Quat orientation_xyzw{};
    double extrapolation_ms = 0.0;

    constexpr bool operator==(const PredictedPhotonPose&) const noexcept = default;
};

inline double vec3_length(const Vec3& v) noexcept {
    return std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
}

inline Quat quat_normalized(const Quat& q) noexcept {
    const double norm = std::sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w);
    if (!std::isfinite(norm) || norm <= 1e-12) {
        return Quat{};
    }
    return Quat{q.x / norm, q.y / norm, q.z / norm, q.w / norm};
}

inline Quat quat_multiply(const Quat& a, const Quat& b) noexcept {
    return Quat{
        a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
        a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
        a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
        a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
    };
}

struct X1sPredictorConfig {
    // X1S co-processor motion-to-photon stabilization window (~3 ms).
    double x1s_latency_ms = kX1sMotionToPhotonMs;
    // Optional scanout / present queue margin in milliseconds.
    double additional_latency_ms = 0.0;
    double max_extrapolation_ms = 10.0;

    constexpr bool operator==(const X1sPredictorConfig&) const noexcept = default;
};

// Extrapolates head pose to the photon-present time using constant-velocity
// translation and exact constant-angular-velocity quaternion integration.
inline PredictedPhotonPose predict_x1s_photon_pose(
    const MotionState& state,
    const X1sPredictorConfig& config = {}) noexcept {
    double total_ms = config.x1s_latency_ms + config.additional_latency_ms;
    if (!std::isfinite(total_ms) || total_ms < 0.0) {
        total_ms = 0.0;
    }
    double max_ms = config.max_extrapolation_ms;
    if (!std::isfinite(max_ms) || max_ms < 0.0) {
        max_ms = 0.0;
    }
    total_ms = std::min(total_ms, max_ms);

    const double dt_s = total_ms / 1000.0;
    PredictedPhotonPose predicted;
    predicted.extrapolation_ms = total_ms;
    predicted.position_m = Vec3{
        state.position_m.x + state.linear_velocity_m_s.x * dt_s,
        state.position_m.y + state.linear_velocity_m_s.y * dt_s,
        state.position_m.z + state.linear_velocity_m_s.z * dt_s,
    };

    Quat orientation = quat_normalized(state.orientation_xyzw);
    const double omega_norm = vec3_length(state.angular_velocity_rad_s);
    if (omega_norm > 1e-12 && std::isfinite(omega_norm)) {
        const double angle = omega_norm * dt_s;
        const double half_angle = angle * 0.5;
        const double scale = std::sin(half_angle) / omega_norm;
        const Quat delta{
            state.angular_velocity_rad_s.x * scale,
            state.angular_velocity_rad_s.y * scale,
            state.angular_velocity_rad_s.z * scale,
            std::cos(half_angle),
        };
        orientation = quat_normalized(quat_multiply(delta, orientation));
    }
    predicted.orientation_xyzw = orientation;
    return predicted;
}

enum class PacingWarning : std::uint32_t {
    kNone = 0u,
    kP95OverBudget = 1u << 0,
    kP99OverBudget = 1u << 1,
    kX1sLatencyExceeded = 1u << 2,
    kThermalWarning = 1u << 3,
    kThermalThrottling = 1u << 4,
    kSustainedOverBudget = 1u << 5,
};

inline constexpr PacingWarning operator|(PacingWarning first, PacingWarning second) noexcept {
    return static_cast<PacingWarning>(
        static_cast<std::uint32_t>(first) | static_cast<std::uint32_t>(second));
}

inline constexpr PacingWarning operator&(PacingWarning first, PacingWarning second) noexcept {
    return static_cast<PacingWarning>(
        static_cast<std::uint32_t>(first) & static_cast<std::uint32_t>(second));
}

inline constexpr bool has_warning(PacingWarning flags, PacingWarning flag) noexcept {
    return (static_cast<std::uint32_t>(flags) & static_cast<std::uint32_t>(flag)) != 0u;
}

struct ThermalBudget {
    double warning_temp_c = kAuraThermalWarningC;
    double throttle_temp_c = kAuraThermalThrottleC;
    double p95_budget_ratio = kAuraP95BudgetRatio;
    double p99_budget_ratio = kAuraP99BudgetRatio;
    double x1s_latency_budget_ms = kAuraX1sLatencyBudgetMs;
    std::size_t sustained_over_budget_frames = kAuraSustainedOverBudgetFrames;

    constexpr bool operator==(const ThermalBudget&) const noexcept = default;
};

struct FramePacingReport {
    int target_refresh_hz = 120;
    int recommended_refresh_hz = 120;
    double frame_budget_ms = 0.0;
    FrameDurationStats frame_stats{};
    double p95_utilization = 0.0;
    double p99_utilization = 0.0;
    std::size_t consecutive_over_budget_frames = 0;
    double predicted_motion_to_photon_ms = kX1sMotionToPhotonMs;
    bool has_thermal_reading = false;
    double thermal_temp_c = 0.0;
    PacingWarning warnings = PacingWarning::kNone;
    bool p95_over_budget = false;
    bool p99_over_budget = false;
    bool x1s_latency_exceeded = false;
    bool thermal_warning = false;
    bool thermal_throttling = false;
    bool sustained_over_budget = false;

    constexpr bool has(PacingWarning warning) const noexcept { return has_warning(warnings, warning); }
};

// Stateful frame pacer for one render loop; evaluate() is allocation-free.
class FramePacer {
public:
    explicit FramePacer(
        int target_refresh_hz = 120,
        ThermalBudget budget = {}) noexcept
        : target_refresh_hz_(normalize_refresh_rate(target_refresh_hz)), budget_(budget) {}

    void record_frame_ms(double frame_time_ms) noexcept {
        if (!std::isfinite(frame_time_ms) || frame_time_ms <= 0.0) {
            return;
        }
        stats_.add(frame_time_ms);
        const double budget = frame_budget_ms(target_refresh_hz_);
        if (frame_time_ms > budget) {
            ++consecutive_over_budget_frames_;
        } else {
            consecutive_over_budget_frames_ = 0;
        }
    }

    void reset() noexcept {
        stats_.clear();
        consecutive_over_budget_frames_ = 0;
    }

    void set_target_refresh_hz(int refresh_hz) noexcept {
        target_refresh_hz_ = normalize_refresh_rate(refresh_hz);
        consecutive_over_budget_frames_ = 0;
    }

    constexpr int target_refresh_hz() const noexcept { return target_refresh_hz_; }

    void set_thermal_temp_c(double temp_c) noexcept {
        has_thermal_reading_ = std::isfinite(temp_c);
        if (has_thermal_reading_) {
            thermal_temp_c_ = temp_c;
        }
    }

    void clear_thermal_temp() noexcept {
        has_thermal_reading_ = false;
        thermal_temp_c_ = 0.0;
    }

    void set_x1s_latency_ms(double latency_ms) noexcept {
        if (std::isfinite(latency_ms) && latency_ms >= 0.0) {
            x1s_latency_ms_ = latency_ms;
        }
    }

    constexpr double x1s_latency_ms() const noexcept { return x1s_latency_ms_; }
    constexpr const ThermalBudget& thermal_budget() const noexcept { return budget_; }
    constexpr const FramePacingStats& stats() const noexcept { return stats_; }

    FramePacingReport evaluate() const noexcept {
        FramePacingReport report;
        report.target_refresh_hz = target_refresh_hz_;
        report.frame_budget_ms = frame_budget_ms(target_refresh_hz_);
        report.frame_stats = stats_.snapshot();
        report.consecutive_over_budget_frames = consecutive_over_budget_frames_;
        report.predicted_motion_to_photon_ms = x1s_latency_ms_;
        report.has_thermal_reading = has_thermal_reading_;
        report.thermal_temp_c = has_thermal_reading_ ? thermal_temp_c_ : 0.0;

        if (report.frame_budget_ms > 0.0) {
            report.p95_utilization = report.frame_stats.p95_ms / report.frame_budget_ms;
            report.p99_utilization = report.frame_stats.p99_ms / report.frame_budget_ms;
        }

        const bool has_samples = report.frame_stats.samples > 0;
        if (has_samples &&
            report.frame_stats.p95_ms > report.frame_budget_ms * budget_.p95_budget_ratio) {
            report.p95_over_budget = true;
            report.warnings = report.warnings | PacingWarning::kP95OverBudget;
        }
        if (has_samples &&
            report.frame_stats.p99_ms > report.frame_budget_ms * budget_.p99_budget_ratio) {
            report.p99_over_budget = true;
            report.warnings = report.warnings | PacingWarning::kP99OverBudget;
        }
        if (report.predicted_motion_to_photon_ms > budget_.x1s_latency_budget_ms) {
            report.x1s_latency_exceeded = true;
            report.warnings = report.warnings | PacingWarning::kX1sLatencyExceeded;
        }
        if (budget_.sustained_over_budget_frames > 0 &&
            consecutive_over_budget_frames_ >= budget_.sustained_over_budget_frames) {
            report.sustained_over_budget = true;
            report.warnings = report.warnings | PacingWarning::kSustainedOverBudget;
        }
        if (has_thermal_reading_ && thermal_temp_c_ >= budget_.warning_temp_c) {
            report.thermal_warning = true;
            report.warnings = report.warnings | PacingWarning::kThermalWarning;
        }
        if (has_thermal_reading_ && thermal_temp_c_ >= budget_.throttle_temp_c) {
            report.thermal_throttling = true;
            report.warnings = report.warnings | PacingWarning::kThermalThrottling;
        }

        const bool should_step_down = report.p95_over_budget || report.p99_over_budget ||
                                      report.sustained_over_budget || report.thermal_warning ||
                                      report.thermal_throttling;
        report.recommended_refresh_hz =
            should_step_down ? next_lower_refresh_rate(target_refresh_hz_) : target_refresh_hz_;
        return report;
    }

private:
    int target_refresh_hz_ = 120;
    ThermalBudget budget_{};
    FramePacingStats stats_{};
    std::size_t consecutive_over_budget_frames_ = 0;
    bool has_thermal_reading_ = false;
    double thermal_temp_c_ = 0.0;
    double x1s_latency_ms_ = kX1sMotionToPhotonMs;
};

}  // namespace bloodxr::xr
